# 前端（web/）

Vue 3 + Vite + TypeScript + vue-router + pinia。接口契约见 `docs/P11-接口文档.md`、
`docs/api/chat-sse.md`、`docs/api/admin.md`。

## 运行

```bash
cd web
npm install
npm run dev        # http://127.0.0.1:5173
npm run build      # 产物 dist/
```

开发服务器把 `/api` 代理到 `http://127.0.0.1:8080`（见 `vite.config.ts`），
这样前端不需要处理 CORS；后端仍需 `CORS_ALLOWED_ORIGINS` 与前端地址一致（直连时才有意义）。

## 页面

| 路由 | 说明 | 权限 |
|---|---|---|
| `/login` | **临时令牌入口**（正式登录页不在本次范围）：账号密码或直接粘贴 JWT | 匿名 |
| `/chat` | 问答页：会话侧栏、消息区、SSE 流式、引用、模型下拉 | 登录 |
| `/admin/documents` | 文档上传 / 列表 / 详情+分块预览 | ADMIN |
| `/admin/banned-words` | 违禁词 CRUD | ADMIN |
| `/admin/chat-logs` | 问答日志（拒答筛选、时间区间） | ADMIN |
| `/admin/audit-logs` | 审计日志 | ADMIN |
| `/admin/health` | 系统健康（Java / Python / 依赖） | ADMIN |

## 目录

```
src/
  api/        client.ts（统一请求/错误/401 处理）、chat.ts（SSE 解析）、types.ts、chatApi.ts
  components/ AppShell（管理后台布局）、PaginationBar/EmptyState/ErrorBanner、
              chat/*（侧栏、消息、引用、模型选择器）
  views/      ChatView、TokenGateView、ForbiddenView、admin/*
  stores/     auth（token/当前用户）、models（模型清单）
  router/     路由与守卫（未登录 → /login；非 ADMIN 访问 /admin → /forbidden）
  utils/      usePaged（列表通用状态）、format（时间/字节）
```

## 实现要点

- SSE 用 `fetch` + `ReadableStream`（`EventSource` 带不了 `Authorization`）；
  帧解析按 `\n\n` 切分，兼容 `event:` / `data:` 多行；
- 每次提问生成新的 `X-Trace-Id`；停止生成用 `AbortController.abort()`；
- 收到 `refusal` 清空本轮草稿；收到 `error` 保留已输出内容；
- 模型是**会话级**：切换模型 = 以该模型新建会话（空会话直接替换）；
- 上传前按扩展名与 `file.size` 预校验（服务端对超限返回 413 且无 body）。
