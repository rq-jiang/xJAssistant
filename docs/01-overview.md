# xJAssistant 企业知识问答系统

**文档基线**　Git main 的业务代码 127d60f，包含后端 b1a9fb3 和 Flyway V1～V9。本文按仓库中的源码、迁移与默认配置整理。实际部署版本、数据库迁移进度、可用性与问答准确率需要单独核实。

## 阅读指南

| 读者的任务 | 入口 |
|---|---|
| 理解产品、架构和项目边界 | 本文 |
| 明确每个功能解决的问题，以及如何验收 | [02 需求规格说明书](02-requirements.md) |
| 理解每项需求的实现、代码位置、方案代价 | [03 概要设计与选型理由](03-design.md) |
| 联调接口、辨认 ID、查表和消息格式 | [04 接口与数据字典](04-reference.md) |
| 本机启动、现场演示、定位故障 | [05 运行与排障手册](05-operations.md) |

## 项目背景与目标

企业制度分散在 PDF、Word 和文本资料中。员工提问通常使用口语，文件名未必包含问题中的词。管理员还需要更新制度，确保员工查询时使用已经生效的版本。xJAssistant 用检索增强生成（RAG）把资料发布和日常咨询连接起来。

项目的核心目标是让管理员能追踪一份资料从上传到可检索的全过程，让提问者能核对答案所依据的片段，让开发者能定位请求失败在哪个环节。现阶段适用于单企业、资料可向租户内全部账号公开的本地验证场景。注册入口开放，同租户内没有部门或文档级阅读限制。

## 一次实际使用如何展开

以虚构的《差旅报销制度》为例，管理员先在 /knowledge 创建“财务制度”，上传文件后获得任务编号。在文档列表刷新状态，待处理完成再发布。员工从 / 登录，在新会话提问“差旅报销需要哪些材料”。系统查可复用答案或检索已发布切片，把相关摘录交给模型生成回答。员工可以查看候选来源并继续追问。

如果制度更新，管理员可通过版本接口给原文档追加 V2。处理期间员工仍查询 V1。发布 V2 后租户修订号变化，旧问答缓存失去命中资格。用户此前保存的回答和摘录仍是历史快照。详细时序见[概要设计](03-design.md)。

## 系统全貌

```mermaid
flowchart LR
    U[咨询人员与管理员] --> V[Vue 3]
    V --> G[Spring Cloud Gateway]
    G --> C[Spring Boot 聊天 API]
    G --> K[知识管理 API]
    C --> S[会话与消息]
    C --> R[RAG 编排]
    K --> F[本地原件]
    K --> P[(PostgreSQL 与 pgvector)]
    P --> O[Outbox 投递器]
    O --> Q[RabbitMQ]
    Q --> W[入库消费者]
    F --> W
    W --> B[Ollama BGE-M3]
    W --> P
    S --> P
    R --> P
    R --> B
    R --> L[Ollama Qwen]
    C -. SSE 经网关返回 .-> V
```

图中方框表示职责。网关和后端是两个 Java 应用，聊天、知识管理、调度和入库消费者在同一后端进程。两个模型默认通过同一台 Ollama 访问。PostgreSQL 同时保存业务数据、向量与答案缓存。部署方式见[运行手册](05-operations.md)。

## 代码导览与技术选择

| 模块 | 入口 | 用途与选择依据 |
|---|---|---|
| Web 客户端 | [App.vue](../frontend/src/App.vue)、[样式](../frontend/src/style.css) | Vue 3 与 Vite，响应式管理消息、草稿、历史抽屉和知识管理状态。前端使用 fetch 接收 POST 流 |
| 统一入口 | [gateway](../gateway/src/main/java/com/acme/support/gateway/config) | Spring Cloud Gateway 代理 API 并验证 JWT，统一追踪编号 |
| Java 后端 | [构建配置](../pom.xml)、[主程序](../src/main/java/com/acme/support/SupportChatApplication.java) | Java 21 编译目标，Spring Boot 3.5.7。MVC 处理请求，SSE 工作线程与常规请求分开 |
| 数据访问 | [仓储](../src/main/java/com/acme/support/infrastructure)、[迁移脚本](../src/main/resources/db/migration) | JPA 维护会话关联，JdbcTemplate 控制向量 SQL 和任务状态，Flyway 记录结构变化 |
| 知识处理 | [ingestion](../src/main/java/com/acme/support/knowledge/ingestion)、[messaging](../src/main/java/com/acme/support/knowledge/messaging) | RabbitMQ 隔开上传与耗时推理。Tika 提取文本，BGE-M3 生成查询和资料共用的向量 |
| 在线回答 | [generation](../src/main/java/com/acme/support/knowledge/generation)、[retrieval](../src/main/java/com/acme/support/knowledge/retrieval)、[cache](../src/main/java/com/acme/support/knowledge/cache) | pgvector 在关系过滤条件下找相似片段，本地 Qwen 组织答案。引用和缓存可随业务数据一起维护 |

## 按需求查阅

| 编号 | 功能及验收 | 技术方案 |
|---|---|---|
| A01 | [注册与登录](02-requirements.md#A01) | [实现与取舍](03-design.md#A01) |
| A02 | [访问控制与登录过期](02-requirements.md#A02) | [实现与取舍](03-design.md#A02) |
| C01 | [会话创建与登录恢复](02-requirements.md#C01) | [实现与取舍](03-design.md#C01) |
| C02 | [历史记录与个人数据边界](02-requirements.md#C02) | [实现与取舍](03-design.md#C02) |
| C03 | [发送消息与问候分流](02-requirements.md#C03) | [实现与取舍](03-design.md#C03) |
| C04 | [流式展示、停止与失败恢复](02-requirements.md#C04) | [实现与取舍](03-design.md#C04) |
| K01 | [知识库创建和文档列表](02-requirements.md#K01) | [实现与取舍](03-design.md#K01) |
| K02 | [上传原件与追加版本](02-requirements.md#K02) | [实现与取舍](03-design.md#K02) |
| K03 | [异步投递与消息恢复](02-requirements.md#K03) | [实现与取舍](03-design.md#K03) |
| K04 | [文件解析与章节切片](02-requirements.md#K04) | [实现与取舍](03-design.md#K04) |
| K05 | [批量向量化与分批写入](02-requirements.md#K05) | [实现与取舍](03-design.md#K05) |
| K06 | [进度、失败恢复与重新入库](02-requirements.md#K06) | [实现与取舍](03-design.md#K06) |
| K07 | [人工发布与版本切换](02-requirements.md#K07) | [实现与取舍](03-design.md#K07) |
| R01 | [精确及语义答案缓存](02-requirements.md#R01) | [实现与取舍](03-design.md#R01) |
| R02 | [知识更新与缓存时效](02-requirements.md#R02) | [实现与取舍](03-design.md#R02) |
| R03 | [按已发布资料召回与无依据回复](02-requirements.md#R03) | [实现与取舍](03-design.md#R03) |
| R04 | [有依据生成与来源回看](02-requirements.md#R04) | [实现与取舍](03-design.md#R04) |
| O01 | [错误提示、追踪与运行指标](02-requirements.md#O01) | [实现与取舍](03-design.md#O01) |

## 现状与演进顺序

以下为未来方向，排期与目标值尚未确定。

1. **可靠性与评测**。补充断流、超时、重复投递、并发发布的运行证据。构建有标准证据和无答案样例的评测集，分别观察 Recall@6、引用支持程度、误命中率和首字延时。
2. **模型治理**。当前生成直接依赖单个 OllamaChatModel。计划引入按场景选模型的接口，记录真正执行的模型指纹。首段内容输出后停止自动换模型。备用服务须满足相同数据访问要求。
3. **检索与权限**。经评测再选择知识向量索引、关键词召回、融合和重排方案。上线受限资料前，先让检索、共享缓存和历史引用遵循相同的阅读权限。
4. **客服 Agent**。先接入只读订单和物流工具，再增加多轮澄清、售后资格判断、确认和幂等提交。实时订单与退款结果不能复用租户共享答案。当前没有工具调用、订单库、真实退款或转人工服务。

## 文档维护

新增功能时先分配需求编号，补上场景与验收条件，再在概要设计中说明实现与代价。接口字段、状态、环境变量或迁移有变化时同步更新参考与运行手册。基线提交用于复核描述，不能作为性能或可用性证明。
