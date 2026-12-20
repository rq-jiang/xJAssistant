import assert from 'node:assert/strict'
import { resolve } from 'node:path'
import { chromium } from 'playwright-core'
import { createServer } from 'vite'
import { isolated } from '../../verification/v1.1/environment.mjs'
import { prepare } from '../../verification/v1.1/session.mjs'

async function normal(env) {
  const { gateway, proxy, mode } = env
  const { user, path, read, rows, doc } = await prepare(env)
  const server = await createServer({ root: resolve(import.meta.dirname,'..'),
    server: { host:'127.0.0.1', port:0, proxy:{ '/api':gateway } } })
  let browser
  try {
    assert.equal(server.config.server.proxy['/api'],gateway)
    await server.listen()
    browser = await chromium.launch({ channel:'chrome' })
    const page = await browser.newPage()
    page.setDefaultTimeout(90000)
    const origin = server.resolvedUrls.local[0]
    await page.goto(origin)
    await page.evaluate(token => sessionStorage.setItem('support-chat-token',token),user)
    const opened = () => page.waitForResponse(r => r.url() === origin + 'api' + path && r.status() === 200)
    const initial = opened()
    await page.reload()
    await initial
    const stream = origin + 'api' + path + '/messages/stream'
    // Chrome DevTools may decode SSE as Latin-1. Read a clone through
    // the browser's UTF-8 Fetch API without delaying the Vue reader.
    await page.evaluate(() => {
      const original = window.fetch
      window.fetch = async (...args) => {
        const response = await original(...args)
        if (response.url.endsWith('/messages/stream')) window.streamBody = response.clone().text()
        return response
      }
    })
    let posts = 0
    page.on('request', r => { if (r.url() === stream && r.method() === 'POST') posts++ })
    const response = page.waitForResponse(r => r.url() === stream)
    const question = '差旅报销需要提交哪些材料？'
    const before = { ...proxy.calls }
    await page.locator('textarea').fill(question)
    await page.getByLabel('发送消息').click()
    const bodies = page.locator('.message-body')
    await bodies.first().filter({hasText:question}).waitFor()
    if (mode === 'fixed') {
      await bodies.nth(1).filter({hasText:'需要发票'}).waitFor()
      assert.equal(await bodies.nth(1).textContent(),'需要发票')
      assert.equal(rows().length,1)
      proxy.resume()
    }
    const res = await response
    assert.equal(res.status(),200)
    const trace = res.headers()['x-trace-id']
    assert.match(trace,/^[a-f0-9]{32}$/)
    await page.getByLabel('发送消息').waitFor({ timeout:450000 })
    const frames = (await page.evaluate(() => window.streamBody)).replaceAll('\r','').split('\n\n')
    const done = frames.filter(x => x.startsWith('event:done'))
    const deltas = frames.filter(x => x.startsWith('event:delta'))
    assert.equal(done.length,1)
    assert.ok(deltas.length > 0)
    const payload = frame => JSON.parse(frame.slice(frame.indexOf('data:') + 5))
    const saved = await read()
    assert.deepEqual(payload(done[0]),saved)
    assert.equal(saved.messages.length,2)
    const [asked, answer] = saved.messages
    assert.equal(asked.content,question)
    assert.equal(answer.role,'assistant')
    assert.ok(answer.content.trim())
    assert.equal(deltas.map(x => payload(x).content).join(''),answer.content)
    assert.equal(answer.citations[0].documentId,doc.id)
    assert.deepEqual(rows(),saved.messages.map(({createdAt,...m}) => m))
    const refreshed = opened()
    await page.reload()
    assert.deepEqual(await (await refreshed).json(),saved)
    await page.locator('.citation-item').first().waitFor()
    assert.deepEqual(await bodies.allTextContents(),[question,answer.content])
    assert.deepEqual(await page.locator('.citation-item small').allTextContents(),answer.citations.map(c => c.excerpt))
    assert.equal(posts,1)
    assert.equal(proxy.calls.chat - before.chat,1)
    assert.equal(proxy.calls.embed - before.embed,1)
    console.log({ caseId:'01-A', round:1, mode, chrome:browser.version(), trace, posts,
      deltas:deltas.length, done:done.length, messages:rows().length, citations:answer.citations.length,
      embed:1, chat:1, otherUser:404, result:'PASS' })
  } finally {
    proxy.resume()
    await browser?.close()
    await server.close()
  }
}

if (process.argv[2] === '01-A') {
  for (const mode of process.argv[3] ? [process.argv[3]] : ['fixed','real']) await isolated(mode,normal)
}
