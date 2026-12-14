import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

const read = path => readFileSync(new URL(path, import.meta.url), 'utf8')
const entries = JSON.parse(read('../src/excerpts.json'))
const sections = read('../../学生手册.md').split(/^## /m)

test('每组常见问题覆盖四个分类，问题不重复', () => {
  assert.ok(entries.length > 0)
  assert.equal(new Set(entries.map(item => item.question)).size, entries.length)
  for (let i = 0; i < entries.length; i += 4) {
    assert.deepEqual(entries.slice(i, i + 4).map(item => item.topic).sort(), [0, 1, 2, 3])
  }
})

for (const { question, source, clause, quote } of entries) {
  test(question, () => {
    const section = sections.find(part => part.split(/\r?\n/, 1)[0] === source || part.split(/\r?\n/).includes('### ' + source))
    assert.ok(section, '手册中未找到 ' + source)
    assert.ok(quote.trim() && section.includes(quote), '摘录与原文不一致')
    const before = section.slice(0, section.indexOf(quote))
    const article = clause.match(/^第.+?条/)?.[0]
    const item = clause.match(/第 (\d+) 项/)?.[1]
    if (article) assert.equal([...before.matchAll(/\*\*(第[^*\n]+?条)/g)].at(-1)?.[1], article)
    if (item) assert.ok(before.endsWith(item + '. '), '请核对条目序号')
    assert.ok(article || item, '缺少条款定位')
  })
}
