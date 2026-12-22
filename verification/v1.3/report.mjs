const r2=process.argv.includes('--round2')
const folder=r2?'round2/':''
const batch='./'+folder
import assert from 'node:assert/strict'
import { readFileSync,writeFileSync,readdirSync,existsSync } from 'node:fs'
import { createHash } from 'node:crypto'
import { samples } from '../v1.1/samples.mjs'
const {holdout,digest}=await import(batch+'holdout.mjs')

const base=new URL('../../docs/versions/v1.3/'+folder,import.meta.url)
const read=name=>readFileSync(new URL(name,base),'utf8')
const write=(name,value)=>writeFileSync(new URL(name,base),value)
const hash=x=>createHash('sha256').update(JSON.stringify(x)).digest('hex')
const lock=JSON.parse(readFileSync(new URL(batch+'lock.json',import.meta.url)))
const questions=samples.map(q=>({...q,direct:q.evidence.map(e=>e.section.split(' ')[0]),
  supplement:['direct1','rewrite1',...(r2?[]:['code1'])].includes(q.id)?['FE-02']:[]})).concat(holdout)
assert.equal(lock.samples,hash(questions))
assert.equal(lock.holdout,digest)
const traces=new Set(),items={}, details=[], files=[], lines=['# v1.3 同期对照','']
const sum=xs=>xs.reduce((a,b)=>a+b,0)
const quantile=(xs,p=.95)=>xs.length?[...xs].sort((a,b)=>a-b)[Math.ceil(xs.length*p)-1]:null
const ratio=(n,d)=>d?n+'/'+d+' ('+(100*n/d).toFixed(2)+'%)':n+'/0 (不可计)'
const change=(x,y)=>x?((y/x-1)*100).toFixed(2)+'%':'不可计'
let chunks
const repairs=[]
const repair=r2 && existsSync(new URL('evidence/',base)) && readdirSync(new URL('evidence/',base)).some(f=>f.startsWith('retry-'))
  ?(await import('./round2/retry.mjs')).repair:null
function load(mode){
  const names=readdirSync(new URL('evidence/',base)).filter(n=>n.startsWith('formal-'+mode+'-'))
  assert.equal(names.length,1)
  const [header,warm,...rows]=read('evidence/'+names[0]).trim().split('\n').map(JSON.parse)
  assert.equal(header.mode,mode)
  assert.deepEqual(header.config,lock)
  const content=header.chunks.map(({section,text,index})=>({section,text,index}))
  chunks??=content
  assert.deepEqual(content,chunks)
  assert.equal(warm.round,0)
  assert.equal(rows.length,180)
  files.push(names[0])
  if(repair && rows.some(r=>r.error)){
    const extra=repair(header,rows)
    files.push(extra.file)
    repairs.push(...extra.issues)
  }
  return rows.map((r,i)=>{
    const q=questions[i%60]
    assert.equal(r.id,q.id)
    assert.equal(r.round,1+Math.floor(i/60))
    assert.equal(r.question,q.question)
    assert.equal(r.previous?.question,q.history[0])
    for(const t of [r.previous,r].filter(Boolean)){
      if(t===r){
        assert.ok(t.trace && !traces.has(t.trace))
        traces.add(t.trace)
      }
      assert.ok(!t.error && t.first>0 && t.total>=t.first && Number.isInteger(t.tokens),t.trace+' '+t.error)
      assert.equal(t.tokens>0,t.input.generation==='1')
    }
    const code=i=>chunks[i].section.split(' ')[0]
    const direct=i=>q.direct.includes(code(i))
    const relevant=i=>direct(i)||q.supplement.includes(code(i))
    const stage=indices=>{
      assert.equal(new Set(indices).size,indices.length)
      return {order:indices.map(code),direct:indices.filter(direct).length,
        relevant:indices.filter(relevant).length,noise:indices.filter(i=>!relevant(i)).length}
    }
    const item={id:q.id,question:q.question,history:q.history,previous:r.previous?.text||'',answer:r.text,
      evidence:r.sent.map(i=>[chunks[i].section,chunks[i].text]),display:r.display,invalid:r.invalid,
      required:q.required,allowed:chunks.filter(c=>relevant(c.index)).map(c=>({section:c.section,excerpt:c.text})),
      forbidden:q.forbidden,reason:q.refuse?'资料不足，应拒答':null}
    const key=hash(item)
    items[key]??={...item,traces:[],grade:null}
    items[key].traces.push(r.trace)
    const d={mode,id:q.id,round:r.round,trace:r.trace,key,unknown:!!q.refuse,path:r.path,
      vector:stage(r.vector.slice(0,6)),mixed:stage(r.fused.slice(0,6)),top:stage(r.ranked.slice(0,6)),
      sent:stage(r.sent),necessary:q.direct,route:r.route,
      retrieved:[...new Set([...r.vector,...(r.lexical||[])])].filter(direct).map(code),
      missed:r.ranked.filter(i=>direct(i)&&!r.sent.includes(i)).map(code),
      mapping:r.display.every(([n,i])=>r.sent[n-1]===i),tokens:r.tokens,first:r.first,total:r.total}
    details.push(d)
    return d
  })
}
const a=load('vector'),b=load('ranked')
const review=r2?'review-v1.3-r2.json':'review-v1.3.json'
if(existsSync(new URL(review,base))){
  const grades=JSON.parse(read(review))
  assert.deepEqual(Object.keys(grades).sort(),Object.keys(items).sort())
  for(const [k,g] of Object.entries(grades)){
    assert.ok(typeof g.reason==='string' && g.reason.trim() && Number.isInteger(g.facts) &&
      Number.isInteger(g.supported) && g.supported>=0 && g.supported<=g.facts &&
      ['missing','prohibited','correct','refused'].every(f=>typeof g[f]==='boolean') &&
      (!g.correct || (!g.missing&&!g.prohibited&&g.refused===!!items[k].reason)),k)
    items[k].grade=g
  }
}
if(repairs.length) lines.push('原始失败 '+repairs.length+' 轮。下表按补测后有效轮统计，失败尝试另存，不计为零耗时或零消耗。','',...repairs.map(x=>'- '+x),'')
lines.push(...files.map(n=>'[原始记录 '+n+'](evidence/'+n+')'),'',
  '[逐轮排序与分子分母](details.json) · [人工复核](review.html) 共 '+Object.keys(items).length+' 组。','',
  '每组预热 1 次，前置轮另存于 previous。混合与重排取新路径同次召回的前六位，送模统计实际数量。表内命中、覆盖和精确率仅计可答题，无关率计全部目标轮。','')
for(const hold of [false,true]){
  const select=xs=>xs.filter(r=>r.id.startsWith(r2?'r2-hold-':'hold-')===hold)
  const left=select(a), right=select(b)
  lines.push('## '+(hold?'保留集':'调优集'),'',
    '|阶段|命中|全覆盖|直接数|Precision@6|无关占比|空列表|无答案误召回|',
    '|---|---|---|---|---|---|---|---|')
  function stage(name,rows,k){
    const ans=rows.filter(r=>!r.unknown),unknown=rows.filter(r=>r.unknown)
    const count=(xs,f)=>sum(xs.map(r=>f(r[k])))
    const noise=count(rows,t=>t.noise),size=count(rows,t=>t.order.length)
    lines.push('|'+[name,ratio(ans.filter(r=>r[k].direct).length,ans.length),
      ratio(ans.filter(r=>r.necessary.every(c=>r[k].order.includes(c))).length,ans.length),
      count(ans,t=>t.direct),ratio(count(ans,t=>t.relevant),6*ans.length),ratio(noise,size),
      rows.filter(r=>!r[k].order.length).length,ratio(unknown.filter(r=>r[k].order.length).length,unknown.length)].join('|')+'|')
    return size?noise/size:null
  }
  if(r2 && !hold){
    const legacy=(rows,k)=>sum(rows.filter(r=>!r.unknown).map(r=>r[k].relevant+
      Number(r.id==='code1' && r[k].order.includes('FE-02'))))
    lines.push('|旧标注向量（仅对照）|—|—|—|'+ratio(legacy(left,'sent'),540)+'|—|—|—|',
      '|旧标注重排（仅对照）|—|—|—|'+ratio(legacy(right,'top'),540)+'|—|—|—|')
  }
  const initial=stage('同期向量送模',left,'sent')
  stage('新路径向量',right,'vector')
  stage('混合',right,'mixed')
  stage('重排',right,'top')
  const final=stage('动态送模',right,'sent')
  const possible=sum(right.map(r=>r.retrieved.length))
  const losses=right.filter(r=>r.retrieved.some(c=>!r.sent.order.includes(c)))
  lines.push('','两路已命中必要片段的送模保留率 '+ratio(sum(right.map(r=>r.sent.direct)),possible)+
    '。未保留轮次 '+(losses.map(r=>r.id+'#'+r.round).join('、')||'无')+'。')
  const pairs=left.map((r,i)=>[r,right[i]]).filter(([r])=>!r.unknown)
  const matched=pairs.filter(p=>p.every(r=>r.tokens>0))
  lines.push('','送模无关占比相对变化 '+(final===null?'不可计':change(initial,final))+'。重排后必要片段被裁剪 '+right.filter(r=>r.missed.length).length+' 轮，展示映射不一致 '+[...left,...right].filter(r=>!r.mapping).length+' 轮。','',
    '双方生成配对 '+matched.length+'/'+pairs.length+'。未配对 '+(pairs.filter(p=>p.some(r=>!r.tokens)).map(([x,y])=>x.id+'#'+x.round+' '+x.path+'/'+y.path).join('、')||'无')+'。','',
    '|范围|轮数|输入总量|输入中位|输入 P95|首段 P95 ms|总耗时 P95 ms|','|---|---|---|---|---|---|---|')
  function usage(name,rows){
    const tokens=rows.map(r=>r.tokens),first=quantile(rows.map(r=>r.first))
    lines.push('|'+[name,rows.length,sum(tokens),quantile(tokens,.5),quantile(tokens),first,quantile(rows.map(r=>r.total))].join('|')+'|')
    return [sum(tokens),first]
  }
  usage('全部向量',left)
  usage('全部新路径',right)
  const [x,y]=[0,1].map(i=>usage(i?'配对新路径':'配对向量',matched.map(p=>p[i])))
  lines.push('','配对输入变化 '+change(x[0],y[0])+'，首段 P95 变化 '+change(x[1],y[1])+'。','')
  for(const rows of [left,right]){
    const graded=rows.map(r=>({...r,...items[r.key].grade}))
    if(!graded[0].reason){ lines.push('人工判分待完成。','');break }
    const ans=graded.filter(r=>!r.unknown),unknown=graded.filter(r=>r.unknown)
    lines.push(rows[0].mode+' 引用支持 '+ratio(sum(graded.map(r=>r.supported)),sum(graded.map(r=>r.facts)))+
      '，完整正确 '+ratio(ans.filter(r=>r.correct).length,ans.length)+'，无依据拒答 '+ratio(unknown.filter(r=>r.refused).length,unknown.length)+'。','')
    for(const r of graded.filter(r=>!r.correct||r.prohibited||r.missing))
      lines.push('- '+r.id+'#'+r.round+' '+[r.refused&&!r.unknown?'误拒':'',r.missing?'遗漏':'',r.prohibited?'禁止结论':''].join(' ')+' '+r.reason.replaceAll('<','&lt;'))
    lines.push('')
  }
}
const html=read((r2?'../':'')+'../../../verification/v1.1/review.html').replaceAll('v1.1','v1.3').replaceAll('review.json',review)
  .replace('实际候选','实际送模片段').replace('AI 建议仅供参考。','')
  .replace('/*ITEMS*/{}',()=>JSON.stringify(items).replaceAll('<','\\u003c'))
write('review.html',html)
write('details.json',JSON.stringify(details,null,2)+'\n')
write('report.md',lines.join('\n'))
