from io import BytesIO

import docx
import pytest
from reportlab.pdfgen.canvas import Canvas
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.cidfonts import UnicodeCIDFont
from PIL import Image

from app.rag.parser import ParserRegistry, EmptyDocumentError, UnsupportedFormatError


def _pdf(mixed=False):
    buf = BytesIO()
    pdfmetrics.registerFont(UnicodeCIDFont("STSong-Light"))
    c = Canvas(buf)
    c.setFont("STSong-Light", 13)
    c.drawString(60, 760, "第一章  学籍管理")
    c.drawString(60, 710, "第一条  申请转专业需要向教务处提交材料。")
    c.showPage()
    if mixed:
        c.drawInlineImage(Image.new("RGB", (32, 36)), 0, 0, 580, 800)
    else:
        c.setFont("STSong-Light", 13)
        c.drawString(60, 700, "材料包括成绩单。")
        c.drawString(60, 630, "第二条  本规定自公布之日起实施。")
    c.showPage()
    c.save()
    return buf.getvalue()


def test_pdf_pages_clauses_and_continuation():
    doc = ParserRegistry().parse(_pdf(), "学生手册.PDF")
    assert doc.pages == 2
    assert [(s.page, s.clause) for s in doc.sections] == [(1, "第一条"), (2, "第一条"), (2, "第二条")]
    assert '第2页' in doc.sections[-1].section_path


def test_mixed_pdf_rejected():
    with pytest.raises(EmptyDocumentError, match="第 2 页"):
        ParserRegistry().parse(_pdf(True), 'mixed.pdf')


def test_docx_without_heading_table_order_and_merge():
    d = docx.Document()
    d.add_paragraph('办理说明')
    table = d.add_table(rows=2, cols=2)
    table.cell(0, 0).merge(table.cell(0, 1)).text = '申请流程'
    table.cell(1, 0).text = '材料'
    table.cell(1, 1).text = '成绩单'
    d.add_paragraph('按时提交')
    buf = BytesIO()
    d.save(buf)
    doc = ParserRegistry().parse(buf.getvalue(), "指南.docx")
    assert [s.section_path for s in doc.sections] == ['第1段', '表格1', '第2段']
    assert doc.sections[1].text.count('申请流程') == 1
    assert not any(s.clause for s in doc.sections)


@pytest.mark.parametrize('ext', ['docx','pdf'])
def test_invalid_type(ext):
    with pytest.raises(EmptyDocumentError):
        ParserRegistry().parse(b'not a document', 'broken.'+ext)
    with pytest.raises(UnsupportedFormatError):
        ParserRegistry().parse(b'%PDF-1.7', 'broken.md')


def test_docx_with_scan_rejected():
    raw = BytesIO()
    Image.new('RGB', (100, 130)).save(raw, format='PNG')
    d = docx.Document()
    d.add_paragraph("正文第一页")
    d.add_page_break()
    d.add_picture(raw, width=docx.shared.Inches(5.8))
    out = BytesIO()
    d.save(out)
    with pytest.raises(EmptyDocumentError, match='扫描'):
        ParserRegistry().parse(out.getvalue(), 'mixed.docx')


def test_docx_empty():
    out = BytesIO()
    docx.Document().save(out)
    with pytest.raises(EmptyDocumentError, match='空'):
        ParserRegistry().parse(out.getvalue(), 'empty.docx')
