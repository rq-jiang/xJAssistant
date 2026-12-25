import assert from 'node:assert/strict'
import {resolve} from 'node:path'
import {chromium} from 'playwright-core'
import {createServer} from 'vite'

export async function verify(gateway,user,session,demo,other) {
  const server = await createServer({root:resolve(import.meta.dirname,'..'),
    server:{host:'127.0.0.1',port:0,proxy:{'/api':gateway}}})
  let browser
  try {
    await server.listen()
    browser = await chromium.launch({channel:'chrome'})
    const page = await browser.newPage({viewport:{width:1440,height:900}})
    page.setDefaultTimeout(6500)
    const failures = [], calls = []
    page.on('pageerror',e=>failures.push(e.message))
    page.on('request',r=>calls.push(new URL(r.url()).pathname.split('/').at(-1)))
    const count = op => calls.filter(c=>c===op).length
    const button = name => page.getByRole('button',{name,exact:true})
    const click = name => button(name).click()
    const dialog = page.getByRole('dialog')
    const card = page.getByLabel('核对售后订单')
    const send = async text => {
      await page.locator('textarea').fill(text)
      await click('发送消息')
    }
    const ready = () => button('发送消息').waitFor()
    const ask = async text => { await send(text); await ready() }
    const photo = (locator,name) => locator.screenshot({path:resolve(import.meta.dirname,
      '../../docs/versions/v2.3/screenshots/'+name+'.png')})
    const layout = async control => {
      await control.click({trial:true})
      assert.ok(await page.evaluate(()=>[document.documentElement,...document.querySelectorAll('dialog[open]')]
        .every(el=>el.scrollWidth<=el.clientWidth)))
    }
    const size = (width,height) => page.setViewportSize({width,height})
    await page.goto(server.resolvedUrls.local[0])
    await page.evaluate(([token,id])=>{
      sessionStorage.setItem('support-chat-token',token)
      sessionStorage.setItem('support-chat-active-session-id',id)
    },[user,session])
    await page.reload()
    await button('模拟售后').waitFor()
    console.log('Chrome',browser.version())
    // Controlled SSE chunks keep the reading test independent of model speed.
    await page.evaluate(id=>{
      const original = window.fetch
      window.fetch = async (...args) => {
        if (!String(args[0]).endsWith('/messages/stream')) return original(...args)
        window.fetch = original
        let stream
        const body = new ReadableStream({start(c){stream=c}})
        const text = '模拟长回答 [1]\n'.repeat(90)
        window.chunk = done => {
          const reply = {id:'answer',role:'assistant',content:text+'结束'}
          const payload = done ? {id,messages:[reply]} : {content:text}
          stream.enqueue(new TextEncoder().encode('event: '+(done?'done':'delta')+'\ndata: '+JSON.stringify(payload)+'\n\n'))
          if(done) stream.close()
        }
        return new Response(body,{headers:{'Content-Type':'text/event-stream'}})
      }
    },session)
    await send('阅读测试')
    await page.getByText('正在等待回答',{exact:true}).waitFor()
    await page.evaluate(()=>window.chunk(false))
    await page.getByText('正在生成',{exact:true}).waitFor()
    assert.equal(await button('复制正文').count(),0)
    const bottom = () => page.waitForFunction(()=>{
      const el=document.querySelector('.conversation')
      return el.scrollHeight>el.clientHeight && el.scrollHeight-el.scrollTop-el.clientHeight<=1
    })
    await bottom()
    const view = page.locator('.conversation')
    await view.evaluate(el=>el.scrollTop=80)
    await button('回到最新 ↓').waitFor()
    await page.evaluate(()=>window.chunk(true))
    await ready()
    assert.equal(await view.evaluate(el=>el.scrollTop),80)
    await size(1024,768)
    await layout(button('回到最新 ↓'))
    await click('回到最新 ↓')
    await bottom()
    await size(1440,900)
    await page.evaluate(()=>Object.defineProperty(navigator,'clipboard',{configurable:true,
      value:{writeText:async value=>{window.copied=value}}}))
    await click('复制正文')
    assert.equal(await page.evaluate(()=>window.copied),await page.locator('.message-body').innerText())
    await page.evaluate(()=>navigator.clipboard.writeText=async()=>{throw new Error('denied')})
    await click('复制正文')
    await page.getByText('请选中正文手动复制').waitFor()
    // Make the older navigation resolve after the second selection.
    const pending = Promise.withResolvers(), resume = Promise.withResolvers()
    await page.route('**/sessions/'+session,async route=>{
      pending.resolve()
      await resume.promise
      await route.fulfill({json:{id:session,messages:[{role:'assistant',id:'stale',content:'过期响应'}]}})
    },{times:1})
    await page.locator('.history-entry.active').click()
    await pending.promise
    await page.locator('.history-entry:not(.active)').click()
    await page.waitForFunction(id=>sessionStorage.getItem('support-chat-active-session-id')===id,other)
    const late = page.waitForResponse(r=>r.url().endsWith('/sessions/'+session))
    resume.resolve()
    await (await late).finished()
    await page.waitForFunction(()=>document.querySelector('textarea')!==null)
    assert.equal(await page.getByText('过期响应').count(),0)
    assert.equal(await page.evaluate(()=>sessionStorage.getItem('support-chat-active-session-id')),other)
    await page.getByText('请选中正文手动复制').waitFor({state:'hidden'})
    console.log('U1 U2 long stream, copy allowed/denied PASS')
    await ask('尾号1111的物流到哪了？')
    const logistics = page.locator('.order-text').last()
    assert.match(await logistics.innerText(),/运输中/)
    assert.doesNotMatch(await logistics.innerText(),/551111/)
    assert.equal(await card.count(),0)
    demo.orderDemo.fault=true
    await ask('尾号1111的物流到哪了？')
    assert.doesNotMatch(await page.locator('.message-body').last().innerText(),/运输中|已发货/)
    assert.equal(await card.count(),0)
    demo.orderDemo.fault=false
    console.log('U3 masked logistics and unavailable service PASS')
    await ask('我要退衬衫')
    await card.waitFor()
    for(const width of [1440,1024]){
      await size(width,width===1440?900:768)
      const filter=card.getByLabel('输入尾号筛选')
      await filter.fill('9999')
      await card.getByText(/没有找到/).waitFor()
      await filter.fill('1108')
      await layout(button('是这笔，办理退货'))
    }
    await size(1440,900)
    await ask('我想退双肩包')
    await card.getByText(/双肩包/).waitFor()
    demo.aftercare.patch(9,{available:1})
    await click('是这笔，办理退货')
    await dialog.getByText(/订单信息已变化/).waitFor()
    assert.equal(await dialog.locator('input').count(),0)
    await click('关闭')
    await ask('我想退双肩包')
    await card.getByText(/可申请 1 件/).waitFor()
    await photo(card,'order')
    await click('是这笔，办理退货')
    await dialog.locator('input').waitFor()
    assert.equal(count('preview'),0)
    console.log('U4 multiple orders and manual selection PASS')
    await dialog.locator('select').last().selectOption('SIZE')
    await click('生成预览')
    await click('取消并修改')
    await click('生成预览')
    assert.equal(count('confirm'),0)
    await size(1024,768)
    await layout(button('确认提交申请'))
    await size(1440,900)
    demo.aftercare.fault='drop'
    await button('确认提交申请').evaluate(el=>{el.click();el.click()})
    await dialog.locator('article').getByText(/待核实/).waitFor()
    demo.aftercare.fault=''
    assert.equal(count('confirm'),1)
    assert.equal(demo.aftercare.created,1)
    await click('查询进度')
    await dialog.getByText('已受理，等待审核',{exact:true}).waitFor()
    await click('关闭')
    console.log('U5 U7 U8 cancel, double click, lost receipt, original lookup PASS')
    await click('人工工单')
    await dialog.locator('select').first().selectOption('AFTERCARE')
    await dialog.locator('select').last().selectOption({index:1})
    await click('预览移交内容')
    await dialog.getByText('不附带原申请查询引用').waitFor()
    await click('同意并提交工单')
    await dialog.locator('article').getByText(/工单已受理/).waitFor()
    const request=demo.handoff.posts[0]
    assert.ok(!request.reference)
    demo.handoff.step(request.requestId,'TAKEN',2)
    const before=count('status')
    await click('刷新列表')
    await dialog.locator('fieldset:enabled').waitFor()
    assert.equal(count('status'),before)
    await size(1024,768)
    await layout(button('查询工单进度'))
    await size(1440,900)
    await click('查询工单进度')
    await dialog.getByText('模拟客服已接手',{exact:true}).waitFor()
    demo.handoff.step(request.requestId,'RESOLVED',3)
    await click('查询工单进度')
    await dialog.getByText('工单已解决',{exact:true}).waitFor()
    await dialog.getByText(/原售后状态 · 等待审核/).waitFor()
    await photo(dialog.locator('article'),'handoff')
    await click('关闭')
    assert.equal(count('confirm'),2)
    assert.equal(demo.handoff.posts.length,1)
    console.log('counts', {confirm:count('confirm'),aftercare:demo.aftercare.created,tickets:demo.handoff.posts.length})
    console.log('U6 local refresh and independent handoff PASS')
    const previous=count('stream')
    await page.route('**/messages/stream',r=>r.fulfill({contentType:'text/event-stream',
      body:'event: delta\ndata: {"content":"临时内容"}\n\n'}),{times:1})
    await ask('中断测试')
    await page.getByRole('alert').filter({hasText:/中断/}).waitFor()
    assert.equal(count('stream'),previous+1)
    assert.equal(await page.getByText('临时内容').count(),0)
    await click('模拟售后')
    await dialog.getByText('已受理，等待审核',{exact:true}).waitFor()
    await page.route('**/aftercare',r=>r.fulfill({status:403,json:{}}),{times:1})
    await click('刷新列表')
    await dialog.getByText(/当前无权/).waitFor()
    assert.equal(await dialog.locator('article').count(),0)
    await click('关闭')
    await page.route('**/handoffs',r=>r.fulfill({status:401,json:{}}),{times:1})
    await click('人工工单')
    await page.getByText(/会话已过期/).waitFor()
    assert.equal(await page.locator('.message-body').count(),0)
    assert.deepEqual(failures,[])
    console.log('U7 U8 stream recovery, 403, 401 PASS; both viewports PASS')
  } finally {
    await browser?.close()
    await server.close()
  }
}
