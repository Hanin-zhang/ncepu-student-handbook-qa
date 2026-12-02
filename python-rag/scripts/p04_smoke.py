
import os

from app.rag.chunker import Chunk
from app.rag.embedding import FastEmbedder
from app.rag.ingest import ingest_chunks, retrieve_chunks
from app.store.qdrant_store import QdrantStore


def main():
    embedder = FastEmbedder()

    store = QdrantStore(
        url=os.getenv("QDRANT_URL", "http://127.0.0.1:6333"),
        collection_name="p04_demo_chunks",
    )

    try:
        name = store.collection_name

        if store.client.collection_exists(name):
            store.client.delete_collection(name)

        chunks = [
            Chunk(
                doc_id="p04-demo-001",
                title="华电学生手册",
                section_path="教学管理 > 学籍管理 > 转专业",
                version="v1",
                source="p04-demo.md",
                permission="public",
                clause="第二十三条",
                chunk_index=0,
                text="第二十三条 学生申请转专业，应当满足学校规定的基本条件。",
                token_count=30,
            ),
            Chunk(
                doc_id="p04-demo-001",
                title="华电学生手册",
                section_path="教学管理 > 学籍管理 > 转专业",
                version="v1",
                source="p04-demo.md",
                permission="public",
                clause="第二十四条",
                chunk_index=1,
                text="第二十四条 转专业申请应当在学校规定的时间内提交。",
                token_count=25,
            ),
            Chunk(
                doc_id="p04-demo-001",
                title="华电学生手册",
                section_path="学生管理 > 奖学金",
                version="v1",
                source="p04-demo.md",
                permission="public",
                clause="第三十条",
                chunk_index=2,
                text="国家奖学金的评选按照学校奖学金管理规定执行。",
                token_count=20,
            ),
        ]

        count = ingest_chunks(chunks, embedder, store)

        print(f"成功入库：{count} 个 Chunk")

        results = retrieve_chunks(
            "我想换专业，需要满足什么条件？",
            embedder,
            store,
            top_k=3,
        )

        print("\n========== 检索结果 ==========")

        for index, result in enumerate(results, 1):
            print(f"\n排名：{index}")
            print(f"相似度：{result.score:.4f}")
            print(f"章节：{result.payload['section_path']}")
            print(f"条款：{result.payload['clause']}")
            print(f"原文：{result.payload['text']}")

        print("\nP04 真实 Qdrant 集成测试完成！")

    finally:
        store.close()


if __name__ == "__main__":
    main()
