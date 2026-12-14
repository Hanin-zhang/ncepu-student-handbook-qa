<div align="center">

<img src="web/public/handbook.svg" width="68" alt="">

# 华电手册助手

**从一句校园问题，找到《华北电力大学学生手册》里的具体条款。**

[界面预览](#界面预览) · [快速开始](#快速开始) · [系统架构](#系统架构) · [本地联调](#本地联调) · [部署与维护](#部署与维护)

</div>

![手册速查，按关键词或分类查找手册条文](docs/screenshots/handbook.webp)

## 从一个问题开始

> **本科生一般什么时候可以转专业？**
>
> “转专业和大类专业分流工作一般在一年级结束后进行，由教务处统一组织。”
>
> —— [《华北电力大学本科生转专业和大类专业分流实施细则》第五条](学生手册.md#华北电力大学本科生转专业和大类专业分流实施细则)

接着问 **“那手续一般什么时候办完？”**。两个问题看起来相近，依据却不同。前者问工作何时开展，后者要核对[《普通本科学生学籍管理规定》第二十六条](学生手册.md#华北电力大学普通本科学生学籍管理规定2020年修订)，其中写明一般在第三学期开学后前四周内办理完毕。

同一会话里，助手可以从前文识别追问的主题，再检索相关条文。展开回答下方的**引用**，可以核对文档、章节和原文片段。遇到材料不足、适用年级不明或办理期限有变，请以学校最新通知和主管部门答复为准。

## 界面预览

| [登录与注册](docs/screenshots/login.webp) | [对话与引用](docs/screenshots/chat.webp) |
| --- | --- |
| ![登录页与互动橘猫](docs/screenshots/login.webp) | ![转专业问答与两条展开的引用](docs/screenshots/chat.webp) |

截图取自本地浏览器。对话页使用示例会话和模拟接口，引用节选自仓库手册。另见[手机端登录](docs/screenshots/mobile.webp)。

| 使用场景 | 入口 | 可以做什么 |
| --- | --- | --- |
| 先查条文 | `/handbook` | 免登录，按关键词搜索 4 类共 12 条精选摘录，直接查看出处。内容来自[本地摘录](web/src/excerpts.json)，不调用模型。 |
| 提问与追问 | `/chat` | 登录后检索已入库的文档，流式查看答案、停止生成、展开引用、切换模型或回看历史会话。 |
| 让助手记住偏好 | 对话右上角 | 新会话默认关闭长期记忆。开启后可以明确提出“请记住，以后用要点回答”。同一账号的新会话也要开启，才能使用已保存的偏好。 |
| 维护知识库 | `/admin/documents` | 管理员上传和检查文档、预览分块，还可维护违禁词、查阅问答与审计日志、查看服务健康状态。 |

**短期追问独立于长期记忆。** 关闭开关后，本次会话仍可接着问。关闭会停止在当前会话读写偏好，已经保存的账号偏好会保留。详见[会话记忆与时序图](docs/P11-会话记忆实现说明.md)。

## 快速开始

只看界面和手册速查，装好 Git 与 Node.js 20 即可。在仓库根目录执行以下命令。

```bash
cd web
npm ci
npm run dev -- --host 127.0.0.1
```

打开 [手册速查](http://127.0.0.1:5173/handbook)，输入“缓考”，展开结果核对第十九条。也可以查看[登录页](http://127.0.0.1:5173/login)。若端口已占用，以 Vite 输出的地址为准。

原有根路径 `/` 仍进入 `/chat`，未登录时跳转登录页。实际登录及 AI 问答需要后端。Vite 将 `/api` 请求代理到本机 `8080` 端口。

## 系统架构

```mermaid
flowchart LR
  W["Vue 3 · Web"] -->|"本地速查"| E["精选条文 JSON"]
  W -->|"HTTP 请求"| J["Spring Boot · 认证与会话"]
  J -->|"SSE 答案与引用"| W
  J <-->|"账号、历史与审计"| D[("MySQL")]
  J <-->|"gRPC · TLS + HMAC"| P["Python · 文档与检索"]
  P <-->|"文档向量与可选偏好"| Q[("Qdrant")]
  P <-->|"文本向量化"| V["Embedding 服务"]
  P <-->|"携带检索结果生成回答"| M["语言模型"]
```

- **入库** · 管理员上传文档，Python 解析、分块并生成向量。处理成功后，问答流程才能检索该文档。详见[入库流程图](docs/diagrams/p05-ingest-flow.svg)。
- **问答** · Java 校验会话归属，读取最近两组已完成的有效问答。Python 结合当前问题和可识别的历史主题检索，结果经 Java 流式返回浏览器。详见 [SSE 事件](docs/api/chat-sse.md)和 [gRPC 契约](proto/rag_service.proto)。
- **维护** · 前端在 [web](web/)，业务服务在 [java-service](java-service/)，检索和生成在 [python-rag](python-rag/)。模型清单见 [config/models.yaml](config/models.yaml)。

## 本地联调

以下使用 Linux 或 WSL 的 Bash 环境。准备 JDK 21、Maven、Python 3.11、Node.js 20、Make、OpenSSL、`nc` 和 Docker Compose v2。每段命令都从仓库根目录运行。

### 1. 准备依赖和开发证书

```bash
test -f .env || cp .env.example .env
bash scripts/gen-dev-certs.sh
make -C python-rag deps
make -C python-rag proto
npm --prefix web ci
```

按 [.env.example](.env.example) 填写根目录的 `.env`。密钥、证书和实际账号仅保留在本机。开发脚本会加载该文件，路径请写成实际绝对路径。

| 配置 | 本地联调要点 |
| --- | --- |
| 数据库 | 设置 `MYSQL_ROOT_PASSWORD`、`MYSQL_DATABASE`、`JAVA_DB_USER`、`JAVA_DB_PASSWORD`。确认 `JAVA_DB_URL` 的库名一致。 |
| 认证与通信 | 分别生成独立的 `JWT_SECRET` 和 `HMAC_SECRET`，例如每次执行 `openssl rand -hex 32`。Java 与 Python 共用同一组 HMAC 密钥标识和密钥。 |
| 证书 | `RAG_TLS_CA_PATH`、`GRPC_TLS_CERT_PATH`、`GRPC_TLS_KEY_PATH` 分别指向 `deploy/certs/` 下的 `ca.crt`、`server.crt`、`server.key`。 |
| 模型 | 填写 `EMBEDDING_*` 和 `LLM_*` 的服务地址、模型与密钥。按模板使用 DashScope 时还要填写 `EMBEDDING_WORKSPACE_ID`。将 `MODELS_CONFIG_PATH` 指向仓库的 `config/models.yaml`。 |
| 初始管理员 | 在本地配置中显式设置 `P08_ADMIN_USERNAME`、`P08_ADMIN_PASSWORD`。开发脚本会把引导账号信息打印到终端，请勿分享终端记录。邮箱验证码登录另需启用并配置邮件服务。 |
| 可选长期记忆 | 两端配置同一份 `MEMORY_GATEWAY_TOKEN`，至少 32 位可见 ASCII 随机字符。偏好集合和手册集合应使用不同名称。 |

### 2. 启动服务并导入手册

```bash
docker compose -f docker-compose.java.yml up -d mysql
docker compose -f docker-compose.python.yml up -d qdrant
bash scripts/db-migrate.sh --apply
bash scripts/dev-up.sh
```

根目录两份 Compose 文件分别启动 MySQL 和 Qdrant。开发脚本启动 Python gRPC、Java 和前端，日志写入 `.dev-logs/`。按 Ctrl+C 可停止开发脚本管理的进程，Compose 容器单独管理。

1. 用管理员账号进入[文档管理](http://127.0.0.1:5173/admin/documents)，上传 [学生手册.md](学生手册.md)。
2. 确认状态为 `SUCCESS` 且分块数大于零。进入[问答页](http://127.0.0.1:5173/chat)，试问开头的两个问题并核对引用。
3. 需要验证跨会话偏好时，在两个会话里分别开启长期记忆。先在第一个会话中要求按要点回答，再在新会话里提问。

## 部署与维护

| 任务 | 入口 |
| --- | --- |
| 前端构建与摘录校验 | `npm --prefix web run build`、`npm --prefix web test`。摘录测试直接对照仓库手册，校验原文、章节、条款和分组。 |
| 后端测试 | `(cd java-service && mvn -B -ntp clean generate-sources test)`、`make -C python-rag test` |
| 部署环境 | [单机试用](docs/ops/single-host-trial.md) · [多机部署](docs/ops/deploy-multi-host.md) · [存储](docs/ops/storage.md) |
| GitHub Actions | [CI](.github/workflows/ci.yml) 检查主分支和 PR。[CD](.github/workflows/cd.yml) 由 `v*` 标签或手动操作触发，部署前核对[配置清单](docs/ops/cd-setup-checklist.md)。 |
| 数据库变更 | [迁移脚本](scripts/db-migrate.sh) 按文件名记录已执行的 SQL。升级已有数据库前先备份并核对迁移记录。 |

更新手册后，请分别检查后台入库文档和速查摘录。两处数据独立维护，上传新版文档不会自动改写速查页。

[前端说明](web/README.md) · [管理接口](docs/api/admin.md) · [总体设计](docs/02-总体设计.md) · [MIT 许可证](LICENSE)
