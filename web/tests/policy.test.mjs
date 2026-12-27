import { after, test } from 'node:test'
import assert from 'node:assert/strict'
import { fileURLToPath } from 'node:url'
import { createServer } from 'vite'

// 直接加载业务模块，兼容尚未内置 TypeScript 支持的 Node 版本。
const vite = await createServer({
  root: fileURLToPath(new URL('../', import.meta.url)),
  configFile: false,
  server: { middlewareMode: true, hmr: false, watch: null },
  optimizeDeps: { noDiscovery: true }
})
after(() => vite.close())
const { isWebPage, previewPolicy, confirmPolicy, webSource } = await vite.ssrLoadModule('/src/api/webPolicy.ts')
const { policyBlocks } = await vite.ssrLoadModule('/src/utils/policyPreview.ts')
const address = 'https://zzzx.ncepu.edu.cn/policy/info.htm'
const response = data => Response.json({ code: 0, data })
for (const key of ['localStorage', 'sessionStorage']) {
  Object.defineProperty(globalThis, key, { configurable: true, value: { getItem: () => null } })
}

test('支持校外 HTTP 和 HTTPS 网页，拒绝非网页协议、凭据和本地地址', () => {
  for (const url of [address, 'HTTPS://www.ncepu.edu.cn:443/news?id=1#section', 'https://example.org',
    'http://docs.example.org/guide?id=123', 'https://example.org?author=@student', 'https://例子.测试/政策', 'https://example.com/info.aspx']) {
    assert.equal(isWebPage(url), true, url)
  }
  for (const url of ['javascript:alert(1)', 'data:text/html,test', 'file:///a.html', 'https://localhost',
    'https://ncepu.edu.cn@fake.org', 'https://user@www.ncepu.edu.cn/', 'https://www.ncepu.edu.cn:444',
    'http://[::1]/', 'http://127.1/', 'http://10.0.0.1/', 'http://169.254.169.254/',
    'http://192.168.1.1/', 'https://www.ncepu.edu.cn/ https://example.org/']) {
    assert.equal(isWebPage(url), false, url)
  }
})

test('确认导入只发送预览凭证、元数据和管理员选择', async t => {
  const preview = { token: 'preview-1', url: address, body: '第一条 示例。' }
  const confirm = { token: preview.token, title: '制度', version: '2026 修订版', publisher: '学生处', replace: true, allowDuplicate: false }
  const requests = []
  t.mock.method(globalThis, 'fetch', async (path, options) => {
    requests.push([path, options.method, JSON.parse(options.body)])
    return response(path.endsWith('/preview') ? preview : { docId: 'web-123', status: 'SUCCESS' })
  })
  assert.deepEqual(await previewPolicy(address), preview)
  assert.equal((await confirmPolicy(confirm)).docId, 'web-123')
  assert.deepEqual(requests, [
    ['/api/admin/documents/web/preview', 'POST', { url: address }],
    ['/api/admin/documents/web/confirm', 'POST', confirm]
  ])
})

test('网页来源按文档 ID 查询，异常地址和缺失正文不允许继续', async t => {
  t.mock.method(globalThis, 'fetch', async path => {
    if (path === '/api/documents/web-123/web-source') return response({ url: address })
    if (path.endsWith('/preview')) return response({ url: address, token: '1', body: '' })
    return response({ url: 'javascript:alert(1)' })
  })
  assert.equal(await webSource('web-123'), address)
  await assert.rejects(webSource('web-error'), /网页来源不可用/)
  await assert.rejects(previewPolicy(address), /无法预览/)
})

test('失败状态和版本冲突均不能按入库成功处理', async t => {
  const fetch = t.mock.method(globalThis, 'fetch', async () => response({ docId: 'web-1', status: 'FAILED' }))
  await assert.rejects(confirmPolicy({}), /入库状态未确认/)
  fetch.mock.mockImplementation(async () => Response.json({ code: 1006, message: '版本已变化' }, { status: 409 }))
  await assert.rejects(confirmPolicy({}), /版本已变化/)
})

test('按解析器输出识别章节与相邻表格，保留空单元格与字面文本', () => {
  const body = '## 第一章 总则\n\n第一条 <b>应当</b>按时注册。\n\n|事项|时间|\n|---|---|\n|注册||\n|要求|\n|---|\n|携带证件|\n\n|非表格|'
  assert.deepEqual(policyBlocks(body), [
    { kind: 'heading', text: '第一章 总则' },
    { kind: 'paragraph', text: '第一条 <b>应当</b>按时注册。' },
    { kind: 'table', header: ['事项', '时间'], rows: [['注册', '']] },
    { kind: 'table', header: ['要求'], rows: [['携带证件']] },
    { kind: 'paragraph', text: '|非表格|' }
  ])
})
