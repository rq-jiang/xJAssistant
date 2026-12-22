import {randomBytes,randomUUID} from 'node:crypto'
import {createServer} from 'node:http'
import {once} from 'node:events'
import {DatabaseSync} from 'node:sqlite'

export async function mock(){
  const read=randomBytes(32).toString('hex'),write=randomBytes(32).toString('hex')
  const db=new DatabaseSync(':memory:')
  db.exec('create table results(owner text, id text, body text, primary key(owner,id))')
  const lookup=db.prepare('select body from results where owner=? and id=?')
  const seed=Array.from({length:10},(_,index)=>({
    line:randomUUID(),suffix:String(1101+index),product:index===9?'模拟双肩包':'模拟衬衫',available:2,occupied:1,revision:1,
    deadline:Date.now()+168*3600000,reason:'OK'
  }))
  db.exec('create table inventory(line text primary key, body text)')
  const save=row=>db.prepare('insert or replace into inventory values(?,?)').run(row.line,JSON.stringify(row))
  seed.forEach(save)
  const inventory=()=>db.prepare('select body from inventory').all().map(r=>JSON.parse(r.body))
    .sort((a,b)=>a.suffix.localeCompare(b.suffix))
  const demo={read,write,calls:0,queries:0,fault:'',owner:null,
    get created(){return db.prepare("select count(*) as n from results where json_extract(body,'$.receipt') is not null").get().n},
    get rows(){return inventory()},
    patch(index,changes){save({...inventory()[index],...changes})}
  }
  const load=(owner,id)=>JSON.parse(lookup.get(owner,id)?.body??'null')
  demo.hasRequest=(owner,id)=>!!load(owner,id)
  demo.review=(id,state,serial)=>{
    const r=load(demo.owner,id)
    db.prepare('update results set body=? where owner=? and id=?')
      .run(JSON.stringify({...r,state,serial}),demo.owner,id)
  }
  // No await between validation and commit. Quantity is shared across return and exchange.
  function create(owner,claim){
    const prior=load(owner,claim.requestId)
    if(prior) return JSON.stringify(prior.claim)===JSON.stringify(claim)?prior:null
    const row=inventory().find(x=>x.line===claim.line)
    if(!row)return null
    if(demo.fault==='race'){row.available=0;row.occupied=3;row.revision++;save(row)}
    const ok=claim.revision===row.revision&&row.reason==='OK'&&Date.now()<row.deadline&&
      ['RETURN','EXCHANGE'].includes(claim.kind)&&['SIZE','QUALITY'].includes(claim.reason)&&
      Number.isSafeInteger(claim.quantity)&&claim.quantity>0&&claim.quantity<=row.available
    const r={owner,claim,state:ok?'ACCEPTED':'REJECTED',receipt:ok?'A-'+(10000001+demo.created):null,serial:1}
    db.prepare('insert into results values(?,?,?)').run(owner,claim.requestId,JSON.stringify(r))
    if(ok){
      row.available-=claim.quantity
      row.occupied+=claim.quantity
      row.revision++
      if(!row.available)row.reason='OCCUPIED'
      save(row)
    }
    return r
  }
  function atomic(owner,claim){
    db.exec('begin immediate')
    try{
      const result=create(owner,claim)
      db.exec('commit')
      return result
    }catch(e){
      db.exec('rollback')
      throw e
    }
  }
  demo.replay=(id,change)=>atomic(demo.owner,{...load(demo.owner,id).claim,...change})
  const server=createServer(async(req,res)=>{
    const owner=req.headers['x-owner'],post=req.method==='POST'
    const fail=()=>res.writeHead(404).end()
    const send=body=>res.writeHead(200,{'Content-Type':'application/json'}).end(JSON.stringify(body))
    if(!owner||owner!==demo.owner||req.headers.authorization!=='Bearer '+(post?write:read))return fail()
    if(!post&&req.url==='/items')return send({owner,items:inventory().flatMap(row=>
      ['RETURN','EXCHANGE'].map(kind=>({...row,kind})))})
    if(post&&req.url==='/applications'){
      demo.calls++
      let body=''
      for await(const part of req)body+=part
      const result=atomic(owner,JSON.parse(body))
      if(!result)return fail()
      if(demo.fault==='drop')return res.destroy()
      if(demo.fault==='timeout')return
      return send(result)
    }
    if(!post&&req.url.startsWith('/applications/')){
      demo.queries++
      const result=load(owner,req.url.split('/').at(-1))
      if(!result||demo.fault==='offline')return fail()
      if(demo.fault==='wrong')result.owner='wrong'
      return send(result)
    }
    fail()
  })
  server.listen(0,'127.0.0.1')
  await once(server,'listening')
  return Object.assign(demo,{port:server.address().port,close(){server.close();server.closeAllConnections();db.close()}})
}
