import json

base = "/Users/zhanghan37/student-rag/.sheet-materials/20261222_193446"
with open(base + "/schedule-plan.json", encoding="utf-8") as f:
    plan = json.load(f)

# 阶段名称与描述摘要（源自两份排期文档）
phase1 = {
    "P01": ("工程骨架与契约冻结", "建单仓双工程目录；落盘 proto/rag_service.proto（4 个 RPC + ChatChunk 多事件类型）；两侧代码生成跑通；两份 Docker Compose 骨架；配置项脚手架与启动即校验。"),
    "P02": ("本地 gRPC 最小打通", "实现 HealthCheck 与 Chat 骨架版（固定文本 + FINISHED）；Python gRPC Server 起停与拦截器链；Java ManagedChannel + RagServiceClient + 同步/异步 Stub；本地冒烟脚本。"),
    "P03": ("Markdown 解析与章节分块", "BaseParser + MarkdownParser（H2/H3 层级栈、section_path、条款编号抽取、表格/代码块保留）；Chunker（章节分块+Token切分+overlap+尾块合并）；同时编写 ≥10 条溯源用例初稿。"),
    "P04": ("Embedding 与 Qdrant 入库", "EmbeddingProvider 抽象 + 云端实现（批量、退避重试、超长截断）；QdrantStore（collection 按 dim 自动创建、payload 索引、upsert）；解析→分块→向量化→写入编排与增量入库语义。"),
    "P05": ("文档上传闭环与文档状态机", "IngestDocument Client Streaming 完整实现（流式 sha256、断档检测、失败清理）；DocumentService 状态机；扩展名白名单；IngestResult 回写与分块清单批量落表。"),
    "P06": ("检索、Prompt 组装、LLM 流式生成与引用解析", "ENABLE_SKILL 开关；VectorRetriever；SkillLoader + SKILL.md；Generator（三段式 prompt、流式 token、引用标记剥离与越界丢弃、无引用降级）；LLMProvider 抽象 + 会话级模型注册表。"),
    "P07": ("领域边界拒答与违禁词过滤", "Guard 模块（违禁词 → 超范围关键词 → 检索）；拒答事件与统一引导语；灰区降级为空 CITATION + FINISHED；Java 侧 banned_word 表 + CRUD 服务。"),
    "P08": ("Java 认证、RBAC 与审计日志", "SecurityFilterChain 最小配置；JwtService + JwtAuthFilter；BCrypt；sys_user/sys_role/sys_user_role 建表与管理员初始化；AuditService + audit_log；统一响应体与全局异常处理。"),
    "P09": ("SSE 网关、会话与消息落库", "ChatService.prepare() 落 PENDING；SseStreamBridge（虚拟线程、started 帧、心跳 15s、gRPC→SSE 五类事件映射、断连 cancel）；finish() 收尾落库；会话归属校验与幂等。"),
    "P10": ("历史会话、管理后台 API 与文档删除", "会话列表/消息分页（含引用回显）；文档列表与详情（含分块预览）；问答日志与审计日志查询；GET /api/chat/models 模型列表。删除为一期不做项，延至二期。"),
    "P11": ("前端问答端 + 管理后台 + 引用展示", "问答端（登录、会话侧栏、模型选择器、流式答案、引用区块、拒答提示、移动自适应）；管理后台（文档上传、列表、删除确认、日志、违禁词 CRUD、健康状态页）。"),
    "P12": ("单机部署与 TLS 打通", "单机基线：一份 Compose 拉起 nginx + java-app + rag-service + qdrant + mysql；Nginx HTTPS 与反代；Python gRPC SSL 凭据；Java 信任库 + 主机名校验；端口仅监听回环。"),
    "P13": ("HMAC 认证、nonce 防重放与端到端联调", "Java HmacClientInterceptor + HmacSigner（canonical 长度前缀法）；Python HmacInterceptor 5 步校验 + nonce_cache（TTL/上限/清扫）；流式摘要签名；全链路 trace 透传与单机端到端联调。"),
    "P14": ("限流与 Redis 可选增强", "RateLimitFilter + 令牌桶（进程内：登录按 IP、提问按用户）；429 + Retry-After；nonce 缓存与限流计数切换 Redis 的开关；JWT 黑名单开关。"),
    "P15": ("溯源用例跑通、交付文档整理与验收演示", "定稿并跑通 ≥10 条溯源用例（覆盖 ≥5 个章节）；架构图/数据流图/ER 图/接口清单整理成课程交付形态；缺陷收敛与演示脚本彩排；检索命中率与引用准确率抽检。"),
}
phase2 = {
    "P16": ("四个 RPC 的 HMAC 认证与防重放", "四个 RPC 统一接入 HMAC-SHA256 验签与进程内防重放；覆盖 canonical 字段与跨语言固定样例；缺签/字段不一致/过期/重放均拒绝；验签通过后才消耗 nonce；日志脱敏。"),
    "P17": ("用户每日提问次数", "按账号限制每日提问次数（默认 30 次，Asia/Shanghai 自然日重置，管理员豁免）；MySQL 条件更新在 SSE 建立前扣次，与消息写入共用事务；超限返回 429 + 业务码 4002；前端展示余额与恢复时间。"),
    "P18": ("文档删除、幂等与失败恢复", "管理员确认删除（SUCCESS→DELETING→DELETED，失败 DELETE_FAILED）；按主键/状态/操作 ID 条件更新；Python 线程池清理向量与原文件；超时扫描标记失败、手动重试；保留历史引用与审计。"),
    "P19": ("PDF / DOCX 在线解析", "单次上传 MD/TXT/PDF/DOCX；PDF 坐标分栏、同行对齐与表格交叉核对；DOCX 按原文顺序遍历、消除合并单元格重复；对照预览；写入失败按文档 ID 补偿；拒绝扫描/加密/损坏/无正文文件。"),
    "P20": ("向量基线、BM25 与 RRF 融合", "固化 12 条核心题与 18 条条号题评测；BM25 关键词检索 + RRF 融合；ChatService.buildRequest 到 pipeline.py 的模式透传（未指定沿用 VECTOR）；索引重建/新增/替换/删除与失败补偿；BM25 故障回退向量。"),
    "P21": ("Qwen 重排与效果比较", "接入百炼 qwen3.7-text-rerank，融合后截断前重排；模型/候选数/开关/超时外置；区分向量相似度、融合分与重排分；同数据集比较纯向量、混合、混合加重排三组并给出回退办法。"),
    "P22": ("文档级 ACL（移至三期）", "二期不开发：仅保留 permission 元数据占位与可见性现状，不新增授权接口、管理页面、检索过滤或授权范围签名字段。授权主体、存量兼容、双路过滤、撤权后可见性等留待三期定义。"),
    "P23": ("人工审核后端与原始条款", "由 .env 全局开关控制；消息持久化审核策略；区分生成状态与审核状态（草稿/待审/通过/驳回）；审核队列与原始条款核对；审核路由单独鉴权；学生端在通过前不得泄露草稿或引用。"),
    "P24": ("审核员页面与学生端回传", "审核队列、草稿、原始条款、审批操作与前端路由守卫；学生端展示待审及终态，支持离开后重进会话；按确定回传方式获取结果；驳回不展示正文；刷新/断线重连/并发审批提示正确；移动端无横向溢出。"),
    "P25": ("双机生产基线（本次不执行）", "NFR-02/06/08 留待后续部署专项；双机拓扑、MySQL 迁移、安全组、NTP 不在本地交付范围；后续迁出 MySQL 须同步评估 CD 与 db-migrate 依赖并做备份、切换、恢复演练。"),
    "P26": ("mTLS、密钥轮换与内部访问审计", "本地测试 CA 与证书；Java 客户端证书、Python 校验客户端 CA；核对主机名/SAN/有效期；HMAC 多 key-id 新旧密钥重叠窗口；审计记录调用方/方法/key-id/trace/结果并排除私钥、签名与原文。"),
    "P27": ("WireGuard 私网隧道（本次不执行）", "不接入服务器、不调整公网端口、不建立隧道；后续跨机部署时结合 Q-16 评估已有私网与 WireGuard；P26 与 P28 均可独立在本地验收。"),
    "P28": ("深度探活、监控告警与性能基线", "补齐 Python HealthCheck(deep=true) 的依赖检查（Qdrant/Embedding/LLM/存储状态、耗时、脱敏原因）；Java 聚合真实依赖状态；本地指标与模拟告警接收端验证触发及恢复；记录可复现基线。"),
    "P29": ("Redis Streams 异步入库（条件项）", "仅在明确需要异步任务且具备 Redis 环境时执行；可靠暂存位置、任务标识、状态查询与前端进度；MySQL 为状态依据；消费确认、限次重试、退避、补偿与人工恢复；未启用时保留同步入库。"),
    "P30": ("本地综合回归与联调验收", "固定版本/配置/启用项，使用隔离本地测试库与集合；汇总 Java/Python/Web 自测结果并记录命令、环境与结果；Web→Java→Python→Qdrant/模型/MySQL 页面联调；覆盖审核开关两种模式、删除与监控恢复；交付本地复现步骤与验收记录。"),
}

rows = []
for it in plan:
    code = it["code"]
    src = it["source"]
    name, desc = (phase1 if src == "一期" else phase2)[code]
    rows.append({
        "title": f"【{src}】{code} {name}",
        "type": "任务",
        "owner": it["owner"],
        "start": f"{it['start']} 09:00",
        "end": f"{it['end']} 18:00",
        "priority": "普通",
        "description": desc,
        "source": src,
        "code": code,
    })

with open(base + "/fill-data.json", "w", encoding="utf-8") as f:
    json.dump(rows, f, ensure_ascii=False, indent=2)

print(f"wrote {len(rows)} rows")
for r in rows[:3]:
    print(r["title"], "|", r["owner"], "|", r["start"], "~", r["end"])
print("...")
for r in rows[-2:]:
    print(r["title"], "|", r["owner"], "|", r["start"], "~", r["end"])
