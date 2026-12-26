"""学生手册质量对照。仅 --prepare 调用向量服务，--answers 调用配置的生成服务。
缓存与完整答卷写入 --work。只使用隔离的内存 Qdrant，不连接部署集合。
"""
import argparse
import asyncio
import hashlib
import json
from pathlib import Path

import numpy as np
import yaml
from qdrant_client import QdrantClient

import evaluate_p20 as bench


def dataset(chunks):
    base = bench.ROOT / 'python-rag/tests/e2e'
    cases = []
    for name in ['traceability', 'keyword', 'holdout']:
        cases.extend(yaml.safe_load((base / f'{name}_cases.yaml').read_bytes())['cases'])
    data = yaml.safe_load((base / 'policy_cases.yaml').read_bytes())
    for code, question, refs in data['cases']:
        targets = []
        for ref in refs:
            name, clause, phrase = data['targets'][ref]
            section = next(c.section_path for c in chunks if name in c.section_path and phrase in c.text)
            targets.append(dict(expected_section=section, expected_clause=clause, evidence=phrase))
        cases.append(dict(id=code, question=question, answer_points=[], additional_evidence=targets[1:],
                          **(targets[0] if targets else dict(expected_section='-', expected_clause='-', evidence='-'))))
    assert len(set(c['id'] for c in cases)) == len(cases) == 70
    return cases


async def run(args):
    s = bench.Settings(rerank_enabled=args.mode == 'RERANK')
    path = bench.ROOT / '学生手册.md'
    chunks = bench.StructureAwareChunker(bench.CharRatioCounter(1.5), target_tokens=s.chunk_target_tokens,
        max_tokens=s.chunk_max_tokens, overlap_tokens=s.chunk_overlap_tokens,
        min_tail_tokens=s.chunk_min_tokens).split(bench.MarkdownParser().parse(path.read_bytes(), path.name),
                                                bench.DocumentMeta('test'))
    cases = dataset(chunks)
    args.work.mkdir(parents=True, exist_ok=True)
    questions = [c['question'] for c in cases]
    texts = [c.text for c in chunks]
    digest = hashlib.sha256(json.dumps([texts, cases, s.embedding_model, s.embedding_dimension],
                                      ensure_ascii=False).encode()).hexdigest()
    print(digest, len(texts), flush=True)
    cache = args.work / (digest + '.npz')
    if args.prepare:
        embedder = bench.create_embedder(s)
        np.savez(cache, documents=embedder.embed_documents(texts), queries=[embedder.embed_query(q) for q in questions])
    with np.load(cache) as arrays:
        vectors = dict(zip(questions, arrays['queries'].tolist(), strict=True))
        store = bench.QdrantStore(client=QdrantClient(':memory:'))
        store.ensure_collection(s.embedding_dimension)
        store.upsert_chunks(chunks, arrays['documents'].tolist())

    class Frozen:
        def embed_query(self, text):
            return vectors[text]

    vector = bench.VectorRetriever(Frozen(), store, max_top_k=max(s.retrieval_max_top_k, s.hybrid_vector_top_k))
    mode = 1 if args.mode == 'VECTOR' else 2
    index = bench.BM25Store(lambda: store, s)
    index.start()
    if not index.wait_for(0, 60):
        raise RuntimeError('BM25 unavailable')
    retriever = bench.HybridRetriever(vector, index, s)
    if s.rerank_enabled and not retriever.reranker:
        raise RuntimeError('RERANK not configured')
    skill = bench.load_skill(s.skill_name)
    spec = bench.load_model_registry(s).resolve(None) if args.answers else None
    llm = bench.create_llm_provider(spec) if spec else None
    print(args.mode, spec.model_id if spec else '', s.llm_temperature, s.retrieval_top_k, flush=True)
    semaphore = asyncio.Semaphore(args.jobs)

    async def one(case):
        async with semaphore:
            row = await bench.measure(case, retriever, s, mode, llm, skill)
            if llm:
                targets = [case, *case.get('additional_evidence', [])]
                row['supported'] = [any(c['section'].startswith(t['expected_section']) and
                    c['clause'] == t['expected_clause'] and t['evidence'] in chunks[c['index']].text
                    for c in row['citations']) for t in targets]
            with (args.work / (args.label + '.jsonl')).open('a', encoding='utf8') as out:
                print(json.dumps(row, ensure_ascii=False), file=out)
            print(case['id'], row['evidence_ranks'], row.get('errors', []), flush=True)

    try:
        await asyncio.gather(*(one(c) for c in cases if c['id'].startswith(tuple(args.prefix.split(',')))))
    finally:
        await retriever.aclose()
        if llm:
            await llm.aclose()
        index.close()
        store.close()


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('label')
    parser.add_argument('--work', type=Path, default=Path('.dev-data/quality'))
    parser.add_argument('--mode', choices=['VECTOR', 'HYBRID', 'RERANK'], default='HYBRID')
    parser.add_argument('--prefix', default='')
    parser.add_argument('--jobs', type=int, default=3)
    parser.add_argument('--prepare', action='store_true')
    parser.add_argument('--answers', action='store_true')
    asyncio.run(run(parser.parse_args()))
