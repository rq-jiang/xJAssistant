# 05 本地运行、演示与排障手册

[项目导航](01-overview.md) · [接口与数据字典](04-reference.md) · [异常处理设计](03-design.md#O01)

## v1.0 修复后检查

- 退出后同一标签页应重新显示空登录表单。令牌过期仍提示重新登录。测试换号时关闭浏览器自动填充，避免把浏览器保存的密码当作页面状态。
- 演示缓存选“差旅报销需要哪些材料？”。含数字、金额标记的问题即使重复也会重新检索。新指纹上线后会出现冷启动。切换期间旧实例先设置 `RAG_CACHE_ENABLED=false` 并重启，避免旧策略继续服务。回退时同样保持关闭。
- 不会自动重算旧切片。历史纯图 PDF 若只有标题或 about:blank，先核对原件，未发布的暂缓发布。为有问题的文档准备带文字层的版本，经追加和复核后再发布。

## 1. 选择运行方式

以下以项目根目录为工作目录。默认采用本机 Java、Ollama 与 Vue，Docker 只管理 PostgreSQL 和 RabbitMQ。这样可以在 IDEA 查看两个 Java 应用日志，复用本机已下载的模型。所需环境包括 JDK 21、Maven、Node.js 与 npm、Docker Compose 和 Ollama。先用 mvn -v 核对 Maven 实际使用的 JDK。

| 服务 | 默认地址 | 说明 |
|---|---|---|
| Vue | http://localhost:5173/ | 问答页，/knowledge 为管理页 |
| API 网关 | http://localhost:8081 | 前端 /api 的代理目标 |
| 聊天 API | http://localhost:8080 | Spring MVC、调度器与消费者，同一 JVM |
| PostgreSQL | localhost:5432 | 数据库 support_chat，需支持 vector 扩展 |
| RabbitMQ | localhost:5672 | 消息协议端口。管理界面 http://localhost:15672 |
| Ollama | http://localhost:11434 | /api/tags 列出模型，/api/embed 与 /api/chat 处理推理 |

### 启动顺序

1. 启动 Docker Desktop，执行以下命令并等待两个依赖显示 healthy。

```bash
docker compose up -d postgres rabbitmq
docker compose ps
```

2. 本机 Ollama 未启动时，在单独终端运行 `ollama serve`。执行 `ollama list`，仅对缺失模型执行相应下载。

```bash
ollama pull bge-m3
ollama pull qwen3.5:4b
```

3. IDEA 分别导入根 pom.xml 和 gateway/pom.xml。后端运行 SupportChatApplication，工作目录选项目根目录。网关运行 ApiGatewayApplication。也可在两个终端分别执行以下两行，各自常驻。避免 IDEA 和命令行重复占用同一端口。

```bash
mvn spring-boot:run
mvn -f gateway/pom.xml spring-boot:run
```

4. 后端启动时 Flyway 在 v1.0 迁移到 V9，v1.1 迁移到 V10，Hibernate 随后校验结构。确认日志中数据库连接成功，向量模型可见后入库监听器启动。前端首次安装依赖或锁文件变化时执行 npm ci，再启动 Vite。

```bash
npm --prefix frontend ci
npm --prefix frontend run dev
```

5. 首次需要管理员时，在后端启动环境配置 APP_ADMIN_USERNAME。新账户还需 APP_ADMIN_PASSWORD，至少 12 个字符。已有账号会被提升为 ADMIN 并设置到配置租户，不会重设登录密码。初始化后移除这两个启动参数并重新启动，重新登录获取带新角色的 JWT。

**容器方式的差异**　[Compose 文件](../docker-compose.yml) 也能启动 chat-api、api-gateway 和独立的 ollama。容器内模型卷与本机分开，11434 不能被两套实例同时占用。容器聊天 API 只在内部暴露 8080，外部走网关 8081。容器 knowledge-files 卷与本机 ./data/knowledge-objects 不共享，切换时要核对既有原件。Vue 仍需单独启动。

## 2. 配置核对

以[后端配置](../src/main/resources/application.yml)和[网关配置](../gateway/src/main/resources/application.yml)为准。下表均为默认值或设置要求。

| 配置项 | 默认值或作用 | 调整时关注 |
|---|---|---|
| PORT、GATEWAY_PORT、CHAT_API_URL | 8080、8081、http://localhost:8080 | 网关端口变化时同步修改 Vite 代理 |
| DATABASE_URL、DATABASE_USERNAME、DATABASE_PASSWORD | PostgreSQL 连接参数 | 本机连接 localhost，容器使用服务名。数据库用户需要相应迁移权限 |
| JWT_SECRET、JWT_ISSUER、JWT_TTL | 两端共享签名密钥和签发方，令牌默认 2 小时 | 密钥采用至少 32 字节的 Base64 编码值，开发默认值不适合部署。密钥不要提交到仓库 |
| APP_TENANT_ID | 默认固定单租户 UUID | V6 会按配置归并存量数据。后续修改配置不会重新运行 V6 |
| RABBITMQ_HOST、RABBITMQ_PORT、RABBITMQ_USERNAME、RABBITMQ_PASSWORD | 默认 localhost 和 5672，凭据与容器一致 | 15672 仅用于管理页面 |
| KNOWLEDGE_MAX_FILE_SIZE | 20971520 字节 | 还受 Servlet 单文件 20 MB、请求 21 MB 限制 |
| KNOWLEDGE_CHUNK_MAX_CHARACTERS、KNOWLEDGE_CHUNK_OVERLAP_CHARACTERS | 1200、120 | 最大长度至少 200，重叠范围为 0 到最大长度减一。已有切片不会自动重算 |
| KNOWLEDGE_INGESTION_MAX_ATTEMPTS | 5 | 影响监听器、任务失败判定和过期恢复。Outbox 重发独立 |
| OLLAMA_BASE_URL | http://localhost:11434 | 当前聊天和向量化共用地址 |
| KNOWLEDGE_EMBEDDING_MODEL、KNOWLEDGE_EMBEDDING_DIMENSIONS、KNOWLEDGE_EMBEDDING_BATCH_SIZE | bge-m3、1024、16 | 更换模型要重新生成对应向量。改变维度还要处理 V8 缓存列及索引 |
| RAG_ENABLED、RAG_CACHE_ENABLED | 均为 true | 前者关闭切到占位回答，后者关闭跳过缓存读写与清理 |
| RAG_CACHE_SIMILARITY_THRESHOLD、RAG_CACHE_TTL、RAG_CACHE_CLEANUP_INTERVAL | 0.96、168h、3600000 毫秒 | 门槛调整需要对比误命中样例，清理周期不决定查询有效性 |
| RAG_RETRIEVAL_MODE | vector | v1.3 候选开关，vector 原向量、hybrid 双路融合、ranked 融合后规则重排 |
| RAG_CONTEXT_MAX_CHUNKS、RAG_CONTEXT_TOKEN_BUDGET | 6、1200 | 新路径最多 1～6 条，资料预算为正整数，按 UTF-8 字节保守估算 |
| RAG_CITATION_FILTER_ENABLED | false | 开启后仅展示正文有效引用，保留送模原编号 |
| RAG_RETRIEVAL_TOP_K、RAG_RETRIEVAL_MIN_SCORE | 6、0.35 | Top K 被限制到 1～20，实际候选可能更少 |
| RAG_GENERATION_MODEL、RAG_GENERATION_TEMPERATURE、RAG_GENERATION_THINK | qwen3.5:4b、0.2、false | 换模型前确认本机可用。当前没有自动主备切换 |
| RAG_GENERATION_MAX_TOKENS、RAG_GENERATION_TIMEOUT | 512、180s | 输出上限限制在 64～2048。模型读取超时、SSE 生命周期和前端超时是不同限制 |

## 3. 演示脚本与观察点

以下是供演示使用的操作说明，未在本次文档整理中实际执行。建议用隔离的演示库和虚构资料，避免混入其他文档或现有缓存。

1. 新建 Markdown 文件，第一行写 `# 差旅报销`，正文写“员工应在返程后 10 个工作日内提交行程单和发票”。以管理员进入 /knowledge，新建库并上传，记录任务 ID。
2. 刷新文档列表。看到 READY 时先不发布。在空白演示环境新开会话咨询期限，此时该文件不应贡献引用。随后发布并查看已发布版本序号。
3. 新开会话直接问“差旅报销需要在返程后几天提交？”。观察等待提示、增量文字、最后的引用和历史记录。若模型未提到 10 个工作日，检查摘录、召回分数和原文，不要仅凭出现引用判为正确。
4. 再开一个会话直接重复同一问题，观察缓存 hit_count。先问候再提问会形成历史，无法展示首问命中。
5. 用[版本接口](04-reference.md)对同一文档追加 V2，将期限改为 15 个工作日。确认 documentId 保持一致。发布前后分别记录发布指针和修订号，再用新会话提问，核对新旧答案及引用。
6. 选一条已失败的提问，检查“重新编辑”是否回填草稿。若演示失败任务，先核对失败原因，模型恢复后再点击“重新入库”，观察新旧 jobId。不要把重新提交当成原任务继续上次批次。

### 只读排查 SQL

以下查询需在本地 support_chat 数据库中执行。多租户环境需由授权维护人员限定查询范围。

```sql
SELECT version, description, success
FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 9;

SELECT j.id, j.status, j.stage, j.attempt_count, j.lease_until,
       v.version_number, v.status AS version_status,
       d.published_version_id = v.id AS is_published
FROM knowledge_ingestion_job j
JOIN knowledge_document_version v ON v.id = j.document_version_id
JOIN knowledge_document d ON d.id = v.document_id
ORDER BY j.created_at DESC LIMIT 10;

SELECT job_id, attempt_count, next_attempt_at, lease_until
FROM knowledge_outbox_event WHERE published_at IS NULL
ORDER BY created_at LIMIT 10;

SELECT r.tenant_id, r.revision, count(c.id) AS current_unexpired_rows,
       coalesce(sum(c.hit_count),0) AS hits
FROM tenant_knowledge_revision r
LEFT JOIN rag_answer_cache c ON c.tenant_id=r.tenant_id
 AND c.knowledge_revision=r.revision AND c.expires_at>now()
GROUP BY r.tenant_id, r.revision;
```

最后一条只按修订号与有效期统计，未过滤模型指纹。累计命中次数没有请求总数，无法直接得出命中率。

## 4. 故障定位

先确认失败范围。浏览器普通请求默认等待 20 秒，上传 120 秒，聊天流总等待 430 秒。后端 SSE 超时 420 秒，心跳每 10 秒。模型客户端连接超时 5 秒，向量读取超时 3 分钟。超时可能由任意一层触发。

| 现象或错误码 | 优先检查 | 处理建议 |
|---|---|---|
| 登录页面请求失败 | 5173 → 8081 → 8080 的代理，两个 /actuator/health，网络面板响应体 | 先确认服务与端口，健康检查成功也不能证明模型能完成推理 |
| AUTHENTICATION_FAILED、UNAUTHORIZED、FORBIDDEN | 登录凭据、令牌到期、两端签名配置、角色 | 401 认证失败或需重登，403 核对授权，修改角色后重新登录 |
| SESSION_NOT_FOUND、INVALID_REQUEST | 当前用户、会话 UUID、content 长度和 JSON | 避免将字符串 undefined 传作 UUID。会话不可见与不存在统一处理 |
| INVALID_KNOWLEDGE_INPUT、FILE_TOO_LARGE | 名称、文件格式、两个大小限制、文档与版本对应关系 | 发布用 latestVersionId，追加版本用 documentId，重试用 latestJobId |
| 任务长时间 QUEUED | 未投递事件、代理连接、knowledge.ingestion 队列的消费者、Ollama 模型列表 | 按 jobId 对照日志，确认消费者启动。未确认事件由 Outbox 重投 |
| 任务长时间 PROCESSING | stage、租期、模型批量请求、调度器 | 看是否持续续租。默认每分钟处理过期任务，未过期时不要并发重建 |
| READY 但查不到 | 发布指针、模型键、租户、切片数、召回阈值 | 确认是否已发布。正常无候选会返回提示且没有引用 |
| CHAT_BUSY、CHAT_TIMEOUT | 线程池 2 个工作线程和 8 个排队位置、推理响应时间 | 避免连续提交。超时后先查会话，排队阶段可能尚未保存消息 |
| EMBEDDING_*、GENERATION_* | 模型服务地址、模型名、响应完整性 | TIMEOUT 对应超时，NOT_FOUND 检查模型或接口，REJECTED 检查参数，INVALID_RESPONSE 检查返回格式与结束标记，UNAVAILABLE 检查连接与服务状态 |
| DATABASE_ERROR、DATA_CONFLICT | 数据库连接池、迁移、唯一约束 | 恢复后先核对写入结果。缓存失败可以绕过，主库整体不可用仍会影响会话与检索 |
| 前端只收到部分文字 | SSE 是否收到 done、error，用户是否取消，网关是否断开 | 按 traceId 查日志，重新读取会话确认服务器最终状态。客户端中断并不必然有错误帧 |

### 追踪与指标

入口请求使用 X-Trace-Id，常规错误响应体包含 code、message、retryable、traceId、timestamp。retryable 只表示可考虑重试，写操作结果未知时应先查询。异步入库另外使用 jobId 与 eventId。主交换机 knowledge.events 使用路由键 knowledge.ingestion.requested。死信交换机为 knowledge.events.dlx，死信队列为 knowledge.ingestion.dead。

管理员携带 JWT 直接访问后端 8080 的 /actuator/metrics，按以下名称查询。网关默认未代理该指标路径。指标可能在首次记录后才出现。

| 指标 | 如何理解 |
|---|---|
| chat.answer | 按 result 区分成功与失败的问答计时，计时从会话校验之后开始，不含完整网关与排队时间 |
| rag.cache.errors | 缓存操作异常次数，一次请求可能产生多次异常 |
| knowledge.ingestion.attempt.errors | 按 code 统计处理尝试中的异常，同一任务可贡献多次 |

### 停止本地开发环境

在启动它们的终端或 IDEA 中停止 Vue、网关和后端，再执行 `docker compose stop rabbitmq postgres`。本机 Ollama 由其实际启动方式管理。保留数据库卷及原件目录，重启时使用原来的工作目录。

<a id="rel05-ops"></a>

## v1.1-CR-01 异常管理运行与演练

按[设计](versions/v1.1/design.md#REL-05)和[接口约定](04-reference.md#rel05-api)准备隔离环境。执行结果见[分项验收](versions/v1.1/verification.md)。管理员从会话侧栏进入“异常管理”，也可直接访问 /diagnostics。默认显示最近 24 小时，按本机时区输入起止时间。

1. 启动前核对实例专用目录权限、磁盘余量、UTC 时钟和 V10 迁移。确认各实例使用不同目录，临时降低轮转上限，验证归档和清理。恢复默认值后再测性能。
2. 问答异常先取响应 X-Trace-Id 和时间，在异常管理查看采集状态并精确筛选。找不到时按同一追踪号查网关及应用文件。重读本人会话判断提交结果，不能据日志缺失推断请求未执行。
3. 入库问题沿 jobId、eventId 和尝试次数核对，手动重试沿 parentJobId 回查。区分投递恢复、消费成功和版本发布。保留脱敏时间线，禁止复制请求原文和凭据。
4. 在隔离实例制造同类错误，核对站内告警触发与解除。断库时检查标准错误、日志和丢失计数，恢复后确认新事件可查、缺口可见。磁盘写失败先检查卷与权限，不手工清空其他实例日志。
5. 验收按 [REL-05 七项场景](versions/v1.1/requirements.md#REL-05)登记构建、参数、预期、实际和脱敏证据。演练关闭采集及回退后复查登录、问答和入库，保留 V10 数据。

### v1.1 部署参数与恢复顺序

先备份数据库，核对两个 Java 进程的日志根目录和磁盘容量。先让一个后端实例执行 Flyway V10，再启动其他实例、网关和前端。V10 不回填历史错误，不更改已发布指针。首次运行前应在授权测试环境执行[隔离演练](../verification/v1.1/README.md)。

| 参数 | 默认 | 作用 |
|---|---|---|
| DIAGNOSTICS_DIRECTORY | ./data/diagnostics | 两个服务的日志根目录，使用服务账号持有的本地目录 |
| DIAGNOSTICS_INSTANCE | backend 或 gateway | 每个进程指定独立、重启后稳定的名称，仅字母、数字、下划线和连字符，最长 64。实例目录要求 0700，同一数据库的应用实例名也不可重复 |
| diagnostics.max-file、diagnostics.max-total、diagnostics.days | 50MB、1GB、14 | 日志单文件、压缩归档总量、保留天数。活动文件为 current.log，按 UTC 日期和序号压缩。归档清理在启动或滚动时触发 |
| DIAGNOSTICS_CAPACITY | 1024 | 后端异步队列容量。关注 diagnostics.dropped 与 diagnostics.file.errors，以及标准错误 DIAGNOSTICS_WRITE_FAILED、DIAGNOSTICS_FILE_UNAVAILABLE |
| DIAGNOSTICS_ENABLED | true | 后端关闭时跳过采集、调度和管理接口。日志文件需另按服务目录管理 |
| VITE_DIAGNOSTICS_ENABLED | true | 构建前设 false 隐藏管理入口。仅隐藏页面不能代替后端角色和租户校验 |

告警每分钟计算一次，按租户、来源、错误码分组，最近 5 分钟有 5 条 ERROR 时触发。INFO 与 WARN 不触发。页面每分钟刷新活动告警。查询接口中 PARTIAL 指已知采集缺口，UNKNOWN 包含启动、异常重启及心跳不确定区间。故障期间文件不自动回灌。事件、解除后的告警及结束的缺口每天 UTC 02:00 清理超过 30 天的记录，每批 1000 条。

回退时先以关闭入口的配置构建前端，停止新请求并等待队列排空，关闭后端采集与告警，再按演练结果选择兼容包。保留 V10 表及 Flyway 历史，不以删除诊断数据解决兼容性问题。旧版自身不含 v1.1 的受管日志脱敏，应继续限制进程输出访问权限。核对登录、会话、入库和发布指针，任何一步失败时停止切换并恢复已验证的组合。

<a id="acl-ops"></a>

## v1.2 隔离升级与恢复

先备份 V10、原件与发布指针，在隔离环境演练 V11，检查原库 PUBLIC、新库 RESTRICTED 空名单。未完成全部读取链路校验前禁止向实际用户开放。发生权限异常时封闭读取入口，保留审计和授权数据，禁止直接退回无授权过滤的服务。按[回退设计](versions/v1.2/design.md)恢复兼容构建或在隔离环境核验迁移前备份。v1.1 验收与本版八个场景均通过后才可申请发布。

迁移前排空请求和入库任务，保存数据库、原件和配置的同一恢复点。核对 Flyway 版本、租户与库 ID、已发布指针及账号启用状态。V11 迁移需要更新缓存唯一约束，安排停写窗口。服务健康后按[八项用例](versions/v1.2/verification.md)抽查本租户、跨租户、撤权与新会话，关注 access.denied、access.query.errors、access.history.hidden 和 rag.cache.errors。授权变动后旧缓存失效，检索预热需使用合法授权账号。

权限故障期间禁用外部读取，保留受限库和审计。禁止仅切回旧二进制或统一改为公开。隔离恢复 V10 后核对库 ID、发布指针、文件和后续增量，重新建立授权边界并验证后再决定切换。复验命令及本次恢复覆盖范围见[交付说明书](versions/v1.2/delivery.md)。

## v1.3 隔离验证与回退

正式对照参数见[冻结清单](../verification/v1.3/lock.json)。仅在隔离评测环境启用 synthetic-evaluation 配置，此配置记录合成片段标识。普通环境检查 RET_INPUT 的路径、调用次数及分段字节数，RET_USAGE 的 promptTokens 来自 Ollama。unknown 表示计量缺失，禁止以零补齐。按追踪号关联两者，观察 rag.retrieval.requests 的 lexical_timeout、rank_timeout 和 revision_changed 以及 rag.prompt.unknown。排查时勿附带用户原文、登录信息或成员列表。

未达标时保持 RAG_RETRIEVAL_MODE=vector 和 RAG_CITATION_FILTER_ENABLED=false。隔离环境回退需重启全部候选实例，保持同一 V11 授权库和原知识版本。模式和过滤配置参与缓存指纹。先用受限账号验证历史遮蔽，再用有权账号核对历史版本、正文、完整来源及新问答。遇到越权立即封闭受影响读取。禁止绕过鉴权或手工改写历史来源。

## 2026-12-22 v1.3 CR-01 第二轮定稿

隔离候选使用 ranked 与引用过滤，规则版本隔离缓存。先做扩词、连续评分和覆盖对照。新保留题未审核不运行正式组。新结果独立存放，禁止覆盖首轮。质量或权限退化按上节回退，关闭两个开关并复验。

## v1.3 CR-02 学习验收调整

2026-12-22 批准[典型抽查与核心回归](versions/v1.3/requirements.md#cr-02-学习项目验收调整2026-12-22-用户批准)，保留失败记录，取消全量必审。接口、V11 权限、默认 vector 和发布要求不变。

## v1.4 本地生成路由

问答和 SSE 契约不变。主端沿用 OLLAMA_BASE_URL 和 RAG_GENERATION_MODEL。RAG_GENERATION_TIMEOUT 默认 180s，RAG_PRIMARY_FIRST_TIMEOUT 默认 60s。备用仅允许 synthetic-evaluation 隔离环境，显式开启 RAG_FALLBACK_ENABLED 并指定 RAG_FALLBACK_URL 回环地址及 RAG_FALLBACK_MODEL。限合成数据。主服务失败按[白名单](versions/v1.4/requirements.md)切一次，按 trace 检查 MODEL_ATTEMPT。备用不缓存。撤销开关重启，回退前复核权限及主缓存。

## v2.0 隔离只读演示

仅 synthetic-evaluation 模式，设置 ORDER_DEMO_ENABLED=true、ORDER_DEMO_URL 为 http://127.0.0.1 加临时端口、ORDER_DEMO_TOKEN 为随机服务凭据。只允许合成测试库。GET /orders 与 /orders/{id}/shipments 使用 Bearer 服务令牌及 X-Tenant、X-User，返回 owner 与 orders 或 orderId、packages。按[契约](versions/v2.0/detailed-design.md)核对归属。默认关闭，不配置生产地址。结束后撤销令牌、关闭模拟进程，演示历史不可交给旧版模型。

## v2.1 隔离模拟售后

默认关闭。仅 synthetic-evaluation 环境配置 AFT_URL=http://127.0.0.1:临时端口、AFT_READ_TOKEN，应用 V12 后先验证只读。确认夹具具备原子占用和原号查询后配置不同的 AFT_WRITE_TOKEN 及 AFT_WRITE=true，凭据用随机 32 字节十六进制值，不落库。仅绑定合成账号。启动核对未决项，页面可手动查原号。异常先关闭 AFT_WRITE 并重启所有实例，保留读凭据、台账和模拟服务记录，按脱敏追踪号人工核对，禁止重发或删除防重记录。

## v2.1-CR-01 · AFT-01 聊天核对订单（2026-12-23 定稿）

联动演示时同时配置 ORDER_DEMO_ENABLED、ORDER_DEMO_URL 与 ORDER_DEMO_TOKEN，绑定相同合成账号。旧页面刷新后重新发起咨询。回退时恢复原前端和问答分流，保留售后台账。

## v2.2 模拟工单

仅 synthetic-evaluation 和回环地址，配置 HOF_URL、HOF_READ_TOKEN，读写使用不同的随机 32 字节十六进制令牌。备份隔离库、应用 V13、全实例升级并确认健康后，再配置 HOF_WRITE_TOKEN、HOF_WRITE=true。与 ORDER_DEMO、AFT 共用同一批合成账号，核对别名和原申请引用。启动只查原号，未决超过 24 小时人工核对，双方确认终态满 7 天按小时清理。停写保留读凭据、保护行和清理凭据，核实全部活动单前不得让旧版恢复售后写入。

<a id="obs-ops"></a>
## v2.4 持久化问答观测

1. 使用有持久卷的 PostgreSQL，备份 V13 并在副本验证恢复。先保持 `RAG_OBSERVATIONS_ENABLED=false` 启动新版 API，确认 Flyway V14 成功、旧问答及原告警可用。关闭采集仍执行迁移。不要在临时演示脚本退出并清卷后检查留存。
2. API 进程设置 `DIAGNOSTICS_ENABLED=true`（默认）和 `RAG_OBSERVATIONS_ENABLED=true`（默认关闭），重启生效。常规本机环境可在仓库根目录运行 `RAG_OBSERVATIONS_ENABLED=true mvn spring-boot:run`。已有 Compose 部署在相同项目和卷配置下运行 `RAG_OBSERVATIONS_ENABLED=true docker compose up -d --build chat-api`。原管理员、网关、模型和前端启动步骤沿用前文。前端须使用含 v2.4 组件的构建。
3. 在有权读取的已发布库提问。管理员打开“异常管理 → AI 问答”，手动刷新，展开记录。精确命中时无需向量化，备用调用单独计数。缺失用量不推算。列表最多 100 条，覆盖顺序按本租户的数据库写入序号，低流量时可能长期保留。查看[接口口径](04-reference.md#obs-api)。
4. 无记录时核对应用实例、租户、开关和是否实际进入知识问答。检查受限的应用指标 `rag.observation.write`，按 reason 区分 committed、full、rollback、unknown、shutdown、capture_error。队列 256 条，单消费者，单事务锁等待 250 ms、语句 1 s。排队满或异常退出时可能丢记录，停机排空最长等 5 s。未确认提交的记录先在同库核实，禁止为补统计重发问题。不要把 Token 总数当作 GPT 账号余额。
5. 发生异常时关闭采集并重启，确认查询不再开放、原问答正常、已提交行未删除。需要回退时保留数据库卷，先在副本验证旧 API 兼容性，再恢复旧静态包和服务。核对登录、历史、问答及原异常管理，勿对已有新业务数据的库执行整库覆盖。验收及已验证边界见[记录](versions/v2.4/verification.md)。

<a id="agent-ops"></a>
## v3.0 本机客服 Agent

按 [README](../README.md) 构建应用、网关并安装前端依赖。准备本机 Ollama 和支持工具调用的 qwen3.5:4b。运行 `node verification/v2.2/demo.mjs --agent`，使用终端提供的临时账号。该入口仅让规划使用真实模型，知识问答仍用固定回答。Ctrl+C 清除本轮临时库和账号，勿用于已有业务库。

|变量|默认值|说明|
|---|---|---|
|AGENT_ENABLED|false|演示参数 --agent 启用，须同时启用 synthetic-evaluation、本机模拟订单和售后读取|
|AGENT_OLLAMA_URL|http://127.0.0.1:11434|仅允许该回环 IP 加有效端口，不跟随重定向|
|AGENT_MODEL|qwen3.5:4b|本机规划模型|

用“查一下双肩包到哪了，如果签收了还能退吗？”核对尾号 1110、包裹、可申请数量和未提交提示。检查隔离应用 app.log 的 AGENT_READ，source=ollama 表示采用模型计划，rules 表示回退。对照 planned 和 actual，追问、多单和未发货可能提前停止。模型超时 15 秒后回退，业务合计 3 秒，失败先检查接口绑定及临时只读凭据，勿重放写请求。不记录原文或凭据。

如出现归属错误、违规动作或持续异常，立即停用演示，去掉 --agent 或关闭开关重启，验证单独查物流、售后预览和知识问答。无新增迁移，持久库保留 V14 和历史，按原流程先备份，必要时回到 d858efb 的应用构建。临时追问无法恢复。
