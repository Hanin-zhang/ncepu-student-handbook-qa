# 管理后台 API 契约（P10 · 自足版）

回答评价、反馈筛选及处理接口见 [反馈管理](feedback.md)。回答草稿、审核记录与发布接口见 [回答审核](review.md)。

> **这份文件可以单独看**：管理后台前端只读本文件即可完成登录、上传、文档管理、日志、健康页。
> 与 `docs/P11-接口文档.md` 的关系：P11 是**全站总契约**（含学生端问答/SSE），本文件是管理端的
> **子集 + 补充**（登录引导、上传细节、枚举全集、空值语义都写全）。两者冲突时以本文件的字段为准，
> 因为本文件的每条字段都对照过实现代码。

## 1. 接入准备

| 项 | 值 |
|---|---|
| Base URL | 开发环境 `http://127.0.0.1:8080`（后端端口见 `SERVER_PORT`） |
| CORS | 后端只放行 `CORS_ALLOWED_ORIGINS` 里的来源；**`127.0.0.1` 与 `localhost` 是两个来源**，前端地址必须与配置逐字一致（本地默认见 `.env`） |
| 鉴权头 | `Authorization: Bearer <JWT>`；token 存内存或 `sessionStorage`，**不要**放 URL |
| 追踪头 | 可选 `X-Trace-Id`（建议前端每次请求生成 UUID）；响应头与响应体都会回显同一个值 |
| 请求体 | `Content-Type: application/json`；上传是 `multipart/form-data` |
| 响应体 | 恒为 `{code, data, message, traceId}`；`code=0` 成功，其余按 §1.2 判错 |
| 分页 | `{items, total, page, size}`；`page` 从 1 起，`size` 1~100，越界返回 `1001`；`total` 是**总条数**不是页数 |
| 时间入参 | ISO：`2026-12-08`（当天 00:00~23:59:59.999）或 `2026-12-08T10:00`；格式错 `1001` |
| 时间出参 | ISO 本地时间字符串（无时区），如 `2026-12-08T18:00:22` |

### 1.1 成功与失败长什么样

```json
// 成功（分页）
{ "code": 0, "data": { "items": [], "total": 0, "page": 1, "size": 20 }, "message": "ok", "traceId": "..." }

// 失败
{ "code": 1001, "data": null, "message": "size 必须在 1~100 之间", "traceId": "..." }
```

分页为空时 `items` 是 `[]`、`total` 仍为真实总数（可能为 0），不是 `null`。

### 1.2 错误码

| code | HTTP | 什么时候出现 |
|---|---|---|
| 1001 | 400 | 参数非法：分页越界、`status` 非法、时间格式错、模型不存在、字段校验失败 |
| 1002 | 401 | 未带/带错 token；**登录时用户名或密码错误也是 1002**（不是 1001） |
| 1003 | 403 | 已登录但无权限（STUDENT 访问 `/api/admin/**`） |
| 1004 | 404 | 资源不存在（如文档详情 `id` 不存在） |
| 1006 | 409 | 文档状态不允许删除，或同一文档正在清理，请刷新后查看 |
| 2001 | 400 | 上传格式不支持（扩展名不在白名单，或文件超过大小上限） |
| 2002 | 500 | 上传后入库失败（Python 侧失败，记录仍会留下 `FAILED` 状态） |
| 2003 | 500 | 删除失败，包括清理不完整或最终结果写入失败 |
| 3001 | 503 | 删除服务不可用或队列已满 |
| 3002 | 504 | 删除超时，结果未确认 |
| 3004 | 500 | 删除服务认证失败，检查服务配置 |

前端统一处理建议：401 → 跳登录；403 → 提示无权限；其余把 `message` 直接展示（后端文案已是中文可读）。

## 2. 登录与身份

### R-01 用户名密码登录

`POST /api/auth/login`，匿名。

```json
// 请求
{ "username": "admin", "password": "Admin@12345" }
// 响应
{ "code": 0, "data": { "token": "eyJ...", "expiresIn": 7200, "roles": ["ADMIN"], "displayName": "管理员" } }
```

- `token` 放 `Authorization: Bearer`；`expiresIn` 单位秒；
- 失败：401 / **1002**「用户名或密码错误或账号不可用」（不要按 1001 处理）；
- 401 / 1003「账号尚未分配角色」——账号存在但没角色，需管理员处理。

### R-02 当前用户

`GET /api/auth/me`（登录）。`data`：`userId`、`username`、`displayName`、`icon`、`iconUrl`、`roles`。
管理端首屏可用它判断 `roles` 是否含 `ADMIN`，避免登录后才被 403。

### R-23 邮箱验证码登录（可选）

`POST /api/auth/email/code` + `POST /api/auth/email/login`。管理端一般不需要；
若要支持，登录响应多一个 `newUser` 字段（首次为该邮箱自动注册 STUDENT）。

## 3. 文档上传 R-10

`POST /api/admin/documents`，`multipart/form-data`。

管理端选择或拖入文件后先展示名称和大小，允许更换、移除或填写元信息。点击“确认上传”才发送请求并启动解析。未填写或只有空白的字段由服务端填入默认值。

| 字段 | 类型 | 必填 | 约束 |
|---|---|---|---|
| `file` | file | 是 | 单个文件，扩展名 `md` / `txt` / `pdf` / `docx`（`UPLOAD_ALLOWED_EXT`），≤10 MB（`UPLOAD_MAX_BYTES`） |
| `title` | string | 否 | 文档标题；空则取**去掉扩展名的文件名** |
| `version` | string | 否 | 版本号；空则默认 `v1` |
| `source` | string | 否 | 来源说明；空则取文件名 |

响应 `data`（注意：字段与最外层 `code/message` 同名，读 `data.status` 与 `data.chunkCount`）：

```json
{ "code": 0,
  "data": { "code": 0, "message": "入库成功", "docId": "uuid", "status": "SUCCESS", "chunkCount": 12, "traceId": "..." },
  "message": "入库成功", "traceId": "..." }
```

| 业务码 | HTTP | 含义 | 记录状态 |
|---|---|---|---|
| 0 | 200 | 成功 | `SUCCESS` |
| 1001 | 400 | 文件为空 / 超过业务上限（10 MB） | **不建记录**（参数问题在落库前拦掉） |
| — | **413** | 超过 `max-file-size`（同为 10 MB）时由 Tomcat 在进 Controller 前拒绝 | —（**无统一响应体**，见下） |
| 2001 | 400 | 扩展名不在白名单 | `UNSUPPORTED`（记录保留，后台可查“曾有人传过 .doc”） |
| 2002 | 500 | Python 入库失败 | `FAILED` + `errorMessage` |

上传是**同步**的：接口返回时状态已是终态（`SUCCESS`/`FAILED`/`UNSUPPORTED`/`CLEANUP_FAILED`），不需要再轮询。

⚠️ **413 没有 JSON body**：`spring.servlet.multipart.max-file-size` 与业务上限同为 10 MB，超限时 Tomcat 先拒绝，
返回 413 纯文本。前端应在选择文件时按 `file.size > 10MB` 预校验，避免依赖响应体文案。

### P19 解析及对照预览

只上传一个文件，多文件返回 400。疑似纯扫描、混合扫描、加密、损坏或无有效正文时整份拒绝。上传成功时首条解析警告追加到 message。入库失败且资源清理未确认返回 2002 和 `CLEANUP_FAILED`，通过 R-13 手动清理。

`GET /api/admin/documents/{id}/preview` 限 ADMIN 和 `SUCCESS`。成功时直接返回 JSON，字段为 `pages`、`warnings`、`html` 和 `sections[]`。段包含 `page`、`path`、`clause`、`text` 和 `table`。DOCX 的页码为 0，HTML 需在展示前按标签白名单过滤。PDF 可加 `?original=true` 取回 application/pdf。两种响应都禁止缓存。文档或预览不存在返回 404，状态不允许返回 409。详见 [实现说明](../P19-实现说明.md)。

## 4. 文档列表与详情

### R-11 文档列表

`GET /api/admin/documents?page=1&size=20&status=SUCCESS`

`status` 可选，取值全集：
`PENDING` / `UPLOADING` / `PROCESSING` / `SUCCESS` / `FAILED` / `DELETING` / `DELETE_FAILED` / `CLEANUP_FAILED` / `DELETED` / `UNSUPPORTED`；
大小写不敏感，非法值返回 `1001`。不传时列表和总数均排除 `DELETED`。显式传 `status=DELETED` 可以查看已删除记录。

`items[]` 字段：

| 字段 | 类型 | 说明 |
|---|---|---|
| `docId` | string | UUID，用于详情 |
| `fileName` | string | 原始文件名 |
| `title` | string | 标题 |
| `version` | string | 版本 |
| `status` | string | 见上 |
| `sizeBytes` | number | 字节数 |
| `chunkCount` | number | 分块数；未入库完成时可能为 0 |
| `errorMessage` | string? | 失败原因 |
| `createdAt` / `updatedAt` | string | ISO 时间 |

排序：先按状态分组 `SUCCESS` → `UNSUPPORTED` → `FAILED` → 其余状态，组内按 `createdAt` 倒序、`docId` 倒序；传 `status` 筛选时只剩单个状态组，实际仍按创建时间倒序。分页在数据库侧完成，所有页共用同一排序。

### R-12 文档详情 + 分块预览

`GET /api/admin/documents/{id}`

`data` 在列表字段基础上多：`source`、`permission`、`mimeType`、`sha256`、`uploaderId`，以及 `chunks[]`：

| 字段 | 类型 | 说明 |
|---|---|---|
| `chunkIndex` | number | 从 0 开始，**升序** |
| `sectionPath` | string | 章节路径，如「第二章 学籍 > 2.3 转专业」 |
| `clause` | string? | 条款号 |
| `tokenCount` | number? | 分块 token 数 |
| `qdrantPointId` | string | 向量点 id（排障用） |

详情从 MySQL 返回分块清单，`chunks.length` 应等于 `chunkCount`。文档不存在返回 404 / 1004。

#### 查看单块正文

`GET /api/admin/documents/{id}/chunks/{index}` 允许 ADMIN 直接读取。REVIEWER 需带 `?review={messageId}`，且该回答的引用必须包含指定文档和分块。使用清单里的 `chunkIndex`，例如第一块为 `/api/admin/documents/{id}/chunks/0`。Java 校验文档状态和分块范围，Python 按文档 ID 和序号从 Qdrant 读取 `payload.text`，不重新解析或调用模型。

成功返回标准响应，`data` 为 UTF-8 正文字符串，响应带 `Cache-Control: no-store`。文档或分块不存在返回 404，文档状态不是 `SUCCESS` 时返回 409。页面按纯文本显示，关闭详情后释放已读正文。

## 5. 日志

### R-14 问答日志

`GET /api/admin/chat-logs?page=1&size=20&refused=true&userId=1&from=2026-12-01&to=2026-12-08`

一条记录 = 一条 ASSISTANT 消息 + 同 trace 的提问。按 `id` 倒序。

| 字段 | 类型 | 说明 |
|---|---|---|
| `logId` | string | ASSISTANT 消息 id |
| `userId` | number | 提问人 id |
| `username` | string? | **可能为 null**（用户被删） |
| `sessionId` | string | 会话 id |
| `question` | string? | **可能为 null**（USER 行缺失，如历史脏数据） |
| `status` | string | `OK` / `REFUSED` / `ERROR` / `PENDING` |
| `refused` | boolean | 等价于 `status=REFUSED`，前端直接用 |
| `latencyMs` | number? | PENDING 时为空 |
| `traceId` | string | 追踪号 |
| `createdAt` | string | 时间 |

- `refused=true` → 只出 `REFUSED`；`refused=false` → 出**非** `REFUSED`（含 `ERROR`，用于排查失败）；
- 断连产生的 `ERROR` 是「用户主动中止」，文案不要写成“系统错误”。

### R-20 审计日志

`GET /api/admin/audit-logs?page=1&size=20&action=LOGIN&userId=1&from=2026-12-01&to=2026-12-08`

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | string | 主键 |
| `action` | string | 见下方取值 |
| `result` | string | `SUCCESS` / `FAIL` |
| `operatorId` | number? | 操作人；登录失败时为空 |
| `resourceType` / `resourceId` | string? | `CHAT_MESSAGE` 等 |
| `detail` | object? | **已解析的 JSON 对象**；历史脏数据会退化为字符串 |
| `ip` / `userAgent` | string? | **当前恒为 null**（P10 未写入），前端留空列即可 |
| `traceId` | string? | 追踪号 |
| `createdAt` | string | 时间 |

`action` 取值（大小写不敏感）：`LOGIN`、`LOGIN_FAIL`、`PROFILE_UPDATE`、`CHAT_FINISH_FAIL`、`ANSWER_REVIEW`、`DOC_DELETE`。
后续新增动作不需要前端改代码——按字符串原样展示即可。

## 6. 健康检查

### R-09 Java 自身

`GET /api/health`（登录）。`data`：`{ "status": "UP", "version": "0.0.1-SNAPSHOT" }`。轻量，不探依赖。

### R-19 聚合健康

`GET /api/admin/health?deep=false`（ADMIN）。`deep` 为 boolean，默认 false。

```json
{ "status": "DEGRADED",
  "java":   { "name": "java",   "healthy": true,  "version": "0.0.1-SNAPSHOT", "latencyMs": 0, "error": null },
  "python": { "name": "python", "healthy": false, "version": null, "latencyMs": 5, "error": "UNAVAILABLE" },
  "dependencies": [] }
```

- `status`：`UP` / `DEGRADED`（任一组件或依赖不健康）；
- Python 不可达时**仍返回 HTTP 200**，看 `python.error`（gRPC 状态码名）；
- ⚠️ `dependencies` 目前恒为 `[]`：Python 的 `HealthCheck` 还没探 Qdrant/LLM，`deep=true` 已下发但未消费。

## 7. 模型清单 R-25

`GET /api/chat/models`（**登录即可，STUDENT 也可访问**）。

```json
{ "defaultModel": "glm-5.3-flash",
  "models": [ { "id": "glm-5.3-flash", "displayName": "GLM-5.3-Flash", "provider": "glm" } ] }
```

- 不返回 `base_url` / `api_key`；
- `defaultModel` 可能为 `null`（配置文件未写），前端要兜底取 `models[0].id`；
- 管理端若要做“会话模型”相关操作，`id` 传给 `POST /api/sessions` 的 `modelId`；非法值 400/1001。

## 8. 权限矩阵

| 接口 | 未登录 | STUDENT | ADMIN |
|---|---|---|---|
| R-01 登录 / R-23 邮箱登录 | 200 | 200 | 200 |
| R-02 当前用户 / R-09 健康 | 401 | 200 | 200 |
| R-10 ~ R-14、R-19、R-20 | 401 | **403** | 200 |
| R-25 模型清单 | 401 | 200 | 200 |

单独的 REVIEWER 可访问 `/api/reviews` 及任务引用的具体分块。其他后台接口仍要求 ADMIN。

## 9. 前端接入顺序（建议）

1. `R-01` 登录 → 存 token → `R-02` 拿 `roles`，仅有 `REVIEWER` 时进入回答审核，普通学生无法进入后台；
2. `R-11` 文档列表（先跑通分页与空态）；
3. `R-10` 上传（先测 `.md` 成功、`.docx` 成功、`.doc` 得 2001、超 10MB 得 1001）；
4. `R-12` 详情抽屉核对 `chunks.length === chunkCount`，展开第 0 块查看正文，滚到底后标题与关闭按钮仍可见。
5. `R-14` 日志：`refused` 三态（全部/是/否）+ 时间区间；
6. `R-20` 审计：`action` 下拉 + `detail` 折叠 JSON；
7. `R-19` 健康卡片：`status` 颜色 + `python.error` 展示；
8. `R-25` 模型下拉（若页面需要）。

## 10. 前端容易踩的 8 个点

| # | 坑 | 正确做法 |
|---|---|---|
| 1 | 登录失败按 1001 处理 | 是 **1002/401** |
| 2 | 用 `localhost:5173` 访问 | 后端 CORS 只放行 `127.0.0.1:5173`（按 `.env` 为准） |
| 3 | 上传读最外层 `code` 就以为成功 | 也读 `data.status`，`SUCCESS` 才是真成功 |
| 4 | 上传后轮询状态 | 上传是同步的，返回即终态 |
| 5 | 拿 `chunkCount` 与 `chunks.length` 不校验 | 两者必须相等，不等是数据问题，应上报 |
| 6 | 认为 `question`/`username` 一定有值 | 都可能为 `null`，要占位 |
| 7 | 认为 `detail` 是字符串 | 是对象；但脏数据可能是字符串，需兼容 |
| 8 | 认为健康接口非 200 就是挂了 | 依赖挂了也是 200 + `DEGRADED` |
| 9 | 超 10MB 上传期待 1001 的 JSON | 实际是 **413 且无 body**，前端要按 `file.size` 预校验 |

## 11. R-13 删除文档

`DELETE /api/admin/documents/{id}`，仅 ADMIN，无请求体。操作人从登录身份取得。服务端等待清理和数据库事务完成后才返回 HTTP 200。

```json
{
  "code": 0,
  "message": "ok",
  "data": { "documentId": "d886fd1a-2786-43ba-94f3-18f370401521", "status": "DELETED", "affectedChunks": 12 },
  "traceId": "b5a47474af254fb9a9edbbe093fcde4f"
}
```

- `SUCCESS` 可删除，`DELETE_FAILED` 可手动重试，`CLEANUP_FAILED` 可手动清理。其余未完成状态和上传失败返回 409。不存在返回 404。
- `affectedChunks` 表示本次成功清理前该文档的向量数。之前已清空向量的重试会返回 0。重复删除已完成文档也返回 0，不再调用 Python。
- 失败或超时请刷新列表，查看状态与 `errorMessage`。仅在管理员确认后重新发起 DELETE。错误码见上表。
- 成功保留文档行及历史问答引用，清除分块清单、向量和原文件。见 [P18 实现说明](../P18-实现说明.md)。

## 12. 契约冻结与变更

- 本文件字段全部对照实现代码（DTO / Controller / Mapper）核对过；
- 变更流程：先改本文件 + `P11-接口文档`，再改代码与测试，三者同一次提交；
- 自证脚本：`scripts/verify_p10.sh`（9 个检查组，含 R-12 条数对账、R-14 拒答筛选、R-25 无敏感字段）。
