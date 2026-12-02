import os

from app.rag.chunker import Chunk
from app.rag.embedding import DashScopeEmbedder
from app.rag.ingest import ingest_chunks, retrieve_chunks
from app.store.qdrant_store import QdrantStore


def main():
    print("========== 1. 初始化阿里云 Qwen ==========")

    embedder = DashScopeEmbedder(
        model_name="qwen3.7-text-embedding",
        dimension=1024,
        batch_size=20,
    )

    print("模型：", embedder.model_name)
    print("维度：", embedder.dimension)

    print("\n========== 2. 连接 Qdrant ==========")

    store = QdrantStore(
        url=os.getenv("QDRANT_URL", "http://127.0.0.1:6333"),
        collection_name="p04_qwen_chunks",
    )

    try:
        print("集合：", store.collection_name)

        print("\n========== 3. 准备测试数据 ==========")

        doc_id = "p04-qwen-smoke-test"

        chunks = [
            Chunk(
                doc_id=doc_id,
                title="P04联调测试数据",
                section_path="学籍管理 > 转专业",
                version="v1",
                source="p04-smoke-test",
                permission="public",
                clause="第二十三条",
                chunk_index=0,
                text="第二十三条 学生申请转专业，应当符合学校关于学籍管理、成绩要求和申请时间的相关规定。",
                token_count=30,
            ),
            Chunk(
                doc_id=doc_id,
                title="P04联调测试数据",
                section_path="学籍管理 > 转专业",
                version="v1",
                source="p04-smoke-test",
                permission="public",
                clause="第二十四条",
                chunk_index=1,
                text="第二十四条 转专业申请应当在学校规定的时间内提交，逾期不予受理。",
                token_count=25,
            ),
            Chunk(
                doc_id=doc_id,
                title="P04联调测试数据",
                section_path="学生管理 > 奖学金",
                version="v1",
                source="p04-smoke-test",
                permission="public",
                clause="第三十条",
                chunk_index=2,
                text="第三十条 国家奖学金按照学校奖学金管理办法评选，综合考察学生的学习成绩和综合表现。",
                token_count=30,
            ),
        ]

        print("测试 Chunk 数量：", len(chunks))

        print("\n========== 4. Qwen 向量化并入库 ==========")

        count = ingest_chunks(
            chunks=chunks,
            embedder=embedder,
            store=store,
            batch_size=20,
        )

        print("成功入库：", count)

        stored = store.count_by_doc(doc_id)
        print("数据库实际记录数：", stored)

        assert stored == 3, "入库数量不正确"

        print("\n========== 5. 检查向量维度 ==========")

        info = store.client.get_collection(store.collection_name)
        dimension = info.config.params.vectors.size

        print("Qdrant 向量维度：", dimension)
        assert dimension == 1024, "Qdrant 向量维度错误"

        print("\n========== 6. 用户问题检索 ==========")

        query = "我想换一个专业，需要满足什么要求？"

        results = retrieve_chunks(
            query=query,
            embedder=embedder,
            store=store,
            top_k=3,
        )

        assert results, "没有检索到结果"

        for i, result in enumerate(results, 1):
            print(f"\n排名：{i}")
            print(f"相似度：{result.score:.4f}")
            print(f"章节：{result.payload.get('section_path')}")
            print(f"条款：{result.payload.get('clause')}")
            print(f"内容：{result.payload.get('text')}")

        print("\n========== P04 Qwen 联调成功 ==========")

    finally:
        store.close()


if __name__ == "__main__":
    main()
