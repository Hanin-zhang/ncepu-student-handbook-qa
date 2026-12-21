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

```ini
# ---- Python 服务 ----
HMAC_KEY_ID=k1
HMAC_SECRET=<与 Java 相同>
LLM_PROVIDER=cloud
EMBEDDING_PROVIDER=cloud
EMBEDDING_API_KEY=...
EMBEDDING_BASE_URL=...
EMBEDDING_MODEL=qwen3.7-text-embedding
EMBEDDING_DIMENSION=1024
# 检索
RETRIEVAL_TOP_K=5
# TLS（compose 已把 ./certs 挂到 /app/certs）
RAG_TLS_ENABLED=true
```

证书：把 `server.crt`、`server.key`、`ca.crt` 放到 `/opt/student-rag/python/certs/`。
（证书不入 Git；`deploy/certs/` 只是本地开发用的，别直接拷到生产。）

### 2.2 Java 主机 `.env`

```ini
# ---- 数据库 ----
MYSQL_ROOT_PASSWORD=<强口令>
MYSQL_DATABASE=student_rag
JAVA_DB_USER=rag_app
JAVA_DB_PASSWORD=<强口令>
# ---- 认证 ----
JWT_SECRET=<至少 32 字节随机>
JWT_EXPIRE_SECONDS=7200
HMAC_KEY_ID=k1
HMAC_SECRET=<与 Python 相同>
# ---- 依赖地址 ----
RAG_HOST=<Python 主机内网 IP>
RAG_TLS_OVERRIDE_AUTHORITY=rag-service    # 证书 SAN 与之匹配；不匹配时置空并改用 IP SAN
TITLE_BASE_URL=http://<titler 内网 IP>:11434/v1
# ---- 上传/限流等按需 ----
UPLOAD_MAX_BYTES=10485760
CORS_ALLOWED_ORIGINS=https://your-domain.example
```

证书：只放 `ca.crt` 到 `/opt/student-rag/java/certs/`（Java 作为客户端校验 Python）。

### 2.3 titler（不在本 CD 范围）

titler 由使用方自行维护，CI 不部署、不重启它。Java 侧只需要在 `.env` 里配对地址：

```ini
TITLE_BASE_URL=http://<titler 地址>:11434/v1     # Ollama 的 OpenAI 兼容前缀是 /v1
TITLE_MODEL=titler
TITLE_API_KEY=                                   # 服务未开鉴权就留空
TITLE_TIMEOUT_MS=5000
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

[GitHub 的缓存访问规则](https://docs.github.com/en/actions/reference/workflows-and-actions/dependency-caching#restrictions-for-accessing-a-cache)隔离不同 tag，但允许读取默认分支的缓存。因此 [Docker build cache](../../.github/workflows/image-cache.yml) 在 `main` 上按模块写入 [BuildKit GHA 缓存](https://docs.docker.com/build/cache/backends/gha/)，包括中间构建层。预热任务不绑定生产环境，不登录 TCR，不部署。CD 只读取这些缓存。

1. 镜像输入合入 `main` 后自动预热。首次启用、缓存过期或需要刷新时，可在 Actions 中手动选择 `Docker build cache`，从 `main` 执行。预热会占用 Actions 运行时间和缓存空间。
2. 建议预热完成后再推送发布 tag。提前打 tag、修改依赖或基础镜像更新都可能导致部分重新构建。缓存缺失时仍可发布。
3. 在各构建任务的 Summary 查看安装依赖、编译、导出和推送耗时。若摘要缺少数据，展开“构建并推送”查看 `importing cache manifest`、`CACHED`、`pushing layers` 和 `pushing manifest`。若推送占主导，优先检查到 TCR 的网络及变动层大小。
4. Java 采用 [Spring Boot 分层打包](https://docs.spring.io/spring-boot/3.5/reference/packaging/container-images/dockerfiles.html)，首次发布需要推送新依赖层。之后依赖不变时，TCR 可复用该层。Java 主机一次 rsync 同步 Compose、迁移脚本和 SQL。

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
