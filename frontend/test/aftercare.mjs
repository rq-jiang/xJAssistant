import assert from 'node:assert/strict'
import {resolve} from 'node:path'
import {chromium} from 'playwright-core'
import {createServer} from 'vite'

export async function capture(gateway,user,session){
  const server=await createServer({root:resolve(import.meta.dirname,'..'),
    server:{host:'127.0.0.1',port:0,proxy:{'/api':gateway}}})
  let browser
  try {
    await server.listen()
    browser=await chromium.launch({channel:'chrome'})
    const page=await browser.newPage({viewport:{width:1100,height:900}})
    page.setDefaultTimeout(9000)
    await page.goto(server.resolvedUrls.local[0])
    await page.evaluate(([t,s])=>{
      sessionStorage.setItem('support-chat-token',t)
      sessionStorage.setItem('support-chat-active-session-id',s)
    },[user,session])
    const click=name=>page.getByRole('button',{name,exact:true}).click()
    const dialog=page.getByRole('dialog')
    const photo=name=>dialog.screenshot({path:resolve(import.meta.dirname,'../../docs/versions/v2.1/screenshots/'+name+'.png')})
    await page.reload()
    const ask=async text=>{
      await page.locator('textarea').fill(text)
      await page.getByLabel('发送消息').click()
      await page.getByLabel('核对售后订单').waitFor()
      await page.locator('textarea:enabled').waitFor()
    }
    const card=page.getByLabel('核对售后订单')
    await ask('我要退耳机')
    await card.getByText(/没有找到/).waitFor()
    await ask('我要退衬衫')
    await card.getByLabel('输入尾号筛选').fill('1108')
    await card.getByText('您说的是这笔订单吗？').waitFor()
    await ask('我想退双肩包')
    await card.getByText(/模拟双肩包 · 尾号 1110/).waitFor()
    await card.screenshot({path:resolve(import.meta.dirname,'../../docs/versions/v2.1/screenshots/order-choice.png')})
    await click('是这笔，办理退货')
    await dialog.locator('input').waitFor()
    assert.match(await dialog.locator('option:checked').first().innerText(),/1110.*双肩包.*退货/)
    await click('关闭')
    await click('模拟售后')
    await dialog.locator('select').first().selectOption({label:'尾号 1108 · 模拟衬衫 · 同款换货'})
    await dialog.locator('select').last().selectOption('SIZE')
    await click('生成预览')
    await click('取消并修改')
    await dialog.locator('input').fill('2')
    await click('生成预览')
    await dialog.getByText('请核对申请').waitFor()
    await photo('preview')
    await click('确认提交申请')
    const receipt=dialog.locator('article').filter({hasText:'尾号 1108'})
    await receipt.getByText('已受理，等待审核').waitFor()
    assert.match(await receipt.innerText(),/同款换货 × 2[\s\S]*申请号 [*]{4}\d{4}/)
    await receipt.screenshot({path:resolve(import.meta.dirname,'../../docs/versions/v2.1/screenshots/receipt.png')})
    await page.reload()
    await click('模拟售后')
    await receipt.getByRole('button').click()
    await receipt.getByText('已受理，等待审核').waitFor()
    console.log(browser.version(),'edit, explicit confirmation and masked receipt PASS')
  }finally{
    await browser?.close()
    await server.close()
  }
}
