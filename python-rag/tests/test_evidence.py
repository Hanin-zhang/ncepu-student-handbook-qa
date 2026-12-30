from dataclasses import replace

from app.rag.context import QueryContext, timing_evidence
from app.rag.evidence import direct_article, exam_evidence, organize, sensitive, supported
from app.rag.generator import build_citations
from app.rag.retriever import RetrievedChunk


def chunk(text, path="学校学籍管理规定（2026年修订）", index=2):
    return RetrievedChunk("doc", "手册", path, "第一条", "手册.md", "v1", index, text, .9)


def test_split_keeps_original_location_and_does_not_relabel_overlap():
    c = chunk("上条余文。\n**第一条** 学习。\n**第二条** 休学不超过2年。")
    parts = organize("休学", [c])
    assert [p.clause for p in parts] == ["", "第一条", "第二条"]
    citations = build_citations([3, 2, 3], parts)
    assert [c.clause for c in citations] == ["第二条", "第一条"]
    assert citations[0].chunk_index == 2 and "2年" in citations[0].snippet
    assert supported("学籍管理规定第2条", "休学不超过2年。", citations, parts)
    assert not supported("学籍管理规定第2条", "休学不超过3年。", citations, parts)
    assert not supported("学籍管理规定第2条", "休学不超过2年。", citations[1:], parts)
    assert not supported("2025年修订的学籍管理规定", "休学。", citations, parts)


def test_different_titles_and_ambiguous_direct_lookup():
    a = chunk("第六条 可以申请奖学金。", "普通高等学校学生管理规定")
    b = chunk("第六条 依照学校规定申请奖学金。", "华北电力大学学生管理规定", 8)
    q = "《华北电力大学学生管理规定》第6条讲了什么？"
    items = organize(q, [a, b])
    assert len(items) == 1 and items[0].chunk_index == 8
    assert direct_article(q, items) == items
    assert not direct_article("学生管理规定第6条", [a, b])
    assert not direct_article("《缺失的学生管理规定》第6条", [a, b])
    assert not supported(q, "无法确定。", [], items)


def test_explicit_amount_conflict_and_comparison():
    old = chunk("入伍学费资助每年8000元。", "入伍政策简介")
    new = chunk("第五条 学费补偿以当年国家最新政策为准。", "服兵役细则", 3)
    items = organize("当兵能补多少", [old, new])
    assert [i.chunk_index for i in items] == [3]
    assert sensitive("当兵资助", items)
    assert len(organize("比较入伍资助的历史标准", [old, new])) == 2
    assert not sensitive("普通问题", [old])


def test_timing_preserves_organizer_and_avoids_unrequested_year():
    a = chunk("第五条 转专业一般在一年级结束后进行，由教务处统一组织。")
    b = replace(a, text="第八条 第三学期办理转专业手续。")
    assert "教务处" in timing_evidence(QueryContext("转专业什么时候申请", "转专业"), [b, a])[0].text
    assert not timing_evidence(QueryContext("2035年转专业何时办理", "转专业"), [b, a])


def test_exam_classification_requires_three_conditions_from_same_policy():
    question = "考试时带手机一定算作弊吗？"
    a = chunk("第一条 手机应当按监考教师指定位置放置。", "考试规范 > 守则")
    b = chunk("第二条 属考试违纪：\n2. 未按监考教师指定位置放置携带物品；", "考试规范 > 违规")
    c = chunk("第三条 属考试作弊：\n4. 携带电子通讯设备进入考位，且带有考试相关内容；", "考试规范 > 违规")
    assert not exam_evidence(question, [a, b, replace(c, version="old")])
    evidence = exam_evidence(question, [a, b, c])
    assert "未按" in evidence[1].text and "且带有" in evidence[2].text
