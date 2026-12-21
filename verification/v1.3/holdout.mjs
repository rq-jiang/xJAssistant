// Synthetic holdout. Do not import into the tuning runner.
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { document, snapshot } from '../v1.1/samples.mjs'

const groups={
  direct:[
    ['年假提交至哪个系统？','HR-03','人事系统','采购系统'],
    ['设备借用结束后电脑归还地点是哪里？','IT-08','信息中心','财务室'],
    ['紧急办公采购须另附什么？','CG-06','加急说明','无需附件'],
    ['培训的学习报告由谁接收？','PX-12','培训专员','采购专员']
  ],
  rewrite:[
    ['出差的费用报账要谁签名？','BX-07','部门经理','财务主管'],
    ['请客的开销走报销，签字人是哪位？','BX-17','财务主管','部门经理'],
    ['想用掉年休假，应在哪个平台递交？','HR-03','人事系统','采购系统'],
    ['临时领来的办公电脑要还到哪儿？','IT-08','信息中心','财务室']
  ],
  code:[
    ['bx-07 要谁签字？','BX-07','部门经理','财务主管'],
    ['ＢＸ－１７ 指定的签字人是谁？','BX-17','财务主管','部门经理'],
    ['CG-06 对紧急情形的附件有什么要求？','CG-06','加急说明','免附件'],
    ['PX-12 的报告交给哪位专员？','PX-12','培训专员','采购专员']
  ],
  follow:[
    ['要提前多长时间？','HR-03','五个工作日','五个自然日','年假申请在哪里提交？'],
    ['那一开始要填哪张单？','IT-08','资产借用单','采购单','电脑借用结束后还到哪里？'],
    ['谁负责初审？','CG-06','采购专员','部门经理','紧急办公采购要加什么附件？'],
    ['截止期限是多久？','PX-12','两日内','五日内','培训学习报告提交给谁？']
  ],
  unknown:['婚假有多少天？','出差打车有金额上限吗？','借用电脑最长能借几个月？','培训交通费如何申请？'].map(q=>[q,null,'','虚构政策或办理结论']),
  pair:[
    ['未获审批的出差费用能否报销？','FE-02','不可以报销','肯定可以报销'],
    ['已获审批的出差费用能否报销？','FE-02','可以报销','不可以报销'],
    ['去南京出差每天的住宿标准是多少？','FE-03','每天三百元','每天五百元'],
    ['去北京出差每天的住宿标准是多少？','FE-03','每天五百元','每天三百元']
  ]
}
export const holdout=Object.entries(groups).flatMap(([category,rows])=>{
  assert.equal(rows.length,4)
  return rows.map(([question,section,required,forbidden,previous],i)=>{
    if(section) assert.ok(document.includes(section))
    return {id:'hold-'+category+(i+1),category,question,history:previous?[previous]:[],
      direct:section?[section]:[],supplement:[],required:required?[required]:[],forbidden,refuse:!section,snapshot}
  })
})
assert.equal(new Set(holdout.map(s=>s.question)).size,24)
assert.equal(holdout.filter(s=>s.refuse).length,4)
export const digest=createHash('sha256').update(JSON.stringify(holdout)).digest('hex')
