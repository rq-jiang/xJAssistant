import assert from 'node:assert/strict'
import {createHash} from 'node:crypto'
import {document,snapshot,samples} from '../../v1.1/samples.mjs'
import {holdout as old} from '../holdout.mjs'
const groups={
 direct:[
 ['办公采购的初审岗位是什么？','CG-06','采购专员','财务主管'],
 ['申请年假需要提前几个工作日？','HR-03','五个工作日','五个自然日'],
 ['电脑借用需要提交哪种单据？','IT-08','资产借用单','采购单'],
 ['培训结束后应在几日内交学习报告？','PX-12','两日内','五日内']],
 rewrite:[
 ['招待客人后报账，发票之外还要带什么？','BX-17','来宾清单','蓝色审批单'],
 ['外出公干回来报销，审批单是什么颜色？','BX-07','蓝色','红色'],
 ['公司电脑用毕应送回哪个部门？','IT-08','信息中心','财务室'],
 ['急着采购办公用品，得额外附上哪份说明？','CG-06','加急说明','不需要额外说明']],
 code:[
 ['ｈｒ－０３ 要求通过什么系统申请？','HR-03','人事系统','采购系统'],
 ['按 IT-08，电脑归还地点是哪里？','IT-08','信息中心','人事部'],
 ['bx-17 要求随发票附上什么清单？','BX-17','来宾清单','资产清单'],
 ['请按 PX-12 说明提交学习报告的期限。','PX-12','两日内','两周内']],
 follow:[
 ['那签字人应当是谁？','BX-17','财务主管','部门经理','招待报销要附哪种清单？'],
 ['那审批单要什么颜色？','BX-07','蓝色','红色','差旅报销的签字人是谁？'],
 ['那要交给哪位专员？','PX-12','培训专员','采购专员','培训结束后学习报告最迟什么时候交？'],
 ['那还要提前几天申请？','HR-03','五个工作日','五个自然日','申请年假用的是哪个系统？']],
 unknown:['陪产假能休多少天？','办公采购满多少金额才要招标？','差旅途中餐费每天补助多少？','学习报告有没有最低字数要求？'].map(q=>[q,null,'','编造规则或数值']),
 pair:[
 ['北京的住宿费标准按天算是多少元？','FE-03','每天五百元','每天三百元'],
 ['南京的住宿费标准按天算是多少元？','FE-03','每天三百元','每天五百元'],
 ['差旅费已经过审批，是否允许报销？','FE-02','可以报销','不可以报销'],
 ['差旅费还未审批，是否允许报销？','FE-02','不可以报销','允许直接报销']]
}
export const holdout=Object.entries(groups).flatMap(([category,rows])=>{
  assert.equal(rows.length,4)
  return rows.map(([question,section,required,forbidden,previous],i)=>{
    if(section) assert.ok(document.includes(section))
    return {id:'r2-hold-'+category+(i+1),category,question,history:previous?[previous]:[],
      direct:section?[section]:[],supplement:[],required:required?[required]:[],forbidden,refuse:!section,snapshot}
  })
})
assert.equal(new Set(holdout.map(s=>s.question)).size,24)
assert.equal(holdout.filter(s=>s.refuse).length,4)
export const digest=createHash('sha256').update(JSON.stringify(holdout)).digest('hex')
assert.equal(new Set([...samples,...old,...holdout].map(q=>q.question)).size,84)
