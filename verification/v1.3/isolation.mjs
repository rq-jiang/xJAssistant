import assert from 'node:assert/strict'
import { isolated,until } from '../v1.1/environment.mjs'
import { clients } from '../v1.1/session.mjs'
import { document } from '../v1.1/samples.mjs'

async function verify(env){
  const {proxy,sql}=env
  const {api,admin,user,docs,upload,wait,publish,ask}=await clients(env,'',{publishToTenant:false})
  const root='/admin/access'
  const lib=root+'/libraries/'+docs.split('/')[3]
  const {revision}=await api(lib,admin)
  const dept=await api(root+'/subjects',admin,{revision,type:'DEPARTMENT',name:'财务'})
  const member=root+'/subjects/'+dept.id+'/members'
  const alice=sql("select id from app_user where username='verifyalice'")
  let rev=dept.revision
  async function put(path,body){
    const response=await fetch(env.gateway+'/api'+path,{method:'PUT',
      headers:{Authorization:'Bearer '+admin,'Content-Type':'application/json'},
      body:JSON.stringify({revision:rev,...body})})
    assert.equal(response.status,200)
    rev=(await response.json()).revision
  }
  await put(member,{memberIds:[alice]})
  await put(lib,{visibility:'RESTRICTED',subjectIds:[dept.id]})
  const job=await upload(document)
  await wait(job)
  const [doc]=await api(docs,admin)
  await publish(doc.id,job)
  const q='BX-07、BX-17 和 HR-03 各有什么规定？'
  const path='/sessions/'+(await api('/sessions',user,{},201)).id
  const post=(token,content)=>({method:'POST',headers:{Authorization:'Bearer '+token,
    'Content-Type':'application/json'},body:JSON.stringify({content})})
  const marker='SYNTHETIC_RESTRICTED'
  proxy.control.first=marker
  proxy.control.last=' [1] [3]'
  const paused=fetch(env.gateway+'/api'+path+'/messages/stream',post(user,q)).then(r=>r.text())
  await until(()=>proxy.control.requests.length===1)
  await put(member,{memberIds:[]})
  assert.ok(!JSON.stringify(await ask(q)).includes(marker))
  proxy.resume()
  const stream=await paused
  assert.ok(stream.includes('event:done') && stream.includes(marker))
  assert.ok(!JSON.stringify(await api(path,user)).includes(marker))
  await put(member,{memberIds:[alice]})
  const saved=await api(path,user)
  assert.deepEqual(saved.messages.at(-1).citations.map(c=>c.sourceNumber),[1,3])
  const adminSession=await api('/sessions',admin,{},201)
  const denied=await api('/sessions/'+adminSession.id+'/messages',admin,{content:q})
  assert.deepEqual(denied.messages.at(-1).citations,[])
  assert.equal(proxy.control.requests.length,1)
  const shared='差旅报销需要什么材料？'
  proxy.control.last=' [1]'
  await ask(shared)
  const before=proxy.calls.chat
  await ask(shared)
  assert.equal(proxy.calls.chat,before)
  const gateway=await env.restoreVector()
  const restored=await fetch(gateway+'/api'+path,{headers:{Authorization:'Bearer '+user}})
  assert.equal(restored.status,200)
  const message=(await restored.json()).messages.at(-1)
  assert.equal(message.content,saved.messages.at(-1).content)
  assert.equal(message.citations.length,3)
  const fresh=await fetch(gateway+'/api/sessions',{method:'POST',headers:{Authorization:'Bearer '+user,
    'Content-Type':'application/json'},body:'{}'})
  const result=await fetch(gateway+'/api/sessions/'+(await fresh.json()).id+'/messages',post(user,shared))
  assert.equal(result.status,200)
  assert.equal((await result.json()).messages.at(-1).citations.length,6)
  assert.equal(proxy.calls.chat,before+1)
  console.log('ranked revocation, admin isolation, vector rollback and cache separation PASS')
}
await isolated('fixed',verify,{suite:'ret03',retrieval:'ranked'})
