import {createHash,randomBytes} from 'node:crypto'
import {createServer} from 'node:http'
import {once} from 'node:events'
import {mock} from '../v2.1/mock.mjs'

const key=()=>randomBytes(32).toString('hex')
const alias=owner=>createHash('sha256').update('hof/'+owner).digest('hex')
const summaries={GENERAL:'客户请求人工协助',EVIDENCE:'请协助核实政策问题',
  DEPENDENCY:'请协助核查服务不可用',AFTERCARE:'请核对原售后申请状态'}

export async function services(){
  const aftercare=await mock()
  const accounts=new Map(),owners=new Map(),rows=new Map()
  const orderDemo={token:key(),fault:false}
  const handoff={read:key(),write:key(),fault:'',posts:[],queries:0,deleted:0,
    get count(){return [...rows.values()].filter(r=>r.ticketRef).length},
    step(id,state,version){
      const r=[...rows.values()].find(x=>x.payload.requestId===id)
      Object.assign(r,{state,remoteVersion:version,updatedAt:new Date().toISOString()})
    }}
  const bind=(owner,primary)=>{
    if(primary)aftercare.owner=owner
    owners.set(alias(owner),owner)
    const now=new Date().toISOString()
    const order=(id,status)=>({id:'ORD-'+id,status,created:now,updated:now})
    accounts.set(owner,primary?[...aftercare.rows.map(i=>order('55'+i.suffix,'已签收')),
      order('551111','已发货'),order('553333','待发货')]:[order('664444','已发货')])
  }
  const servers=[]
  async function listen(service,fn){
    const server=createServer(async(req,res)=>{
      const fail=(code=404)=>res.writeHead(code).end()
      const send=data=>res.writeHead(200,{'content-type':'application/json'}).end(JSON.stringify(data))
      try{await fn(req,res,send,fail)}catch{if(!res.headersSent)fail(400)}
    })
    servers.push(server)
    server.listen(0,'127.0.0.1')
    await once(server,'listening')
    service.port=server.address().port
  }
  await listen(orderDemo,(req,res,send,fail)=>{
    const owner=req.headers['x-tenant']+'/'+req.headers['x-user']
    const orders=accounts.get(owner)
    if(!orders||req.headers.authorization!=='Bearer '+orderDemo.token||req.method!=='GET')return fail()
    if(orderDemo.fault==='timeout')return
    if(orderDemo.fault==='owner')return send({owner:'wrong',orders})
    if(orderDemo.fault)return fail(503)
    if(req.url==='/orders')return send({owner,orders})
    const order=orders.find(o=>req.url==='/orders/'+o.id+'/shipments')
    if(!order)return fail()
    return send({owner,orderId:order.id,packages:[{number:1,node:order.status==='已签收'?'已签收':'运输中',updated:order.updated}]})
  })
  await listen(handoff,async(req,res,send,fail)=>{
    const subject=req.headers['x-subject'],owner=owners.get(subject)
    const token=req.method==='GET'?handoff.read:handoff.write
    if(!owner||req.headers.authorization!=='Bearer '+token)return fail()
    const fault=handoff.fault
    if(req.method==='POST'&&req.url==='/tickets'){
      let raw=''
      for await(const part of req)raw+=part
      const payload=JSON.parse(raw)
      handoff.posts.push(payload)
      const {requestId,category,reference,summary,template}=payload
      if(!Object.hasOwn(summaries,category)||summary!==summaries[category]||template!==1||
         !/^[a-f0-9-]{36}$/.test(requestId)||Object.keys(payload).length!==(reference?5:4)||
         (reference&&(category!=='AFTERCARE'||!aftercare.hasRequest(owner,reference))))return fail(400)
      // A synchronous critical section in the single-threaded synthetic server.
      const index=subject+'/'+requestId
      const prior=rows.get(index)
      if(prior)return JSON.stringify(prior.payload)===JSON.stringify(payload)?send(prior):fail(409)
      const rejected=fault==='reject'
      const result={subject,payload,ticketRef:rejected?null:'T-'+(10000001+handoff.count),
        state:rejected?'REJECTED':'ACCEPTED',remoteVersion:1,updatedAt:new Date().toISOString(),notCreated:rejected}
      rows.set(index,result)
      if(fault==='drop')return res.destroy()
      if(fault==='timeout')return
      return send(result)
    }
    if(!req.url.startsWith('/tickets/by-request/'))return fail()
    const index=subject+'/'+req.url.split('/').at(-1)
    const row=rows.get(index)
    if(req.method==='DELETE'){
      if(fault==='purge-fail'||row&&!['REJECTED','RESOLVED'].includes(row.state))return fail(409)
      if(rows.delete(index))handoff.deleted++
      return res.writeHead(204).end()
    }
    if(req.method!=='GET')return fail()
    handoff.queries++
    if(!row||fault==='empty')return fail()
    return send(fault==='wrong'?{...row,subject:'wrong'}:row)
  })
  return {aftercare,orderDemo,handoff,bind,close(){
    aftercare.close()
    for(const s of servers){s.close();s.closeAllConnections()}
  }}
}
