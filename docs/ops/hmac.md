# P16 服务间认证与本地联调

Java 与 Python 在现有 TLS 通道上强制执行 HMAC-SHA256。五个 RPC 共用同一套认证，包含健康检查。网页、SSE 和 JWT 接口保持原样。P18 已接入 [文档删除与手动重试](../P18-实现说明.md)。

## 配置和兼容性

| 变量 | 约定 |
|---|---|
| `HMAC_KEY_ID` | 两侧使用同一个标识，字符集为 `[A-Za-z0-9._-]`，长度 1～64 |
| `HMAC_SECRET` | 两侧使用相同的随机密钥。建议在可信本地环境用 `openssl rand -hex 32` 生成，将输出原文作为 UTF-8 字节使用，不做 hex 解码。真实密钥只写本地环境或被忽略的 `.env` |
| `HMAC_CLOCK_SKEW_SECONDS` | 默认 60，可设 1～600。由 Python 按 Unix 秒判断，含左右边界 |
| `NONCE_CACHE_MAX` | Python 进程内记录数上限，默认 20000，必须为正 |

`MEMORY_GATEWAY_TOKEN` 继续独立控制长期记忆。请勿记录完整请求头、签名、网关令牌或用户正文。新版 Python 拒绝所有未签名调用，旧 Java 和直连脚本需要同步升级。升级前先核对两侧配置，回退时保持版本配套。本次只做本地联调。

## 调用顺序

1. Java 对空或不合法的 trace 只生成一次新值，保证 `x-request-id` 和消息体 `trace_id` 相同。合法 trace 沿用 `TraceId` 的 1～64 位白名单。每次 RPC 生成独立 nonce，即使复用同一 trace 也不复用认证头。
2. `RagServiceClient` 先构造业务摘要，经单次调用的 `CallOptions` 传入 Channel 级 `HmacClientInterceptor`，在 `start` 时注入签名头。同步、异步、SSE 可取消流共用该路径。
3. Python 在进入业务前检查认证头唯一性、格式、key-id、时间窗、trace 一致性并重算签名，使用 `hmac.compare_digest` 比较。仅验签成功才原子登记 nonce。
4. 上传提前通过 `x-file-sha256` 发送已签名的文件摘要声明。首帧验签成功后才创建临时文件。后续帧检查 trace、文档身份及帧序号。尾帧摘要、签名声明、落盘摘要和字节数均匹配后才解析、向量化。校验失败清理本次临时文件，保留此前已存在的正式文件。

## v1 跨语言规范

以 [共享样例](../../testdata/hmac_golden.json) 为准。`proto_hex` 仅用于还原测试输入。实际签名使用显式字段编码，字段形式为 `字段名=值的 UTF-8 字节数:值`，每个字段末尾有 LF，包括空值。数字用十进制，布尔用 1 / 0，摘要和签名均为小写十六进制。

| RPC | 摘要字段顺序 |
|---|---|
| HealthCheck | `deep` |
| PreviewDocument | `document_id, original`（原始 PDF 为 1，解析快照为 0）。读取单块正文时 `original=0`，按顺序追加 `chunk_index`，包括序号 0。未提供序号时沿用原签名。 |
| DeleteDocument | `document_id, operator_id` |
| IngestDocument | `document_id, file_name, size_bytes, sha256, title, version, source, permission, uploader_id, mime_type` |
| Chat | `user_id, session_id, model_id, question, banned_words_version, banned_words_digest, memory_enabled, history_count`，逐轮 `role, content`，`roles_count`，逐项 `user_role`，`has_retrieval`。存在检索选项时追加 `top_k, score_threshold, mode` |

P16 补充了一期详细设计中尚未覆盖的业务字段。列表均按请求顺序编码。违禁词摘要按每项 `scope, word, match_type` 使用同一长度前缀编码后取 SHA-256，空列表取空字节串摘要。该约定取代旧设计中排序后用分隔符拼接词表的做法。检索阈值采用 IEEE 754 binary32 的 8 位大端十六进制，NaN 统一为 `7fc00000`，`mode` 用枚举数值。

签名输入是以下六行的 UTF-8 原文。用 LF 连接，最后一行无换行。使用共享密钥计算 HMAC-SHA256，结果放入 `x-signature`。`x-key-id` 用于选择已配置的密钥。

```text
v1
不含前导斜杠的完整方法名，例如 rag.RagService/Chat
x-timestamp 的十进制 Unix 秒
x-nonce 的 32 位小写十六进制串
x-request-id
上述业务字段编码的 SHA-256 摘要
```

## 防重放与故障定位

缓存由单个 Python 进程内所有请求共享。用单调时钟记录有效期，每次登记时按到期顺序清理。TTL 为 `2 × 时间窗 + 1 秒`，默认 121 秒，额外一秒覆盖整数时间戳的闭区间。并发重复请求只有一个可登记。容量用尽时拒绝新请求，不提前淘汰有效记录。进程重启会清空缓存，多进程没有共享防重放能力。需要多实例时应先实现共享的原子登记与过期机制。

| 现象 | 检查与处理 |
|---|---|
| `3001` / `UNAVAILABLE` | 先查进程、地址、TLS 信任链、证书 SAN 和端口 |
| `3004` / `missing auth header` 或 `duplicate auth header` | 检查直连脚本版本和认证头注入次数，上传还要有摘要头 |
| `3004` / `invalid auth header`、`trace mismatch` 或 `invalid signature` | 核对 key-id、两端密钥来源、请求头与消息 trace、字段顺序及固定样例。不要打印密钥比对 |
| `3004` / `clock skew` | 检查系统时钟和秒、毫秒单位 |
| `3004` / `replay` | 每次新 RPC 必须重新生成时间戳、nonce 和签名 |
| `RESOURCE_EXHAUSTED` / `nonce cache full` | 映射为服务不可用 3001，检查调用量和容量，不清除有效记录 |
| `2002` / `FAILED_PRECONDITION` | 检查文件预扫、发送和落盘的字节数与摘要，确认文件在两遍读取之间未改变 |

SSE 已开始时认证失败通过 `RAG_AUTH_FAILED` 事件返回。日志可按 trace 和方法定位。不要启用会打印原始 Metadata 的传输调试日志。

## 本地自测

需要 JDK 21、Maven、Python 3.11、OpenSSL。使用已安装 `python-rag/requirements.txt` 的 Python 环境。从仓库根目录执行以下命令。

```sh
cd python-rag
python -m grpc_tools.protoc -I../proto --python_out=app/grpc_gen --grpc_python_out=app/grpc_gen ../proto/rag_service.proto
python -m pytest -o addopts= -q
cd ..
mvn -f java-service/pom.xml test
python scripts/verify_p16.py
```

[联调脚本](../../scripts/verify_p16.py) 只监听本机随机端口，使用临时证书、一次性密钥、内存 Qdrant 和固定的 Embedding / LLM 响应。脚本运行签名健康检查、跨语言固定样例、多帧上传、200 次连续问答、可取消异步入口、签名删除、重复删除、删除后检索和错误凭据测试。无需启动 MySQL，也不访问线上项目。真实模型效果和整站浏览器流程不属于该脚本的验证范围。
