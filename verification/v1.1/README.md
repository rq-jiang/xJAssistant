# REL-01 正常会话复验

在仓库根目录使用 JDK 21、Node 24、Maven、Docker Compose 和本机 Chrome。前端按锁文件安装依赖。确认本机 Docker 可用，真实组使用回环地址 11434 的 Ollama，需已安装 bge-m3 和 qwen3.5:4b。以下离线命令要求本机已有 Maven 依赖。

```sh
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
mvn -o package
mvn -o -f gateway/pom.xml package
node frontend/test/rel01.mjs 01-A
```

最后一条依次运行 fixed、real。单组复跑可在末尾追加 `fixed` 或 `real`。执行器使用现有两个 0.1.0 jar，切换提交后先重新打包。普通 npm test 不启用这条链路。

每组创建随机 rel01 项目与临时目录。核对输出的 run、构建提交、模式和镜像。固定组在首段渲染后检查数据库，再放行后续输出。真实组透传模型调用。两组都检查另一用户读取返回 404，以及结束帧、重读、消息表和刷新页面。通过时输出追踪号、消息数、调用次数与引用数量。此用例仅验证会话一致性，回答质量按 REL-04 另测。

正常结束和断言失败时自动停止子进程并清理本组容器、卷和临时目录。若进程被外部强杀，按输出的完整 run 核对 Compose 项目标签、临时目录及进程工作目录，仅清理本次资源。不要提交临时服务日志。模拟和真实结果分别登记到[验收记录](../../docs/versions/v1.1/verification.md)。

## REL-01 过期与故障复验

同样先按上文打包并指定 JDK 21。以下命令按顺序创建六套独立环境，任一失败即停止。也可把 all 换成一个或多个场景名，按传入顺序复跑。

```sh
node frontend/test/rel01-failures.mjs all
# 示例：只复跑模型故障
node frontend/test/rel01-failures.mjs 01-C chat504 embed504
```

| 场景名 | 控制条件与观察点 |
|---|---|
| 01-B | 临时第二套应用和网关共享签名与测试库，禁用重复管理员初始化。10 秒令牌先在常规网关成功读取会话，再等到 exp 后 62 秒提交，重新登录查库 |
| 01-C | 先完成一轮，再输出一段后结束模型连接，最后用不同问题核对实际模型历史 |
| 01-D | 模型首段后暂停。浏览器停止请求，等待取消写入，再刷新和重新编辑 |
| 01-E | 仅本例缓冲网关响应。核对 done 与已保存消息后去掉结束帧，观察页面自动 GET |
| chat504、embed504 | 分别让生成、查询向量端点在输出前返回 HTTP 504，核对 SSE 错误、追踪号和持久化失败码 |

使用真实 Chrome、网关、应用、PostgreSQL 与 RabbitMQ，模型均由固定代理替代。计数只包含目标轮，排除入库、前置和后续提问。GET 只统计浏览器会话详情请求，包含主动刷新，不含执行器独立校验。504 代表依赖返回超时状态，不覆盖真实网络长时间无响应。

## REL-02、03 和 05

沿用上文 JDK、两次离线打包与 Docker 条件，当前版本要求 Flyway V10。每次调用只操作随机项目，需在根目录执行。每个组合场景复用前置版本和任务，按下列入口完整重放关联步骤。

```sh
node verification/v1.1/ingestion.mjs
node verification/v1.1/cache.mjs fixed
node verification/v1.1/cache.mjs real
node frontend/test/diagnostics.mjs 05
sh verification/v1.1/upgrade.sh
```

入库组会对本项目 RabbitMQ 执行 stop_app、start_app，使用回环管理端口核对 ACK。租约场景仅重置空闲合成任务，不在日常库执行。缓存组打印 embed、chat、命中增量及合成回答。管理页测试调整独立库第二个合成账号的租户和角色，降低轮转阈值。升级演练需要 Git 历史中存在 4ec3a78，其源码仅解包到临时目录。该演练会在专用库暂时改名缓存表和诊断表测试降级，严禁手工在其他库照搬。

## REL-04 采样和判分

使用同一机型和供电方式，避免其他推理。以下三组串行运行，确保当前 JAR 与代码对应。实测机上的常驻 Ollama 来自桌面应用，临时服务选用相同版本。冷启动使用独立进程、回环端口和临时 HOME，复用已下载的模型文件，进程退出时只关闭本次启动的服务。

```sh
export VERIFY_OLLAMA=/Applications/Ollama.app/Contents/Resources/ollama
node verification/v1.1/evaluate.mjs warm
node verification/v1.1/evaluate.mjs reuse
node verification/v1.1/evaluate.mjs cold
```

每个入口输出 run 标识，在 docs/versions/v1.1/evidence 留下独立 JSONL。单题复跑例如 `node verification/v1.1/evaluate.mjs warm follow1`，不能代替完整三轮。按 warm、reuse、cold 顺序把三个 run 传入 report.mjs。重算只读本地明细，不调用推理。review.mjs 用判分明细生成离线 HTML。复核时以实际摘录逐项判断，禁止结论指语义，不能只按子串匹配“可以”和“不可以”。导出 review.json 放到 docs/versions/v1.1，再按相同参数重算并重新生成复核页。未判项不能按通过处理。
