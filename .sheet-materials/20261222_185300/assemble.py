# -*- coding: utf-8 -*-
"""合并 P01~P21 数据生成 378 条完整用例素材 JSON。"""
import json
from pathlib import Path
import part1, part2, part3

BASE = Path(__file__).parent
ALL = {}
ALL.update(part1.PARTS)
ALL.update(part2.PARTS)
ALL.update(part3.PARTS)

HEADERS = ["模块", "编号", "标题", "状态", "维护人", "用例类型", "重要程度", "测试类型",
           "预估工时", "剩余工时", "关联工作项", "前置条件", "步骤描述", "预期结果", "关注人", "备注"]

OWNER = {
    "张瀚": [1, 2, 5, 6, 9, 10, 15, 16, 17, 18, 19, 20, 21],
    "李可涵": [3, 4, 7, 8, 11, 12, 13, 14],
}
P2OWNER = {p: o for o, ps in OWNER.items() for p in ps}

PRE_BY_TYPE = {
    "配置相关": "相关服务与配置文件就绪，按用例场景调整配置项",
    "安全相关": "服务已启动，认证/验签/过滤能力启用",
    "安装部署": "单机部署环境就绪，服务与证书按基线配置",
    "接口测试": "对应服务已启动，接口可访问",
    "UI测试": "前端已启动并登录，目标页面可访问",
    "兼容性测试": "前端已启动并登录，视口设置为 375px",
    "功能测试": "对应服务与测试数据就绪",
}

rows = []
for p in range(1, 22):
    cases = ALL[p]
    assert len(cases) == 18, f"P{p:02d} has {len(cases)} cases"
    owner = P2OWNER[p]
    watcher = "李可涵" if owner == "张瀚" else "张瀚"
    pa = f"P{p:02d}"
    for b, (title, basis, expect, ctype, priority, ttype) in enumerate(cases, start=1):
        full_title = f"{pa}-{b}--{title}"
        est = 1 if ttype == "自动" else 2
        pre = PRE_BY_TYPE.get(ctype, "对应服务与测试数据就绪")
        steps = f"1.按「{title}」准备前置条件并触发对应场景\n2.检查返回结果、日志与落库/索引状态"
        expect_text = f"1.{expect}\n2.无未捕获异常、敏感明文或残留脏数据"
        rows.append({
            "模块": "全量测试",
            "编号": "",
            "标题": full_title,
            "状态": "",
            "维护人": owner,
            "用例类型": ctype,
            "重要程度": priority,
            "测试类型": ttype,
            "预估工时": est,
            "剩余工时": est,
            "关联工作项": pa,
            "前置条件": pre,
            "步骤描述": steps,
            "预期结果": expect_text,
            "关注人": watcher,
            "备注": basis,
        })

assert len(rows) == 378, len(rows)
assert len(set(r["标题"] for r in rows)) == 378, "duplicate titles"
(BASE / "testcases_full.json").write_text(
    json.dumps({"headers": HEADERS, "rows": rows}, ensure_ascii=False, indent=2), encoding="utf-8")

md = ["# 素材说明（P01~P21 全量 378 条）", "",
      "- 数据文件：`testcases_full.json`，378 行 × 16 列，字段顺序与模板第 2 行表头一致。",
      "- 标题格式：`Pa-b--详细内容`，如 `P01-1--...`；编号列与状态列留空（导入新建用例）。",
      "- 模块列统一为「全量测试」，关联工作项为对应 `Pa`。",
      "- 负责人按 P 阶段分配：张瀚 13 个阶段 234 条，李可涵 8 个阶段 144 条；关注人交叉互补。",
      "- 依据来源：`python-rag/tests/`、`java-service/src/test/`、`web/tests/`、`tests/e2e/*.yaml`、`scripts/verify*`、`docs/04-开发排期表.md`、`docs/二期排期开发表.md`、`docs/ops/` 与 PRD。",
      "- 每个 P 阶段严格 18 条，共 21 × 18 = 378 条。",
      "- 目标：覆盖当前打开的表格 `test_case!A3:P378`（替换原有 104 条，保留 A1 须知与第 2 行表头）。"]
(BASE / "index_full.md").write_text("\n".join(md) + "\n", encoding="utf-8")
print("rows:", len(rows), "phases:", 21, "per phase: 18")
