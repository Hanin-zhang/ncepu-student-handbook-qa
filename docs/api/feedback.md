# 回答反馈与管理

## 使用方式

学生在已完成、正文非空的助手回答下方选择“有帮助”即可提交。选择“没有帮助”时需选一个原因，可附加 500 字以内的说明，选择“其他”时必须填写说明。生成中、拒答、错误、无正文以及用户自己的气泡不提供入口。反馈不占提问额度，不调用模型。

管理员从「反馈管理」进入 `/admin/feedback`，按处理状态、评价和原因筛选。打开详情可查看原问题、原回答、模型与当时的引用。处理时可填写内部备注。处理后学生重新进入会话即可看到“已处理”，备注仅管理员可见。反馈处理不修改原答案、手册或模型。

## MySQL 8.0

[迁移脚本](../../java-service/src/main/resources/db/p23_chat_feedback.sql) 与现有会话、消息和引用表配套。使用项目迁移工具 `bash scripts/db-migrate.sh --local`。在新库初始化和存量库升级时均需先应用迁移，再启动新版 Java。

| chat_feedback 字段 | 用途 |
|---|---|
| message_id | 主键，关联该条 ASSISTANT 回答，避免重复投票 |
| user_id | 登录人，服务端校验消息归属与会话未删除 |
| rating、reason、note | 评价、单选原因、补充说明 |
| version | 首次入库为 1，以后每次修改或处理加 1 |
| handled_by、handled_at、handling_note | 处理管理员、时间、内部备注。处理时间为空表示待处理 |
| created_at、updated_at | 首次反馈及最近变更时间，列表按变更时间、消息 ID 倒序 |

不复制问答正文。按回答 ID 查消息，按同用户、会话、trace_id 关联问题，经消息 ID 加载引用。历史页一次批量查询当页所有回答的评价。沿用问答日志保留策略，逻辑删除会话后不能再提交，已保存的反馈及其依据仍可供管理员核对。列表索引覆盖最近更新、待处理和评价筛选。

## 接口

沿用项目 Bearer 登录及 `{code,data,message,traceId}` 响应，路径中的消息 ID 在浏览器中按字符串使用。管理端由 `/api/admin/**` 权限规则保护。

| 方法 | 路径 | 行为 |
|---|---|---|
| PUT | `/api/messages/{messageId}/feedback` | 登录用户对自己名下的有效回答提交或修改反馈，返回当前评价 |
| GET | `/api/sessions/{id}/messages` | 原消息项增加可空的 `feedback`，含 messageId、rating、reason、note、version、handled |
| GET | `/api/admin/feedback` | 管理员分页，page 从 1 开始，size 默认 20，最大 100。可选 rating、reason、handled（true 或 false） |
| GET | `/api/admin/feedback/{messageId}` | 管理员读取 item、answer、modelId、citations |
| PATCH | `/api/admin/feedback/{messageId}/handle` | 管理员提交详情中的 version 和可选 note（最多 500 字）。成功后返回 code 0 |

首次提交示例

```json
{"rating":"UNHELPFUL","reason":"CITATION","note":"引用的条款与问题不对应","version":0}
```

评价为 `HELPFUL` 时原因与说明均为空。评价为 `UNHELPFUL` 时原因可选 `INCORRECT`（回答错误）、`CITATION`（引用错误）、`INCOMPLETE`（回答不完整）、`UNRESOLVED`（未解决问题）、`OTHER`（其他）。

## 一致性和失败处理

- 提交与处理走独立的 `feedback-writer` 线程池，2 个工作线程、128 个排队位置。Spring MVC 异步响应在写入提交后才确认成功。队列满时由提交线程执行，临时数据库异常最多重试两次。内存队列不跨进程重启，未收到确认时可刷新核对再重试。
- 同一回答的首次评价用短事务锁定归属记录并由主键保证唯一。相同内容重复提交返回原状态，不增加版本。修改与处理必须携带读取到的版本，原子检查版本和待处理状态。已处理的评价不可再改。
- 参数不合法返回 400，未登录 401，学生访问管理 API 返回 403。其他用户的回答、无效回答和已删除会话统一返回 404。过期修改或重复处理返回 409，请刷新后核对。提交失败不会显示已保存。
- 单元测试见 [FeedbackServiceTest](../../java-service/src/test/java/com/ncepu/rag/service/FeedbackServiceTest.java)。本机 MySQL 8.0.46 测试覆盖空库迁移、重复执行、8 次并发重放、学生权限隔离、历史回显、筛选、处理备注隔离及逻辑删除。端到端联调使用本地固定模型和内存 Qdrant。
