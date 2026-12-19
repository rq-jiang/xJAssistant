# 03 概要设计与选型理由

[项目导航](01-overview.md) · [需求规格](02-requirements.md) · [接口与数据](04-reference.md)

## 组件职责

[Vue 单页应用](../frontend/src/App.vue) 管理登录、知识管理与问答状态，[Vite](../frontend/vite.config.js) 在开发环境转发 /api。独立的 [WebFlux 网关](../gateway/src/main/java/com/acme/support/gateway/config/GatewaySecurityConfiguration.java) 校验入口身份。聊天 API 使用 Spring MVC，JPA 处理会话聚合，JdbcTemplate 处理条件更新、向量查询和锁。后台调度器与消费者和聊天 API 运行在同一 JVM，扩容应用也会增加消费者数量。

会话读写按领域对象保存，适合通过仓储封装关系映射。向量距离、批量领取和带条件的发布操作依赖 PostgreSQL 语义，显式 SQL 更容易核对边界。HTTP 推理耗时长，问答先保存用户消息，推理结束再保存助手消息，两个写入之间允许失败。

## 入库与发布时序

```mermaid
sequenceDiagram
    participant A as 管理员
    participant J as 管理服务
    participant F as 文件存储
    participant D as PostgreSQL
    participant P as Outbox投递器
    participant Q as RabbitMQ
    participant W as 入库消费者
    participant B as BGE模型
    A->>J: 上传文件
    J->>F: 保存原件并计算摘要
    J->>D: 同事务写文档、版本、任务、事件
    J-->>A: 202 与任务ID
    P->>D: 领取到期事件
    P->>Q: 持久化消息
    Q-->>P: 发布确认与路由结果
    P->>D: 确认成功后标记投递
    Q->>W: 交付任务
    W->>D: 条件领取并设置租期
    W->>F: 读取原件
    W->>W: 解析、校验并切片
    loop 每批切片
        W->>B: 请求向量
        B-->>W: 返回向量列表
        W->>D: 批次事务保存切片和向量
    end
    W->>D: 任务成功、版本待发布
    A->>J: 指定文档和版本UUID发布
    J->>D: 锁定、切换指针、递增租户修订号
```

确认消息只说明投递结果。业务完成看 job.status，用户可查性看 document.published_version_id。异常分支见 K03、K06、K07。

## 在线问答决策

```mermaid
flowchart TD
    A[校验身份、会话与输入] --> B[保存用户消息]
    B --> C{整句问候}
    C -->|是| D[固定回复]
    C -->|否| E{无有效历史且缓存可用}
    E -->|是| F{精确命中}
    F -->|是| G[返回缓存答案及引用]
    F -->|否| H[问题向量化]
    E -->|否| I[问题向量化]
    H --> J{语义命中}
    J -->|是| G
    J -->|否| K[用已有向量查已发布切片]
    I --> K
    K --> L{过滤后有候选}
    L -->|否| M[无依据提示]
    L -->|是| N[构建资料上下文并流式生成]
    N -->|完整结束| O[符合条件则尝试写缓存]
    N -->|中断| P[尝试标记失败并发送错误事件]
    D --> Q[保存助手消息]
    G --> Q
    M --> Q
    O --> Q
    Q --> S[发送完整会话 done]
```

图示默认开启 RAG。关闭时非问候问题由 PlaceholderAnswerProvider 返回未启用提示。问候、缓存和无依据分支也通过回调发送内容，通常只有一段。

## 逐项实现

<a id="A01"></a>

### A01 注册与登录

[对应需求与验收](02-requirements.md#A01) · [AuthService.java](../src/main/java/com/acme/support/auth/AuthService.java)

**实现过程**　AuthController 校验输入，AuthService 按小写用户名查重，注册时从应用配置取得租户。PasswordEncoder 保存密码摘要，登录时调用 matches。签发 HS256 JWT，sub 为用户 UUID，另含 username、tenant_id、role、issuer 和到期时间。

**设计理由与代价**　统一用户名格式减少重复账号。数据库唯一约束兜住并发注册。令牌让后续请求可以独立校验身份，代价是签发后禁用用户或改变角色不会立即撤销旧令牌。

<a id="A02"></a>

### A02 访问控制与登录过期

[对应需求与验收](02-requirements.md#A02) · [SecurityConfiguration.java](../src/main/java/com/acme/support/security/SecurityConfiguration.java)

**实现过程**　Vue 在 sessionStorage 保存令牌与角色，fetch 携带 Bearer。网关与后端分别校验签名、签发方和有效期，后端将 role 映射为 ROLE_ 权限。BootstrapAdmin 在启动时按配置创建或提升管理员。

**设计理由与代价**　后端仍可被直接访问，权限不能只依赖侧栏是否可见。当前按单企业配置，注册账户共享租户，管理员角色只区分管理能力。需要部门保密时必须同时改检索、缓存和历史引用授权。

<a id="C01"></a>

### C01 会话创建与登录恢复

[对应需求与验收](02-requirements.md#C01) · [ChatController.java](../src/main/java/com/acme/support/api/ChatController.java)

**实现过程**　App.vue 的 authenticate 与 onMounted 分别处理登录和刷新。活动 ID 只用于在本次账号列表中找候选。createSession 在发 POST 前检查 messages。ChatService.create 生成 UUID、默认标题和时间。

**设计理由与代价**　让界面决定何时复用可保留刷新与登录的不同行为。约束只在前端生效，重复直调创建接口或并发新建仍可能产生多个空会话。没有扫描所有历史空会话。

<a id="C02"></a>

### C02 历史记录与个人数据边界

[对应需求与验收](02-requirements.md#C02) · [JpaChatSessionStore.java](../src/main/java/com/acme/support/infrastructure/JpaChatSessionStore.java)

**实现过程**　ChatSessionJpaRepository 按 ownerId 查询列表，按 id 与 ownerId 查询详情。JPA 映射消息和引用，保存时按消息 ID 追加。首条问题截取前 80 个 Java 字符作为标题，超出追加省略号。删除会话关联的消息由数据库级联删除。

**设计理由与代价**　组合条件能在取数据时限定归属。列表目前会加载全部消息，历史量增长后应改成摘要分页及按需详情。侧栏没有删除按钮。

<a id="C03"></a>

### C03 发送消息与问候分流

[对应需求与验收](02-requirements.md#C03) · [ChatService.java](../src/main/java/com/acme/support/application/ChatService.java)

**实现过程**　前端先插入临时消息。服务按 ownerId 加载会话并再核对 tenantId，先保存提问。isGreeting 去除标点及空白、转小写后整句匹配。其他问题委托 AnswerProvider。同步入口复用 stream 并忽略增量。

**设计理由与代价**　先落库便于断流后恢复，代价是可能有问题无回答。整句匹配防止带问候的业务问题被截走。前端 busy 仅约束本页面，多窗口缺乏会话级串行保证。

<a id="C04"></a>

### C04 流式展示、停止与失败恢复

[对应需求与验收](02-requirements.md#C04) · [ChatController.java](../src/main/java/com/acme/support/api/ChatController.java)

**实现过程**　POST 返回 SseEmitter，FutureTask 在 2 个线程、容量 8 的等待队列中执行。每 10 秒发送注释心跳。AtomicBoolean 协调完成、错误、超时与断连。浏览器用 AbortController、ReadableStream、TextDecoder 拼帧，收到 done 后替换临时会话。

**设计理由与代价**　POST 允许携带 JWT 和 JSON。心跳有助于发现断开。取消通过中断尝试停止后台任务，无法保证推理立即停止。断连后也可能已经完成保存，应以重新读取的历史为准。

<a id="K01"></a>

### K01 知识库创建和文档列表

[对应需求与验收](02-requirements.md#K01) · [KnowledgeAdminService.java](../src/main/java/com/acme/support/knowledge/application/KnowledgeAdminService.java)

**实现过程**　创建时写入当前 tenantId、createdBy 及时间。列表先校验知识库归属，使用 LATERAL 子查询取每份文档最新版本及最近任务，另按 published_version_id 关联线上版本，排除归档文档。

**设计理由与代价**　分开查询最新和已发布版本可避免误判“上传即上线”。知识库是管理分类，当前问答检索范围覆盖全租户。

<a id="K02"></a>

### K02 上传原件与追加版本

[对应需求与验收](02-requirements.md#K02) · [LocalFilesystemDocumentObjectStore.java](../src/main/java/com/acme/support/knowledge/storage/LocalFilesystemDocumentObjectStore.java)

**实现过程**　saveUpload 去除原名路径，用租户、知识库、文档及版本 UUID 构造对象键。流式写临时文件并计算 SHA-256，随后移动至目标路径。数据库事务中创建或更新文档，以最大序号加一写入版本、任务和事件。事务失败时尝试删除已写文件。

**设计理由与代价**　原件留存方便重跑，生成的对象键隔离同名文件。文件系统与数据库不能共同回滚，进程骤停可能遗留孤儿文件。校验摘要只记录内容特征，当前未按摘要自动去重。

<a id="K03"></a>

### K03 异步投递与消息恢复

[对应需求与验收](02-requirements.md#K03) · [KnowledgeOutboxPublisher.java](../src/main/java/com/acme/support/knowledge/messaging/KnowledgeOutboxPublisher.java)

**实现过程**　事务发件箱与任务同事务写入。默认每秒用 FOR UPDATE SKIP LOCKED 选取至多 20 条到期事件并租用 30 秒。发送持久化 JSON，等待确认最长 5 秒，同时检查退回消息。确认且路由成功才写 published_at，否则更新 next_attempt_at 并指数退避。

**设计理由与代价**　数据库提交与消息发送之间可能崩溃，Outbox 保留重发依据。确认后回写前宕机会重复投递。批量逐条发送也可能超过租期，消费者必须按任务状态领取，不能假定消息只到一次。

<a id="K04"></a>

### K04 文件解析与章节切片

[对应需求与验收](02-requirements.md#K04) · [HeadingAwareChunker.java](../src/main/java/com/acme/support/knowledge/ingestion/HeadingAwareChunker.java)

**实现过程**　TikaDocumentParser 用 AutoDetectParser 和 SAX 处理 h1～h6、段落、列表及表格单元，提取上限 200 万字符。HeadingAwareChunker 再识别 Markdown 标题，按句末标点拆句，过长句按码点拆分，同章节合并到约 1200 字符。跨片最多保留约 120 字符，不跨章节重叠。

**设计理由与代价**　标题路径帮助定位，重叠减轻边界截断。切片以字符估算，没有按模型 token 精确预算。表格行列关系可能丢失，未配置专门 OCR 流程。当前参数是可调默认值。

<a id="K05"></a>

### K05 批量向量化与分批写入

[对应需求与验收](02-requirements.md#K05) · [KnowledgeIngestionWorker.java](../src/main/java/com/acme/support/knowledge/ingestion/KnowledgeIngestionWorker.java)

**实现过程**　KnowledgeWorkerReadinessMonitor 默认每 10 秒查看 /api/tags。worker 取对象并解析后，以每批 16 条调用 /api/embed，默认 BGE-M3、1024 维、truncate=false。外部请求在批次写事务之前。首批写入先删除该版本旧切片，向量随外键级联删除。每批提交文本与向量，最终事务写 READY 和 SUCCEEDED。

**设计理由与代价**　缩短数据库事务，降低单批失败代价。重跑会从头计算，已提交批次可能暂留，依靠发布指针隔离。模型列表可见不代表推理一定成功。

<a id="K06"></a>

### K06 进度、失败恢复与重新入库

[对应需求与验收](02-requirements.md#K06) · [ExpiredKnowledgeJobRecovery.java](../src/main/java/com/acme/support/knowledge/ingestion/ExpiredKnowledgeJobRecovery.java)

**实现过程**　条件 UPDATE 领取 QUEUED 或租约过期的 PROCESSING 任务，计数加一。切阶段和每批向量化前续租 30 分钟。监听容器本地退避重试，默认最多 5 次。每分钟扫描过期任务，按次数失败或写新 Outbox 事件。retryJob 锁版本、核对租户、最新失败任务和未归档状态，再同事务创建新任务和事件。

**设计理由与代价**　租约允许接替失联进程。缺少按执行批次校验的所有权令牌，极慢旧任务恢复后仍有竞争风险。已捕获并标记失败的任务可能正常确认，死信队列无法替代失败任务表。界面靠刷新，暂无完成推送。

<a id="K07"></a>

### K07 人工发布与版本切换

[对应需求与验收](02-requirements.md#K07) · [KnowledgeAdminService.java](../src/main/java/com/acme/support/knowledge/application/KnowledgeAdminService.java)

**实现过程**　publishVersion 在事务内对文档与候选版本 FOR UPDATE，校验状态。不同的旧版本改为 SUPERSEDED，新版改为 PUBLISHED，更新 published_version_id，仅指针变化时递增 tenant_knowledge_revision。前端发送 latestVersionId 而非展示序号。

**设计理由与代价**　指针切换与版本号递增一起提交，读者不会看到只更新了一半的数据库状态。现有接口不能直接重新发布 SUPERSEDED 版本，同名新文档也不会自动替代原文档。

<a id="R01"></a>

### R01 精确及语义答案缓存

[对应需求与验收](02-requirements.md#R01) · [RagAnswerCache.java](../src/main/java/com/acme/support/knowledge/cache/RagAnswerCache.java)

**实现过程**　问题按 NFKC、小写、去标点与空白规范化。先查规范文本，未命中再对问题向量用余弦相似度查最高一条，默认至少 0.96。两路均限定租户、当前修订号、生成指纹与到期时间。命中记录次数和时间。缓存异常记指标并允许继续正常链路。

**设计理由与代价**　共享 PostgreSQL 简化部署。规范化可能合并 1.5 与 15，语义阈值也无法保证金额、否定词或主体一致。个性化业务需要绕开共享答案缓存。当前没有并发请求合并。

<a id="R02"></a>

### R02 知识更新与缓存时效

[对应需求与验收](02-requirements.md#R02) · [TenantKnowledgeRevisionService.java](../src/main/java/com/acme/support/knowledge/application/TenantKnowledgeRevisionService.java)

**实现过程**　无记录时初始化 revision=1。读取缓存 JOIN 当前修订行，写入用 INSERT SELECT 限制修订号等于生成前的快照，再按租户、修订号、指纹、问题冲突更新。默认有效期 168 小时，启用时每小时清理过期行。指纹包含生成模型、温度、思考开关、输出上限、系统提示词及其版本、向量模型和维度。

**设计理由与代价**　检索覆盖整个租户，新增文件也可能影响旧答案，因此采用租户统一失效。发布频繁会降低命中率。指纹未覆盖 Top K、最低分等参数，调整检索策略时要考虑旧缓存。

<a id="R03"></a>

### R03 按已发布资料召回与无依据回复

[对应需求与验收](02-requirements.md#R03) · [KnowledgeRetriever.java](../src/main/java/com/acme/support/knowledge/retrieval/KnowledgeRetriever.java)

**实现过程**　以本轮原始问题生成向量。连接 embedding、chunk、version、document 四表，限定模型键、切片与文档租户、未归档和发布指针。按 <=> 余弦距离升序取前 6 条，在 Java 按 1−距离 ≥ 0.35 过滤。每条截取前 720 个 Java 字符作摘录。

**设计理由与代价**　统一向量空间可处理同义表达。当前知识向量表未建近似索引，规模增长时应测量查询计划。缺少关键词通路、重排和追问改写。阈值是配置值，不能解释成正确率。

<a id="R04"></a>

### R04 有依据生成与来源回看

[对应需求与验收](02-requirements.md#R04) · [RagAnswerProvider.java](../src/main/java/com/acme/support/knowledge/generation/RagAnswerProvider.java)

**实现过程**　过滤失败消息后分离当前提问，最多取前面最近 8 条消息。将标题、章节和摘录编号放入 knowledge_context，问题放入 user_question。OllamaChatModel 调用 /api/chat，按行解析 NDJSON。完整结果先尝试写缓存，再由 ChatService 保存回答和引用 JSON。

**设计理由与代价**　区分资料和指令并限制上下文长度，减少无关内容。检索到的摘录也直接作为生成上下文，后半段可能缺失。引用列表是召回候选，未验证每个事实和编号，模型自己生成的拒答仍可能带候选并被缓存。

<a id="O01"></a>

### O01 错误提示、追踪与运行指标

[对应需求与验收](02-requirements.md#O01) · [Failure.java](../src/main/java/com/acme/support/application/Failure.java)

**实现过程**　GatewayErrors 创建 X-Trace-Id，RequestTrace 复用合法值或生成新值。异步任务显式传入 MDC。Spring Security、MVC Advice 和 SSE 分别处理各自阶段。失败时尝试将 failure_code 写入原用户消息，后续上下文跳过该消息。Micrometer 按结果或阶段累计。

**设计理由与代价**　过滤器和已开始的流不都能由 MVC Advice 接管。分层处理共享响应字段。数据库不可用时失败标记也可能写不进去。当前没有跨队列统一追踪、外部告警或完整运行验证。

## 并发案例：发布发生在生成期间

| 时刻 | 请求 A | 管理员与新请求 |
|---|---|---|
| T1 | 无历史，记录修订号 10，缓存未命中 | 文档指向 V1 |
| T2 | 读到 V1 切片，开始生成 | V2 已 READY |
| T3 | 继续流式输出 | 发布 V2，指针和修订号 11 一起提交 |
| T4 | 用修订号 10 尝试写缓存，条件不成立 | 新查询按 11 查缓存，未命中时查 V2 |
| T5 | 可保存基于 V1 的历史回答 | 旧缓存等待过期清理 |

如果缓存写入先于发布提交，行仍属于修订号 10，发布后的新查询无法复用。已有对话的历史文本仍可能影响后续生成，严格要求政策即时生效时还需按来源版本过滤历史。
