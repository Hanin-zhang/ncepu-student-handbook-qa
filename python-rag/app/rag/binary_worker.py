"""受限时长的单文档子进程。仅从 stdin 接收文件，不访问外部链接，不执行 OCR。"""
from collections import Counter
from contextlib import ExitStack, redirect_stdout
from io import BytesIO
import json
import re
import sys
import zipfile


class Invalid(Exception):
    pass


def table_text(rows):
    width = max(map(len, rows))
    lines = []
    for row in rows:
        cells = [' '.join((s or '').split()).replace('|', r'\|') for s in row]
        lines.append('| ' + ' | '.join(cells + [''] * (width - len(cells))) + ' |')
    lines.insert(1, '| ' + ' | '.join(['---'] * width) + ' |')
    return '\n'.join(lines)


def pdf_blocks(page):
    """有框表按单元格提取，其余文字按同行、分栏、无框表顺序重建。"""
    items, boxes, spans = [], [], []
    if sum(len(d['items']) for d in page.get_drawings()) >= 5:
        finder = page.find_tables(use_layout=False)
        for t in finder.tables:
            if t.col_count >= 2 and t.row_count >= 2:
                boxes.append(t.bbox)
                items.append((t.bbox[1], 'table', table_text(t.extract())))
    for block in page.get_text('dict', flags=0)['blocks']:
        for line in block.get('lines', []):
            x, y, right, bottom = line['bbox']
            text = ''.join(s['text'] for s in line['spans']).strip()
            if not text or any(a <= (x+right)/2 <= c and b <= (y+bottom)/2 <= d for a,b,c,d in boxes):
                continue
            if (y < 38 or bottom > page.rect.height - 38) and re.fullmatch(r'[-—\s]*\d+[-—\s]*', text):
                continue
            spans.append((y, x, right, text))
    groups = []
    for span in sorted(spans):
        if not groups or span[0] - groups[-1][0][0] > 2:
            groups.append([])
        groups[-1].append(span)
    for group in groups:
        group.sort(key=lambda s: s[1])
    mid = page.rect.width / 2
    right = [s[0] for s in spans if mid <= s[1] < mid * 1.4]
    if not boxes and len(right) >= 5 and max(map(len, groups)) <= 2:
        start, end = min(right)-12, max(right)+12
        parts = [[], [], [], []]
        for y, x, r, text in sorted(spans):
            parts[0 if y < start else 3 if y > end else 1 if x < mid else 2].append((y, 'paragraph', text))
        if min(len(parts[1]), len(parts[2])) >= 5 and not any(
                x < mid < r and start <= y <= end for y,x,r,_ in spans):
            return [row for part in parts for row in part]
    def columns(group):
        return tuple(round(s[1]/6) for s in group)
    repeated = Counter(columns(g) for g in groups if len(g) >= 3)
    i = 0
    while i < len(groups):
        row = groups[i]
        j = i+1
        if repeated[columns(row)] >= 3:
            while j < len(groups) and columns(groups[j]) == columns(row):
                j += 1
        if j-i >= 3:
            items.append((row[0][0], 'table', table_text([[s[3] for s in g] for g in groups[i:j]])))
        else:
            j = i+1
            items.append((row[0][0], 'paragraph', ' '.join(s[3] for s in row)))
        i = j
    return sorted(items, key=lambda t: t[0])


def verify_tables(checker, raw, n, primary, warnings):
    """两种提取结果不一致时保留主解析结果并标明页码，不合并两份数据。"""
    try:
        if not checker:
            import pdfplumber
            checker.append(pdfplumber.open(BytesIO(raw)))
        page = checker[0].pages[n-1]
        try:
            tables = page.extract_tables()
            other = [table_text(rows) for rows in tables if rows]
        finally:
            page.close()
        def clean(rows):
            return [re.sub(r'\s+', '', t) for t in rows]
        if clean(primary) != clean(other):
            warnings.append(f'第 {n} 页表格提取结果有差异，请核对表头和数值')
    except Exception:
        warnings.append(f'第 {n} 页表格未能交叉核对，请查看原文')


def pdf(raw):
    import pymupdf as mu
    if not raw.lstrip().startswith(b'%PDF-'):
        raise Invalid('内容与 PDF 格式不符')
    with ExitStack() as resources:
        doc = resources.enter_context(mu.open(stream=raw, filetype='pdf'))
        checker = []
        resources.callback(lambda: checker and checker[0].close())
        if doc.needs_pass or doc.is_encrypted or doc.metadata.get('encryption'):
            raise Invalid('暂不支持加密 PDF，请先解密')
        if doc.is_repaired:
            raise Invalid('PDF 文件已损坏，请重新导出')
        if len(doc) > 500:
            raise Invalid('PDF 超过 500 页，请拆分上传')
        items, warnings, margins = [], [], Counter()
        length = 0
        for n, page in enumerate(doc, 1):
            images = page.get_image_info()
            area = sum((mu.Rect(im['bbox']) & page.rect).get_area() for im in images)
            if images and (area >= .45 * page.rect.get_area()
                           or not re.sub(r'[\s\d—-]', '', page.get_text())):
                raise Invalid(f'第 {n} 页疑似扫描页或大幅图片，不支持扫描或混合文档，请移除后上传')
            blocks = pdf_blocks(page)
            tables = [text for _, kind, text in blocks if kind == 'table']
            if tables:
                verify_tables(checker, raw, n, tables, warnings)
            margin_text = set()
            for y, kind, text in blocks:
                length += len(text)
                if length > 1500000 or len(items) >= 50000:
                    raise Invalid('PDF 正文过长，请拆分后上传')
                margin = y < 36 or y > page.rect.height - 40
                if margin and kind != 'table' and len(text) < 60:
                    margin_text.add(text)
                items.append([n, margin, 0, kind, text])
                if re.search('[\ue000-\uf8ff\ufffd]', text):
                    warnings.append(f'第 {n} 页存在异常字符或公式，请核对原文')
            margins.update(margin_text)
        items = [row for row in items if not row[1] or margins[row[-1]] < max(3, len(doc)*.6)]
        return dict(items=items, pages=len(doc), warnings=list(dict.fromkeys(warnings)))


def word(raw):
    import docx
    import mammoth
    from docx.text.paragraph import Paragraph
    with zipfile.ZipFile(BytesIO(raw)) as package:
        names = package.namelist()
        if 'word/document.xml' not in names or 'word/vbaProject.bin' in names:
            raise Invalid('请上传标准 DOCX 文件，不支持宏文档')
        if len(names) > 2000 or sum(i.file_size for i in package.infolist()) > 64*1024**2:
            raise Invalid('DOCX 解压后体积过大，请拆分上传')
        for name in names:
            if name.lower().endswith(('.xml', '.rels')) and b'<!DOCTYPE' in package.read(name).upper():
                raise Invalid('文档包含不支持的 XML 声明')
    doc = docx.Document(BytesIO(raw))
    section = doc.sections[0]
    width = (section.page_width or docx.shared.Inches(8.5)) - (section.left_margin or 0) - (section.right_margin or 0)
    height = (section.page_height or docx.shared.Inches(11)) - (section.top_margin or 0) - (section.bottom_margin or 0)
    elements = doc.element.body
    sizes = elements.xpath('.//wp:extent')
    if (sum(int(s.get('cx')) * int(s.get('cy')) for s in sizes) >= .45 * width * height
            or elements.xpath('.//w:pict') or len(elements.xpath('.//a:blip')) > len(sizes)):
        raise Invalid('DOCX 含大幅图片或疑似扫描内容，不支持扫描或混合文档')
    styles = {}
    for style in doc.styles:
        match = re.fullmatch(r'(?:Heading|标题)\s*([1-9])', style.name or '', re.I)
        if match:
            styles[style.style_id] = int(match[1])
    items, warnings = [], []
    index = table = 0
    for b in doc.iter_inner_content():
        if isinstance(b, Paragraph):
            index += 1
            if b.text.strip():
                items.append([0, f'第{index}段', styles.get(b._p.style, 0), 'paragraph', b.text])
        else:
            table += 1
            rows, seen = [], set()
            for row in b.rows:
                values = []
                for cell in row.cells:
                    if cell._tc in seen:
                        continue
                    seen.add(cell._tc)
                    values.append(cell.text)
                if any(s.strip() for s in values):
                    rows.append(values)
            if rows:
                items.append([0, f'表格{table}', 0, 'table', table_text(rows)])
    if elements.xpath('.//m:oMath') or elements.xpath('.//w:txbxContent') or elements.xpath('.//w:tbl//w:tbl'):
        warnings.append('包含公式、文本框或嵌套表格，可能无法完整提取，请核对原文')
    if sizes:
        warnings.append('仅提取文字与表格，插图未参与检索')
    if not items:
        raise Invalid('DOCX 为空或没有可提取的正文')
    if sum(len(i[-1]) for i in items) > 1500000 or len(items) > 50000:
        raise Invalid('DOCX 正文过长，请拆分后上传')
    converted = mammoth.convert_to_html(BytesIO(raw), external_file_access=False,
                                        convert_image=lambda _: [])
    return dict(items=items, html=converted.value, warnings=warnings)


if __name__ == '__main__':
    raw = sys.stdin.buffer.read()
    try:
        with redirect_stdout(sys.stderr):
            result = pdf(raw) if sys.argv[1] == '.pdf' else word(raw)
    except Invalid as exc:
        result = {'error': str(exc)}
    except Exception:
        result = {'error': '文件损坏、加密或内容与扩展名不符，请检查后上传'}
    sys.stdout.buffer.write(json.dumps(result, ensure_ascii=False).encode('utf8'))
