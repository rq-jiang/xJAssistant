// Repeat the original two-instance cancellation race with independent sessions.
import assert from 'node:assert/strict'
import {isolated,until} from '../v1.1/environment.mjs'
import {clients} from '../v1.1/session.mjs'
import {services} from '../v2.2/services.mjs'

const demo=await services()
async function verify(env){
  env.proxy.resume()
  const {user,api}=await clients(env)
  demo.bind(env.sql("select tenant_id||'/'||id from app_user where username='verifyalice'"),true)
  const second=await env.replica(true)
  const {handoff:t}=demo
  let wins=0, checkedCleanup=false
  for(let i=0;i<20;i++){
    const s=await api('/sessions',user,{},201)
    const route='/sessions/'+s.id+'/handoffs/'
    const draft=await api(route+'preview',user,{category:'GENERAL',shareRef:false})
    const send=async(host,op)=>{
      const r=await fetch(host+'/api'+route+op,{method:'POST',
        headers:{Authorization:'Bearer '+user,'Content-Type':'application/json'},
        body:JSON.stringify({previewId:draft.id,version:draft.version})})
      return [r.status,(await r.json()).state]
    }
    const cancel=()=>send(env.gateway,'cancel'), confirm=()=>send(second,'confirm')
    const [a,b]=i%2?(await Promise.all([confirm(),cancel()])).reverse():await Promise.all([cancel(),confirm()])
    const state=env.sql("select state from handoff_request where id='"+draft.id+"'")
    console.log('race',i,a,b,state,t.posts.length,t.count)
    assert.equal(a[0],a[1]==='UNKNOWN'?202:200)
    if(a[1]==='CANCELLED'){
      assert.ok(state==='CANCELLED'||state==='')
      assert.ok(b[0]===409||(!state&&b[0]===404))
      if(!checkedCleanup){
        await until(()=>env.sql("select count(*) from handoff_request where id='"+draft.id+"'")==='0',10000)
        assert.equal((await confirm())[0],404)
        checkedCleanup=true
        console.log('purged preview replay 404 PASS')
      }
    }else{
      assert.equal(state,'ACCEPTED')
      assert.equal(b[0],200)
      assert.equal(b[1],state)
      assert.ok(['UNKNOWN','ACCEPTED'].includes(a[1]))
      wins++
    }
    assert.equal(t.posts.length,wins)
    assert.equal(t.count,wins)
  }
  console.log('20 races PASS confirmed',wins,'cancelled',20-wins)
}
try{await isolated('fixed',verify,{...demo,suite:'hof01',retrieval:'ranked'})}
finally{demo.close()}
