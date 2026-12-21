# 部署文件对照表

仓库里有两套 compose，用途不同，别看混：

| 文件 | 用途 | 包含的服务 |
|---|---|---|
| `docker-compose.java.yml`（仓库根） | **本地开发**：只拉依赖，应用用 IDE/`mvn` 跑 | `mysql` |
| `docker-compose.python.yml`（仓库根） | **本地开发**：只拉依赖，应用用 `python -m app` 跑 | `qdrant` |
| `deploy/multi-host/java/docker-compose.yml` | **生产（主机 B）** | `mysql` + `java-app` + `web`(nginx) |
| `deploy/multi-host/python/docker-compose.yml` | **生产（主机 A）** | `qdrant` + `rag-service` |

## 关于 nginx 与负载均衡

- **nginx 已包含**：`web` 服务就是 nginx（`web/Dockerfile` 基于 `nginx:alpine`），
  负责三件事：托管前端静态文件、SPA history 回退、把 `/api/` 反代到 `java-app:8080`（关闭缓冲以支持 SSE）。
- **上传限制**由主机 B 的 `/opt/student-rag/java/.env` 中的 `NGINX_CLIENT_MAX_BODY_SIZE=18m` 控制。
  Nginx 默认允许 `/api/` 请求体最大 18 MiB，含 multipart 开销。Java 单文件上限仍由 `UPLOAD_MAX_BYTES` 控制。
  首次启用需要部署包含新模板的 `web` 镜像。以后修改该变量后，重新创建 `web` 容器即可生效。
- **为什么没有独立 nginx 服务**：前端与反代在同一个容器里更省事，也少一层网络；
  如果以后要独立网关（多前端/统一 TLS/限流），把 `web` 拆成两个容器即可。
- **负载均衡不是必需品**：当前是单机单实例。
  - 无状态：JWT 校验无服务端会话，聊天数据在 MySQL，SSE 每请求独立 → `java-app` 可以水平扩到多实例；
  - 真要扩时：`docker compose up -d --scale java-app=3`，nginx 用 `upstream` 轮询（SSE 需要 `proxy_buffering off`，已配）。
  - 瓶颈不在这层：MySQL 与 Qdrant 仍是单点，扩 java-app 只能提升并发问答数，不提升吞吐上限。
