import assert from 'node:assert/strict'
import {resolve} from 'node:path'
import {chromium} from 'playwright-core'
import {createServer} from 'vite'

export async function capture(gateway,user,session,tickets){
  const server=await createServer({root:resolve(import.meta.dirname,'..'),
    server:{host:'127.0.0.1',port:0,proxy:{'/api':gateway}}})
  let browser
  try{
    await server.listen()
    browser=await chromium.launch({channel:'chrome'})
    const page=await browser.newPage({viewport:{width:1100,height:900}})
    page.setDefaultTimeout(9000)
    await page.goto(server.resolvedUrls.local[0])
    await page.evaluate(([t,s])=>{
      sessionStorage.setItem('support-chat-token',t)
      sessionStorage.setItem('support-chat-active-session-id',s)
    },[user,session])
    const dialog=page.getByRole('dialog',{name:'模拟人工客服'})
    const click=name=>page.getByRole('button',{name,exact:true}).click()
    const photo=name=>dialog.screenshot({path:resolve(import.meta.dirname,'../../docs/versions/v2.2/screenshots/'+name+'.png')})
    await page.reload()
    const before=tickets.posts.length
    await page.locator('textarea').fill('帮我找人工')
    await click('发送消息')
    await click('核对人工交接内容')
    await click('预览移交内容')
    await dialog.getByText('核对移交清单').waitFor()
    await photo('consent')
    await click('取消或修改')
    await click('预览移交内容')
    assert.equal(tickets.posts.length,before)
    await click('同意并提交工单')
    const card=dialog.locator('article')
    await card.getByText('工单已受理，等待人工接手').waitFor()
    assert.equal(tickets.posts.length,before+1)
    const original=tickets.posts.at(-1)
    assert.equal(original.category,'GENERAL')
    assert.ok(!original.reference)
    tickets.step(original.requestId,'TAKEN',2)
    await click('查询工单进度')
    await card.getByText('模拟客服已接手').waitFor()
    await photo('taken')
    await page.reload()
    await click('人工工单')
    await card.getByText('模拟客服已接手').waitFor()
    tickets.step(original.requestId,'RESOLVED',3)
    await click('查询工单进度')
    await card.getByText('工单已解决').waitFor()
    assert.equal(tickets.posts.length,before+1)
    console.log(browser.version(),'Chrome consent, cancel, submit, takeover, reload and resolution PASS')
  }finally{
    await browser?.close()
    await server.close()
  }
}
