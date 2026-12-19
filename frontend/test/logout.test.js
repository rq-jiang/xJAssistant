import assert from 'node:assert/strict'
import { test } from 'node:test'
import { chromium } from 'playwright-core'
import { createServer } from 'vite'

test('退出和 401 隔离登录、会话与知识库状态', async t => {
  const server = await createServer({ server: { host: '127.0.0.1', port: 0 } })
  t.after(() => server.close())
  await server.listen()
  const browser = await chromium.launch({ channel: 'chrome' })
  t.after(() => browser.close())
  const page = await browser.newPage()
  page.setDefaultTimeout(5000)
  const sessions = new Map()
  await page.route('**/api/**', route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    const user = request.headers().authorization?.slice(7)
    if (path.startsWith('/api/auth/')) {
      return route.fulfill({ json: { accessToken: request.postDataJSON().username, role: 'ADMIN' } })
    }
    if (path === '/api/sessions') {
      if (request.method() === 'POST') {
        const session = { id: user, messages: [] }
        sessions.set(user, [...(sessions.get(user) || []), session])
        return route.fulfill({ json: session })
      }
      return route.fulfill({ json: sessions.get(user) || [] })
    }
    if (path.endsWith('/stream')) return route.fulfill({ status: 401 })
    if (path === '/api/admin/knowledge-bases') return route.fulfill({ json: [] })
    return route.abort()
  })

  async function login(name) {
    await page.fill('[autocomplete=username]', name)
    await page.fill('[type=password]', 'test-only')
    await page.click('.auth-submit')
  }
  async function checkSignedOut() {
    await page.waitForSelector('.auth-submit')
    assert.equal(await page.inputValue('[autocomplete=username]'), '')
    assert.equal(await page.inputValue('[type=password]'), '')
    assert.equal(await page.innerText('.auth-submit'), '登录')
  }

  await page.goto(server.resolvedUrls.local[0])
  await page.click('.auth-toggle')
  await login('first')
  await page.fill('.composer textarea', '未发送草稿')
  await page.getByText('退出登录').click()
  await checkSignedOut()
  await login('first')
  await page.waitForSelector('.history-entry.active')
  assert.equal(sessions.get('first').length, 1)
  await page.fill('.composer textarea', '另一个草稿')
  await page.getByText('退出登录').click()
  await checkSignedOut()
  await login('second')
  assert.equal(await page.inputValue('.composer textarea'), '')
  await page.fill('.composer textarea', '过期请求')
  await page.press('.composer textarea', 'Enter')
  await checkSignedOut()
  assert.match(await page.innerText('[role=alert]'), /会话已过期/)
  await login('first')
  assert.equal(await page.inputValue('.composer textarea'), '')
  // Hold the first admin response across logout. It must not end the new session.
  let release
  const pending = new Promise(resolve => { release = resolve })
  await page.route('**/api/admin/knowledge-bases', route => pending.then(
    () => route.fulfill({ status: 401 })
  ), { times: 1 })
  const started = page.waitForRequest('**/api/admin/knowledge-bases')
  await page.getByText('知识库管理').click()
  const oldRequest = await started
  await page.click('.knowledge-heading button')
  await page.fill('.knowledge-create input', '仅上个管理员可见')
  await page.click('.logout-button')
  await checkSignedOut()
  await login('second')
  await page.waitForSelector('.knowledge-page')
  release()
  assert.equal(await oldRequest.response(), null)
  assert.equal(await page.locator('.knowledge-create').count(), 0)
  await page.click('.knowledge-heading button')
  assert.equal(await page.inputValue('.knowledge-create input'), '')
})
