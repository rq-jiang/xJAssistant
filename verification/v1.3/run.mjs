const r2=process.argv.includes('--round2')
const folder=r2?'round2/':''
const batch='./'+folder
import { strict as assert } from 'node:assert'
import { appendFileSync, readFileSync, mkdirSync } from 'node:fs'
import { resolve } from 'node:path'
import { execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { isolated } from '../v1.1/environment.mjs'
import { clients } from '../v1.1/session.mjs'
import { document,samples,snapshot } from '../v1.1/samples.mjs'

const [stage,mode]=process.argv.slice(2)
assert.ok((['tune','formal'].includes(stage)||(r2 && ['regression','retry'].includes(stage))) && ['vector','ranked'].includes(mode))
const questions=samples.map(q=>({...q,direct:q.evidence.map(e=>e.section.split(' ')[0]),
  supplement:['direct1','rewrite1',...(r2?[]:['code1'])].includes(q.id)?['FE-02']:[]}))
const root=resolve(import.meta.dirname,'../..')
const jar=resolve(root,'target/enterprise-support-chat-0.1.0.jar')
const sha=data=>createHash('sha256').update(data).digest('hex')
const build=sha(readFileSync(jar))
const commit=execFileSync('git',['rev-parse','HEAD'],{cwd:root,encoding:'utf8'}).trim()
const local=async path=>(await fetch('http://127.0.0.1:11434/api/'+path)).json()
const models=(await local('tags')).models.filter(m=>['qwen3.5:4b','bge-m3:latest'].includes(m.name)).map(m=>[m.name,m.digest]).sort()
assert.equal(models.length,2)
const config={build,snapshot,models,ollama:(await local('version')).version,concurrency:1,temperature:0.2,topK:6,minScore:0.35,
  maxCandidates:12,chunkBudget:6,byteBound:1200,cache:false,think:false,maxTokens:512}
if(stage==='regression') {
  const {holdout}=await import('./holdout.mjs')
  questions.splice(0,questions.length,...holdout)
}
if(stage==='formal'||stage==='retry') {
  const {holdout,digest}=await import(batch+'holdout.mjs')
  assert.equal(digest,readFileSync(new URL(batch+'holdout.sha256',import.meta.url),'utf8').trim())
  questions.push(...holdout)
  config.holdout=digest
  config.samples=sha(JSON.stringify(questions))
  assert.deepEqual(config,JSON.parse(readFileSync(new URL(batch+'lock.json',import.meta.url),'utf8')))
}
const pending=stage==='retry'?(await import('./round2/retry.mjs')).pending(mode,config):[]
const output=resolve(root,'docs/versions/v1.3/'+folder+'evidence')
mkdirSync(output,{recursive:true})
async function evaluate(env) {
  const {gateway,sql,dir,run}=env
  const {user,admin,docs,api,upload,wait,publish}=await clients(env)
  const job=await upload(document)
  await wait(job)
  const [doc]=await api(docs,admin)
  await publish(doc.id,job)
  const chunks=JSON.parse(sql(`select json_agg(json_build_object('id',id,'section',section_path,'index',chunk_index,'text',content) order by chunk_index)
    from knowledge_chunk where document_version_id='${job.documentVersionId}'`))
  assert.equal(chunks.length,9)
  const byId=new Map(chunks.map(c=>[c.id,c]))
  const file=resolve(output,[stage,mode,run].join('-')+'.jsonl')
  const write=row=>appendFileSync(file,JSON.stringify(row)+'\n')
  console.log(file)
  write({type:'config',stage,mode,run,commit,config,chunks})
  const fields=line=>Object.fromEntries([...line.matchAll(/(\w+)=([^ ]*)/g)].map(([,k,v])=>[k,v]))
  function metrics(row) {
    const lines=readFileSync(dir+'/app.log','utf8').split('\n').filter(l=>l.includes('trace='+row.trace+' '))
    const retrieval=fields(lines.find(l=>l.includes('RET_EVAL'))||'')
    const usage=fields(lines.find(l=>l.includes('RET_USAGE'))||'')
    const input=fields(lines.find(l=>l.includes('RET_INPUT'))||'')
    row.path=input.path
    row.input=input
    row.tokens=input.generation==='0'?0:Number(usage.promptTokens)||null
    if(r2) row.breakdown=fields(lines.find(l=>l.includes('RET_SCORE'))||'').details||''
    row.route=retrieval.path
    for (const key of ['vector','lexical','fused','ranked','sent'])
      row[key]=(retrieval[key]||'').split(',').filter(Boolean).map(id=>byId.get(id).index)
  }
  async function send(session,question) {
    const row={question}
    const start=performance.now()
    const elapsed=()=>Math.round((performance.now()-start)*100)/100
    try {
      const response=await fetch(gateway+'/api/sessions/'+session+'/messages/stream',{
        method:'POST',headers:{Authorization:'Bearer '+user,'Content-Type':'application/json'},
        body:JSON.stringify({content:question}),signal:AbortSignal.timeout(450000)})
      row.trace=response.headers.get('x-trace-id')
      if(!response.ok) throw Error('HTTP_'+response.status)
      let buffer=''
      for await(const part of response.body.pipeThrough(new TextDecoderStream())) {
        buffer=(buffer+part).replaceAll('\r','')
        let n
        while((n=buffer.indexOf('\n\n'))>=0) {
          const frame=buffer.slice(0,n)
          buffer=buffer.slice(n+2)
          if(!frame.includes('data:')) continue
          const data=JSON.parse(frame.slice(frame.indexOf('data:')+5))
          if(frame.startsWith('event:error')) throw Error(data.code)
          if(frame.startsWith('event:delta') && data.content.trim()) row.first??=elapsed()
          if(frame.startsWith('event:done')) {
            row.total=elapsed()
            const m=data.messages.at(-1)
            row.text=m.content
            row.display=m.citations.map(c=>[c.sourceNumber,c.chunkIndex])
            row.invalid=!!m.unverifiedCitation
          }
        }
      }
      if(!row.total) throw Error('MISSING_DONE')
      metrics(row)
      if(!row.path || row.tokens===null) throw Error('MISSING_USAGE')
    } catch(e) { row.error=e.message }
    return row
  }
  async function measure(q,round) {
    const {id}=await api('/sessions',user,{},201)
    const previous=q.history.length?await send(id,q.history[0]):null
    const target=previous?.error?{error:'PRECONDITION'}:await send(id,q.question)
    write({id:q.id,round,previous,...target})
    if(!round || target.error) console.log(q.id,round,target.error||target.tokens,target.sent)
    if(!round) assert.ok(!target.error,target.error)
  }
  await measure(questions[0],0)
  const resident=async()=>new Set((await local('ps')).models.map(m=>m.name))
  if(!(await resident()).has('bge-m3:latest')){
    const warm=await fetch('http://127.0.0.1:11434/api/embed',{method:'POST',
      body:JSON.stringify({model:'bge-m3:latest',input:'预热',keep_alive:'10m'})})
    assert.ok(warm.ok)
    await warm.arrayBuffer()
  }
  const active=await resident()
  assert.ok(models.every(([name])=>active.has(name)),'both frozen models must be active')
  if(stage==='retry'){
    for(const failure of pending){
      const q=questions.find(x=>x.id===failure.id)
      assert.equal(q.question,failure.question)
      await measure(q,failure.round)
    }
    return
  }
  for(let round=1;round<=(stage==='formal'?3:1);round++) {
    assert.equal(sql("select published_version_id from knowledge_document where id='"+doc.id+"'"),job.documentVersionId)
    for(const q of questions) await measure(q,round)
    console.log('completed',round,questions.length)
  }
}
await isolated('real',evaluate,{suite:'ret07',cache:false,retrieval:mode})
