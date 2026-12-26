import assert from 'node:assert/strict'
import {execFileSync} from 'node:child_process'
import {readFileSync} from 'node:fs'
import {createServer} from 'node:http'
import {once} from 'node:events'
import {setTimeout as delay} from 'node:timers/promises'
import {isolated,until} from '../v1.1/environment.mjs'
import {clients} from '../v1.1/session.mjs'

const path='/api/admin/diagnostics/rag'
const q='差旅报销需要提交什么材料？'
const raw='差旅报销需要提交什么材料（第2次）？'
const auth=t=>t?{Authorization:'Bearer '+t}:{}
const median=values=> {
  const ordered=values.toSorted((a,b)=>a-b)
  return ((ordered[9]+ordered[10])/2).toFixed(1)
}
async function verify(env) {
  const {proxy,sql,mode,dir}=env
  let gateway=env.gateway
  const {api,user,admin,upload,docs,wait,publish,ask}=await clients(env)
  const get=(t=admin,query='')=>fetch(gateway+path+query,{headers:auth(t)})
  const snapshot=async()=>{
    const response=await get()
    assert.equal(response.status,200)
    assert.match(response.headers.get('cache-control'),/no-store/)
    return response.json()
  }
  let lastId
  async function next() {
    let item
    await until(async()=>{
      item=(await snapshot()).items[0]
      return item && item.observationId!==lastId
    },6000)
    lastId=item.observationId
    return item
  }
  let terminal
  proxy.control.readUsage=frame=>{if(frame.done)terminal=frame}
  proxy.control.usage={prompt_eval_count:860,eval_count:92}
  proxy.resume()
  assert.equal((await snapshot()).summary.requests,0)
  if(mode==='fixed'){
    await ask(q)
    assert.equal((await next()).path,'no_evidence')
  }
  const job=await upload('# 差旅报销\n\n差旅报销需要提交发票和蓝色审批单。')
  await wait(job)
  await publish((await api(docs,admin))[0].id,job)
  const reply=await ask(q)
  const first=await next()
  const attempt=first.attempts[0]
  assert.equal(first.path,'generation')
  assert.equal(first.outcome,'success')
  assert.ok(reply.messages.at(-1).citations.length>0)
  assert.ok(first.sentN>0 && attempt.firstMs!==null && attempt.elapsedMs>=attempt.firstMs)
  if(mode==='real'){
    assert.ok(terminal.prompt_eval_count>0 && terminal.eval_count>0)
    assert.equal(attempt.inputTokens,terminal.prompt_eval_count)
    assert.equal(attempt.outputTokens,terminal.eval_count)
    console.log('T5 local Ollama done frame PASS',attempt.inputTokens,attempt.outputTokens)
    return
  }
  assert.deepEqual([first.vectorN,first.lexicalN,first.fusedN,first.rankedN,first.sentN],[1,1,1,1,1])
  assert.deepEqual([attempt.inputTokens,attempt.outputTokens],[860,92])
  await ask(q)
  const exact=await next()
  assert.equal(exact.path,'exact_cache')
  assert.equal(exact.embedMs,null)
  await ask('差旅报销要准备哪些材料？')
  const similar=await next()
  assert.equal(similar.path,'similar_cache')
  assert.notEqual(similar.embedMs,null)
  assert.equal(similar.attempts.length,0)
  await ask('谁来签字？')
  assert.equal((await next()).path,'clarify')
  console.log('T3 T4 duplicate fusion, exact, similar, clarify, no evidence PASS')
  const stream=async text=>{
    const s=await api('/sessions',user,{},201)
    return fetch(gateway+'/api/sessions/'+s.id+'/messages/stream',{method:'POST',
      headers:{...auth(user),'Content-Type':'application/json'},body:JSON.stringify({content:text})})
  }
  const n=(await snapshot()).summary.requests
  await ask('你好')
  await ask('查询订单')
  proxy.control.usage={prompt_eval_count:0,eval_count:-1}
  assert.match(await (await stream(raw)).text(),/event:\s*done/)
  const zero=(await next()).attempts[0]
  assert.equal(zero.inputTokens,0)
  assert.equal(zero.outputTokens,null)
  assert.equal((await snapshot()).summary.requests,n+1)
  proxy.control.usage={prompt_eval_count:'7',eval_count:2147483648}
  await ask(raw)
  const invalid=(await next()).attempts[0]
  assert.equal(invalid.inputTokens,null)
  assert.equal(invalid.outputTokens,null)
  console.log('T1 T5 sync, SSE, non-RAG exclusion, missing/zero/invalid PASS')
  proxy.control.fault='truncate'
  assert.match(await (await stream(raw)).text(),/event:\s*error/)
  const failed=await next()
  assert.equal(failed.outcome,'failed')
  assert.equal(failed.attempts[0].outputTokens,null)
  proxy.control.fault='disconnect'
  const reader=(await stream(raw)).body.getReader()
  await reader.read()
  await reader.cancel()
  assert.equal((await next()).outcome,'cancelled')
  console.log('T2 disconnect and truncated stream PASS')
  proxy.control.fault='late'
  await ask(raw)
  const switched=await next()
  assert.deepEqual(switched.attempts.map(a=>[a.role,a.outcome,a.inputTokens,a.outputTokens]),
    [['primary','timeout',null,null],['backup','success',720,80]])
  proxy.control.fault=null
  proxy.control.usage={prompt_eval_count:123,eval_count:45}
  await ask(raw)
  assert.equal((await next()).attempts[0].inputTokens,123)
  await delay(1000)
  assert.deepEqual((await snapshot()).items[1],switched)
  console.log('T6 primary timeout, backup, late response PASS')
  assert.equal((await get(null)).status,401)
  assert.equal((await get(user)).status,403)
  assert.equal((await get(admin,'?tenantId=other')).status,400)
  sql("update app_user set role='USER' where username='verifyadmin'")
  assert.equal((await get()).status,403)
  sql("update app_user set role='ADMIN' where username='verifyadmin'")
  const tenant=sql("select tenant_id from app_user where username='verifyadmin'")
  function databaseTest(phase) {
    const output=execFileSync('mvn',['-o','-q','-Dtest=RagDatabaseIT','test'],{
    env:{...process.env,OBS_TEST_PHASE:phase,OBS_TEST_URL:env.databaseUrl,OBS_TEST_PASSWORD:env.password},encoding:'utf8'})
    console.log(output.split('\n').filter(l=>l.startsWith('T7 T9')).join('\n'))
  }
  databaseTest('initial')
  assert.equal((await snapshot()).items.length,n+6)
  const markers=[q,'蓝色审批单','policy.md','verifyalice',user,admin,env.password,
    sql("select id from app_user where username='verifyalice'"),sql('select id from knowledge_document limit 1')]
  const scan=JSON.stringify(await snapshot())+sql("select row_to_json(o) from rag_observation o")+
    sql("select row_to_json(a) from rag_attempt a")+readFileSync(dir+'/app.log','utf8')
  for(const [i,marker] of markers.entries()) assert.ok(!scan.includes(marker),'sensitive marker '+i)
  console.log('T8 anonymous, user, forged filter, demotion, other tenants and sensitive markers PASS')
  const seq=()=>sql("select last_seq from rag_obs_cursor where tenant_id='"+tenant+"'")
  const prior=seq()
  sql("create function obs_deny() returns trigger language plpgsql as $$ begin raise insufficient_privilege; end $$; create trigger deny_write before insert on rag_observation for each row execute function obs_deny()")
  const calls=proxy.calls.chat
  await ask(raw)
  await delay(400)
  assert.equal(proxy.calls.chat,calls+1)
  assert.equal(seq(),prior)
  sql('drop trigger deny_write on rag_observation; drop function obs_deny()')
  await ask(raw)
  assert.equal((await next()).outcome,'success')
  console.log('T9 injected write denial, no extra inference, recovery PASS')
  async function benchmark(enabled) {
    const post=async(p,body)=>{
      const response=await fetch(gateway+'/api/sessions'+p,{method:'POST',headers:{...auth(user),'Content-Type':'application/json'},body:JSON.stringify(body)})
      assert.ok(response.ok)
      return response.json()
    }
    const times=[],lag=[]
    for(let i=0;i<23;i++){
      const {id}=await post('',{})
      const start=performance.now()
      await post('/'+id+'/messages',{content:raw})
      const end=performance.now()
      if(i>=3)times.push(end-start)
      if(enabled){
        const item=await next()
        assert.equal(item.path,'generation')
        if(i>=3)lag.push(Date.now()-Date.parse(item.finishedAt))
      }
    }
    console.log('20 uncached fixed samples, enabled='+enabled,'median ms',median(times),
      'finish to observed ms (includes polling)',enabled?median(lag):'n/a')
  }
  await benchmark(true)
  if(process.argv.includes('--ui')){
    const {capture}=await import('../../frontend/test/observations.mjs')
    await capture(gateway,admin,await snapshot())
  }
  const digest=()=>sql("select md5(string_agg(row_to_json(o)::text||coalesce(row_to_json(a)::text,''),'' order by o.tenant_id,o.seq,a.ordinal)) from rag_observation o left join rag_attempt a using(tenant_id,slot)")
  const expected=await snapshot()
  let check=digest()
  // Block INSERT on the observation table only, then kill the isolated app with pending snapshots.
  sql("create function obs_delay() returns trigger language plpgsql as $$ begin perform pg_sleep(8); return new; end $$; create trigger slow_write before insert on rag_observation for each row execute function obs_delay()")
  await Promise.all([ask(raw),ask(raw)])
  assert.ok(Number(sql("select count(*) from pg_stat_activity where wait_event='PgSleep'"))>=1)
  gateway=await env.restartObservations({force:true})
  sql('drop trigger slow_write on rag_observation; drop function obs_delay()')
  assert.equal(digest(),check)
  console.log('T9 forced exit while writing, only committed rows retained PASS')
  gateway=await env.restartObservations()
  assert.deepEqual(await snapshot(),expected)
  assert.equal(digest(),check)
  gateway=await env.restartObservations({database:true})
  assert.deepEqual(await snapshot(),expected)
  assert.equal(digest(),check)
  databaseTest('resume')
  check=digest()
  console.log('T7 V13 to V14, API and same-volume DB restarts PASS')
  gateway=await env.restartObservations({enabled:false})
  assert.equal((await get()).status,404)
  await benchmark(false)
  assert.equal(digest(),check)
  console.log('T9 disabled storage unchanged PASS')
  if(process.env.OBS_V13_JAR){
    gateway=await env.restartObservations({enabled:false,previous:true})
    assert.equal((await fetch(gateway+'/api/sessions',{headers:auth(user)})).status,200)
    assert.equal(digest(),check)
    console.log('V13 binary reads sessions against V14 PASS')
  }
}
const backup=createServer(async(req,res)=>{
  for await(const part of req) {}
  res.writeHead(200,{'content-type':'application/x-ndjson'})
  res.end(JSON.stringify({message:{content:'发票和蓝色审批单 [1]'},done:true,prompt_eval_count:720,eval_count:80})+'\n')
})
if(process.argv.includes('--real')) await isolated('real',verify,{suite:'obs01',retrieval:'ranked'})
else {
  backup.listen(0,'127.0.0.1')
  await once(backup,'listening')
  try { await isolated('fixed',verify,{suite:'obs01',retrieval:'ranked',fallbackPort:backup.address().port}) }
  finally {backup.close()}
}
