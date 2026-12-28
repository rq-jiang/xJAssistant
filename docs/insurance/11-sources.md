# 11　依据、限定与复核清单

本页区分法律规范、官方技术能力和工程建议。页面可能迁移或要求登录，实施时由对应负责人复查现行有效文本、适用主体、账号权限及合作合同，保存版本和复核日期。不能把平台允许读取等同于获得客户分析授权。

## 业务与监管

|规范和条目|对应设计与复核动作|
|---|---|
|[中华人民共和国保险法](https://www.samr.gov.cn/zw/zfxxgk/fdzdgknr/bgt/art/2023/art_4c715a53f3d4402c89f62ae77809f638.html) 第一百一十七至一百一十九条，[保险经纪人监管规定](https://www.nfra.gov.cn/cn/view/pages/rulesDetail.html?docId=1025629)、[保险代理人监管规定](https://www.nfra.gov.cn/cn/view/pages/ItemDetail.html?docId=1025613)|D1 区分代理授权与经纪服务，按实际身份确定披露、业务档案和利益冲突要求。保险法第四十七条等具体退保规定由法务按险种和合同确认|
|[互联网保险业务监管办法](https://www.nfra.gov.cn/cn/view/pages/rulesDetail.html?docId=949137&itemId=4214) 第二、七、二十四、三十三、三十五条等|核验互联网业务经营条件、自营平台、主体资质、人员授权、可回溯与保险人服务责任。入口跳转不能自动免除中介自身义务|
|[保险销售行为管理办法](https://www.nfra.gov.cn/cn/view/pages/rulesDetail.html?docId=1129945)|销售分级、宣传、说明、禁止误导及售后。KB-01、SAL-01、MKT-01 将条款、限制和话术区分|
|[金融机构产品适当性管理办法](https://www.nfra.gov.cn/cn/view/pages/governmentDetail.html?docId=1217183&itemId=861)|保险销售要审查适用范围和合作责任。D3 仅推荐人员，画像不得取代正式评估或决定产品适配|
|[金融产品网络营销管理办法](https://www.cac.gov.cn/2026-04/24/c_1778769008779432.htm) 第七、八、十三、十六、二十、三十七、三十九条|按 2026 年 9 月 30 日施行文本核对主体、合作平台、营销审核与存档、资质、算法选择和退订。涉及产品互动咨询的主体与载体须单独审查|
|[关于规范互联网保险销售行为可回溯管理的通知](https://jrj.sh.gov.cn/YWTBZCCX166/20200701/c7bc0e8d64ab4405ac5b9236a953f9ac.html)|按实际互联网销售环节及适用范围核对页面、操作和解释说明证据，区分助手日志与法定档案|
|[中华人民共和国个人信息保护法](https://shca.miit.gov.cn/zwgk/zcwj/flfg/art/2022/art_ed935fe2807e4787bfb8ca8e659e5524.html) 第十三至十七、二十一至二十四、二十八至三十一、四十四至四十七、五十一及五十五至五十七条|处理基础、撤回、委托、对外提供、自动化决策、敏感信息、权利、影响评估与事件处置，详见 07|
|[银行保险机构数据安全管理办法](https://app.www.gov.cn/govdata/gov/202412/29/523120/article.html)|核对保险人数据共享、技术服务、合作约束。按适用主体区分直接义务与合同传递要求|
|[生成式人工智能服务管理暂行办法](https://www.cac.gov.cn/2023-07/13/c_1690898327029107.htm)及[人工智能生成合成内容标识办法](https://www.cac.gov.cn/2025-03/14/c_1743654684782215.htm)|内部应用和公众服务分开评估。核实服务提供者、输出标识、导出、公众服务准入和投诉要求。未获批准关闭面向公众的生成能力|

## 渠道和长对话

- [企业微信获取会话内容](https://developer.work.weixin.qq.com/document/path/91774)说明 SDK 按上批最大 seq 续取，单次至多 1,000 条，获取记录受 5 天窗口限制。03 的 500 条、10 秒轮询为初设，平台窗口不等于企业保留期限。
- [企业微信获取会话同意情况](https://developer.work.weixin.qq.com/document/path/91782)提供单聊关系同意情况及状态变化时间。仅凭最新状态无法还原全部历史，缺证时不回填。
- [微信服务号接收普通消息](https://developers.weixin.qq.com/doc/service/guide/product/message/Receiving_standard_messages.html)说明响应窗口和重试，设计采用消息去重和快速响应。[网页授权](https://developers.weixin.qq.com/doc/service/guide/h5/auth.html)用于渠道身份，保单实名另行核验。
- [LangChain 对短期记忆的工程说明](https://docs.langchain.com/oss/python/langchain/short-term-memory)对比裁剪、删除与摘要。仅作工程模式参考，本项目采用 Java 技术栈。证据图、事实更正、8,192 窗口和触发条件均为本方案设计，不是供应商承诺。

## 待实证

未取得真实公司资质、险企接口与合同、企微许可、服务号权限、生产容量、CRM 事件质量及正式业务考核政策。本文无权授予相应权限。接入前按 [10](10-delivery-plan.md) 逐项落实，未具备的能力按文档降级或关闭。
