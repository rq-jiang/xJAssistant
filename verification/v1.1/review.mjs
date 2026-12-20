import { readFileSync, writeFileSync } from 'node:fs'
import { resolve } from 'node:path'
const dir=resolve(import.meta.dirname,'../../docs/versions/v1.1')
const data=JSON.parse(readFileSync(resolve(dir,'review-items.json'),'utf8'))
const template=readFileSync(resolve(import.meta.dirname,'review.html'),'utf8')
writeFileSync(resolve(dir,'review.html'),template.replace('/*ITEMS*/{}',()=>JSON.stringify(data).replaceAll('<','\\u003c')))
