# 04 接口与数据字典

[项目导航](01-overview.md) · [需求规格](02-requirements.md) · [概要设计](03-design.md)

## v1.0-CR-01～03 兼容说明

路径、请求体、事件字段、状态码和表结构不变。退出只清理前端状态，服务端已签发的 JWT 沿用原到期时间。含数字或金额标记的提问不访问共享答案缓存，普通问题的生成指纹包含策略版本。纯图 PDF 上传仍可返回 202，解析后从任务的 FAILED、PARSE 和 lastError 判断结果。

## 接口约定

开发环境浏览器访问 http://localhost:5173，由 Vite 将 /api 代理到 http://localhost:8081。下表路径统一省略 /api，路径参数均为 UUID。除注册和登录外携带 Authorization 请求头，值为 Bearer 加空格和 accessToken。普通请求体使用 JSON，上传使用 multipart/form-data，字段名 file。时间以 Instant 表达，客户端按本地时区展示。

### 身份与会话

依据 [AuthController](../src/main/java/com/acme/support/auth/AuthController.java) 和 [ChatController](../src/main/java/com/acme/support/api/ChatController.java)。

| 需求 | 方法与路径 | 输入及成功响应 |
|---|---|---|
| A01 | POST /auth/register | username、password，201 AuthResponse |
| A01 | POST /auth/login | 同上，200 AuthResponse |
| C02 | GET /sessions | 200 SessionView 数组，含消息，按最近更新降序 |
| C01 | POST /sessions | 无必填参数，201 空白 SessionView |
| C02 | GET /sessions/{id} | 200 单个 SessionView |
| C02 | DELETE /sessions/{id} | 204，无响应体。仅 API，删除关联历史 |
| C03 | POST /sessions/{id}/messages | content，200 完整 SessionView，适合同步调用 |
| C04 | POST /sessions/{id}/messages/stream | content，200 text/event-stream，Vue 默认使用 |

- **AuthResponse** 包含 accessToken、tokenType、expiresIn（秒）、userId、username、role。当前没有刷新令牌接口。
- **SessionView** 包含 id、title、createdAt、updatedAt、messages。消息含 id、role（user 或 assistant）、content、createdAt、citations、failureCode。失败码属于对应用户提问，空值不证明后台任务仍在运行或已成功。
- **AnswerCitation** 包含 documentId、documentTitle、sectionPath、chunkIndex、excerpt、score。chunkIndex 从 0 开始。向量命中的 score 为余弦相似度，词面命中可能为匹配权重，不能跨通道当成置信概率。
- **v1.3 候选版本** 新引用增加 documentVersionId、chunkId、sourceNumber 和 locationStatus。定位状态 EXACT 表示对应版本和片段，LEGACY 表示旧摘录，UNAVAILABLE 表示无法定位。旧数据字段可空，禁止根据序号猜测版本。开启过滤时，正文 [3] 仍对应第三个送模片段，缺号不重排。无效编号触发消息级 unverifiedCitation=true，正常时省略。展示过滤在历史鉴权之后执行，持久化和撤权检查仍覆盖完整依赖。

### 管理员接口

依据 [KnowledgeAdminController](../src/main/java/com/acme/support/knowledge/api/KnowledgeAdminController.java)。本表在 /api 后还需加 /admin。为便于阅读，B 代表 /knowledge-bases/{baseId}，D 代表 B/documents/{documentId}。

| 需求 | 方法与路径 | 输入及成功响应 |
|---|---|---|
| K01 | GET /knowledge-bases | 200 KnowledgeBaseView 数组 |
| K01 | POST /knowledge-bases | name、可选 description，201 KnowledgeBaseView |
| K01 | GET B/documents | 200 DocumentView 数组 |
| K02 | POST B/documents | file，202 IngestionJobView，创建文档 |
| K02 | POST D/versions | file，202 IngestionJobView，追加版本，仅 API |
| K07 | POST D/versions/{versionId}/publish | 无请求体，204，无需解析 JSON |
| K06 | GET /knowledge-ingestion-jobs/{jobId} | 200 IngestionJobView |
| K06 | POST /knowledge-ingestion-jobs/{jobId}/retry | 无请求体，202 新 IngestionJobView |

**返回字段与 ID 对照**

| 对象 | 字段 | 使用方式 |
|---|---|---|
| KnowledgeBaseView | id、name、description、createdAt、updatedAt | id 对应 baseId |
| DocumentView | id、title、updatedAt | id 对应 documentId |
| DocumentView | latestVersionId、latestVersion、versionStatus | 发布最新版本用 latestVersionId。latestVersion 为整数展示序号 |
| DocumentView | publishedVersionId、publishedVersion | 当前发布 UUID 和序号，首次发布前可为空 |
| DocumentView | latestJobId、jobStatus、stage、attemptCount、lastError | 重试用 latestJobId。前端刷新列表即可获取最新状态 |
| IngestionJobView | id、documentVersionId、status、stage、attemptCount、lastError、createdAt、startedAt、finishedAt | id 对应 jobId。documentVersionId 对应 versionId。受理响应不直接返回 documentId |

## 流式交互示例

下例使用虚构数据。请求体为 `{"content":"你好"}`，接受类型为 text/event-stream。每帧以空行结束。浏览器可能在一次读取中收到多个事件，也可能只收到半个事件。

```text
event: delta
data: {"content":"你好！我是企业智能客服，请问有什么可以帮您？"}

event: done
data: {"id":"00000000-0000-4000-8000-000000000001","title":"你好","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:02Z","messages":[{"id":"00000000-0000-4000-8000-000000000002","role":"user","content":"你好","createdAt":"2026-01-01T00:00:01Z","citations":[],"failureCode":null},{"id":"00000000-0000-4000-8000-000000000003","role":"assistant","content":"你好！我是企业智能客服，请问有什么可以帮您？","createdAt":"2026-01-01T00:00:02Z","citations":[],"failureCode":null}]}

```

另一次请求若在生成中途发生超时，可能收到以下终止帧。

```text
event: error
data: {"code":"GENERATION_TIMEOUT","message":"回答生成超时，请稍后重试。","retryable":true,"traceId":"0123456789abcdef0123456789abcdef","timestamp":"2026-01-01T00:00:30Z"}

```

忽略以冒号开头的心跳注释。将 `delta` 追加到临时消息，收到 `done` 后用完整会话替换临时状态。收到 `error`，或连接结束却没有收到 `done` 时，按失败或结果未知处理，先重新读取会话。已经发送响应头的流无法依靠 HTTP 状态码识别后续失败。

## 关系数据

以 [Flyway 迁移目录](../src/main/resources/db/migration) 中的约束为准。表格列出定位关系和排障时最常用的字段。共 12 张业务表，不含 Flyway 历史表。

| 表 | 主键与关键关联 | 作用及约束 |
|---|---|---|
| app_user | id，tenant_id | username 全局唯一，password_hash、enabled、role 控制登录和角色 |
| chat_session | id，owner_user_id → app_user | tenant_id、title、updated_at，按用户和时间索引 |
| chat_message | id，session_id → chat_session | role 为 USER 或 ASSISTANT，content、created_at、citations_json 文本、failure_code |
| knowledge_base | id，created_by → app_user | tenant_id 与 name 联合唯一 |
| knowledge_document | id，knowledge_base_id → knowledge_base | published_version_id 指向当前版本，archived_at 用于排除归档内容 |
| knowledge_document_version | id，document_id → knowledge_document | 文档内 version_number 唯一。object_key 唯一，保存原名、摘要、大小、解析器信息、状态和错误 |
| knowledge_ingestion_job | id，document_version_id → 版本 | status、stage、attempt_count、lease_until、last_error、开始结束时间。同一版本可有多次独立任务 |
| knowledge_outbox_event | event_id，job_id → 任务 | job_id 与 event_type 联合唯一。published_at、next_attempt_at、lease_until 管理投递 |
| knowledge_chunk | id，document_version_id → 版本 | 版本内 chunk_index 唯一。含租户、库、章节路径和正文，预留 token_count 和 metadata |
| knowledge_chunk_embedding | chunk_id 与 model_key 联合主键 | embedding 为未限定维度的 vector，删除切片时级联清除。当前代码按模型键限定检索 |
| tenant_knowledge_revision | tenant_id | revision 为正整数，updated_at 记录修订时间 |
| rag_answer_cache | id，按 tenant_id 与 revision 逻辑关联 | 租户、knowledge_revision、generation_fingerprint、normalized_question 联合唯一。问题向量固定 1024 维，另存答案、JSONB 引用、命中次数和过期时间 |

### 状态与迁移

| 对象 | 正常过程 | 异常或特殊情况 |
|---|---|---|
| 文档版本 | QUEUED → PROCESSING → READY → PUBLISHED → SUPERSEDED | 失败进入 FAILED，手动重试回到 QUEUED。UPLOADED 是表允许的值，常规上传直接排队 |
| 入库任务 | QUEUED → PROCESSING → SUCCEEDED | 临时异常回到 QUEUED，永久失败为 FAILED。手动重试另建任务。表允许 CANCELLED，暂无对应管理入口 |
| 处理阶段 | PARSE → CHUNK → EMBED → COMPLETE | 表还允许 UPLOAD、INDEX，当前主流程没有独立索引构建阶段 |
| 发件箱 | published_at 为空且到期 → 领取租约 → 确认写时间 | 失败记 last_error 与下次投递时间。消息投递次数与业务执行次数独立 |

V1 创建用户与聊天表，V2 引入 vector 和知识表，V3 增加角色，V4 增加发件箱，V5 增加任务租约。V6 将已有数据归入配置的单一租户并增加发布索引。V7 保存引用，V8 增加租户修订号、问答缓存及其 HNSW 索引，V9 给用户消息增加可空失败码。V10 追加异常管理表和任务关联字段。已有部署应追加迁移，避免修改已执行脚本。

<a id="rel05-api"></a>

## v1.1-CR-01 异常管理接口与数据约定（本地实现）

[REL-05 设计](versions/v1.1/design.md#REL-05)约定新增只读接口，前缀 `/api/admin/diagnostics`。租户从登录身份取得，拒绝客户端指定租户。匿名 401、非管理员 403、记录不存在或不属本租户 404。参数或游标无效 400。依赖失败返回既有错误体，不以空结果表示失败。

| GET 路径 | 参数 | 成功响应 |
|---|---|---|
| /events | from、to、userId、code、traceId、jobId、source、cursor、limit | items、nextCursor。按发生时间和 occurrenceId 双降序 |
| /events/{occurrenceId} | UUID | 单条事件、parentJobId 及同租户关联查询条件 |
| /summary | 与事件列表相同的筛选条件，不分页 | total、按来源和错误码分组的 counts、coverage（OK、PARTIAL、UNKNOWN）、asOf |
| /alerts | status（默认 ACTIVE，可选 RESOLVED）、cursor、limit | items、nextCursor，按触发时间和告警 ID 双降序 |

时间采用 UTC ISO 8601 左闭右开，默认最近 24 小时，最长 30 天。标识精确匹配，traceId 为 32 位十六进制。每页默认 30、最大 100，游标绑定租户、固定时间范围、筛选与末行排序键。列表与统计使用相同条件，恢复事件单列，不纳入故障数。

V10 结构如下。接口字段采用驼峰命名，不返回 tenant_id、原始异常文本或堆栈。

| 表 | 字段与约束 |
|---|---|
| knowledge_ingestion_job | 新增可空 origin_trace_id、parent_job_id，存创建请求和手工重试来源 |
| diagnostic_event | occurrence_id UUID 主键、tenant_id、occurred_at、source、stage、level、code、retryable、summary。可空 user_id、trace_id、session_id、job_id、event_id、attempt。event_id 指 Outbox 事件。租户加时间及主键建分页索引，租户加追踪号、任务号分别建索引 |
| diagnostic_alert | id、tenant_id、source、code、status、window_count、opened_at、updated_at、resolved_at。活动行按租户、来源、错误码部分唯一 |
| diagnostic_coverage | id、instance_id、started_at、ended_at、state、dropped_count。仅内部使用，对外只给覆盖状态，不公开实例及其他租户数量 |

<a id="acl-api"></a>

## v1.2 授权接口

租户取自已认证账号。/api/admin/access 下仅 ADMIN 可访问，组织与库授权读写使用租户级 revision。GET users 返回启用账号，GET subjects 返回部门、角色和成员。POST subjects 接收 type、name、revision。PUT subjects/{id}/members 接收 memberIds、revision。GET libraries/{id} 读取 visibility、subjectIds 和 revision，PUT 同路径整组替换，PUBLIC 使用空名单。GET audit 按时间和 ID 倒序翻页。并发旧版本返回 409 后重新加载，跨租户对象返回 404。[错误码与快照](versions/v1.2/design.md#ACL-01)

主体类型为 DEPARTMENT 或 ROLE，库范围为 PUBLIC 或 RESTRICTED。GET users、subjects 返回 items 与 revision。新增主体返回 id 与 revision。替换操作返回 revision。同版本同内容不增版。GET audit 每次最多 50 条，返回 items 与 more，继续查询时将最后一条的 time 和 id 同时传给 beforeTime 和 beforeId。before、after 为 JSON 文本。审计仅包含本租户的操作，追踪字段为 trace_id。

问答与会话端点维持原结构。无可读库时直接返回无依据答复。授权查询失败返回 503，不以公开权限降级。已撤权的受限会话在服务端替换标题、隐藏相关消息及引用。

## 2026-12-22 v1.3 CR-01 第二轮定稿

问答接口及 V11 表结构不变。规范词仅内部检索使用，原问与证据原文不改。候选分量、覆盖与去留原因仅合成评测可记录，不向客户端返回。限定编号题只计范围内证据。

## v1.3 CR-02 学习验收调整

2026-12-22 批准[典型抽查与核心回归](versions/v1.3/requirements.md#cr-02-学习项目验收调整2026-12-22-用户批准)，保留失败记录，取消全量必审。接口、V11 权限、默认 vector 和发布要求不变。

## v1.4 本地生成路由

问答和 SSE 契约不变。主端沿用 OLLAMA_BASE_URL 和 RAG_GENERATION_MODEL。RAG_GENERATION_TIMEOUT 默认 180s，RAG_PRIMARY_FIRST_TIMEOUT 默认 60s。备用仅允许 synthetic-evaluation 隔离环境，显式开启 RAG_FALLBACK_ENABLED 并指定 RAG_FALLBACK_URL 回环地址及 RAG_FALLBACK_MODEL。限合成数据。主服务失败按[白名单](versions/v1.4/requirements.md)切一次，按 trace 检查 MODEL_ATTEMPT。备用不缓存。撤销开关重启，回退前复核权限及主缓存。

## v2.0 隔离只读演示

仅 synthetic-evaluation 模式，设置 ORDER_DEMO_ENABLED=true、ORDER_DEMO_URL 为 http://127.0.0.1 加临时端口、ORDER_DEMO_TOKEN 为随机服务凭据。只允许合成测试库。GET /orders 与 /orders/{id}/shipments 使用 Bearer 服务令牌及 X-Tenant、X-User，返回 owner 与 orders 或 orderId、packages。按[契约](versions/v2.0/detailed-design.md)核对归属。默认关闭，不配置生产地址。结束后撤销令牌、关闭模拟进程，演示历史不可交给旧版模型。

## v2.1 隔离模拟售后

登录后访问 /api/sessions/{sessionId}/aftercare。GET 返回本会话已提交记录和写开关，GET /items 返回本人商品行、类型、占用、可申请量、截止和原因。POST /preview 只收 line、kind（RETURN 或 EXCHANGE）、quantity 和 reason（SIZE 或 QUALITY）。POST /confirm、/cancel、/status 只收 id 与 version。状态核对允许同客户重新登录。页面只展示脱敏引用，SUBMITTING 按待核实展示，ACCEPTED 不代表审核通过。

本机服务 GET /items、POST /applications、GET /applications/{requestId} 使用独立读写 Bearer 与 X-Owner（租户/用户）。写入含原请求号、行、类型、数量、原因、资格版本。响应回显主体和原内容，附业务状态、版本与申请引用。未知不重发。

## v2.1-CR-01 · AFT-01 聊天核对订单（2026-12-23 定稿）

问答消息新增脱敏标签【模拟订单】退货咨询、换货咨询。卡片复用 GET /items，不新增提交权限。完整编号核对需要同时启用只读订单服务。

## v2.2 模拟工单

登录后使用 /api/sessions/{sessionId}/handoffs。GET 列表，POST /preview 只接收 category、shareRef、可选 aftercareId。POST /cancel 和 /confirm 仅接收 previewId、version，POST /status 只收 id。无权统一 404，冲突 409，待核实 202，依赖关闭 503。见[字段与状态](versions/v2.2/detailed-design.md)。

回环服务 POST /tickets 与 GET /tickets/by-request/{requestId} 使用独立读写令牌及预绑定租户、客户别名。内部清理 DELETE /tickets/by-request/{requestId} 仅限已核实终态到期后，需写凭据且幂等，不对客户开放。

<a id="obs-api"></a>
## v2.4 观测快照与 V14

管理员 GET `/api/admin/diagnostics/rag`，携带原登录令牌，不传请求体或参数。API 校验 ADMIN 及最新账户权限，只按 JWT 租户查询。200 返回 `Cache-Control: no-store`，无记录时 items 为空。400 参数非法，401 未登录，403 无权，404 功能关闭，503 暂不可读。不存在按任意记录编号跨租户取详情的入口。

|字段|类型和口径|
|---|---|
|summary.requests、averageMs|最近保留的请求数、全样本平均 RAG 毫秒数，空集平均为 null|
|summary.exactHits、similarHits、calls|两类缓存命中次数及实际生成尝试总数|
|summary.input、output|各含 known 与 missing。已知 Token 以长整型求和，无任何有效值时为 null。缺失次数按模型尝试计，不计入未调用的请求|
|items[]|按写入顺序倒排，最多 100 条。observationId 为独立 UUID，finishedAt 为完成时点，outcome、path、mode 表示结果、处理路径和配置的检索模式|
|cacheError、lexicalTimeout、revisionChanged、rankTimeout|查缓存异常、关键词超时回退、资料版本变化、重排超时|
|vectorN、lexicalN、fusedN、rankedN、sentN|向量、关键词、去重、重排后和送入模型的数量。两路有交集，不能直接相加。未执行为 null，已查无结果可为 0|
|totalMs、cacheMs、embedMs、retrieveMs、selectMs、generateMs|RAG 总耗时与缓存查找、向量化、检索、筛选、生成耗时。单位毫秒，不含入队、聊天持久化和浏览器渲染|
|attempts[]|0～2 条，各含 ordinal、role、outcome、elapsedMs、firstMs、inputTokens、outputTokens。首段等待已含在尝试耗时内，Token 缺失为 null，真实 0 保留|

枚举和边界见[详细设计](versions/v2.4/detailed-design.md)。[V14](../src/main/resources/db/migration/V14__rag_observations.sql) 的 rag_obs_cursor 按 tenant_id 保存 last_seq。rag_observation 以租户和槽位为主键，rag_attempt 在此基础上增加调用序号。替换旧记录时级联删除旧尝试。上述表不保存用户、会话、问题、答案、片段或逐项评分，不回填历史。后台进程的计数与数据库记录保留期不同。

<a id="agent"></a>
## v3.0 复合查询

沿用登录后的 `POST /api/sessions/{id}/messages` 和同路径 `/stream`，请求示例 `{"content":"查询尾号1110的物流，还能退吗？"}`。不增加客户端参数、表或工具接口。会话权限沿用原规则。流式分支完成核验后一次输出模板，业务依赖失败时可返回原有 DEPENDENCY 建议。历史问题只保留“【模拟订单】订单与退货资格查询”，回复保留脱敏结果。补充尾号必须来自最近一次本人同登录、同会话追问的候选项，限 15 分钟内，重启清空。业务记录不参与知识问答上下文和 OBS 计数。

本机 `POST /api/chat` 仅传固定问题类别，接受完整终帧的空参数函数序列。list_orders 读取本人订单，return_eligibility 读取本人 RETURN 行，track_shipment 按已核对订单查包裹。模型看不到调用结果。详见[工具约束](versions/v3.0/detailed-design.md#plan)。
