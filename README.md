# xJAssistant 企业智能客服

用户可以在同一会话中查阅有权限的企业资料、核对引用、查询模拟订单、申请退换货并跟踪人工工单。v3.0 支持一次查询物流和退货资格，已通过本地学习验收，尚未发布。详见[交付说明与截图](docs/versions/v3.0/delivery.md)和[验收记录](docs/versions/v3.0/verification.md)。

管理员可在“异常管理 → AI 问答”核对最近 100 条知识问答的检索、阶段耗时和 Token 用量。默认关闭，需按[持久化观测运行手册](docs/05-operations.md#obs-ops)单独启用。下方临时演示会清理测试卷。

## 本机体验完整流程

普通启动默认关闭业务集成。若查询订单提示“尚未开通”，请使用下面的隔离演示。它使用合成订单、模拟坐席和固定模型回答，不需要 Ollama，也不会联系真人或办理退款。

准备 JDK 21（设置 JAVA_HOME）、Maven、Node.js 24 和已启动的 Docker（含 Compose）。首次从仓库根目录执行以下命令。已有前端依赖且锁文件未变时可跳过第一行。

```sh
npm --prefix frontend ci
mvn -q -f gateway/pom.xml package
mvn -q package
node verification/v2.2/demo.mjs
```

体验 v3.0 复合查询时，将最后一行换成 `node verification/v2.2/demo.mjs --agent`。本机 Ollama 的 qwen3.5:4b 负责工具规划，知识问答仍为固定回答。可问“查一下双肩包到哪了，如果签收了还能退吗？”，再把双肩包换成衬衫，按提示回复一个尾号。规划失败会改用规则，详见[核验方法](docs/05-operations.md#agent-ops)。

打开终端打印的网址（默认从 5174 开始），使用 `demoalice` 和本轮随机密码登录。普通注册账号没有这笔模拟订单。按顺序在同一会话操作。

| 输入 | 核对结果 |
|---|---|
| 退货制度是什么？ | 查看制度回答和资料引用。固定回答仅用于演示流程。 |
| 查询订单 | 核对订单尾号及状态。 |
| 我想退双肩包 | 核对商品和可申请量，点击“是这笔，办理退货”，填写数量和原因。预览后点击“确认提交申请”才会创建申请。 |
| 帮我找人工 | 点击“核对人工交接内容”，按需选择是否附带售后查询引用。预览后点击“同意并提交工单”。 |

在“人工工单”中点击“查询工单进度”。模拟坐席约 15 秒接手、60 秒解决。工单解决不代表售后审核通过。若提交结果待核实，请保留追踪号并查询原请求，避免重复提交。

在演示终端按 Ctrl+C 清理本轮临时数据。需要用真实模型验证问答时，请使用下方的常规启动方式。

## 项目文档

先看[最终目标与版本路线图](docs/roadmap.md)，各版本独立需求从这里进入。继续开发前请核对[进度与变更台账](docs/progress.md)和[仓库开发约定](AGENTS.md)。下表中的需求和概要设计对应 v1.0 存量基线。

| 文档 | 主要内容 |
|---|---|
| [项目介绍](docs/01-overview.md) | 产品边界、架构图、代码目录和需求索引 |
| [需求规格说明书](docs/02-requirements.md) | 18 项功能的业务背景、规则和验收场景 |
| [概要设计与选型理由](docs/03-design.md) | 逐项实现、设计取舍、流程图和源码入口 |
| [接口与数据字典](docs/04-reference.md) | API、流式事件、表结构、状态变化和迁移 |
| [运行与排障手册](docs/05-operations.md) | 本地配置、演示步骤、诊断 SQL 和故障定位 |

## 基础链路

```text
Vue 3 → Spring Cloud Gateway（JWT 校验）→ Spring Boot Chat API（JWT 校验与用户隔离）→ PostgreSQL
                                           └→ Flyway 数据库迁移
```

## 本地启动（知识问答与 Ollama）

需要 Java 21、Maven、Node.js/npm、Docker 和 Ollama。

1. 在根目录执行 `docker compose up -d postgres rabbitmq`，等待两个依赖就绪。
2. 启动本机 Ollama，执行 `ollama list`。缺少模型时分别执行 `ollama pull bge-m3` 和 `ollama pull qwen3.5:4b`。
3. 在项目根目录执行 `mvn spring-boot:run` 启动聊天 API（端口 8080）。
4. 在另一终端执行 `mvn -f gateway/pom.xml spring-boot:run` 启动网关（端口 8081）。
5. 在 `frontend` 目录首次执行 `npm ci` 安装依赖，执行 `npm run dev`，打开 [问答页面](http://localhost:5173)。

也可以用 `docker compose up --build` 启动数据库、RabbitMQ、容器版 Ollama、聊天 API 和网关。容器版 Ollama 使用独立模型卷，需在容器内准备两个模型，并避免与本机实例争用 11434 端口。Vue 仍单独启动。

## JWT 认证

- `POST /api/auth/register`：注册并返回访问令牌
- `POST /api/auth/login`：登录并返回访问令牌
- 其他 `/api/**` 请求均需携带 `Authorization: Bearer <token>`
- 令牌默认有效期 2 小时。用户 ID 和租户 ID 从已验证的令牌中读取，客户端不能指定其他用户的会话。
- Vue 将令牌保存在当前标签页的 `sessionStorage`，退出时清除。
- 本地开发有默认 JWT 密钥，**仅供本地使用**。部署时必须为网关与聊天 API 配置一致的 `JWT_SECRET`（至少 32 字节的 Base64 值），并单独配置数据库口令。HS256 密钥仅用于此单体项目的初始部署；若之后拆分服务，应改用非对称签名与密钥轮换。
- 普通注册账号默认是 `USER`。首次初始化管理员时，通过 `APP_ADMIN_USERNAME` 和 `APP_ADMIN_PASSWORD` 环境变量指定账户；新账号会被创建为管理员，已存在账号会被提升为管理员。初始管理员创建后建议移除密码环境变量并重启。
- 当前版本按单企业部署，所有用户共享 `APP_TENANT_ID`（默认固定 UUID），知识库及会话数据统一归属该租户。部署后不要随意更换此值；Flyway V6 会把已有租户数据归并到该 ID。

Flyway 首次启动时创建用户、会话和消息表。迁移脚本位于 `src/main/resources/db/migration`；Hibernate 仅校验结构，不自动改表。

## 知识入库基础

- PostgreSQL 使用 `pgvector/pgvector` 镜像；Flyway 建立知识库、文档、版本、入库任务、片段和向量表。
- 原始文件通过 `DocumentObjectStore` 接口存取；本地实现写入 `./data/knowledge-objects`，Docker Compose 使用持久卷挂载该目录。
- 向量列暂不固定维度；Embedding 模型确定后再按实际维度加 ANN 索引。
- 管理 API 位于 `/api/admin/knowledge-bases`，仅管理员 JWT 可访问。支持创建知识库、上传 PDF/DOCX/TXT/Markdown、上传新版本、查看入库任务并发布处理完成的版本。
- 文档入库成功后状态为“待发布”；管理员在知识库管理页发布 `READY` 版本后，版本才会成为用户问答可检索的当前版本。更新版本处理期间，原已发布版本继续有效，直到新版本发布替换。
- 知识入库任务通过 PostgreSQL 事务发件箱可靠投递到 RabbitMQ `knowledge.ingestion` 队列；RabbitMQ 未启动时，发件箱会保留事件并持续重试。消费者使用 Apache Tika 解析、切片并调用 Embedding 模型，将片段和向量存入 PostgreSQL/pgvector。管理控制台可在 `http://localhost:15672` 查看队列（本地默认账号 `support_chat`，密码 `support_chat_dev`）。
- 本地开发启动依赖：`docker compose up -d postgres rabbitmq`。IDEA 直接启动 Java 后端时，RabbitMQ 默认连接 `localhost:5672`；通过 Compose 启动后端时使用 `rabbitmq:5672`。默认凭据仅用于本地开发，部署时请设置 `RABBITMQ_USERNAME` 和 `RABBITMQ_PASSWORD`。
- 入库消费者使用 Apache Tika 3.4.0 按真实内容识别并解析 PDF、DOCX、TXT、Markdown；按标题/段落和 1200 字符目标长度切片，默认重叠 120 字符。切片通过 Ollama `bge-m3` 批量生成 1024 维向量，和文本块一起保存到 pgvector。扫描 PDF 没有可提取文字时会将任务标记为失败并提示需要 OCR；OCR 尚未接入。
- macOS 本地运行可执行 `brew install ollama`、`brew services start ollama`、`ollama pull bge-m3`。IDEA 启动后端默认访问 `http://localhost:11434`；也可使用 Compose 中的 Ollama 服务（`docker compose up -d ollama`，首次启动后运行 `docker compose exec ollama ollama pull bge-m3`）。Rabbit 消费者会等到配置的 Embedding 模型出现在 Ollama `/api/tags` 后才启动，避免模型未就绪时把待处理任务错误消费掉。

## RAG 问答

- 聊天请求使用当前用户 JWT 的租户 ID，只检索该租户下知识库中已发布版本的片段；默认用 BGE-M3 生成查询向量，并以 pgvector 精确相似度取前 6 条，低于 `RAG_RETRIEVAL_MIN_SCORE` 的结果不送入模型。
- 找到相关资料后，Ollama 聊天模型根据片段生成回答并标注 `[1]` 等引用号；来源标题、章节及摘录会随消息保存，重新打开会话仍可查看。无足够相关资料时系统直接提示转人工，不请求模型编造答案。
- 默认生成模型为 `qwen3.5:4b`，需在后端配置的 Ollama 实例中可用；可用 `RAG_GENERATION_MODEL` 更换模型，并通过 `RAG_RETRIEVAL_TOP_K`、`RAG_RETRIEVAL_MIN_SCORE` 调整召回范围和最低相似度。若模型不可见，检查 `ollama list` 及 `OLLAMA_BASE_URL` 指向的服务。
