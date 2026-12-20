import assert from 'node:assert/strict'
import test from 'node:test'
import { chromium } from 'playwright-core'
import { createServer } from 'vite'

test('异常管理保留失败筛选、翻页、拒绝迟到详情并清理登录周期',async t=>{
  const server=await createServer({server:{host:'127.0.0.1',port:0}})
  t.after(()=>server.close())
  await server.listen()
  const browser=await chromium.launch({channel:'chrome'})
  t.after(()=>browser.close())
  const page=await browser.newPage()
  page.setDefaultTimeout(8000)
  const entered=Promise.withResolvers()
  const release=Promise.withResolvers()
  let fail=true
  let first=true
  const event=n=>({ occurrenceId:'id'+n,code:'TEST_'+n,level:'ERROR',source:'STREAM',
    occurredAt:'2026-12-21T00:00:00Z',stage:'TEST',summary:'测试记录'+n })
  await page.route('**/api/**',async route=>{
    const {pathname,searchParams:q}=new URL(route.request().url())
    const reply=json=>route.fulfill({json})
    if (pathname.endsWith('/login')) return reply({role:'ADMIN',accessToken:'synthetic'})
    if (pathname.endsWith('/alerts')) {
      if (first) {
        first=false
        return route.fulfill({status:503,json:{message:'不可用'}})
      }
      return reply({items:[{id:'a',source:'API',code:'TEST',windowCount:5,openedAt:'2026-12-21T00:00:00Z'}]})
    }
    if (pathname.endsWith('/summary')) return reply({total:2,counts:[],coverage:'PARTIAL',asOf:'2026-12-21T00:00:00Z'})
    if (pathname.endsWith('/events')) {
      if (q.get('code')==='TEST' && fail) {
        fail=false
        return route.fulfill({status:503,json:{message:'查询临时失败'}})
      }
      return reply(q.has('cursor') ? {items:[event(2)]} : {items:[event(1)],nextCursor:'cursor'})
    }
    if (pathname.endsWith('/id1')) {
      entered.resolve()
      await release.promise
      return reply(event(1))
    }
    return reply(event(2))
  })
  await page.goto(server.resolvedUrls.local[0]+'diagnostics')
  await page.fill('[autocomplete=username]','admin')
  await page.fill('[type=password]','synthetic')
  await page.click('.auth-submit')
  await page.getByText('无法刷新告警',{exact:false}).waitFor()
  await page.getByText('刷新',{exact:true}).click()
  await page.getByText('新增 1 条告警').waitFor()
  await page.getByText('刷新',{exact:true}).click()
  await page.getByText('新增 1 条告警').waitFor({state:'hidden'})
  await page.getByPlaceholder('错误码').fill('TEST')
  await page.getByText('查询',{exact:true}).click()
  await page.getByText('查询临时失败',{exact:false}).waitFor()
  await page.getByText('重试',{exact:true}).click()
  await page.getByText('加载更多').click()
  assert.equal(await page.getByPlaceholder('错误码').inputValue(),'TEST')
  await page.getByText('测试记录1').click()
  await entered.promise
  await page.getByText('测试记录2').click()
  await page.locator('.detail').getByText('id2').waitFor()
  const response=page.waitForResponse(r=>r.url().endsWith('/id1'))
  release.resolve()
  await response
  assert.equal(await page.locator('.detail').getByText('id1').count(),0)
  await page.getByText('退出登录').click()
  await page.locator('.auth-submit').waitFor()
  assert.equal(await page.locator('.detail').count(),0)
})
