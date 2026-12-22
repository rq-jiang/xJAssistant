import assert from 'node:assert/strict'
import {resolve} from 'node:path'
import {chromium} from 'playwright-core'
import {createServer} from 'vite'

export async function capture(gateway,user){
  const server=await createServer({root:resolve(import.meta.dirname,'..'),
    server:{host:'127.0.0.1',port:0,proxy:{'/api':gateway}}})
  let browser
  try {
    await server.listen()
    browser=await chromium.launch({channel:'chrome'})
    const page=await browser.newPage()
    await page.goto(server.resolvedUrls.local[0])
    await page.evaluate(t=>sessionStorage.setItem('support-chat-token',t),user)
    await page.reload()
    async function send(question,expected){
      await page.locator('textarea').fill(question)
      await page.getByLabel('发送消息').click()
      await page.locator('.message-row.assistant').last().filter({hasText:expected}).waitFor()
      await page.locator('textarea:enabled').waitFor()
    }
    await send('我的订单发货了吗？','请用尾号')
    await send('尾号1111的物流到哪了？','包裹 2')
    await page.reload()
    const list=page.locator('.message-list')
    await list.getByText(/包裹 2/).last().waitFor()
    const text=await list.innerText()
    assert.match(text,/已签收/)
    assert.doesNotMatch(text,/551111|552222|553333/)
    await list.screenshot({path:resolve(import.meta.dirname,'../../docs/versions/v2.0/screenshots/orders.png')})
    console.log(browser.version(),'order clarification and masked history PASS')
  }finally{
    await browser?.close()
    await server.close()
  }
}
