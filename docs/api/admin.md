# 管理后台 API 契约（P10）

> 面向 P11 管理端页面。字段级细节以 `docs/P11-接口文档.md` 为准，本文件解决三件事：
> **哪些接口可用、权限怎么判、分页/时间/错误怎么统一**。

## 1. 通用约定

| 项 | 值 |
|---|---|
| 前缀 | `/api/admin/**`（R-25 例外：`/api/chat/models`，登录即可） |
| 鉴权 | `Authorization: Bearer <JWT>`；`/api/admin/**` 要求 **ROLE_ADMIN** |
| 响应体 | `{code, data, message, traceId}`，成功时 `code=0` |
| 分页 | `PageResult`：`{items, total, page, size}`；`page` 从 1 起，`size` 1~100，越界 `1001` |
| 时间入参 | ISO：`2026-12-08`（当天 00:00~23:59:59.999）或 `2026-12-08T10:00`；格式错 `1001` |
| 时间出参 | ISO 本地时间字符串（无时区），如 `2026-12-08T18:00:22` |
| 追踪 | 请求可带 `X-Trace-Id`；响应体 `traceId` 与响应头 `X-Trace-Id` 同值 |

常用错误码：

| code | HTTP | 含义 |
|---|---|---|
| 1001 | 400 | 参数非法（分页、status、时间格式、模型不存在） |
| 1002 | 401 | 未认证 |
| 1003 | 403 | 无权访问（非本人会话等） |
| 1004 | 404 | 资源不存在 |
| 1006 | 409 | 状态冲突（同 trace 处理中等） |
| 2001 | 400 | 上传格式不支持 |
| 2002 | 500 | 入库失败 |

## 2. 接口清单

| 编号 | 方法 | 路径 | 说明 | 状态 |
|---|---|---|---|---|
| R-10 | POST | `/api/admin/documents` | 上传文档（multipart） | ✅ P05 |
| R-11 | GET | `/api/admin/documents` | 文档列表（`page/size/status?`） | ✅ P10 |
| R-12 | GET | `/api/admin/documents/{id}` | 详情 + 分块预览 | ✅ P10 |
| R-13 | DELETE | `/api/admin/documents/{id}` | 删除文档 | ⛔ 一期不做 |
| R-14 | GET | `/api/admin/chat-logs` | 全站问答日志（`refused?/userId?/from/to`） | ✅ P10 |
| R-19 | GET | `/api/admin/health` | 聚合健康（`deep?`） | ✅ P10 |
| R-20 | GET | `/api/admin/audit-logs` | 审计日志（`action?/userId?/from/to`） | ✅ P10 |
| R-25 | GET | `/api/chat/models` | 模型清单（登录即可，非 admin） | ✅ P10 |

### R-11 文档列表

`GET /api/admin/documents?page=1&size=20&status=SUCCESS`

`items[]`：`docId`（UUID 字符串）、`fileName`、`title`、`version`、`status`、`sizeBytes`、`chunkCount`、`errorMessage`、`createdAt`、`updatedAt`；按 `created_at` 倒序。
`status` 大小写不敏感，非法值 `1001`。

### R-12 文档详情 + 分块预览

`GET /api/admin/documents/{id}`

返回元数据（含 `source/permission/mimeType/sha256/uploaderId`）+ `chunks[]`：
`chunkIndex`、`sectionPath`、`clause`、`tokenCount`、`qdrantPointId`，按 `chunkIndex` 升序。
**条数应等于 `chunkCount`**（P10 验收⑥的对账口径）；**不返回块正文**（正文在 Qdrant payload）。

### R-14 问答日志

`GET /api/admin/chat-logs?page=1&size=20&refused=true&userId=&from=&to=`

一条记录 = 一条 ASSISTANT 消息 + 同 trace 的提问。字段：
`logId`、`userId`、`username`、`sessionId`、`question`、`status`、`refused`、`latencyMs`、`traceId`、`createdAt`。

- `refused=true` → 只出 `REFUSED`；`refused=false` → 出非 `REFUSED`（含 ERROR，用于排查失败）；
- 断连产生的 `ERROR` 记录属于“用户中止”，管理端文案需说明。

### R-19 聚合健康

`GET /api/admin/health?deep=false`

`data`：`status`（`UP`/`DEGRADED`）、`java{name,healthy,version,latencyMs,error}`、`python{...}`、`dependencies[{name,healthy,detail,latencyMs}]`。

Python 不可达时仍 **HTTP 200 + DEGRADED** + `python.error=UNAVAILABLE`。
⚠️ Python 当前恒返回空 `dependencies`，Qdrant/LLM 细粒度状态暂不可见。

### R-20 审计日志

`GET /api/admin/audit-logs?page=1&size=20&action=LOGIN&userId=&from=&to=`

`items[]`：`id`、`action`、`result`、`operatorId`、`resourceType`、`resourceId`、`detail`（**JSON 对象**）、`ip`、`userAgent`、`traceId`、`createdAt`。
`action` 大小写不敏感。`detail` 历史脏数据会退化为字符串。

### R-25 模型清单

`GET /api/chat/models`（登录即可）

```json
{ "defaultModel": "glm-5.3-flash",
  "models": [ { "id": "glm-5.3-flash", "displayName": "GLM-5.3-Flash", "provider": "glm" } ] }
```

不返回 `base_url` / `api_key`。创建会话（R-05）时把 `id` 传给 `modelId`。

## 3. 权限矩阵

| 接口 | 未登录 | STUDENT | ADMIN |
|---|---|---|---|
| R-10 ~ R-14、R-19、R-20 | 401 | **403** | 200 |
| R-25 `/api/chat/models` | 401 | 200 | 200 |

## 4. 一期不做

**R-13 删除文档**（含 Python `DeleteDocument`、Qdrant 向量删除、原文件删除）延至二期：

- `doc_document` 采用**逻辑删除**口径（`status=DELETED`，行保留），二期实现时不再讨论；
- P10 验收①②③ 与 3 条删除相关用例同步移出。

## 5. 自证

```bash
bash scripts/verify_p10.sh                     # 需要 ADMIN 账号
P08_ADMIN_USERNAME=admin P08_ADMIN_PASSWORD='...' bash scripts/verify_p10.sh
```

脚本覆盖：401 探针、登录、R-11/R-12（含条数对账）、R-14 拒答筛选、R-19 健康、R-20、R-25、R-05 白名单。
