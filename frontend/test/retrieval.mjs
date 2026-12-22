import assert from 'node:assert/strict'
import { resolve } from 'node:path'
import { chromium } from 'playwright-core'
import { createServer } from 'vite'
import { isolated } from '../../verification/v1.1/environment.mjs'
import { clients } from '../../verification/v1.1/session.mjs'
import { document } from '../../verification/v1.1/samples.mjs'

async function verify(env){
  const {user,admin,api,docs,wait,upload,publish}=await clients(env)
  const job=await upload(document)
  await wait(job)
  const [doc]=await api(docs,admin)
  await publish(doc.id,job)
  await api('/sessions',user,{},201)
  env.proxy.control.first='以下为测试引用'
  env.proxy.control.last=' [3] [1] [3] [99]。'
  env.proxy.resume()
  const server=await createServer({root:resolve(import.meta.dirname,'..'),
    server:{host:'127.0.0.1',port:0,proxy:{'/api':env.gateway}}})
  let browser
  try {
    await server.listen()
    browser=await chromium.launch({channel:'chrome'})
    const page=await browser.newPage()
    await page.goto(server.resolvedUrls.local[0])
    await page.evaluate(token=>sessionStorage.setItem('support-chat-token',token),user)
    await page.reload()
    await page.locator('textarea').fill('BX-07、BX-17 和 HR-03 各有什么规定？')
    await page.getByLabel('发送消息').click()
    for(let i=0;i<2;i++){
      await page.getByText('部分引用无法核实，请核对资料原文。').waitFor()
      const cards=await page.locator('.citation-item').allTextContents()
      assert.deepEqual(cards.map(text=>text.slice(0,3)),['[1]','[3]'])
      assert.ok(cards.every(text=>text.includes(job.documentVersionId)))
      if(i && process.argv.includes('--capture')){
        await page.locator('.message-citations').screenshot({
          path:resolve(import.meta.dirname,'../../docs/versions/v1.3/screenshots/citations.png')})
      }
      if(!i) await page.reload()
    }
    console.log(browser.version(),'ranked citation numbering, warning and reload PASS')
  } finally {
    await browser?.close()
    await server.close()
  }
}
if(process.argv.includes('--verify')) await isolated('fixed',verify,{suite:'ret03',retrieval:'ranked'})
