# 原始文档存储（P05 · NFR-25）

> 对应：`docs/04-开发排期表.md` P05 交付物 `docs/ops/storage.md`
> 实现：`python-rag/app/store/file_store.py`、`python-rag/app/rag_service.py`

## 1. 归属

`DOC_STORAGE_DIR`（默认 `./storage/documents`）下的内容**只由 Python 读写**
（02 §3.4 B-08）。Java 只读管理员上传的临时文件，不碰这个目录；删除链路（P10）
也由 Python 执行。这样做的好处是原文件与 Qdrant payload 永远由同一个进程维护，
不会出现「Java 删了文件、Python 还留着向量」的双写问题。

## 2. 目录约定

```text
${DOC_STORAGE_DIR}/
└── {doc_id}/                 # Java 生成的 UUID（36 字符）
    ├── original.md.part      # 接收中的临时文件（成功后不存在）
    └── original.md           # 校验通过的正式文件（.txt 则为 original.txt）
```

- **不使用用户上传的文件名做路径**：`file_name` 只用于选择解析器与展示，
  落盘名固定为 `original{suffix}`。这样可以避免 `../`、绝对路径、超长中文名、
  同名覆盖等一整套问题；`doc_id` 另有白名单校验（仅 `A-Za-z0-9._-`，≤64）。
- `suffix` 只允许 `.md` / `.txt`（与 `UPLOAD_ALLOWED_EXT` 及 P03 解析器一致）。

## 3. 写入与校验顺序

```text
gRPC 每块 content
   │
   ├─ seq 必须从 1 连续递增（断档/重复 → INVALID_ARGUMENT）
   ├─ 写入 original{suffix}.part
   └─ is_last=true：记下 sha256
        │
        ▼
   flush + fsync
        │
        ▼
   按落盘文件重算 SHA-256 → 与最后一块声明的 sha256 比对
        │             └─ 不符 → FAILED_PRECONDITION + 删除 .part
        ▼
   os.replace(.part, original{suffix})   # 原子换名
        │
        ▼
   解析 → 分块 → Embedding → Qdrant；失败则删除正式文件
```

两个刻意的选择：

1. **先 `.part` 后换名**：任何中断（客户端断连、进程被杀、摘要不符）都不会留下
   一份看起来正常的 `original.md`。管理后台/运维不会把半截文件当成功入库。
2. **摘要从磁盘重算**：接收时虽然也能增量算，但「落盘后的字节」才是真正要证明的东西；
   重算同时覆盖磁盘写坏、截断等极端情况。文件上限 10 MB，多读一遍的代价可以忽略。

## 4. 失败语义

| 现象 | gRPC 结果 | 文件处理 |
|---|---|---|
| 首帧缺 `meta` / `file_name` | `INVALID_ARGUMENT` | 不建目录 |
| `seq` 断档或重复 | `INVALID_ARGUMENT` | 删除 `.part`，空目录一并清掉 |
| 同一流出现多个 `document_id` | `INVALID_ARGUMENT` | 同上 |
| 流在 `is_last=true` 之前结束（截断） | `INVALID_ARGUMENT` | 同上 |
| 实际字节数 > `meta.size_bytes` | `FAILED_PRECONDITION` | 同上（防止磁盘被写满） |
| 落盘大小与声明不符 | `FAILED_PRECONDITION` | 同上 |
| SHA-256 不符 | `FAILED_PRECONDITION` | 同上 |
| 空文档 / 无 H1~H3 标题 | `IngestResult(success=false, EMPTY_DOCUMENT)` | 删除已落盘文件 |
| 解析/Embedding/Qdrant 异常 | `IngestResult(success=false, INGEST_FAILED)` | 删除已落盘文件 |

Java 侧以 **gRPC status** 区分前两类（`FAILED_PRECONDITION → 2002`、`INVALID_ARGUMENT → 1001`），
以 `IngestResult.error.code` 区分后两类。

## 5. 与 `doc_chunk_meta` / Qdrant 的关系

一次成功入库的三方必须严格相等：

```text
doc_chunk_meta 行数 == IngestResult.chunk_count == Qdrant 该 doc_id 的点数
```

三者不一致时 Java 会把文档置 `FAILED`，不会出现「文档 SUCCESS 但清单缺行」。
原文目录本身不参与检索；它只在 P10 删除链路与人工核对时使用。

## 6. 运维核对

```bash
# 看某份文档的原始文件
ls -l "$DOC_STORAGE_DIR/<doc_id>/"

# 核对摘要（应与 doc_document.sha256 一致）
shasum -a 256 "$DOC_STORAGE_DIR/<doc_id>/original.md"

# 找残留的半成品（正常情况下应为空）
find "$DOC_STORAGE_DIR" -name '*.part'

# 核对是否有多余目录（只应有 SUCCESS 状态的 doc_id）
du -sh "$DOC_STORAGE_DIR"
```

`storage/documents/` 不入 Git（`.gitignore` 已包含运行时目录的前提下，部署时也应挂在
数据盘而不是代码目录）。一期手册约 0.5 MB、文档量级个位数到十位数，磁盘占用很小。

## 7. 已知限制

| 限制 | 说明 | 何时处理 |
|---|---|---|
| 解析时整文件读入内存 | `MarkdownParser.parse(raw: bytes)` 的接口要求整份文本；10 MB 上限下可接受 | 若未来上限上调到百 MB 级，改流式解析 |
| 未做并发上传同一 `doc_id` 的互斥 | Java 每次上传生成新 UUID，正常不会撞；重试语义见 Q-12 | 需要「同 ID 重传」时加目录锁 |
| 未做存储配额 | 由 `UPLOAD_MAX_BYTES` + 文件数控制 | 二期如需配额，在 `FileStore.begin` 前检查磁盘余量 |
