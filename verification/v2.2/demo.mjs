// Local learning only. The operator simulator runs outside the customer API.
import {randomBytes} from 'node:crypto'
import {createRequire} from 'node:module'
import {resolve} from 'node:path'
import {pathToFileURL} from 'node:url'
import {isolated} from '../v1.1/environment.mjs'
import {clients} from '../v1.1/session.mjs'
import {services} from './services.mjs'

const root=resolve(import.meta.dirname,'../../frontend')
const require=createRequire(resolve(root,'package.json'))
const {createServer}=await import(pathToFileURL(require.resolve('vite')))
const demo=await services()
const shutdown=Promise.withResolvers()
process.once('SIGTERM',shutdown.resolve)
process.once('SIGINT',shutdown.resolve)

async function serve(env){
  env.proxy.resume()
  const {api,upload,wait,publish,docs,admin}=await clients(env)
  const password=randomBytes(8).toString('hex')
  const {accessToken}=await api('/auth/register',null,{username:'demoalice',password},201)
  demo.bind(env.sql("select tenant_id||'/'||id from app_user where username='demoalice'"),true)
  const job=await upload('# 模拟退货制度\n\n签收后七天内可申请退货，具体以业务系统校验为准。')
  await wait(job)
  await publish((await api(docs,admin))[0].id,job)
  env.proxy.control.first='模拟制度规定签收后七天内可申请退货，具体以业务系统校验为准 [1]。'
  const s=await api('/sessions',accessToken,{},201)
  const prefix='/sessions/'+s.id
  if(!(await api(prefix+'/handoffs',accessToken)).write||
     !(await api(prefix+'/aftercare',accessToken)).write||
     !(await api(prefix+'/messages',accessToken,{content:'查询订单'})).messages.at(-1).content.includes('尾号'))
    throw Error('未通过订单、售后和工单联合检查')
  const server=await createServer({root,server:{host:'127.0.0.1',port:5174,proxy:{'/api':env.gateway}}})
  const timers=[]
  let index=0
  const actor=setInterval(()=>{
    while(index<demo.handoff.posts.length){
      const {requestId}=demo.handoff.posts[index++]
      timers.push(setTimeout(()=>demo.handoff.step(requestId,'TAKEN',2),15000),
        setTimeout(()=>demo.handoff.step(requestId,'RESOLVED',3),60000))
    }
  },500)
  try{
    await server.listen()
    console.log('模拟环境',server.resolvedUrls.local[0],'demoalice',password)
    console.log('模拟坐席约 15 秒接手、60 秒解决，点击查询工单进度核对。按 Ctrl+C 结束并清理本轮临时数据。')
    await shutdown.promise
  }finally{
    clearInterval(actor)
    timers.forEach(clearTimeout)
    await server.close()
  }
}
try{await isolated('fixed',serve,{...demo,agentPort:process.argv.includes('--agent')?11434:undefined,suite:'hof01',retrieval:'ranked'})}
finally{demo.close()}
