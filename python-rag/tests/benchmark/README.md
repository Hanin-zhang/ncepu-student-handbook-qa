# P03 分块方案对比（benchmark）

对三个候选方案做同一输入、同一参数、同一环境的横向对比，为 P03 选型提供数据。
**这不是生产代码**，也不属于课程交付物；生产实现见 `python-rag/app/rag/`（P03 落地）。

## 三个方案

| 目录内模块 | 方案 | 依赖 |
|---|---|---|
| `strategy_ours.py` | 自研（03 §4.2.1/§4.2.2 的原型：markdown-it-py 标题栈 + 段落切分 + 同节 overlap） | `markdown-it-py` |
| `strategy_structchunk.py` | `structchunk` 0.1.0 的 hierarchical 算法 | `structchunk` |
| `strategy_langchain.py` | `MarkdownHeaderTextSplitter` + `RecursiveCharacterTextSplitter` | `langchain-text-splitters`（含 `langchain-core`） |

## 运行

```bash
cd python-rag

# ★ 必须用独立的 .venv-bench，不要装进主 .venv
#   原因：langchain-core 会带进 langsmith，而它注册了一个 pytest 插件，
#   该版本导入即抛 NameError: FeedbackConfigSchema，会直接把项目测试打挂。
python3.11 -m venv .venv-bench
.venv-bench/bin/pip install -r requirements-benchmark.txt

# 默认：学生手册.md 前 20 页
.venv-bench/bin/python tests/benchmark/run_benchmark.py

# 任意文件；--pages 0 表示全文对比
.venv-bench/bin/python tests/benchmark/run_benchmark.py \
    --input /path/to/doc.md --pages 0 --tag="-任意后缀"
```

输出：

- `results/benchmark-report.md` —— 对比报告（自动生成，勿手改）
- `results/chunks-<方案>.json` —— 每方案前 5 块的明细，便于人工核对

## 语料与参数

- 语料：仓库根 `学生手册.md`，按「1 页 = 2000 字符」取前 20 页。
  **该文件没有页码标记**（无换页符、无"第 X 页"），所以"分页"是显式近似：
  截断点回退到最近空行，避免切断条款。
- 参数（三者相同，单位=**字符**）：`target=600 / max=900 / overlap=120 / 尾块下限=90`。
  用字符而非 token，是因为 structchunk 只支持字符；否则三者不可比。
  token 换算待 Q-01（LLM 供应商）确定后用真实 tokenizer 校准。

## 指标口径

| 指标 | 定义 |
|---|---|
| 块间重叠 | 相邻且**同一 section_path** 的两块，`prev` 的后缀与 `next` 的前缀的最长公共长度 |
| 可定位块 | 先剥掉块首标题行，再取首/中/尾三个 20 字符窗口，命中 ≥2 个即算原文真实切片 |
| 块内含标题信息 | 块正文是否包含其 `section_path` 的末级标题（embedding 能否"看到"所属章节） |
| 原文覆盖率 | 正文按 20 字滑动窗切片，统计有多少片段出现在输出里。**不能用"整行是否存在"**：长段落被切开后整行不连续，会误报"内容丢失" |
| 耗时 | 预热 1 次后取 3 次中位数，仅计分块调用本身 |

## 已知局限

- 只测 20 页、单文档，**不足以代表全量手册**（更长文档才会暴露 O(n²) 之类的性能问题）；
- 三个方案的"最优参数"其实不同，这里强行拉平参数是为了可比，不代表各自调优后的表现；
- `structchunk` 与 LangChain 都会把标题写进正文，直接按"是否原文切片"打分会误判，
  所以 `可定位` 指标先剥标题行（该调整本身仍是一种口径选择）。
