import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { isolated } from '../v1.1/environment.mjs'
import { clients } from '../v1.1/session.mjs'
import { document } from '../v1.1/samples.mjs'

async function verify(env) {
  const {api,admin,user,docs,upload,wait,publish,ask}=await clients(env)
  const {proxy,sql}=env
  proxy.resume()
  const job=await upload(document)
  await wait(job)
  const [doc]=await api(docs,admin)
  await publish(doc.id,job)
  const query=async (q,session)=>{
    const result=await ask(q,session)
    const answer=result.messages.at(-1)
    console.log(q,answer.citations.map(c=>c.sectionPath),answer.content.slice(0,30))
    return result
  }
  const prompt=()=>JSON.stringify(proxy.control.requests.at(-1))
  proxy.control.first='发票和蓝色审批单'
  proxy.control.last=' [1]。'
  const original=await query('差旅报销需要什么材料？')
  const source=original.messages.at(-1).citations[0]
  assert.match(source.sectionPath,/BX-07/)
  assert.equal(source.documentVersionId,job.documentVersionId)
  assert.equal(source.locationStatus,'EXACT')
  assert.doesNotMatch(prompt(),/年假|设备借用|招待报销/)
  const calls=proxy.calls.chat
  await query('差旅报销需要什么材料？')
  assert.equal(proxy.calls.chat,calls)
  await query('那需要谁签字？',original)
  assert.match(prompt(),/BX-07/)
  await query('年假须提前多久申请？',original)
  assert.doesNotMatch(prompt(),/差旅报销/)
  await query('ｂｘ－１７ 需要什么材料？')
  assert.match(prompt(),/BX-17/)
  assert.doesNotMatch(prompt(),/BX-07/)
  const start=proxy.calls.chat
  await query('BX-070 对报销有什么规定？')
  await query('BX-07 与 ZZ-999 分别怎么规定？')
  await query('那多久之内？')
  assert.equal(proxy.calls.chat,start)
  proxy.control.last=' [3] [1] [3] [99]。'
  const multi=await query('BX-07、BX-17 和 HR-03 各有什么规定？')
  const answer=multi.messages.at(-1)
  assert.deepEqual(answer.citations.map(c=>c.sourceNumber),[1,3])
  assert.ok(answer.unverifiedCitation)
  const detail=path=>api('/sessions/'+path,user)
  assert.deepEqual(await detail(multi.id),multi)
  assert.equal(sql("select json_array_length(citations_json::json) from chat_message where id='"+answer.id+"'"),'3')
  const count=proxy.calls.chat
  await query('那需要谁签字？',multi)
  assert.equal(proxy.calls.chat,count)
  const next=await upload(document.replace('蓝色','绿色'),doc.id)
  await wait(next)
  await publish(doc.id,next)
  const old=await detail(original.id)
  assert.equal(old.messages[1].citations[0].documentVersionId,job.documentVersionId)
  assert.match(old.messages[1].citations[0].excerpt,/蓝色/)
  const fresh=await query('差旅报销需要什么材料？')
  assert.equal(fresh.messages[1].citations[0].documentVersionId,next.documentVersionId)
  assert.match(prompt(),/绿色/)
  const log=readFileSync(env.dir+'/app.log','utf8')
  for(const token of ['RET_EVAL','RET_INPUT','RET_USAGE','promptTokens=unknown']) assert.ok(log.includes(token),token)
  console.log('retrieval, projection, follow-up, cache and version checks PASS')
}
await isolated('fixed',verify,{suite:'ret06',retrieval:'ranked'})
