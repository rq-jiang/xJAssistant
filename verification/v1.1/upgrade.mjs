import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { isolated,until } from './environment.mjs'
import { clients } from './session.mjs'

await isolated('fixed',async env=>{
  const { gateway, password, sql, run, databaseUrl, proxy, rollback }=env
  const { api,user,admin,ask,upload,wait }=await clients(env,'',{publishToTenant:false})
  const legacy=()=>api('/auth/login',null,{username:'legacytest',password})
  assert.ok((await legacy()).accessToken)
  sql(`create table verification_scope as select '${run}' as run`)
  execFileSync('mvn',['-o','-q','-Dtest=DiagnosticStoreIT','test'],{
    env:{...process.env,REL05_URL:databaseUrl,REL05_PASSWORD:password,REL05_PROJECT:run},stdio:'inherit'
  })
  console.log('upgrade, fixed-clock alerts, rollback of business transaction and cleanup PASS')
  const bad=await upload('   \n\n')
  await wait(bad,'FAILED')
  const events=async code=>(await api('/admin/diagnostics/events?code='+code,admin)).items
  await until(async()=> (await events('PARSE_FAILED')).length>0)
  // Remove only the derived table in this isolated DB from the lookup path.
  sql('alter table rag_answer_cache rename to unavailable_cache')
  try {
    const answer=await ask('差旅如何报销？')
    assert.ok(answer.messages[1].content)
    await until(async()=> (await events('CACHE_BYPASS')).length>0)
  } finally { sql('alter table unavailable_cache rename to rag_answer_cache') }
  sql('alter table diagnostic_event rename to unavailable_events')
  try {
    await api('/sessions/00000000-0000-0000-0000-000000000000',user,undefined,404)
    await until(()=>sql('select count(*) from unavailable_events')!=='0')
    // Confirm a real failed write before restoring the table.
    const {readFileSync}=await import('node:fs')
    await until(()=>readFileSync(env.dir+'/app.log','utf8').includes('DIAGNOSTICS_WRITE_FAILED'))
  } finally { sql('alter table unavailable_events rename to diagnostic_event') }
  await until(async()=> (await api('/admin/diagnostics/summary',admin)).coverage==='PARTIAL')
  await api('/sessions/00000000-0000-0000-0000-000000000000',user,undefined,404)
  await until(async()=> (await events('SESSION_NOT_FOUND')).length>0)
  const count=sql('select count(*) from diagnostic_event')
  console.log('parse, cache degradation, store unavailable and recovery PASS',count)
  const old=await rollback()
  const res=await fetch(old+'/api/auth/login',{method:'POST',headers:{'Content-Type':'application/json'},
    body:JSON.stringify({username:'legacytest',password})})
  assert.equal(res.status,200)
  const token=(await res.json()).accessToken
  const headers={ Authorization:'Bearer '+token,'Content-Type':'application/json' }
  const session=await (await fetch(old+'/api/sessions',{method:'POST',headers,body:'{}'})).json()
  const reply=await fetch(old+'/api/sessions/'+session.id+'/messages',{method:'POST',headers,body:JSON.stringify({content:'你好'})})
  assert.equal(reply.status,200)
  assert.equal((await reply.json()).messages.length,2)
  const restored=await clientsForRollback(old,password)
  const job=await restored.upload('# 回退验收\n\n服务仍可入库。')
  await restored.wait(job)
  assert.equal(sql('select count(*) from diagnostic_event'),count)
  console.log('V9 binary on V10 schema login, chat, ingestion PASS')
},{suite:'rel05',upgrade:true})

async function clientsForRollback(gateway,password) {
  return clients({gateway,password},'restored',{publishToTenant:false})
}
