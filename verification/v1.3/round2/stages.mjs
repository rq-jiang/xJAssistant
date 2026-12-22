import {readFileSync} from 'node:fs'
import {basename} from 'node:path'
import assert from 'node:assert/strict'
import {samples} from '../../v1.1/samples.mjs'
import {holdout as regression} from '../holdout.mjs'

console.log('# 第二轮阶段检查\n')
console.log('每题一轮，扩词融合、连续评分取同次检索前六位，覆盖取实际送模集合。仅比较处理阶段，无法单独归因每个特征。噪声计全部实际片段，必要命中仅计可答题。\n')
for(const [index,file] of process.argv.slice(2).entries()){
  if(index) console.log()
  const [h,warm,...rows]=readFileSync(file,'utf8').trim().split('\n').map(JSON.parse)
  assert.ok(['tune','regression'].includes(h.stage))
  const inputs=h.stage==='tune'?samples:regression
  assert.equal(rows.length,inputs.length)
  assert.equal(warm.round,0)
  const code=i=>h.chunks[i].section.split(' ')[0]
  console.log('## ['+h.stage+' '+h.run+'](evidence/'+basename(file)+')\n')
  console.log('|阶段|必要命中|相关片段|无关/实际|漏项|\n|---|---|---|---|---|')
  for(const key of ['vector','fused','ranked','sent']){
    let hit=0,related=0,size=0,n=0
    const missing=[]
    rows.forEach((r,i)=>{
      const q=inputs[i]
      assert.equal(r.id,q.id)
      assert.equal(r.question,q.question)
      assert.ok(!r.error && r.round===1)
      const list=r[key].slice(0,6).map(code)
      const direct=q.direct??q.evidence.map(e=>e.section.split(' ')[0])
      const allowed=[...direct,...(['direct1','rewrite1'].includes(r.id)?['FE-02']:[])]
      size+=list.length
      related+=list.filter(c=>allowed.includes(c)).length
      if(!q.refuse){
        n++
        if(direct.every(c=>list.includes(c))) hit++
        else missing.push(q.id)
      }
    })
    console.log('|'+[key,hit+'/'+n,related,(size-related)+'/'+size,missing.join('、')||'无'].join('|')+'|')
  }
  const generated=rows.filter(r=>r.tokens>0)
  console.log('\n生成 '+generated.length+'/'+rows.length+' 轮，输入 '+generated.reduce((n,r)=>n+r.tokens,0)+' Token。未生成轮次 '+(rows.filter(r=>!r.tokens).map(r=>r.id+' '+r.path).join('、')||'无')+'。')
}
