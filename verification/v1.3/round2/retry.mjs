import assert from 'node:assert/strict'
import {readdirSync,readFileSync} from 'node:fs'

const dir=new URL('../../../docs/versions/v1.3/round2/evidence/',import.meta.url)
function find(prefix){
  return readdirSync(dir).filter(n=>n.startsWith(prefix+'-') && n.endsWith('.jsonl'))
}
function read(prefix){
  const names=find(prefix)
  assert.equal(names.length,1,prefix)
  return readFileSync(new URL(names[0],dir),'utf8').trim().split('\n').map(JSON.parse)
}
export function pending(mode,config) {
  assert.equal(find('retry-'+mode).length,0,'retry already recorded')
  const [header,warm,...rows]=read('formal-'+mode)
  assert.equal(header.mode,mode)
  assert.deepEqual(header.config,config)
  assert.equal(warm.round,0)
  assert.equal(rows.length,180)
  const failures=rows.filter(r=>r.error)
  assert.ok(failures.length)
  return failures
}
export function repair(header,rows) {
  const prefix='retry-'+header.mode
  const [extra,warm,...retries]=read(prefix)
  assert.equal(extra.mode,header.mode)
  assert.equal(extra.stage,'retry')
  assert.equal(warm.round,0)
  assert.deepEqual(extra.config,header.config)
  const contents=h=>h.chunks.map(({index,section,text})=>[index,section,text])
  assert.deepEqual(contents(extra),contents(header))
  const issues=[]
  for(const [i,r] of rows.entries()){
    if(!r.error) continue
    const replacement=retries.shift()
    assert.ok(replacement && !replacement.error && replacement.tokens!=null)
    for(const k of ['id','round','question']) assert.equal(replacement[k],r[k])
    assert.equal(replacement.previous?.question,r.previous?.question)
    assert.notEqual(replacement.trace,r.trace)
    issues.push(r.id+'#'+r.round+' '+r.error+' '+r.trace+' → '+replacement.trace)
    rows[i]=replacement
  }
  assert.equal(retries.length,0)
  return {file:find(prefix)[0],issues}
}
