import pytest
from qdrant_client import QdrantClient

from app.rag.chunker import Chunk
from app.rag.ingest import ingest_chunks, retrieve_chunks
from app.store.qdrant_store import QdrantStore


class FakeEmbedder:
    def embed_documents(self, texts):
        return [
            [1.0, 0.0, 0.0] if "转专业" in t
            else [0.0, 1.0, 0.0]
            for t in texts
        ]

    def embed_query(self, text):
        return [1.0, 0.0, 0.0]


@pytest.fixture
def store():
    client = QdrantClient(location=":memory:")
    instance = QdrantStore(
        collection_name="test_chunks",
        client=client,
    )
    yield instance
    instance.close()


def make_chunk(index=0, text="转专业申请条件"):
    return Chunk(
        doc_id="doc-001",
        title="华电学生手册",
        section_path="学籍管理 > 转专业",
        version="v1",
        source="student_handbook.md",
        permission="public",
        clause="第二十三条",
        chunk_index=index,
        text=text,
        token_count=20,
    )


def test_upsert_and_count(store):
    chunks = [make_chunk(0), make_chunk(1)]
    vectors = [[1, 0, 0], [0, 1, 0]]

    assert store.upsert_chunks(chunks, vectors) == 2
    assert store.count_by_doc("doc-001") == 2


def test_search(store):
    store.upsert_chunks(
        [make_chunk()],
        [[1, 0, 0]],
    )

    results = store.search([1, 0, 0], limit=3)

    assert len(results) == 1
    assert results[0].payload["text"] == "转专业申请条件"


def test_delete(store):
    store.upsert_chunks([make_chunk()], [[1, 0, 0]])
    store.delete_by_doc("doc-001")

    assert store.count_by_doc("doc-001") == 0


def test_idempotent(store):
    chunk = make_chunk()
    vector = [[1, 0, 0]]

    store.upsert_chunks([chunk], vector)
    store.upsert_chunks([chunk], vector)

    assert store.count_by_doc("doc-001") == 1


def test_dimension_mismatch(store):
    store.ensure_collection(3)

    with pytest.raises(ValueError):
        store.upsert_chunks([make_chunk()], [[1, 0]])


def test_count_mismatch(store):
    with pytest.raises(ValueError):
        store.upsert_chunks([make_chunk()], [])


def test_ingest_and_retrieve(store):
    embedder = FakeEmbedder()

    chunks = [
        make_chunk(0, "学生申请转专业需要满足学校规定的条件"),
        make_chunk(1, "国家奖学金评选标准"),
    ]

    assert ingest_chunks(chunks, embedder, store) == 2

    results = retrieve_chunks(
        "我想换专业，需要满足什么条件？",
        embedder,
        store,
        top_k=2,
    )

    assert results[0].payload["text"] == chunks[0].text
