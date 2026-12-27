<div align="center">

<img src="web/public/handbook.svg" width="68" alt="">

# 华电手册助手

**从一句校园问题，找到《华北电力大学学生手册》里的具体条款。**

[项目简介](#项目简介) · [项目亮点](#项目亮点) · [技术栈](#技术栈) · [架构说明](#架构说明) · [快速启动](#快速启动) · [配置说明](#配置说明) · [部署方式](#部署方式) · [已知限制](#已知限制--待办)

</div>

![手册速查，按关键词或分类查找手册条文](docs/screenshots/handbook.webp)

## 项目简介

一句定位：**一个面向《华北电力大学学生手册》的检索增强问答系统，每个答案都必须能落到具体文件、章节与条款。**

它解决的痛点很具体：

- 手册是近 18 万字符的 Markdown，学生真正要的往往是一句话——「转专业什么时候能申请」「缓考怎么办理」；
- 直接问大模型，回答流畅但可能编造条款、混淆年级、把旧规定当现行规定；
- 直接全文搜索，需要先知道该搜什么词。

因此系统的设计目标是三条硬约束，而不是「能聊天」：

1. **有依据才回答**：先检索手册原文，再让模型基于检索结果组织语言；
2. **答不出要明说**：检索为空时返回空引用并提示「未找到直接依据」，不降级为编造；
3. **引用可核对**：每条结论标注 `[[Cn]]`，前端展开可看到文档名、章节路径、条款与原文片段。

> **本科生一般什么时候可以转专业？**
>
> 「转专业和大类专业分流工作一般在一年级结束后进行，由教务处统一组织。」
>
> —— [《华北电力大学本科生转专业和大类专业分流实施细则》第五条](学生手册.md#华北电力大学本科生转专业和大类专业分流实施细则)

接着问 **「那手续一般什么时候办完？」**：两个问题看起来相近，依据却不同。前者问工作何时开展，后者要核对[《普通本科学生学籍管理规定》第二十六条](学生手册.md#华北电力大学普通本科学生学籍管理规定2020年修订)，其中写明一般在第三学期开学后前四周内办理完毕。同一会话里，助手会从前文识别追问主题，再检索对应条文。

### 界面预览

| [登录与注册](docs/screenshots/login.webp) | [对话与引用](docs/screenshots/chat.webp) |
| --- | --- |
| ![登录页与黄色小人](docs/screenshots/login.webp) | ![转专业问答与两条展开的引用](docs/screenshots/chat.webp) |

截图取自本地浏览器，展示登录、对话与引用展开效果，引用内容节选自仓库手册。另见[手机端登录](docs/screenshots/mobile.webp)。

| 使用场景 | 入口 | 可以做什么 |
| --- | --- | --- |
| 先查条文 | `/handbook` | 免登录，按关键词搜索 4 类共 12 条精选摘录，直接查看出处。内容来自[本地摘录](web/src/excerpts.json)，不调用模型。 |
| 提问与追问 | `/chat` | 登录后检索已入库文档，流式查看答案、展开引用、切换模型或回看历史会话。 |
| 让助手记住偏好 | 对话右上角 | 新会话默认关闭长期记忆。开启后可以明确提出「请记住，以后用要点回答」；同一账号的新会话也要开启才能生效。 |
| 审核回答 | `/admin/reviews` | 管理员和审核员可查看草稿、按需核对来源、通过或驳回回答，参见[审核说明](docs/api/review.md)。 |
| 维护知识库 | `/admin/documents` | 管理员上传与检查文档、预览分块，维护违禁词，查阅问答与审计日志，查看服务健康状态。 |

**短期追问独立于长期记忆。** 关闭开关后本次会话仍可接着问；关闭只是停止在当前会话读写偏好，已保存的账号偏好会保留。详见[会话记忆说明](docs/P11-会话记忆实现说明.md)。

## 项目亮点

按代码实测整理，括号内为实现位置。

**流程与工程化**

- **契约唯一来源**：Java 与 Python 都从同一个 [`proto/rag_service.proto`](proto/rag_service.proto) 生成代码，禁止各存一份；CI 校验两侧 `protoc` 主版本一致（[`ci.yml`](.github/workflows/ci.yml)）。
- **CI 六道门禁**：模块探测、Java 单测、Python 单测、**真实双进程 TLS 握手的 e2e**、前端构建与摘录校验、`actionlint` 工作流静态检查。e2e 单独成 job 的理由写在注释里：两侧单测都绿，仍可能握手失败。
- **配置不许静默降级**：安全类配置（TLS / JWT / HMAC）缺失时服务**启动失败并报出变量名**，没有默认值可退（[`AppProperties.java`](java-service/src/main/java/com/ncepu/rag/config/AppProperties.java)、[`config.py`](python-rag/app/config.py)）。
- **`.env.example` 与配置字段同步**由 CI 校验，新增字段忘了写文档会直接红。
- 28 天（2026-11-26 ~ 2026-12-23）、188 次提交、30 个 PR 合并、7 个发版（v1.0.0 / v1.1.0 / v1.2.1 / v1.2.2 / v1.4.0 / v1.4.1 / v1.5.0）。

**gRPC 链路**

- **流式类型按业务语义选**：`Chat` 用 Server Streaming 逐句回传，`IngestDocument` 用 Client Streaming 边收边写盘（验收项要求 `-Xmx256m` 上传 10MB 文档不 OOM）。
- **TLS 不留后门**：客户端不提供明文分支，`RAG_TLS_ENABLED=false` 会让服务起不来；禁止 `InsecureTrustManagerFactory`，主机名校验保留（[`GrpcClientConfig.java`](java-service/src/main/java/com/ncepu/rag/client/GrpcClientConfig.java)）。
- **流可取消**：SSE 断开时 Java 立即 `cancel` RPC，Python 侧收到 `CancelledError` 退出生成，避免「用户关了页面，模型还在烧 token」（[`RagChatCall.java`](java-service/src/main/java/com/ncepu/rag/client/RagChatCall.java)、[`rag_service.py`](python-rag/app/rag_service.py)）。
- **错误码有运维语义**：`3001`（连不上，重试有效）与 `3004`（连上了但认证失败，重试无效）刻意分开（[`ErrorCodes.java`](java-service/src/main/java/com/ncepu/rag/common/ErrorCodes.java)）。
- **拒答与错误分离**：`RefusalReason` 独立于 `ErrorInfo`，注释写明「拒答不是错误」，避免前端和统计口径混用；`trace_id` 走 metadata 跨进程透传。

**业务实现**

- **拒答分三级**：问题层违禁词 / 超范围关键词命中即拒，不检索、不调模型；检索为空属「灰区」，返回空引用而非拒答；答案层边流边判，命中立即停止生成，流末尾再做一次全量兜底（[`pipeline.py`](python-rag/app/rag/pipeline.py)、[`guard.py`](python-rag/app/rag/guard.py)）。
- **引用标记流式剥离**：`[[Cn]]` 可能被 token 边界切开，状态机会扣住「可能是标记前缀」的尾部，流结束时丢弃未闭合的 `[[C`，保证正文不残留半截标记（[`text_stream.py`](python-rag/app/rag/text_stream.py)）。
- **追问改写不花一次模型调用**：用别名表与正则识别「那这个什么时候办」，从历史 user 轮次找主题并补「本科生/研究生」限定；**改写后的问题会再过一次 Guard**，防止夹带违禁词绕过拦截（[`context.py`](python-rag/app/rag/context.py)）。
- **时间类问题走确定性回答**：识别「什么时候/多久/截止」+「申请/办理」，直接抽含精确时间值的原文句子，命中就直出，不调 LLM。
- **长期记忆是白名单偏好，不是聊天记录**：只接受少数排版偏好，存入与取出都重新校验类型，异常 payload 不会被当成模型指令（[`memory.py`](python-rag/app/rag/memory.py)）。
- **入库顺序防数据自杀**：整篇替换是「先向量化成功、再删旧点」，向量化失败时旧文档检索仍完整（[`ingest.py`](python-rag/app/rag/ingest.py)）。
- **分块为引用服务**：块绝不跨节（否则 `section_path` 有歧义）、表格整体不切、条款只从行首定义抽取（[`chunker.py`](python-rag/app/rag/chunker.py)）。
- **会话标题异步生成 + 三级降级**：首问落库后只投递任务，立即返回 SSE；标题走「规则 → 模型 → 截断」，模型连续失败 3 次熔断 5 分钟；独立虚拟线程池 + 有界队列，队列满直接丢弃而不回压问答；写入带 CAS，绝不覆盖用户手动改的标题（[`TitleService.java`](java-service/src/main/java/com/ncepu/rag/title/TitleService.java)）。
- **僵尸 PENDING 自愈**：进程被 `kill -9` 后遗留的 `PENDING` 行，启动时用虚拟线程异步置 `ERROR`，数据库不可用只留 WARN，不拖慢启动（[`ChatPendingSweeper.java`](java-service/src/main/java/com/ncepu/rag/config/ChatPendingSweeper.java)）。

## 技术栈

| 层 | 选型 | 说明 |
| --- | --- | --- |
| 后端（业务） | Java 21 · Spring Boot 3.5.16 · Maven | 认证、会话、文档、审计、SSE 网关 |
| 并发模型 | JDK 21 虚拟线程 | `SPRING_THREADS_VIRTUAL_ENABLED=true`；SSE driver、标题生成、审计写入均显式使用 `Thread.ofVirtual()` |
| 持久层 | MyBatis-Plus · MySQL 8.0 | 15 张业务表，覆盖用户与角色、会话、消息、引用、反馈、审核、文档、官网来源、分块、违禁词、审计、邮箱验证码与每日提问额度 |
| 安全 | Spring Security + JWT（jjwt）· BCrypt | stateless，401/403 统一出口 |
| 跨语言通信 | gRPC 1.65.1（netty-shaded）· Protocol Buffers | 5 个 RPC（Chat / IngestDocument / PreviewDocument / DeleteDocument / HealthCheck），强制 TLS 和 HMAC 验签 |
| 后端（AI） | Python 3.11 · grpcio 1.62.3 · pydantic 2.8 | 解析、分块、检索、生成、边界守卫 |
| 向量库 | Qdrant 1.9.2 | collection 按向量维度自动创建，payload 建索引 |
| Embedding | DashScope `qwen3.7-text-embedding`（1024 维） | 云端默认；本地 BGE 为可选分支，一期未启用 |
| LLM | GLM-5.3-Flash / DeepSeek / Qwen（OpenAI 兼容） | 会话级切换，注册表见 [`config/models.yaml`](config/models.yaml) |
| 前端 | Vue 3.5 · Vite 5 · TypeScript 5 · vue-router · Pinia | 无 UI 组件库，样式自研 |
| 部署 | Docker Compose v2 · Nginx · 腾讯云 TCR · GitHub Actions | tag 触发发布 |
| 测试 | JUnit 5（Java）· pytest（Python）· `node --test`（前端摘录校验） | 含跨语言 e2e 脚本 |

## 架构说明

浏览器只访问 Java，不直接接触 Python。Java 负责认证、会话归属、落库与审计；Python 只负责 RAG 与模型调用。两者之间唯一的调用方式是 gRPC。

```mermaid
flowchart LR
  W["Vue 3 · Web"] -->|"本地速查"| E["精选条文 JSON"]
  W -->|"HTTP / SSE"| J["Spring Boot · 认证与会话"]
  J -->|"SSE 答案与引用"| W
  J <-->|"账号、历史与审计"| D[("MySQL")]
  J <-->|"gRPC · TLS + HMAC"| P["Python · 文档与检索"]
  P <-->|"文档向量与可选偏好"| Q[("Qdrant")]
  P <-->|"文本向量化"| V["Embedding 服务"]
  P <-->|"携带检索结果生成回答"| M["语言模型"]
```

- **入库**：管理员上传文档（Markdown / TXT / 文本型 PDF / DOCX），Java 流式算摘要后经 gRPC 发给 Python；Python 边收边写盘、校验摘要与序号，再解析、分块、向量化并写入 Qdrant。PDF / DOCX 支持原文与解析结果对照预览，详见 [P19 实现说明](docs/P19-实现说明.md)与[入库流程图](docs/diagrams/p05-ingest-flow.svg)。
- **问答**：Java 校验会话归属并加载历史，Python 只取最近两组完整问答参与追问改写；结合当前问题与可识别主题检索后，结果流式返回。详见 [SSE 事件](docs/api/chat-sse.md)与 [gRPC 契约](proto/rag_service.proto)。
- **官网导入** 管理员在「文档管理 → 官网链接」粘贴华电公开政策详情页，核对正文后确认入库。支持手动检查更新、归档历史版本和从回答引用跳转原文。参阅[操作与联调说明](docs/P24-官网政策链接导入.md)和 [P24 实现说明与分块对照](docs/P24-官网政策链接导入实现说明.md)。
- **混合检索** Java 默认 `RETRIEVAL_MODE=HYBRID`。Python 并发查询向量和 BM25，按 RRF 融合并组织条文级证据。固定题集上，完整引用目标条款的问题由纯向量基线的 36/64 提升至 64/64。参阅 [P20 混合检索](docs/P20-实现说明.md)、[P0 引用优化实现说明](docs/P0-问答准确性与引用溯源优化实现说明.md)和[问答准确性与引用溯源优化测试报告](docs/问答准确性与引用溯源优化测试报告.md)。
- **可选重排** 在混合检索后通过百炼 `qwen3.7-text-rerank` 对前 10 个候选打分，默认取前 5 个，`RERANK_ENABLED` 默认关闭；调用失败沿用融合顺序。P21 实测合计 MRR 升至 0.9226，但核心题主条款引用命中由 11/12 降至 9/12、检索 P50 由 89ms 升至 223ms，因此暂不默认启用。见 [P21 使用与评测](docs/P21-实现说明.md)。
- **维护**：前端在 [web](web/)，业务服务在 [java-service](java-service/)，检索生成在 [python-rag](python-rag/)，模型清单见 [config/models.yaml](config/models.yaml)。

### 问答主链路

```mermaid
sequenceDiagram
    autonumber
    participant B as 浏览器
    participant J as Java 网关
    participant D as MySQL
    participant P as Python RAG
    participant Q as Qdrant
    participant L as Embedding / LLM

    B->>J: POST /api/chat
    J->>D: 校验会话归属，写 USER 与 ASSISTANT(PENDING)
    J-->>B: event: started
    J->>P: gRPC Chat (TLS + HMAC)
    P->>P: Guard 校验违禁词与超范围
    alt 命中拦截
        P-->>J: REFUSAL + FINISHED
    else 通过
        P->>L: 问题向量化
        P->>Q: 向量检索 top_k
        Q-->>P: 命中分块
        alt 检索为空
            P-->>J: CITATION(空) + FINISHED
        else 有依据
            P->>L: 组装 Prompt，流式生成
            L-->>P: token 流
            P-->>J: CONTENT 帧（逐句）
            P-->>J: CITATION + FINISHED
        end
    end
    J-->>B: event: content / citation / done
    J->>D: 更新 ASSISTANT 终态并写入引用
```

补充说明：

- Java 在 `started` 之后每 15 秒发一次 `ping` 心跳；`done` 保证是末帧。
- 客户端中途断开时，Java 取消 gRPC 调用，Python 停止生成，Java 仍会收尾落库。
- 首帧 `started` 在 `prepare()` 成功后才发出；`prepare()` 失败直接返回 JSON 错误，不会进入流。

### 文档入库链路

```mermaid
sequenceDiagram
    autonumber
    participant A as 管理员
    participant J as Java 网关
    participant D as MySQL
    participant P as Python RAG
    participant Q as Qdrant
    participant L as Embedding 服务

    A->>J: POST /api/admin/documents
    J->>J: 扩展名白名单校验
    J->>D: 建记录，状态 PENDING 到 UPLOADING
    J->>P: gRPC IngestDocument（分块流式）
    P->>P: 边收边写盘，校验 sha256 与 seq
    P->>P: 按格式解析文档，按章节和条款分块
    P->>L: 批量向量化
    L-->>P: 向量
    P->>Q: 向量化成功后删旧点，再写入新点
    P-->>J: IngestResult（含分块清单）
    J->>D: 状态 SUCCESS，批量写 doc_chunk_meta
    J-->>A: 上传结果与分块数
```

校验点：`doc_chunk_meta` 行数、`IngestResult.chunk_count`、Qdrant 中该 `doc_id` 的点数三者必须相等。任一协议校验失败（摘要不符、序号断档、流被截断）返回 `FAILED_PRECONDITION` 并清理半成品文件。

### 会话标题生成（异步）

标题**不在 SSE 流里**生成。首问落库成功后（判定条件：`title_source=AUTO` 且标题为空或仍为「新会话」），`prepare()` 只投递一个任务就立刻返回，标题由独立的虚拟线程池调本地 `titler` 模型生成，失败逐级降级，任何一环出问题都不影响问答本身。

```mermaid
sequenceDiagram
    autonumber
    participant B as 浏览器
    participant J as Java 网关
    participant D as MySQL
    participant T as 标题服务
    participant M as titler 模型

    B->>J: POST /api/chat（会话首问）
    J->>D: 落库 USER 与 ASSISTANT(PENDING)
    J->>T: submit(sessionId, question)
    Note over J: 立即返回，不等待标题
    J-->>B: event: started
    T->>D: 读会话，确认 title_source 为 AUTO
    T->>T: Level 1 规则匹配实体与意图
    alt 规则命中
        T->>D: CAS 写入规则标题
    else 规则未命中且未熔断
        T->>M: POST /chat/completions（默认 12s 超时）
        alt 结果合规
            T->>D: CAS 写入模型标题
        else 超时、失败或不合规
            T->>D: CAS 写入截断标题
        end
    else 熔断中
        T->>D: CAS 写入截断标题
    end
    Note over B: 下次刷新会话列表可见新标题
```

**三级降级策略**

| 级别 | 实现 | 触发条件 | 失败后果 |
| --- | --- | --- | --- |
| Level 1 规则 | [`TitleRules.suggest`](java-service/src/main/java/com/ncepu/rag/title/TitleRules.java) 识别完整的简单问法，保留“能否”“是否” | 实体与问法完整匹配、单独的长实体或可完整改写的简短是非问句 | 返回 `null`，进入 Level 2 |
| Level 2 模型 | 调 OpenAI 兼容 `/chat/completions`，仅发用户首问，由模型服务端配置[会话标题提示词](docs/design/titler-prompt.md)，`temperature=0`、`max_tokens=24` | 规则未命中且熔断器闭合 | 超时 / 非 2xx / 结果不合规 → 记一次失败，进入 Level 3 |
| Level 3 截断 | `TitleRules.fallback` 按码点截取首问前 N 字 | 前两级都未产出 | 兜底必有标题 |

**稳健性设计**

- **不阻塞问答**：独立线程池（默认 2 个虚拟线程、200 有界队列），拒绝策略是打印 WARN 并丢弃，**绝不回压到 SSE 请求线程**。
- **端点自适配**：`baseUrl` 已带 `/v1` 就直连；否则先试 `/v1/chat/completions`，404 再退回 `/chat/completions`，Ollama 与常见网关都能用。
- **响应自适配**：同时解析 OpenAI 的 `choices[0].message.content` 与 Ollama 原生的 `response`。
- **熔断**：模型连续失败 3 次后停用 5 分钟，期间只走规则与截断，避免每个会话都白等一次超时。
- **结果清洗**：去掉「请问/我想问一下」等客套前缀、语气词与包裹符号，超长按码点截断，最多 16 字（配置上限 32）。
- **不覆盖用户标题**：写入条件恒为 `title_source='AUTO'` + 旧标题匹配（CAS）；用户手动改名后置为 `USER`，自动生成直接跳过。
- **不打乱列表顺序**：更新标题时显式 `updated_at = updated_at`，改标题不会把会话顶到列表最前。

## 目录结构

```text
student-rag/
├── java-service/                 Java 21 业务网关
│   └── src/main/java/com/ncepu/rag/
│       ├── controller/           REST + SSE 入口（admin/ 为管理端）
│       ├── service/              会话、文档、认证、审计、标题
│       ├── sse/                  SSE 桥接（虚拟线程 + 心跳）
│       ├── client/               gRPC 客户端与 Channel 配置
│       ├── security/             JWT 过滤器与当前用户
│       ├── entity/ mapper/       MyBatis-Plus 实体与映射
│       └── config/               配置绑定、线程池、启动清理
├── python-rag/                   Python 3.11 RAG 服务
│   └── app/
│       ├── rag/                  解析、分块、检索、生成、守卫、记忆
│       ├── models/               LLM 供应商与模型注册表
│       ├── store/                Qdrant 存储与长期偏好
│       ├── skills/               Skill 提示词与边界配置
│       └── __main__.py           gRPC 服务启动入口
├── web/                          Vue 3 前端
│   └── src/
│       ├── views/                手册速查、对话、管理后台
│       ├── components/           对话与登录组件
│       ├── api/                  REST 与 SSE 客户端
│       └── excerpts.json         手册速查摘录
├── proto/rag_service.proto       gRPC 契约（唯一来源）
├── config/models.yaml            LLM 注册表
├── deploy/                       部署编排与多机说明（证书不入库）
├── scripts/                      本地联调与验证脚本
├── docs/                         设计与实现文档
│   ├── api/                      REST 与 SSE 接口文档
│   ├── ops/                      部署与排错手册
│   └── screenshots/              界面截图
└── .github/workflows/            CI / CD
```

## 快速启动

### 只看界面与手册速查

装好 Git 与 Node.js 20 即可，不需要后端。

```bash
cd web
npm ci
npm run dev -- --host 127.0.0.1
```

打开 [手册速查](http://127.0.0.1:5173/handbook)，输入「缓考」，展开结果核对第十九条。速查页免登录，内容来自[本地摘录](web/src/excerpts.json)（4 类共 12 条），不调用模型。根路径 `/` 仍进入 `/chat`，未登录时跳转登录页。

### 完整本地联调

使用 Linux 或 WSL 的 Bash 环境。准备 JDK 21、Maven、Python 3.11、Node.js 20、Make、OpenSSL、`nc` 和 Docker Compose v2。以下命令都从仓库根目录执行。

**1. 准备依赖与开发证书**

```bash
test -f .env || cp .env.example .env
bash scripts/gen-dev-certs.sh
make -C python-rag deps
make -C python-rag proto
npm --prefix web ci
```

按 [.env.example](.env.example) 填写根目录 `.env`，密钥、证书与实际账号只保留在本机。

**2. 启动依赖、迁移数据库、拉起服务**

```bash
docker compose -f docker-compose.java.yml up -d mysql
docker compose -f docker-compose.python.yml up -d qdrant
bash scripts/db-migrate.sh --apply
bash scripts/dev-up.sh
```

两份 Compose 文件分别启动 MySQL 与 Qdrant；`dev-up.sh` 启动 Python gRPC、Java 与前端，日志写入 `.dev-logs/`。按 Ctrl+C 停止脚本管理的进程，Compose 容器单独管理。

**使用本机 MySQL** 时，跳过启动 MySQL 容器的命令，将上面的 `--apply` 换成以下命令。先建好目标库并确认根目录 `.env` 的 `JAVA_DB_URL`、`JAVA_DB_USER`、`JAVA_DB_PASSWORD` 指向有建表和修改表权限的本地账号。

```bash
bash scripts/db-migrate.sh --local
```

本机模式只连接 `127.0.0.1` 或 `localhost`。脚本按文件名顺序执行 [db 目录](java-service/src/main/resources/db) 下未登记的 SQL，成功后写入 `schema_migration`。首次接入手工建过表的库时，由各 SQL 检查已有结构。失败时脚本停止，修复后重跑会跳过已登记文件。

P17 的 [每日提问额度迁移](java-service/src/main/resources/db/p17_daily_quota.sql) 会随上述命令执行。详见 [P17 实现说明](docs/P17-实现说明.md)。

P18 启动前需执行 [文档删除迁移](java-service/src/main/resources/db/p18_document_delete.sql)。迁移脚本会自动发现它。本机 MySQL 操作及异常恢复见 [P18 实现说明](docs/P18-实现说明.md)。

P19 启动前执行 [MIME 扩容迁移](java-service/src/main/resources/db/p19_document_preview.sql)，更新 Python 和 Web 依赖并重新生成协议桩。旧环境检查 `UPLOAD_ALLOWED_EXT=md,txt,pdf,docx`。详见 [P19 实现说明](docs/P19-实现说明.md)。

P24 启动前通过上述命令执行[官网来源迁移](java-service/src/main/resources/db/p24_web_source.sql)。问答会读取官网当前版本清单，即使尚未导入网页也需要该表。Java 和 Python 须按同一份协议重新生成 gRPC 代码并配套更新，详见 [P24 说明](docs/P24-官网政策链接导入.md)。

启动新版 Java 前按上述步骤执行[回答审核迁移](java-service/src/main/resources/db/p25_answer_review.sql)。即使沿用默认直发模式，也需给消息表补上审核策略字段。

**3. 导入手册并验证**

1. 用管理员账号进入[文档管理](http://127.0.0.1:5173/admin/documents)，上传 [学生手册.md](学生手册.md)；
2. 确认状态为 `SUCCESS` 且分块数大于零，进入[问答页](http://127.0.0.1:5173/chat)试问开头两个问题并核对引用；
3. 验证跨会话偏好时，在两个会话里分别开启长期记忆：先在第一个会话要求「用要点回答」，再在新会话提问。

> Vite 将 `/api` 代理到本机 `8080`。直连后端时需让 `CORS_ALLOWED_ORIGINS` 与前端地址一致。

## 配置说明

`.env` 不入 Git；Secret 类值留空，由部署环境注入。**必填项缺失时两个服务都会启动失败并报出变量名**，不存在静默默认值。

### 关键开关

| 变量 | 默认 | 作用 |
| --- | --- | --- |
| `RAG_TLS_ENABLED` | `true` | 必须为 `true`；关闭会导致服务启动失败，代码中没有明文分支 |
| `SPRING_THREADS_VIRTUAL_ENABLED` | `true` | 请求线程使用虚拟线程 |
| `MEMORY_GATEWAY_TOKEN` | 空 | 留空即关闭长期记忆；启用时 Java 与 Python 填同一份 ≥32 位随机串 |
| `AUTH_EMAIL_ENABLED` | `false` | 关闭时邮箱验证码接口返回参数错误 |
| `AVATAR_STORAGE` | `local` | 切 `oss` 时读取 `OSS_*` 配置 |
| `TITLE_ENABLED` | `true` | 会话标题自动生成；失败自动降级为规则截断 |
| `RETRIEVAL_MODE` | `HYBRID` | Java 选择混合检索或纯向量 `VECTOR`，修改后重启 Java |
| `POLICY_ALLOWED_HOSTS` | 见 [.env.example](.env.example) | 导入官网及跳转原文允许的华电主机名，逗号分隔、精确匹配。修改后重启 Java |
| `BM25_ENABLED` | `true` | Python 后台维护内存快照，关闭时使用纯向量 |
| `RERANK_ENABLED` | `false` | Python 重排开关，启用需配置独立的 `RERANK_API_KEY` 和对应工作空间 |
| `RETRIEVAL_MIN_SCORE` | `0` | 仅过滤向量相似度，非正值关闭 |
| `UPLOAD_ALLOWED_EXT` | `md,txt,pdf,docx` | 扩展名白名单；不在名单内的文件不会发出 gRPC 调用 |

### 变量清单

**数据库与认证（Java）**

| 变量 | 说明 |
| --- | --- |
| `JAVA_DB_URL` / `JAVA_DB_USER` / `JAVA_DB_PASSWORD` | MySQL 连接；库名需与 `MYSQL_DATABASE` 一致 |
| `JWT_SECRET` / `JWT_EXPIRE_SECONDS` | JWT 签名密钥与有效期（默认 7200 秒） |
| `JWT_BLACKLIST_ENABLED` | 默认关闭 |

**内部通信与证书**

| 变量 | 说明 |
| --- | --- |
| `RAG_HOST` / `RAG_PORT` | Python 服务地址，默认 `127.0.0.1:50051` |
| `RAG_TLS_CA_PATH` | Java 侧信任的 CA 证书 |
| `RAG_TLS_OVERRIDE_AUTHORITY` | 用 IP 连接只签域名的证书时填写 |
| `GRPC_TLS_CERT_PATH` / `GRPC_TLS_KEY_PATH` | Python 侧服务端证书与私钥 |
| `HMAC_KEY_ID` / `HMAC_SECRET` | P16 两端必填且一致，见 [签名契约与本地联调](docs/ops/hmac.md) |
| `HMAC_CLOCK_SKEW_SECONDS` / `NONCE_CACHE_MAX` | 允许时钟偏差（默认 60 秒）及 Python 单进程 nonce 容量（默认 20000 条） |
| `RAG_CHAT_TIMEOUT_MS` / `RAG_INGEST_TIMEOUT_MS` | 问答与入库超时，默认 180s / 300s |

**检索与分块（Python）**

| 变量 | 默认 | 说明 |
| --- | --- | --- |
| `RETRIEVAL_TOP_K` / `RETRIEVAL_MAX_TOP_K` | 5 / 10 | 检索条数与上限，超限会被夹紧 |
| `PROMPT_BUDGET_TOKENS` | 8000 | Prompt 预算；按分数丢弃低分块 |
| `CHUNK_TARGET_TOKENS` / `CHUNK_MAX_TOKENS` | 400 / 600 | 分块目标与上限 |
| `CHUNK_OVERLAP_TOKENS` / `CHUNK_MIN_TOKENS` | 80 / 60 | 同节重叠与尾块合并阈值 |
| `CITATION_SNIPPET_LENGTH` | 200 | 引用片段长度，优先在句末截断 |

**向量与模型**

| 变量 | 说明 |
| --- | --- |
| `QDRANT_URL` / `QDRANT_API_KEY` / `QDRANT_COLLECTION` | 向量库连接与集合名 |
| `MEMORY_COLLECTION` | 长期偏好集合，必须与 `QDRANT_COLLECTION` 不同 |
| `EMBEDDING_PROVIDER` / `EMBEDDING_BASE_URL` / `EMBEDDING_API_KEY` / `EMBEDDING_MODEL` | 向量化服务 |
| `EMBEDDING_DIMENSION` | 默认 1024；换模型必须同时重建 collection |
| `EMBEDDING_WORKSPACE_ID` | DashScope 业务空间 ID，**必填** |
| `LLM_PROVIDER` / `LLM_BASE_URL` / `LLM_API_KEY` / `LLM_MODEL` | 通用模型配置 |
| `LLM_TIMEOUT_CONNECT` / `LLM_TIMEOUT_FIRST_TOKEN` / `LLM_TIMEOUT_TOTAL` | 三段超时 |
| `MODELS_CONFIG_PATH` | 模型注册表路径，默认 `config/models.yaml` |

**上传与每日提问额度**

| 变量 | 默认 | 说明 |
| --- | --- | --- |
| `UPLOAD_MAX_BYTES` | 10485760 | 单文件上限 |
| `UPLOAD_MAX_REQUEST_BYTES` | 20971520 | Java multipart 总上限，必须大于单文件上限 |
| `NGINX_CLIENT_MAX_BODY_SIZE` | `18m` | Web 容器的 Nginx 对 `/api/` 请求体的上限，含 multipart 开销 |
| `UPLOAD_CHUNK_BYTES` | 524288 | gRPC 分块大小 |
| `SSE_TIMEOUT_MS` / `SSE_HEARTBEAT_MS` | 180000 / 15000 | SSE 超时与心跳 |
| `ANSWER_REVIEW_MODE` | 0 | 0 直发，1 人工审核。Java 每 5 秒检查一次 .env，只对新问题生效。[审核接口和热更新](docs/api/review.md) |
| `CHAT_DAILY_QUOTA_ENABLED` / `CHAT_DAILY_QUOTA_LIMIT` | `true` / 30 | 按账号限制每日提问次数，跨会话和模型共享 |
| `CHAT_DAILY_QUOTA_TIMEZONE` / `CHAT_DAILY_QUOTA_ADMIN_EXEMPT` | `Asia/Shanghai` / `true` | 自然日时区与管理员豁免 |

**会话标题（Java）**

| 变量 | 代码默认 | 说明 |
| --- | --- | --- |
| `TITLE_ENABLED` | `true` | 总开关；关闭后只走规则与截断，不调模型 |
| `TITLE_BASE_URL` | `http://127.0.0.1:11434` | titler 服务地址，可写带或不带 `/v1` 的形式 |
| `TITLE_MODEL` | `titler` | 模型名 |
| `TITLE_API_KEY` | 空 | 留空时不发送 `Authorization` 头 |
| `TITLE_CONCURRENCY` | `2` | 并发生成上限（`.env.example` 示例为 8） |
| `TITLE_QUEUE_SIZE` | `200` | 有界队列长度，满则丢弃本次生成 |
| `TITLE_TIMEOUT_MS` | `12000` | 标题模型单次请求超时（毫秒） |
| `TITLE_MAX_CHARS` | `16` | 标题最大字符数，代码内部上限 32 |

## 部署方式

### CI

[`ci.yml`](.github/workflows/ci.yml) 在推送到主分支与所有 PR 时运行：

| Job | 内容 |
| --- | --- |
| 探测模块 | 判断各目录是否存在，缺失则跳过对应 job |
| Java 业务服务 | JDK 21 + 生成 proto + 编译 + 单测 |
| Python RAG 服务 | Python 3.11 + 依赖 + `.env.example` 字段同步校验 + proto 版本一致 + pytest |
| 端到端 | 真实拉起两个进程，跑 TLS 握手、帧序列与断线降级 |
| 前端 | 类型检查 + 构建 + 摘录校验 |
| 工作流静态检查 | `actionlint` + composite action 可解析 |

失败时上传测试报告与日志；同一分支的新提交会取消上一次未跑完的任务。

### CD

参见 [CD 自动部署流水线优化](docs/cd自动部署流水线优化.md)，包含 v1.3.0 和 v1.4.0 实测耗时、镜像分层与缓存排查步骤。

[`cd.yml`](.github/workflows/cd.yml) 仅由 `v*` 标签或手动触发：

1. **build**：按目标并行构建镜像，推送腾讯云 TCR。发布 tag 构建全部，手动选择 Python 只构建 Python，Java 和 Web 同机配套构建。指定已有 `image_tag` 时跳过构建；
2. **deploy-python**：同步 compose、幂等建共享网络、拉取镜像（重试 3 次）、重建容器、探活 `50051`；
3. **deploy-java**：同步 compose / SQL / 迁移脚本，**先执行数据库迁移再启动应用**，轮询 `curl /api/health` 后校验页面。

部署要点：

- 镜像仅在发布时按需构建。各阶段的排查方法见[镜像缓存与耗时](docs/ops/deploy-multi-host.md#镜像缓存与耗时)。
- 服务器目录需预先创建：`/opt/student-rag/python/{certs,storage/documents}`、`/opt/student-rag/java/{certs,storage/avatars,db}`；
- `storage` 是 bind mount，容器内为非 root 用户：Python 目录属主 `10002`，Java 目录属主 `10001`；
- CI 的 `rsync` **不建目录、不删文件**（曾因 `--delete` 删掉 `.env`，已永久移除）；
- 数据库变更由 [`scripts/db-migrate.sh`](scripts/db-migrate.sh) 按文件名记录已执行 SQL，升级前先备份并核对迁移记录。

| 任务 | 入口 |
| --- | --- |
| 部署环境 | [单机试用](docs/ops/single-host-trial.md) · [多机部署](docs/ops/deploy-multi-host.md) · [存储](docs/ops/storage.md) |
| CD 填写清单 | [cd-setup-checklist.md](docs/ops/cd-setup-checklist.md) |
| 故障排查 | [部署踩坑文档](docs/部署踩坑文档.md) · [排错手册](docs/ops/部署排错手册.md) |

## 开发规范

以下是仓库实际采用的流程，以及尚未建立、但建议补齐的部分。

**分支**

- 长期分支为 `main`；功能分支按开发者命名（历史上有 `hanin`、`lkh`），完成一个功能后合并回 `main`；
- 功能分支合入前会主动 `Merge main into <branch>` 反向同步，减少最终冲突。

**提交**

- 采用 Conventional Commits 前缀：`feat:`、`fix:`、`docs:`、`chore:`、`refactor:`；描述可用中文；
- 提交信息应说明「改了什么、为什么」，例如 `fix(cd): 不再自动建目录、彻底移除 rsync --delete`；
- 一个提交只做一件事；配置格式错误、文档补充等小修也应单独提交，便于回溯。

**PR**

- 一个功能或一组关联修复对应一个 PR，标题与提交信息同风格；
- PR 应包含：改动范围、验证方式（跑了哪些测试 / 如何手工验证）、对现有行为的影响；
- 涉及配置、部署、接口契约的改动，必须同步 `.env.example` 与 `docs/`。
- 每次改库必须同步在 [db 目录](java-service/src/main/resources/db) 新增可重复执行的 `.sql` 迁移。已登记的文件不会重跑，后续修正需使用新文件名。

**待补齐（当前缺失）**

- 仓库暂无 `CONTRIBUTING.md` 与 `CODEOWNERS`，PR 目前为作者自合并，没有交叉 review 环节；
- 建议为 `main` 开启分支保护（至少要求 1 次 approve + CI 通过），并把上述规范固化进 `CONTRIBUTING.md`。

## 已知限制 & 待办

> P16~P21 已接入服务间认证、每日额度、文档删除、PDF/DOCX 解析、混合检索与可选重排。以下限制按仓库代码记录，线上版本单独核对。

### P0 · 影响对外描述或正确性

| 项 | 现状 | 证据 |
| --- | --- | --- |
| nonce 缓存 | 仅在 Python 单进程生命周期内生效，重启会清空，多进程间不共享 | [P16 说明](docs/ops/hmac.md) |
| 文档删除 | **P18 已完成本地联调**。保留文档行和历史引用，清理向量、原文件与分块清单，删除失败可手动重试；删除失败且向量尚存时仍可能命中检索 | [P18 实现说明](docs/P18-实现说明.md) |
| 提问额度 | 每日次数已实现，暂缓通用分钟限流，原验证码冷却和窗口限制保留 | [P17 实现说明](docs/P17-实现说明.md) |
| 客户端 mTLS | 当前是**单向 TLS**：Java 校验服务端证书，Python 不校验客户端证书 | [`GrpcClientConfig.java`](java-service/src/main/java/com/ncepu/rag/client/GrpcClientConfig.java)、[`__main__.py`](python-rag/app/__main__.py) |
| 作者身份 | 提交历史含 5 个 author 身份，其中两个对应同一人不同设备（`LKH-Arch` 与 `LAPTOP-...\ASUS` 的邮箱仅差一个点） | `git log` 提交记录 |

### P1 · 功能缺口（已明确延后）

| 项 | 说明 |
| --- | --- |
| 文档格式 | 每次一份 Markdown、TXT、文本型 PDF、DOCX 或一个官网静态详情页。拒绝扫描和混合扫描件，网页附件须单独上传 |
| 检索策略 | BM25 快照适用于单进程、低频写入。Qwen 重排默认关闭，启用后候选分块会提交给云端重排服务；P21 实测核心题主条款引用命中未同步提升，见 [P21 使用与评测](docs/P21-实现说明.md) |
| 权限模型 | 检索前按官网政策的发布状态过滤。尚无按用户或角色区分的文档级 ACL |
| 网络隔离 | 未引入 WireGuard / 私有网络 |
| 运维 | 无监控告警、无 Redis Streams、无 K8s 部署；`HealthCheck` 当前固定返回 `healthy=true` 且 `dependencies` 为空，不探测下游依赖 |
| 回答审核 | 已支持人工审核与配置热生效。本地 AI 审核（模式 2）暂未开放 |
| 前端 UI 库 | 详细设计提到 Element Plus，**实际未使用**（`web/package.json` 无该依赖，样式自研） |

### 建议的下一步

1. 在手册版本或检索参数变化时复跑 [P21 三组评测](docs/P21-实现说明.md)，核对退化样例。
2. 统一 git author 身份，补 `CONTRIBUTING.md` 与 `CODEOWNERS`。

更新手册后，请分别检查后台入库文档和速查摘录：两处数据独立维护，上传新版文档不会自动改写速查页。

## 许可证

[MIT](LICENSE)

---

[前端说明](web/README.md) · [管理接口](docs/api/admin.md) · [SSE 接口](docs/api/chat-sse.md) · [总体设计](docs/02-总体设计.md) · [详细设计](docs/03-详细设计技术方案.md) · [开发排期](docs/04-开发排期表.md)
