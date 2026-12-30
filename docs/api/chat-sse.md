# `/api/chat` SSE 契约

> 本文件是 P09 / P11 共用的**字段级**契约。前端只能按这里解析，不要从代码猜字段。
> 原型：`docs/02-总体设计.md` R-08、`docs/03-详细设计技术方案.md` §3.5。

## 1. 基本约定

| 项 | 值 |
|---|---|
| 方法 / 路径 | `POST /api/chat` |
| 权限 | 登录（`Authorization: Bearer <JWT>`） |
| 请求 Content-Type | `application/json` |
| 响应 Content-Type | `text/event-stream` |
| 响应头 | `Cache-Control: no-cache`、`X-Accel-Buffering: no`、`X-Trace-Id: <生效 trace>` |
| 客户端实现 | **必须** `fetch` + `ReadableStream`，不能用 `EventSource`（带不了 Authorization） |

请求体：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `sessionId` | string | 是 | 字符串形式的 BIGINT；先用 R-05 创建 |
| `question` | string | 是 | trim 后非空；上限 `CHAT_QUESTION_MAX_LEN`（默认 500，按码点） |

**不接收 `modelId`**：模型是会话级选择（`chat_session.model_id`），提问时临时指定一期不支持。

## 2. 流建立之前的错误（JSON）

`prepare` 阶段的失败**不返回 SSE**，而是普通 JSON：`{code,data,message,traceId}`。

| 场景 | HTTP | code |
|---|---|---|
| 参数缺失/格式错、sessionId 非法、问题为空 | 400 | 1001 |
| 未登录 / Token 无效 | 401 | 1002 |
| 会话属于他人 | 403 | 1003 |
| 会话不存在 / 已删除 | 404 | 1004 |
| 同一 trace 正在处理中，或上次失败 | 409 | 1006 |
| 问题超过长度上限 | 400 | 4001 |
| 今日提问次数耗尽（P17） | 429 | 4002 |
| 未预期错误 | 500 | 5001 |

> 控制器不写 `produces=text/event-stream`，异常响应显式 `application/json`；
> 即使请求头只有 `Accept: text/event-stream`，也不会变成 406。

### 2.1 每日提问次数（P17）

登录后调用 `GET /api/chat/quota` 查询自己的额度。返回 `code=0`，`data` 含 `enabled`、`dailyLimit`、`usedCount`、`remainingCount`、`resetAt`。最后一项为带时区偏移的 ISO 8601 时间。关闭限制或用户豁免时，`enabled=false`，次数为 0，重置时间为空。

超限时 `POST /api/chat` 在第一帧前返回 HTTP 429 和业务码 4002，`data` 同样携带额度快照。客户端保留草稿，按重置时间刷新。相同用户、会话、问题和 trace 的已完成请求仍可回放。详见 [P17 实现说明](../P17-实现说明.md)。

## 3. 事件类型

每个帧：`event: <name>` + `data: <JSON>` + 空行。

| event | data 字段 | 触发 | 前端动作 |
|---|---|---|---|
| `started` | `messageId` string、`traceId` string、`sessionId` string | 首帧，先于任何内容 | 建占位消息、记录 messageId |
| `content` | `delta` string、`seq` number | 每个增量 | 追加到草稿 |
| `citation` | `citations` array（可为空） | 生成结束 | 渲染引用区；空数组表示“未找到直接依据” |
| `review_pending` | `messageId` string | 草稿入队成功或回放待审消息 | 保留等待状态，按消息 ID 查询结果 |
| `refusal` | `reason` string、`message` string | 拒答 | **清空本轮草稿**，只显示 `message` |
| `error` | `code` string、`message` string | 真异常 | 保留已输出内容并提示 |
| `done` | `messageId` string、`answerLen` number、`citationCount` number | 末帧 | 结束 loading、刷新会话列表 |
| `ping` | `t` number (epoch ms) | 每 `SSE_HEARTBEAT_MS`（默认 15s） | 忽略，仅判活 |

**顺序保证**：

1. `started` 必为第一帧；
2. `done` 必为最后一帧，**正常、拒答、错误都发**；
3. `citation` 在 `done` 之前；`ping` 绝不会出现在 `done` 之后；
4. 拒答时不会出现 `citation`；答案层违禁词命中时可能先收到若干 `content`，以 `refusal` 为准。

人工审核开启时，成功生成的回答只返回 `started → review_pending → done`，期间可能有 `ping`。待审的 `done` 表示本次连接结束，`answerLen` 和 `citationCount` 均为 0。客户端通过 `GET /api/sessions/{id}/answers?ids={messageId}` 获取结果。系统拒答和错误照常返回，草稿和引用始终留在服务端。详见[回答审核](review.md)。

## 4. 字段取值

### 4.1 `refusal.reason`

SSE 与数据库使用**同一份去前缀取值**，前端看不到 proto 枚举名：

| 值 | 含义 |
|---|---|
| `OUT_OF_DOMAIN` | 超出学生手册范围 |
| `QUESTION_BANNED` | 问题层违禁词命中 |
| `REVIEW_REJECTED` | 人工审核驳回后，回放只返回统一提示 |
| `ANSWER_BANNED` | 答案层违禁词命中（可能已流出少量正文） |

系统拒答沿用既有提示。人工驳回使用统一提示，内部意见仅审核人员可见。

### 4.2 `error.code`

| 值 | 来源 | 含义 |
|---|---|---|
| `LLM_UNAVAILABLE` | Python | 模型不可用/无正文 |
| `LLM_INTERRUPTED` | Python | 已产出部分正文后中断 |
| `RAG_UNAVAILABLE` | Java | 连不上 rag-service |
| `RAG_TIMEOUT` | Java | gRPC deadline / 等待流终止超时 |
| `RAG_AUTH_FAILED` | Java | 服务间认证失败（P16 启用，见 [HMAC 排障](../ops/hmac.md)） |
| `REVIEW_FAILED` | Java | 未能保存待审任务，按系统错误退次 |
| `RAG_ERROR` | Java | 其它 RAG 异常 |
| `CLIENT_DISCONNECTED` | Java | 客户端中途断开，计次，不向断开的连接发送 |
| `SSE_TIMEOUT` | Java | 服务端 SSE 超时，退次，仅用于收尾 |

### 4.3 `citations[]`

| 字段 | 类型 | 说明 |
|---|---|---|
| `docId` | string | 文档 UUID |
| `title` | string | 文档标题/文件名 |
| `sectionPath` | string | 章节路径 |
| `clause` | string | 条款号，可能为空串 |
| `source` | string | 来源说明 |
| `version` | string | 文档版本 |
| `chunkIndex` | number | 分块序号 |
| `score` | number | 相似度，一期仅记录 |
| `snippet` | string | 命中摘要 |
| `rank` | number | 展示顺序，从 1 开始 |

## 5. 幂等与 `X-Trace-Id`

- 每次**新提问**必须带一个新的 `X-Trace-Id`（1~64 位 `[A-Za-z0-9._-]`）；缺失时服务端生成。
- 同一条 trace 重复提交（网络重试）**不会重复调用 LLM**：
  - 已 `OK`：回放 `started → content(全文) → citation → done`；
  - 已 `REFUSED`：回放 `started → refusal → done`；
  - 仍 `REVIEWING` 时回放 `started → review_pending → done`，不重复入队或扣次。
  - 仍 `PENDING`：409 / 1006「正在处理中」；
  - 已 `ERROR`：409 / 1006「上次失败，请更换 trace」。
- 复用 trace 但问题不同：服务端换一个新 trace 继续，`started.traceId` 回传的是**生效后的新值**。

## 6. 灰区与断连

- **灰区**（关键词未命中且检索为空）：`citation.citations = []` + `done`，可能有 0 个 `content`；
  前端显示「未找到直接依据」，不是错误、不是拒答。
- 客户端 `AbortController.abort()` → Java 取消 gRPC，Python 停止生成（日志 `Chat 被客户端取消`）；
  该条消息落库为 `ERROR`，不会留下永远 PENDING 的记录。

## 7. 超时三级递进

```
gRPC chat deadline 170s  <  SseEmitter / spring.mvc.async 180s  <  Nginx proxy_read_timeout(>180s，P12)
```

Nginx 还必须关闭响应缓冲（`proxy_buffering off`），否则首帧会被攒到整段结束。

## 8. curl 自测

```bash
curl -N -sS -X POST http://127.0.0.1:8080/api/chat \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -H "Accept: text/event-stream" \
  -H "X-Trace-Id: manual-$(date +%s)" \
  -d '{"sessionId":"1","question":"转专业需要什么条件？"}'
```

期望：`event: started` 首帧；若干 `event: content`；`event: citation`；最后 `event: done`。
超范围问题（如「今天天气怎么样」）期望：`started → refusal → done`，无 `citation`。
