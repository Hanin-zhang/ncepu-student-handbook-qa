# 前端（web/）

Vue 3 + Vite + TypeScript + vue-router + pinia。接口契约见 `docs/P11-接口文档.md`、
`docs/api/chat-sse.md`、`docs/api/admin.md`。

## 运行

```bash
cd web
npm ci
npm run dev        # http://127.0.0.1:5173
npm run build      # 产物 dist/
npm test           # 在完整仓库中校验速查摘录和出处
```

开发服务器把 `/api` 代理到 `http://127.0.0.1:8080`（见 `vite.config.ts`），
这样前端不需要处理 CORS；后端仍需 `CORS_ALLOWED_ORIGINS` 与前端地址一致（直连时才有意义）。

回答下方的「你可能还想问」默认关闭。需要恢复时，在前端构建环境中设置
`VITE_CHAT_FOLLOW_UPS=true` 并重新构建。首页常见问题和用户主动追问不受影响。

## 页面

| 路由 | 说明 | 权限 |
|---|---|---|
| `/handbook` | 手册速查，支持分类和关键词检索，内容来自 `src/excerpts.json` | 匿名 |
| `/login` | 登录页：密码登录 / 邮箱登录双入口 + 两步注册（邮箱验证码 → 可选设置账号密码），含互动角色与粒子背景 | 匿名 |
| `/chat` | 问答页：会话侧栏、消息区、SSE 流式、引用、模型下拉 | 登录 |
| `/admin/documents` | 文档上传 / 列表 / 详情+分块预览 | ADMIN |
| `/admin/banned-words` | 违禁词 CRUD | ADMIN |
| `/admin/chat-logs` | 问答日志（拒答筛选、时间区间） | ADMIN |
| `/admin/feedback` | 回答反馈筛选、查看问答与引用、记录处理结果 | ADMIN |
| `/admin/audit-logs` | 审计日志 | ADMIN |
| `/admin/health` | 系统健康（Java / Python / 依赖） | ADMIN |

## 目录

```
src/
  api/        client.ts（统一请求/错误/401 处理）、chat.ts（SSE 解析）、types.ts、chatApi.ts
  components/ AppShell（管理后台布局）、PaginationBar/EmptyState/ErrorBanner、
              chat/*（侧栏、消息、引用、模型选择器）
  views/      HomeView、ChatView、LoginView、ForbiddenView、admin/*
  stores/     auth（token/当前用户）、models（模型清单）
  router/     路由与守卫（未登录 → /login；非 ADMIN 访问 /admin → /forbidden）
  utils/      usePaged（列表通用状态）、format（时间/字节）
```

## 登录页要点

- 登录页使用校园插画、墨绿色操作按钮和视线跟随鼠标的黄色小人。速查入口从登录页或会话侧栏打开。
- 黄色小人用分层 SVG 绘制，默认双手叉腰，输入密码时抬手遮眼。组件支持 8 种状态。
  `idle / follow / peek / cover / sending / loading / error / success`；
  眼球跟随用 rAF `lerp 0.18`，瞳孔偏移上限 ±11 / ±9（不出眼白）；
- 注册流程遵循后端语义：`R-23` 一次完成“校验验证码 + 注册/登录”，故第一步只做前端校验；
- 「记住我」→ `localStorage`，不勾选 → `sessionStorage`；
- 页脚「减少动效」开关，优先级高于系统 `prefers-reduced-motion`。

## 实现要点

- SSE 用 `fetch` + `ReadableStream`（`EventSource` 带不了 `Authorization`）；
  帧解析按 `\n\n` 切分，兼容 `event:` / `data:` 多行；
- 每次提问生成新的 `X-Trace-Id`；停止生成用 `AbortController.abort()`；
- 收到 `refusal` 清空本轮草稿；收到 `error` 保留已输出内容；
- 模型是**会话级**：切换模型只更新当前会话（`PATCH /api/sessions/{id}/model`），不新建/删除会话；未建会话时仅记住待用模型，首次发送随新会话一起提交；
- 上传前按扩展名与 `file.size` 预校验（服务端对超限返回 413 且无 body）。
