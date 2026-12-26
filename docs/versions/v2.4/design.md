# v2.4 AI 可观测性概要设计

2026-12-26 · **数据库方案评审稿**。[需求](requirements.md) `7e5d4e8` · [详细设计](detailed-design.md) · [前版验收](../v2.3/verification.md)

## 1. 依据与边界

基线 `875e961`，v2.3 前端 `4373d25`，现有迁移至 V13。已确定跨重启数据库留存。下述新增采集、V14、接口和页面均为提案，D1～D4 待审。现有 RetrievalMetrics 在评测模式记录候选标识及评分，OllamaChatModel 只提取输入用量。新视图不解析日志，不修改历史日志策略。

## 2. 架构与信任边界

**图 1　OBS-01～05 系统架构（拟议）**

```mermaid
flowchart LR
 subgraph Browser[浏览器]
 U[问答页]
 V[异常管理内的 AI 问答页]
 end
 subgraph API[服务端]
 G[网关及 API 验证 JWT]
 C[ChatService 分流与会话授权]
 R[RagAnswerProvider]
 K[KnowledgeRetriever]
 M[OllamaChatModel]
 T[请求内观测对象]
 Q[有界内存队列]
 W[独立事务写入器]
 A[管理员角色复核与租户限定]
 end
 U --> G --> C -->|知识问答| R
 R --> K
 R --> M --> O[本机 Ollama]
 R & K & M -->|仅白名单统计值| T
 T -.异步.-> Q --> W --> D[(PostgreSQL V14)]
 V --> G --> A
 A -->|只读当前租户| D
 A -->|脱敏快照| V
```

问答仍同步处理和流式输出。新增写入器独立消费，无模型或知识库访问权需求。凭据沿用应用数据源和登录 JWT，不由页面传入数据库信息。浏览器不负责鉴权。

**图 2　OBS-01、04、05 问答与管理查询（拟议）**

```mermaid
flowchart TD
 A[请求] --> B{登录有效}
 B -->|否| N[401]
 B -->|是| C{用途}
 C -->|问答| D{会话有权且进入 RAG}
 D -->|否| E[沿用拒绝或其他业务分流]
 D -->|是| F[照常问答]
 F --> G{采集开启}
 G -->|否| H[仅返回原结果或异常]
 G -->|是| I[冻结统计并尝试入队]
 I --> H
 I -->|成功| J[异步事务提交或回滚]
 I -->|队满| K[计数并丢弃]
 C -->|查询| L{管理员角色和当前授权}
 L -->|否| P[403]
 L -->|是| X{功能开启}
 X -->|否| Y[404]
 X -->|是| M[按认证租户读取一致快照]
 M -->|成功| R[汇总与单次详情]
 M -->|失败| S[安全错误和刷新入口]
```

**图 3　OBS-01～05 生成、异步落库与重启后读取（拟议）**

```mermaid
sequenceDiagram
 participant C as ChatService
 participant R as RAG
 participant M as 模型消费线程
 participant Q as 观测队列
 participant W as 写入器
 participant D as PostgreSQL
 participant A as 管理查询
 C->>R: 已授权范围与问题
 R->>R: 规划和缓存检查
 alt 未命中且有证据
 R->>M: 生成并接收分段
 M-->>R: 每次尝试结果和可用计数
 else 缓存或短路
 R->>R: 记录实际路径
 end
 R->>Q: finally 内尝试投递白名单快照
 Q-->>R: 已接收或已丢弃
 R-->>C: 原返回值或原异常
 Note over C: 沿用历史写入或失败标记
 opt 已接收，与历史写入独立
 Q-->>W: 取一条
 W->>D: 同一事务递增租户序号并替换槽位
 alt 写入成功
 D-->>W: 提交成功
 else 写入异常
 W->>D: 回滚未提交事务
 W->>W: 记录失败或提交结果未知
 end
 end
 Note over D,A: 重启连接同一数据卷
 A->>A: 校验管理员与当前租户
 A->>D: 单条查询读取本租户记录
 D-->>A: 最多 100 条及各自的模型尝试
```

## 3. 逐项实现落点

以下类名相对 com.acme.support。新增类名为提案。

<a id="obs-01"></a>
### OBS-01 采集边界

在 knowledge.generation.RagAnswerProvider.stream 外层创建 RagObservation，并把原逻辑下沉到带采集对象的内部方法。answer 委托 stream，仅建一次。使用显式参数传递，避免 ThreadLocal 跨虚拟线程丢失上下文。只记录 RAG 结果，后续 HistoryAccess.saveAnswer 如失败仍由原异常管理诊断。关闭时走空实现。

<a id="obs-02"></a>
### OBS-02 缓存和检索

在 findExact、embedQuery、findSimilar、retrieve 或 search 调用处计时。KnowledgeRetriever 在 readChannels 与 EvidenceSelector.select 的边界采集耗时，复用 candidates 同一批集合大小，记录实际回退分支。向量模式未执行的融合和重排保留为空。以真正构建生成输入的 citations 数量作为送入数，避免把仅入选但提前返回的候选算入。

<a id="obs-03"></a>
### OBS-03 模型尝试

扩充 OllamaStreamChunk 的可选 eval_count。每个 reader 虚拟线程只向自己的事件队列发送终帧计数。消费线程在首次有效 Delta 和每次尝试 finally 处计时，先冻结主调用再切备用。沿用 v1.4 输出后不切换及总时限。拒绝将模型正文、异常文本或地址放进统计对象。

<a id="obs-04"></a>
### OBS-04 存储和隔离

新增 diagnostics 下的 RagObservationWriter 和 Repository。使用同一 PostgreSQL，V14 新建租户计数器、问答记录与模型尝试三表。事务内按租户串行分配槽位，限制每租户 100 条及每条最多两次尝试。比按时间先查后删多一张小表，但能消除并发超限及相同时间排序歧义。异步投递不参与聊天事务，失败不自动重试，不写 RabbitMQ 或共享缓存。

<a id="obs-05"></a>
### OBS-05 管理接口和页面

拟增加 GET `/api/admin/diagnostics/rag`。复用 SecurityConfiguration 的 ADMIN 校验和 AdminAccessGuard 的实时复核。只从 JWT 获取租户，不接受查询参数。一次返回有界快照，浏览器按 20 条分批展示，详情本地展开，汇总覆盖完整快照，避免翻页期间统计漂移。响应禁止缓存。

在 frontend/src/Diagnostics.vue 加入独立 RagObservations.vue。首次切入和手动刷新时请求。前端切出即销毁本视图，迟到响应不更新，错误时清空旧数据。原异常告警和筛选独立。详细字段与显示口径见[详细设计](detailed-design.md)。

## 4. 可靠性与安全

拟新增 `RAG_OBSERVATIONS_ENABLED`，默认 false，需同时启用诊断功能。禁用不删除表。新增指标仅用固定原因分类，禁止租户、问题、用户和模型文本作为标签。拒绝权限绕过、原文或文档回放。队列容量、超时与恢复见详细设计第 4、6 节。既有诊断事件可能包含身份字段，不与新表联查。

## 5. 实施顺序与回退

定稿后先验证 V13 → V14 及独立事务，后接入采集与只读 API，最后上前端、验证权限和同库重启。前后端分别提交。旧端不访问新接口。新端遇旧服务 404 显示未启用。泄露、归因错误或拖慢问答时先关闭开关，恢复旧静态包和前版服务，保留已迁移库并验证 Flyway 兼容性，详见详细设计第 8 节。

## 6. 追踪矩阵

|需求|设计与落点|验证手段|通过条件|
|---|---|---|---|
|[OBS-01](#obs-01)|RAG 入口|T1、T2 直接及流式、取消|单次计数且业务分流排除|
|[OBS-02](#obs-02)|缓存、检索、筛选|T3、T4 固定样本对照|数量和短路路径准确|
|[OBS-03](#obs-03)|模型 reader 和消费线程|T5、T6 终帧、切换、真机|两路独立，空值无伪造|
|[OBS-04](#obs-04)|V14、写入器与权限|T7～T9 并发、重启、撤权、故障|无越权、超限及业务副作用|
|[OBS-05](#obs-05)|管理接口和 Vue|T10 Chrome 对照 API|快照一致，旧功能无回归|
