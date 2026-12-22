"""P20/P21 本地评测。RERANK 会外发候选片段，--answers 另调用生成模型。"""
import argparse
import asyncio
import hashlib
import json
from pathlib import Path
from statistics import mean
import sys
import time

import yaml

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "python-rag"))
from app.config import Settings
from app.grpc_gen_loader import pb2
from app.models.llm_provider import create_llm_provider, load_model_registry
from app.rag.chunker import DocumentMeta, StructureAwareChunker
from app.rag.embedding import create_embedder
from app.rag.parser import MarkdownParser
from app.rag.pipeline import run_chat
from app.rag.hybrid_retriever import HybridRetriever
from app.store.bm25_store import BM25Store
from app.rag.retriever import VectorRetriever
from app.rag.reranker import RerankTrace
from app.rag.skill_loader import load_skill
from app.rag.tokenizer import CharRatioCounter
from app.store.qdrant_store import QdrantStore


def elapsed(start):
    return round((time.perf_counter() - start) * 1000, 2)


def candidate(c):
    return dict(index=c.chunk_index, score=c.score, **{
        name: getattr(c, name) for name in (
            "vector_rank", "keyword_rank", "vector_score", "bm25_score",
            "rrf_rank", "rrf_score", "rerank_score", "final_rank",
        ) if getattr(c, name) is not None
    })


def evaluate(case, chunks):
    targets = [case, *case.get("additional_evidence", [])]
    def match(c, target):
        return c.section_path.startswith(target["expected_section"]) and target["evidence"] in c.text

    ranks = [next((i for i, c in enumerate(chunks, 1) if match(c, t)), None) for t in targets]
    first = min(filter(None, ranks), default=None)
    return dict(id=case["id"], evidence_ranks=ranks, hit1=first == 1, hit_k=bool(first),
                recall=sum(bool(r) for r in ranks) / len(targets), rr=1 / first if first else 0,
                section=any(c.section_path.startswith(case["expected_section"]) for c in chunks),
                clause=any(match(c, case) and c.clause == case["expected_clause"] for c in chunks),
                candidates=[candidate(c) for c in chunks])


class Recorded:
    """让生成和检索评测使用同一次召回。"""
    def __init__(self, retriever):
        self.retriever = retriever
        self.trace = RerankTrace() if getattr(retriever, "reranker", None) else None
        self.chunks = []
        self.ms = 0

    async def retrieve(self, *args, **kwargs):
        start = time.perf_counter()
        if self.trace:
            kwargs["trace"] = self.trace
        self.chunks = await self.retriever.retrieve(*args, **kwargs)
        self.ms = elapsed(start)
        return self.chunks


async def measure(case, retriever, settings, mode, llm, skill):
    record = Recorded(retriever)
    start = time.perf_counter()
    question = case["question"]
    if llm is None:
        await record.retrieve(question, top_k=settings.retrieval_top_k,
                              score_threshold=settings.retrieval_min_score, mode=mode)
    else:
        request = pb2.ChatRequest(question=question, retrieval=pb2.RetrievalOptions(mode=mode))
        frames = []
        first_ms = None
        async for frame in run_chat(request, None, settings=settings, skill=skill,
                                    retriever=record, llm=llm, trace_id=case["id"]):
            if frame.content and first_ms is None:
                first_ms = elapsed(start)
            frames.append(frame)
    row = evaluate(case, record.chunks)
    row.update(retrieval_ms=record.ms, total_ms=elapsed(start))
    if record.trace:
        row.update(rerank_status=record.trace.status, rerank_ms=record.trace.elapsed_ms,
                   pool=[candidate(c) for c in record.trace.candidates])
    if llm:
        answer = "".join(f.content for f in frames)
        cites = [c for f in frames for c in f.citations]
        row.update(answer=answer, first_ms=first_ms,
                   errors=[f.error.code for f in frames if f.error.code],
                   citations=[dict(index=c.chunk_index, section=c.section_path, clause=c.clause) for c in cites],
                   citation_hit=any(c.section_path.startswith(case["expected_section"]) and
                                    c.clause == case["expected_clause"] for c in cites),
                   missing_terms=[p for p in case["answer_points"] if p not in answer])
    return row


async def main(args):
    # 评测模式独立于部署环境，避免开启重排后污染 HYBRID 基线。
    s = Settings(rerank_enabled=args.mode == "RERANK")
    cases = ROOT / "python-rag/tests/e2e" / f"{args.suite}_cases.yaml"
    data = yaml.safe_load(cases.read_bytes())
    source = ROOT / data["source"]
    raw = source.read_bytes()
    doc = MarkdownParser().parse(raw, source.name)
    chunks = StructureAwareChunker(CharRatioCounter(1.5), target_tokens=s.chunk_target_tokens,
        max_tokens=s.chunk_max_tokens, overlap_tokens=s.chunk_overlap_tokens,
        min_tail_tokens=s.chunk_min_tokens).split(doc, DocumentMeta("test"))
    store = QdrantStore(s.qdrant_url, s.qdrant_collection, s.qdrant_api_key or None)
    if sorted((p["chunk_index"], p["text"], p["section_path"], p["clause"])
              for p in store.iter_payloads()) != [
            (c.chunk_index, c.text, c.section_path, c.clause) for c in chunks]:
        raise SystemExit("评测需要只包含当前学生手册的集合，正文或分块不一致")
    vector = VectorRetriever(create_embedder(s), store, max_top_k=max(s.retrieval_max_top_k, s.hybrid_vector_top_k))
    retriever = vector
    index = None
    mode = pb2.RETRIEVAL_MODE_VECTOR
    if args.mode in ("HYBRID", "RERANK"):
        if not s.bm25_enabled:
            raise SystemExit("请启用 BM25_ENABLED")
        index = BM25Store(lambda: store, s)
        index.start()
        if not index.wait_for(0, 60):
            index.close()
            raise SystemExit("BM25 构建失败，停止评测")
        mode = pb2.RETRIEVAL_MODE_HYBRID
        retriever = HybridRetriever(vector, index, s)
        if s.rerank_enabled and retriever.reranker is None:
            index.close()
            store.close()
            raise SystemExit("RERANK 初始化失败，请检查 RERANK_API_KEY 和工作空间配置")
    skill = load_skill(s.skill_name)
    spec = load_model_registry(s).resolve(None) if args.answers else None
    llm = create_llm_provider(spec) if spec else None
    report = dict(mode=args.mode, source_sha256=hashlib.sha256(raw).hexdigest(),
                  cases_sha256=hashlib.sha256(cases.read_bytes()).hexdigest(),
                  embedding=s.embedding_model, dimension=s.embedding_dimension,
                  model=spec.model_id if spec else None, top_k=s.retrieval_top_k,
                  threshold=s.retrieval_min_score, chunks=len(chunks),
                  chunk_params=[s.chunk_target_tokens, s.chunk_max_tokens, s.chunk_overlap_tokens, s.chunk_min_tokens],
                  prompt_budget=s.prompt_budget_tokens, temperature=s.llm_temperature, rows=[])
    if index:
        report["hybrid"] = dict(vector_k=s.hybrid_vector_top_k, keyword_k=s.bm25_top_k,
                                k1=s.bm25_k1, b=s.bm25_b, rrf_k=s.rrf_k, weight=s.rrf_keyword_weight,
                                article_weight=s.rrf_article_weight, timeout=s.bm25_timeout_ms)
    if s.rerank_enabled:
        report["rerank"] = dict(provider=s.rerank_provider, model=s.rerank_model,
                                candidate_k=s.rerank_candidate_k, timeout_ms=s.rerank_timeout_ms,
                                concurrency=s.rerank_max_concurrency)
    try:
        for case in data["cases"]:
            row = await measure(case, retriever, s, mode, llm, skill)
            report["rows"].append(row)
            print(row["id"], row["evidence_ranks"], row.get("errors", []), row.get("rerank_status", ""), flush=True)
            args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
    finally:
        if index:
            await retriever.aclose()
            index.close()
        store.close()
    keys = ["hit1", "hit_k", "recall", "rr", "section", "clause", "retrieval_ms", "total_ms"]
    if llm:
        keys.append("citation_hit")
    report["summary"] = {k: round(mean(r[k] for r in report["rows"]), 4) for k in keys}
    if s.rerank_enabled:
        report["summary"]["rerank_ok"] = sum(row["rerank_status"] == "ok" for row in report["rows"])
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
    print(report["summary"])
    if s.rerank_enabled and report["summary"]["rerank_ok"] != len(report["rows"]):
        raise SystemExit("存在未成功重排的样本，请核对 rerank_status，不得作为完整重排组")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--mode", choices=["VECTOR", "HYBRID", "RERANK"], required=True)
    parser.add_argument("--suite", choices=["traceability", "keyword", "holdout"], default="traceability")
    parser.add_argument("--answers", action="store_true")
    parser.add_argument("--output", type=Path, required=True)
    asyncio.run(main(parser.parse_args()))
