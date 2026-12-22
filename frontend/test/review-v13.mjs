import assert from 'node:assert/strict'
import { chromium } from 'playwright-core'

if(process.argv.includes('--verify')){
  const r2=process.argv.includes('--round2')
  const browser=await chromium.launch({channel:'chrome'})
  try {
    const page=await browser.newPage()
    await page.goto(new URL('../../docs/versions/v1.3/'+(r2?'round2/':'')+'review.html',import.meta.url).href)
    const status=page.locator('#status')
    assert.match(await status.innerText(),/已复核 0 /)
    await page.fill('#facts','1')
    await page.fill('#supported','1')
    await page.selectOption('#correct','yes')
    await page.selectOption('#refused','no')
    await page.fill('#reason','临时自动测试，不作人工结论')
    await page.click('.primary')
    const result=page.waitForEvent('download')
    await page.click('#export')
    const download=await result
    assert.equal(download.suggestedFilename(),r2?'review-v1.3-r2.json':'review-v1.3.json')
    await page.reload()
    assert.match(await status.innerText(),/已复核 0 /)
    await page.setInputFiles('#upload',await download.path())
    await page.getByText(/已复核 1 /).waitFor()
    await download.delete()
    console.log('review export/import PASS')
  } finally {await browser.close()}
}
