import assert from 'node:assert/strict'
import { resolve } from 'node:path'
import { readFileSync, readdirSync } from 'node:fs'
import { gunzipSync } from 'node:zlib'
import { chromium } from 'playwright-core'
import { createServer } from 'vite'
import { isolated, until } from '../../verification/v1.1/environment.mjs'
import { clients } from '../../verification/v1.1/session.mjs'

async function verify(env) {
  const { gateway, sql, dir, password, proxy } = env
  const { api,admin,user,ask } = await clients(env)
  const root='/admin/diagnostics'
  const get=(suffix,token=admin,status=200) => api(root+suffix,token,undefined,status)
  const marker='SYNTHETIC_PRIVATE_82fa'
  const tenant=sql("select tenant_id from app_user where username='verifyadmin'")
  sql("update app_user set role='ADMIN',tenant_id=gen_random_uuid() where username='verifybob'")
  const other=(await api('/auth/login',null,{username:'verifybob',password})).accessToken
  await get('/events',null,401)
  await get('/events',user,403)
  await get('/events?tenantId='+tenant,admin,400)
  await get('/events?from=2025-01-01T00:00:00Z',admin,400)
  await get('/events?limit=101',admin,400)
  await get('/events?cursor=bad',admin,400)
  proxy.control.fault='/api/embed:504'
  for (let i=0;i<6;i++) {
    const session=await api('/sessions',user,{},201)
    const error=await api('/sessions/'+session.id+'/messages',user,{content:marker+'\n'+i},504)
    assert.equal(error.code,'EMBEDDING_TIMEOUT')
  }
  const query='/events?code=EMBEDDING_TIMEOUT'
  await until(async () => (await get(query)).items.length===6)
  const first=await get(query+'&limit=2')
  assert.equal(first.items.length,2)
  const row=first.items[0]
  assert.ok(row.traceId && row.userId)
  const follow='&limit=2&cursor='+encodeURIComponent(first.nextCursor)
  const second=await get(query+follow)
  assert.equal(new Set([...first.items,...second.items].map(e=>e.occurrenceId)).size,4)
  await get(query+follow,other,400)
  await get(query+follow+'&source=API',admin,400)
  const suffix='/events/'+row.occurrenceId
  await get(suffix,other,404)
  assert.equal((await get(suffix)).traceId,row.traceId)
  assert.equal((await get(query+'&userId='+row.userId+'&traceId='+row.traceId)).items.length,1)
  assert.equal((await get(query,other)).items.length,0)
  assert.equal((await get('/summary?code=EMBEDDING_TIMEOUT',other)).total,0)
  assert.equal((await get('/summary?code=EMBEDDING_TIMEOUT')).total,6)
  assert.ok(!JSON.stringify(await get(query)).includes(marker))
  console.log('isolation, cursor, filters PASS',row.traceId)
  await until(async () => (await get('/alerts')).items.some(a=>a.code==='EMBEDDING_TIMEOUT'))
  assert.equal((await get('/alerts',other)).items.length,0)
  const server=await createServer({root:resolve(import.meta.dirname,'..'),
    server:{host:'127.0.0.1',port:0,proxy:{'/api':gateway}}})
  let browser
  try {
    await server.listen()
    browser=await chromium.launch({channel:'chrome'})
    const page=await browser.newPage()
    await page.goto(server.resolvedUrls.local[0]+'diagnostics')
    await page.fill('[autocomplete=username]','verifyadmin')
    await page.fill('[type=password]',password)
    await page.click('.auth-submit')
    await page.getByText('活动告警 · 1').waitFor()
    await page.getByPlaceholder('追踪号').fill(row.traceId)
    await page.getByText('查询',{exact:true}).click()
    await page.getByText('事件 1 条',{exact:false}).waitFor()
    await page.locator('.row').click()
    await page.getByText(row.traceId,{exact:true}).waitFor()
    await page.getByPlaceholder('追踪号').fill('0'.repeat(32))
    await page.getByText('查询',{exact:true}).click()
    await page.getByText('此条件下没有事件记录').waitFor()
    await page.setViewportSize({width:390,height:844})
    await page.getByText('退出登录').click()
    await page.locator('.auth-submit').waitFor()
    assert.equal(await page.locator('.detail,.diagnostics').count(),0)
    console.log('chrome PASS',browser.version())
  } finally {
    await browser?.close()
    await server.close()
  }
  for (const service of ['backend','gateway']) {
    const folder=resolve(dir,'data/diagnostics',service)
    const files=readdirSync(folder)
    if (service==='backend') assert.ok(files.some(f=>f.endsWith('.gz')))
    const logs=files.flatMap(f=>{
      const data=readFileSync(resolve(folder,f))
      return (f.endsWith('.gz')?gunzipSync(data):data).toString().trim().split('\n').filter(Boolean).map(JSON.parse)
    })
    assert.ok(logs.length)
    for (const value of [user,admin,password,marker]) {
      assert.ok(!JSON.stringify(logs).includes(value))
      assert.ok(!readFileSync(resolve(dir,(service==='backend'?'app':'gateway')+'.log'),'utf8').includes(value))
    }
    console.log('log PASS',service,files.length,logs.length)
  }
}
if (process.argv[2]==='05') await isolated('fixed',verify,{suite:'rel05'})
