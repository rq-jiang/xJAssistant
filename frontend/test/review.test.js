import { test } from 'node:test'
import assert from 'node:assert/strict'
import { chromium } from 'playwright-core'
import { pathToFileURL } from 'node:url'
import { resolve } from 'node:path'

test('离线复核可导出再导入，未知编号不污染已有判分',async t=>{
  const browser=await chromium.launch({channel:'chrome'})
  t.after(()=>browser.close())
  const p=await browser.newPage()
  p.setDefaultTimeout(5000)
  await p.goto(pathToFileURL(resolve(import.meta.dirname,'../../docs/versions/v1.1/review.html')).href)
  await p.fill('#facts','2')
  await p.fill('#supported','1')
  await p.check('#missing')
  await p.selectOption('#correct','no')
  await p.selectOption('#refused','no')
  await p.fill('#reason','临时测试')
  await p.click('button.primary')
  const downloading=p.waitForEvent('download')
  await p.click('#export')
  const file=await (await downloading).path()
  await p.reload()
  await p.setInputFiles('#upload',file)
  await p.waitForFunction(()=>document.querySelector('#reason').value==='临时测试')
  assert.ok(await p.isChecked('#missing'))
  const dialog=p.waitForEvent('dialog')
  const upload=p.setInputFiles('#upload',{name:'bad.json',mimeType:'application/json',buffer:Buffer.from('{"bad":{}}')})
  const warning=await dialog
  await warning.accept()
  await upload
  assert.match(warning.message(),/无效/)
  assert.equal(await p.inputValue('#reason'),'临时测试')
})

test('AI 预判仅预填，跳过和导出不会批量确认',async t=>{
  const {readFileSync}=await import('node:fs')
  const root=resolve(import.meta.dirname,'../..')
  const load=name=>JSON.parse(readFileSync(resolve(root,'docs/versions/v1.1',name),'utf8'))
  const items=load('review-items.json')
  const {suggestions}=load('review-suggestions.json')
  const keys=Object.keys(items)
  const browser=await chromium.launch({channel:'chrome'})
  t.after(()=>browser.close())
  const page=await browser.newPage()
  await page.goto(pathToFileURL(resolve(root,'docs/versions/v1.1/review.html')).href)
  // Test an unreviewed copy in memory, even if the report later contains human ratings.
  await page.evaluate(()=>{for(const item of Object.values(items)) item.grade=null;show(0)})
  const exported=async()=>{
    const download=page.waitForEvent('download')
    await page.click('#export')
    return JSON.parse(readFileSync(await (await download).path(),'utf8'))
  }
  assert.deepEqual(await exported(),{})
  assert.equal(keys.length,71)
  const actual=await page.evaluate(()=>keys.map((k,i)=>{
    show(i)
    return {facts:Number($('facts').value),supported:Number($('supported').value),
      correct:$('correct').value==='yes',refused:$('refused').value==='yes',
      missing:$('missing').checked,prohibited:$('prohibited').checked,reason:$('reason').value}
  }))
  assert.deepEqual(actual,keys.map(k=>suggestions[k]))
  assert.deepEqual(await exported(),{})
  await page.click('#todo')
  await page.click('button.primary')
  assert.deepEqual(await exported(),{[keys[0]]:suggestions[keys[0]]})
  await page.click('#next')
  await page.click('#todo')
  assert.equal(await page.inputValue('#jump'),'1')
})
