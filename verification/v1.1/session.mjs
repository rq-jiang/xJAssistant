import assert from 'node:assert/strict'
import { until } from './environment.mjs'

export async function clients({ gateway, password }, suffix='', {publishToTenant=true}={}) {
  async function api(path, token, data, status = 200) {
    const form = data instanceof FormData
    const response = await fetch(gateway + '/api' + path, {
      method: data === undefined ? 'GET' : 'POST',
      headers: { ...(token && { Authorization: 'Bearer ' + token }),
        ...(!form && data && { 'Content-Type':'application/json' }) },
      body: form ? data : JSON.stringify(data), signal: AbortSignal.timeout(90000)
    })
    assert.equal(response.status, status, path + ' HTTP ' + response.status)
    if (status !== 204) return response.json()
  }
  const { accessToken: admin } = await api('/auth/login', null, { username:'verifyadmin', password })
  const register = async username => (await api('/auth/register',null,{ username,password },201)).accessToken
  const user = await register('verifyalice'+suffix)
  const other = await register('verifybob'+suffix)
  const base = '/admin/knowledge-bases'
  const kb = await api(base,admin,{ name:'测试制度'+suffix },201)
  if (publishToTenant) {
    // REL suites exercise shared material. V11 requires an explicit public grant.
    const path='/admin/access/libraries/'+kb.id
    const { revision }=await api(path,admin)
    const response=await fetch(gateway+'/api'+path,{method:'PUT',
      headers:{Authorization:'Bearer '+admin,'Content-Type':'application/json'},
      body:JSON.stringify({revision,visibility:'PUBLIC',subjectIds:[]})})
    assert.equal(response.status,200)
  }
  const docs = base + '/' + kb.id + '/documents'
  const upload = (text, docId) => {
    const form = new FormData()
    form.append('file',new Blob([text],{type:'text/markdown'}),'policy.md')
    return api(docId ? docs + '/' + docId + '/versions' : docs,admin,form,202)
  }
  const jobPath = id => '/admin/knowledge-ingestion-jobs/' + id
  const status = job => api(jobPath(job.id),admin)
  async function wait(job, expected = 'SUCCEEDED') {
    let result
    await until(async () => {
      result = await status(job)
      return ['FAILED','SUCCEEDED'].includes(result.status)
    },300000)
    assert.equal(result.status,expected)
    return result
  }
  const publish = (id,job,who = admin,code = 204) =>
    api(docs + '/' + id + '/versions/' + job.documentVersionId + '/publish',who,{},code)
  const ask = async (content,session) => {
    session ??= await api('/sessions',user,{},201)
    return api('/sessions/' + session.id + '/messages',user,{content})
  }
  return { api, admin, user, other, docs, upload, status, jobPath, wait, publish, ask }
}

export async function prepare(env) {
  const { sql } = env
  const { api, admin, user, other, docs } = await clients(env)
  const file = new FormData()
  file.append('file',new Blob(['# 差旅报销\n\n差旅报销需要提交发票和审批单。'], { type:'text/markdown' }), 'travel.md')
  const job = await api(docs,admin,file,202)
  await until(async () => {
    const result = await api('/admin/knowledge-ingestion-jobs/' + job.id,admin)
    assert.notEqual(result.status,'FAILED','入库失败 ' + result.stage)
    return result.status === 'SUCCEEDED'
  })
  const [doc] = await api(docs,admin)
  assert.equal(doc.latestVersionId, job.documentVersionId)
  await api(docs + '/' + doc.id + '/versions/' + job.documentVersionId + '/publish',admin,{},204)
  const session = await api('/sessions',user,{},201)
  assert.match(session.id,/^[a-f0-9-]{36}$/)
  const path = '/sessions/' + session.id
  await api(path,other,undefined,404)
  const read = () => api(path,user)
  assert.deepEqual((await read()).messages,[])
  const rows = () => JSON.parse(sql(`select coalesce(json_agg(json_build_object(
    'id',id,'content',content,'role',lower(role),'citations',citations_json::json,
    'failureCode',failure_code) order by created_at),'[]') from chat_message where session_id='${session.id}'`))
  assert.deepEqual(rows(),[])
  return { user, path, read, rows, doc }
}
