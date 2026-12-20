import assert from 'node:assert/strict'
import { resolve } from 'node:path'
import { setTimeout as delay } from 'node:timers/promises'
import { chromium } from 'playwright-core'
import { createServer } from 'vite'
import { isolated, until } from '../../verification/v1.1/environment.mjs'
import { prepare } from '../../verification/v1.1/session.mjs'

const question = '差旅报销需要提交哪些材料？'
const scenarios = {
  '01-B': 'expired',
  '01-C': 'truncate',
  '01-D': 'pause',
  '01-E': 'drop',
  'chat504': '/api/chat:504',
  'embed504': '/api/embed:504'
}

async function login(gateway, password) {
  const res = await fetch(gateway + '/api/auth/login', {
    method:'POST', headers:{ 'Content-Type':'application/json' },
    body:JSON.stringify({ username:'verifyalice', password })
  })
  assert.equal(res.status,200)
  return res.json()
}

async function run(env, caseId) {
  const { gateway, password, proxy } = env
  const { user, path, read, rows } = await prepare(env)
  const fault = scenarios[caseId]
  const server = await createServer({ root:resolve(import.meta.dirname,'..'),
    server:{ host:'127.0.0.1', port:0, proxy:{ '/api':gateway } } })
  let browser
  try {
    assert.equal(server.config.server.proxy['/api'],gateway)
    await server.listen()
    browser = await chromium.launch({ channel:'chrome' })
    const page = await browser.newPage()
    page.setDefaultTimeout(90000)
    const origin = server.resolvedUrls.local[0]
    const detail = origin + 'api' + path
    const stream = detail + '/messages/stream'
    const input = page.locator('textarea')
    const ready = () => page.getByLabel('发送消息').waitFor()
    const reload = async () => {
      const response = page.waitForResponse(r => r.url() === detail)
      await page.reload()
      assert.equal((await response).status(),200)
      await ready()
    }
    await page.goto(origin)
    let token = user
    let expiry
    if (fault === 'expired') {
      const auth = await login(await env.shortGateway(), password)
      assert.equal(auth.expiresIn,10)
      token = auth.accessToken
      expiry = JSON.parse(Buffer.from(token.split('.')[1],'base64url')).exp
      assert.ok(Number.isFinite(expiry))
    }
    await page.evaluate(t => {
      sessionStorage.setItem('support-chat-token',t)
      sessionStorage.setItem('support-chat-role','USER')
    },token)
    await reload()
    const send = async text => {
      await input.fill(text)
      await page.getByLabel('发送消息').click()
    }
    const { control, calls } = proxy
    if (fault === 'truncate') {
      control.fault = 'complete'
      await send('出差报销要交什么？')
      await ready()
      assert.equal(rows().length,2)
    }
    const prior = rows()
    const start = { ...calls }
    const traffic = { posts:0, gets:0 }
    page.on('request', req => {
      if (req.url() === stream && req.method() === 'POST') traffic.posts++
      if (req.url() === detail && req.method() === 'GET') traffic.gets++
    })
    control.fault = fault
    if (expiry) await delay(Math.max(0,(expiry + 62)*1000 - Date.now()))
    // Vue cancels its reader on SSE error. Capture a separate UTF-8 copy before
    // Chrome discards the body. The original stream still reaches Vue immediately.
    if (fault === 'truncate' || fault.endsWith(':504')) await page.evaluate(() => {
      const original = window.fetch
      window.fetch = async (...args) => {
        const response = await original(...args)
        if (response.url.endsWith('/messages/stream')) window.errorStream = response.clone().text()
        return response
      }
    })
    // Only 01-E buffers the upstream response. Never clone the cancel case.
    if (fault === 'drop') await page.route(stream,async route => {
      const upstream = await route.fetch()
      const body = (await upstream.body()).toString('utf8')
      const frames = body.split(/\r?\n\r?\n/)
      const done = frames.filter(f => f.startsWith('event:done'))
      assert.equal(done.length,1)
      assert.ok(frames.some(f => f.startsWith('event:delta')))
      const saved = JSON.parse(done[0].split('data:')[1])
      assert.deepEqual(saved,await read())
      assert.equal(rows()[1].id,saved.messages[1].id)
      await route.fulfill({ response:upstream, body:body.replace(done[0],'') })
    })
    const response = page.waitForResponse(r => r.url() === stream)
    await send(question)
    const res = await response
    const trace = res.headers()['x-trace-id']
    assert.match(trace,/^[a-f0-9]{32}$/)
    const report = { caseId, trace, status:res.status(), chrome:browser.version() }
    if (expiry) {
      assert.equal(res.status(),401)
      await page.locator('.auth-submit').waitFor()
      for (const field of ['[autocomplete=username]','[type=password]']) assert.equal(await page.inputValue(field),'')
      assert.match(await page.innerText('[role=alert]'),/会话已过期，请重新登录/)
      assert.ok((await page.innerText('[role=alert]')).includes(trace))
      // A02 and C01 explicitly allow the active ID as a candidate for the next login.
      assert.deepEqual(await page.evaluate(() => Object.keys(sessionStorage)
        .filter(k => k.startsWith('support-chat-') && k !== 'support-chat-active-session-id')),[])
      assert.equal(await page.locator('.message-body,textarea').count(),0)
      const fresh = await login(gateway,password)
      const check = await fetch(gateway + '/api' + path,{ headers:{ Authorization:'Bearer ' + fresh.accessToken } })
      assert.equal(check.status,200)
      assert.deepEqual((await check.json()).messages,[])
      assert.deepEqual(rows(),[])
    } else {
      assert.equal(res.status(),200)
      if (fault === 'pause') {
        await page.locator('.message-body').nth(1).filter({ hasText:'需要发票' }).waitFor()
        const aborted = page.waitForEvent('requestfailed',r => r.url() === stream)
        await page.getByLabel('停止生成').click()
        await aborted
        await until(() => rows()[0]?.failureCode === 'CHAT_CANCELLED')
      }
      await ready()
      const alert = await page.innerText('[role=alert]')
      assert.ok(alert.includes(trace))
      const saved = await read()
      const db = rows()
      assert.deepEqual(db,saved.messages.map(({createdAt,...m}) => m))
      assert.deepEqual(db.slice(0,prior.length),prior)
      if (fault === 'drop') {
        assert.match(alert,/流式响应意外中断/)
        assert.equal(traffic.gets,1)
        assert.equal(db.length,2)
        assert.ok(db[1].citations.length)
        assert.deepEqual(await page.locator('.message-body').allTextContents(),db.map(m => m.content))
        assert.deepEqual(await page.locator('.citation-item small').allTextContents(),db[1].citations.map(c => c.excerpt))
      } else {
        const code = { pause:'CHAT_CANCELLED', truncate:'GENERATION_INVALID_RESPONSE',
          '/api/chat:504':'GENERATION_TIMEOUT', '/api/embed:504':'EMBEDDING_TIMEOUT' }[fault]
        report.code = code
        assert.equal(db.length,prior.length + 1)
        assert.equal(db.at(-1).content,question)
        assert.equal(db.at(-1).role,'user')
        assert.equal(db.at(-1).failureCode,code)
        if (fault !== 'pause') {
          const body = await page.evaluate(() => window.errorStream)
          const error = JSON.parse(body.match(/event:error\s+data:(.*)/)[1])
          assert.equal(error.code,code)
          assert.equal(error.traceId,trace)
          assert.equal(body.includes('event:delta'),fault === 'truncate')
          assert.ok(!body.includes('event:done'))
        }
        if (fault === 'pause') await reload()
        const marker = page.locator('.answer-failure')
        assert.ok((await marker.innerText()).includes(fault === 'pause' ? '回答已中止' : '回答失败'))
        await marker.getByText('重新编辑').click()
        assert.equal(await input.inputValue(),question)
        assert.deepEqual(rows(),db)
      }
    }
    assert.equal(traffic.posts,1)
    const events = () => env.sql("select code||':'||level from diagnostic_event where trace_id='"+trace+"' order by occurred_at")
    if (report.code) {
      const expected=report.code+':'+(fault==='pause'?'INFO':'ERROR')
      await until(() => events()!=='')
      assert.equal(events(),expected)
      report.event=expected
    } else {
      assert.equal(events(),'')
    }
    const inference = { embed:calls.embed-start.embed, chat:calls.chat-start.chat }
    assert.equal(inference.embed,expiry ? 0 : 1)
    assert.equal(inference.chat,expiry || fault === '/api/embed:504' ? 0 : 1)
    const added = rows().length-prior.length
    const counts = { ...traffic }
    if (fault === 'truncate') {
      control.fault = 'complete'
      const follow = '差旅报销需要发票吗？'
      await send(follow)
      await ready()
      const messages = control.requests.at(-1)
      assert.deepEqual(messages.slice(1,-1),prior.map(({role,content}) => ({role,content})))
      assert.ok(messages.at(-1).content.includes(follow))
      assert.ok(!JSON.stringify(messages).includes(question))
      assert.equal(rows().length,5)
      report.history = 'PASS'
    }
    console.log({ ...report,...counts,...inference,added,result:'PASS' })
  } finally {
    proxy.resume()
    await browser?.close()
    await server.close()
  }
}

if (process.argv[2]) {
  const cases = process.argv[2] === 'all' ? Object.keys(scenarios) : process.argv.slice(2)
  for (const name of cases) {
    assert.ok(Object.hasOwn(scenarios,name))
    console.log('Starting',name)
    await isolated('fixed', env => run(env,name))
  }
}
