import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {isolated} from '../v1.1/environment.mjs'
import {clients} from '../v1.1/session.mjs'
import {mock} from './mock.mjs'

const m=await mock()
async function verify(env){
  const {sql,gateway,proxy}=env
  proxy.resume()
  const {api,user,other,ask}=await clients(env)
  m.owner=sql("select tenant_id||'/'||id from app_user where username='verifyalice'")
  const session=await api('/sessions',user,{},201)
  const base='/sessions/'+session.id+'/aftercare'
  const send=(op,data,status=200,who=user)=>api(base+'/'+op,who,data,status)
  const ref=d=>({id:d.id,version:d.version})
  const preview=(index,quantity=2,status=200)=>send('preview',{line:m.rows[index].line,kind:'RETURN',quantity,reason:'SIZE'},status)
  const act=(d,op='confirm',status,who)=>send(op,ref(d),status,who)
  const counts=(calls,created)=>assert.deepEqual([m.calls,m.created],[calls,created])
  assert.equal((await send('items'))[0].available,2)
  await ask('能退吗？',session)
  await send('preview',{},400)
  for(const q of [0,-1,1.5,3])await preview(0,q,400)
  m.patch(1,{deadline:Date.now()})
  await preview(1,1,400)
  m.patch(1,{available:0,deadline:Date.now()+60000})
  await preview(1,1,400)
  const old=await preview(0)
  assert.equal(old.quantity,2)
  await ask('好',session)
  const login=await api('/auth/login',null,{username:'verifyalice',password:env.password})
  await act(old,'confirm',400,login.accessToken)
  await act(old,'confirm',404,other)
  sql("update app_user set tenant_id=gen_random_uuid() where username='verifybob'")
  const foreign=await api('/auth/login',null,{username:'verifybob',password:env.password})
  await act(old,'confirm',404,foreign.accessToken)
  await act(old,'cancel')
  assert.equal((await act(old)).state,'CANCELLED')
  const expired=await preview(0,1)
  sql("update aftercare set expires=0 where id='"+expired.id+"'")
  assert.equal((await act(expired)).state,'INVALID')
  const stale=await preview(0)
  m.patch(0,{revision:2})
  assert.equal((await act(stale)).state,'INVALID')
  counts(0,0)
  console.log('eligibility, chat, identity, edit, cancel, expiration and revision PASS')
  const second=await env.replica(true)
  const confirm=async(host,d)=>fetch(host+'/api'+base+'/confirm',{method:'POST',
    headers:{Authorization:'Bearer '+user,'Content-Type':'application/json'},body:JSON.stringify(ref(d))})
  const d=await preview(0),conflict=await preview(0)
  const responses=await Promise.all([confirm(gateway,d),confirm(second,d),confirm(second,d)])
  assert.ok(responses.every(r=>r.ok))
  assert.equal((await act(d)).state,'ACCEPTED')
  await act(conflict)
  counts(1,1)
  assert.equal(m.rows[0].available,0)
  const original=sql("select request_id from aftercare where id='"+d.id+"'")
  assert.equal(m.replay(original,{}).state,'ACCEPTED')
  assert.equal(m.replay(original,{quantity:1}),null)
  counts(1,1)
  const race=await preview(2)
  m.fault='race'
  assert.equal((await act(race)).state,'REJECTED')
  counts(2,1)
  console.log('two replicas, replay and inventory race PASS')
  for(const [i,fault] of [[3,'drop'],[4,'timeout'],[5,'persist']]){
    const pending=await preview(i)
    if(fault==='persist')sql("alter table aftercare add constraint fail_once check(state!='ACCEPTED') not valid")
    m.fault=fault
    assert.equal((await act(pending)).state,'UNKNOWN')
    if(fault==='persist')sql('alter table aftercare drop constraint fail_once')
    counts(i,i-1)
    for(const f of ['offline','wrong']){
      m.fault=f
      assert.equal((await act(pending,'status')).state,'UNKNOWN')
    }
    m.fault=''
    const result=await act(pending,'status',200,login.accessToken)
    assert.equal(result.state,'ACCEPTED')
    const id=sql("select request_id from aftercare where id='"+pending.id+"'")
    m.review(id,'DENIED',1)
    assert.equal((await act(pending,'status')).state,'ACCEPTED')
    m.review(id,'APPROVED',2)
    assert.equal((await act(pending,'status')).state,'APPROVED')
    counts(i,i-1)
  }
  const lost=await preview(6)
  sql("update aftercare set state='SUBMITTING' where id='"+lost.id+"'")
  const beforeShutdown=await preview(8)
  const readonly=await env.replica(false)
  assert.equal((await confirm(readonly,beforeShutdown)).status,400)
  const h={Authorization:'Bearer '+user,'Content-Type':'application/json'}
  const url=readonly+'/api'+base
  assert.equal((await (await fetch(url,{headers:h})).json()).write,false)
  const status=await fetch(url+'/status',{method:'POST',headers:h,body:JSON.stringify(ref(lost))})
  assert.equal((await status.json()).state,'UNKNOWN')
  await preview(6,1,400)
  counts(5,4)
  const logs=readFileSync(env.dir+'/app.log','utf8')
  for(const value of [m.read,m.write,user,m.rows[0].line])assert.ok(!logs.includes(value))
  assert.ok(logs.includes('aft trace='))
  console.log('drop, timeout, persistence fault, old receipts, restart and read-only PASS')
  if(process.argv.includes('--capture')){
    const {capture}=await import('../../frontend/test/aftercare.mjs')
    await capture(gateway,user,session.id)
    counts(6,5)
  }
  assert.doesNotMatch(JSON.stringify(proxy.control.requests),/模拟衬衫|SIZE|QUALITY|同款换货/)
  assert.equal(Number(sql("select count(*) from aftercare where receipt is not null")),m.created)
  console.log({calls:m.calls,created:m.created,lookups:m.queries})
}
try{await isolated('fixed',verify,{suite:'aft01',retrieval:'ranked',aftercare:m})}
finally{m.close()}
