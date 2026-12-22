"""核对三组评测条件并导出可分享的逐题记录，排除问题和生成正文。"""
import argparse
import json
import math
from pathlib import Path
from statistics import mean, median


def compare(directory, suites, modes):
    rows = []
    for suite in suites:
        baseline = None
        hybrid = None
        for mode in modes:
            path = directory / f"{suite}-{mode}.json"
            report = json.loads(path.read_text(encoding="utf-8"))
            items = report["rows"]
            inputs = {k: report[k] for k in (
                "source_sha256", "cases_sha256", "embedding", "dimension", "model",
                "top_k", "threshold", "chunks", "chunk_params", "prompt_budget", "temperature")}
            inputs["ids"] = [r["id"] for r in items]
            if not items or report["mode"] != mode or not report.get("summary"):
                raise ValueError(f"{path} 未完成或模式不一致")
            if baseline is None:
                baseline = inputs
            if inputs != baseline:
                raise ValueError(f"{path} 对照条件不一致")
            if mode == "HYBRID":
                hybrid = report["hybrid"]
            if mode == "RERANK":
                if report["hybrid"] != hybrid or any(r.get("rerank_status") != "ok" for r in items):
                    raise ValueError(f"{path} 混合参数不一致或发生重排降级")
            if any(r.get("errors") for r in items):
                raise ValueError(f"{path} 存在回答失败样本")
            for item in items:
                rows.append(dict(suite=suite, mode=mode, **{k: item[k] for k in (
                    "id", "evidence_ranks", "hit1", "hit_k", "recall", "rr", "candidates",
                    "pool", "rerank_status", "rerank_ms", "retrieval_ms", "first_ms", "total_ms",
                    "citations", "citation_hit", "missing_terms") if k in item}))
            stats = {k: sum(r[k] for r in items) for k in ("hit1", "hit_k", "citation_hit") if k in items[0]}
            stats.update({k: round(mean(r[k] for r in items), 4) for k in ("rr", "recall")})
            for key in ("retrieval_ms", "rerank_ms", "first_ms", "total_ms"):
                values = sorted(r[key] for r in items if r.get(key) is not None)
                if values:
                    stats[key] = [round(median(values), 2), values[math.ceil(len(values) * .95)-1]]
            print(suite, mode, len(items), stats)
    return rows


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("directory", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--baselines-only", action="store_true")
    args = parser.parse_args()
    modes = ["VECTOR", "HYBRID"]
    if not args.baselines_only:
        modes.append("RERANK")
    records = compare(args.directory, ["traceability", "keyword", "holdout"], modes)
    args.output.write_text("".join(json.dumps(r, ensure_ascii=False, allow_nan=False,
                                              separators=(",", ":")) + "\n" for r in records), encoding="utf-8")
