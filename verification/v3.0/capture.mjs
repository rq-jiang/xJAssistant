import {createRequire} from 'node:module'
import {resolve} from 'node:path'
import {pathToFileURL} from 'node:url'

export async function capture(gateway,user,id){
  const root=resolve(import.meta.dirname,'../../frontend')
  const require=createRequire(resolve(root,'package.json'))
  const {chromium}=require('playwright-core')
  const {createServer}=await import(pathToFileURL(require.resolve('vite')))
  const server=await createServer({root,server:{host:'127.0.0.1',port:0,proxy:{'/api':gateway}}})
  let browser
  try{
    await server.listen()
    browser=await chromium.launch({channel:'chrome'})
    const page=await browser.newPage({viewport:{width:1000,height:700}})
    await page.goto(server.resolvedUrls.local[0])
    await page.evaluate(([token,session])=>{
      sessionStorage.setItem('support-chat-token',token)
      sessionStorage.setItem('support-chat-active-session-id',session)
    },[user,id])
    await page.reload()
    await page.getByText(/双肩包可申请退货 2 件/).waitFor()
    await page.getByRole('button',{name:'模拟售后',exact:true}).waitFor()
    await page.locator('.message-list').screenshot({
      path:resolve(import.meta.dirname,'../../docs/versions/v3.0/screenshots/agent.png')})
  }finally{await browser?.close();await server.close()}
}
