"""PDF 和 Word 解析在独立进程中串行执行，避免并发调用 PyMuPDF。"""
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import threading
import time

from app.rag.parser import BaseParser, Block, EmptyDocumentError, ParsedDocument, Section

_admission = threading.BoundedSemaphore(6)
_worker = threading.Lock()
_heading = re.compile(r'^第[一二三四五六七八九十百零〇\d]+(章|节|篇|部分)')
_article = re.compile(r'^第\s*([一二三四五六七八九十百千万零〇两\d]+)\s*条')


def _extract(raw: bytes, ext: str) -> dict:
    if not _admission.acquire(False):
        raise EmptyDocumentError("解析队列已满，请稍后重新上传")
    try:
        deadline = time.monotonic() + 60
        if not _worker.acquire(timeout=59):
            raise EmptyDocumentError("等待解析超时，请稍后重试")
        try:
            proc = subprocess.run(
                [sys.executable, "-m", "app.rag.binary_worker", ext],
                cwd=Path(__file__).resolve().parents[2],
                input=raw, capture_output=True, timeout=max(1, deadline - time.monotonic()),
                creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0),
                env={k: v for k, v in os.environ.items() if k.upper() in {
                    'SYSTEMROOT', 'TEMP', 'TMP', 'PATH', 'WINDIR', 'LANG', 'HOME', 'USERPROFILE'}},
            )
        finally:
            _worker.release()
    except subprocess.TimeoutExpired as exc:
        raise EmptyDocumentError("文档解析超过 60 秒，请拆分后上传") from exc
    finally:
        _admission.release()
    if proc.returncode:
        raise EmptyDocumentError("文档解析进程异常，请检查文件或拆分后重试")
    data = json.loads(proc.stdout)
    if 'error' in data:
        raise EmptyDocumentError(data['error'])
    return data


def _sections(items, is_pdf):
    stack = []
    current = None
    sections = []
    clause = ""
    for page, position, level, kind, text in items:
        text = text.strip()
        if not text:
            continue
        article = _article.match(text) if kind != 'table' else None
        heading = _heading.match(text) if kind != 'table' and len(text) < 72 else None
        if not article and (level or heading):
            level = level or {'章': 2, '节': 3}.get(heading[1], 1)
            while stack and stack[-1][0] >= level:
                stack.pop()
            stack.append((level, text[:100]))
            clause = ""
            current = None
            continue
        if article:
            clause = '第' + article[1] + '条'
        if (current is None or article or current.page != page or kind == 'table'
                or current.blocks[-1].kind == 'table' or (not is_pdf and not clause)):
            loc = f'第{page}页' if is_pdf else position
            path = ' > '.join([h for _, h in stack])[:300]
            path = f'{path} > {loc}' if path else loc
            current = Section(len(stack), stack[-1][1] if stack else loc, path, clause,
                              page=page, locator=loc)
            sections.append(current)
        # PDF 一行经常只是排版换行。连续中文行合为自然段，避免检索词被额外换行打断。
        if (is_pdf and kind == 'paragraph' and current.blocks and not article
                and not re.match(r'^(?:[（(]|[一二三四五六七八九十]+、|\d+[.、])', text)
                and not current.blocks[-1].text.endswith(('。', '！', '？', '；', '：'))):
            last = current.blocks[-1].text
            sep = ' ' if last[-1].isascii() and text[0].isascii() else ''
            current.blocks[-1] = Block(kind, last + sep + text)
        else:
            current.blocks.append(Block(kind, text))
    if not sections:
        raise EmptyDocumentError("文档没有可提取的正文，请上传文本型文件")
    return sections


class _OfficeParser(BaseParser):
    extension = ""

    def supports(self, file_name):
        return file_name.lower().endswith(self.extension)

    def parse(self, raw, file_name):
        data = _extract(raw, self.extension)
        return ParsedDocument(file_name, Path(file_name).stem,
                              _sections(data['items'], self.extension == '.pdf'),
                              data['warnings'], data.get('html', ''), data.get('pages', 0))


class PdfParser(_OfficeParser):
    extension = '.pdf'


class DocxParser(_OfficeParser):
    extension = '.docx'
