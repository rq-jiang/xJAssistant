import assert from 'node:assert/strict'
import { appendFileSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs'
import { once } from 'node:events'
import { execFileSync, spawn } from 'node:child_process'
import { resolve } from 'node:path'
import { homedir, loadavg, tmpdir, totalmem, release } from 'node:os'
import { createServer } from 'node:net'
import { isolated, until } from './environment.mjs'
import { clients } from './session.mjs'
import { document, samples, snapshot } from './samples.mjs'

const group=process.argv[2]
assert.ok(['warm','reuse','cold'].includes(group))
const selected=process.argv[3]
assert.ok(!selected || (group==='warm' && samples.some(s=>s.id===selected)))
const reuse=group==='reuse'
const output=resolve(import.meta.dirname,'../../docs/versions/v1.1/evidence')
const shell=(cmd,...args)=>execFileSync(cmd,args,{encoding:'utf8'}).trim()
const modelNames=['bge-m3:latest','qwen3.5:4b']
const local='http://127.0.0.1:11434'
async function resident(base=local) {
  const { models }=await (await fetch(base+'/api/ps')).json()
  return models.map(m=>m.name).filter(name=>modelNames.includes(name))
}

// A cold run owns a temporary loopback server and an isolated HOME. The user's
// running service is never stopped or sent unload requests.
async function cold(control,run) {
  const dir=mkdtempSync(resolve(tmpdir(),'rel04-ollama-'))
  const listener=createServer().listen(0,'127.0.0.1')
  await once(listener,'listening')
  const host='127.0.0.1:'+listener.address().port
  listener.close()
  await once(listener,'close')
  const service=spawn(process.env.VERIFY_OLLAMA || 'ollama',['serve'],{env:{ PATH:process.env.PATH,HOME:dir,OLLAMA_HOST:host,
    OLLAMA_MODELS:resolve(homedir(),'.ollama/models'),OLLAMA_NO_CLOUD:'1' },stdio:'ignore'})
  const stopped=once(service,'exit')
  try {
    const base='http://'+host
    await until(async()=>{
      assert.equal(service.exitCode,null)
      try { return (await fetch(base+'/api/tags')).ok } catch { return false }
    })
    assert.deepEqual(await resident(base),[])
    const actual=await (await fetch(base+'/api/version')).json()
    const expected=await (await fetch(local+'/api/version')).json()
    assert.equal(actual.version,expected.version,'冷启动服务版本不一致，请指定 VERIFY_OLLAMA')
    control.base=base
    await run()
  } finally {
    control.base=local
    service.kill()
    await stopped
    rmSync(dir,{recursive:true,force:true})
  }
}

async function evaluate(env) {
  const { run,gateway,sql,proxy }=env
  const { user,api,docs,admin,upload,wait,publish }=await clients(env)
  mkdirSync(output,{recursive:true})
  const file=resolve(output,group+'-'+run+'.jsonl')
  const log=row=>appendFileSync(file,JSON.stringify(row)+'\n')
  const localInfo=async path=>(await (await fetch(local+'/api/'+path)).json())
  const models=(await localInfo('tags')).models.filter(m=>modelNames.includes(m.name)).map(m=>[m.name,m.digest])
  assert.equal(models.length,2)
  log({type:'environment',run,group,selected,snapshot,models,commit:shell('git','rev-parse','HEAD'),
    ollama:(await localInfo('version')).version,model:shell('sysctl','-n','hw.model'),memory:totalmem(),
    system:release(),power:shell('pmset','-g','batt').split('\n')[0],load:loadavg(),node:process.version,
    concurrency:1,cache:reuse,diagnostics:true,k:6,minScore:0.35,threshold:0.96,temperature:0.2,think:false,maxTokens:512})
  const job=await upload(document)
  await wait(job)
  const [doc]=await api(docs,admin)
  await publish(doc.id,job)
  const pointer=()=>sql(`select published_version_id from knowledge_document where id='${doc.id}'`)
  const chunks=JSON.parse(sql(`select json_agg(json_build_object('chunk',chunk_index,'section',section_path,'text',content) order by chunk_index)
    from knowledge_chunk where document_version_id='${job.documentVersionId}'`))
  assert.equal(chunks.length,9)
  log({type:'snapshot',documentId:doc.id,version:job.documentVersionId,chunks})
  const session=()=>api('/sessions',user,{},201)
  const hits=()=>reuse?Number(sql('select coalesce(sum(hit_count),0) from rag_answer_cache')):0
  async function measure(s,round,step='target',pair=null) {
    const chat=await session()
    const row={ type:'result',id:s.id,round,step,pair,session:chat.id,load:loadavg() }
    async function send(question,record) {
      const before={...proxy.calls}
      const prior=hits()
      const t=performance.now()
      const elapsed=()=>Math.round((performance.now()-t)*100)/100
      let buffer='',done=false
      try {
        const response=await fetch(gateway+'/api/sessions/'+chat.id+'/messages/stream',{
          method:'POST',headers:{Authorization:'Bearer '+user,'Content-Type':'application/json'},
          body:JSON.stringify({content:question}),signal:AbortSignal.timeout(450000)
        })
        record.trace=response.headers.get('x-trace-id')
        if (!response.ok) throw new Error('HTTP_'+response.status)
        for await (const part of response.body.pipeThrough(new TextDecoderStream())) {
          buffer=(buffer+part).replaceAll('\r','')
          let boundary
          while ((boundary=buffer.indexOf('\n\n'))>=0) {
            const frame=buffer.slice(0,boundary)
            buffer=buffer.slice(boundary+2)
            if (!frame.includes('data:')) continue
            const payload=JSON.parse(frame.slice(frame.indexOf('data:')+5))
            if (frame.startsWith('event:error')) throw new Error(payload.code)
            if (frame.startsWith('event:delta') && payload.content.trim()) record.first ??= elapsed()
            if (frame.startsWith('event:done')) {
              record.total=elapsed()
              const answer=payload.messages.at(-1)
              record.text=answer.content
              record.refs=answer.citations.map(c=>({doc:c.documentId,chunk:c.chunkIndex,excerpt:c.excerpt}))
              done=true
            }
          }
        }
        if (!done) throw new Error('MISSING_DONE')
      } catch (e) {
        record.error=/^[A-Z_0-9]+$/.test(e.message)?e.message:e.name
        record.failedAt=elapsed()
      }
      record.embed=proxy.calls.embed-before.embed
      record.chat=proxy.calls.chat-before.chat
      record.hit=hits()-prior
      record.path=record.hit ? (record.embed?'semantic':'exact') :
        record.chat ? (reuse && /\d/.test(question)?'bypass':'generation') : 'noEvidence'
    }
    for (const q of s.history) {
      row.previous={}
      await send(q,row.previous)
      if (row.previous.error) { row.error='PRECONDITION'; break }
    }
    if (!row.error) await send(s.question,row)
    log(row)
    console.log(group,round,s.id,step,row.path,row.error || row.total)
    return row
  }
  if (group!=='cold') {
    const warm=await measure(samples[0],0,'warmup')
    assert.ok(!warm.error)
    assert.equal((await resident()).length,2)
  }
  for (let round=1;round<=3;round++) {
    assert.equal(pointer(),job.documentVersionId)
    if (group==='cold') await cold(proxy.control,()=>measure(samples[0],round))
    else if (!reuse) {
      for (const s of samples.filter(s=>!selected || selected===s.id)) await measure(s,round)
    } else {
      for (const s of samples.filter(s=>['direct','pair'].includes(s.category))) {
        // Only the dedicated, verified ephemeral project contains these generated answers.
        sql('delete from rag_answer_cache')
        const other=samples.find(o=>o.id===s.pair)
        await measure(s,round,'seed',s.id)
        if (s.category==='direct') await measure(s,round,'repeat',s.id)
        await measure(other,round,'variant',s.id)
      }
    }
    const current=pointer()
    log({type:'round',round,current})
    assert.equal(current,job.documentVersionId)
  }
}
await isolated('real',evaluate,{cache:reuse,suite:'rel04'})
