# 03 概要设计与选型理由

**v1.0 存量基线**　对应 [v1.0 需求](02-requirements.md)。后续版本按[路线图](roadmap.md)单独编写设计，本文中的改进建议不自动进入实施范围。

[项目导航](01-overview.md) · [需求规格](02-requirements.md) · [接口与数据](04-reference.md)

## 阅读路线

本文以业务代码 `127d60f` 为起点，A02、R01 和 K04 按 2026-12-20 用户确认的 v1.0-CR-01～03 修订。每项需求先概括实现与取舍，再展开调用顺序、写入结果和异常分支。示例中的制度、分数、修订号及并发时间线用于推演，未在实际业务数据上测量。默认参数来自[后端配置](../src/main/resources/application.yml)。标有“后续”“可考虑”等字样的改进尚未落地。

| 想弄清的问题 | 阅读顺序 |
|---|---|
| 登录后谁决定用户能访问什么？ | [A01 签发身份](#A01) → [A02 网关、后端与资源授权](#A02) |
| 为什么刷新和重新登录打开的会话不同？ | [C01 前端决策](#C01) → [C02 个人会话读写](#C02) |
| 已经看到消息，为什么刷新后不一定还在？ | [C03 两次保存](#C03) → [C04 流式生命周期](#C04) → [O01 故障复盘](#O01) |
| 上传返回成功后，文件和消息分别在哪里？ | [K01 管理视图](#K01) → [K02 原件与事务](#K02) → [K03 投递确认](#K03) |
| 文档如何变成可检索的向量？ | [K04 解析与切片](#K04) → [K05 批量向量化](#K05) → [K06 失败恢复](#K06) → [K07 发布](#K07) |
| 修改制度后会不会复用旧答案？ | [R01 缓存命中](#R01) → [R02 修订与写入](#R02) → [发布期间的在途请求](#publish-race) |
| 用户问一句报销问题，模型到底看到了什么？ | [R03 召回算例](#R03) → [R04 提示词与生成](#R04) |
| 如何检查以上设计是否符合预期？ | [跨模块验证清单](#checks) · [运行手册](05-operations.md) |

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
    C -->|否| E{无有效历史且缓存启用且无数字或金额标记}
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

#### 从登录表单到可用的身份

1. [AuthController.Credentials](../src/main/java/com/acme/support/auth/AuthController.java) 同时约束登录和注册。用户名允许英文字母、数字、下划线、点、@ 和短横线，长度 3～80。密码非空白且长度 8～128。参数校验早于 Service，带首尾空格的用户名会先被正则拦下。
2. 注册事务依次做 `existsByUsername → encode → save → issue`。用户 ID 由服务端生成，普通用户的租户来自配置，表单没有指定角色的入口。两次并发请求都通过存在性检查时，最终由唯一约束裁决。令牌虽在事务方法内构造，提交失败时控制器不会正常返回它。
3. 登录走只读事务。`findByUsername → isEnabled → matches` 任何一步不通过都返回同一条凭据错误，前端无法据此区分账号被禁用或密码错误。注册查重主动抛出的异常同样映射为 401，并发导致的完整性异常则映射为 409。
4. `issue` 将用户记录投影成令牌和展示字段。默认有效期两小时，令牌里的 `sub` 用于定位个人会话，`tenant_id` 用于限制企业知识，`role` 用于管理权限。登录响应里的 role 给界面选择入口，后端从已经验证的令牌重新取值。

**角色变更案例**　[BootstrapAdmin](../src/main/java/com/acme/support/knowledge/auth/BootstrapAdmin.java) 提升既有账户后，用户用旧令牌访问管理接口仍可能被拒绝。重新登录才会签发包含新角色的令牌。若未来要求停用账号后立即失效，可在敏感操作前核对账户状态或权限版本，这会增加每次访问的查询成本。

<a id="A02"></a>

### A02 访问控制与登录过期

[对应需求与验收](02-requirements.md#A02) · [SecurityConfiguration.java](../src/main/java/com/acme/support/security/SecurityConfiguration.java)

**实现过程**　Vue 在 sessionStorage 保存令牌与角色，fetch 携带 Bearer。网关与后端分别校验签名、签发方和有效期，后端将 role 映射为 ROLE_ 权限。BootstrapAdmin 在启动时按配置创建或提升管理员。

**设计理由与代价**　后端仍可被直接访问，权限不能只依赖侧栏是否可见。当前按单企业配置，注册账户共享租户，管理员角色只区分管理能力。需要部门保密时必须同时改检索、缓存和历史引用授权。

#### v1.0-CR-01　按登录周期隔离前端状态

1. 认证成功即丢弃应用内的凭据表单。主动退出、带令牌的业务请求返回 401、初始化失败退出统一调用 `logout`，移除令牌和角色，停止旧流及未结束的普通请求。401 把提示和追踪号带回登录页，403 和错误密码保留各自的错误语义。
2. `main.js` 以 Vue 的 key 区分登录周期，重建 `App.vue`，只传递一次性提示。新实例默认登录模式，草稿、表单、文件、历史和忙碌状态均取初值。旧响应不能写入新实例或再次退出，避免只清几个字段时遗漏新表单。相比整页重新加载，无需重新请求静态资源。
3. `support-chat-active-session-id` 按 C01 保留，必须先在当前用户列表匹配。客户端取消不能回滚已经提交的写操作。无需接口或数据库变更，浏览器自身的密码管理器不受应用控制。
4. 通过独立浏览器上下文复验注册、退出换号、401、管理页及延迟请求，记录字段是否为空，不采集密码。回退前端时，共用设备须关闭原标签页再换号。

#### 一次请求经过的三道检查

| 检查位置 | 它能看到什么 | 失败时谁负责处理 |
|---|---|---|
| 浏览器 `authenticate` | 登录响应角色和当前页面 | 在知识页用 USER 登录会在保存新令牌前提示权限不足 |
| [网关过滤链](../gateway/src/main/java/com/acme/support/gateway/config/GatewaySecurityConfiguration.java) | Bearer、签发方和有效期 | 受保护请求身份无效时直接返 401，业务控制器不会运行。网关没有为管理路径单独判断 ADMIN |
| 后端过滤链及业务层 | 验证后的 JWT、路径、目标资源 | 管理路径和 metrics 要求 ADMIN，角色不足返 403。通过后仍需按资源归属查询 |

例如，管理员提交另一个租户的知识库 UUID。身份与角色检查都可以通过，但 `requireKnowledgeBase` 归属查询必须同时匹配当前租户，找不到时按资源不存在处理。相反，个人会话没有管理员全量读取入口，管理员也要符合 owner 条件。

**过期与断网怎么区分**　普通 JSON 请求和聊天流启动时都调用 `expireSessionOnUnauthorized`。只有请求带过令牌、路径不属于认证接口且返回 401，才走这个过期分支。它清除令牌、角色、会话列表并提示重新登录。403 代表没有操作权限，网络异常没有 HTTP 状态码。刷新页面的 `onMounted` 还有独立的异常处理，初始化加载失败也会退出，不能根据出现登录页就断定 JWT 已过期。流已经打开后，前端不再逐帧重新校验令牌。

<a id="C01"></a>

### C01 会话创建与登录恢复

[对应需求与验收](02-requirements.md#C01) · [ChatController.java](../src/main/java/com/acme/support/api/ChatController.java)

**实现过程**　App.vue 的 authenticate 与 onMounted 分别处理登录和刷新。活动 ID 只用于在本次账号列表中找候选。createSession 在发 POST 前检查 messages。ChatService.create 生成 UUID、默认标题和时间。

**设计理由与代价**　让界面决定何时复用可保留刷新与登录的不同行为。约束只在前端生效，重复直调创建接口或并发新建仍可能产生多个空会话。没有扫描所有历史空会话。

#### 页面状态决策表

| 入口 | 当前数据 | 行为及请求 |
|---|---|---|
| 登录问答页 | 记住的 ID 在当前列表里，且会话为空 | 复用该对象，不发创建请求 |
| 登录问答页 | 记住的 ID 不在列表中 | 只看列表首项。首项为空则复用，有消息或列表为空则 POST 创建 |
| 登录问答页 | 记住的会话有消息，另外还有空会话 | 直接新建，其他空会话不会参与匹配 |
| 带有效令牌刷新 | 有历史 | 优先打开记住的会话，否则打开首项，均发 GET 详情，有消息也可继续 |
| 带有效令牌刷新 | 列表为空 | 保持未选中，首次发送时先创建再提交消息 |
| 手动点击新对话 | 当前对象存在且消息为空 | 关闭历史面板，显示“当前已经在新会话中，无需重复开启。” |

`logout` 保留 `support-chat-active-session-id`，因此同一标签页再次登录仍有恢复线索。账号 B 接替账号 A 登录时，前端只在 B 的列表中匹配该 ID。`updateSession` 每次更新都会按 ID 替换同一项，并按更新时间重排。若产品要求跨设备最多一个空会话，需要在后端增加原子“查找或创建”能力，单纯禁用按钮无法处理两个标签页同时提交。

<a id="C02"></a>

### C02 历史记录与个人数据边界

[对应需求与验收](02-requirements.md#C02) · [JpaChatSessionStore.java](../src/main/java/com/acme/support/infrastructure/JpaChatSessionStore.java)

**实现过程**　ChatSessionJpaRepository 按 ownerId 查询列表，按 id 与 ownerId 查询详情。JPA 映射消息和引用，保存时按消息 ID 追加。首条问题截取前 80 个 Java 字符作为标题，超出追加省略号。删除会话关联的消息由数据库级联删除。

**设计理由与代价**　组合条件能在取数据时限定归属。列表目前会加载全部消息，历史量增长后应改成摘要分页及按需详情。侧栏没有删除按钮。

#### 从两张表还原一段会话

- **读路径**　`sessions → findAll → findAllByOwnerIdOrderByUpdatedAtDesc`。仓储在只读事务内将 [会话实体](../src/main/java/com/acme/support/persistence/ChatSessionEntity.java) 的消息按 createdAt 升序还原成领域对象。`toDomain` 同时解析每条消息的引用 JSON，随后控制器转换为 SessionView。即使侧栏只展示标题和时间，也要传输历史正文和引用。某条引用 JSON 无法解析时，整个列表请求也可能失败。
- **写路径**　`save` 在事务中再次按会话 ID 和用户 ID 读取，找不到时构造新实体。先更新标题与时间，再把数据库已有消息 ID 放进集合，逐条添加集合外的消息。已有消息的失败状态另走 `markFailed` 的定向 UPDATE。集合只防止同一条消息在保存完整会话时重复插入，用户重发相同正文仍会得到新 UUID。
- **删除路径**　`ChatService.delete` 先检查存在性，再按归属删除。删除前没有与正在生成的回答互斥。若删除发生在两次保存之间，第二次保存有可能重建会话。要支持可靠的生成中删除，可引入删除标记，并让追加消息以会话存在且未删除为条件。

**数据边界**　列表、详情和删除以 ownerId 为条件，发送时额外检查 tenantId。切换租户归属时应复核旧会话的读取规则。若历史量变大，第一步可让侧栏接口只返回 ID、标题、更新时间和消息数量，保留空会话判断所需信息，再为消息详情增加游标。

<a id="C03"></a>

### C03 发送消息与问候分流

[对应需求与验收](02-requirements.md#C03) · [ChatService.java](../src/main/java/com/acme/support/application/ChatService.java)

**实现过程**　前端先插入临时消息。服务按 ownerId 加载会话并再核对 tenantId，先保存提问。isGreeting 去除标点及空白、转小写后整句匹配。其他问题委托 AnswerProvider。同步入口复用 stream 并忽略增量。

**设计理由与代价**　先落库便于断流后恢复，代价是可能有问题无回答。整句匹配防止带问候的业务问题被截走。前端 busy 仅约束本页面，多窗口缺乏会话级串行保证。

#### 一轮消息的提交顺序

`SendMessage` 先校验非空白、最长 4000，控制器再 trim。流式入口在线程池中调用 `ChatService.stream`，同步入口在请求线程调用 `send`。两者共享以下步骤。

| 步骤 | 持久化结果 | 此时失败会怎样 |
|---|---|---|
| 加载会话并验证归属 | 无新记录 | 不产生提问，不调用模型 |
| 生成用户消息 ID，追加到领域对象并第一次 save | 提问和可能变化的标题一起提交 | 本次 save 在回答处理的 try 块之前，失败时不会执行后续 markFailed |
| 问候匹配或调用 AnswerProvider | 提问已存在，增量只发给浏览器 | 捕获运行时异常后按用户消息 ID 标失败，已展示的片段不会单独入库 |
| 追加助手消息并第二次 save | 正文和引用一起保存 | 写入失败仍尝试标记原提问。生成结果有可能已经进入缓存 |
| 控制器发 done | 会话保存已经返回 | 写网络失败不会撤回已提交的回答 |

**用三句话验证分流**　“你好！”规范后匹配固定集合，直接回复并保存空引用。“你好，请问怎么报销？”保留业务词，进入问答提供器。“谢谢”不在固定集合中，也会进入提供器。若先问候再问报销，前一轮问候已经形成两条有效历史，因此这次报销问题会跳过共享问答缓存。

**并发风险**　两个页面同时对同一个会话发问时，先完成推理的一方可能先落库。现有消息没有请求关联 ID，时间顺序不能可靠表示哪条回答对应哪次提问。若要支持多端重试，可引入客户端请求 ID 和会话内唯一约束，另用轮次 ID 关联成对消息。

<a id="C04"></a>

### C04 流式展示、停止与失败恢复

[对应需求与验收](02-requirements.md#C04) · [ChatController.java](../src/main/java/com/acme/support/api/ChatController.java)

**实现过程**　POST 返回 SseEmitter，FutureTask 在 2 个线程、容量 8 的等待队列中执行。每 10 秒发送注释心跳。AtomicBoolean 协调完成、错误、超时与断连。浏览器用 AbortController、ReadableStream、TextDecoder 拼帧，收到 done 后替换临时会话。

**设计理由与代价**　POST 允许携带 JWT 和 JSON。心跳有助于发现断开。取消通过中断尝试停止后台任务，无法保证推理立即停止。断连后也可能已经完成保存，应以重新读取的历史为准。

#### 流式调用中的三个完成时点

```mermaid
sequenceDiagram
    participant V as Vue
    participant C as ChatController
    participant T as 工作线程
    participant D as PostgreSQL
    participant M as Ollama
    V->>V: 展示临时提问并清空输入框
    V->>C: POST 携带 JWT 和 content
    C->>T: 提交 FutureTask
    C-->>V: 通过 SseEmitter 异步响应
    T->>D: 提交用户消息
    T->>M: 有候选时发起生成
    loop 每个非空内容段
        M-->>T: NDJSON
        T-->>V: 回调发送 delta
    end
    alt 模型完整结束且保存成功
        M-->>T: done 为 true
        T->>D: 提交助手消息及来源
        T-->>V: SSE done 携带完整会话
        V->>V: 读到流结束后替换临时对象
    else 生成期间异常且连接可写
        T->>D: 尝试标记原提问失败
        T-->>V: SSE error 和追踪编号
        V->>C: GET 会话核对已保存状态
    end
```

模型的 `done=true`、服务端会话提交、浏览器收到 `event: done` 分别代表三个时点。浏览器看到最后一个字时，后两个时点都可能还没发生。Vue 按空行分帧，首个 delta 创建临时助手消息，后续只拼接正文。读到 EOF 仍无 done 会走失败恢复。具体报文见[事件示例](04-reference.md)。

#### 资源预算和取消

[执行器配置](../src/main/java/com/acme/support/config/ChatStreamConfiguration.java) 限制单实例同时执行 2 个流式任务，另外允许 8 个等待。假定前 10 个请求都未释放位置，第 11 个提交会被拒绝，映射为 CHAT_BUSY。心跳在提交任务前就安排，因此收到 keepalive 只能说明连接可写，任务还可能在排队。

- SSE 设为 420 秒，浏览器在 `sendMessage` 中设 430 秒总截止时间，后者还包含必要的创建会话请求。心跳不重置前端计时器。模型客户端有独立的读取超时，两端的计时起点不同。
- 点击停止触发 `AbortController.abort`。后端通过写失败、超时或完成回调获知连接状态。`ended.compareAndSet(false,true)` 让同一请求只有一个终止分支取得处理权，避免同时发 done 和 error。它不能跨进程取消已交给模型的工作。
- 如果仍登录，前端优先 GET 会话。最后一条已是同文提问时不重复填回输入框，否则尝试恢复草稿。重读也失败时移除本地临时消息。这个判断依赖正文，遇到重复提问或并发发送时不能当作幂等凭证。

<a id="K01"></a>

### K01 知识库创建和文档列表

[对应需求与验收](02-requirements.md#K01) · [KnowledgeAdminService.java](../src/main/java/com/acme/support/knowledge/application/KnowledgeAdminService.java)

**实现过程**　创建时写入当前 tenantId、createdBy 及时间。列表先校验知识库归属，使用 LATERAL 子查询取每份文档最新版本及最近任务，另按 published_version_id 关联线上版本，排除归档文档。

**设计理由与代价**　分开查询最新和已发布版本可避免误判“上传即上线”。知识库是管理分类，当前问答检索范围覆盖全租户。

#### 管理页怎样拼出一行文档

`createKnowledgeBase` 对名称去除首尾空格，使用数据库的租户与名称联合唯一约束处理并发重名。重复键被转换为可读的业务错误。写入 JDBC 时间参数前显式执行 `Timestamp.from(now)`，查询时再转回 Instant。这样避免 PostgreSQL 驱动在绑定原生 Instant 时无法推断 SQL 类型。

`loadKnowledgeBases` 保留仍然有效的选中库，否则选创建时间最新的库。没有可选库时清空文档。`listDocuments` 从未归档文档出发，按下面三个彼此独立的问题拼出视图。

| 管理员关心的问题 | 取数依据 | V1 已发布、V2 手动重试中的示例 |
|---|---|---|
| 最近上传的是哪一版 | 按文档取 version_number 最大的版本 | latestVersion=2，latestVersionId 指向 V2 |
| 新版本最近发生了什么 | 在该版本下按任务 created_at 倒序取一条 | latestJobId 指向当前任务，stage 可能为 EMBED |
| 用户此时能查到什么 | 单独沿文档 published_version_id 连接版本 | publishedVersion=1，仍查 V1 |

使用 `LEFT JOIN LATERAL` 可以为每份文档独立取一行，避免多次重试把同一篇文档重复展示。代价是列表只给出最新版本的最近一次任务。若需要还原历史重试过程，应按版本关联所有任务，不能把这个列表当作审计记录。

<a id="K02"></a>

### K02 上传原件与追加版本

[对应需求与验收](02-requirements.md#K02) · [LocalFilesystemDocumentObjectStore.java](../src/main/java/com/acme/support/knowledge/storage/LocalFilesystemDocumentObjectStore.java)

**实现过程**　saveUpload 去除原名路径，用租户、知识库、文档及版本 UUID 构造对象键。流式写临时文件并计算 SHA-256，随后移动至目标路径。数据库事务中创建或更新文档，以最大序号加一写入版本、任务和事件。事务失败时尝试删除已写文件。

**设计理由与代价**　原件留存方便重跑，生成的对象键隔离同名文件。文件系统与数据库不能共同回滚，进程骤停可能遗留孤儿文件。校验摘要只记录内容特征，当前未按摘要自动去重。

#### 上传的三段边界

1. **受理前检查**　Servlet 默认限制单文件 20 MB、整个请求 21 MB，业务层还会检查非空、大小及扩展名。校验知识库归属后，追加版本还要确认文档属于该库和租户且未归档。此时只确定允许受理，文件内容能否解析要到 [K04](#K04) 才知道。
2. **数据库事务之前**　新上传分配 documentId，追加版本复用原 documentId。两条路径都新建 versionId 和 jobId。`DigestInputStream` 在保存原件时顺便计算摘要。对象键形如 `租户UUID/库UUID/文档UUID/版本UUID.pdf`。将大文件 I/O 放在事务外可以缩短文档行的锁定时间。
3. **数据库事务之内**　新文档用去掉扩展名的文件名生成标题，最多 300 个 Java 字符。追加时先 UPDATE 文档时间，两个并发追加因此会竞争同一文档行。随后读取最大版本号并加一，版本表还有文档内序号唯一约束。插入版本 QUEUED、任务 QUEUED/PARSE 和未投递事件后一起提交，返回 202。此时不依赖 RabbitMQ 在线。

**三种失败结果**　文件保存报错时尚未创建任务。数据库操作抛出运行时异常时尝试删除文件，删除失败会附加到原异常。客户端丢失 202 时数据库可能已经提交，应先刷新列表核对。直接重传到“新增文档”会生成另一个 documentId，两篇同名资料日后可以同时参与检索。更新制度应走[追加版本接口](04-reference.md)。

<a id="K03"></a>

### K03 异步投递与消息恢复

[对应需求与验收](02-requirements.md#K03) · [KnowledgeOutboxPublisher.java](../src/main/java/com/acme/support/knowledge/messaging/KnowledgeOutboxPublisher.java)

**实现过程**　事务发件箱与任务同事务写入。默认每秒用 FOR UPDATE SKIP LOCKED 选取至多 20 条到期事件并租用 30 秒。发送持久化 JSON，等待确认最长 5 秒，同时检查退回消息。确认且路由成功才写 published_at，否则更新 next_attempt_at 并指数退避。

**设计理由与代价**　数据库提交与消息发送之间可能崩溃，Outbox 保留重发依据。确认后回写前宕机会重复投递。批量逐条发送也可能超过租期，消费者必须按任务状态领取，不能假定消息只到一次。

#### 从数据库事件到消费者

[消息拓扑](../src/main/java/com/acme/support/knowledge/messaging/KnowledgeMessagingConfiguration.java) 使用 `knowledge.events` 交换机，路由键 `knowledge.ingestion.requested`，主队列 `knowledge.ingestion`。消息体只含 eventId、jobId、eventType、createdAt。eventId 同时作为消息 ID 和发布确认关联 ID。消费者以 jobId 回查版本及原件路径，避免把整份文档和向量写进队列。

| 中断位置 | 数据库中能看见什么 | 后续动作 |
|---|---|---|
| 上传提交后，发布器尚未运行 | 任务 QUEUED，事件未发布 | 下一轮扫描到期行 |
| `claimBatch` 领取后进程退出 | 事件 attempt_count 增加且租期未到 | 租期结束后其他实例可再领 |
| 收到 nack、超时或消息无法路由 | 未写 published_at，记录 last_error | 释放租约并延后 next_attempt_at |
| 消息进队列，写确认时间前退出 | 消费者可能已完成任务，事件仍可再发 | 消费者按 jobId 条件领取，已成功则直接返回 |
| 写入 published_at，消费者尚未启动 | 事件已发布，任务仍 QUEUED | 检查队列与向量模型就绪状态，不再由普通发件箱扫描重发 |

`claimBatch` 用一条带 CTE 的 UPDATE RETURNING 完成选择和租用，跳过其他事务已经锁住的行。没有为等待网络确认一直占用行锁。重投延迟为 `min(300, 2^min(attempt_count, 8))` 秒，依次为 2、4、8，最终到 256 秒。轮询采用 fixedDelay，上一批处理时间也会影响实际间隔。20 条串行等待确认时，理论等待量可达 100 秒，超过 30 秒租期。多实例场景可能重投同一个事件。

**为什么不用一次直接发送**　先发消息再提交数据库，消费者可能查不到任务而把它当成过时消息。先提交再直接发送，进程退出会留下没有投递依据的任务。发件箱解决了两种写入之间的恢复问题，仍需 [K06](#K06) 防止重复执行。

<a id="K04"></a>

### K04 文件解析与章节切片

[对应需求与验收](02-requirements.md#K04) · [HeadingAwareChunker.java](../src/main/java/com/acme/support/knowledge/ingestion/HeadingAwareChunker.java)

**实现过程**　TikaDocumentParser 用 AutoDetectParser 和 SAX 处理 h1～h6、段落、列表及表格单元，提取上限 200 万字符。HeadingAwareChunker 再识别 Markdown 标题，按句末标点拆句，过长句按码点拆分，同章节合并到约 1200 字符。跨片最多保留约 120 字符，不跨章节重叠。

**设计理由与代价**　标题路径帮助定位，重叠减轻边界截断。切片以字符估算，没有按模型 token 精确预算。表格行列关系可能丢失，未配置专门 OCR 流程。当前参数是可调默认值。

#### v1.0-CR-03　只将 Tika 正文事件交给结构处理器

`AutoDetectParser → BodyContentHandler → StructuredTextHandler`。Tika 自带的 SAX 过滤器只转交 XHTML body 内的内容，head 中的 title 等属性不会进入 looseText。保留 MIME 检测、正文内的标题层次、散文段落及 200 万字符上限。按结构过滤可保留标题同名正文，字符串黑名单容易漏掉任意标题。

没有正文时沿用 DocumentParseException 和 Worker 的 PARSE 失败分支，任务与版本 FAILED，不发 embedding 请求。用 PDFBox 生成纯图和含文字层样本，再用真实上传检查失败、零切片和 OCR 提示。本次不增加 OCR、迁移或自动清洗历史资料。已入库的旧文件需检查后按新版本重新上传。若回退解析器，先暂停发布可疑资料。

#### 不同格式如何进入同一条处理链

[TikaDocumentParser.parse](../src/main/java/com/acme/support/knowledge/ingestion/TikaDocumentParser.java) 把原文件名作为资源名，同时传入文件流。Tika 输出 MIME 元数据与结构事件。Worker 拿到解析结果后再用 `validateDetectedType` 核对扩展名。上传时填写的 content_type 仅由扩展名推导。

| 格式 | Worker 接受的检测类型 | 结构保留与风险 |
|---|---|---|
| PDF | application/pdf | 依赖可提取的文本及阅读顺序。无文字的扫描件会失败，双栏排版可能串行 |
| DOCX | application/vnd.openxmlformats-officedocument.wordprocessingml.document | 解析器输出标题标签时能建立章节层级，只把普通段落加粗未必有标题标签 |
| TXT | text/ 开头或 application/octet-stream | 可以没有路径。换行帮助分句，同一章节的短行仍可能合并 |
| MD | 与 TXT 相同 | 额外识别行首 1～6 个井号加空白的标题。规则也会作用于其他格式提取出的文本行 |

`StructuredTextHandler` 维护六级标题数组。收到同级新标题时覆盖该级并清空更深层，段落、列表和表格单元结束时写出 `TextSegment(sectionPath,text)`。换行统一，连续空白压缩。提取超过上限会抛错，避免静默截断后把残缺文档发布。只有标题却没有可切正文时，同样不能进入向量化。

#### 切片推演

假设解析后仍保留如下 Markdown 文本，且没有额外的 Tika 标题路径。以下制度内容仅用于演示。

```text
# 差旅制度
## 报销材料
提交电子发票。附审批单。
## 提交时限
返程后十个工作日内提交。
```

| chunk_index | section_path | content |
|---|---|---|
| 0 | 差旅制度 > 报销材料 | `提交电子发票。` 和 `附审批单。` 之间有换行 |
| 1 | 差旅制度 > 提交时限 | 返程后十个工作日内提交。 |

标题用于定位，不单独生成正文向量。即使两个片段加起来远小于 1200，路径变化也会强制换片。若某一节只有“必须提供原件”，关键名词只出现在标题中，向量召回就可能遗漏该节。可在评测中对比“仅正文”和“路径加正文”的召回率，修改入库文本后需重建相应向量。

**同一章节如何处理超长文本**　先按中英文句号、问号、感叹号和分号等切句，再将超长单句按码点切开。假设当前片已有 1100 个普通汉字，下一句 180 字，加一个换行后超过 1200。先输出旧片，再取旧片末尾最多 `min(120,1200−180−1)=120` 字，新片约 301 字。若下一段正好 1200 字，尾部空间为零。代码在容量计算时用 Java length，截取时用码点，因此包含补充平面字符时长度可能有差异。

<a id="K05"></a>

### K05 批量向量化与分批写入

[对应需求与验收](02-requirements.md#K05) · [KnowledgeIngestionWorker.java](../src/main/java/com/acme/support/knowledge/ingestion/KnowledgeIngestionWorker.java)

**实现过程**　KnowledgeWorkerReadinessMonitor 默认每 10 秒查看 /api/tags。worker 取对象并解析后，以每批 16 条调用 /api/embed，默认 BGE-M3、1024 维、truncate=false。外部请求在批次写事务之前。首批写入先删除该版本旧切片，向量随外键级联删除。每批提交文本与向量，最终事务写 READY 和 SUCCEEDED。

**设计理由与代价**　缩短数据库事务，降低单批失败代价。重跑会从头计算，已提交批次可能暂留，依靠发布指针隔离。模型列表可见不代表推理一定成功。

#### 模型就绪和实际调用

[就绪监视器](../src/main/java/com/acme/support/knowledge/ingestion/KnowledgeWorkerReadinessMonitor.java) 管理默认不自动启动的监听器。`isAvailable` 在模型列表的 name 或 model 中查找配置名或带标签的同名前缀。就绪时启动，失去可用性时停止。它仅控制入库消费，在线提问仍会按自己的路径尝试调用模型。默认每个实例一个消费者，prefetch 为 1，一个大文件就可能让后面的任务排队。

[向量客户端](../src/main/java/com/acme/support/knowledge/ingestion/OllamaEmbeddingProvider.java) 按切片顺序发送正文。下面用两条文本展示实际字段。

```json
{"model":"bge-m3","input":["提交电子发票。\n附审批单。","返程后十个工作日内提交。"],"truncate":false,"keep_alive":"10m"}
```

返回的 embeddings 数量必须等于输入条数，每条长度必须等于配置维度，并逐个检查数值有限性。随后转为 float 数组，按相同下标配对。Worker 为每片生成 chunkId，先写文本和路径，再用该 ID、`ollama:bge-m3` 及 `CAST(? AS vector)` 写向量。标题和路径另存，未拼入 input。客户端未收到逐项 ID，依赖模型服务按输入顺序返回。

#### 35 片文档的事务边界

| 顺序 | 外部调用与事务 | 此时崩溃后可见的数据 |
|---|---|---|
| 第 1 批 | 请求 0～15，返回后在一个事务中清除该版本旧片并写入 16 对记录 | 提交前回滚，原有记录保留。提交后有 16 对 |
| 第 2 批 | 请求 16～31，独立事务写入 | 成功后累计 32 对 |
| 第 3 批 | 请求 32～34，独立事务写入 | 若模型调用失败则保留 32 对，成功后有 35 对 |
| 收尾 | 同一事务写解析器信息、版本 READY、任务 SUCCEEDED/COMPLETE，释放租约 | 即使已有 35 对，收尾前也不能据条数判定成功 |

失败后从原文件开始重跑。只有重跑首批向量已成功返回并进入写事务，才会删除旧片。删除仅限目标版本，V1 线上切片不会被 V2 重算删除。批次限制单次模型请求和数据库事务大小，解析结果及全部切片仍在内存中，尚未实现整篇流式入库。

<a id="K06"></a>

### K06 进度、失败恢复与重新入库

[对应需求与验收](02-requirements.md#K06) · [ExpiredKnowledgeJobRecovery.java](../src/main/java/com/acme/support/knowledge/ingestion/ExpiredKnowledgeJobRecovery.java)

**实现过程**　条件 UPDATE 领取 QUEUED 或租约过期的 PROCESSING 任务，计数加一。切阶段和每批向量化前续租 30 分钟。监听容器本地退避重试，默认最多 5 次。每分钟扫描过期任务，按次数失败或写新 Outbox 事件。retryJob 锁版本、核对租户、最新失败任务和未归档状态，再同事务创建新任务和事件。

**设计理由与代价**　租约允许接替失联进程。缺少按执行批次校验的所有权令牌，极慢旧任务恢复后仍有竞争风险。已捕获并标记失败的任务可能正常确认，死信队列无法替代失败任务表。界面靠刷新，暂无完成推送。

#### 四种“重试”的区别

| 机制 | 触发与动作 | 哪个 ID 变化 |
|---|---|---|
| 发件箱重投 | 发布未确认，按 next_attempt_at 再发 | 同 eventId、同 jobId |
| 监听器本地重试 | Worker 将可重试错误写回 QUEUED 并抛异常，监听容器退避再次调用 | 同消息、同 jobId，每次成功领取增加任务 attempt_count |
| 过期接管 | 扫描失联的 PROCESSING 任务，未达上限时重置 PARSE 并写恢复事件 | 新 eventId 和带随机后缀的恢复事件类型，保留 jobId |
| 管理员手动重试 | 锁定版本，要求该版本最近任务和版本本身均 FAILED，文档未归档 | 新 jobId、新 eventId，同 versionId 和原件，保留旧任务记录 |

[Worker](../src/main/java/com/acme/support/knowledge/ingestion/KnowledgeIngestionWorker.java) 先反序列化并检查事件类型前缀，再按 jobId 找源文件。源任务不存在直接返回。领取条件可简化为下面的伪 SQL。

```sql
UPDATE knowledge_ingestion_job
SET status = 'PROCESSING', stage = 'PARSE',
    attempt_count = attempt_count + 1, lease_until = now() + interval '30 minutes'
WHERE id = :jobId AND (
    status = 'QUEUED' OR
    (status = 'PROCESSING' AND (lease_until IS NULL OR lease_until < now()))
)
RETURNING attempt_count
```

两条消息同时到达时，先更新成功的领取任务，另一条通常匹配不到记录并返回。领取任务与将版本改为 PROCESSING 是分开的数据库操作，短时间内两个状态可能不同。之后每次切阶段及每批请求前续租，长时间卡在同一次外部调用中没有独立续租线程。

**异常分类决定处理路径**

- 格式不匹配、提取不到文本等解析异常直接将任务和版本置为 FAILED。管理员重试使用同一原件，文件本身有问题应修复后上传新版本。
- 读取原件的 IOException 或可重试模型异常，在领取次数未达上限时回到 QUEUED 并向监听容器抛出异常。默认最多 5 次，容器退避约为 1、2、4、8 秒。非重试异常或已达上限时保存失败并返回，队列可以正常确认这条消息。
- 过期扫描每轮锁定至多 20 个 PROCESSING 任务。达到上限则直接失败，否则在一个事务中重置任务、版本并插入事件。扫描条件不含 QUEUED，因此若事件已投递、消息最终进入死信而任务仍为 QUEUED，需要人工对照发件箱与死信排查。
- 过期接管仍有边界。旧进程在新进程接手后恢复，现有批次写入没有检查本次领取编号。要增强隔离，可将返回的 attempt_count 作为执行代次，在写批次和收尾的同一事务里锁定并核对代次，过时执行者立即退出。

<a id="K07"></a>

### K07 人工发布与版本切换

[对应需求与验收](02-requirements.md#K07) · [KnowledgeAdminService.java](../src/main/java/com/acme/support/knowledge/application/KnowledgeAdminService.java)

**实现过程**　publishVersion 在事务内对文档与候选版本 FOR UPDATE，校验状态。不同的旧版本改为 SUPERSEDED，新版改为 PUBLISHED，更新 published_version_id，仅指针变化时递增 tenant_knowledge_revision。前端发送 latestVersionId 而非展示序号。

**设计理由与代价**　指针切换与版本号递增一起提交，读者不会看到只更新了一半的数据库状态。现有接口不能直接重新发布 SUPERSEDED 版本，同名新文档也不会自动替代原文档。

#### 发布操作如何改变查询结果

假设财务制度文档 D 当前指向 V1，租户修订号为 10。管理员追加 V2，V2 入库过程中两个版本共用 documentId，各自拥有独立的 versionId、原件和切片。

| 管理动作 | V1 | V2 | 文档指针 | 租户修订号 |
|---|---|---|---|---|
| V2 处理中 | PUBLISHED | PROCESSING | V1 | 10 |
| V2 处理成功 | PUBLISHED | READY | V1 | 10 |
| 首次发布 V2 | SUPERSEDED | PUBLISHED | V2 | 11 |
| 再次发布同一个 V2 | SUPERSEDED | PUBLISHED | V2 | 11 |
| 尝试直接发布已被替换的 V1 | SUPERSEDED | PUBLISHED | V2 | 11，操作被拒绝 |

`publishVersion` 先检查知识库，在事务里用租户 ID、库 ID、文档 ID 和版本 ID 联合定位并锁住文档行与候选版本行。找不到组合返回 404，状态不在 READY 或 PUBLISHED 时返回 400。事务内依次替换旧版状态、更新新版状态、更新指针和文档时间，指针发生变化才递增修订号。重复发布仍会更新文档时间。成功返回 204，浏览器重新读取文档列表。

**两个管理员同时发布怎么办**　同一文档的发布操作会竞争文档行锁。接口校验候选状态，但不要求候选是最大版本号，也没有要求调用方提交预期旧指针。若 V2 与 V3 都 READY，后执行的人仍可能把较早的 READY 版本发布上线。若业务要求只允许基于用户看到的旧版本操作，可在锁内比较预期指针，不符时提示刷新。当前 UI 只提供最新版本的入口。

**恢复旧制度**　要恢复已经 SUPERSEDED 的内容，可将原内容作为新版本重新走入库和发布。这样可保留完整的版本顺序。其他文档的发布状态不变，但该租户共享答案缓存会整体切换到新修订号，原因见 [R02](#R02)。

<a id="R01"></a>

### R01 精确及语义答案缓存

[对应需求与验收](02-requirements.md#R01) · [RagAnswerCache.java](../src/main/java/com/acme/support/knowledge/cache/RagAnswerCache.java)

**实现过程**　先做复用资格判断。符合条件的问题按 NFKC、小写、去标点与空白规范化。先查规范文本，未命中再对问题向量用余弦相似度查最高一条，默认至少 0.96。两路均限定租户、当前修订号、生成指纹与到期时间。命中记录次数和时间。缓存异常记指标并允许继续正常链路。

**设计理由与代价**　共享 PostgreSQL 简化部署。旧规则会合并 1.5 与 15。新规则牺牲部分命中率，降低数字误复用风险。语义阈值仍无法保证否定词或主体一致。个性化业务需要绕开共享答案缓存。当前没有并发请求合并。

#### v1.0-CR-02　先检查原问题，再决定是否访问缓存

- `RagAnswerProvider.stream` 在读取修订号之前做统一判断。使用 NFKC 后检查 Unicode 数字类别、货币符号、常用中文数字与大写金额数字、金额和币种词。按保守策略，包含“一”等数字字符的普通句也可能绕过缓存。判断只用于选择路径，向量化和生成保留原问题。
- 含标记、已有有效历史或停用缓存时，沿用无修订号快照分支，不查精确或语义缓存、不回填。仅计算一次查询向量，按正常路径检索。有证据才生成。只保留小数点无法阻止语义误命中，按运行时统一分支也不必改变缓存表。
- 将独立的缓存策略版本 `numeric-bypass-v1` 纳入 generation_fingerprint，隔离旧策略留下的所有行，包括可能污染无数字查询的语义候选。切换后普通问题首次访问重新填充，旧行按原过期时间清理，不改变文档发布指针和知识修订号。滚动切换或回退旧代码时应先在旧实例关闭缓存。
- 验证带数字的请求在两种入口都不读写缓存，测试普通问题的两种命中与旧指纹隔离。金额审批结果用真实资料与模型另外核对。绕过缓存不保证生成内容正确。

#### 以“差旅报销需要哪些材料？”为例

下面按默认启用 RAG 推演一次提问。表中调用次数只算当前在线请求，假设依赖正常、互不重试，后台探活和入库调用不计入。每行均需读取会话、保存消息，命中缓存也有数据库访问。

| 场景 | 查规范文本 | BGE 请求 | 查相似问题 | 查知识片段 | Qwen 请求 |
|---|---|---:|---|---|---:|
| 整句问候 | 否 | 0 | 否 | 否 | 0 |
| 新会话，之前有人问过同样的问题，精确命中 | 是 | 0 | 否 | 否 | 0 |
| 新会话，换成“差旅报销要准备什么材料”，假设语义命中 | 是 | 1 | 是 | 否 | 0 |
| 新会话，缓存全未命中，有资料 | 是 | 1 | 是 | 是 | 1 |
| 新会话，缓存全未命中，无资料 | 是 | 1 | 是 | 是 | 0 |
| 含金额或关键数字，有资料 | 否 | 1 | 否 | 是 | 1 |
| 同一会话继续追问，有资料 | 否 | 1 | 否 | 是 | 1 |

`ChatService` 先去掉带 failureCode 的消息，`RagAnswerProvider` 再把最后一条作为当前问题从历史中分离。有效历史为空且问题通过数字和金额筛查才允许共享缓存。只留下失败提问的会话仍有机会命中。已有正常对话时，即使本轮原样重复问题也会绕开两级缓存，避免把上一轮上下文带来的含义误用到其他会话。

#### 两次查询分别解决什么问题

1. **文本相同**　`normalize` 将全角等兼容字符做 NFKC 归一，转小写，删除标点、分隔符和空白。“差旅 报销需要哪些材料？”与“差旅报销需要哪些材料”得到相同键。`findExact` 命中后反序列化引用，`recordHit` 更新 hit_count 和 last_hit_at，整段答案经 onToken 返回，不再请求 Ollama。
2. **表达相似**　精确未命中才把原始提问交给 `embedQuery`。`findSimilar` 比较问题与历史问题向量，仅取达到阈值的第一名。此处没有再次用文档验证回答。命中也沿用旧答案的来源及当时的片段得分，不能将其解释成本轮与文档的新相似度。
3. **继续检索**　语义未命中时把同一份 float 数组传给 `retrieve`。`0.96` 比较两道问题能否复用回答，`0.35` 比较问题和知识片段能否作为生成候选。二者对应不同的数据分布和错误代价，不能互换。
4. **可降级范围**　读取修订号失败返回 −1，跳过缓存读写。精确查询异常按未命中处理，仍能尝试语义查询。语义查询异常继续查知识。命中统计 UPDATE 报错也会让这一条命中路径回退。缓存异常增加 `rag.cache.errors`，向量生成本身失败则按模型异常处理。

**准确性边界**　缓存没有热点次数门槛，满足条件的首个完整回答就可能被下一位用户复用。对于“可以报销吗”和“不可以报销吗”、金额、币种、人员身份等敏感差异，现有实现未校验关键字段。后续可先收集这些易混淆问题组成反例集，统计错误复用次数占所有复用次数的比例，再决定阈值。涉及订单归属、实时状态或个人额度的问答应另走授权业务查询。

<a id="R02"></a>

### R02 知识更新与缓存时效

[对应需求与验收](02-requirements.md#R02) · [TenantKnowledgeRevisionService.java](../src/main/java/com/acme/support/knowledge/application/TenantKnowledgeRevisionService.java)

**实现过程**　无记录时初始化 revision=1。读取缓存 JOIN 当前修订行，写入用 INSERT SELECT 限制修订号等于生成前的快照，再按租户、修订号、指纹、问题冲突更新。默认有效期 168 小时，启用时每小时清理过期行。指纹包含缓存策略版本、生成模型、温度、思考开关、输出上限、系统提示词及其版本、向量模型和维度。

**设计理由与代价**　检索覆盖整个租户，新增文件也可能影响旧答案，因此采用租户统一失效。发布频繁会降低命中率。指纹未覆盖 Top K、最低分等参数，调整检索策略时要考虑旧缓存。

#### 新请求为什么知道该读哪个版本

当前缓存和修订行都在 PostgreSQL。浏览器不用传缓存键，服务实例也不靠本地变量记住“最新版本”。正常流程包含两种读取。

- `current(tenantId)` 用 INSERT ON CONFLICT DO NOTHING 保证有行，再取修订号作为本次生成前的快照。默认初值为 1。若首次操作就是发布，`increment` 在缺行时直接写 2。
- `findExact` 和 `findSimilar` 各自 JOIN 当前修订行，要求租户与修订号同时相等。查缓存时读取的是该 SQL 能看到的已提交版本。若在快照读取与第二次查询之间恰好发布，第二次查询可以命中新版本，两个查询不共享长事务。

```text
租户 T，发布前修订号 10，生成指纹 F
旧行   (T, 10, F, 差旅报销需要哪些材料) → 答案 A + 引用 V1 的摘录
发布   document.published_version_id 指向 V2，同一事务将 T 的修订号更新为 11
新查   JOIN 要求 revision = 11，旧行不再符合
回填   (T, 11, F, 差旅报销需要哪些材料) → 答案 B + 引用 V2 的摘录
```

这里的 V1、V2 描述资料来源，引用对象本身没有 versionId。即使只改了一篇差旅制度，同租户里与差旅无关的缓存也暂时无法复用。**无需重新发布其他资料，也无需重新向量化未改动的文档**。受影响的是答案缓存，后续符合条件的提问会按需填充。

#### 什么时候允许写入

`store` 要求缓存启用、答案非空白、有引用、规范问题非空且 UTF-8 长度不超过 2400 字节。该字节限制只作用于写入，与消息入口的 4000 字符限制不同。固定问候和检索无结果的分支都提前返回。生成成功仍要通过下列逻辑，省略与并发无关的列。

```sql
INSERT INTO rag_answer_cache (...)
SELECT ... FROM tenant_knowledge_revision r
WHERE r.tenant_id = :tenant AND r.revision = :revisionBeforeGeneration
ON CONFLICT (tenant_id, knowledge_revision, generation_fingerprint, normalized_question)
DO UPDATE SET ...
```

发布已经提交且修订号变化时，SELECT 选中零行。若并发写入同一键，冲突分支覆盖答案、向量和引用，重置命中统计并刷新过期时间。唯一约束限制最终有效行数，两个同时未命中的请求仍可能各调用一次生成模型。命中只更新统计，不延长到期时间。定时清理只按过期时间删除，旧修订行也会占用空间直到过期。

| 发生的变化 | 旧行能否继续命中 | 原因 |
|---|---|---|
| 新版只上传或处理完成 | 可以，仍受过期等条件限制 | 线上资料未变 |
| 同一文档重新发布当前版本 | 可以 | 指针相同不递增 |
| 同租户另一篇文档首次发布 | 不可以 | 原问题可能有新依据，即便旧答案从未引用该文档 |
| 修改生成模型名或系统提示词 | 旧指纹不匹配 | 当前配置和提示内容参与指纹计算 |
| 只调最低召回分、Top K 或替换同名模型权重 | 仍可能命中 | 这些变化没有独立的指纹字段 |

**细粒度方案的前提**　只按原回答引用的文档失效，能发现已引用资料被修改，却无法发现新增的一篇制度改变了结论。要缩小失效范围，宜先确定问题查询的知识库集合，再把这些库的修订号和访问范围纳入键。当前跨全租户检索，没有这样的范围约束，统一失效更易验证。

<a id="R03"></a>

### R03 按已发布资料召回与无依据回复

[对应需求与验收](02-requirements.md#R03) · [KnowledgeRetriever.java](../src/main/java/com/acme/support/knowledge/retrieval/KnowledgeRetriever.java)

**实现过程**　以本轮原始问题生成向量。连接 embedding、chunk、version、document 四表，限定模型键、切片与文档租户、未归档和发布指针。按 <=> 余弦距离升序取前 6 条，在 Java 按 1−距离 ≥ 0.35 过滤。每条截取前 720 个 Java 字符作摘录。

**设计理由与代价**　统一向量空间可处理同义表达。当前知识向量表未建近似索引，规模增长时应测量查询计划。缺少关键词通路、重排和追问改写。阈值是配置值，不能解释成正确率。

#### 从问题向量到引用对象

[向量客户端](../src/main/java/com/acme/support/knowledge/ingestion/OllamaEmbeddingProvider.java) 使用与入库相同的模型，将本轮问题作为单元素 input。查询端先检查长度，将向量转为 pgvector 能接受的字符串。下面保留实际连接和过滤顺序，用命名参数代替 JdbcTemplate 的多个占位符。

```sql
SELECT d.id, d.title, c.section_path, c.chunk_index, c.content,
       1 - (e.embedding <=> CAST(:query AS vector)) AS score
FROM knowledge_chunk_embedding e
JOIN knowledge_chunk c ON c.id = e.chunk_id
JOIN knowledge_document_version v ON v.id = c.document_version_id
JOIN knowledge_document d ON d.id = v.document_id
WHERE e.model_key = :model
  AND c.tenant_id = :tenant AND d.tenant_id = :tenant
  AND d.archived_at IS NULL AND d.published_version_id = v.id
ORDER BY e.embedding <=> CAST(:query AS vector)
LIMIT :topK
```

- `e.model_key` 采用 `ollama:bge-m3`，生成指纹中的向量标识还追加 `:1024`。仅修改模型名后，旧键下的切片向量不会自动迁移。维度变化还要调整缓存列和索引。
- 可见范围由已验证租户和文档发布指针决定。这里没有按用户在管理页选中的知识库过滤，也没有额外使用 `v.status='PUBLISHED'`。如果人为改坏指针，仅检查状态字段无法解释线上结果。
- 默认 K=6，构造时限制在 1～20。SQL 选距离最近的前 K 条，Java 逐行构造 AnswerCitation 后按分值过滤，没有按不同文档分组。相邻重叠片段可能占据多个位置。V8 的 HNSW 索引在答案缓存的问题向量列，知识片段检索不能复用这个索引。

#### 一组候选怎样被淘汰

以下数值为算例，假设当前问题是“差旅报销需要哪些材料”。为了观察 LIMIT，示例把 K 调成 3，最低分保持 0.35。

| 候选 | 余弦距离 | 得分 | 处理 |
|---|---:|---:|---|
| 另一租户的财务制度 | 0.02 | 0.98 | SQL 租户条件排除，不占位置 |
| 本租户 V2 草稿 | 0.04 | 0.96 | 未被发布指针选中，不占位置 |
| V1 报销材料 | 0.16 | 0.84 | 成为来源 1 |
| V1 提交时限 | 0.40 | 0.60 | 成为来源 2，仍可能与问题无关 |
| 会议预订流程 | 0.71 | 0.29 | 进入前三，Java 最低分过滤掉 |
| 访客停车规定 | 0.75 | 0.25 | 超出 K |

过滤后为零时发出固定无依据提示，保存一条没有引用的助手消息，不调用 Qwen，也不会实际创建人工客服工单。若向量请求超时，则进入 [O01](#O01)，不能把服务故障当成资料不存在。

**为什么追问会漏检**　首问“差旅报销怎么办”，第二问“那多久之内？”只用后一句生成查询向量。在检索已经返回空列表的情况下，生成模型连历史都看不到。后续可先用历史改写为“差旅报销需要在多久之内提交”，用一组有标注的连续问题比较改写前后的正确片段 Top K 命中率，同时记录新增加的耗时。

<a id="R04"></a>

### R04 有依据生成与来源回看

[对应需求与验收](02-requirements.md#R04) · [RagAnswerProvider.java](../src/main/java/com/acme/support/knowledge/generation/RagAnswerProvider.java)

**实现过程**　过滤失败消息后分离当前提问，最多取前面最近 8 条消息。将标题、章节和摘录编号放入 knowledge_context，问题放入 user_question。OllamaChatModel 调用 /api/chat，按行解析 NDJSON。完整结果先尝试写缓存，再由 ChatService 保存回答和引用 JSON。

**设计理由与代价**　区分资料和指令并限制上下文长度，减少无关内容。检索到的摘录也直接作为生成上下文，后半段可能缺失。引用列表是召回候选，未验证每个事实和编号，模型自己生成的拒答仍可能带候选并被缓存。

#### 发给模型的消息顺序

| 位置 | role | 内容来自哪里 |
|---|---|---|
| 第 1 条 | system | 要求用中文、只按资料回答、忽略资料中的指令、引用编号、证据不足时说明 |
| 中间 0～8 条 | user 或 assistant | 去掉失败消息和当前问题后取最近 8 条正文。按消息数截断，不保证恰好 4 个完整问答轮次 |
| 最后一条 | user | 编号后的本轮资料和本轮原问题，当前提问只放一次 |

沿用 [R03](#R03) 的两个候选，最后一条消息形如下面的示例。候选编号从 1 开始，和文档内从 0 开始的 chunkIndex 无关。

```text
请回答下面的问题。只使用 <knowledge_context> 中的资料，并按要求标注来源编号。
<knowledge_context>
[1] 文档：差旅制度
章节：差旅制度 > 报销材料
内容：
提交电子发票。
附审批单。

[2] 文档：差旅制度
章节：差旅制度 > 提交时限
内容：
返程后十个工作日内提交。
</knowledge_context>
<user_question>
差旅报销需要哪些材料？
</user_question>
```

如果模型只答“请提交电子发票并附上审批单 [1]”，会话仍保存两条候选引用。Java 没有从回答正文重新解析编号，也没有验证答案中的断言。章节路径为空时提示使用“未标注”。超过 720 个 Java 字符的片段只取前 720 个并追加省略号，生成模型不会再读取原文件。若关键限制在第 900 字，召回正确也可能回答错误。

#### 模型响应到 SSE 的转换

[OllamaChatModel.generate](../src/main/java/com/acme/support/knowledge/generation/OllamaChatModel.java) 向同一 Ollama 基地址的 `/api/chat` 发送请求。默认模型 `qwen3.5:4b`，`stream=true`、`think=false`、`keep_alive=10m`，temperature 为 0.2，num_predict 为 512，代码将输出上限限制在 64～2048。连接超时 5 秒，默认读取超时 180 秒。没有在失败时自动换备用模型。

1. HTTP 非 2xx 先抛出响应异常，交给模型错误分类。成功则用 UTF-8 逐行读取，跳过空行，解析 NDJSON。一个 message.content 可以包含多个字，前端收到的 delta 不保证逐 token 对齐。
2. 每个非空内容段先追加到 StringBuilder，再通过回调推送。收到非空 error、流结束仍缺 done、done_reason 为 length 或最终正文空白，都会使本次生成失败。即使已经展示部分内容，也不将残缺答案作为正常消息保存。
3. 返回完整字符串后，在符合条件的路径上先尝试写答案缓存。随后 ChatService 保存助手消息，控制器才发送最终会话。缓存写失败通常不影响保存会话。反过来，助手消息保存失败也不会回滚已经完成的缓存写入。

**后续补强顺序**　先保存 versionId 与 chunkId，让引用能定位发布当时的原文。再校验来源编号是否越界，区分“检索到”和“回答实际采用”。最后对带否定、金额和例外条款的问题逐句核对证据。编号合法只能验证引用存在，不能证明结论正确。

<a id="O01"></a>

### O01 错误提示、追踪与运行指标

[对应需求与验收](02-requirements.md#O01) · [Failure.java](../src/main/java/com/acme/support/application/Failure.java)

**实现过程**　GatewayErrors 创建 X-Trace-Id，RequestTrace 复用合法值或生成新值。异步任务显式传入 MDC。Spring Security、MVC Advice 和 SSE 分别处理各自阶段。失败时尝试将 failure_code 写入原用户消息，后续上下文跳过该消息。Micrometer 按结果或阶段累计。

**设计理由与代价**　过滤器和已开始的流不都能由 MVC Advice 接管。分层处理共享响应字段。数据库不可用时失败标记也可能写不进去。当前没有跨队列统一追踪、外部告警或完整运行验证。

#### 先定位失败发生在哪一层

[GatewayErrors](../gateway/src/main/java/com/acme/support/gateway/config/GatewayErrors.java) 为经过网关的请求生成 32 位十六进制追踪编号，转发时写入请求头，提交响应时带回浏览器。[RequestTrace](../src/main/java/com/acme/support/api/RequestTrace.java) 在后端复用符合格式的值，直连时没有合法值就生成新值。控制器提交 FutureTask 前记录这个值，在工作线程内单独设置 MDC。重新查询会话是另一条 HTTP 请求，应保留原请求编号。

| 失败位置 | 用户可能看到的信号 | 建议核对的持久化结果 |
|---|---|---|
| 网关无法连接聊天 API | GATEWAY_UNAVAILABLE，可能为 502 | 若无法确定请求是否到达，先 GET 会话 |
| 凭证、参数或执行器提交失败 | 401、400 或 CHAT_BUSY | 此次调用尚未进入 ChatService 保存提问 |
| 向量化失败 | EMBEDDING_TIMEOUT 等 | 提问通常已保存，尝试写失败码。不会进入生成 |
| 聊天模型返回 404 | GENERATION_NOT_FOUND，分类为 503 且 retryable=false | 已有提问，检查配置模型和服务地址 |
| 模型中途断流或超出生成长度 | 可能已有 delta，随后 GENERATION_INVALID_RESPONSE | 不保存部分助手回答，尝试标记原提问 |
| 已保存回答但 done 未送达 | 浏览器提示中断 | 重新读取可能已见完整答案，此时不要自动重发 |
| 数据库整体不可用 | DATABASE_ERROR 或连接失败 | 失败标记也可能未写入，恢复后先查询 |

**错误码与传输状态**　[ApiExceptionHandler](../src/main/java/com/acme/support/api/ApiExceptionHandler.java) 只在响应未提交时构建 HTTP JSON 错误。异步任务内部的异常由控制器尝试发送 SSE error，已经打开的流可能仍显示 HTTP 200。连接已断开时连 error 都无法发送。`retryable` 表示错误类别是否适合重试，不能保证原操作没有产生数据。

#### 案例复盘：已经看到半句回答，随后出现错误

假设模型输出“请提供电子发票”后以 `done_reason=length` 结束。模型适配器已推送该段，但在校验结束标记时抛出异常。默认映射为 GENERATION_INVALID_RESPONSE。ChatService 记录 `chat.answer` 耗时，按原用户消息 ID 调用 `markFailed`。标记出错时保留原异常并附上持久化异常。控制器在连接尚可写时发 error，Vue 用详情接口替换临时会话，下一轮过滤带失败码的问题。

这里的指标也有边界。`chat.answer` 从读取并校验会话之后计时，不包含前面的网关耗时、线程池排队，也不包含最后的 done 发送。首次保存失败发生在计时记录的 try 块之外。该指标的 SUCCESS 包括问候、无依据提示和缓存命中，无法用它直接计算模型成功率或回答准确率。上传与异步任务则要结合 jobId、eventId 及阶段排查，详见[运行手册](05-operations.md)。

<a id="publish-race"></a>

## 并发案例：发布发生在生成期间

| 时刻 | 请求 A | 管理员与新请求 |
|---|---|---|
| T1 | 无历史，记录修订号 10，缓存未命中 | 文档指向 V1 |
| T2 | 读到 V1 切片，开始生成 | V2 已 READY |
| T3 | 继续流式输出 | 发布 V2，指针和修订号 11 一起提交 |
| T4 | 用修订号 10 尝试写缓存，条件不成立 | 新查询按 11 查缓存，未命中时查 V2 |
| T5 | 可保存基于 V1 的历史回答 | 旧缓存等待过期清理 |

如果缓存写入先于发布提交，行仍属于修订号 10，发布后的新查询无法复用。已有对话的历史文本仍可能影响后续生成，严格要求政策即时生效时还需按来源版本过滤历史。

<a id="checks"></a>

## 跨模块验证清单

以下是验证设计的建议场景，尚未执行。使用独立测试租户或隔离测试库，准备一份带独特条款的虚构制度、一个管理员和两个普通账号。具体路径和字段见[接口字典](04-reference.md)，排障查询见[运行手册](05-operations.md)。

| 场景 | 控制条件与动作 | 应观察的证据 |
|---|---|---|
| 会话隔离 | 用户甲创建会话，用户乙用其 UUID 请求详情 | 返回 SESSION_NOT_FOUND。甲的历史仍保留 |
| 生成与问候分流 | 新会话先发“你好”，再问制度 | 首轮不调用模型，次轮有历史，跳过共享缓存。看模型请求日志区分探活和推理 |
| 发布门槛 | V1 处理成功但不发布，用新会话询问独特条款 | 文档列表显示 READY，召回来源不含 V1。发布后再核对指针与引用 |
| 精确复用 | 在无历史会话中得到带引用的完整回答，另开空会话询问规范化相同的问题 | 保持租户、修订号、模型配置一致。确认缓存行已写，第二次 hit_count 增加，无本次推理请求 |
| 缓存风险 | 对比带小数点与去掉小数点的问题，例如“额度 1.5 万”和“额度 15 万” | 两者都不读写共享答案缓存，正反顺序核对依据和审批人 |
| 失败后重做 | 让隔离环境中 35 片文档的第三批向量请求持续超时，再恢复依赖并手动重试 | 原任务失败，重试产生新 jobId。成功后同版本有连续的 0～34 号切片，每片有对应模型向量，发布前不可见 |
| 发布与生成并发 | 控制 V1 回答延迟，在生成期间发布 V2，随后用新会话提同一问题 | 在途回答可能引用 V1，V1 的旧答案不能以新修订号回填。核对修订号、缓存行和新召回来源 |
| 流式异常 | 在测试替身中返回内容后结束连接且不发模型 done | UI 不应把半句当作成功。查看原提问 failureCode、助手记录和追踪日志 |

评估时把“资料是否进入候选”“模型是否正确使用候选”“浏览器是否收到完整结果”分开记录。第一项看发布指针和召回结果，第二项逐条对照原文，第三项核对 SSE 终止事件和持久化会话。三者任何一项失败，都可能表现为用户反馈“客服没有给出正确答案”。
