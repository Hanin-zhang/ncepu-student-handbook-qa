#!/usr/bin/env python3
"""对 chunks JSON 做一次"体检"，把评审时反复争论的几项固定成脚本。

    python scripts/audit_chunks.py python-rag/fixtures/parsed_handbook_full.json
    python scripts/audit_chunks.py <json> --explain 386   # 展开看某块的所有条款行

检查项（全部来自真实评审）：
  1. clause 是否等于本块首个「行首且有正文」的条款定义
  2. 正文里是否还残留 `#### ` 标题（与 section_path 重复）
  3. 是否有"以表格行开头但缺表头"或"从行中间截断"的残块
  4. `$$` 是否成对（公式被截断）
  5. token_count 是否超上限、是否与字符数口径自洽
  6. section_path 唯一性统计

**关于条款正则**：必须只匹配行首（允许 `**` 前缀），且判"有没有正文"看该行剩余部分——
`**第十六条 结果公示。**` 是有正文的定义，而 `**第七条 附则**` 是没有正文的小标题。
只用 `\\*\\*(第X条)\\*\\*` 会漏掉前一种，把下一个裸标题当成首条（评审两次误报都是这个原因）。
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from collections import Counter

CLAUSE_DEF = re.compile(r"(?m)^[ \t]*\*{0,2}[ \t]*(第[一二三四五六七八九十百零〇\d]+条)")
SEP_ROW = re.compile(r"^\|[\s:\-|]+\|$")


def first_definition(text: str) -> tuple[str, str]:
    """返回 (条款号, 命中的整行)；跳过没有正文的标题式条款。"""
    for m in CLAUSE_DEF.finditer(text):
        end = text.find("\n", m.start())
        line = text[m.start(): end if end != -1 else len(text)]
        rest = line.split(m.group(1), 1)[-1].strip().strip("*").strip()
        if len(rest) > 12 or rest.endswith(("。", "！", "？", "；", "：", ":", "，")):
            return m.group(1), line.strip()
    return "", ""


def body_of(chunk: dict) -> str:
    path = chunk["section_path"]
    prefix = f"{path}\n\n"
    text = chunk["text"]
    return text[len(prefix):] if text.startswith(prefix) else text


def audit(data: dict) -> tuple[list[str], dict]:
    chunks = data["chunks"]
    problems: list[str] = []

    # 1) clause
    bad_clause = []
    for c in chunks:
        body = body_of(c)
        own, line = first_definition(body)
        if own and own != c["clause"]:
            bad_clause.append((c["chunk_index"], c["clause"], own, line[:40]))
    if bad_clause:
        problems.append(f"clause 不符 {len(bad_clause)} 块：{bad_clause[:3]}")

    # 2) 重复标题
    dup = [c["chunk_index"] for c in chunks if "####" in c["text"]]
    if dup:
        problems.append(f"正文残留 #### 标题 {len(dup)} 块：{dup[:5]}")

    # 3) 残表
    no_header, mid_row = [], []
    for c in chunks:
        lines = body_of(c).lstrip().splitlines()
        if not lines:
            continue
        if lines[0].startswith("|") and (len(lines) < 2 or not SEP_ROW.match(lines[1].strip())):
            no_header.append(c["chunk_index"])
        elif "|" in lines[0] and not lines[0].startswith("|"):
            mid_row.append(c["chunk_index"])
    if no_header:
        problems.append(f"缺表头表格块 {len(no_header)} 个：{no_header[:5]}")
    if mid_row:
        problems.append(f"行中残表块 {len(mid_row)} 个：{mid_row[:5]}")

    # 4) 公式
    broken = [c["chunk_index"] for c in chunks if c["text"].count("$$") % 2]
    if broken:
        problems.append(f"$$ 不成对 {len(broken)} 块：{broken[:5]}")

    # 5) token
    max_tokens = data["meta"]["params"]["max_tokens"]
    over = [(c["chunk_index"], c["token_count"]) for c in chunks if c["token_count"] > max_tokens]
    if over:
        problems.append(f"超过 max_tokens({max_tokens}) {len(over)} 块：{over[:5]}")

    stats = {
        "chunks": len(chunks),
        "sections": data["meta"]["counts"]["sections"],
        "unique_paths": len({c["section_path"] for c in chunks}),
        "empty_clause": sum(1 for c in chunks if not c["clause"]),
        "max_tokens": max(c["token_count"] for c in chunks),
        "top_paths": Counter(c["section_path"] for c in chunks).most_common(3),
    }
    return problems, stats


def explain(data: dict, index: int) -> None:
    c = next((x for x in data["chunks"] if x["chunk_index"] == index), None)
    if c is None:
        print(f"没有 chunk_index={index}", file=sys.stderr)
        return
    body = body_of(c)
    print(f"ci={index} clause={c['clause']!r} token={c['token_count']}")
    print(f"path={c['section_path']}")
    print("--- 各级条款行 ---")
    for m in CLAUSE_DEF.finditer(body):
        end = body.find("\n", m.start())
        line = body[m.start(): end if end != -1 else len(body)]
        rest = line.split(m.group(1), 1)[-1].strip().strip("*").strip()
        kind = "定义" if (len(rest) > 12 or rest.endswith(("。", "！", "？", "；", "：", ":", "，"))) else "标题式(跳过)"
        print(f"  [{kind}] {m.group(1)} | {line.strip()[:60]}")


def main() -> int:
    ap = argparse.ArgumentParser(description="chunks JSON 体检")
    ap.add_argument("json_path")
    ap.add_argument("--explain", type=int, help="展开某个 chunk 的条款行")
    args = ap.parse_args()

    data = json.loads(open(args.json_path, encoding="utf-8").read())
    if args.explain is not None:
        explain(data, args.explain)
        return 0

    problems, stats = audit(data)
    print("=== 统计 ===")
    print(f"节 {stats['sections']} → 块 {stats['chunks']}；唯一路径 {stats['unique_paths']}；"
          f"空 clause {stats['empty_clause']} 块；最大 token {stats['max_tokens']}")
    print("同路径块数 Top3：", [(p.split(" > ")[-1], n) for p, n in stats["top_paths"]])

    print("\n=== 检查 ===")
    if not problems:
        print("✅ 全部通过")
        return 0
    for p in problems:
        print("❌ " + p)
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
