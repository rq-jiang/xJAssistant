import assert from 'node:assert/strict'
import { isolated,until } from '../v1.1/environment.mjs'
import { clients } from '../v1.1/session.mjs'

function seedV10(sql) {
  sql(`INSERT INTO knowledge_base SELECT gen_random_uuid(),tenant_id,'legacy',null,id,now(),now()
       FROM app_user WHERE username='verifyadmin'`)
}

async function verify(env) {
  const {gateway,sql}=env
  const {api,admin,user,other,docs,upload,wait,publish,ask}=await clients(env,'',{publishToTenant:false})
  const root='/admin/access'
  const get=(path,who=admin,status=200)=>api(root+path,who,undefined,status)
  const lib='/libraries/'+docs.split('/')[3]
  const old='/libraries/'+sql("select id from knowledge_base where name='legacy'")
  assert.equal((await get(old)).visibility,'PUBLIC')
  const initial=await get(lib)
  assert.equal(initial.visibility,'RESTRICTED')
  assert.deepEqual(initial.subjectIds,[])
  await get(lib,user,403)
  const uid=name=>sql("select id from app_user where username='"+name+"'")
  const uidAdmin=uid('verifyadmin')
  const alice=uid('verifyalice')
  const foreign=uid('verifybob')
  sql("update app_user set tenant_id=gen_random_uuid() where username='verifybob'")
  assert.ok(!(await get('/users')).items.some(x=>x.id===foreign))
  sql("update app_user set role='ADMIN' where username='verifybob'")
  const external=(await api('/auth/login',null,{username:'verifybob',password:env.password})).accessToken
  await get(lib,external,404)
  assert.deepEqual((await get('/audit',external)).items,[])
  const post=(type,name,revision)=>api(root+'/subjects',admin,{type,name,revision})
  const put=async (path,body,status=200,who=admin)=>{
    const response=await fetch(gateway+'/api'+root+path,{method:'PUT',
      headers:{Authorization:'Bearer '+who,'Content-Type':'application/json'},body:JSON.stringify(body)})
    const result=await response.json()
    assert.equal(response.status,status,path+': '+JSON.stringify(result))
    return result.revision
  }
  const dept=await post('DEPARTMENT','财务',initial.revision)
  const role=await post('ROLE','审核',dept.revision)
  const members=id=>'/subjects/'+id+'/members'
  const group={revision:role.revision,memberIds:[alice]}
  await put(members(dept.id),group,403,user)
  await put(members(dept.id),{...group,memberIds:[foreign]},404)
  const rev=await put(members(dept.id),group)
  assert.equal(await put(members(dept.id),{...group,revision:rev}),rev)
  const grant={visibility:'RESTRICTED',subjectIds:[dept.id,role.id],revision:rev}
  const next=await put(lib,grant)
  await put(lib,grant,409)
  assert.deepEqual((await get('/subjects')).items.find(x=>x.id===dept.id).memberIds,[alice])
  assert.equal((await get('/audit')).items.length,5)
  console.log('V10→V11, roles, isolation, no-op, conflict, audit PASS')
  const marker='SYNTHETIC_FINANCE_ONLY'
  const {proxy}=env
  proxy.control.first=marker

  const job=await upload('# Finance\n\n'+marker)
  await wait(job)
  const [doc]=await api(docs,admin)
  await publish(doc.id,job)
  const question='哪些材料需要提交？'
  const contains=x=>JSON.stringify(x).includes(marker)
  const paused=await api('/sessions',user,{},201)
  const startStream=(id,content)=>fetch(gateway+'/api/sessions/'+id+'/messages/stream',{
    method:'POST',headers:{Authorization:'Bearer '+user,'Content-Type':'application/json'},
    body:JSON.stringify({content})}).then(async r=>{assert.equal(r.status,200);return r.text()})
  const oldRequest=startStream(paused.id,question)
  await until(()=>proxy.control.requests.length===1)
  const cut=await put(members(dept.id),{revision:next,memberIds:[]})
  assert.ok(!contains(await ask(question)))
  proxy.resume()
  const stream=await oldRequest
  assert.ok(stream.includes('event:done') && stream.includes(marker))
  assert.ok(!contains(await api('/sessions/'+paused.id,user)))
  assert.equal(sql('select count(*) from rag_answer_cache'),'0')
  const again=await put(members(dept.id),{revision:cut,memberIds:[alice]})
  console.log('in-flight revocation, SSE done, late cache write PASS')
  const allowed=await ask(question)
  assert.ok(contains(allowed.messages.at(-1).citations))
  assert.equal(sql('select count(*) from rag_answer_cache'),'1')
  assert.ok(contains(await ask(question)))
  assert.ok(contains(await ask('需要哪些材料？')))
  assert.equal(proxy.calls.chat,2)
  const askAs=async (token,content)=>{
    const session=await api('/sessions',token,{},201)
    return api('/sessions/'+session.id+'/messages',token,{content})
  }
  for (const q of [question,'需要哪些材料？']) assert.ok(!contains(await askAs(admin,q)))
  assert.equal(proxy.calls.chat,2)
  await api('/sessions',other,undefined,403)
  const path='/sessions/'+allowed.id
  const visitor=await api('/auth/register',null,{username:'verifyvisitor',password:env.password},201)
  for (const q of [question,'需要哪些材料？']) {
    const refusal=await askAs(visitor.accessToken,q)
    assert.ok(!contains(refusal))
    assert.deepEqual(refusal.messages.at(-1).citations,[])
  }
  assert.equal(proxy.calls.chat,2)
  const roleRev=await put(members(role.id),{revision:again,memberIds:[alice]})
  const deptRev=await put(members(dept.id),{revision:roleRev,memberIds:[]})
  assert.ok(contains(await api(path,user)))
  assert.ok(contains(await ask(question)))
  const revoke=await put(members(role.id),{revision:deptRev,memberIds:[]})
  assert.ok(!contains(await api(path,user)))
  assert.ok(!contains(await api('/sessions',user)))
  assert.ok(!contains(await ask(question)))
  const login=await api('/auth/login',null,{username:'verifyalice',password:env.password})
  assert.ok(!contains(await api(path,login.accessToken)))
  assert.ok(!contains(await ask('再说一次',allowed)))
  const restore=await put(members(dept.id),{revision:revoke,memberIds:[alice]})
  assert.ok(contains(await api(path,user)))
  const legacy=await ask(question)
  sql(`DELETE FROM chat_answer_scope WHERE message_id IN (SELECT id FROM chat_message WHERE session_id='${legacy.id}')`)
  assert.ok(contains(await api('/sessions/'+legacy.id,user)))
  sql(`UPDATE chat_message SET citations_json='[]' WHERE session_id='${legacy.id}' AND role='ASSISTANT'`)
  assert.ok(!contains(await api('/sessions/'+legacy.id,user)))
  const update={revision:restore,visibility:'RESTRICTED',subjectIds:[]}
  const empty=await put(lib,update)
  assert.ok(!contains(await ask(question)))
  const stale={...grant,revision:empty}
  const race=await Promise.all([stale,{...stale,subjectIds:[dept.id]}].map(body=>
    fetch(gateway+'/api'+root+lib,{method:'PUT',headers:{Authorization:'Bearer '+admin,
      'Content-Type':'application/json'},body:JSON.stringify(body)})))
  assert.deepEqual(race.map(x=>x.status).sort(),[200,409])
  assert.equal((await get(lib)).revision,empty+1)
  assert.equal((await get('/audit')).items.length,empty)
  console.log('scope cache, admin separation, both grants, revoke, restore, unknown sources PASS')
  const publicDocs='/admin/knowledge-bases/'+old.split('/').at(-1)+'/documents'
  const form=new FormData()
  form.append('file',new Blob(['# Public\n\nPUBLIC_ONLY']),'public.md')
  const publicJob=await api(publicDocs,admin,form,202)
  await wait(publicJob)
  const [publicDoc]=await api(publicDocs,admin)
  await api(publicDocs+'/'+publicDoc.id+'/versions/'+publicJob.documentVersionId+'/publish',admin,{},204)
  const mixed=await ask('两种规定的区别？')
  assert.equal(mixed.messages.at(-1).citations.length,2)
  assert.ok(contains(proxy.control.requests.at(-1)))
  await ask('继续说明',mixed)
  const block=await put(lib,{...update,revision:empty+1})
  proxy.control.first='PUBLIC_ONLY'
  const hidden=await api('/sessions/'+mixed.id,user)
  assert.equal(hidden.title,'受限会话')
  assert.ok(hidden.messages.every(m=>m.content==='内容因资料权限已隐藏'&&!m.citations.length))
  const frame=await startStream(mixed.id,'解释公开条款')
  assert.ok(frame.includes('event:done')&&!frame.includes(marker))
  assert.ok(!contains(proxy.control.requests.at(-1)))
  assert.ok(JSON.stringify(proxy.control.requests.at(-1)).includes('PUBLIC_ONLY'))
  const grantBoth=await put(lib,{...grant,revision:block})
  const partial=await put(old,{...update,revision:grantBoth})
  assert.ok(!contains(await api('/sessions/'+mixed.id,user)))
  await put(old,{visibility:'PUBLIC',subjectIds:[],revision:partial})
  assert.ok(contains(await api('/sessions/'+mixed.id,user)))
  const calls=proxy.calls.chat
  const current=(await get(lib)).revision
  await put(lib,{visibility:'PUBLIC',subjectIds:[dept.id],revision:current},400)
  await put(lib,{visibility:'RESTRICTED',subjectIds:[dept.id,dept.id],revision:current},400)
  assert.equal((await get(lib)).revision,current)
  const page1=await get('/audit')
  const cursor=page1.items[2]
  const page2=await get('/audit?'+new URLSearchParams({beforeId:cursor.id,beforeTime:cursor.time}))
  assert.deepEqual(page2.items,page1.items.slice(3))
  assert.ok(page1.items.every(x=>x.actor_id===uidAdmin && x.trace_id))
  console.log('audit cursor and actor, invalid grant rollback PASS')
  sql('ALTER TABLE access_member RENAME TO access_member_unavailable')
  try {
    await api('/sessions/'+mixed.id+'/messages',user,{content:'依赖故障'},503)
    await api('/sessions',user,undefined,503)
    assert.equal(proxy.calls.chat,calls)
  } finally { sql('ALTER TABLE access_member_unavailable RENAME TO access_member') }
  sql("update app_user set role='USER' where username='verifyadmin'")
  await get('/users',admin,403)
  await api('/admin/knowledge-bases',admin,undefined,403)
  await api('/admin/diagnostics/alerts',admin,undefined,403)
  console.log('concurrent update, multi-library history, prompt, partial restore, outage, demotion PASS')
  const restored=await env.restoreV10()
  assert.equal(restored('select count(*) from flyway_schema_history where success'),'10')
  assert.equal(restored("select id from knowledge_base where name='legacy'"),old.split('/').at(-1))
  assert.equal(restored('select count(*) from knowledge_base'),'1')
  assert.equal(restored("select to_regclass('public.access_audit') is null"),'t')
  assert.ok(Number(sql('select count(*) from access_audit'))>0)
  console.log('isolated V10 restore and V11 audit preservation PASS')
}
await isolated('fixed',verify,{suite:'acl01',seedV10})
