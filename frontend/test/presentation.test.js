import test from 'node:test'
import assert from 'node:assert/strict'
import {nearEnd, canCopy, unavailable, recheck, beijing} from '../src/presentation.js'

test('U1 距底 47、48、49 像素', () => {
  assert.deepEqual([553,552,551].map(scrollTop => nearEnd({scrollHeight:1200,clientHeight:600,scrollTop})),[true,true,false])
})
test('U2 仅允许复制完整可见正文', () => {
  const m = {role:'assistant',id:'123',content:'正文 [1]'}
  assert.ok(canCopy(m))
  for (const patch of [{role:'user'},{id:'pending-1'},{id:null},{content:' '},{failureCode:'CHAT_CANCELLED'},
    {unverifiedCitation:true},{content:'内容因资料权限已隐藏'}]) assert.ok(!canCopy({...m,...patch}))
})
test('U4 截止边界、重名与重新核对', () => {
  const row = {line:'a',suffix:'0012',product:'衬衫',kind:'RETURN',available:2,deadline:Date.now()+60000,reason:'OK'}
  assert.equal(unavailable(row,row.deadline),'已超过申请期限')
  assert.equal(unavailable(row,row.deadline-1),'')
  assert.equal(beijing(null),'')
  assert.equal(recheck([{...row,line:'b'},row],row),1)
  assert.equal(recheck([row,row],row),-1)
  for (const patch of [{available:0},{available:1},{deadline:0},{reason:'NO'},{suffix:'1012'},{line:null},{kind:'EXCHANGE'}])
    assert.equal(recheck([{...row,...patch}],row),-1)
})
