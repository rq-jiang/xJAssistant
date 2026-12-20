import assert from 'node:assert/strict'
import { isolated, until } from './environment.mjs'
import { clients } from './session.mjs'

const first = '差旅报销需要什么材料？'
const rewrite = '差旅报销需要哪些材料？'
const policy = `# 差旅制度

差旅报销需要发票和蓝色审批单。已审批的差旅费可以报销，未审批的差旅费不可以报销。
1.5 万元由主管审批，15 万元由总经理审批。
北京住宿标准为每天五百元，南京住宿标准为每天三百元。`

async function verify(env) {
  const { sql, proxy, mode } = env
  const { control, calls } = proxy
  const { api, admin, docs, upload, wait, publish, ask } = await clients(env)
  const revision = () => Number(sql('select revision from tenant_knowledge_revision'))
  const snapshot = () => sql('select id,hit_count from rag_answer_cache order by id')
  const hits = () => Number(sql('select coalesce(sum(hit_count),0) from rag_answer_cache'))
  let id
  async function stage(text) {
    const job = await upload(text,id)
    await wait(job)
    id ??= (await api(docs,admin))[0].id
    return job
  }
  async function run(q,expected,session) {
    const before = { ...calls, hits:hits() }
    const result = await ask(q,session)
    const counts = [calls.embed-before.embed,calls.chat-before.chat,hits()-before.hits]
    const answer = result.messages.at(-1)
    console.log(q,counts,answer.content,answer.citations.map(c => c.chunkIndex))
    if (expected) assert.deepEqual(counts,expected)
    else assert.ok(counts[0] === 1 && counts[1]+counts[2] === 1)
    return result
  }
  control.fault = 'complete'
  control.vector = text => [text.includes('宠物') ? 0 : 1,text.includes('宠物') ? 1 : 0,...Array(1022).fill(0)]
  const v1 = await stage(policy)
  await publish(id,v1)
  const initial = await run(first,[1,1,0])
  const original = initial.messages[1]
  assert.ok(original.citations.length)
  const compare = answer => {
    assert.equal(answer.content,original.content)
    assert.deepEqual(answer.citations,original.citations)
  }
  compare((await run(first,[0,0,1])).messages[1])
  const semantic = await run(rewrite,mode === 'fixed' ? [1,0,1] : null)
  if (hits() === 2) compare(semantic.messages[1])
  console.log('03-A PASS',mode,snapshot())
  if (mode === 'real') {
    const pairs = [
      ['差旅费1.5万元由谁审批？','差旅费15万元由谁审批？'],
      ['已审批的差旅费可以报销吗？','未审批的差旅费可以报销吗？'],
      ['北京住宿标准是多少？','南京住宿标准是多少？']
    ]
    for (const pair of pairs) for (const [a,b] of [pair,[...pair].reverse()]) {
      await publish(id,await stage(policy))
      const one = await run(a,[1,1,0])
      const two = await run(b,/\d/.test(b) ? [1,1,0] : null)
      for (const result of [one,two]) assert.ok(result.messages[1].citations.length)
    }
    return
  }
  const prior = snapshot()
  await run('还要谁签字？',[1,1,0],initial)
  for (const q of ['1.5万','15万','15万','1.5万','制度 BX-07']) await run(q,[1,1,0])
  const empty = (await run('宠物托管费？',[1,0,0])).messages[1]
  assert.deepEqual(empty.citations,[])
  assert.match(empty.content,/没有找到足够可靠/)
  assert.equal(snapshot(),prior)
  console.log('03-B PASS')
  // Publish a clean revision so the controlled vector cannot hit the earlier group.
  await publish(id,await stage(policy))
  const next = await stage(policy.replace('蓝色','绿色'))
  const r = revision()
  const question = '审批单是什么颜色？'
  const count = calls.chat
  control.fault = 'pause'
  control.first = '蓝色'
  control.last = '审批单 [1]。'
  const pending = ask(question)
  try {
    await until(() => calls.chat > count)
    assert.match(control.requests.at(-1).at(-1).content,/蓝色审批单/)
    await publish(id,next)
    assert.equal(revision(),r+1)
    await publish(id,next)
    assert.equal(revision(),r+1)
  } finally { proxy.resume() }
  const old = (await pending).messages[1]
  assert.match(old.citations[0].excerpt,/蓝色/)
  assert.match(old.content,/蓝色/)
  assert.equal(sql('select count(*) from rag_answer_cache where knowledge_revision >= '+r),'0')
  control.fault = 'complete'
  control.first = '绿色'
  const fresh = (await run(question,[1,1,0])).messages[1]
  assert.match(fresh.citations[0].excerpt,/绿色/)
  assert.match(fresh.content,/绿色/)
  assert.equal(sql("select count(*) from rag_answer_cache where answer like '%绿色%' and knowledge_revision="+(r+1)),'1')
  console.log('03-C PASS',r,r+1,r+1)
}
for (const mode of process.argv[2] ? [process.argv[2]] : ['fixed','real'])
  await isolated(mode,verify,{suite:'rel03'})
