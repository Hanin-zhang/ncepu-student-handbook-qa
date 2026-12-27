"""检索仍以原分块为单位。生成时把同一块内的条文拆成独立可引用证据。"""
import re
from dataclasses import replace

from app.rag.context import _ARTICLE
from app.rag.keyword_retriever import article_numbers

_YEAR = re.compile(r"(?:19|20)\d{2}(?=年)")
_TITLE = re.compile(r"《([^》]{2,100})》")
_LIMIT = re.compile(r"当年(?:国家)?最新政策为准")
_AMOUNT = re.compile(r"\d[\d,]*(?:\.\d+)?\s*元")
_QUANTITY = re.compile(r"\d+(?:\.\d+)?(?:个工作日|个月|小时|分钟|元|天|日|年|%|:\d{2})")
_GROUP = re.compile(r"本科生?|研究生|博士|硕士")


def prioritize(question, chunks):
    """只在已召回的候选内调整，未指定的年份不参与排序。"""
    titles = _TITLE.findall(question)
    years = set(_YEAR.findall(question))
    numbers = article_numbers(question)
    groups = set(_GROUP.findall(question))
    if not (titles or numbers or years or groups):
        return chunks

    def cost(item):
        rank, c = item
        path = c.title + ' ' + c.section_path
        exact = any(title in path for title in titles)
        article = bool(numbers & article_numbers(c.clause + '\n' + c.text))
        edition = bool(years.intersection(_YEAR.findall(path)))
        wrong_group = (any(g.startswith('本科') for g in groups) and '研究生' in path and '本科' not in path
                       or not any(g.startswith('本科') for g in groups) and groups
                       and '本科' in path and '研究生' not in path)
        return rank - 6 * exact - 3 * article - 2 * edition + (3 if wrong_group else 0)

    ranked = sorted(enumerate(chunks), key=cost)
    return [replace(c, final_rank=i) for i, (_, c) in enumerate(ranked, 1)]


def articles(chunks):
    seen = set()
    result = []
    for c in chunks:
        body = c.text.removeprefix(c.section_path).strip()
        matches = list(_ARTICLE.finditer(body))
        if not matches:
            result.append(c)
            continue
        # 块首可能是上一条的尾段。无明确条号时只指向章节，避免误挂到下一条。
        leading = body[:matches[0].start()].strip()
        if leading:
            result.append(replace(c, text=leading, clause=""))
        for i, match in enumerate(matches):
            end = matches[i+1].start() if i+1 < len(matches) else len(body)
            text = body[match.start():end].strip()
            key = c.doc_id, c.version, c.section_path, text
            if key not in seen:
                seen.add(key)
                result.append(replace(c, text=text, clause=match[1]))
    return result


def organize(question, chunks):
    items = articles(prioritize(question, chunks))
    titles = _TITLE.findall(question)
    if len(titles) == 1:
        matches = [c for c in items if titles[0] in c.section_path or titles[0] in c.title]
        if matches:
            items = matches
    numbers = article_numbers(question)
    if numbers:
        items.sort(key=lambda c: not numbers.intersection(article_numbers(c.clause)))
    # 有年度动态标准时，避免将另一个介绍性文件中的静态上限作为现行校规。
    if not titles and not re.search("比较|区别|分别|北京市|历史|过去", question):
        dynamic = [c for c in items if _LIMIT.search(c.text)]
        if dynamic:
            items = [c for c in items if not (_AMOUNT.search(c.text)
                     and any(d.section_path != c.section_path and
                             (("学费补偿" in d.text and "学费" in c.text and
                               re.search("入伍|服兵役", c.section_path + c.text))
                              or any(word in c.text and word in d.text for word in
                                     ("学费补偿", "国家助学贷款代偿", "国家奖学金奖励标准", "国家励志奖学金的奖励标准")))
                             for d in dynamic))]
            if not numbers:
                items.sort(key=lambda c: c not in dynamic)
    return items


def direct_article(question, items):
    """文件名和单条号都明确时，短且完整的独立条文可直接出示原文。"""
    numbers = article_numbers(question)
    if len(numbers) != 1 or re.search("比较|区别|分别|以及|结合|和第|、第", question):
        return []
    found = []
    for c in items:
        if article_numbers(c.clause) != numbers or not _ARTICLE.match(c.text):
            continue
        path = c.title + ' ' + c.section_path
        names = re.findall(r"[\u4e00-\u9fff]{2,30}(?:规定|办法|细则|规范|章程)", question.split("第")[0])
        if any(t not in path for t in _TITLE.findall(question)):
            continue
        if not names or not any(name.removeprefix("根据").removeprefix("按照") in path for name in names):
            continue
        if set(_YEAR.findall(question)) - set(_YEAR.findall(path)):
            continue
        found.append(c)
    if len(found) == 1 and len(found[0].text) <= 120 and found[0].text.endswith("。"):
        return found
    return []


def exam_evidence(question, items):
    """按同一制度内的分类引导句与列举项摘录，保留否定词和并列条件。"""
    if (not re.search("手机|通讯设备", question) or not re.search("考场|考位|考试", question)
            or not re.search("违纪|作弊", question)
            or re.search("处分|严重|使用|处罚|处理|《|年|条", question)):
        return []
    policies = {}
    for c in items:
        if not c.clause:
            continue
        key = c.doc_id, c.version, c.section_path.rsplit(" > ", 1)[0]
        group = policies.setdefault(key, {})
        if "手机" in c.text and "指定位置放置" in c.text and "应当" in c.text:
            group["要求"] = c
        for label, term in (("考试违纪", "未按监考教师指定位置"), ("考试作弊", "携带电子通讯设备")):
            if "属" + label not in c.text:
                continue
            line = next((line.strip() for line in c.text.splitlines() if term in line), "")
            if line and line.endswith(("；", "。")):
                group[label] = replace(c, text=label + "：" + re.sub(r"^\d+[.、]\s*", "", line).rstrip("；") + "。")
    full = [group for group in policies.values() if len(group) == 3]
    if len(full) != 1:
        return []
    return [full[0][key] for key in ("要求", "考试违纪", "考试作弊")]


def sensitive(question, items):
    return (bool(_TITLE.search(question) or _YEAR.search(question) or article_numbers(question))
            or any(_LIMIT.search(c.text) for c in items)
            or bool(re.search("多少钱|补多少|额度|期限|几天|多少天|违纪|作弊|分别", question)))


def supported(question, answer, citations, items):
    """只验证可机械核对的条号、标题与数字，不能替代语义复核。"""
    if not citations:
        return False
    keys = {(c.doc_id, c.version, c.chunk_index, c.clause) for c in citations}
    used = [c for c in items if (c.doc_id, c.version, c.chunk_index, c.clause) in keys]
    paths = '\n'.join(c.title + ' ' + c.section_path for c in used)
    if any(t not in paths for t in _TITLE.findall(question)):
        return False
    source = paths + '\n' + '\n'.join(c.text for c in used)
    clauses = article_numbers(' '.join(c.clause for c in used))
    if not article_numbers(question).issubset(clauses) or not article_numbers(answer).issubset(
            clauses | article_numbers(source)):
        return False
    if re.search(r"\d{4}年(?:修订|版)", question) and set(_YEAR.findall(question)) - set(_YEAR.findall(paths)):
        return False
    def compact(text):
        return re.sub(r"[\s*,，]", "", text).replace("：", ":")
    return set(_QUANTITY.findall(compact(answer))) <= set(_QUANTITY.findall(compact(source)))
