# 单机试跑手册（两台主服务先放一台机器）

> 目标：用**一台腾讯云服务器**把 Python+Qdrant 与 Java+MySQL+Web 全跑起来，验证 CD 与整链路。  
> titler 仍在阿里云，Java 通过公网调它。  
> 双机正式部署见 `deploy-multi-host.md`；本文只讲单机试跑。

## 0. 与双机的差异（先看这个）

| 项                           | 单机试跑                            | 双机生产                     |
| --------------------------- | ------------------------------- | ------------------------ |
| 主机                          | A/B 用同一台                        | 两台                       |
| `PYTHON_HOST` / `JAVA_HOST` | **填同一个 IP**                     | 各自 IP                    |
| `RAG_HOST`                  | `rag-service`（共享网络服务名）      | A 的内网/公网 IP              |
| `RAG_BIND_ADDR`             | `127.0.0.1`（50051 不对外）          | `0.0.0.0` + 安全组限 Java IP |
| 证书 SAN                      | `DNS:rag-service, IP:127.0.0.1` | 再加 A 的内网 IP              |

单机跑通后切双机，只改三处：`RAG_HOST`、`RAG_BIND_ADDR`、GitHub 里两个 HOST。

## 1. 服务器一次性准备

假设 Ubuntu 22.04、有 sudo、公网 IP `<SERVER_IP>`。

```bash
# 1) 基础软件
sudo apt-get update
sudo apt-get install -y docker.io docker-compose-plugin rsync curl openssl
sudo systemctl enable --now docker
sudo usermod -aG docker "$USER"
newgrp docker          # 或退出重新登录

# 2) 目录
# 必须手工创建：CI 只同步文件，目录不存在会直接失败（不再自动 mkdir）
sudo mkdir -p /opt/student-rag/{python,java}/{certs,storage}
sudo chown -R "$USER":"$USER" /opt/student-rag
# 容器内是非 root（python=10002 / java=10001），挂载目录要可写
sudo chown -R 10002:10002 /opt/student-rag/python/storage
sudo chown -R 10001:10001 /opt/student-rag/java/storage

# 3) 自检
docker version --format '{{.Server.Version}}'
docker compose version
```

安全组：**只开 22 与 80**。50051 / 8080 / 3306 / 6333 都不需要对外。

## 2. 生成证书（一次性，两台目录共用一套）

```bash
cd /opt/student-rag
mkdir -p certs-src && cd certs-src

# CA（只签这一次，之后 Java 只认这个 ca.crt）
openssl req -x509 -newkey rsa:2048 -days 3650 -nodes \
  -keyout ca.key -out ca.crt -subj "/CN=student-rag-ca"

# 服务端证书：SAN 同时写 DNS 与 127.0.0.1，单机/双机都能用
openssl req -newkey rsa:2048 -nodes -keyout server.key -out server.csr \
  -subj "/CN=rag-service"
cat > san.cnf <<'EOF'
subjectAltName=DNS:rag-service,IP:127.0.0.1
EOF
openssl x509 -req -in server.csr -CA ca.crt -CAkey ca.key -CAcreateserial \
  -days 825 -out server.crt -extfile san.cnf

chmod 600 server.key ca.key

# 分发：Python 要 server.crt/server.key，Java 只要 ca.crt
cp server.crt server.key ca.crt /opt/student-rag/python/certs/
cp ca.crt /opt/student-rag/java/certs/

# 自检
openssl x509 -in server.crt -noout -text | grep -A1 "Subject Alternative Name"
# 期望：DNS:rag-service, IP Address:127.0.0.1
```

> 证书别放仓库、别 commit。`deploy/certs/` 是本地开发用的自签证书，生产重新签。

## 3. 写两个 `.env`

完整模板与全部变量坑见 [部署踩坑文档 §2](../部署踩坑文档.md#2-env根目录两份与服务器两份)。两份是独立文件，但 `HMAC_KEY_ID`、`HMAC_SECRET`（以及启用长期记忆时的 `MEMORY_GATEWAY_TOKEN`）必须完全一致。

### 3.1 `/opt/student-rag/python/.env`

```ini
# ---- 服务间认证（与 Java 完全一致）----
HMAC_KEY_ID=k1
HMAC_SECRET=<openssl rand -hex 32 生成>
HMAC_CLOCK_SKEW_SECONDS=60

# ---- gRPC / TLS：注意是 GRPC_TLS_*，不是 RAG_TLS_* ----
GRPC_PORT=50051
GRPC_TLS_CERT_PATH=/app/certs/server.crt
GRPC_TLS_KEY_PATH=/app/certs/server.key
# 单机试跑只绑本机；切双机改 0.0.0.0
RAG_BIND_ADDR=127.0.0.1

# ---- 模型（缺必填项 Python 启动会报变量名）----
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

# ---- 可选：长期记忆（启用时与 java/.env 填同一个 ≥32 位可见 ASCII 串）----
MEMORY_GATEWAY_TOKEN=

# ---- 检索 / 存储（compose 会覆盖 QDRANT_URL、证书路径、MODELS_CONFIG_PATH、DOC_STORAGE_DIR）----
RETRIEVAL_TOP_K=5
RETRIEVAL_MAX_TOP_K=10
```

> P20 BM25/RRF、P21 重排（默认关闭，需额外 `RERANK_*`）等完整变量见 [部署踩坑文档 §2.1](../部署踩坑文档.md#21-optstudent-ragpythonenv)。
> `QDRANT_URL` 由 compose 固定覆盖成 `http://qdrant:6333`，但 `.env` 里也建议写成这个值，便于容器外手工启动时核对。

### 3.2 `/opt/student-rag/java/.env`

```ini
# ---- MySQL（compose 里的容器）----
MYSQL_ROOT_PASSWORD=<强口令>
MYSQL_DATABASE=student_rag
JAVA_DB_USER=rag_app
JAVA_DB_PASSWORD=<与 root 不同的强口令>

# ---- 认证（键名必须是 JWT_SECRET，不是历史笔误 JWT_DXXCOD）----
JWT_SECRET=<openssl rand -hex 32>
JWT_EXPIRE_SECONDS=7200
JWT_BLACKLIST_ENABLED=false

# ---- 与 Python 共享（完全一致）----
HMAC_KEY_ID=k1
HMAC_SECRET=<与 python/.env 里完全一致>
MEMORY_GATEWAY_TOKEN=<与 python/.env 相同，或两边都留空>

# ---- 指向本机的 Python（共享网络服务名，不是 127.0.0.1）----
RAG_HOST=rag-service
RAG_PORT=50051
RAG_TLS_ENABLED=true
RAG_TLS_CA_PATH=/app/certs/ca.crt
# 证书 SAN 里有 DNS:rag-service 就填 rag-service；否则按 SAN 填或留空改用 IP SAN
RAG_TLS_OVERRIDE_AUTHORITY=rag-service
RAG_CHAT_TIMEOUT_MS=170000

# ---- 检索模式 / 上传 / 跨域 ----
RETRIEVAL_MODE=HYBRID
UPLOAD_MAX_BYTES=10485760
UPLOAD_MAX_REQUEST_BYTES=20971520
UPLOAD_ALLOWED_EXT=md,txt,pdf,docx
NGINX_CLIENT_MAX_BODY_SIZE=18m
CORS_ALLOWED_ORIGINS=http://<SERVER_IP>

# ---- 阿里云 titler ----
TITLE_ENABLED=true
TITLE_BASE_URL=http://<阿里云 IP>:11434/v1
TITLE_MODEL=titler
TITLE_API_KEY=
TITLE_CONCURRENCY=2
TITLE_TIMEOUT_MS=12000

# ---- 首次启动建管理员 ----
P08_ADMIN_USERNAME=admin
P08_ADMIN_PASSWORD=<强口令>
```

> 其余 `CHAT_DAILY_QUOTA_*`、头像/邮箱/审计变量有默认值；完整模板见 [部署踩坑文档 §2.2](../部署踩坑文档.md#22-optstudent-ragjavaenv)。`RETRIEVAL_MODE=HYBRID` 只开启混合检索；P21 重排还需 Python 设 `RERANK_ENABLED=true` 并配置 `RERANK_API_KEY`。

生成随机串：

```bash
openssl rand -hex 32     # HMAC_SECRET / JWT_SECRET 各生成一次
```

## 3.3 直接复用本地 `.env` 时要改哪些

密钥类（`LLM_API_KEY`、`EMBEDDING_API_KEY`、`SMTP_PASSWORD` 等）可以原样带过去；
下面这些**必须改**，否则容器起不来或数据丢失：

| 变量 | 本地值（示例） | 服务器/容器里应改为 | 原因 |
|---|---|---|---|
| `QDRANT_URL` | `http://127.0.0.1:6333` | `http://qdrant:6333` | 容器内 127.0.0.1 是它自己 |
| `DOC_STORAGE_DIR` | `/Users/.../python-rag/storage/documents` | `/app/storage/documents` | 宿主机路径在容器里不存在 |
| `GRPC_TLS_CERT_PATH` | `/Users/.../deploy/certs/server.crt` | `/app/certs/server.crt` | 证书挂载在 `/app/certs` |
| `GRPC_TLS_KEY_PATH` | `/Users/.../deploy/certs/server.key` | `/app/certs/server.key` | 同上 |
| `RAG_TLS_CA_PATH`（Java） | `/Users/.../deploy/certs/ca.crt` | `/app/certs/ca.crt` | 同上 |
| `AVATAR_LOCAL_DIR`（Java） | `storage/avatars` | `/app/storage/avatars` | 头像要落到卷里 |
| `JWT_SECRET`（Java） | `dev-only-...` | `JWT_SECRET=<32+ 字节随机串>`，至少 32 字节 | 生产必须换随机值；旧模板的 `JWT_DXXCOD` 已废弃，写成它启动会报缺 `JWT_SECRET` |
| `HMAC_SECRET` | `dev-only-...` | `openssl rand -hex 32` | 开发密钥不能上线 |
| `CORS_ALLOWED_ORIGINS` | `http://127.0.0.1:5173` | `http://<服务器公网IP>` | 生产前端地址不同 |
| `RAG_HOST`（Java） | `127.0.0.1` | 改为 `rag-service`（容器内 127.0.0.1 指自己，连不到 Python） | 见 §3.2 |
| `TITLE_BASE_URL` | `http://123.56.106.44:11434/v1` | 保持（titler 在阿里云） | — |
| `JAVA_DB_URL`（Java） | `jdbc:mysql://127.0.0.1:3306/...` | `jdbc:mysql://mysql:3306/...` | compose 已覆盖，仍建议改对 |

> **容器网络提醒**：`single-rag-python` 与 `student-rag-java` 是两个独立 compose
> 项目，默认网络互不可见。首次部署前需手工建共享网络，两侧 compose 已声明
> `rag-net`（external）：
>
> ```bash
> docker network create student-rag-net
> ```
>
> 之后 `java-app` 用服务名 `rag-service:50051` 访问 Python，不依赖宿主机端口映射。

`MODELS_CONFIG_PATH=config/models.yaml` 可以不动：镜像里就是 `/app/config/models.yaml`，相对路径能命中。

## 4. GitHub Secrets（单机就这么填）

| Secret                            | 值                     |
| --------------------------------- | --------------------- |
| `PYTHON_HOST`                     | `<SERVER_IP>`         |
| `JAVA_HOST`                       | **同一个** `<SERVER_IP>` |
| `PYTHON_USER` / `JAVA_USER`       | 同一个登录用户（如 `ubuntu`）   |
| `PYTHON_SSH_KEY` / `JAVA_SSH_KEY` | 同一把部署私钥的内容            |
| `GHCR_PULL_TOKEN`                 | PAT（`read:packages`）  |

> 两个 job 会先后在同一台机器上执行，各自操作 `/opt/student-rag/python` 与 `/opt/student-rag/java`，互不影响。

## 5. 首次部署顺序

```text
Actions → CD → Run workflow
  ① target=python    → 等绿
  ② target=java      → 等绿
  ③ 服务器上做数据库初始化：
       cd /opt/student-rag/java
       bash db-migrate.sh --apply
  ④ 浏览器 http://<SERVER_IP>/login
       用 P08_ADMIN_USERNAME/P08_ADMIN_PASSWORD 登录
       问一句“转专业需要什么条件”，确认有流式回答与引用
```

> 如果数据库是从本地导出的（已有表），先 `bash db-migrate.sh --baseline` 再 `--apply`；  
> 全新空库直接 `--apply`。

## 6. 部署后自检（服务器上执行）

```bash
# 两台 compose 都在跑
cd /opt/student-rag/python && docker compose ps
cd /opt/student-rag/java   && docker compose ps

# Python 端口（容器内连通即可）
cd /opt/student-rag/python
docker compose exec -T rag-service python -c "import socket;socket.create_connection(('127.0.0.1',50051),5);print('50051 ok')"

# Java 健康（401 也是正常，说明服务在）
curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:8080/api/health

# Web
curl -I http://127.0.0.1/ | head -1

# Java → Python 的 TLS 是否真的通（看日志更直接）
docker compose logs --tail=50 java-app | grep -i 'rag\|tls' || true

# Java → 阿里云 titler
curl -s http://<阿里云 IP>:11434/api/tags | head -c 200
```

## 7. 单机常见问题

| 现象                                                     | 原因                                                      | 处理                                 |
| ------------------------------------------------------ | ------------------------------------------------------- | ---------------------------------- |
| Java 报 `Cannot connect to rag-service` / `UNAVAILABLE` | `RAG_HOST=127.0.0.1`（容器内指 java-app 自己）；或两个 compose 默认网络互不可见 | 改 `RAG_HOST=rag-service` + 建共享网络 `student-rag-net` |
| TLS 握手失败 `No subject alternative names` / `UNAVAILABLE` | 证书 SAN 只有 `localhost`/`127.0.0.1`，与连接名不一致 | `RAG_TLS_OVERRIDE_AUTHORITY=localhost` |
| Python 启动报缺 `GRPC_TLS_CERT_PATH`                       | 用了 `RAG_TLS_*` 键名                                       | 改成 `GRPC_TLS_*`                    |
| Java 启动报缺 `JWT_SECRET`                                 | `.env` 仍用旧的 `JWT_DXXCOD` 键名                          | 改成 `JWT_SECRET=`             |
| `bind: address already in use` 80                      | 机器上有 nginx/apache                                       | `sudo systemctl stop nginx` 或改端口   |
| 浏览器打开 502                                              | java-app 未就绪 / web 反代没起来                                | `docker compose logs web java-app` |
| 登录后问答 401                                              | token 过期或 `JWT_SECRET` 重启后变了                            | 固定 `JWT_SECRET`，别每次随机              |

## 8. 从单机切回双机

| 改什么                             | 单机值 → 双机值                                |
| ------------------------------- | ---------------------------------------- |
| `python/.env` 的 `RAG_BIND_ADDR` | `127.0.0.1` → `0.0.0.0`                  |
| `java/.env` 的 `RAG_HOST`        | `127.0.0.1` → A 的内网 IP                   |
| 安全组                             | A 的 50051 放行 B 的出口 IP                    |
| GitHub                          | `PYTHON_HOST` 改成 A 的 IP，`JAVA_HOST` 保持 B |

证书不用重签（SAN 里加 A 的 IP 更严谨，但不加也能用 `overrideAuthority=rag-service`）。
