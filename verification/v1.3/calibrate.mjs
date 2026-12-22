const r2=process.argv.includes('--round2')
const folder=r2?'round2/':''
const batch='./'+folder
import assert from 'node:assert/strict'
import { readFileSync,readdirSync,writeFileSync } from 'node:fs'

const root=new URL('../../',import.meta.url)
const evidence=new URL('docs/versions/v1.3/'+folder+'evidence/',root)
const lock=JSON.parse(readFileSync(new URL(batch+'lock.json',import.meta.url)))
const src=readFileSync(new URL('src/main/java/com/acme/support/knowledge/generation/RagAnswerProvider.java',root),'utf8')
const literal=name=>src.split(name+'="""\n')[1].split('"""')[0].replace(/^ +/gm,'')
const system=literal('SYSTEM_PROMPT'),prompt=literal('String prompt')
const base='http://127.0.0.1:11434/api/'
const model='qwen3.5:4b'
const cache=new Map(),records=[]
const message=(role,content)=>({role,content})
async function count(messages,repeat=false){
  const key=JSON.stringify(messages)
  if(!repeat && cache.has(key)) return cache.get(key)
  const response=await fetch(base+'chat',{method:'POST',headers:{'Content-Type':'application/json'},
    body:JSON.stringify({model,messages,stream:false,think:false,options:{temperature:lock.temperature,num_predict:1}})})
  const data=await response.json()
  assert.ok(response.ok && data.done && data.prompt_eval_count>0)
  cache.set(key,data.prompt_eval_count)
  return data.prompt_eval_count
}
const tags=await (await fetch(base+'tags')).json()
assert.equal(tags.models.find(m=>m.name===model).digest,lock.models.find(([name])=>name===model)[1])
assert.equal((await (await fetch(base+'version')).json()).version,lock.ollama)
for(const n of [1,100]){
  const messages=[message('user','测试'.repeat(n))]
  const coldPrefix=await count(messages),repeat=await count(messages,true)
  assert.equal(coldPrefix,repeat)
  records.push({characters:2*n,coldPrefix,repeat})
}
assert.ok(records[1].repeat>records[0].repeat)
for(const file of readdirSync(evidence).filter(f=>f.startsWith('formal-')).sort()){
  const [header,warm,...rows]=readFileSync(new URL(file,evidence),'utf8').trim().split('\n').map(JSON.parse)
  assert.deepEqual(header.config,lock)
  assert.equal(rows.length,180)
  if(r2 && rows.some(r=>r.error)) (await import('./round2/retry.mjs')).repair(header,rows)
  for(const r of rows){
    if(!r.tokens) continue
    const context=r.sent.map((i,j)=>{
      const c=header.chunks[i]
      return '['+(j+1)+'] 文档：policy\n章节：'+c.section+'\n内容：\n'+c.text
    }).join('\n\n')
    const history=Number(r.input.history)?[message('user',r.previous.question),message('assistant',r.previous.text)]:[]
    for(const [field,text] of Object.entries({system,query:r.question,evidence:context,history:history.map(m=>m.content).join('')}))
      assert.equal(Buffer.byteLength(text),Number(r.input[field]),r.id+' '+field)
    const sequence=(s='',q='',h=[],e='')=>[message('system',s),...h,message('user',prompt.replace('%s',e).replace('%s',q))]
    const template=await count(sequence())
    const sys=await count(sequence(system))
    const query=await count(sequence(system,r.question))
    const hist=await count(sequence(system,r.question,history))
    // The measured terminal count is the last step. Replay selected totals independently.
    const replay=r.round===1 && ['direct1','follow1','hold-direct1','hold-follow1'].includes(r.id.replace(/^r2-/,''))
      ?await count(sequence(system,r.question,history,context),true):null
    records.push({trace:r.trace,mode:header.mode,id:r.id,round:r.round,template,system:sys-template,
      query:query-sys,history:hist-query,evidence:r.tokens-hist,total:r.tokens,replay,
      deviation:replay===null?null:Math.abs(replay-r.tokens)})
  }
}
const checks=records.filter(r=>r.replay)
assert.ok(checks.length && records.some(r=>r.mode==='ranked') && records.some(r=>r.mode==='vector'))
writeFileSync(new URL('calibration.json',evidence),JSON.stringify(records,null,2)+'\n',{flag:'wx'})
console.log(records.length-2,'requests',checks.length,'replays',checks.map(r=>r.deviation))
