const r2=process.argv.includes('--round2')
const folder=r2?'round2/':''
const batch='./'+folder
// Freeze once before opening the holdout results. Release artifacts are never overwritten.
import { strict as assert } from 'node:assert'
import { readFileSync,writeFileSync } from 'node:fs'
import { createHash } from 'node:crypto'
import { snapshot,samples } from '../v1.1/samples.mjs'
const {holdout,digest}=await import(batch+'holdout.mjs')
const sha=x=>createHash('sha256').update(x).digest('hex')
assert.equal(digest,readFileSync(new URL(batch+'holdout.sha256',import.meta.url),'utf8').trim())
const models=(await (await fetch('http://127.0.0.1:11434/api/tags')).json()).models
  .filter(m=>['qwen3.5:4b','bge-m3:latest'].includes(m.name)).map(m=>[m.name,m.digest]).sort()
assert.equal(models.length,2)
const questions=samples.map(q=>({...q,direct:q.evidence.map(e=>e.section.split(' ')[0]),
  supplement:['direct1','rewrite1',...(r2?[]:['code1'])].includes(q.id)?['FE-02']:[]}))
const build=sha(readFileSync(new URL('../../target/enterprise-support-chat-0.1.0.jar',import.meta.url)))
const config={build,snapshot,models,ollama:(await (await fetch('http://127.0.0.1:11434/api/version')).json()).version,
  concurrency:1,temperature:0.2,topK:6,minScore:0.35,maxCandidates:12,chunkBudget:6,byteBound:1200,
  cache:false,think:false,maxTokens:512,holdout:digest,samples:sha(JSON.stringify([...questions,...holdout]))}
writeFileSync(new URL(batch+'lock.json',import.meta.url),JSON.stringify(config,null,2)+'\n',{flag:'wx'})
