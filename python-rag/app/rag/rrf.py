"""按分块身份融合，排名从 1 开始，原始分数仅供诊断。"""
from dataclasses import replace

from app.rag.retriever import RetrievedChunk


def fuse(vector: list[RetrievedChunk], keyword: list[RetrievedChunk], k: int,
         limit: int, keyword_weight: float = 1.0) -> list[RetrievedChunk]:
    def ranked(chunks):
        result = {}
        for chunk in chunks:
            result.setdefault(chunk.key, (len(result) + 1, chunk))
        return result

    v, b = ranked(vector), ranked(keyword)
    fused = []
    for key in v.keys() | b.keys():
        vr, vc = v.get(key, (None, None))
        br, bc = b.get(key, (None, None))
        total = (1 / (k + vr) if vr else 0) + (keyword_weight / (k + br) if br else 0)
        fused.append(replace(vc or bc, score=total, rrf_score=total, vector_rank=vr, keyword_rank=br,
                             vector_score=vc.score if vc else None, bm25_score=bc.score if bc else None))
    # 同分优先保留原向量排名，然后按关键词排名与稳定分块标识打破平局。
    fused.sort(key=lambda c: (-c.score, c.vector_rank or float("inf"),
                              c.keyword_rank or float("inf"), c.key))
    return [replace(c, rrf_rank=i, final_rank=i) for i, c in enumerate(fused[:limit], 1)]
