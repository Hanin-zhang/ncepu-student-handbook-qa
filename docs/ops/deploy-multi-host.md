# 双机部署与 CD（P12 前置）

> 拓扑：**主机 A = Python + Qdrant**，**主机 B = Java + MySQL + Web**。
> **titler 由使用方自行维护**（不在本 CD 范围），Java 只通过 `TITLE_BASE_URL` 调它。
> CD 在 GitHub Actions 构建镜像并推到腾讯云 TCR，再通过 SSH 同步部署文件并重建应用容器。

## 1. 拓扑与端口

```
                       ┌──────────────────────────────┐
  浏览器 ─────────────▶│ 主机 B：Java + MySQL + Web     │
                       │  web:80 ─▶ java-app:8080      │──┐ gRPC 50051 (TLS)
                       │  mysql:3306 (仅 127.0.0.1)     │  │
                       └──────────────────────────────┘  │
                                     │ HTTP 11434 /v1     │
                                     ▼                    ▼
                       ┌──────────────────────┐  ┌──────────────────────────┐
                       │ titler（外部维护）     │  │ 主机 A：Python + Qdrant   │
                       │  任意地址:11434       │  │  rag-service:50051        │
                       └──────────────────────┘  │  qdrant:6333/6334 (本机)  │
                                                 └──────────────────────────┘
```

| 主机 | 对外端口 | 允许来源 |
|---|---|---|
| B（Java） | 80（或 443，需自行加证书） | 校园网/公网 |
| B（Java） | 22 | GitHub Actions Runner（建议限 IP 或仅密钥） |
| B（Java） | 出站 → A:50051、titler:11434 | 由安全组放行 |
| A（Python） | 50051 | **仅 B 的出口 IP** |
| A（Python） | 22 | Runner |

> MySQL / Qdrant 只在各自主机 `127.0.0.1` 暴露，不跨机。

## 2. 主机一次性准备

两台都需要：Docker 24+、`docker compose` v2、`rsync`、`curl`、`bash`。

```bash
# 以 Ubuntu 为例
sudo apt-get update && sudo apt-get install -y docker.io docker-compose-plugin rsync curl
sudo usermod -aG docker "$USER"     # 重新登录生效
```

目录约定（**必须手工创建**；CI 只往里同步文件，目录不存在会直接失败）：

```
/opt/student-rag/
  python/   docker-compose.yml  .env  certs/
  java/     docker-compose.yml  .env  certs/  db/  db-migrate.sh
```

### 2.1 Python 主机 `.env`

完整模板（含 P20 混合检索、P21 重排、P11 长期记忆）与全部坑点见 [部署踩坑文档 §2.1](../部署踩坑文档.md#21-optstudent-ragpythonenv)。双机部署相比本地至少确认这些值：

```ini
# ---- 服务间认证：与 java/.env 完全一致 ----
HMAC_KEY_ID=k1
HMAC_SECRET=<与 Java 相同>

# ---- Python 服务 / 证书 ----
GRPC_PORT=50051
GRPC_TLS_CERT_PATH=/app/certs/server.crt
GRPC_TLS_KEY_PATH=/app/certs/server.key
# 双机必须 0.0.0.0，安全组只放行 Java 主机 IP
RAG_BIND_ADDR=0.0.0.0

# ---- 模型（必填项，缺了 Python 启动直接报变量名）----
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

# ---- 长期记忆（可选；启用时与 java/.env 填同一个 ≥32 位可见 ASCII 串）----
MEMORY_GATEWAY_TOKEN=

# ---- 检索 / 存储（compose 会覆盖 QDRANT_URL、证书路径、MODELS_CONFIG_PATH、DOC_STORAGE_DIR）----
RETRIEVAL_TOP_K=5
QDRANT_URL=http://qdrant:6333
```

> P21 重排默认关闭：需要时设 `RERANK_ENABLED=true` 并在 Python 另配独立 `RERANK_API_KEY`（完整字段见 §2.1 模板）；Java 侧还必须设 `RETRIEVAL_MODE=HYBRID` 才会实际触发。

证书：把 `server.crt`、`server.key`、`ca.crt` 放到 `/opt/student-rag/python/certs/`。
（证书不入 Git；`deploy/certs/` 只是本地开发用的，别直接拷到生产。）

### 2.2 Java 主机 `.env`

完整模板见 [部署踩坑文档 §2.2](../部署踩坑文档.md#22-optstudent-ragjavaenv)。双机部署必须确认：

```ini
# ---- 数据库（compose 同时用于 mysql 初始化和 java-app 连接）----
MYSQL_ROOT_PASSWORD=<强口令>
MYSQL_DATABASE=student_rag
JAVA_DB_USER=rag_app
JAVA_DB_PASSWORD=<与 root 不同的强口令>

# ---- 认证（键名必须是 JWT_SECRET）----
JWT_SECRET=<openssl rand -hex 32，至少 32 字节>
JWT_EXPIRE_SECONDS=7200
JWT_BLACKLIST_ENABLED=false

# ---- 与 Python 共享 ----
HMAC_KEY_ID=k1
HMAC_SECRET=<与 Python 相同>
MEMORY_GATEWAY_TOKEN=<与 Python 相同，或两边都留空>

# ---- 依赖地址 ----
RAG_HOST=<Python 主机内网 IP 或 rag-service>
RAG_PORT=50051
RAG_TLS_ENABLED=true
RAG_TLS_CA_PATH=/app/certs/ca.crt
# 与证书 SAN 匹配；证书 SAN 没有该名字时按 SAN 填，或留空改用 IP SAN
RAG_TLS_OVERRIDE_AUTHORITY=rag-service
TITLE_BASE_URL=http://<titler 内网 IP>:11434/v1
# VECTOR 或 HYBRID；P21 重排需要 HYBRID + Python RERANK_ENABLED=true
RETRIEVAL_MODE=HYBRID

# ---- 上传 / 跨域 / 管理员 ----
UPLOAD_MAX_BYTES=10485760
UPLOAD_MAX_REQUEST_BYTES=20971520
UPLOAD_ALLOWED_EXT=md,txt,pdf,docx
NGINX_CLIENT_MAX_BODY_SIZE=18m
CORS_ALLOWED_ORIGINS=https://your-domain.example
P08_ADMIN_USERNAME=admin
P08_ADMIN_PASSWORD=<强口令>
```

> 其余参数（`CHAT_DAILY_QUOTA_*`、`TITLE_CONCURRENCY`、头像/邮箱/审计开关）均有代码默认值，建议把 §2.2 的完整模板抄一份再按需删减；`RAG_CHAT_TIMEOUT_MS` 默认 170000，必须小于 `SSE_TIMEOUT_MS=180000`。

证书：只放 `ca.crt` 到 `/opt/student-rag/java/certs/`（Java 作为客户端校验 Python）。

### 2.3 titler（不在本 CD 范围）

titler 由使用方自行维护，CI 不部署、不重启它。Java 侧只需要在 `.env` 里配对地址：

```ini
TITLE_BASE_URL=http://<titler 地址>:11434/v1     # Ollama 的 OpenAI 兼容前缀是 /v1
TITLE_MODEL=titler
TITLE_API_KEY=                                   # 服务未开鉴权就留空
TITLE_TIMEOUT_MS=12000
```

titler 的提示词与 Modelfile 见 `docs/design/titler-prompt.md`，可离线构建后自行上线。

## 3. GitHub 配置

### 3.1 Secrets

| Secret | 说明 |
|---|---|
| `PYTHON_HOST` / `PYTHON_USER` / `PYTHON_SSH_KEY` | 主机 A；端口可选 `PYTHON_SSH_PORT` |
| `JAVA_HOST` / `JAVA_USER` / `JAVA_SSH_KEY` | 主机 B；端口可选 `JAVA_SSH_PORT` |
| `TCR_NAMESPACE` | 腾讯云 TCR 命名空间 |
| `TCR_PASSWORD` | 构建和部署时登录 TCR 的访问凭证，账号由 CD 的 `TCR_USERNAME` 指定 |

### 3.2 Environments

构建和部署任务都引用 `production` Environment。可以在里面加“Required reviewers”，
这样 tag 触发也需要人工点一次批准。

> ⚠️ 环境级 Secret 只在**声明了同名 Environment** 的 job 里可见。
> 如果 Secrets 填在 `production` 下，workflow 就必须写 `environment: production`；
> 写成 `production-java` 会全部取不到值（表现为 `SSH_KEY`/`HOST` 为空、20ms 失败）。

## 4. 部署流程

### 4.1 触发方式

| 方式 | 行为 |
|---|---|
| 打 tag `v1.0.0` | 构建 3 个镜像（java/python/web）→ 两台全量部署 |
| Actions 手动触发 `target=java` | 只部署 Java 主机（java-app + web） |
| `target=python` | 只构建和部署 Python |
| `target=web` | 与 `target=java` 相同，配套构建和部署 Java、Web |
| 指定已有 `image_tag` | 跳过构建，部署选定目标。Java 主机需要同标签的 java、web 两个镜像 |
| 手动触发 `run_migrations=true` | Java 部署后额外复跑一次 `db-migrate.sh --apply` |

#### 镜像缓存与耗时

CD 仅在发布时构建镜像，不通过 GitHub Actions 缓存跨任务保存或读取 Docker 构建层。新 runner 上的构建缓存命中率可能为零。Java 采用 [Spring Boot 分层打包](https://docs.spring.io/spring-boot/3.5/reference/packaging/container-images/dockerfiles.html)，TCR 仍可复用内容摘要相同的镜像层。

在各构建任务的 Summary 查看安装依赖、编译、导出和推送耗时。若摘要缺少数据，展开“构建并推送”查看 `pushing layers` 和 `pushing manifest`。若推送占主导，优先检查到 TCR 的网络及变动层大小。

### 4.2 首次部署（重要）

Java 主机每次部署都会同步 `java-service/src/main/resources/db/*.sql` 和 `scripts/db-migrate.sh`。MySQL 就绪后，CD 在启动 Java 前执行以下迁移。空库按文件名顺序执行全部 SQL，后续按 `schema_migration` 跳过已登记文件。

```bash
ssh <java 主机>
cd /opt/student-rag/java
bash db-migrate.sh --apply
```

已有业务表但无迁移记录时，Compose 默认假定 P09 及之前的结构完整，自动登记这些文件，P11 及以后仍逐个执行。手动 `--baseline` 也只登记 P09 及之前的脚本。如果仅建过部分表，首次迁移前在主机 `.env` 设置 `AUTO_BASELINE=0`，让幂等 SQL 补齐缺失结构。

本机直连 MySQL 使用仓库根目录的 `bash scripts/db-migrate.sh --local`，默认逐个执行未登记的 SQL，不做自动基线。

### 4.3 回滚

镜像按 `<版本号>-<打包时间>` 打标签（如 `v1.1.0-20261212-1703`，版本号取自 git tag，
时间是被构建提交的提交时间、北京时间），回滚只需指定旧 tag 重启：

```bash
cd /opt/student-rag/java
export JAVA_IMAGE=ccr.ccs.tencentyun.com/student-rag/java:v1.1.0-20261212-1703
export WEB_IMAGE=ccr.ccs.tencentyun.com/student-rag/web:v1.1.0-20261212-1703
docker compose up -d --no-deps java-app web
```

也可以用 CD 的 `workflow_dispatch` → `image_tag` 输入直接重部署某个旧标签（跳过构建）。
提交 SHA 仍可在 `docker inspect` 的 `org.opencontainers.image.revision` label 里查到。

数据库迁移**不自动回滚**：写迁移脚本时要保证向后兼容（先加列、再改代码、最后清旧列）。

## 5. 验证清单

| 检查 | 命令/位置 |
|---|---|
| 两台容器都在跑 | `docker compose ps`（各自目录） |
| Java 健康 | `curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8080/api/health` → 200/401 |
| Web | `curl -I http://127.0.0.1/` |
| Python 端口 | `docker compose exec rag-service python -c "import socket;socket.create_connection(('127.0.0.1',50051),3)"` |
| 外部 titler 可达（在 B 上） | `curl -s http://<titler>:11434/api/tags \| grep titler` |
| 跨机 gRPC | Java 主机执行 `curl -v telnet://<A>:50051`（能连上即可，TLS 由客户端校验） |
| 端到端 | 浏览器登录 → 提问 → 有流式答案与引用 |

## 6. 常见问题

| 现象 | 原因 | 处理 |
|---|---|---|
| CD 卡在 rsync | 主机未装 rsync / 22 端口被限 | 安装 rsync；给 Runner 放行 |
| `docker compose pull` 403 | TCR 凭证或仓库权限异常 | 核对 `TCR_NAMESPACE`、`TCR_USERNAME`、`TCR_PASSWORD` 和拉取权限 |
| Java 启动报 TLS 主机名不匹配 | 证书 SAN 与 `RAG_HOST` 不一致 | 设 `RAG_TLS_OVERRIDE_AUTHORITY` 为证书 SAN，或重签证书 |
| 问答报 `RAG_UNAVAILABLE` | Python 主机 50051 不通 / 证书错误 | 检查安全组、`certs/` 挂载、Python 日志 |
| 标题一直是「新会话」 | Java 到 titler 11434 不通 / 超时 | 在 B 上 `curl http://<titler>:11434/api/tags`；确认 `TITLE_BASE_URL` 带 `/v1` |
| 首次迁移报 `Duplicate column` | 没做 baseline | 先 `--baseline` 再 `--apply` |
| 页面刷新 404 | nginx 缺 SPA fallback | 已内置 `try_files ... /index.html`，确认用的是仓库里的 nginx 模板 |

## 7. 与本地开发的关系

- 本地仍用 `bash scripts/dev-up.sh`（Qdrant/Python/Java/Web 全在本机，SQLite 式的 `/tmp` 存储已改到 `.dev-data/`）；
- 生产用本文的 compose + TCR 镜像；两套环境的差异只在**地址与证书**，代码同一份；
- 前端开发代理 `/api` 指向 `127.0.0.1:8080`，生产由 nginx 反代到 `java-app:8080`。
