# P04：Embedding 向量化与 Qdrant 入库实现说明

## 1. 模块目标

P04 负责将 P03 生成的文本 Chunk 转换为向量，并存储到 Qdrant，为后续 RAG 检索提供数据基础。

主要功能：
- 文本向量化
- 向量批量入库
- 向量数据库管理
- 用户问题向量化
- 相似文本检索

## 2. 技术选型

### Embedding 模型

本项目正式接入阿里云百炼 DashScope API。

- 模型：qwen3.7-text-embedding
- SDK：dashscope 2.1.2
- 向量维度：1024
- 批处理大小：20
- 区域：cn-beijing

代码中保留 FastEmbedder 本地 BGE 适配器，但本次正式联调使用的是阿里云 Qwen。

### 向量数据库

使用 Qdrant 存储和检索向量。

- Qdrant：1.9.2
- Python 客户端：qdrant-client 1.9.1
- 部署：Docker
- REST 地址：http://127.0.0.1:6333
- Qwen 测试集合：p04_qwen_chunks（**联调遗留**；正式集合为 `campus_policy_chunks`，P05 起以 `QDRANT_COLLECTION` 为准，两者不同名）
- 向量维度：1024

说明：Embedding 模型运行在阿里云 API 侧，Qdrant 当前运行在本地 Docker 中，两者是不同组件。

## 3. 代码结构

### app/rag/embedding.py

实现统一向量化适配器。

FastEmbedder：
提供本地 BGE 模型向量化能力。

DashScopeEmbedder：
通过阿里云 DashScope API 调用 Qwen Embedding。

主要接口：
- embed_documents(texts)：文档向量化
- embed_query(text)：用户问题向量化

文档和查询分别使用 document、query 模式。

### app/rag/ingest.py

负责连接文本分块、Embedding 和 Qdrant。

主要接口：

- ingest_chunks()：将 Chunk 向量化并写入数据库。
- retrieve_chunks()：将用户问题向量化，并检索相关文本。

### app/store/qdrant_store.py

负责 Qdrant 数据库操作：

- 创建和检查集合
- 管理向量维度
- Chunk 向量入库
- 保存文本及元数据
- 相似度检索
- 按文档查询数据

## 4. 文档入库流程

P03 文本分块
    ↓
生成 Chunk
    ↓
DashScopeEmbedder
    ↓
调用 Qwen Embedding API
    ↓
生成 1024 维向量
    ↓
QdrantStore
    ↓
写入 Qdrant

## 5. 用户问题检索流程

用户输入问题
    ↓
DashScopeEmbedder
    ↓
调用 Qwen Embedding API
    ↓
生成查询向量
    ↓
Qdrant 相似度检索
    ↓
返回 Top-K 相关 Chunk
    ↓
提供给后续 RAG 生成模块

## 6. 环境配置

需要配置以下环境变量：

- DASHSCOPE_API_KEY
- DASHSCOPE_WORKSPACE_ID
- QDRANT_URL

API Key 不允许硬编码或提交到 Git。

当前测试使用：

QDRANT_URL=http://127.0.0.1:6333

## 7. 联调测试

使用 scripts/p04_qwen_smoke.py 进行完整联调。

测试步骤：

1. 初始化阿里云 Qwen Embedding。
2. 准备三条测试 Chunk。
3. 调用 API 生成文本向量。
4. 将向量写入 p04_qwen_chunks。
5. 检查数据库向量维度。
6. 输入自然语言问题。
7. 执行 Top-3 相似度检索。

本次测试结果：

- 向量化：成功
- 入库数量：3
- 数据库实际记录：3
- 向量维度：1024
- 检索结果：3 条

测试问题：

我想换一个专业，需要满足什么要求？

检索结果：

1. 第二十三条，相关度 0.7188
2. 第二十四条，相关度 0.5845
3. 第三十条，相关度 0.3305

以上使用的是模拟测试数据，不代表真实学生手册条款。

## 8. 自动化测试

执行：

python -m pytest -q

本次验收结果：

63 passed

存在两条 Protobuf DeprecationWarning，不影响当前测试。

## 9. 当前完成情况

已完成：

- 阿里云 Qwen Embedding API 接入
- 文档向量化
- 用户问题向量化
- 1024 维向量生成
- Qdrant 集合创建
- Chunk 向量入库
- Top-K 相似度检索
- 自动化测试
- Qwen 与 Qdrant 完整联调

## 10. 后续工作

1. 接入正式学生手册文档。
2. 完成真实文档批量分块和向量入库。
3. 与后续 RAG 检索和生成模块集成。
4. 开展检索准确率评估。

P04 已完成向量化、向量存储和检索的基础链路实现。
