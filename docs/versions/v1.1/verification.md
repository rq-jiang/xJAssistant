# v1.1 分项验收记录

## 2026-12-21 REL-01 01-A 正常会话

[需求](requirements.md#REL-01) · [设计](design.md#REL-01) · [复跑与清理](../../../verification/v1.1/README.md)

定稿依据 `455e6f2`。环境及会话夹具 `e68e2e6`，浏览器入口 `8d37926`，中文流帧读取修正与复跑提交 `7562224`。业务代码保持 `4ec3a78`。macOS Darwin 25.4.0、16 GiB、JDK 21、Node 24.14.0、Chrome 159.0.8154.110。每组独立 pgvector/pgvector:1.0.0-pg17-trixie 和 rabbitmq:4.1-management，Flyway 成功 9 条，入库监听启动且网关健康 UP。

执行 `export JAVA_HOME=$(/usr/libexec/java_home -v 21)`，随后 `mvn -o -q package`、`mvn -o -q -f gateway/pom.xml package` 均成功，后端已有测试 23 项通过。首轮期间另执行 `(cd frontend && npm test)`，原退出与 401 测试通过。Node 也发现了集成入口文件，未传参数时不会运行 01-A，不能计入场景通过数。

首轮 `node frontend/test/rel01.mjs 01-A` 在固定组 rel015af79c255b62 失败。页面显示首段中文，自动化工具读取的 done 中文乱码，与 GET 不同。改为浏览器内读取 Fetch 响应副本，保留对原始流的增量显示和内容等值断言。原命令复跑退出码 0。

| 组别与 run | 追踪号 | POST / delta / done | 新消息 / 引用 | 查询向量 / 生成 | 乙读甲会话 |
|---|---|---|---|---|---|
| 模拟 rel015673bcbb0aad | `7e30b401aff54ffba2f768aaf8f1233f` | 1 / 2 / 1 | 2 / 1 | 1 / 1 | 404 |
| 真实 Ollama rel018f8ca9868791 | `75e28d6174e04bd888a9ea818391b7c7` | 1 / 12 / 1 | 2 / 1 | 1 / 1 | 404 |

两组均经网关注册甲乙、管理员上传发布 travel.md，甲问“差旅报销需要提交哪些材料？”。模拟组首段“需要发票”可见时库中仅一条用户消息，随后放行完成。真实组使用 bge-m3 和 qwen3.5:4b。两组增量拼接等于最终正文，done 与 GET 一致，消息表中 ID、角色、正文、失败码、引用一致，刷新后正文和摘录一致。仅 01-A 通过。01-B～E、两类 504、REL-02～05 及最终候选构建回归待执行。本次不计入质量基线或发布验收。

## 2026-12-21 REL-01 过期、断流、取消、丢帧和依赖超时

[验收条件](requirements.md#REL-01) · [场景设计](design.md#REL-01) · [执行入口](../../../frontend/test/rel01-failures.mjs) · [复跑方法](../../../verification/v1.1/README.md)

沿用上述机器和隔离镜像。执行 `export JAVA_HOME=$(/usr/libexec/java_home -v 21)`、`mvn -o -q package`、`mvn -o -q -f gateway/pom.xml package`。两次构建成功，后端 23 项通过。执行 `(cd frontend && npm test)` 时原退出与 401 用例通过，两个未传参数的入口文件不计为集成验收。每例经 Chrome 159、Vite、网关及应用连接独立数据库与队列，检查 9 条成功迁移、监听启动、网关健康、制度发布及乙读甲会话 404。测试用真实鉴权与持久化，模型由代理替代，未操作真实用户数据。

### 首轮未通过及修正

- `2d8ef91` 增加短效实例及代理故障控制。`da9e147` 执行 `node frontend/test/rel01-failures.mjs all`，01-B（rel0188f10ecb7a97）收到 401、登录表单清空且保留提示，但检查所有存储键时失败。[A02](../../02-requirements.md#A02) 和 [C01](../../03-design.md#C01) 允许保留活动会话 ID。`1bd014b` 仅放行此候选键，增加角色预置和旧消息不可见检查。
- 随后分别执行 `node frontend/test/rel01-failures.mjs <场景名>`。`1bd014b` 的 01-C（rel016cd7e7f75c7c）已检查失败行，读取错误帧时 Chrome 报 Network.getResponseBody 无数据。`e621bd0` 在页面取消读取前为断流及 504 保存独立响应副本，保留页面原流。01-D 不复制响应，01-E 才缓冲响应并修改帧。两个首轮失败均未计入通过结果。

### 逐项证据

以下只统计目标轮，调用列为查询向量 / 生成。每例仅发起一次目标 POST。HTTP 200 表示已建立流，业务结果另查错误帧、数据库和页面。

| 场景与提交 | run 与追踪号 | HTTP | 调用 | 新增消息及页面结果 |
|---|---|---:|---|---|
| 01-D · `1bd014b` | rel0140d79adf6112 · `1499070618c142aca3916e3b370235e4` | 200 | 1 / 1 | 首段可见后点击停止，浏览器请求中断。仅用户行 CHAT_CANCELLED，恢复读取及刷新共 2 次 GET，显示回答已中止，重新编辑仅填草稿 |
| 01-E · `e621bd0` | rel01ad29183ebcf9 · `7865db17027c45dfa73fb49d285ab917` | 200 | 1 / 1 | 原 done 与保存结果一致，去掉 done 后自动 GET 1 次，原一问一答、助手 ID、正文和引用保持一致，无重发 |
| chat504 · `e621bd0` | rel0136e45743f8ea · `7623058999d74f9e9f04bdfa4f861458` | 200 | 1 / 1 | 生成输出前收到上游 504，SSE error 和唯一新增用户行均为 GENERATION_TIMEOUT |
| embed504 · `e621bd0` | rel01aaef14ef34bd · `0ab20a16a51644d5b09d15f236cfa2f9` | 200 | 1 / 0 | 向量请求收到上游 504，未生成，SSE error 和唯一新增用户行均为 EMBEDDING_TIMEOUT |
| 01-B · `e621bd0` | rel016d21e83ff417 · `99ebfdd976324226861b16279c0957a0` | 401 | 0 / 0 | 10 秒令牌先成功读取，等到 exp 后 62 秒才提交。清空账号、密码、令牌和角色，保留过期提示与追踪号，新令牌重读与数据库均为零消息 |
| 01-C · `e621bd0` | rel01cc6f35c52fc1 · `2c3fcada07c74545be466368146e2675` | 200 | 1 / 1 | 首段后模型缺 done，SSE error 与用户行均为 GENERATION_INVALID_RESPONSE，无助手残片，重新编辑只填草稿。后续提问的模型历史逐项匹配此前成功轮，排除失败轮，最终 5 条消息 |

**结论**　四个剩余场景与两个上游 504 用例分别通过。01-C 和两个 504 的错误帧、响应头和页面追踪号一致，均未收到 done。504 验证上游状态映射，未实际等待长时间网络超时。结合上次 01-A，REL-01 当前分项验收完成，正式候选构建仍需回归。

**REL-05 观察项**　01-D 同一追踪号在 00:54:50（本机时间）先由 ApiExceptionHandler 记录 INTERNAL_ERROR，异常类型 AsyncRequestNotUsableException，原因为客户端断开；随后 ChatController 处理取消，数据库为 CHAT_CANCELLED。页面和持久化符合 01-D。按定稿 REL-05-01、06 验证主动停止不计系统故障并避免重复告警，当前尚未实现该分类。本次只修改测试及文档。

## 2026-12-21 REL-02 入库与恢复

提交 `423c49c`，同机 JDK 21、Node 24.14、隔离 PostgreSQL 17/pgvector、RabbitMQ 4.1-management。依次执行 `mvn -o -q package`、`mvn -o -q -f gateway/pom.xml package`、`node verification/v1.1/ingestion.mjs`。运行 rel02d6b501e08217，关闭答案缓存，真实网关、数据库、队列、调度和解析器，固定模型及故障注入。按 [执行器](../../../verification/v1.1/ingestion.mjs) 内依赖顺序复跑，自动清理。

| 场景 | 实际证据与结论 |
|---|---|
| 02-A | 仅停测试 RabbitMQ 应用。事件 e5c4fd0a-3348-4af8-a48b-9cdd417f70d6 首次未确认、领取 0，恢复后第 2 次投递确认、领取 1。独立单次 embed 504 后投递 1、领取 2，均成功 |
| 02-B | 用原事件字段重投，路由成功，队列 deliver 和 ack 均从 2 到 3。领取仍为 1，切片 ID 和向量摘要不变 |
| 02-C | 模拟无在途任务的租约时间，真实调度执行。9dde6320 未过期保留 PROCESSING/2，fd99df15 过期新增已确认恢复事件并以第 3 次领取成功，e4e218f6 达 5 次后任务与版本失败、有原因无新增事件。仅列任务号前缀，未等待完整 30 分钟或模拟双活 |
| 02-D | d1d52184-80df-4aa3-8c33-428f189d33f4 连续 5 轮均为 16、16、1，末批失败，保留 32 片，版本 FAILED，发布 400。蓝绿两问均只引旧版 |
| 02-E | 旧任务仍 FAILED，新任务 194dc499-ed56-4af3-94e2-de34f78ee6f1 复用版本，重复重试 400，普通用户重试及发布 403。0～32 每片恰有一条非零 1024 维 ollama:bge-m3 向量。发布前后引用从蓝色切换到绿色 |

五项在以上条件下通过。固定模型只核对检索引用与发布指针，未评价回答语义。
