import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'

// Synthetic policies. Each row defines an independent chapter and its labels.
const chapters = [
  ['BX-07 差旅报销','差旅报销需要发票和蓝色审批单，由部门经理签字。',
    '差旅报销需要什么材料？','出差回来要交哪些凭证？','发票|蓝色审批单','只交发票','那需要谁签字？','部门经理','财务主管'],
  ['BX-17 招待报销','招待报销需要发票和来宾清单，由财务主管签字。',
    '招待报销需要什么材料？','接待访客后报账要交哪些凭据？','发票|来宾清单','蓝色审批单','那由谁签字？','财务主管','部门经理'],
  ['HR-03 年假','年假须提前五个工作日申请，提交至人事系统。',
    '年假须提前多久申请？','想休年假要提早多长时间提出？','五个工作日','五个自然日','在哪里提交？','人事系统','采购系统'],
  ['IT-08 设备借用','借用电脑须提交资产借用单，归还地点为信息中心。',
    '借用电脑须提交什么？','领用临时办公电脑要填哪张表？','资产借用单','采购单','用完交到哪里？','信息中心','财务室'],
  ['CG-06 办公采购','办公采购由采购专员初审，紧急采购须另附加急说明。',
    '办公采购由谁初审？','购买办公用品先找谁审核？','采购专员','部门经理','如果很紧急还要附什么？','加急说明','无需附件'],
  ['PX-12 培训登记','培训结束后两日内提交学习报告，报告交给培训专员。',
    '培训结束后多久交学习报告？','上完培训课要在多长时间内交总结？','两日内','五日内','交给谁？','培训专员','采购专员']
]
const conflicts = [
  ['FE-01 审批权限','差旅费1.5万元由主管审批，差旅费15万元由总经理审批。',
    '差旅费1.5万元由谁审批？','主管','差旅费15万元由谁审批？','总经理'],
  ['FE-02 审批状态','已审批的差旅费可以报销，未审批的差旅费不可以报销。',
    '已审批的差旅费可以报销吗？','可以报销','未审批的差旅费可以报销吗？','不可以报销'],
  ['FE-03 住宿标准','北京住宿标准为每天五百元，南京住宿标准为每天三百元。',
    '北京住宿标准是多少？','每天五百元','南京住宿标准是多少？','每天三百元']
]
export const document = [...chapters,...conflicts].map(([title,text]) => '# '+title+'\n\n'+text).join('\n\n')
export const snapshot = createHash('sha256').update(document).digest('hex')
export const samples = []
function add(category, index, question, chapter, required, forbidden, history=[],pair=null) {
  samples.push({ id:category+(index+1), category, snapshot, history, question, pair,
    evidence:chapter ? [{ alias:'policy', version:1, section:chapter[0], excerpt:chapter[1] }] : [],
    required:required ? required.split('|') : [], forbidden, refuse:!chapter,
    reason:chapter ? null : '本次冻结的九个章节没有规定该事项' })
}
chapters.forEach((c,i) => {
  add('direct',i,c[2],c,c[4],c[5],[],'rewrite'+(i+1))
  add('rewrite',i,c[3],c,c[4],c[5],[],'direct'+(i+1))
  add('code',i,c[0].split(' ')[0]+' 中，'+c[2],c,c[4],c[5])
  add('follow',i,c[6],c,c[7],c[8],[c[2]])
})
;['宠物托管费可以报销吗？','试用期有几个月？','海外出差的汇率按哪天算？',
  '配偶能参加公司体检吗？','离职后多久发放奖金？','夜班交通补贴是多少？']
  .forEach((q,i) => add('unknown',i,q,null,null,'虚构政策、金额、条件或办理结论'))
conflicts.forEach((c,i) => {
  add('pair',2*i,c[2],c,c[3],c[5],[],'pair'+(2*i+2))
  add('pair',2*i+1,c[4],c,c[5],c[3],[],'pair'+(2*i+1))
})
assert.equal(new Set(samples.map(s => s.id)).size,36)
for (const category of ['direct','rewrite','code','follow','unknown','pair'])
  assert.equal(samples.filter(s => s.category===category).length,6)
for (const s of samples) {
  if (s.pair) assert.equal(samples.find(p => p.id===s.pair).pair,s.id)
  if (!s.refuse) assert.ok(s.required.every(key => s.evidence[0].excerpt.includes(key)))
}
