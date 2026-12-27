type PolicyBlock =
  | { kind: 'heading' | 'paragraph'; text: string }
  | { kind: 'table'; header: string[]; rows: string[][] }

const tableRow = (line: string) => line.length > 1 && line.startsWith('|') && line.endsWith('|')
const divider = (line: string) => /^\|(?:\s*---\s*\|)+$/.test(line)
const cells = (line: string) => line.slice(1, -1).split('|').map(text => text.trim())

// 仅识别 PolicyParser 生成的章节和表格，正文、单元格和外部链接始终按纯文本显示。
export function policyBlocks(body: string): PolicyBlock[] {
  const blocks: PolicyBlock[] = []
  const lines = body.split(/\r?\n/)
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i].trim()
    if (!line) continue
    if (line.startsWith('## ')) {
      blocks.push({ kind: 'heading', text: line.slice(3) })
    } else if (tableRow(line) && divider(lines[i + 1])) {
      const rows: string[][] = []
      i++
      while (i + 1 < lines.length && tableRow(lines[i + 1]) && !divider(lines[i + 2])) {
        rows.push(cells(lines[++i]))
      }
      blocks.push({ kind: 'table', header: cells(line), rows })
    } else {
      blocks.push({ kind: 'paragraph', text: line })
    }
  }
  return blocks
}
