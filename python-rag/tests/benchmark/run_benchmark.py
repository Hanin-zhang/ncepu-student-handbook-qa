"""三方案对比：同一份输入、同一组参数、同一环境，量三个指标。

用法（在 python-rag 目录）：
    .venv/bin/python tests/benchmark/run_benchmark.py

输出：
    tests/benchmark/results/benchmark-report.md   人读的对比报告
    tests/benchmark/results/chunks-<方案>.json    每方案前若干块，便于人工比对
"""

from __future__ import annotations

import argparse
import json
import re
import statistics
import sys
import time
import traceback
from dataclasses import asdict, dataclass, field
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import strategy_langchain  # noqa: E402
import strategy_ours  # noqa: E402
import strategy_structchunk  # noqa: E402
from base import PARAMS  # noqa: E402
from corpus import HANDBOOK, PAGE_CHARS, PAGES, load_corpus  # noqa: E402

RESULTS_DIR = HERE / "results"
RUNS = 3


@dataclass
class Outcome:
    name: str
    ok: bool
    chunks: list = field(default_factory=list)
    elapsed_ms: float = 0.0
    error: str = ""

    # 以下由 measure() 填
    n: int = 0
    chars: int = 0
    size_min: int = 0
    size_median: float = 0
    size_p90: int = 0
    size_max: int = 0
    over_max: int = 0
    blank_section: int = 0
    distinct_sections: int = 0
    overlap_median: int = 0
    overlap_zero_pairs: int = 0
    same_section_pairs: int = 0
    locatable: int = 0
    with_heading: int = 0
    body_lines: int = 0
    missing_lines: int = 0
    coverage_pct: float = 0.0


def _longest_overlap(prev: str, nxt: str, cap: int = 400) -> int:
    """prev 的后缀与 nxt 的前缀的最长公共长度。"""
    limit = min(len(prev), len(nxt), cap)
    for k in range(limit, 0, -1):
        if prev[-k:] == nxt[:k]:
            return k
    return 0


def measure(outcome: Outcome, source: str) -> Outcome:
    chunks = outcome.chunks
    outcome.n = len(chunks)
    if not chunks:
        return outcome

    sizes = [c.size for c in chunks]
    outcome.chars = sum(sizes)
    outcome.size_min = min(sizes)
    outcome.size_median = statistics.median(sizes)
    outcome.size_p90 = int(statistics.quantiles(sizes, n=10)[8]) if len(sizes) >= 10 else max(sizes)
    outcome.size_max = max(sizes)
    outcome.over_max = sum(1 for s in sizes if s > PARAMS["max"])
    outcome.blank_section = sum(1 for c in chunks if not c.section_path.strip())
    outcome.distinct_sections = len({c.section_path for c in chunks if c.section_path.strip()})

    overlaps = []
    for prev, nxt in zip(chunks, chunks[1:]):
        if prev.section_path == nxt.section_path:
            outcome.same_section_pairs += 1
            k = _longest_overlap(prev.text, nxt.text)
            overlaps.append(k)
            if k == 0:
                outcome.overlap_zero_pairs += 1
    outcome.overlap_median = int(statistics.median(overlaps)) if overlaps else 0

    # 可定位：先剥掉块首的标题行（structchunk 把 breadcrumb 写进了正文、LangChain 保留了
    # 标题行，直接拿首 20 字符比对会误判它们"不可定位"），再取首/中/尾三个 20 字符窗口，
    # 命中 ≥2 个即认为该块是原文的真实切片。
    def body_of(text: str) -> str:
        lines = [ln for ln in text.splitlines() if not ln.lstrip().startswith("#")]
        return "\n".join(lines).strip()

    def is_slice(text: str) -> bool:
        body = body_of(text)
        if len(body) < 20:
            return False
        windows = [body[:20], body[len(body) // 2: len(body) // 2 + 20], body[-20:]]
        return sum(1 for w in windows if w in source) >= 2

    outcome.locatable = sum(1 for c in chunks if is_slice(c.text))

    # 块内是否带标题信息：embedding 能否"看到"所属章节（判定方式=块文本含其末级标题）
    def has_heading(c) -> bool:
        if not c.section_path.strip():
            return False
        last = c.section_path.split(">")[-1].strip()
        return bool(last) and last in c.text

    outcome.with_heading = sum(1 for c in chunks if has_heading(c))

    # 原文覆盖率：逐行检查非标题正文是否出现在某块里。
    # 这是最能暴露"静默丢内容"的指标——切分逻辑一旦把某段归属算错，块数、长度看着都正常，
    # 只有逐行比对才发现正文没了。
    # 用 20 字滑动窗做覆盖率，而不是"整行是否存在"：
    # 长段落被切开后整行不再连续，按行判定会把"切开了"误报成"丢了"。
    norm = lambda s: re.sub(r"\s+", "", s)  # noqa: E731
    body_text = "".join(
        ln for ln in source.splitlines()
        if ln.strip() and not ln.lstrip().startswith("#") and not ln.strip().startswith("-")
    )
    src_norm = norm(body_text)
    blob_norm = norm("".join(c.text for c in chunks))
    win = 20
    shingles = [src_norm[i:i + win] for i in range(0, max(len(src_norm) - win, 0), win)]
    if shingles:
        hit = sum(1 for s in shingles if s in blob_norm)
        outcome.coverage_pct = round(hit * 100.0 / len(shingles), 1)
    outcome.body_lines = len(shingles)
    outcome.missing_lines = len(shingles) - sum(1 for s in shingles if s in blob_norm)
    return outcome


def run_strategy(name: str, fn, text: str) -> Outcome:
    # 预热一次，排除首次导入/缓存的影响
    try:
        fn(text)
    except Exception:
        pass

    elapsed = []
    chunks = []
    try:
        for _ in range(RUNS):
            t0 = time.perf_counter()
            chunks = fn(text)
            elapsed.append((time.perf_counter() - t0) * 1000)
    except Exception as exc:  # noqa: BLE001 - 对比脚本要记录而不是中断
        return Outcome(name=name, ok=False, error=f"{type(exc).__name__}: {exc}\n{traceback.format_exc(limit=3)}")

    return Outcome(name=name, ok=True, chunks=chunks, elapsed_ms=statistics.median(elapsed))


def _truncate(s: str, n: int = 100) -> str:
    s = " ".join(s.split())
    return s if len(s) <= n else s[:n] + "…"


def write_report(corpus, outcomes: list[Outcome], versions: dict, variant: Outcome | None = None, tag: str = "") -> Path:
    if not RESULTS_DIR.exists():  # 不用 exist_ok：某些环境（含沙箱 shim）会对已存在的目录抛 EEXIST
        RESULTS_DIR.mkdir(parents=True)
    lines: list[str] = []
    add = lines.append

    add("# P03 分块方案对比报告")
    add("")
    add("> 由 `tests/benchmark/run_benchmark.py` 自动生成，勿手改。")
    add("")
    add("## 1. 测试条件")
    add("")
    add(f"- 语料：`{Path(corpus.path).name}`，{corpus.total_chars} 字符 / {corpus.total_lines} 行")
    if corpus.sliced:
        add(f"- 截取：按「1 页 = {PAGE_CHARS} 字符」取前 {corpus.pages} 页 = **{corpus.kept_chars} 字符 / "
            f"{corpus.kept_lines} 行**，截断点回退到最近空行")
    else:
        add(f"- 截取：**不截取**，全文 {corpus.kept_chars} 字符 / {corpus.kept_lines} 行参与对比")
    add(f"- 覆盖章节：`{corpus.first_heading}` … `{corpus.last_heading}`")
    add(f"- 参数（三者相同，单位=字符）：target={PARAMS['target']} / max={PARAMS['max']} / "
        f"overlap={PARAMS['overlap']} / 尾块下限={PARAMS['min_tail']}")
    add(f"- 环境：Python {sys.version.split()[0]}；" + "；".join(f"{k} {v}" for k, v in versions.items()))
    add(f"- 计时：预热 1 次后取 {RUNS} 次的中位数（仅包含分块调用本身）")
    add("")
    add("## 2. 主结果")
    add("")
    add("| 指标 | 自研 | structchunk | LangChain 组合 |")
    add("|---|---|---|---|")
    rows = [
        ("是否成功", lambda o: "✅" if o.ok else "❌"),
        ("块数", lambda o: str(o.n)),
        ("总字符", lambda o: str(o.chars)),
        ("块长度 最小/中位/p90/最大", lambda o: f"{o.size_min} / {o.size_median:.0f} / {o.size_p90} / {o.size_max}"),
        ("超过 max 的块数", lambda o: str(o.over_max)),
        ("块间重叠（中位字符）", lambda o: str(o.overlap_median)),
        ("同节相邻对 / 零重叠对", lambda o: f"{o.same_section_pairs} / {o.overlap_zero_pairs}"),
        ("章节路径为空", lambda o: str(o.blank_section)),
        ("不同 section_path 数", lambda o: str(o.distinct_sections)),
        ("可定位块占比", lambda o: f"{o.locatable}/{o.n}"),
        ("原文覆盖率（20字窗）", lambda o: f"{o.coverage_pct}%"),
        ("块内含标题信息", lambda o: f"{o.with_heading}/{o.n}"),
        ("耗时中位（ms）", lambda o: f"{o.elapsed_ms:.1f}"),
    ]
    for label, fn in rows:
        add(f"| {label} | " + " | ".join(fn(o) if o.ok else "—" for o in outcomes) + " |")
    add("")

    add("## 3. 输出差异（各取首块）")
    add("")
    for o in outcomes:
        if not o.ok:
            add(f"### {o.name}")
            add("")
            add("```text")
            add(o.error.strip()[:800])
            add("```")
            add("")
            continue
        add(f"### {o.name}")
        add("")
        if not o.chunks:
            add("（无输出）")
            add("")
            continue
        for c in o.chunks[:2]:
            add(f"- **#{c.index}** `{c.section_path or '(空)'}` · {c.size} 字符")
            add(f"  > {_truncate(c.text, 160)}")
        add("")

    if variant is not None and variant.ok:
        add("## 4. 补充实验：自研 + 标题前缀")
        add("")
        base0 = outcomes[0]
        add(f"上面「块内含标题信息」一列显示自研方案只有 {base0.with_heading}/{base0.n} 的块带标题——"
            "embedding 看不到所属章节。本实验验证这个问题是否只是「加前缀」就能补上（structchunk 就是这么做的）。")
        add("")
        add("| 指标 | 自研（原样） | 自研 + `section_path` 前缀 |")
        add("|---|---|---|")
        base = outcomes[0]
        add(f"| 块数 | {base.n} | {variant.n} |")
        add(f"| 总字符 | {base.chars} | {variant.chars}（+{variant.chars - base.chars}） |")
        add(f"| 超过 max 的块数 | {base.over_max} | {variant.over_max} |")
        add(f"| 块内含标题信息 | {base.with_heading}/{base.n} | {variant.with_heading}/{variant.n} |")
        add(f"| 可定位块占比 | {base.locatable}/{base.n} | {variant.locatable}/{variant.n} |")
        add("")

    add("## 5. 异常")
    add("")
    bad = [o for o in outcomes if not o.ok]
    add("无。" if not bad else "；".join(f"{o.name}: {o.error.splitlines()[0]}" for o in bad))
    add("")

    report = RESULTS_DIR / f"benchmark-report{tag}.md"
    report.write_text("\n".join(lines), encoding="utf-8")

    for o in outcomes:
        if o.ok:
            payload = [asdict(c) for c in o.chunks[:5]]
            (RESULTS_DIR / f"chunks-{o.name}{tag}.json").write_text(
                json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8"
            )
    return report


def package_versions() -> dict:
    import importlib.metadata as md

    out = {}
    for name in ("structchunk", "langchain-text-splitters", "langchain-core", "markdown-it-py"):
        try:
            out[name] = md.version(name)
        except md.PackageNotFoundError:
            out[name] = "未安装"
    return out


def main() -> int:
    parser = argparse.ArgumentParser(description="三/四方案分块对比")
    parser.add_argument("--input", default=str(HANDBOOK), help="待测 markdown 文件")
    parser.add_argument("--pages", type=int, default=PAGES, help="截取前 N 页；0 表示全文")
    parser.add_argument("--tag", default="", help="输出文件名后缀，避免覆盖既有报告")
    args = parser.parse_args()

    corpus = load_corpus(Path(args.input), pages=args.pages)
    print(f"语料：{corpus.kept_chars} 字符 / {corpus.kept_lines} 行（原文 {corpus.total_chars}）")

    strategies = [
        ("自研", strategy_ours.split),
        ("structchunk", strategy_structchunk.split),
        ("LangChain", strategy_langchain.split),
    ]

    outcomes: list[Outcome] = []
    for name, fn in strategies:
        o = run_strategy(name, fn, corpus.text)
        if o.ok:
            o = measure(o, corpus.text)
        outcomes.append(o)
        status = "OK" if o.ok else "FAIL"
        print(f"  {name:<14} {status:<5} 块={o.n:<4} 耗时={o.elapsed_ms:.1f}ms")

    variant = run_strategy("自研+标题前缀", lambda tx: strategy_ours.split(tx, prefix_section=True), corpus.text)
    if variant.ok:
        variant = measure(variant, corpus.text)
        print(f"  {'自研+标题前缀':<12} OK    块={variant.n:<4} 耗时={variant.elapsed_ms:.1f}ms")

    report = write_report(corpus, outcomes, package_versions(), variant, args.tag)
    print(f"\n报告已写入：{report}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
