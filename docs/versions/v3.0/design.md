# v3.0 客服 Agent 概要设计

2026-12-28 定稿 · [需求](requirements.md) 0702ecc · [详细设计](detailed-design.md) · [v2.4 验收](../v2.4/verification.md)

## 1. 依据与边界

基线 d858efb，V14。D1～D4 已获授权。复用 ChatService、OrderClient、SyntheticService 及售后页面。新增规划器只在 synthetic-evaluation 且 AGENT_ENABLED=true 时运行。原渠道、JWT、权限快照、历史投影、确认与 RAG 观测不变。图中 Agent 为本版定稿设计，其余为已有系统。

## 2. 总体架构

**图 1　AGT-01～07 组件与信任边界**

```mermaid
flowchart LR
 U[Vue 问答与售后] --> G[网关和 API 身份校验]
 subgraph Java[服务端]
 G --> C[ChatService 会话授权和分流]
 C --> L[原问答和单项业务]
 C --> A[客服 Agent]
 A -->|仅任务类型| P[规划器]
 P -->|校验后工具序列| A
 A --> R[订单与物流只读适配器]
 A --> F[资格只读适配器]
 C --> H[(原会话库)]
 end
 P <-->|无业务数据| M[本机 Ollama]
 R --> O[合成订单服务]
 F --> S[模拟售后目录]
 U -->|原页面预览及确认| G
```

规划器无服务密钥。工具绑定认证范围，订单和售后各使用原独立凭据。模型响应只影响有界计划，不提供展示内容。以单次 Function Calling 规划替代多轮回传，减少模型调用和暴露面。

**图 2　AGT-01、04～07 复合提问与后续办理**

```mermaid
flowchart TD
 A[用户输入] --> B{身份和会话合法}
 B -->|否| X[原拒绝结果]
 B -->|是| C{开启且命中复合只读意图或有效补充}
 C -->|否| D[保留旧分流]
 C -->|是| E[保存脱敏意图]
 E --> F{模型计划合法}
 F -->|否| G[安全规则计划]
 F -->|是| H[逐步执行授权读取]
 G --> H
 H -->|拒绝或失败| I[隐藏结果或提示稍后重查]
 H -->|多笔| J[追问尾号]
 H -->|唯一| K[模板展示状态和资格]
 I & J & K --> L[保存脱敏回答]
 L -->|用户另行选择| M[原页面重新核验和预览]
 M --> N{明确确认}
 N -->|否| O[不提交]
 N -->|是| Q[沿用原模拟申请]
```

**图 3　AGT-02～05 按商品查询物流与退货资格时序**

```mermaid
sequenceDiagram
 actor U as 用户
 participant C as ChatService
 participant H as 会话库
 participant A as Agent
 participant M as Ollama
 participant O as 合成订单
 participant F as 模拟售后
 U->>C: 复合提问
 C->>H: 验证会话归属并保存意图标签
 C->>A: 当前授权和本次条件
 A->>M: 工具定义和有限意图
 M-->>A: tool_calls 或错误
 A->>A: 验证全部计划或使用只读规则
 A->>O: 按本人查询订单
 O-->>A: 含归属的列表
 alt 归属或响应无效
 A-->>C: 终止并安全提示
 else 可核对
 A->>F: 仅查本人商品目录
 F-->>A: 商品和资格快照
 alt 多笔或关联冲突
 A-->>C: 追问或停止
 else 唯一且已发货
 A->>O: 由服务端选取已校验订单查物流
 O-->>A: 包裹节点
 A-->>C: 脱敏结果或失败提示
 else 其他状态
 A-->>C: 状态说明
 end
 end
 C-->>U: 单次输出
 C->>H: 保存回答
 C->>A: 保存成功后才登记追问
```

## 3. 逐项设计

<a id="agt-01"></a>
### AGT-01 分流
在 ChatService.stream 原人工优先、会话归属检查之后识别复合意图。先排除制度和操作命令，再处理有效补充及复合只读提问，最后交回 OrderAssistant.classify。非流式同用。业务问答沿用【模拟订单】前缀及历史过滤。

<a id="agt-02"></a>
### AGT-02 规划
orders 下新增 AgentPlanner，POST 本机 /api/chat，使用 tools、非流式和禁用思考。限定函数名、空参数、集合、顺序和响应大小。校验失败整体舍弃。详细条件见[规则](detailed-design.md#plan)。

<a id="agt-03"></a>
### AGT-03 工具
OrderClient 继续校验租户、账号、订单及包裹；aftercare 新增只读门面，复用 SyntheticService.items 的归属和结构校验，共用剩余时限。无创建、预览或确认函数。

<a id="agt-04"></a>
### AGT-04 执行和呈现
CustomerAgent 按依赖执行，商品须用本次目录确认，订单和商品的尾号关联必须唯一。未发货跳过包裹查询。前端复用原模拟标识、正文换行和售后入口，不新增接口或客户端工具参数。

<a id="agt-05"></a>
### AGT-05 追问
只在刚保存的追问回答上绑定临时条件。紧接着输入四位尾号后重新查询。上下文不落库，过期或重启时退回普通查询，禁止沿用资格快照。

<a id="agt-06"></a>
### AGT-06 写入隔离
Agent 不注入写服务。用户需另开原“模拟售后”表单，保持后端资格复核、确认时限和防重规则，操作与本次聊天读取无联合事务。

<a id="agt-07"></a>
### AGT-07 故障
规划不可用只降级一次，工具失败不再重新规划。中断传播到既有失败记录。按固定枚举记录模型或规则、工具名称、结果和时间，不记录请求正文、业务编号、凭据和回包。工具结果不进入模型或共享缓存。

## 4. 实施与回退

先交付规划、执行和分流，再接隔离测试与演示入口。无数据库或网关变更。权限、超时或复合意图误触发时设 AGENT_ENABLED=false 并重启，复测原问答、物流和售后预览；必要时恢复 d858efb 服务，保留 V14 和已有脱敏历史。

## 5. 追踪矩阵

|需求|设计和实现落点|验收与通过条件|
|---|---|---|
|[AGT-01](#agt-01)|ChatService 分流|A1 原入口不变|
|[AGT-02](#agt-02)|AgentPlanner|A2、A3 真模型有效，非法工具不执行|
|[AGT-03](#agt-03)|OrderClient、只读门面|A4、A5 资格真实且无越权|
|[AGT-04](#agt-04)|CustomerAgent|A6 顺序、预算、模板均正确|
|[AGT-05](#agt-05)|会话追问|A7 重查并隔离|
|[AGT-06](#agt-06)|原售后页面|A8 聊天写入零次|
|[AGT-07](#agt-07)|失败和开关|A9、A10 降级、取消和回归|
