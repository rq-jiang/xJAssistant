// Exercise offline reporting without modifying any real evidence or grades.
import assert from 'node:assert/strict'
import { mkdtempSync, mkdirSync, cpSync, writeFileSync, readFileSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { spawnSync } from 'node:child_process'
import { samples } from '../v1.1/samples.mjs'
import { holdout as legacy } from './holdout.mjs'
import { createHash } from 'node:crypto'
const r2=process.argv.includes('--round2')
const holdout=r2?legacy.map(q=>({...q,id:'r2-'+q.id})):legacy
const hash=x=>createHash('sha256').update(JSON.stringify(x)).digest('hex')

const dir=mkdtempSync(join(tmpdir(),'ret-report-'))
try{
  const dest=join(dir,'docs/versions/v1.3',r2?'round2':'')
  mkdirSync(join(dest,'evidence'),{recursive:true})
  for(const file of ['v1.1/samples.mjs','v1.1/review.html','v1.3/holdout.mjs','v1.3/lock.json','v1.3/report.mjs'])
    cpSync(new URL('../'+file,import.meta.url),join(dir,'verification',file))
  const config=JSON.parse(readFileSync(new URL('./lock.json',import.meta.url)))
  if(r2){
    // Synthetic fixture uses only first-round examples, independent of sealed evaluation.
    const path=join(dir,'verification/v1.3/round2')
    mkdirSync(path)
    config.holdout=hash(holdout)
    config.samples=hash(samples.map(q=>({...q,direct:q.evidence.map(e=>e.section.split(' ')[0]),
      supplement:['direct1','rewrite1'].includes(q.id)?['FE-02']:[]})).concat(holdout))
    writeFileSync(join(path,'lock.json'),JSON.stringify(config))
    writeFileSync(join(path,'holdout.mjs'),'export const holdout='+JSON.stringify(holdout)+
      ',digest='+JSON.stringify(config.holdout))
  }
  const data=[]
  for(let round=1;round<=3;round++)for(const q of [...samples,...holdout]){
    data.push({round,id:q.id,question:q.question,previous:q.history.length?{question:q.history[0],tokens:1,
      input:{generation:'1'},first:1,total:2}:null,trace:q.id+round,first:1,total:2,text:'test',
      input:{generation:'1'},tokens:2,display:[[1,0]],vector:[0],fused:[0],ranked:[0],sent:[0]})
  }
  const save=(mode,rows)=>writeFileSync(join(dest,'evidence/formal-'+mode+'-test.jsonl'),
    [{mode,config,chunks:[{section:'BX-07 差旅报销',text:'test',index:0}]},{round:0},...rows].map(r=>JSON.stringify(r)).join('\n'))
  const run=()=>spawnSync(process.execPath,['verification/v1.3/report.mjs',...(r2?['--round2']:[])],{cwd:dir,encoding:'utf8'})
  save('vector',data)
  save('ranked',data.slice(1))
  assert.notEqual(run().status,0)
  save('ranked',data.map(r=>({...r,trace:'new'+r.trace})))
  const result=run()
  assert.equal(result.status,0,result.stderr)
  const details=JSON.parse(readFileSync(join(dest,'details.json')))
  assert.equal(details.length,360)
  assert.equal(details[0].sent.noise,0)
  const report=()=>readFileSync(join(dest,'report.md'),'utf8')
  assert.match(report(),/60\/60/)
  assert.match(report(),/90\/90/)
  if(r2) assert.match(report(),/旧标注重排/)
  const grade={facts:1,supported:1,reason:'test',correct:false,refused:false,missing:false,prohibited:false}
  const review=grades=>writeFileSync(join(dest,r2?'review-v1.3-r2.json':'review-v1.3.json'),JSON.stringify(grades))
  review({invalid:grade})
  assert.notEqual(run().status,0)
  review(Object.fromEntries(details.map(r=>[r.key,grade])))
  assert.equal(run().status,0)
  assert.match(report(),/108\/108/)
  console.log('report fixture PASS')
}finally{rmSync(dir,{recursive:true,force:true})}
