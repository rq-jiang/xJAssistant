import assert from 'node:assert/strict'
import { resolve } from 'node:path'
import { chromium } from 'playwright-core'
import { createServer } from 'vite'
import { isolated } from '../../verification/v1.1/environment.mjs'
import { clients } from '../../verification/v1.1/session.mjs'

async function verify(env) {
  const {api,admin,user,docs,upload,wait,publish,ask}=await clients(env,'',{publishToTenant:false})
  const server=await createServer({root:resolve(import.meta.dirname,'..'),
    server:{host:'127.0.0.1',port:0,proxy:{'/api':env.gateway}}})
  let browser
  try {
    await server.listen()
    browser=await chromium.launch({channel:'chrome'})
    const page=await browser.newPage({viewport:{width:1250,height:980}})
    const base=server.resolvedUrls.local[0]
    const login=async (tab,name)=>{
      await tab.fill('[autocomplete=username]',name)
      await tab.fill('[type=password]',env.password)
      await tab.click('.auth-submit')
    }
    await page.goto(base+'access',{waitUntil:'domcontentloaded'})
    await login(page,'verifyadmin')
    const button=name=>page.getByRole('button',{name,exact:true})
    const save=async (name,revision)=>{
      await button(name).click()
      await page.locator('.audit article').first().getByText('版本 '+revision+' ·').waitFor()
    }
    await page.getByText('保存后的范围 · 无人可读').waitFor()
    await page.getByPlaceholder('输入名称').fill('财务部')
    await save('新建',3)
    await page.getByLabel('verifyalice').check()
    await save('保存成员',4)
    await page.locator('.choices').last().getByRole('checkbox').check()
    await save('保存阅读权限',5)
    if (process.argv.includes('--capture')) await page.screenshot({path:resolve(import.meta.dirname,
      '../../docs/versions/v1.2/screenshots/access.png')})
    const job=await upload('# 财务部\n\nFINANCE_DEMO')
    await wait(job)
    const [doc]=await api(docs,admin)
    await publish(doc.id,job)
    env.proxy.resume()
    const session=await ask('差旅报销需要什么材料？')
    assert.ok(JSON.stringify(session).includes('FINANCE_DEMO'))
    const reader=await browser.newPage()
    await reader.goto(base,{waitUntil:"domcontentloaded"})
    await login(reader,'verifyalice')
    await reader.locator('.history-entry').filter({hasText:'差旅报销'}).first().click()
    await reader.locator('.citation-item').waitFor()
    await page.setViewportSize({width:390,height:844})
    assert.ok(await page.evaluate(()=>document.querySelector('.access-scroll').scrollWidth<=innerWidth))
    await page.getByLabel('verifyalice').uncheck()
    await save('保存成员',6)
    await reader.reload({waitUntil:"domcontentloaded"})
    await reader.getByText('内容因资料权限已隐藏').first().waitFor()
    assert.ok(!/FINANCE_DEMO|差旅报销/.test(await reader.locator('body').innerText()))
    assert.equal(await reader.locator('.citation-item').count(),0)
    assert.ok(!JSON.stringify(await api('/sessions/'+session.id,user)).includes('FINANCE_DEMO'))
    await api('/admin/access/subjects',admin,{type:'ROLE',name:'审核',revision:6})
    await page.getByLabel('verifyalice').check()
    await button('保存成员').click()
    await page.getByRole('alert').waitFor()
    assert.match(await page.getByRole('alert').innerText(),/授权已更新/)
    await button('刷新配置').click()
    await page.getByText('当前授权版本 · 7').waitFor()
    assert.equal(await page.getByLabel('verifyalice').isChecked(),false)
    await button('退出登录').click()
    await page.locator('.auth-submit').waitFor()
    assert.equal(await page.locator('.access-panel').count(),0)
    console.log('Chrome',browser.version(),'grant, mobile revoke, history reload, logout PASS')
  } finally { await browser?.close(); await server.close() }
}
if (process.argv.includes('--verify')) await isolated('fixed',verify,{suite:'acl03'})
