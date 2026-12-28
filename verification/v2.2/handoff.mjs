import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {createHash} from 'node:crypto'
import {isolated,until} from '../v1.1/environment.mjs'
import {clients} from '../v1.1/session.mjs'
import {services} from './services.mjs'

const demo=await services()
const {aftercare:a,orderDemo:orders,handoff:t}=demo
async function verify(env){
  const {gateway,proxy,sql}=env
  proxy.resume()
  const {api,user,other,admin,ask,docs,wait,upload,publish}=await clients(env)
  const owner=name=>sql("select tenant_id||'/'||id from app_user where username='"+name+"'")
  demo.bind(owner('verifyalice'),true)
  demo.bind(owner('verifybob'),false)
  const session=()=>api('/sessions',user,{},201)
  const s=await session(),alt=await session()
  const route=(sess,part)=>'/sessions/'+sess.id+'/'+part
  const base=route(s,'handoffs')
  const req=async(path,body,host=gateway,token=user)=>{
    const response=await fetch(host+'/api'+path,{method:body?'POST':'GET',
      headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},
      body:body?JSON.stringify(body):undefined,signal:AbortSignal.timeout(15000)})
    const data=await response.json()
    return {status:response.status,data}
  }
  const call=async(path,body,code=200,host,token)=>{
    const r=await req(path,body,host,token)
    assert.equal(r.status,code,path+' '+JSON.stringify(r.data))
    return r.data
  }
  const preview=(category='GENERAL',aftercareId,shareRef=false)=>call(base+'/preview',{category,aftercareId,shareRef})
  const ref=d=>({previewId:d.id,version:d.version})
  const confirm=(d,...args)=>call(base+'/confirm',ref(d),...args)
  const status=(d,...args)=>call(base+'/status',{id:d.id},...args)
  const aft=(op,data,code=200,sess=s)=>call(route(sess,'aftercare/'+op),data,code)
  const item=i=>({line:a.rows[i].line,kind:'RETURN',quantity:1,reason:'SIZE'})
  const aftRef=d=>({id:d.id,version:d.version})
  const id=d=>sql("select request_id from handoff_request where id='"+d.id+"'")
  const count=(posts,records)=>assert.deepEqual([t.posts.length,t.count],[posts,records])
  const login=async username=>(await api('/auth/login',null,{username,password:env.password})).accessToken
  const last=x=>x.messages.at(-1)
  assert.equal((await ask('帮我找人工',s)).suggestion,'GENERAL')
  for(const text of ['不要转人工','人工服务时间','好'])assert.notEqual((await ask(text,s)).suggestion,'GENERAL')
  const noEvidence=await ask('员工培训材料在哪里？',s)
  assert.equal(noEvidence.suggestion,'EVIDENCE')
  const d=await preview()
  await call(base+'/preview',{category:'GENERAL',shareRef:true},400)
  await call(base+'/preview',{category:'GENERAL',shareRef:false,owner:'x'},400)
  await call(base+'/preview',{category:'AFTERCARE',shareRef:false,aftercareId:crypto.randomUUID()},404)
  await confirm(d,404,gateway,other)
  await confirm(d,404,gateway,admin)
  const newLogin=await login('verifyalice')
  await confirm(d,409,gateway,newLogin)
  await call(base+'/cancel',ref(d))
  await confirm(d,409)
  const expired=await preview()
  sql("update handoff_request set expires=0 where id='"+expired.id+"'")
  const expiry=await req(base+'/confirm',ref(expired))
  assert.ok([404,409].includes(expiry.status)) // Already purged or expired.
  const revoked=await preview()
  const library='/admin/access/libraries/'+docs.split('/')[3]
  const perm=await api(library,admin)
  const change=await api('/admin/access/subjects',admin,{type:'DEPARTMENT',name:'模拟售后',revision:perm.revision})
  await confirm(revoked,409)
  count(0,0)
  console.log('T01 T03 T04 consent, expiry, login, access revision and ownership PASS')
  const put=async(path,body)=>{
    const r=await fetch(gateway+'/api/admin/access/'+path,{method:'PUT',
      headers:{Authorization:'Bearer '+admin,'Content-Type':'application/json'},body:JSON.stringify(body)})
    assert.equal(r.status,200)
    return (await r.json()).revision
  }
  const privateKb=await api('/admin/knowledge-bases',admin,{name:'授权演练'},201)
  const members='subjects/'+change.id+'/members'
  const rev=await put(members,{memberIds:[owner('verifyalice').split('/')[1]],revision:(await api(library,admin)).revision})
  await put('libraries/'+privateKb.id,{visibility:'RESTRICTED',subjectIds:[change.id],revision:rev})
  const files='/admin/knowledge-bases/'+privateKb.id+'/documents'
  const form=new FormData()
  form.set('file',new Blob(['# 部门规则\n\n部门专用识别词海岬，审批时限四天。']),'private.md')
  const job=await api(files,admin,form,202)
  await wait(job)
  await api(files+'/'+(await api(files,admin))[0].id+'/versions/'+job.documentVersionId+'/publish',admin,{},204)
  proxy.control.first='仅限海岬部门 [1]'
  const privateSession=await ask('部门专用识别词海岬，审批时限几天？')
  assert.match(last(privateSession).content,/海岬/)
  await put(members,{memberIds:[],revision:(await api(library,admin)).revision})
  assert.doesNotMatch(last(await api('/sessions/'+privateSession.id,user)).content,/仅限海岬部门/)
  proxy.control.first='签收后七天内可申请退货 [1]'
  const policy=await upload('# 退货制度\n\n签收后七天内可申请退货，期限以订单资格为准。')
  await wait(policy)
  await publish((await api(docs,admin))[0].id,policy)
  const answer=last(await ask('签收后几天能退？',s))
  assert.ok(answer.citations.length>0)
  assert.match(last(await ask('我的订单发货了吗？',s)).content,/确认一笔订单/)
  assert.match(last(await ask('尾号1101的订单',s)).content,/已签收/)
  assert.match(last(await ask('那现在到哪里了？',s)).content,/包裹 1/)
  const bob=await api('/sessions',other,{},201)
  assert.doesNotMatch(last(await api('/sessions/'+bob.id+'/messages',other,{content:'尾号1101的订单'})).content,/已签收/)
  assert.match(last(await ask('帮我退掉其中一件',s)).content,/预览/)
  const old=await aft('preview',item(0),200,alt)
  const draft=await aft('preview',item(0))
  a.fault='drop'
  const pending=await aft('confirm',aftRef(draft))
  assert.equal(pending.state,'UNKNOWN')
  assert.equal((await ask('刚才断网了，到底申请成功了吗？',s)).suggestion,'PROGRESS')
  assert.equal((await ask('帮我找人工',s)).suggestion,'GENERAL')
  const edit=await preview('AFTERCARE',pending.id)
  await call(base+'/cancel',ref(edit))
  const first=await preview('AFTERCARE',pending.id,true)
  const second=await preview('AFTERCARE',pending.id,true)
  await confirm(edit,409)
  count(0,0)
  console.log('T11 policy, revoked history, two owners, logistics, aftercare and handoff preview PASS')
  a.fault='offline' // Keep the original unknown while the second instance performs startup reconciliation.
  const replica=await env.replica(true)
  const results=await Promise.all([req(base+'/confirm',ref(first)),req(base+'/confirm',ref(second),replica)])
  assert.ok(results.every(r=>[200,202].includes(r.status)),JSON.stringify(results))
  const record=(await call(base)).records[0]
  count(1,1)
  assert.deepEqual(Object.keys(t.posts[0]).sort(),['category','reference','requestId','summary','template'])
  assert.equal(t.posts[0].reference,sql("select request_id from aftercare where id='"+pending.id+"'"))
  assert.equal((await status(record,200,gateway,newLogin)).state,'ACCEPTED')
  assert.equal((await preview('AFTERCARE',pending.id)).id,record.id)
  assert.equal((await call(base+'/cancel',ref(record))).state,'ACCEPTED')
  count(1,1)
  await status(record,404,gateway,other)
  t.step(id(record),'TAKEN',2)
  assert.equal((await status(record)).state,'TAKEN')
  await aft('confirm',aftRef(old),409,alt)
  await aft('preview',item(0),409,alt)
  await aft('preview',item(1),200,alt)
  assert.equal(a.calls,1)
  t.step(id(record),'ACCEPTED',1)
  assert.equal((await status(record)).state,'TAKEN')
  t.step(id(record),'RESOLVED',3)
  assert.equal((await status(record)).state,'RESOLVED')
  await aft('preview',item(0),400)
  a.fault=''
  assert.equal((await aft('status',aftRef(pending))).state,'ACCEPTED')
  assert.equal(a.created,1)
  const stale=await preview('AFTERCARE',pending.id)
  a.review(t.posts[0].reference,'APPROVED',2)
  await aft('status',aftRef(pending))
  await confirm(stale,409)
  console.log('T02 T05 T06 T08 two instances, single creation, independent outcomes and cross-session guard PASS')
  const plain=await preview()
  t.fault='timeout'
  const start=Date.now()
  assert.equal((await confirm(plain,202)).state,'UNKNOWN')
  const elapsed=Date.now()-start
  assert.ok(elapsed<3500)
  assert.ok(!('reference' in t.posts[1]))
  for(const fault of ['empty','wrong']){
    t.fault=fault
    assert.equal((await status(plain,202)).state,'UNKNOWN')
  }
  t.fault=''
  t.step(id(plain),'TAKEN',2)
  assert.equal((await status(plain)).state,'TAKEN')
  assert.equal((await confirm(plain)).state,'TAKEN')
  count(2,2)
  t.fault='reject'
  const rejected=await confirm(await preview('EVIDENCE'))
  assert.equal(rejected.state,'REJECTED')
  count(3,2)
  t.fault=''
  const persist=await preview('DEPENDENCY')
  sql("alter table handoff_request add constraint fail_receipt check(state!='ACCEPTED') not valid")
  assert.equal((await confirm(persist,202)).state,'UNKNOWN')
  sql('alter table handoff_request drop constraint fail_receipt')
  assert.equal((await status(persist)).state,'ACCEPTED')
  count(4,3)
  const lost=await preview('EVIDENCE')
  sql("update handoff_request set state='SENDING',consented_at=1 where id='"+lost.id+"'")
  const readonly=await env.replica(false)
  await call(base+'/preview',{category:'GENERAL',shareRef:false},503,readonly)
  assert.ok((await status(lost,202,readonly)).manual)
  assert.equal((await status(persist,200,readonly)).state,'ACCEPTED')
  count(4,3)
  console.log('T07 T09 timeout '+elapsed+'ms, empty/wrong response, crash, persistence and read-only PASS')
  t.fault='purge-fail'
  sql("update handoff_request set terminal_at=1 where id='"+rejected.id+"'")
  await new Promise(resolve=>setTimeout(resolve,2500))
  assert.equal((await status(rejected)).state,'REJECTED')
  t.fault=''
  await until(()=>t.deleted===1)
  await status(rejected,404)
  assert.equal(sql("select count(*) from handoff_event where handoff_id='"+rejected.id+"'"),'0')
  assert.ok((await status(lost,202)).manual)
  console.log('T10 terminal retention, cleanup failure/recovery and unresolved protection PASS')
  orders.fault=true
  assert.equal((await ask('查询订单',s)).suggestion,'DEPENDENCY')
  orders.fault=false
  // Simulate a new knowledge revision so a similar cached policy answer cannot mask a stream fault.
  sql('update tenant_knowledge_revision set revision=revision+1')
  proxy.control.fault='truncate'
  const stream=await fetch(gateway+'/api'+route(s,'messages/stream'),{method:'POST',
    headers:{Authorization:'Bearer '+user,'Content-Type':'application/json'},body:JSON.stringify({content:'签收后退货制度要求七天内申请退货，有效期限以订单资格为准吗？'})})
  const frames=await stream.text()
  assert.match(frames,/event:\s*error/)
  assert.doesNotMatch(frames,/event:\s*done/)
  proxy.control.fault=null
  sql("update app_user set tenant_id=gen_random_uuid() where username='verifybob'")
  await status(record,404,gateway,await login('verifybob'))
  // Probe the mock contract separately from the application's creation counters.
  const original=t.posts[0]
  const probe=payload=>fetch('http://127.0.0.1:'+t.port+'/tickets',{method:'POST',
    headers:{Authorization:'Bearer '+t.write,'X-Subject':createHash('sha256').update('hof/'+a.owner).digest('hex'),
      'Content-Type':'application/json'},body:JSON.stringify(payload)})
  assert.equal((await probe(original)).status,200)
  const changed={...original}
  delete changed.reference
  assert.equal((await probe(changed)).status,409)
  count(6,3)
  const concurrent=route(alt,'handoffs')
  const race=await call(concurrent+'/preview',{category:'GENERAL',shareRef:false})
  const competing=await Promise.all([req(concurrent+'/cancel',ref(race)),req(concurrent+'/confirm',ref(race),replica)])
  const stored=sql("select state from handoff_request where id='"+race.id+"'")
  console.log('T05 race cancel/confirm',competing.map(r=>[r.status,r.data.state]),'stored',stored||'purged','posts/tickets',t.posts.length,t.count)
  const cancelled=competing[0].data.state==='CANCELLED'
  assert.equal(competing[0].status,competing[0].data.state==='UNKNOWN'?202:200)
  if(cancelled){
    // A cancelled preview can be collected between requests, or before the SQL check.
    assert.ok(stored==='CANCELLED'||stored==='')
    assert.ok(competing[1].status===409||(!stored&&competing[1].status===404))
  }else{
    assert.ok(['UNKNOWN','ACCEPTED'].includes(competing[0].data.state))
    assert.equal(competing[1].status,200)
    assert.equal(stored,'ACCEPTED')
  }
  count(cancelled?6:7,cancelled?3:4)
  console.log('T05 isolated contract probes 2, conflicting body rejected, cancellation race winner',cancelled?'cancel':'confirm')
  if(process.argv.includes('--capture')){
    const {capture}=await import('../../frontend/test/handoff.mjs')
    await capture(gateway,user,(await session()).id,t)
  }
  assert.equal(sql("select count(*) from rag_answer_cache where question like '%找人工%' or answer like '%模拟工单%'"),'0')
  assert.doesNotMatch(JSON.stringify(proxy.control.requests),/模拟工单|模拟订单|已接手|551101/)
  for(const value of [t.read,t.write,user,t.posts[0].reference]){
    assert.ok(!readFileSync(env.dir+'/app.log','utf8').includes(value))
  }
  assert.equal(Number(sql("select count(*) from handoff_request where ticket_ref is not null")),t.count)
  console.log('T12 T13 failure isolation, tenant guard and reconciliation PASS',
    {applicationPosts:t.posts.length-2,contractProbes:2,tickets:t.count,aftercare:a.created})
}
try{await isolated('fixed',verify,{...demo,suite:'hof01',retrieval:'ranked'})}
finally{demo.close()}
