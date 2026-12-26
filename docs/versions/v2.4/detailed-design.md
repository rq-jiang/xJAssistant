# v2.4 AI 可观测性详细设计说明书

## 1. 设计依据与范围

2026-12-26 · **评审稿**。依据[首版需求](requirements.md) `7e5d4e8`、[概要设计](design.md) `7985549`、[变更登记](../../progress.md)和 [v2.3 基线](../v2.3/verification.md)。负责人已选择 PostgreSQL，评审 D1～D4 后再实施。下述结构、接口及数值均为提案，算例非实测。

|需求|章节|落点及变化|验证|
|---|---|---|---|
|OBS-01|3.1|RagAnswerProvider 增加请求内统计|T1～T2|
|OBS-02|3.1|KnowledgeRetriever、EvidenceSelector 边界计数|T3～T4|
|OBS-03|3.2|OllamaChatModel 增加每次尝试的终帧统计|T5～T6|
|OBS-04|2、3.3、6|新增 V14 三表与异步写入器|T7～T9|
|OBS-05|3.4|新增管理只读快照与页面|T10|

## 2. 输入、输出与约束

**图 1　OBS-04 持久化关系（拟议）**

```mermaid
erDiagram
 RAG_OBS_CURSOR ||--o{ RAG_OBSERVATION : owns
 RAG_OBSERVATION ||--o{ RAG_ATTEMPT : contains
 RAG_OBS_CURSOR {
   uuid tenant_id PK
   bigint last_seq
 }
 RAG_OBSERVATION {
   uuid tenant_id PK,FK
   smallint slot PK
   bigint seq
   uuid observation_id
   timestamptz finished_at
   bigint total_ms
   varchar outcome
   varchar path
 }
 RAG_ATTEMPT {
   uuid tenant_id PK,FK
   smallint slot PK,FK
   smallint ordinal PK
   varchar role
   varchar outcome
   bigint elapsed_ms
   bigint first_ms
   integer input_tokens
   integer output_tokens
 }
```

- V14 只新增上述三表。游标每租户一条。主记录联合主键 (tenant_id,slot)，slot 为 0～99，另建唯一约束 (tenant_id,seq)、(tenant_id,observation_id)。seq 正整数，按租户倒序读取。observation_id 由服务端生成随机 UUID，与外部追踪头、消息、用户和资料 ID 无关。时间存 UTC 时点。
- 尝试表以 (tenant_id,slot,ordinal) 为主键，联合外键关联主记录并级联删除。ordinal 仅 1、2，对应 primary、backup。DB 检查值域，非负整数耗时单位 ms。未运行阶段和未返回的统计可空。必填键、角色、顺序、总耗时、完成时间、结果与路径不允许为空。
- 主记录另有 mode（vector、hybrid、ranked），lexical_timeout、revision_changed、rank_timeout 三个布尔标记，vector_n、lexical_n、fused_n、ranked_n、sent_n 五个可空非负整数。cache_ms、embed_ms、retrieve_ms、select_ms、generate_ms 为可空非负 bigint。阶段用 null 表示未执行或没有可用观测值。计数只取集合大小，禁存候选对象或逐条特征。
- outcome 为 success、failed、cancelled。path 为 pending、no_evidence、clarify、insufficient、exact_cache、similar_cache、generation。pending 只用于尚未判定路径即终止的异常。尝试结果限 success、timeout、connect、http_502、http_503、http_504、failed、cancelled，不传异常原文。
- 记录对象只含上述白名单值。禁止问题、答案、提示词、文档标题、向量、用户及会话标识、令牌、凭据、调用地址。租户键只在服务端使用。旧 diagnostic_event 不关联、不迁移。

## 3. 处理流程与核心规则

### 3.1 采集与路径判定

**图 2　OBS-01～03 缓存、检索和生成判定（拟议）**

```mermaid
flowchart TD
 A[进入知识回答] --> B{可读库及规划结果}
 B -->|无库或需澄清| Z[标注提前返回]
 B -->|可查询| C{允许缓存且精确命中}
 C -->|是| X[记录精确命中]
 C -->|否| D[向量化]
 D --> E{允许缓存且相似命中}
 E -->|是| Y[记录相似命中]
 E -->|否| F[按实际模式检索并计数]
 F --> G{证据足够}
 G -->|否| Z
 G -->|是| H[记录送入数和主调用]
 H --> I{首段前且符合切换条件}
 I -->|是| J[另记备用调用一次]
 I -->|否| K[保留原生成结果]
 J --> K
 K & X & Y & Z --> L[结束时冻结一次]
 A -.任意阶段失败或取消.-> L
 L --> M{非阻塞入队}
 M -->|成功| N[交给后台写入]
 M -->|失败| O[丢弃计数]
```

1. 进入 stream 时捕获 scope.tenantId() 和单调时钟起点。每段以 finally 计时，纳秒差向下取整为毫秒，执行不足 1 ms 可为 0。总耗时截至返回或异常时，不含入队、持久化、历史保存及前端渲染。阶段为嵌套或部分覆盖，禁止直接相加推导总耗时。
2. 沿用原缓存准入和检索顺序。缓存耗时只累加两次查找，不含存储。无精确命中才向量化。两次皆未执行时 cache_ms 为空。未命中与绕过通过是否执行缓存查找区分，缓存查找异常标记为查询异常（增设 cache_error 布尔值），保持原降级。
3. vector 模式只记实际向量结果。优化模式计 readChannels 总耗时，含回退；向量与关键词分别取返回集合大小。关键词超时回退不把词法结果标作 0。select_ms 含融合、重排和筛选。fused_n 取去重后长度，ranked_n 仅实际完成重排时记录。重排通常不改变数量。最终构建生成请求时记录 sent_n。无证据且确实检索过记送入 0，未检索记 null。
4. 返回前冻结不可变快照。取消按现有中断及取消异常分类，不吞掉中断或改变原异常。采集开关关闭时不分配队列或快照。

### 3.2 模型用量

一次尝试拥有独立的队列及计时器。消费线程接到第一个非空白输出时记录 first_ms。读取线程从 done 终帧获取 prompt_eval_count 与 eval_count，在发布完成或长度超限事件前，将用量随同一尝试的终止事件传给消费线程。字段独立校验，限 0～2147483647 的整数，缺失、越界、负数和不合法类型标未知。用量解析失败不应导致有效正文生成失败。不得因计量新增阻塞事件，将统计附在已有完成或失败事件上。

切换只沿用 v1.4 的主调用首段前条件。每次退出冻结当前尝试，迟到事件不跨队列读取。无终帧按未知处理。生成耗时从调用 stream 到其返回或抛错，包含等待和切换。未调用显示“未调用”，实际调用但没有有效值显示“未知”。

### 3.3 有界写入与并发

**图 3　OBS-04 单条记录生命周期（拟议）**

```mermaid
stateDiagram-v2
 [*] --> Collecting
 Collecting --> Queued: 快照入队
 Collecting --> Dropped: 队满或关闭中
 Queued --> Writing: 后台取出
 Queued --> Lost: 进程异常退出
 Writing --> Stored: 提交已确认
 Writing --> Dropped: 明确回滚
 Writing --> Uncertain: 提交回执丢失
 Uncertain --> Stored: 同库存在记录
 Uncertain --> Lost: 未落库
 Stored --> Evicted: 同租户后续第100次覆盖
 Stored --> Stored: 同库重启
 Evicted --> [*]
 Lost --> [*]
 Dropped --> [*]
```

队列只收脱敏快照。单消费者逐条执行独立事务，不占用聊天事务连接。正常停机先停止接收，限时排空并报告未写入数量。强杀时无法保证未提交记录或内存计数可恢复。

|事务顺序|操作|约束|
|---|---|---|
|1|按认证租户插入游标初值 1，冲突时原子加 1 并返回 seq|同租户并发按行锁串行，不按系统时钟排序|
|2|计算 slot = (seq − 1) mod 100|使用正整数，溢出回滚，不绕回旧序号|
|3|按租户和槽位删除旧主行，级联删除原尝试|首轮空槽删除 0 行合法|
|4|插入新主记录及 0～2 条尝试，提交|任意语句失败同时回滚游标、删除和新增|

只以提交成功为持久化依据。提交回执不明时不补投，按记录编号和原库核实，禁止盲目重试覆盖下一槽位。保留期按条数，低频租户没有时间上限。跨重启依赖同一数据库，现有临时演示脚本退出删卷，不作为留存验证环境。

### 3.4 查询与展示

GET `/api/admin/diagnostics/rag` 禁止请求体与业务筛选参数。校验登录、管理员角色和最新授权，以认证租户限制主表；按租户与槽位联合左连接尝试，单条 SQL 按 seq 降序、ordinal 升序读取，不能对展开行直接 LIMIT 100。按主记录聚合后再计算汇总。无记录返回 200 和空列表，Cache-Control 为 no-store。

响应包含 summary 和 items。items 按第 2 节字段转为小驼峰，排除 tenantId、slot、seq，子数组 attempts 排除关联键。summary 含请求数、平均总耗时、精确和相似命中次数、尝试总数、输入输出各自的已知和及缺失次数。平均值分母为所有保留记录，四舍五入一位小数，空集为 null。使用长整型求和，未知不进入求和项，所有值未知时不显示数字。页面按北京时间展示完成时间，标明排序按写入先后、样本只限本租户本库。

切入 → 加载 → 展开详情或加载下 20 条。刷新清空旧快照再读取，视图销毁、用户退出或后发请求生效时旧回调不得覆盖。401 沿用登出，403 清屏，404 显示未启用，503 提示暂不可读。只在用户主动操作时重查。

## 4. 参数与选型

|配置或约束|建议值与理由|影响和验证|
|---|---|---|
|采集启用|默认关闭，需 diagnostics.enabled 同时开启|开关重启生效，T9 验证禁用后旧记录仍在|
|每租户 100 条、每页 20 条|便于本机抽查，固定五页以内|改容量需迁移槽位，T7、T10|
|全实例队列 256 条、1 个消费者|估算值，限制内存和并发连接|突发可能丢记录，T9 注入满载|
|数据库锁等待 250 ms、单语句 1 s、停机排空 5 s|事务内 SET LOCAL，限时防止长锁，外层停机独立计时|不代表连接获取总时限，T9 锁冲突及停机验证|

复用应用数据源并限制写入器最多使用一个连接。若压力样本显示连接争用影响问答，先停用，另评估独立连接池。同步写入能缩小丢失窗口，但会让主请求等待事务。暂不引入持久化消息队列。

## 5. 完整算例与边界

- A 的第 101 次写入得到槽位 0，新事务提交后 A 可见 101～2。B 的槽位 0 保持原值。两次完成时间相同仍按序号显示。重启后 A 的下一次写入为 102。
- 若 A 在删除槽位 0 后插入尝试时失败，回滚后仍为 100～1，游标保持 100。下一次新快照取得 101，原问答不重跑。
- 主超时无终帧，备用返回输入 720、输出 80。显示两次调用、已知输入 720 和输出 80，各缺一次。再加入精确缓存一条，问答数 2、尝试数仍 2。两条总耗时为 65,120 与 12 ms，平均 32,566.0 ms。

## 6. 异常、安全与恢复

**图 4　OBS-01～05 失败出口与恢复（拟议）**

```mermaid
flowchart TD
 A[异常] --> B{发生位置}
 B -->|管理读取| C{鉴权通过}
 C -->|否| D[清空界面并拒绝]
 C -->|是| E[安全错误 允许手动刷新]
 B -->|生成失败或取消| F[保留已有阶段和未知用量]
 F --> G[尝试入队后传回原异常]
 B -->|队列已满| H[累计丢弃 不等待]
 B -->|写入失败| I{提交结果明确}
 I -->|明确失败| J[回滚整笔 保留旧行]
 I -->|未知| K[不重试 以同库记录为准]
 H & J & K --> L[固定原因计数 禁止重发问答]
```

新增进程指标 rag.observation.write，原因限 committed、full、rollback、unknown、shutdown、capture_error，不附业务数据。新增日志仅记录固定错误类别，不输出 SQL 参数、异常消息及快照对象。计数随进程重启归零，与数据库汇总分开解释。不对观测故障递归生成观测；本版不新增外部告警。

## 7. 验证与验收

定稿后拟运行 `mvn -o test`、`npm --prefix frontend test`、`npm --prefix frontend run build` 和拟新增的 `node verification/v2.4/observations.mjs`。后者需独立 Compose 项目、JDK 21、Node 24、Chrome。复用固定代理和 v1.4 切换夹具，真机只用本机 Ollama 及合成问题。

按[需求 T1～T10](requirements.md#obs-01)逐条留证。T7 在隔离卷保存前后记录摘要，分别重启 API 与 PostgreSQL，再写第 102 条验证游标。T8 包含换租户参数、同槽位尝试泄露、旧令牌降权和敏感标记扫描。T9 用受控锁与强停区分已提交、回滚、排队丢失，按需求末节做开关对照。T10 在 Chrome 对照接口并展开主备详情。要求 10/10，任一子项未测不计通过。计划归档 verification.md、脱敏样本及截图，不保存原始提示词、令牌或含敏感内容的终帧。

## 8. 部署与回退

定稿并开发后更新[运行手册](../../05-operations.md)与[接口字典](../../04-reference.md)，届时建立交付说明。先备份隔离 V13 并验证恢复，应用 V14，关闭采集验证旧链路，再部署页面并显式开启。遇故障先停采集和查询，验证旧问答。回退前在副本验证前版二进制对 V14 的 Flyway 兼容性。若不兼容，保留含 V14 迁移的服务版本关闭功能，禁止直接删表或覆盖有新增业务数据的库。核对租户、缓存、原异常管理及历史记录。验证完成后按约定清理专用测试卷。

## 9. 版本演进与待决事项

2026-12-26 负责人选择数据库替代纯内存，原因是跨重启查阅，尚未批准实施。需求示例中重排数量修正为与融合后相同，筛选后才减少。D1～D4 及工期见[评审决策](requirements.md)。未确认前不执行迁移、编码或部署。
