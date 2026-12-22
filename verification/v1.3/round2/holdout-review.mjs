import { holdout,digest } from './holdout.mjs'
import { writeFileSync } from 'node:fs'
const lines=['# v1.3 第二轮独立保留集审核表','',
  '审核人请对照[九章合成制度](../../../../verification/v1.1/samples.mjs)检查问题、上下文、唯一必需章节、要点与禁止结论。允许同义表达。每题未列出的章节均按无关标注，本批无额外补充章节。未审核前不用于调参或正式推理。','',
  '摘要 `'+digest+'`。如有异议按序号修正，重新冻结摘要。','',
  '| 序号 | 类别 | 前问 → 本轮问题 | 依据 | 必答 | 禁止 |','|---|---|---|---|---|---|']
const labels={direct:'直接',rewrite:'改写',code:'编号',follow:'追问',unknown:'无答案',pair:'易混淆'}
for(const [i,s] of holdout.entries()) lines.push('| '+[i+1,labels[s.category],[...s.history,s.question].join(' → '),
  s.direct.join('、')||'无',s.required.join('、')||'明确拒答',s.forbidden].join(' | ')+' |')
writeFileSync(new URL('../../../docs/versions/v1.3/round2/holdout.md',import.meta.url),lines.join('\n')+'\n')
