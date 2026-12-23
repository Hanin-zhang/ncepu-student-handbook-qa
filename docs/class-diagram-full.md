# student-rag 完整类图说明文档

## 1. 文档信息

| 项 | 内容 |
|---|---|
| 文档名称 | student-rag 完整类图说明 |
| 生成日期 | 2026-12-23 |
| 图源文件 | `docs/class-diagram-full.mermaid` |
| 覆盖范围 | `java-service/src/main/java`（生产代码，含嵌套类 / record / enum / interface）+ `python-rag/app`（排除 `app/grpc_gen` 生成代码） |
| 不包含 | `java-service/src/test` 测试类；`web/src` 前端 TypeScript 类型与 Vue 组件（见 §7 附录，未画入类图） |
| 节点统计 | **240 个节点**：Java 162 个（141 个 class / record / 嵌套类 + 17 个 interface + 4 个 enum）；Python 78 个类 |
| 分组统计 | **19 个 namespace**（Java 14 个 + Python 5 个） |
| 关系统计 | **252 条关系**：继承 10 条、实现 11 条（继承 / 实现合计 21 条）；组合 18 条、聚合 3 条、关联 114 条、依赖 96 条（关联 / 依赖合计 210 条） |
| 与旧图关系 | 本图是 `docs/class-diagram.mermaid`（旧版设计类图，仅覆盖部分设计与 VO）的超集；旧图中与实际实现不一致的命名 / 职责不在本图沿用 |

> 统计口径：只统计源码中定义的项目内类型。异常基类、框架接口、生成代码（`com.ncepu.rag.grpc.*`、`app.grpc_gen` 等）不建节点，仅在 §6 中列出；成员只保留 2~5 个主要成员，不代表完整签名。

**阅读顺序**：先看 §4 了解 19 个分组与规模，再看 §5 把握核心继承 / 协议实现，§6 查外部依赖，§8 查全部 240 个类名，§9 查裁剪与不确定点；前端类型与组件见 §7。

## 2. 产出文件说明

| 文件 | 形式 | 说明 |
|---|---|---|
| `docs/class-diagram-full.mermaid` | Mermaid `classDiagram` 源文件（唯一事实源） | 19 个 `namespace` 分组、240 个类节点、252 条关系；所有关系行统一追加在 namespace 块之后，便于去重与维护。可直接用 Mermaid CLI / IDE 插件渲染 |
| `docs/class-diagram-full.svg` | 自包含 SVG 预览（已生成） | 内嵌 Mermaid 文本 + 内嵌 JS，浏览器打开即可完成布局并显示图表（**非静态矢量路径**）。如需静态矢量 SVG，可用 Mermaid CLI 渲染 `.mermaid` 源文件，或在浏览器打开后导出静态 SVG |
| `docs/class-diagram-full.html` | iframe 预览页（已生成） | 以 `<iframe>` 嵌入上述 `.svg` 预览，便于在浏览器中直接查看与缩放 |

> 三个文件均已生成：`.mermaid` 为唯一事实源，`.svg` 与 `.html` 是基于同一份 Mermaid 文本的配套浏览器预览产物，不影响 `.mermaid` 的事实源地位。

**生成方式**：
1. 使用 `codebase-memory-mcp` 对仓库建索引并查询类 / 关系，再**逐文件读取源码核对**成员与关系，避免只依赖静态索引漏项。
2. 按模块拆为 A（controller + service）、B（config + security + sse + client + storage + title + common + root）、C（mapper + entity + dto）、D（`app/rag` + `app/store`）、E（`app/models` + `app/common` + `app` 根）5 个片段，按 A→B→C→D→E 合并并去除重复关系。
3. 环境无可用 Mermaid 渲染器，故 SVG 预览采用「SVG 内嵌 Mermaid 文本 + 内嵌 JS 布局渲染」方案，而非预渲染的静态矢量路径；Mermaid 语法兼容性由源文件保证。

## 3. 图例

**可见性**：`+` public / 默认公开；`-` private；`#` protected / Python 私有约定；`~` package-private（本图基本用 `-` 表达私有）。

**关系符号**：

| 符号 | 含义 | 示例 |
|---|---|---|
| `<\|--` | 继承（extends） | `ChatException <\|-- DailyQuotaExceededException` |
| `<\|..` | 实现（implements / Protocol 结构化实现） | `SseSink <\|.. EmitterSseSink` |
| `*--` | 组合（强拥有，随主体生命周期） | `ChatSseEvents *-- ChatSseEvents_Started` |
| `o--` | 聚合（弱拥有 / 集合） | `ParserRegistry o-- BaseParser` |
| `-->` | 关联（字段持有、注入） | `ChatController --> ChatService` |
| `..>` | 依赖（方法使用、异常抛出、参数 / 返回引用） | `ChatService ..> ChatContext` |

**构造型（ stereotype）**：`<<Service>>`、`<<REST Controller>>`、`<<Controller>>`（异常处理器）、`<<Configuration>>`、`<<Configuration Properties>>`、`<<Component>>`、`<<Mapper>>`、`<<Entity>>`、`<<interface>>`、`<<enumeration>>`、`<<record>>`、`<<Exception>>`、`<<dataclass>>`、`<<Protocol>>`、`<<ABC>>`、`<<utility>>`（`ChatSseEvents`，以及部分未标构造型的 final 工具类）、`<<Spring Boot App>>`（`RagApplication`）。

## 4. 模块分组表（19 个 namespace）

| # | namespace | 中文说明 | 源码包 / 目录 | 类数 |
|---|---|---|---|---|
| 1 | `Java_Controller` | 用户侧控制器：登录、会话、问答、模型列表、健康检查 | `com.ncepu.rag.controller` | 7 |
| 2 | `Java_Controller_Admin` | 管理端控制器与异常处理器 | `com.ncepu.rag.controller.admin` | 9 |
| 3 | `Java_Service` | 业务服务层、领域 record 与服务异常 | `com.ncepu.rag.service` | 22 |
| 4 | `Java_Config` | 配置属性绑定、启动 Runner、定时清理与 Spring 配置 | `com.ncepu.rag.config` | 24 |
| 5 | `Java_Security` | JWT、认证过滤器、安全入口与当前用户工具 | `com.ncepu.rag.security` | 7 |
| 6 | `Java_Sse` | SSE 桥接、发送器、事件映射与帧模型 | `com.ncepu.rag.sse` | 7 |
| 7 | `Java_Client` | gRPC 客户端、HMAC 签名与拦截器 | `com.ncepu.rag.client` | 9 |
| 8 | `Java_Storage` | 头像存储接口及本地 / OSS 实现 | `com.ncepu.rag.storage` | 3 |
| 9 | `Java_Title` | 会话标题规则与异步生成服务 | `com.ncepu.rag.title` | 2 |
| 10 | `Java_Common` | 统一响应、错误码、TraceId 工具 | `com.ncepu.rag.common` | 3 |
| 11 | `Java_Root` | Spring Boot 启动类 | `com.ncepu.rag` | 1 |
| 12 | `Java_Mapper` | MyBatis-Plus / 注解 SQL Mapper | `com.ncepu.rag.mapper` | 12 |
| 13 | `Java_Entity` | 数据库实体与状态 / 角色枚举 | `com.ncepu.rag.entity` | 14 |
| 14 | `Java_Dto` | 请求 / 响应 DTO、视图对象与 SSE 事件 record | `com.ncepu.rag.dto` | 42 |
| 15 | `Py_Rag` | 文档解析、分块、护栏、检索、重排、生成与 SSE 文本流 | `python-rag/app/rag` | 48 |
| 16 | `Py_Store` | Qdrant / 内存向量存储、BM25、文件存储与删除池 | `python-rag/app/store` | 10 |
| 17 | `Py_Models` | LLM Provider、模型注册表与配置异常 | `python-rag/app/models` | 11 |
| 18 | `Py_Common` | 防重放 NonceCache | `python-rag/app/common` | 1 |
| 19 | `Py_App` | Settings、gRPC 拦截器、RagService 入口、ingest 数据结构 | `python-rag/app`（`config.py` 等） | 8 |
| — | **合计** | — | **14 Java namespace + 5 Python namespace** | **240** |

## 5. 关键继承 / 实现关系清单

**Java（5 条：4 条实现 + 1 条继承）**
- 继承：`ChatException <|-- DailyQuotaExceededException`
- 实现：`SseSink <|.. EmitterSseSink`；`ChatStreamer <|.. RagServiceClient`；`AvatarStorage <|.. LocalAvatarStorage`、`AvatarStorage <|.. OssAvatarStorage`
- 说明：`BaseMapper<T>`、`ApplicationRunner`、`OncePerRequestFilter` 等外部基类 / 接口不画节点，详见 §6。

**Python（16 条：`Py_Rag` 9 条 + `Py_Models` 7 条）**
- `Py_Rag` 继承（4）：`BaseParser <|-- OfficeParser`；`OfficeParser <|-- PdfParser`、`OfficeParser <|-- DocxParser`；`BaseParser <|-- MarkdownParser`
- `Py_Rag` 实现（5，`<|..` 表达 Protocol 结构化实现）：`Embedder <|.. FastEmbedder`、`Embedder <|.. DashScopeEmbedder`；`TokenCounter <|.. CharRatioCounter`、`TokenCounter <|.. TiktokenCounter`；`RerankerProvider <|.. QwenReranker`
- `Py_Models` 继承（5）：`LLMError <|-- LLMRateLimitedError`、`LLMTimeoutError`、`LLMInvalidRequestError`、`LLMUnavailableError`、`LLMConfigurationError`
- `Py_Models` 实现（2）：`LLMProvider <|.. OpenAICompatibleProvider`、`LLMProvider <|.. MockLLMProvider`

> 全图继承 / 实现共 21 条；其余为组合 18 条、聚合 3 条、关联 114 条、依赖 96 条（关联 / 依赖合计 210 条），合计 252 条。Python 的 `base` 为 `RuntimeError` / `Exception` / `ValueError` / `abc.ABC` / `typing.Protocol` / `grpc.aio.ServerInterceptor` 等，属外部或标准库基类，不画节点。

## 6. 外部依赖与无法解析类

### 6.1 Java 外部依赖（不建节点）
- **Spring Framework / Spring Boot / Spring MVC**：`SseEmitter`、`ResponseEntity`、`TransactionTemplate`、`ApplicationRunner`、`WebMvcConfigurer`、`MultipartFile`、`MultipartHttpServletRequest`、`HttpServletRequest`、`HttpServletResponse`、`FilterChain`、`@RestControllerAdvice`、`@ExceptionHandler`、`@Configuration`、`@Bean`、`@Component`、`@Service`、`@Value`、`@ConfigurationProperties`、`@PreDestroy` 等；MVC 异常 `MethodArgumentNotValidException`、`HttpMessageNotReadableException`、`MissingServletRequestParameterException`、`MethodArgumentTypeMismatchException`、`MaxUploadSizeExceededException`、`MissingServletRequestPartException`
- **Spring Security**：`PasswordEncoder`、`SecurityFilterChain`、`HttpSecurity`、`CorsConfigurationSource`、`OncePerRequestFilter`、`UsernamePasswordAuthenticationFilter`、`AuthenticationEntryPoint`、`AccessDeniedHandler`、`AccessDeniedException`、`AuthenticationException`
- **Spring Mail**：`JavaMailSender`、`MimeMessage`、`MimeMessageHelper`
- **MyBatis-Plus / MyBatis**：`BaseMapper<T>`（10 个 Mapper 的外部泛型基接口）、`@TableName`、`@TableId`、`IdType`、`@Mapper`、`@Param`、`@Select` / `@Insert` / `@Update` / `@Delete`
- **Jakarta Servlet / Validation**：`jakarta.servlet.http.*`、`jakarta.servlet.FilterChain`、`jakarta.validation.constraints.NotBlank / Size`
- **JJWT**：`io.jsonwebtoken.Jwts`、`Claims`、`JwtException`、`Keys`
- **Jackson**：`ObjectMapper`；**SLF4J**：日志门面；**Aliyun OSS**：对象存储上传；**SnakeYAML**：`Yaml`；**JDK**：`RuntimeException`、`Clock`、`SecretKey`、`SecretKeySpec`、`Path`、`HttpClient`、`ExecutorService`、`ScheduledExecutorService`、`BooleanSupplier`、`StringBuilder`、`java.time.*`、`java.math.BigDecimal`、`java.util.List / Map / Set / EnumMap / EnumSet` 等标准库类型
- **gRPC / Protobuf 生成类（无法作为项目内节点解析，见 §6.3）**：`com.ncepu.rag.grpc.*`（`ChatRequest`、`ChatChunk`、`ChatEventType`、`Citation`、`RefusalInfo`、`ErrorInfo`、`DocumentMeta`、`DocumentChunk`、`IngestResult`、`OperationResult`、`HealthRequest`、`HealthResponse`、`PreviewRequest`、`DeleteDocumentRequest`、`BannedWord` 等）；`io.grpc.*`（`ManagedChannel`、`Channel`、`CallOptions`、`Metadata`、`MethodDescriptor`、`ClientCall`、`StreamObserver`、`Status`、`StatusRuntimeException`、`ClientInterceptor`、`RagServiceGrpc` 及其 Stub 等）

### 6.2 Python 外部依赖（不建节点）
- **gRPC**：`grpc`、`grpc.aio.ServerInterceptor`、`grpc.StatusCode`、`grpc.aio.AbortError`
- **向量库**：`qdrant_client`（`QdrantClient`、`Distance`、`Filter` 等 models）
- **HTTP**：`httpx`（`AsyncClient`、`AsyncBaseTransport`、`Timeout`、`TimeoutException`、`RequestError`）
- **配置与校验**：`pydantic`（`Field`、`ValidationError`、`model_validator`）、`pydantic_settings`（`BaseSettings`、`SettingsConfigDict`）
- **模型与检索**：`dashscope.Client`、`fastembed.TextEmbedding`、`tiktoken.Encoding`、`jieba.Tokenizer`、`rank_bm25.BM25Plus`
- **文档解析**：`python-docx`、`PyMuPDF / fitz`、`mammoth`、`markdown_it.MarkdownIt`、`pdfplumber`、`zipfile`
- **标准库**：`typing`（`Mapping`、`Sequence`、`AsyncIterator`、`Any`）、`dataclasses`、`abc`（`ABC`、`abstractmethod`）、`asyncio`（`Lock`、`Semaphore`、`Condition`）、`collections.OrderedDict`、`threading.Thread`、`concurrent.futures.ThreadPoolExecutor`；内建基类 `RuntimeError`、`Exception`、`ValueError`、`str`、`Enum`

### 6.3 无法解析 / 生成代码（不画节点，仅文字标注）
- **Java `com.ncepu.rag.grpc.*`**：由 protoc / protobuf-maven-plugin 生成，不在 `src/main/java` 源码目录，无法按源码解析为类图节点；`io.grpc.*` 为运行库。
- **Python `app/grpc_gen/rag_service_pb2.py`、`rag_service_pb2_grpc.py`**：protoc 生成代码，已排除出统计范围；`app/grpc_gen_loader.py` 仅负责导出 `pb2` / `pb2_grpc`，无类定义。
- **同名不同物**：`app.grpc_gen` 的 `pb2.DocumentMeta`（`ReceivedIngest.meta` 的类型）与 `app/rag/chunker.py` 的本地 `DocumentMeta`（`Py_Rag` 节点）同名但不是同一个类，图中只画后者。
- 上述生成类与外部 SDK 类型只在成员签名 / 关系文字说明中出现，不建立类节点，也不画到外部类型的连线。

## 7. 前端附录（非类，未入类图）

`web/src/api/*.ts` 中的 `interface` / `type`（共 27 个名称；`chatApi.ts` 无类型定义）：
- `types.ts`（23）：`ApiResponse<T>`、`PageResult<T>`、`LoginResp`、`CurrentUser`、`ModelItem`、`ModelList`、`DailyQuota`、`SessionItem`、`SessionMemoryResp`、`SessionTitleResp`、`Citation`、`MessageItem`、`DocumentItem`、`DocumentDeleteResult`、`DocumentChunk`、`DocumentDetail`、`BannedWord`、`ChatLogItem`、`AuditLogItem`、`ComponentHealth`、`DependencyHealth`、`AggregateHealth`、`SelfHealth`
- `auth.ts`（1）：`EmailLoginResp`
- `chat.ts`（2）：`SseEvent`（type 联合）、`StreamHandlers`（interface）
- `client.ts`（1）：`RequestOptions`（interface）；另含 `class ApiError`
- 注：`ErrorCode` 为 `as const` 值对象而非 interface / type，未计入。

Vue 组件文件（`Glob web/src/**/*.vue`，共 25 个）：
- 根：`web/src/App.vue`
- `views/`：`HomeView.vue`、`LoginView.vue`、`ChatView.vue`、`ForbiddenView.vue`
- `views/admin/`：`BannedWordsView.vue`、`ChatLogsView.vue`、`HealthView.vue`、`DocumentsView.vue`、`AuditLogsView.vue`
- `components/`：`AppShell.vue`、`DocumentDeleteDialog.vue`、`DocumentDetails.vue`、`DocumentPreview.vue`、`EmptyState.vue`、`ErrorBanner.vue`、`PaginationBar.vue`、`UserMenu.vue`
- `components/chat/`：`CitationList.vue`、`MessageItem.vue`、`ModelPicker.vue`、`SessionSidebar.vue`
- `components/login/`：`CodeInput.vue`、`Mascot.vue`、`ParticleField.vue`

## 8. 完整类清单（240 个）

> 按 namespace 列出，名称与 `class-diagram-full.mermaid` 中的 `class` 声明逐一对应。

**Java_Controller（7）**：AuthController, AuthControllerExceptionHandler, ChatController, ChatControllerExceptionHandler, ChatModelController, HealthController, SessionController

**Java_Controller_Admin（9）**：AdminAuditLogController, AdminBannedWordController, AdminBannedWordExceptionHandler, AdminChatLogController, AdminDocumentController, AdminDocumentExceptionHandler, AdminHealthController, AdminLogExceptionHandler, AdminPreviewController

**Java_Service（22）**：AdminLogQueryService, AuditService, AuthService, AvatarService, BannedWordException, BannedWordService, BannedWordService_Normalized, BannedWordSnapshot, ChatContext, ChatException, ChatOutcome, ChatService, DailyQuotaExceededException, DailyQuotaService, DocumentDeletionService, DocumentQueryService, DocumentService, EmailAuthService, EmailCodeService, HealthService, ReplayData, SessionService

**Java_Config（24）**：AppProperties, AppProperties_Hmac, AppProperties_Rag, AppProperties_Rag_Tls, AppProperties_Rag_Timeouts, AppProperties_Jwt, AppProperties_Sse, AppProperties_SearchMode, AppProperties_Chat, AppProperties_Cors, AppProperties_Upload, AppProperties_DailyQuota, AvatarWebConfig, ChatPendingSweeper, ConfigSummaryLogger, DocumentDeletingSweeper, ModelCatalog, ModelCatalog_Loaded, ModelCatalog_ModelInfo, P08AdminBootstrapRunner, PasswordEncoderConfig, SecurityConfig, SseConfig, TitleProperties

**Java_Security（7）**：AuthException, AuthUser, CurrentUser, JwtAuthFilter, JwtService, RestAccessDeniedHandler, RestAuthEntryPoint

**Java_Sse（7）**：ChatEventMapper, EmitterSseSink, SseBridgeSettings, SseFrame, SseSender, SseSink, SseStreamBridge

**Java_Client（9）**：ChatStreamer, GrpcClientConfig, HmacClientInterceptor, HmacPayloadBuilder, HmacSigner, RagChatCall, RagServiceClient, RagServiceClient_IngestSpec, RagServiceClient_InputStreamSupplier

**Java_Storage（3）**：AvatarStorage, LocalAvatarStorage, OssAvatarStorage

**Java_Title（2）**：TitleRules, TitleService

**Java_Common（3）**：ApiResponse, ErrorCodes, TraceId

**Java_Root（1）**：RagApplication

**Java_Mapper（12）**：AuditLogMapper, BannedWordMapper, ChatCitationMapper, ChatMessageMapper, ChatSessionMapper, DailyQuotaMapper, DocChunkMetaMapper, DocDocumentMapper, EmailVerificationCodeMapper, SysRoleMapper, SysUserMapper, SysUserRoleMapper

**Java_Entity（14）**：AuditLog, BannedWord, ChatCitation, ChatMessage, ChatMessageStatus, ChatRole, ChatSession, DocChunkMeta, DocDocument, DocumentStatus, EmailVerificationCode, SysRole, SysUser, SysUserRole

**Java_Dto（42）**：AggregateHealthView, AggregateHealthView_ComponentHealth, AggregateHealthView_DependencyView, AuditLogView, BannedWordRequest, BannedWordView, ChatCitationView, ChatLogView, ChatReq, ChatSseEvents, ChatSseEvents_Started, ChatSseEvents_Content, ChatSseEvents_Citation, ChatSseEvents_Refusal, ChatSseEvents_ErrorEvent, ChatSseEvents_Done, ChatSseEvents_Ping, CurrentUserResp, DailyQuotaView, DocumentChunkView, DocumentDeleteResult, DocumentDetailView, DocumentView, EmailCodeReq, EmailLoginReq, EmailLoginResp, HealthView, LoginReq, LoginResp, MessageView, ModelListView, ModelListView_ModelItem, PageResult, SessionCreateReq, SessionCreatedResp, SessionMemoryReq, SessionMemoryResp, SessionTitleReq, SessionTitleResp, SessionView, UpdateProfileReq, UploadResult

**Py_Rag（48）**：BannedHit, PyBannedWord, BannedWordMatcher, DocxParser, PdfParser, OfficeParser, Chunk, DocumentMeta, StructureAwareChunker, QueryContext, DashScopeEmbedder, FastEmbedder, AnswerContent, AnswerRefusal, AnswerResult, AnswerStream, CitationData, Guard, GuardConfigError, GuardReason, GuardResult, HybridRetriever, CleanupFailed, Embedder, IngestOutcome, KeywordRetriever, BaseParser, Block, EmptyDocumentError, MarkdownParser, ParsedDocument, ParserRegistry, Section, UnsupportedFormatError, QwenReranker, RerankTrace, Reranker, RerankerProvider, RetrievalError, RetrievedChunk, VectorRetriever, Skill, SkillLoadError, SentenceFramer, StreamingTextFilter, CharRatioCounter, TiktokenCounter, TokenCounter

**Py_Store（10）**：BM25Store, DeleteBusy, DeleteQueueFull, DocumentDeletionPool, FileStore, FileStoreError, IncomingFile, StoredFile, MemoryStore, QdrantStore

**Py_Models（11）**：LLMConfigurationError, LLMError, LLMInvalidRequestError, LLMProvider, LLMRateLimitedError, LLMTimeoutError, LLMUnavailableError, MockLLMProvider, ModelRegistry, OpenAICompatibleProvider, ProviderSpec

**Py_Common（1）**：NonceCache

**Py_App（8）**：Settings, ConfigError, HmacInterceptor, TraceLogInterceptor, RagService, IngestAbort, ReceivedIngest, PyInvalid

## 9. 已知限制与不确定点

### 9.1 统计与关系口径
- **关系统计**：对 `docs/class-diagram-full.mermaid` 的 252 条关系行（位于 namespace 块之外，已排除注释行与空行）逐行精确统计：继承（`<|--`）10 条、实现（`<|..`）11 条、组合（`*--`）18 条、聚合（`o--`）3 条、关联（`-->`）114 条、依赖（`..>`）96 条；合计 252 条，其中继承 / 实现 21 条、关联 / 依赖 210 条。与 240 个类节点、19 个 namespace 的口径一致。
- **成员裁剪**：每类只列 2~5 个「主要成员」，省略 getter / setter、private 辅助方法、部分字段及构造器；部分签名省略泛型实参（如 `List`、`PageResult`、`ApiResponse`）与 `ResponseEntity` / `SseEmitter` 泛型；`AppProperties`、`Settings`、`ProviderSpec`、`ErrorCodes`、`DocumentStatus` 等按规则截取代表性成员或常量。
- **关系补充依据源码**：部分关系（如 `ChatService --> TitleService / AuditService / ChatMessageMapper`、`DocumentService --> AppProperties`）来自源码字段而非已列成员；`RagService` 实际还使用 `Guard` / `Skill` / `ParserRegistry` / `StructureAwareChunker` / `DocumentMeta` / `CharRatioCounter` / `CleanupFailed` / `IngestOutcome`，为控制边数量未全部连线；`SecurityConfig` 等对 Spring 类型的方法参数不画线。

### 9.2 命名与重命名
- Python 重命名：`BannedWord` → `PyBannedWord`（与 Java `BannedWord` 实体区分）、`_OfficeParser` → `OfficeParser`、`_IngestAbort` → `IngestAbort`、`_ReceivedIngest` → `ReceivedIngest`、`Invalid` → `PyInvalid`。
- Java 嵌套类统一用 `Outer_Inner` 命名：如 `AppProperties_Hmac`、`ModelCatalog_Loaded`、`AggregateHealthView_ComponentHealth`、`ChatSseEvents_Started`、`BannedWordService_Normalized`、`RagServiceClient_IngestSpec`。
- `PyInvalid` 源码实际位于 `python-rag/app/rag/binary_worker.py`（`class Invalid(Exception)`），按命名空间清单归入 `Py_App`；`PyBannedWord` / `OfficeParser` 等为展示名而非源码类名。
- Python 私有成员省略源码前导下划线，只用 `-` 表示可见性；异常类按 0~1 行处理（如 `LLMError` 仅列 `code`，子类覆写的类属性未逐行列出）。

### 9.3 无关系边 / 特殊类
- `ChatSseEvents` 为 `public final class` + 私有构造器的工具类（`<<utility>>`），无字段与业务方法，仅通过 7 条 `*--` 指向嵌套 SSE 事件 record；其嵌套 record 均标 `<<record>>`。
- **无关系边的类**（未出现在任何关系行中，共 10 个）：`RagApplication`（启动类，仅 `main`）、`AvatarWebConfig`（只读 `avatar.local-dir`，不持有项目内类）、`ErrorCodes`（静态常量与静态方法，调用点不连线）、`QueryContext`（纯数据 dataclass，由模块级函数构造）、`IngestOutcome`（纯数据返回体）、`SkillLoadError`（模块级加载函数抛出，无项目内引用目标）、`TraceLogInterceptor`（拦截器基类，仅被模块级函数使用）、`ConfigError`（`load_settings` 抛出）、`PyInvalid`（`binary_worker` 内部异常，无连线）、`GuardConfigError`（配置校验异常，无项目内引用）。它们仍作为正式节点保留在图中。
- 部分实现类未显式继承 Protocol（`FastEmbedder`、`DashScopeEmbedder`、`CharRatioCounter`、`TiktokenCounter`、`QwenReranker`），图中用 `<|..` 表达结构化实现；`LLMProvider` 外部基类 `abc.ABC`、`HmacInterceptor` / `TraceLogInterceptor` 外部基类 `grpc.aio.ServerInterceptor` 均未画节点。
- `ChatService`、`DailyQuotaService`、`BannedWordService` 的 throw 点多处涉及 `ChatException` / `DailyQuotaExceededException`，仅在异常处理器和 `DailyQuotaService ..> DailyQuotaExceededException` 处体现，未对每个 throw 点单独建线；`ChatControllerExceptionHandler` 对 `AuthException` 的处理、`AdminDocumentExceptionHandler` 同时作用于 `AdminDocumentController` 与 `AdminPreviewController` 的「切面绑定」也未画线。

### 9.4 范围与预览限制
- 测试类（`java-service/src/test`）未纳入；`web/src` 的 TypeScript 类型、`ApiError` 与 25 个 `.vue` 组件仅见 §7 附录。
- `.svg` 预览为浏览器端脚本渲染版，不是静态矢量路径；若需用于文档排版或离线归档，建议在浏览器打开后导出静态 SVG，或直接以 `mermaid-cli` 渲染 `class-diagram-full.mermaid`。
- 原有的 `docs/class-diagram.mermaid` 为早期设计口径，存在与实现不一致的类名 / 返回类型，已被本图取代；如有冲突以本图与生产源码为准。
