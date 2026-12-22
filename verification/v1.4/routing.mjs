import assert from 'node:assert/strict'
import {createServer} from 'node:http'
import {once} from 'node:events'
import {readFileSync} from 'node:fs'
import {isolated} from '../v1.1/environment.mjs'
import {clients} from '../v1.1/session.mjs'
import {document} from '../v1.1/samples.mjs'

const calls=[]
let down=false
const backup=createServer(async(req,res)=>{
  let data=''
  for await(const part of req) data+=part
  const body=JSON.parse(data)
  calls.push(body)
  if(down) return res.writeHead(503).end()
  const prompt=body.messages.at(-1).content
  const answer=prompt.includes('BX-17')?'来宾清单，财务主管 [1]':'发票和蓝色审批单 [1]'
  res.writeHead(200,{'content-type':'application/x-ndjson'})
  res.end(JSON.stringify({message:{content:'备用：'+answer},done:true,prompt_eval_count:210})+'\n')
})
async function verify(env){
  const {api,admin,docs,wait,upload,publish,user,ask}=await clients(env)
  const job=await upload(document)
  await wait(job)
  const [doc]=await api(docs,admin)
  await publish(doc.id,job)
  const {proxy,sql}=env
  proxy.resume()
  const q='差旅报销需要什么材料？'
  const count=()=>Number(sql('select count(*) from rag_answer_cache'))
  async function stream(content){
    const session=await api('/sessions',user,{},201)
    const path='/sessions/'+session.id
    const r=await fetch(env.gateway+'/api'+path+'/messages/stream',{method:'POST',
      headers:{Authorization:'Bearer '+user,'Content-Type':'application/json'},
      body:JSON.stringify({content}),signal:AbortSignal.timeout(15000)})
    assert.equal(r.status,200)
    const frames=await r.text()
    assert.equal((frames.match(/event:(done|error)/g)||[]).length,1)
    return {frames,messages:(await api(path,user)).messages}
  }
  proxy.control.fault='/api/chat:504'
  const switched=await stream(q)
  assert.match(switched.frames,/event:done/)
  assert.match(switched.messages.at(-1).content,/备用/)
  assert.equal(calls.length,1)
  assert.equal(calls[0].model,'local-backup')
  assert.deepEqual(calls[0].messages,proxy.control.requests[0])
  assert.equal(count(),0)
  console.log('fallback, same evidence and no backup cache PASS')
  proxy.control.fault=null
  proxy.control.first='主服务：发票和蓝色审批单'
  proxy.control.last=' [1]'
  for(let i=0;i<2;i++) assert.match((await ask(q)).messages.at(-1).content,/主服务/)
  assert.equal(count(),1)
  assert.equal(proxy.calls.chat,2)
  assert.equal(calls.length,1)
  console.log('primary restored and cached PASS')

  for(const fault of ['truncate','/api/chat:504']){
    down=true
    proxy.control.fault=fault
    const result=await stream('BX-07 需要什么材料？')
    assert.match(result.frames,/event:error/)
    assert.equal(result.messages.filter(m=>m.role==='assistant').length,0)
    assert.ok(result.messages[0].failureCode)
    assert.equal(calls.length,fault==='truncate'?1:2)
    assert.equal(count(),1)
  }
  down=false
  for(const [question,answer] of [['BX-07 需要什么材料？','发票和蓝色审批单'],['BX-17 签字人是谁？','来宾清单，财务主管']]){
    for(const fallback of [false,true]){
      proxy.control.fault=fallback?'/api/chat:504':null
      proxy.control.first='主服务：'+answer
      const result=(await ask(question)).messages.at(-1)
      assert.equal(result.content,(fallback?'备用：':'主服务：')+answer+' [1]')
      assert.equal(result.citations.length,1)
      assert.ok(result.citations[0].sectionPath.startsWith(question.slice(0,5)))
    }
  }
  const total=proxy.calls.chat+calls.length
  for(const fault of [null,'/api/chat:504']){
    proxy.control.fault=fault
    const denied=(await ask('ZZ-999 有什么要求？')).messages.at(-1)
    assert.equal(denied.citations.length,0)
    assert.match(denied.content,/没有找到|资料不足/)
  }
  assert.equal(proxy.calls.chat+calls.length,total)
  console.log('matched policy, confusable identifier and no evidence PASS')
  const logs=readFileSync(env.dir+'/app.log','utf8').split('\n').filter(x=>x.includes('MODEL_ATTEMPT'))
  assert.ok(logs.some(x=>x.includes('role=backup model=local-backup')&&x.includes('reason=http_504')&&x.includes('outcome=success')))
  assert.ok(logs.some(x=>x.includes('role=primary')&&x.includes('outcome=success')))
  assert.ok(logs.every(x=>x.includes('elapsedMs=')&&!x.includes('蓝色')))
  console.log('partial stream, both failed, terminal uniqueness and trace PASS')
}
backup.listen(0,'127.0.0.1')
await once(backup,'listening')
try{await isolated('fixed',verify,{suite:'mod01',retrieval:'ranked',fallbackPort:backup.address().port})}
finally{backup.close();backup.closeAllConnections()}
