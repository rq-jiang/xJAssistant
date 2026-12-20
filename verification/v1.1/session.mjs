import assert from 'node:assert/strict'
import { until } from './environment.mjs'

export async function prepare({ gateway, password, sql }) {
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
  const user = await register('verifyalice')
  const other = await register('verifybob')
  const base = '/admin/knowledge-bases'
  const kb = await api(base,admin,{ name:'测试制度' },201)
  const docs = base + '/' + kb.id + '/documents'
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
