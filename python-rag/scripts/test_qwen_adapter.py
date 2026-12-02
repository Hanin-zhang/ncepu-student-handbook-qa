from app.rag.embedding import DashScopeEmbedder

embedder = DashScopeEmbedder()

texts = [
    "学生申请转专业需要满足什么条件？",
    "国家奖学金的评选标准是什么？",
]

print("正在测试文档向量化...")
vectors = embedder.embed_documents(texts)

print("文档向量数量：", len(vectors))
print("文档向量维度：", len(vectors[0]))

print("\n正在测试用户问题向量化...")
query_vector = embedder.embed_query(
    "我想换一个专业，需要符合哪些要求？"
)

print("查询向量维度：", len(query_vector))
print("前10个向量值：", query_vector[:10])

print("\nQwen3.7 适配器测试完成！")
