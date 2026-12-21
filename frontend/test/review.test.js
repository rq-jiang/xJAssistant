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
