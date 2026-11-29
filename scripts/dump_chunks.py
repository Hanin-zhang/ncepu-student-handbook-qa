#!/usr/bin/env python3
"""把一份 markdown 的解析 + 分块结果导出成 JSON，供人工比对。

产出结构（便于逐条核对）：

```
{
  "meta":   { 源文件、参数、计数、token 分布 },
  "chunks": [ { chunk_index, section_path, clause, token_count,
                char_start, char_end, text } ]
}
```

`char_start/char_end` 是块正文在原文里的字符区间（不含 `section_path` 前缀），
用它可以跳到原文对应位置核对——这是"解析得对不对"最直接的验证方式。

用法：
    python scripts/dump_chunks.py --input 学生手册.md --out fixtures/parsed_handbook_full.json
    python scripts/dump_chunks.py --input x.md --no-prefix --target 300 --max 500
"""

from __future__ import annotations

import argparse
import json
import sys
from datetime import datetime
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[1]
PY_ROOT = REPO_ROOT / "python-rag"
sys.path.insert(0, str(PY_ROOT))

from app.rag.chunker import DocumentMeta, StructureAwareChunker  # noqa: E402
from app.rag.parser import MarkdownParser  # noqa: E402
from app.rag.tokenizer import CharRatioCounter  # noqa: E402


def locate(source: str, text: str, cursor: int) -> tuple[int, int]:
    """在原文里定位块正文，返回 (start, end)；定位失败返回 (-1, -1)。

    重叠块的起点会落在上一块内部，所以搜索起点允许回退一段；定位不到不报错——
    宁可留空，也不要给一个错的偏移。
    """
    # 用"最长的一行"作为锚点，而不是正文前 40 字符：
    # 块内段落是用 "\n\n" 重新拼的，原文可能是一个换行或三个换行，
    # 直接拿含换行的前 40 字符去搜会匹配不上（实测有 6 块因此算不出偏移）。
    lines = [ln.strip() for ln in text.splitlines() if len(ln.strip()) >= 8]
    candidates = [ln[:40] for ln in sorted(lines, key=len, reverse=True)[:3]]
    candidates.append(text.strip().replace("\n", "")[:20])
    for key in candidates:
        if not key:
            continue
        start = source.find(key, max(0, cursor - 3000))
        if start < 0:
            start = source.find(key)
        if start >= 0:
            return start, start + len(text.strip())
    return -1, -1


def main() -> int:
    ap = argparse.ArgumentParser(description="导出解析+分块结果")
    ap.add_argument("--input", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--doc-id", default=None, help="默认取文件名")
    ap.add_argument("--target", type=int, default=400)
    ap.add_argument("--max", type=int, default=600)
    ap.add_argument("--overlap", type=int, default=80)
    ap.add_argument("--min-tail", type=int, default=60)
    ap.add_argument("--chars-per-token", type=float, default=1.5)
    ap.add_argument("--no-prefix", action="store_true", help="不把 section_path 写进块正文")
    args = ap.parse_args()

    src_path = Path(args.input)
    source = src_path.read_text(encoding="utf-8")
    doc = MarkdownParser().parse(source.encode(), src_path.name)

    counter = CharRatioCounter(args.chars_per_token)
    chunker = StructureAwareChunker(
        counter,
        target_tokens=args.target,
        max_tokens=args.max,
        overlap_tokens=args.overlap,
        min_tail_tokens=args.min_tail,
        prefix_section=not args.no_prefix,
    )
    meta = DocumentMeta(
        doc_id=args.doc_id or src_path.stem, version="v1", source=src_path.name, permission="public"
    )
    chunks = chunker.split(doc, meta)

    cursor = 0
    payload = []
    for c in chunks:
        prefix = f"{c.section_path}\n\n"
        body = c.text[len(prefix):] if c.text.startswith(prefix) else c.text
        start, end = locate(source, body, cursor)
        if start >= 0:
            cursor = start
        payload.append(
            {
                "chunk_index": c.chunk_index,
                "section_path": c.section_path,
                "clause": c.clause,
                "token_count": c.token_count,
                "char_count": len(c.text),
                "char_start": start,
                "char_end": end,
                "text": c.text,
            }
        )

    sizes = sorted(x["token_count"] for x in payload)
    out = {
        "meta": {
            "source": src_path.name,
            "generated_at": datetime.now().isoformat(timespec="seconds"),
            "parser": "MarkdownParser(markdown-it-py)",
            "counter": counter.name,
            "params": {
                "target_tokens": args.target,
                "max_tokens": args.max,
                "overlap_tokens": args.overlap,
                "min_tail_tokens": args.min_tail,
                "prefix_section": not args.no_prefix,
            },
            "counts": {
                "sections": len(doc.sections),
                "chunks": len(payload),
                "chunks_with_clause": sum(1 for x in payload if x["clause"]),
                "locatable": sum(1 for x in payload if x["char_start"] >= 0),
            },
            "token_stats": {
                "min": sizes[0] if sizes else 0,
                "median": sizes[len(sizes) // 2] if sizes else 0,
                "max": sizes[-1] if sizes else 0,
            },
        },
        "chunks": payload,
    }

    out_path = Path(args.out)
    if not out_path.parent.exists():
        out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")

    print(f"源文件：{src_path}（{len(source)} 字符）")
    print(f"节数：{len(doc.sections)}　块数：{len(payload)}")
    print(f"token：min={out['meta']['token_stats']['min']} 中位={out['meta']['token_stats']['median']} "
          f"max={out['meta']['token_stats']['max']}")
    print(f"可定位：{out['meta']['counts']['locatable']}/{len(payload)}")
    print(f"已写入：{out_path}（{out_path.stat().st_size / 1024:.0f} KB）")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
