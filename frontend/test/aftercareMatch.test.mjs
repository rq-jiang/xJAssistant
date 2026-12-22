import { test } from 'node:test'
import assert from 'node:assert/strict'
import { matchItems } from '../src/aftercareMatch.js'

const rows = ['衬衫','衬衫','双肩包'].flatMap((product,index) =>
  ['RETURN','EXCHANGE'].map(kind => ({ product:'模拟'+product, suffix:String(1101+index), kind })))
test('按名称、退换类型和订单尾号取交集，冲突时不猜', () => {
  const find = text => matchItems(text,'RETURN',rows).map(i => i.suffix)
  assert.deepEqual(find('我要退双肩包'),['1103'])
  assert.deepEqual(find('我想退衬衫'),['1101','1102'])
  assert.deepEqual(find('我要退尾号１１０２的衬衫'),['1102'])
  assert.deepEqual(find('我要退尾号1102的双肩包'),[])
  assert.deepEqual(find('我要退订单号1101'),['1101'])
  assert.deepEqual(find('帮我退耳机'),[])
  assert.deepEqual(find('帮我退掉其中一件'),['1101','1102','1103'])
  assert.deepEqual(find('我要退货'),['1101','1102','1103'])
  assert.deepEqual(matchItems('我要换衬衫','EXCHANGE',rows).map(i=>i.kind),['EXCHANGE','EXCHANGE'])
})
test('未核对的完整编号、多个编号或重复尾号不能唯一匹配', () => {
  const text='我要退订单ORD-551101'
  assert.deepEqual(matchItems(text,'RETURN',rows),[])
  assert.deepEqual(matchItems('我要退1101和1102','RETURN',rows),[])
  assert.equal(matchItems(text,'RETURN',rows,true).length,1)
  assert.deepEqual(matchItems(text,'RETURN',[...rows,rows[0]],true),[])
})
