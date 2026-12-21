import assert from 'node:assert/strict'
import { isolated } from '../v1.1/environment.mjs'
import { clients } from '../v1.1/session.mjs'

function seedV10(sql) {
  sql(`INSERT INTO knowledge_base SELECT gen_random_uuid(),tenant_id,'legacy',null,id,now(),now()
       FROM app_user WHERE username='verifyadmin'`)
}

async function verify(env) {
  const {gateway,sql}=env
  const {api,admin,user,other,docs,upload,wait,publish,ask}=await clients(env,'',true)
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
  const alice=uid('verifyalice')
  const foreign=uid('verifybob')
  sql("update app_user set tenant_id=gen_random_uuid() where username='verifybob'")
  assert.ok(!(await get('/users')).items.some(x=>x.id===foreign))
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
}
await isolated('fixed',verify,{suite:'acl01',seedV10})
