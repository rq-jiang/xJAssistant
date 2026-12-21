import { existsSync, readFileSync, writeFileSync } from 'node:fs'
import { resolve } from 'node:path'
const dir=resolve(import.meta.dirname,'../../docs/versions/v1.1')
const data=JSON.parse(readFileSync(resolve(dir,'review-items.json'),'utf8'))
const path=resolve(dir,'review-suggestions.json')
const suggestions=existsSync(path)?JSON.parse(readFileSync(path,'utf8')).suggestions:{}
// Keep draft values outside grade, including after a partial human review.
for(const [key,item] of Object.entries(data)) {
  if (Object.hasOwn(suggestions,key)) item.suggestion=suggestions[key]
}
const template=readFileSync(resolve(import.meta.dirname,'review.html'),'utf8')
writeFileSync(resolve(dir,'review.html'),template.replace('/*ITEMS*/{}',()=>JSON.stringify(data).replaceAll('<','\\u003c')))
