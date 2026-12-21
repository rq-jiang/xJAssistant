import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { isolated,until } from '../v1.1/environment.mjs'
import { clients } from '../v1.1/session.mjs'
import { document } from '../v1.1/samples.mjs'

async function verify(env){
  const {proxy,sql}=env
  const {api,admin,docs,upload,wait,publish,ask}=await clients(env)
  // Separate the two topics so a prior cache hit cannot bypass SQL fault injection.
  proxy.control.vector=text=>[...(/电脑|设备借用/.test(text)?[0,1]:[1,0]),...Array(1022).fill(0)]
  const job=await upload(document)
  await wait(job)
  const [doc]=await api(docs,admin)
  await publish(doc.id,job)
  const question='差旅报销需要什么材料？'
  const pending=ask(question)
  await until(()=>proxy.control.requests.length===1)
  const next=await upload(document.replaceAll('蓝色','绿色'),doc.id)
  await wait(next)
  await publish(doc.id,next)
  proxy.resume()
  const source=answer=>answer.messages.at(-1).citations[0]
  assert.equal(source(await pending).documentVersionId,job.documentVersionId)
  assert.equal(source(await ask(question)).documentVersionId,next.documentVersionId)
  assert.match(JSON.stringify(proxy.control.requests.at(-1)),/绿色/)
  console.log('publication during generation PASS')

  // Disposable test database only. Delay exclusively the SQL branch with SET LOCAL.
  const cached=()=>sql('select count(*) from rag_answer_cache')
  const before=cached()
  sql(`ALTER TABLE knowledge_chunk RENAME TO fixture_chunk;
       CREATE VIEW knowledge_chunk AS SELECT id,tenant_id,document_version_id,section_path,chunk_index,
         CASE WHEN current_setting('statement_timeout')='300ms'
         THEN (SELECT content FROM pg_sleep(1)) ELSE content END AS content FROM fixture_chunk`)
  try{
    const result=await ask('借用电脑归还地点在哪里？')
    assert.match(source(result).sectionPath,/IT-08/)
    assert.equal(cached(),before)
    assert.match(readFileSync(env.dir+'/app.log','utf8'),/path=lexical_timeout/)
    const previous=proxy.calls.chat
    await ask('ZZ-999 有什么要求？')
    assert.equal(proxy.calls.chat,previous)
    console.log('lexical timeout rollback, code guard and no cache write PASS')
  }finally{
    sql('DROP VIEW knowledge_chunk; ALTER TABLE fixture_chunk RENAME TO knowledge_chunk')
  }
}
await isolated('fixed',verify,{suite:'ret05',retrieval:'ranked'})
