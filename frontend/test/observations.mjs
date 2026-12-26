import assert from 'node:assert/strict'
import {resolve} from 'node:path'
import {chromium} from 'playwright-core'
import {createServer} from 'vite'

export async function capture(gateway,admin,expected) {
  const server=await createServer({root:resolve(import.meta.dirname,'..'),
    server:{host:'127.0.0.1',port:0,proxy:{'/api':gateway}}})
  let browser
  try {
    await server.listen()
    browser=await chromium.launch({channel:'chrome'})
    const page=await browser.newPage({viewport:{width:1320,height:960}})
    const errors=[]
    page.on('pageerror',e=>errors.push(e.message))
    page.setDefaultTimeout(7000)
    await page.route('https://**/*',r=>r.abort())
    await page.goto(server.resolvedUrls.local[0]+'diagnostics')
    await page.evaluate(token=>{
      sessionStorage.setItem('support-chat-token',token)
      sessionStorage.setItem('support-chat-role','ADMIN')
    },admin)
    await page.reload()
    const click=name=>page.getByRole('button',{name,exact:true}).click()
    const panel=page.locator('.observations')
    const photo=async (locator,name)=>locator.screenshot({path:resolve(import.meta.dirname,
      '../../docs/versions/v2.4/screenshots/'+name+'.png')})
    await page.getByPlaceholder('错误码').fill('TEST')
    await click('AI 问答')
    await panel.locator('.totals').waitFor()
    const {summary:s,items}=expected
    const totals=await panel.locator('.totals strong').allTextContents()
    assert.deepEqual(totals.slice(0,4),[String(s.requests),s.averageMs+' ms',String(s.exactHits+s.similarHits),String(s.calls)])
    for(const [i,u] of [s.input,s.output].entries()){
      assert.equal(totals[i+4],'已知 '+u.known+'（缺 '+u.missing+' 次）')
    }
    assert.equal(await panel.locator('details').count(),20)
    await panel.locator('summary').first().click()
    await photo(panel.locator('details').first(),'stages')
    await panel.locator('summary').first().click()
    await panel.locator('.more').click()
    assert.equal(await panel.locator('details').count(),s.requests)
    const fallback=items.findIndex(r=>r.attempts.length===2)
    assert.ok(fallback>=20)
    const row=panel.locator('details').nth(fallback)
    await row.locator('summary').click()
    const text=await row.innerText()
    for(const part of ['主模型 · 超时','备用模型 · 成功','输入 未知','输入 720','输出 80',items[fallback].observationId])
      assert.ok(text.includes(part),part)
    await photo(row,'fallback')
    assert.ok(await panel.evaluate(el=>el.scrollWidth<=el.clientWidth))
    const inject=async(status,json,message)=>{
      await page.route('**/diagnostics/rag',r=>r.fulfill({status,json}),{times:1})
      await click('刷新')
      await panel.getByText(message).waitFor()
      assert.equal(await panel.locator('details').count(),0)
    }
    await inject(503,{},/暂时无法读取/)
    await inject(404,{},/未启用/)
    await inject(200,{items:[],summary:{requests:0,averageMs:null,exactHits:0,similarHits:0,calls:0,
      input:{known:null,missing:0},output:{known:null,missing:0}}},/暂无记录/)
    await click('刷新')
    await panel.locator('summary').first().waitFor()
    await inject(403,{},/没有查看权限/)
    await click('服务异常')
    assert.equal(await page.getByPlaceholder('错误码').inputValue(),'TEST')
    await page.getByText(/活动告警/).waitFor()
    assert.deepEqual(errors,[])
    console.log('T10 Chrome',browser.version(),'snapshot totals, pagination, attempts, empty, 503/404/403, filters PASS')
  } finally {
    await browser?.close()
    await server.close()
  }
}
