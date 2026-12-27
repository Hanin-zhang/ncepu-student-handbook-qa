# 回答审核与配置热更新

## 使用方法

Java 启动前按现有流程执行 `bash scripts/db-migrate.sh --local`。迁移 [p25_answer_review.sql](../../java-service/src/main/resources/db/p25_answer_review.sql) 为存量消息补上策略字段并创建审核表。直发模式也需要该迁移。

在项目根目录 `.env` 里只保留一行审核开关。默认值如下。

```dotenv
ANSWER_REVIEW_MODE=0
```

| 值 | 新问题如何处理 |
|---|---|
| `0` | 默认按已有 SSE 协议实时返回正文与引用。 |
| `1` | 所有成功生成的回答先交人工审核，包括直接作答和无引用的非空回答。学生只看到等待提示。 |
| `2` | 为本地 AI 审核预留，本期不接受此值。 |

Java 统一决定是否放行。前端不接收模式覆盖参数，Python 仍按原有检索和生成协议工作。领域边界、违禁词等现有检查始终生效，明确拒答和系统错误直接返回。

切换到 `1` 后等约 5 秒，使用 ADMIN 或 REVIEWER 账号进入「管理后台 → 回答审核」(`/admin/reviews`)。工作台每 15 秒自动刷新，可点击「刷新」立即查看 Java 当前生效的模式。选择一项待审回答，对照引用，点击「查看原始分块」读取原文。确认无误后选择「通过并发送」，或填写内部意见后驳回。待审任务长期保留，不会因等待过久或切回 `0` 自动通过。

## 文件读取规则

- 从仓库根目录或 `java-service/` 启动时，默认读根目录的 `.env`。其他目录可在启动 Java 前设置 `ANSWER_REVIEW_FILE` 为文件绝对路径。该路径本身在启动时确定。
- Spring 用 `ANSWER_REVIEW_MODE` 初始化，未配置时默认 `0`。文件内存在有效配置时以文件为准。启动时显式配置非法、重复或指定文件不可读会报错。
- 运行中 Spring 每 5 秒重新打开文件，只解析这个键，支持引号、行尾注释和 `export`。读取失败、重复、非法或已配置的键被删除时，沿用最近一次有效值，日志和工作台会提示异常。修复后自动恢复。切换只影响下一批受理的新问题。
- Compose 使用 Java 主机的 `.env`，只读挂载到 `/app/review.env`。应确保容器用户 UID 10001 有读取权限。单文件挂载时请原地写入，使用替换文件的编辑方式可能让容器继续读旧文件。修改后可在工作台核对实际生效值。每个 Java 实例独立读文件。

## 消息与任务

| 发生的事件 | 学生消息 `chat_message.status` | 审核任务 `chat_review.status` | 学生可见内容 |
|---|---|---|---|
| 受理问题 | `PENDING` | 无 | 生成中 |
| 直发成功 | `OK` | 无 | 实时正文及引用 |
| 草稿提交成功 | `REVIEWING` | `WAITING` | 等待提示 |
| 通过 | `OK` | `APPROVED` | 完整正文和引用 |
| 人工驳回 | `REFUSED` | `REJECTED` | 统一提示，原因码 `REVIEW_REJECTED` |
| 系统拒答或失败 | `REFUSED` 或 `ERROR` | 无 | 既有拒答或错误提示 |

1. `ChatService.prepare` 沿用原有受理和配额短事务，把本次模式写入助手消息的 `review_mode`，并固定到请求上下文。生成途中修改开关不会改变本次结果。
2. `SseStreamBridge` 在发送事件前截住人工审核模式下的正文与引用。草稿、标准引用元数据和摘要保存在 `chat_review`，同时把助手消息转为 `REVIEWING`。两步在同一个事务内完成。事务提交后才发 `review_pending` 并结束 SSE，不为人工等待占用长连接。提交失败走 `REVIEW_FAILED` 错误收尾。
3. 审核时按消息 ID、`WAITING` 和版本号条件更新。通过前检查引用文档仍为 `SUCCESS`，官网来源仍为现行版。来源已撤下或被替换时事务回滚，可驳回并请学生重新提问。通过后沿用既有消息、引用表与历史展示逻辑。驳回只将统一文案写入学生消息。
4. 操作人、时间、意见和结果在审核事务内保存。既有审计服务另记 `ANSWER_REVIEW`，不写草稿和意见。学生逻辑删除会话后，任务与引用入口不再可用，存量记录随会话保留。
5. 同一 trace 重试只回放当前状态，不重新生成或扣次。审核通过和驳回均不再次扣次，驳回与原拒答一样消耗一次。系统错误按原逻辑退次。已有僵尸消息清理只处理 `PENDING`，不会清理 `REVIEWING`。后续多轮上下文仅使用 `OK` 的问答。

## HTTP 接口

复用现有登录凭证和 `{code, data, message, traceId}` 响应。消息和会话 ID 在 JSON 中使用字符串。以下审核接口只允许 ADMIN、REVIEWER 访问。

| 请求 | 说明 |
|---|---|
| `GET /api/reviews?status=WAITING&page=1&size=20` | 支持 `WAITING`、`APPROVED`、`REJECTED`，每页 1 至 100 条。待审按最早提交优先，历史按最近处理优先。 |
| `GET /api/reviews/{messageId}` | 返回 `item`、`answer`、`citations`，引用格式与聊天一致，只有摘要和定位信息。 |
| `POST /api/reviews/{messageId}/decision` | 提交 `approve`、详情中的 `version` 和可选 `reason`。驳回必须填写非空意见，最多 512 字。成功返回 HTTP 200。 |

列表结果包括 `mode`、`configWarning`、`tasks`（现有分页结构）和 `stats`。统计中 `waiting` 为所有待审数量，`approved`、`rejected` 和 `averageSeconds` 按数据库当日已处理任务计算，耗时从入队算到处理完成。无已完成任务时平均值为空。

驳回请求示例

```json
{"approve":false,"version":1,"reason":"草稿采用的申请期限与手册条款不一致"}
```

参数无效返回 400，权限不足返回 403，任务不可见返回 404。版本冲突、任务已处理、会话已删除或来源不可用导致的审批冲突返回 409。客户端按提示刷新，不自动重试审批。

### 按需核对原文

复用 [文档分块接口](admin.md)。工作台只有点击原始分块时才发送请求。

```http
GET /api/admin/documents/{docId}/chunks/{chunkIndex}?review={messageId}
```

ADMIN 可继续省略 `review`。REVIEWER 只能读取任务引用中匹配的文档 ID 和分块序号，无法列出所有文档。原始正文不进入审核表，也不随任务列表或详情批量传输。若原文已删除，不会回退到新版同位置的其他文字。

### 学生端查询

见 [SSE 事件](chat-sse.md)。收到 `review_pending` 后，在当前页面对 `GET /api/sessions/{sessionId}/answers?ids=12,18` 发起查询。每次最多 50 个 ID，只返回本人在该会话的助手消息，结构与历史一致。开始间隔 5 秒，逐步增加到 15 秒，隐藏页面暂停，恢复时立即检查。切换会话会丢弃旧响应。重进页面从普通会话历史恢复待审消息。

## 本地验证

- `ReviewPolicyTest` 验证配置热生效、异常保留和恢复。`ChatServiceTest`、`SseStreamBridgeTest` 验证请求策略固定、入队时序、拒答及异常时草稿隔离。
- 在已迁移的本机独立测试库设置 `P25_MYSQL_DB`、`P25_MYSQL_USER`、`P25_MYSQL_PASSWORD`，非默认端口另设 `P25_MYSQL_PORT`。运行 `mvn -f java-service/pom.xml -Dtest=ReviewMySqlIT test` 可复测并发审批及审计、撤下原文回滚、驳回信息隔离和会话删除。
- 联调通过本地 Java、Python、内存 Qdrant 和 MySQL 8.0，向量及生成使用固定测试实现。浏览器以学生、审核员和管理员分别验证等待后刷新、按需读取分块、通过、驳回、历史记录和移动端布局。
