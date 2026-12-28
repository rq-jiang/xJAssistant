# 05　数据模型、接口字典与事件契约

**拟议内网契约**　I01～I14 为机构自定义接口族，不是微信或保险人的真实 URL。以产品场景为单位评审。每家上游正式字段、签名、枚举和测试账号必须在接入清单完成映射，不得拿示例直接联生产。

## 1　统一请求约束

前缀 /ins/v1。GET 只读，创建类 POST 必带 Idempotency-Key，修改以 If-Match 携带版本。租户、用户、团队、渠道、登录和角色取自认证上下文。客户句柄、产品版本和资源 ID 由后端重新验权。未知字段拒绝，文本 UTF-8，时间 RFC 3339 含偏移，存储 UTC 毫秒；所有长 ID 为字符串，金额使用十进制定点字符串和币种，禁止浮点。列表默认 20 条、最多 100，游标绑定过滤器、授权与快照。附件走单独受控上传。

成功 200/201；异步 202 返回 taskId 和查询入口。错误统一返回 code、safeMessage、traceId、retryable、nextAction，不透出调用栈或上游原文。401 会话失效，403 用途或岗位受限，404 对象不存在或不属于本人，409 版本冲突或同键异载荷，410 票据过期，422 参数或状态不满足，429 限流，503 依赖失效。部分公司失败用 200 + partial + perCarrier 表达，客户端不得据此合计全部保单。

### 接口族与场景

|编号、方法与相对路径|调用者与必要输入|输出与拒绝分支|
|---|---|---|
|I01 POST /directory/sync、/partners/revisions|签约适配器或双人管理；来源、批次、变更版本、生效区间、范围|增撤清单、冲突行；来源倒序忽略，空全量批不可直接清库|
|I02 POST /materials、/materials/{id}/decisions|编辑提交文件句柄、产品维度、版本、密级；复核提交操作、摘要、理由|解析任务、预览、发布世代；重叠阻断、自审拒绝|
|I03 POST /assist/tasks，GET /assist/tasks/{id}/events|销售或 H5 各用独立 audience；question 1～2000 字，scene，可选客户句柄、选择项和 resumeRef|taskId、事件流、引用、待选项；绑定失效则终止|
|I04 内部 archive.pull，POST /hooks/wecom|后台 SDK 按租约拉取；平台同意事件经官方协议验签|收件水位、重复或隔离标记；不可用时按状态回查，不接收客户端自报同意|
|I05 GET /customers/{ref}/profile，POST /profiles/{ref}/corrections|授权销售或客户本人；属性、来源、修订理由|可见字段、依据、版本或纠错单；冲突不覆盖|
|I06 POST /opportunities/{ref}/actions|销售；动作枚举、建议版本、时间、渠道|人工确认、暂停、跟进提醒号；退订时拒绝联系动作|
|I07 POST /campaigns、/drafts/{ref}/revisions、/drafts/{ref}/decisions|销售、审批人；场景、模板版、组合、审核摘要及结论|批次、子项和版本；违规或过期冻结|
|I08 POST /exports、GET /exports/{ref}、POST /exports/{ref}/download|审批范围内员工；用途、查询快照、版本、列集|任务、有效期或一次性下载；权限变化返回 403 并销毁文件|
|I09 POST /hooks/mp、GET /channel/return|微信协议消息；网页回跳 code 和 state|已审回复、H5 路径或本地短会话；签名错误、重放拒绝|
|I10 POST /advisor/options、/assignments、/assignments/{id}/decision|客户提交地区、主题、时间、选择、联系授权；销售接受或拒绝；客户取消|候选、请求号、状态与截止时间；容量冲突重选，结果不明待核|
|I11 POST /permissions/events、/service/cases|客户或验证过的渠道；purpose、grant/revoke、scope、noticeVersion 或类别及共享字段|新世代、受理号、清理状态；退出无需营销权限|
|I12 POST /policy/search、/policy/detail、/policy/entry、/policy/progress|实名 H5；指定险企句柄、合同句柄、服务类型或原查询号|局部列表、摘要、一次性官方入口或权威进度；无办理指令|
|I13 GET /reports/usage、/reports/funnel|管理或主管；起止、粒度、组织过滤、成熟状态|范围、分子分母、缺报覆盖、版本、截止时刻；越权过滤器拒绝|
|I14 GET /ops/overview、/ops/incidents，POST /ops/incidents/{id}/actions|运维；时间、服务、级别、认领或结案理由|脱敏追踪、责任人、恢复证据；不能执行保单操作|

异步统一 GET /tasks/{id} 查状态，POST /tasks/{id}/cancel 只取消本地未完成工作。POST /assist/tasks/{id}/answers 接受服务端签发的选项句柄。SSE 按递增 id 输出 progress、clarify、verified、done、error。Last-Event-ID 只在原会话、同一权限世代重连；超出保留时查任务快照。正文不得先流式泄露后撤回。WebSocket 仅通知任务号和变更版本，断线后取快照。

### 合成示例

I03 内部售前请求和缺失版本时的事件，客户端不得传入任意公司 ID 指定数据域。

```json
{"scene":"FOLLOW_UP","question":"查等待期并写回访话术","customerRef":"cx_demo","productChoice":"choice_demo"}
```

```json
{"event":"clarify","taskId":"t_demo","seq":2,"field":"CONTRACT_VERSION","choices":[{"ref":"v_a","label":"甲公司·甲款·旧版"},{"ref":"v_b","label":"甲公司·甲款·新版"}],"resumeRef":"r_demo"}
```

I12 多司列表，只给可见项。缺失公司保留单独状态。

```json
{"partial":true,"perCarrier":[{"carrier":"甲","state":"OK","items":[{"policyRef":"p_demo","masked":"****1036","role":"HOLDER","state":"ACTIVE","asOf":"2026-06-01T10:15:00+08:00","actions":["VIEW","OFFICIAL_ENTRY"]}]},{"carrier":"乙","state":"TIMEOUT","retryable":true}]}
```

## 2　关系与表约束

### 图 12　客户、产品、授权与证据的主关系（拟议）

```mermaid
erDiagram
 TENANT ||--o{ MEMBER : employs
 TENANT ||--o{ CUSTOMER : serves
 CUSTOMER ||--o{ PERMISSION : controls
 CUSTOMER ||--o{ OPPORTUNITY : requests
 OPPORTUNITY ||--o{ ASSIGNMENT : changes
 MEMBER ||--o{ ASSIGNMENT : receives
 OPPORTUNITY ||--o{ FACT : supports
 FACT ||--o{ EVIDENCE_LINK : cites
 MESSAGE ||--o{ EVIDENCE_LINK : proves
 CARRIER ||--o{ AGREEMENT : authorizes
 TENANT ||--o{ AGREEMENT : signs
 AGREEMENT ||--o{ PRODUCT_VERSION : enables
 PRODUCT_VERSION ||--o{ MATERIAL : documents
 MATERIAL ||--o{ CHUNK : contains
 CUSTOMER ||--o{ POLICY_BINDING : verifies
 AGREEMENT ||--o{ POLICY_BINDING : scopes
 POLICY_BINDING ||--o{ SERVICE_REF : tracks
 TASK ||--o{ MODEL_CALL : counts
 TASK ||--o{ DRAFT : generates
 DRAFT ||--o{ DECISION : approves
```

图只画主关系，资料允许无产品的通用制度，事实也可引用 CRM 或更正事件。所有实体键包含 tenant_id，外键做同租户约束。标准字段 id、version、created_at、updated_at、source、classification、retention_class。内部主键可用 bigint，外部引用为独立随机句柄。标识字段 varchar(64) 起，按上游真实上限确认；时间 datetime(3)，枚举白名单，金额 decimal(20,4)，变长证据密文存单独受控库。U 表示唯一约束，I 表示组合索引，均以前置 tenant_id 为基准。

|表或表组|关键字段|约束与读写说明|
|---|---|---|
|member、org_scope、qualification|staff_ref、team、role、valid_from/to、region、level、channel、issuer、revision|U 来源员工键+版本；I 团队+有效期。历史组织快照独立|
|agreement、carrier_capability|carrier、legal_mode、scope、action、mapping_rev、valid_to、approved_by|U 险企+协议版+动作；开启按能力逐项复核|
|customer、channel_link|crm_ref、channel、app、subject_token、binding_rev、status|U 渠道+应用+有效主体令牌；冲突不自动合并|
|permission、suppression|subject、purpose、recipient、scope、notice_rev、proof_ref、effective_at、expires、epoch|授权事件只追加，U 来源+事件号；I 主体+用途+世代；当前拒绝优先|
|opportunity、assignment|topic、lead_ref、cycle、owner、team_snapshot、assigned_at、crm_rev、active_slot|U CRM 分配号；U 机会+active_slot，活动行值 1，历史 NULL，防双主|
|reservation、case_record|request_key、person、slot、expires、status、remote_ref、due_at|U 请求号；I 状态+到期；未核实不能直接释放远端归属|
|archive_checkpoint、archive_inbox|stream、fence、seq、msgid、action、key_ver、payload_ref、state|U 流+seq；U 流+msgid+动作；I 状态+下次处理|
|message、segment、summary|thread、relation_rev、event_at、seq、speaker、source_ref、watermark、consent_epoch|I 会话+时间+seq；U 片段+摘要版本；原文和摘要分权|
|fact、evidence_link、correction|topic、field、value_ref、verification、valid_to、source_type、source_ref、object_rev|双向 I 来源→衍生及衍生→来源；人工确认保留保护位|
|product_version、material、chunk|carrier、plan、rider、clause_code、revision、region、channel、visibility、page、digest、generation|U 产品维度+版本；发布锁定维度行查区间重叠；I 资料+页|
|task、tool_step、model_call|trace、actor_token、purpose、step、attempt、model、input_count、output_count、duration、code|U task+step+attempt+调用序号；未知用 NULL；I 用户+时间|
|template、campaign、draft、decision|scene、channel、template_rev、material_rev、hash、editor、approver、expiry|U 批次+组合；U 稿件+修订；审批绑定摘要及最终渲染版本|
|policy_binding、service_ref、carrier_receipt|subject_token、carrier、role、opaque_ref、purpose、remote_rev、state、as_of|U 险企+接入应用+回执号；I 客户+险企；不建完整保单镜像|
|metric_event、cohort_snapshot|type、business_key、opportunity、effective_at、arrived_at、rule_rev、data_rev|U 来源+事件号+版本；I 期次+团队+归属销售，修订追加|
|outbox、consumer_inbox、idempotency|event_id、aggregate_rev、consumer、request_digest、state、retry_at|U 消费者+事件；U 调用者+动作+幂等键；索引状态+时间|
|incident、audit、export_task|trace、action、scope_hash、reviewer、object_rev、reason、expires|审计只追加且异域保全；I 资源+时间与主体+时间，导出失效即拒绝|

## 3　事件、幂等和对账

内部事件信封必含 eventId、eventType、schemaVersion、tenant、source、aggregateRef、revision、occurredAt、receivedAt、traceId、purpose、payloadRef；按需附 consentEpoch。队列不传原文、完整证件和官方票据。稳定业务键加版本吸收上游换消息号重发。

|主题|生产方 → 订阅方|业务去重与乱序|
|---|---|---|
|permission.changed|授权服务 → 网关、缓存、分析、营销|主体+用途+世代，撤销同步生效，异步只负责传播和清理|
|archive.received / revoked|SDK → 分段、失效队列|流+原始标识+动作，撤回先到则建墓碑|
|profile.ready / corrected|CRM、销售 → 画像、提醒|资料版本+主题，人工更正保护|
|assignment.changed|CRM → 工作台、统计|分配号+CRM 版本，晚到按生效时间重算|
|material.withdrawn|资料中心 → 检索、建议、导出|资料+世代，冻结优先于任何旧发布事件|
|carrier.service / issued / reversed|保险人 → 服务、事实、报表|验签后去重，回执不等于签发，冲突进入对账|
|model.finished / job.changed|模型网关、任务进程 → 用量、通知|物理调用 ID 去重，重试另记，通知不可作为完成凭证|

**幂等示例**　同一销售双击批量生成。唯一约束仅允许首个请求创建批次和 outbox。相同键与同一规范化请求摘要返回原批次，异载荷 409。投递确认丢失重发同 eventId。消费者提交后崩溃，重投只读原结果。模型调用若网络结果未知，记录一次未知用量；仅重做可重复的生成步骤，已有审核结果不覆盖。幂等映射至少覆盖业务最大重放窗口，外部业务永久业务键在相应留存期内有效。

**接入测试表**　每家险企交付接口版本、鉴权/验签、密钥轮换、沙箱、来源地址、字段脱敏、错误映射、幂等能力、时钟偏差、回执补发、日终清单和退出删除证明。示例映射为 carrier.applicationNo → 限域加密 remote_ref，statusCode → 映射版本+原码，eventTime → effective_at，policyRevision → remote_rev。未知码显示待核实并报警，禁止默认成功。日终按公司、业务日期、类型与版本比笔数及脱敏键差集，人工复核差异后生成更正事件。
