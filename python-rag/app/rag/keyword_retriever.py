"""P20 单个只读快照。分词器、分块和 BM25 统计量同生共存。"""
from dataclasses import replace
import re
import unicodedata

from app.rag.retriever import RetrievedChunk, VectorRetriever

_TERMS = """转专业 专业分流 学分绩 勤工助学 国家励志奖学金 国家奖学金 国家助学金
开除学籍 留校察看 退役士兵 学士学位 学生公寓 申诉 不得 不低于""".split()
_STOP = set("的 了 吗 呢 什么 哪些 怎么 是否 如何 多少 可以 一般 学生 请问 我 想 有 在 是 要".split())
_ARTICLE = re.compile(r"第\s*([一二三四五六七八九十百千零〇两\d]+)\s*条")
_DIGITS = dict(zip("零一二三四五六七八九〇两", [*range(10), 0, 2]))


def _article(match):
    text = match[1]
    if text.isdecimal():
        return f" 第{text.lstrip('0') or '0'}条 "
    total = digit = 0
    for char in text:
        if char in _DIGITS:
            digit = _DIGITS[char]
        elif char in "十百千":
            total += (digit or 1) * {"十": 10, "百": 100, "千": 1000}[char]
            digit = 0
        else:
            return match[0]
    return f" 第{total + digit}条 "


def has_article(text: str) -> bool:
    return bool(_ARTICLE.search(unicodedata.normalize("NFKC", text)))


def article_numbers(text: str) -> set[str]:
    return {_article(m).strip() for m in _ARTICLE.finditer(unicodedata.normalize("NFKC", text))}


class KeywordRetriever:
    def __init__(self, payloads, settings):
        # 在重建线程加载。可选依赖故障不会阻塞已有向量链路。
        import jieba
        from rank_bm25 import BM25Plus

        self.tokenizer = jieba.Tokenizer()
        for word in _TERMS:
            self.tokenizer.add_word(word)
        if settings.bm25_dict_path:
            self.tokenizer.load_userdict(settings.bm25_dict_path)
        chunks = {}
        for payload in payloads:
            if not payload or payload.get("chunk_index") is None:
                raise ValueError("分块标识缺失")
            c = VectorRetriever.from_payload(payload)
            if not c.doc_id or not c.text.strip() or c.key in chunks:
                raise ValueError("分块无效或重复")
            chunks[c.key] = c
        self.chunks = tuple(chunks[k] for k in sorted(chunks))
        self.web_ids = frozenset(c.doc_id for c in self.chunks if c.doc_id.startswith("web-"))
        corpus = [self.tokens(self._document(c)) for c in self.chunks]
        # delta=0 保证无匹配时得分为零；该 IDF 在单块语料中也为正。
        self.model = BM25Plus(corpus, k1=settings.bm25_k1, b=settings.bm25_b,
                              delta=0) if any(corpus) else None

    @staticmethod
    def _document(c):
        prefix = [x for x in (c.title, c.section_path, c.clause) if x and x not in c.text]
        return " ".join([*prefix, c.text])

    def tokens(self, text):
        text = _ARTICLE.sub(_article, unicodedata.normalize("NFKC", text).lower())
        words = []
        for part in re.split(r"(第\d+条|\d+(?:\.\d+)?(?:元|日|天|个工作日)?)", text):
            if re.fullmatch(r"第\d+条", part):
                words.append(part)
            elif part and part[0].isdigit():
                words.append(part)
                number = re.match(r"[\d.]+", part)[0]
                if number != part:
                    words.append(number)
            else:
                words.extend(w for w in self.tokenizer.cut_for_search(part, HMM=False)
                             if w.isalnum() and w not in _STOP)
        return words

    def search(self, question: str, limit: int, excluded: frozenset[str],
               active_web_ids: tuple[str, ...] = ()) -> list[RetrievedChunk]:
        if self.model is None:
            return []
        # 按请求应用数据库发布快照，缺省不发布任何网页。不可修改共享的分词索引。
        if self.web_ids:
            excluded = excluded | self.web_ids.difference(active_web_ids)
        terms = list(dict.fromkeys(self.tokens(question)))
        # 条号是明确的查找条件，补一次查询词频，避免被“学籍”等多义词淹没。
        articles = [term for term in terms if _ARTICLE.fullmatch(term)]
        scores = self.model.get_scores(terms + articles)
        matched = (i for i, score in enumerate(scores)
                   if score > 0 and self.chunks[i].doc_id not in excluded)
        best = sorted(matched, key=lambda i: -scores[i])[:limit]
        return [replace(self.chunks[i], score=float(scores[i])) for i in best]
