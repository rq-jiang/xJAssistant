import { readFileSync,writeFileSync,existsSync } from 'node:fs'
import { resolve } from 'node:path'
import { createHash } from 'node:crypto'
import assert from 'node:assert/strict'
import { samples,snapshot } from './samples.mjs'

const folder=resolve(import.meta.dirname,'../../docs/versions/v1.1')
const [warm,reuse,cold]=process.argv.slice(2)
const file=name=>resolve(folder,name)
const reviewFile=file('review.json')
const ratings=existsSync(reviewFile) ? JSON.parse(readFileSync(reviewFile,'utf8')) : {}
assert.ok(ratings && typeof ratings==='object' && !Array.isArray(ratings),'判分文件应为按复核编号索引的对象')
const env=name=>JSON.parse(readFileSync(file('evidence/'+name+'.jsonl'),'utf8').split('\n')[0])
const machine=env('warm-'+warm)
const current=[warm,reuse,cold].join('/')==='rel042dcf7ea4e67a/rel040b9ca967f626/rel04457fb7bfd1a2'
const reviews={}, lines=['# REL-04 真实模型基线','',
  '[离线人工复核页](review.html) · [标注与资料](../../../verification/v1.1/samples.mjs) · [复跑入口](../../../verification/v1.1/README.md)','',
  '本地实测采用 '+machine.model+'、'+machine.memory/2**30+' GiB，'+machine.models.map(m=>m[0]).join(' 与 ')+'，并发 '+machine.concurrency+'、Top K '+machine.k+'、最低分 '+machine.minScore+'、语义阈值 '+machine.threshold+'。每组链接旁的提交号为执行时工作树 HEAD。'+(current?'本轮使用同一套启用 V10 的应用与网关包（运行时代码 22fc1b4），不含随后增加的心跳缺口和回退开关。':''),'',
  '题集共 36 个不同问题，重复三轮。Hit@6 按标注章节计算，不能据此推断回答准确率。仅 9 章合成资料，本结果不代表真实知识库和并发容量。','',
  '按题号固定顺序执行。只有正常组的目标轮计入召回和拒答，预热与前置对话单列在原始明细中。复用组按实际调用与命中计数分类。毫秒计时从发起请求至首个非空增量和 done。','']
function ratio(n,d) {
  return d ? n+'/'+d+'（'+(100*n/d).toFixed(1)+'%）' : '0/0（不可计算）'
}
function stats(values) {
  const a=values.sort((a,b)=>a-b)
  if (!a.length) return '—'
  const mid=(a[Math.floor((a.length-1)/2)]+a[Math.floor(a.length/2)])/2
  return mid.toFixed(2)+(a.length>=20?' / '+a[Math.ceil(.95*a.length)-1]:'，原值 '+a.join('、'))
}
function review(sample,row,map) {
  const evidence=row.refs.map(r=>[map.chunks[r.chunk].section,r.excerpt])
  const item={question:sample.question,history:sample.history,previous:row.previous?.text,
    answer:row.text,evidence,required:sample.required,forbidden:sample.forbidden,
    allowed:sample.evidence,reason:sample.reason}
  const key=createHash('sha256').update(JSON.stringify(item)).digest('hex').slice(0,16)
  const grade=ratings[key]
  if (Object.hasOwn(ratings,key)) {
    assert.ok(grade && typeof grade.reason==="string",key)
    assert.ok(grade.reason?.trim() && Number.isInteger(grade.facts) && grade.facts>=0 &&
      Number.isInteger(grade.supported) && grade.supported>=0 && grade.supported<=grade.facts &&
      typeof grade.correct==='boolean' && typeof grade.refused==='boolean',key)
    for (const field of ['missing','prohibited'])
      assert.ok(grade[field]===undefined || typeof grade[field]==='boolean',key)
    assert.ok(!grade.correct || (!grade.missing && !grade.prohibited && grade.refused===sample.refuse),key)
  }
  reviews[key] ??= {...item,traces:[],grade:grade ?? null}
  reviews[key].traces.push(row.trace)
  return grade
}
function report(group,name) {
  assert.match(name,/^rel04[0-9a-f]{12}$/)
  const path='evidence/'+group+'-'+name+'.jsonl'
  const [meta,map,...all]=readFileSync(file(path),'utf8').trim().split('\n').map(x=>JSON.parse(x))
  assert.equal(meta.group,group)
  assert.equal(meta.snapshot,snapshot)
  assert.equal(meta.run,name)
  for (const key of ['models','model','memory','ollama','temperature','think','maxTokens','k','minScore','threshold','concurrency','diagnostics'])
    assert.deepEqual(meta[key],machine[key],key)
  assert.equal(meta.cache,group==='reuse')
  const rows=all.filter(r=>r.type==='result' && r.round>0)
  const n={warm:36,reuse:30,cold:1}[group]
  assert.equal(rows.length,3*n)
  for (const round of [1,2,3]) {
    assert.equal(all.find(r=>r.type==='round' && r.round===round)?.current,map.version)
    const set=rows.filter(r=>r.round===round)
    assert.equal(set.length,n)
    assert.equal(new Set(set.map(r=>r.id+'-'+r.step)).size,n)
  }
  lines.push('## '+({warm:'正常推理',reuse:'答案复用',cold:'独立冷启动'}[group]),
    '', '[原始明细]('+path+') · '+meta.commit.slice(0,7)+' · '+rows.length+' 次 · Ollama '+meta.ollama,'')
  const failures=rows.filter(r=>r.error)
  lines.push('失败 '+failures.length+' 次，其中收到首段后失败 '+failures.filter(r=>r.first!=null).length+' 次。')
  for (const f of failures) lines.push('- '+f.id+' 第 '+f.round+' 轮 '+f.error+'，追踪号 '+(f.trace||f.previous?.trace||'未知'))
  lines.push('','| 路径 | 成功 / 尝试 | 首段中位数 / P95（ms） | 总耗时中位数 / P95（ms） |','|---|---:|---|---|')
  for (const [route,groupRows] of Object.entries(Object.groupBy(rows,r=>r.path||'失败'))) {
    const ok=groupRows.filter(r=>!r.error)
    lines.push('| '+route+' | '+ok.length+' / '+groupRows.length+' | '+stats(ok.map(r=>r.first).filter(Number.isFinite))+' | '+stats(ok.map(r=>r.total))+' |')
  }
  lines.push('')
  for (const row of rows) {
    row.sample=samples.find(s=>s.id===row.id)
    if (row.error) continue
    assert.ok(row.refs.length<=6 && row.refs.every(r=>r.doc===map.documentId && map.chunks[r.chunk].text.startsWith(r.excerpt)))
    row.hit6=row.refs.some(r=>row.sample.evidence.some(e=>map.chunks[r.chunk].section===e.section))
    if (group==='warm' || group==='reuse' && (row.hit || row.step==='seed')) row.grade=review(row.sample,row,map)
  }
  if (group==='warm') {
    lines.push('| 轮次 | Hit@6 | 检索未知 | 应拒答 |','|---|---:|---:|---:|')
    for (const round of [1,2,3,0]) {
      const current=rows.filter(r=>!round || r.round===round)
      const answer=current.filter(r=>!r.sample.refuse)
      const known=answer.filter(r=>r.hit6!=null)
      lines.push('| '+(round||'合计')+' | '+ratio(known.filter(r=>r.hit6).length,known.length)+' | '+(answer.length-known.length)+' | '+(current.length-answer.length)+' |')
    }
    lines.push('','每题允许一个章节，按同版文档与章节映射计数。金额章节实际摘录中的小数换行保留，章节命中不代表数字完整。')
    const missing=rows.filter(r=>!r.sample.refuse && r.hit6===false)
    lines.push(missing.length?'未召回的题号与轮次为 '+missing.map(r=>r.id+' / '+r.round).join('，')+'。':'所有可评的应答题都召回了标注章节。')
    const answered=rows.filter(r=>!r.sample.refuse && !r.error)
    const unknown=rows.filter(r=>r.sample.refuse)
    const sum=k=>answered.reduce((a,r)=>a+r.grade[k],0)
    lines.push('','引用支持率 '+(answered.every(r=>r.grade)?ratio(sum('supported'),sum('facts')):'待人工逐条核对事实与来源')+'。')
    lines.push('无依据拒答率 '+(unknown.every(r=>r.error||r.grade)?ratio(unknown.filter(r=>r.grade?.refused && r.grade.correct).length,unknown.length):'待人工核对 '+unknown.length+' 次，失败也保留在分母')+'。')
    lines.push('','| 人工判分项 | 已确认次数 | 已判 / 可判 |','|---|---:|---:|')
    for (const [label,key] of [['应答题误拒','refused'],['缺失必需要点','missing'],['出现禁止结论','prohibited']]) {
      const graded=answered.filter(r=>typeof r.grade?.[key]==='boolean')
      lines.push('| '+label+' | '+(graded.length ? graded.filter(r=>r.grade[key]).length : '待判')+' | '+graded.length+' / '+answered.length+' |')
    }
    const noEvidence=unknown.filter(r=>!r.error && r.path==='noEvidence').length
    const generated=unknown.filter(r=>!r.error && r.path==='generation').length
    lines.push('','应拒答题中，检索为空 '+noEvidence+' 次，进入生成 '+generated+' 次。后者是否主动拒答以人工判分为准。')
    const flags=answered.filter(r=>r.sample.required.some(k=>!r.text.includes(k)) ||
      !/\[\d+\]/.test(r.text) || [...r.text.matchAll(/\[(\d+)\]/g)].some(m=>+m[1]<1||+m[1]>r.refs.length))
    lines.push('','规则提示（必需要点未逐字出现、无编号或编号越界，仅供复核）共 '+flags.length+' 次。'+flags.map(r=>r.id+' / '+r.round).join('，'))
  } else if (group==='reuse') {
    for (const route of ['exact','semantic']) {
      const actual=rows.filter(r=>r.path===route && !r.error)
      const count=actual.filter(r=>!r.grade).length
      lines.push('- '+route+' 实际命中 '+actual.length+' 次，错误复用率 '+(count?'待复核 '+count+' 次':ratio(actual.filter(r=>!r.grade.correct).length,actual.length)))
    }
    const probes=rows.filter(r=>r.step!=='seed')
    lines.push('- 预置 '+(rows.length-probes.length)+' 次，后续探测命中 '+ratio(probes.filter(r=>r.hit).length,probes.length))
  } else lines.push('各次总耗时（执行顺序）为 '+rows.map(r=>r.total??r.error).join('、')+'。每次在独立服务确认两个模型均未驻留。')
  lines.push('')
}
report('warm',warm)
report('reuse',reuse)
report('cold',cold)
for (const key of Object.keys(ratings)) assert.ok(Object.hasOwn(reviews,key),'未知复核编号 '+key)
const pending=Object.values(reviews).filter(v=>!v.grade || v.grade.missing===undefined || v.grade.prohibited===undefined)
lines.push('## 人工复核','', '相同问题、前序回答、输出和引用按内容合并为 '+Object.keys(reviews).length+' 组，待判 '+pending.length+' 组。每组保留所有关联追踪号，统计仍逐轮计数。见[判分明细](review-items.json)。','')
writeFileSync(file('baseline.md'),lines.join('\n'))
writeFileSync(file('review-items.json'),JSON.stringify(reviews,null,2)+'\n')
