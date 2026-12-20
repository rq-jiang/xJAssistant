import assert from 'node:assert/strict'
import { isolated, until } from './environment.mjs'
import { clients } from './session.mjs'

async function verify(env) {
  const { sql, broker, rabbit, proxy } = env
  const { api, admin, user, docs, upload, status, jobPath, wait, publish, ask } = await clients(env)
  const queue = () => broker('queues/%2F/knowledge.ingestion')
  async function idle() {
    await until(async () => {
      try {
        const q = await queue()
        return q.consumers > 0 && q.messages === 0
      } catch { return false }
    })
  }
  const events = job => JSON.parse(sql(`select json_agg(e order by "createdAt") from
    (select event_id as "eventId",job_id as "jobId",event_type as "eventType",
    to_char(created_at at time zone 'UTC','YYYY-MM-DD"T"HH24:MI:SS.US"Z"') as "createdAt",
    attempt_count,published_at is not null as sent,last_error is not null as failed
    from knowledge_outbox_event where job_id='${job.id}') e`))
  const chunks = job => sql(`select c.chunk_index,c.id,e.model_key,vector_dims(e.embedding),vector_norm(e.embedding)>0,md5(e.embedding::text)
    from knowledge_chunk c left join knowledge_chunk_embedding e on e.chunk_id=c.id
    where c.document_version_id='${job.documentVersionId}' order by c.chunk_index`).split('\n')
  const version = job => sql(`select status from knowledge_document_version where id='${job.documentVersionId}'`)
  await idle()
  rabbit('stop_app')
  let v1, event
  try {
    v1 = await upload('# 旧制度\n\n差旅报销使用蓝色审批单。')
    await until(() => {
      ;[event] = events(v1)
      return event.failed && !event.sent
    })
    assert.equal((await status(v1)).attemptCount,0)
  } finally { rabbit('start_app') }
  await idle()
  assert.equal((await wait(v1)).attemptCount,1)
  const [sent] = events(v1)
  assert.equal(sent.eventId,event.eventId)
  assert.ok(sent.sent && sent.attempt_count > event.attempt_count)
  assert.equal(version(v1),'READY')
  const [doc] = await api(docs,admin)
  await publish(doc.id,v1)
  let attempts = 0
  proxy.control.failBatch = () => ++attempts === 1
  const transient = await upload('# 临时故障\n\n合成测试文档。')
  assert.equal((await wait(transient)).attemptCount,2)
  assert.equal(attempts,2)
  assert.equal(events(transient)[0].attempt_count,1)
  console.log('02-A PASS', { event:sent.eventId, deliveries:sent.attempt_count, attempts })
  await idle()
  await until(async () => (await queue()).message_stats?.ack >= 2)
  const before = (await queue()).message_stats
  const snapshot = chunks(v1)
  const { eventId, jobId, eventType, createdAt } = sent
  const result = await broker('exchanges/%2F/knowledge.events/publish',{
    routing_key:'knowledge.ingestion.requested', payload_encoding:'string',
    properties:{ message_id:eventId, content_type:'application/json',delivery_mode:2,timestamp:Math.floor(Date.parse(createdAt)/1000) },
    payload:JSON.stringify({ eventId,jobId,eventType,createdAt })
  })
  assert.equal(result.routed,true)
  await until(async () => {
    const stats = (await queue()).message_stats
    return stats.ack === before.ack+1 && stats.deliver === before.deliver+1
  })
  assert.deepEqual(chunks(v1),snapshot)
  assert.equal((await status(v1)).attemptCount,1)
  console.log('02-B PASS', { ack:before.ack+1, delivered:before.deliver+1 })
  const jobs = [transient]
  for (const n of [2,3]) {
    const job = await upload('# 租约演练\n\n任务 ' + n)
    await wait(job)
    jobs.push(job)
  }
  await idle()
  await until(async () => (await queue()).message_stats.ack >= before.ack+3)
  sql('begin;'+jobs.map((job,i) => `
    update knowledge_document_version set status='PROCESSING',processed_at=null where id='${job.documentVersionId}';
    update knowledge_ingestion_job set status='PROCESSING',finished_at=null,attempt_count=${[2,2,5][i]},
      lease_until=now()+interval '${i===0 ? 600 : -1} seconds' where id='${job.id}';`).join('')+'commit;')
  const [active, expired, exhausted] = jobs
  assert.equal((await wait(expired)).attemptCount,3)
  assert.equal(version(expired),'READY')
  assert.equal(events(expired).length,2)
  assert.ok(events(expired).some(e => e.eventType.includes('RECOVERY') && e.sent))
  assert.ok((await wait(exhausted,'FAILED')).lastError)
  assert.equal(version(exhausted),'FAILED')
  assert.equal(events(exhausted).length,1)
  assert.equal((await status(active)).status,'PROCESSING')
  assert.equal((await status(active)).attemptCount,2)
  assert.equal(events(active).length,1)
  console.log('02-C PASS',jobs.map(j => j.id))
  const batches = []
  proxy.control.failBatch = input => {
    batches.push(input.length)
    return batches.length % 3 === 0
  }
  const v2 = await upload(Array.from({length:33},(_,i) => '# 章节'+i+'\n\n差旅报销使用绿色审批单。').join('\n\n'),doc.id)
  assert.equal((await wait(v2,'FAILED')).attemptCount,5)
  assert.deepEqual(batches,Array(5).fill([16,16,1]).flat())
  assert.equal(chunks(v2).length,32)
  assert.equal(version(v2),'FAILED')
  await publish(doc.id,v2,admin,400)
  proxy.control.failBatch = null
  proxy.control.fault = 'complete'
  async function visible(color,job) {
    assert.equal(sql(`select published_version_id from knowledge_document where id='${doc.id}'`),job.documentVersionId)
    for (const q of ['蓝色','绿色']) {
      const { messages } = await ask('差旅报销是否用'+q+'审批单？')
      const refs = messages.at(-1).citations
      assert.ok(refs.length && refs.every(r => r.documentId === doc.id && r.excerpt.includes(color)))
    }
  }
  await visible('蓝色',v1)
  console.log('02-D PASS',v2.id,batches)
  const retry = (who,code) => api(jobPath(v2.id)+'/retry',who,{},code)
  await retry(user,403)
  const next = await retry(admin,202)
  assert.notEqual(next.id,v2.id)
  assert.equal(next.documentVersionId,v2.documentVersionId)
  await retry(admin,400)
  await wait(next)
  assert.equal((await status(v2)).status,'FAILED')
  assert.equal(version(next),'READY')
  const rows = chunks(next)
  assert.equal(rows.length,33)
  rows.forEach((row,i) => {
    const [index,id,model,dims,valid] = row.split('|')
    assert.ok(Number(index)===i && id && model==='ollama:bge-m3' && dims==='1024' && valid==='t')
  })
  await publish(doc.id,next,user,403)
  await visible('蓝色',v1)
  await publish(doc.id,next)
  await visible('绿色',next)
  assert.equal(version(next),'PUBLISHED')
  console.log('02-E PASS',next.id,rows.length)
  const history = async job => (await api('/admin/diagnostics/events?jobId='+job.id,admin)).items.reverse()
  await until(async () => (await history(next)).length > 0)
  const failed = await history(v2)
  assert.deepEqual(failed.map(e => [e.attempt,e.level]),[1,2,3,4,5].map(i => [i,i===5?'ERROR':'WARN']))
  assert.ok(failed.every(e => e.code==='EMBEDDING_TIMEOUT' && e.traceId && e.traceId===failed[0].traceId && e.eventId))
  const [recovered] = await history(next)
  assert.equal(recovered.code,'RECOVERED')
  const detail = await api('/admin/diagnostics/events/'+recovered.occurrenceId,admin)
  assert.equal(detail.parentJobId,v2.id)
  assert.notEqual(detail.traceId,failed[0].traceId)
  assert.deepEqual((await history(v1)).map(e=>e.code),['OUTBOX_FAILED','RECOVERED'])
  assert.deepEqual((await history(transient)).map(e=>e.code),['EMBEDDING_TIMEOUT','RECOVERED'])
  assert.deepEqual((await history(expired)).map(e=>e.code),['LEASE_EXPIRED','RECOVERED'])
  assert.deepEqual((await history(exhausted)).map(e=>e.code),['LEASE_EXPIRED'])
  console.log('05 history PASS',failed[0].traceId,detail.traceId)
}
await isolated('fixed',verify,{cache:false,suite:'rel02'})
