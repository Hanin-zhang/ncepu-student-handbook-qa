# CD 配置填写手册（双机 · 腾讯云）

> 回答三个问题：**配置从哪来、每项填什么、第一次怎么跑通**。
> 拓扑与端口见 `docs/ops/deploy-multi-host.md`；本文只讲"怎么填"。

## 0. 先纠正一个误解

**CD 不会读你本地的 `.env`。** 它连"仓库里的 `.env`"都读不到——`.env` 在 `.gitignore` 里，根本没上传。

配置分成三层，各放各的地方：

| 层 | 放什么 | 谁读 | 什么时候写 |
|---|---|---|---|
| **GitHub Secrets** | 主机地址、SSH 用户/私钥、GHCR 拉取令牌 | `cd.yml` | 一次，网页上填 |
| **服务器上的 `.env`** | 数据库口令、JWT/HMAC 密钥、RAG 地址、titler 地址 | compose 的 `env_file` | 一次，SSH 上去手写 |
| **仓库文件** | compose、Dockerfile、`db/*.sql`、迁移脚本 | CI 用 rsync 推到服务器 | 每次提交自动 |

CI 只做三件事：构建镜像、把仓库文件同步过去、用 `docker compose` 重启。**它从不写 `.env`**。

## 1. GitHub 上要填的（6 个 Secret）

仓库 → Settings → Secrets and variables → Actions → New repository secret：

| Secret | 填什么 | 示例 |
|---|---|---|
| `PYTHON_HOST` | 主机 A 的公网 IP 或域名 | `129.x.x.10` |
| `PYTHON_USER` | 登录用户 | `ubuntu` / `root` |
| `PYTHON_SSH_KEY` | **私钥全文**（含 `BEGIN/END` 行） | 见 §1.1 |
| `JAVA_HOST` | 主机 B 的公网 IP | `129.x.x.20` |
| `JAVA_USER` | 登录用户 | `ubuntu` |
| `JAVA_SSH_KEY` | 私钥全文 | 见 §1.1 |
| `GHCR_PULL_TOKEN` | 服务器拉镜像用的 PAT | 见 §1.2 |

可选：`PYTHON_SSH_PORT`、`JAVA_SSH_PORT`（默认 22，不填也行）。

> **重要**：如果这几个 Secret 填在 **Environment secrets**（截图上能看到 Environment=production），
> 那么 workflow 的 job 必须声明 `environment: production`。仓库当前已按这个配置。
> 名称不一致时不会报“找不到 secret”，而是取到空字符串，表现为部署 20ms 失败。

### 1.1 生成部署密钥（本地执行）

```bash
ssh-keygen -t ed25519 -C "gha-deploy" -f ~/.ssh/gha_deploy -N ""
# 两台服务器都装上公钥
ssh-copy-id -i ~/.ssh/gha_deploy.pub ubuntu@<主机A>
ssh-copy-id -i ~/.ssh/gha_deploy.pub ubuntu@<主机B>
# 验证免密
ssh -i ~/.ssh/gha_deploy ubuntu@<主机A> 'echo ok'
```

把 `~/.ssh/gha_deploy`（**没有 .pub**）的完整内容粘进 `*_SSH_KEY`。
同一把钥匙给两台服务器也可以，图省事就复用。

### 1.2 GHCR 拉取令牌

GitHub → Settings → Developer settings → Personal access tokens → **Tokens (classic)** →
勾 `read:packages` → 生成 → 复制到 `GHCR_PULL_TOKEN`。

> 这个令牌是给**服务器**登录 GHCR 用的；CI 推镜像用的是自动的 `GITHUB_TOKEN`，不用你管。

> 如果仓库是私有的，GHCR 包默认也是私有的，服务器必须用这个 PAT 才能拉。

## 2. 服务器 A（Python + Qdrant）

### 2.1 准备

```bash
sudo apt-get update && sudo apt-get install -y docker.io docker-compose-plugin rsync curl
sudo usermod -aG docker "$USER" && newgrp docker
sudo mkdir -p /opt/student-rag/python/certs && sudo chown -R "$USER" /opt/student-rag
```

### 2.2 写 `.env`（`/opt/student-rag/python/.env`）

完整模板与全部变量坑见 [部署踩坑文档 §2.1](../部署踩坑文档.md#21-optstudent-ragpythonenv)。最小可用示例：

```ini
# ---- 服务间认证：必须与 Java 主机完全一致 ----
HMAC_KEY_ID=k1
HMAC_SECRET=<openssl rand -hex 32>
HMAC_CLOCK_SKEW_SECONDS=60

# ---- 模型与向量化 ----
LLM_PROVIDER=cloud
LLM_BASE_URL=https://open.bigmodel.cn/api/paas/v4
LLM_API_KEY=<智谱 key>
LLM_MODEL=glm-5.3-flash
EMBEDDING_PROVIDER=cloud
EMBEDDING_BASE_URL=https://dashscope.aliyuncs.com/api/v1
EMBEDDING_API_KEY=<DashScope key>
EMBEDDING_MODEL=qwen3.7-text-embedding
EMBEDDING_DIMENSION=1024
EMBEDDING_WORKSPACE_ID=<百炼业务空间 ID>
EMBEDDING_BATCH_SIZE=20

# ---- TLS（注意是 GRPC_TLS_*，不是 RAG_TLS_*；compose 已把 ./certs 挂到 /app/certs）----
GRPC_PORT=50051
GRPC_TLS_CERT_PATH=/app/certs/server.crt
GRPC_TLS_KEY_PATH=/app/certs/server.key
RAG_BIND_ADDR=127.0.0.1   # 双机部署改 0.0.0.0，安全组只放行 Java 主机

# ---- 检索 / 长期记忆（可选）----
RETRIEVAL_TOP_K=5
RETRIEVAL_MAX_TOP_K=10
MEMORY_COLLECTION=user_memories
MEMORY_GATEWAY_TOKEN=<与 java/.env 相同，或两边留空关闭>
```

> `QDRANT_URL` 由 compose 固定成 `http://qdrant:6333`；`DOC_STORAGE_DIR`、`MODELS_CONFIG_PATH` 也由 compose 覆盖。P20 BM25/RRF、P21 重排（默认关闭，需 `RERANK_API_KEY` 等）完整字段见模板。

### 2.3 放证书（`/opt/student-rag/python/certs/`）

生产要**重新签发**，不要用仓库 `deploy/certs/`（那是本地开发用的）。

```bash
cd /opt/student-rag/python/certs
# ① 自签 CA（只做一次）
openssl req -x509 -newkey rsa:2048 -days 3650 -nodes \
  -keyout ca.key -out ca.crt -subj "/CN=student-rag-ca"
# ② 服务端证书：SAN 必须包含 Java 访问用的地址
openssl req -newkey rsa:2048 -nodes -keyout server.key -out server.csr \
  -subj "/CN=rag-service"
cat > san.cnf <<'EOF'
subjectAltName=DNS:rag-service,IP:<主机A的内网IP>
EOF
openssl x509 -req -in server.csr -CA ca.crt -CAkey ca.key -CAcreateserial \
  -days 825 -out server.crt -extfile san.cnf
```

`ca.crt` 要拷到主机 B 的 `/opt/student-rag/java/certs/ca.crt`。

## 3. 服务器 B（Java + MySQL + Web）

### 3.1 写 `.env`（`/opt/student-rag/java/.env`）

完整模板见 [部署踩坑文档 §2.2](../部署踩坑文档.md#22-optstudent-ragjavaenv)。最小可用示例：

```ini
# ---- 数据库（compose 里的 mysql 容器）----
MYSQL_ROOT_PASSWORD=<强口令>
MYSQL_DATABASE=student_rag
JAVA_DB_USER=rag_app
JAVA_DB_PASSWORD=<强口令，与 root 不同>

# ---- 认证（键名必须是 JWT_SECRET）----
JWT_SECRET=<openssl rand -hex 32，至少 32 字节>
JWT_EXPIRE_SECONDS=7200
JWT_BLACKLIST_ENABLED=false

# ---- 与 Python 共享（完全一致）----
HMAC_KEY_ID=k1
HMAC_SECRET=<与 A 完全一致>
MEMORY_GATEWAY_TOKEN=<与 A 相同，或两边都留空>

# ---- 依赖地址 ----
RAG_HOST=<主机A内网IP或公网IP>
RAG_PORT=50051
RAG_TLS_ENABLED=true
RAG_TLS_CA_PATH=/app/certs/ca.crt
RAG_TLS_OVERRIDE_AUTHORITY=rag-service   # 证书 SAN 里没有 rag-service 时留空，改用 IP SAN
RAG_CHAT_TIMEOUT_MS=170000

# ---- 检索模式 ----
RETRIEVAL_MODE=HYBRID   # 只要纯向量改回 VECTOR；开启 P21 重排还需 Python RERANK_ENABLED=true

# ---- 标题模型（阿里云 titler，自己维护）----
TITLE_ENABLED=true
TITLE_BASE_URL=http://<titler公网IP>:11434/v1
TITLE_MODEL=titler
TITLE_API_KEY=
TITLE_TIMEOUT_MS=12000

# ---- 上传 / 跨域 ----
UPLOAD_MAX_BYTES=10485760
UPLOAD_MAX_REQUEST_BYTES=20971520
UPLOAD_ALLOWED_EXT=md,txt,pdf,docx
NGINX_CLIENT_MAX_BODY_SIZE=18m
CORS_ALLOWED_ORIGINS=http://<主机B公网IP>

# ---- 管理员引导（首次启动会建这个账号）----
P08_ADMIN_USERNAME=admin
P08_ADMIN_PASSWORD=<强口令>
```

> `MYSQL_DATABASE` / `JAVA_DB_*` 三个键会被 compose 同时用于 mysql 容器初始化与 java-app 连接串。

### 3.2 放证书

只放 `ca.crt`：`/opt/student-rag/java/certs/ca.crt`（scp 从 A 拷过来）。

## 4. 首次跑通（顺序很重要）

```text
① GitHub 填好 6 个 Secret
② 两台服务器装 docker/rsync、建目录、写 .env、放证书
③ Actions → CD → Run workflow → target=python
     期望：A 上 docker compose ps 两个容器 running，50051 可连
④ Actions → CD → Run workflow → target=java
     期望：B 上 mysql/java-app/web 全部 running，/api/health 返回 401（未登录即正常）
⑤ 首次数据库初始化：在 B 上执行
     cd /opt/student-rag/java
     bash db-migrate.sh --apply         # 全新库：直接执行
     # 若库里已有表（从本地导过来的），先 bash db-migrate.sh --baseline
⑥ 浏览器打开 http://<B>/login，用 P08_ADMIN_* 登录，问一句验证整链路
⑦ 之后打 tag 触发全量：git tag v1.0.0 && git push origin v1.0.0
```

## 5. 腾讯云安全组（两台都是腾讯云）

| 主机 | 入站规则 |
|---|---|
| A | `22` ← GitHub Runner（或 0.0.0.0/0，仅密钥登录）；`50051` ← **仅 B 的公网出口 IP** |
| B | `22` ← Runner；`80` ← 0.0.0.0/0 |

出站默认全通即可；B 需要访问 A 的 50051 与阿里云 titler 的 11434。

> 两台在同一地域同一 VPC 时，`RAG_HOST` 用**内网 IP**（免公网流量、延迟低）；
> 不同地域就用公网 IP，并在 A 的安全组里只放 B 的公网 IP。

## 6. 三个必须改掉的本地问题

| 问题 | 影响 | 处理 |
|---|---|---|
| 沿用旧服务器模板时键名写成 `JWT_DXXCOD` | 生产启动直接失败（`@NotBlank` + `JwtService` 要求 ≥32 字节） | 键名必须是 `JWT_SECRET=<32+ 字节随机串>`（仓库 `.env.example` 已统一） |
| `HMAC_SECRET=dev-only-not-a-real-secret-change-in-prod` | 任何人拿到源码即可伪造服务间调用 | 生产换成随机串，A/B 一致 |
| `TITLE_CONCURRENCY=8`、`TITLE_TIMEOUT_MS=12000` | 8 并发打 0.5B 会排队，标题更慢，但不会阻塞问答 | 生产建议 2~4，按 titler 能力定 |

## 7. 常见第一次失败

| 报错 | 原因 | 处理 |
|---|---|---|
| `rsync: command not found` | 主机没装 rsync | `apt-get install rsync` |
| `docker: permission denied` | 用户不在 docker 组 | `usermod -aG docker $USER` 后重新登录 |
| `pull access denied ... ghcr.io` | PAT 没 `read:packages` 或包私有 | 重发 PAT；确认 `echo $TOKEN \| docker login ghcr.io -u <你的GitHub用户名> --password-stdin` 成功 |
| Java 启动即退出，日志 `缺少必填环境变量 JWT_SECRET` | `.env` 键名写错 | 改成 `JWT_SECRET` |
| `502` / nginx 起不来 | 80 被占用 | `sudo lsof -i:80` 清掉旧服务 |
| 登录返回 401/1002 | 正常（未登录访问 `/api/health` 也是 401） | 用账号登录后再验证 |
| 问答报 `RAG_UNAVAILABLE` | A 的 50051 不通 / 证书 SAN 不匹配 | 检查安全组、`RAG_TLS_OVERRIDE_AUTHORITY`、A 的 `certs/` |
