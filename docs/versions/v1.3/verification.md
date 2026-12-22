# v1.3 验收记录

按[定稿门槛](requirements.md#evaluation)与[设计](design.md)区分模拟、真实对照和人工审核。初始状态为未验证。

## 2026-12-21 第一批核验

- `9ad5dd6`、`91c4a64` 增加版本与片段标识、引用投影和界面兼容。JDK 21 执行 `mvn -o -q package` 35 项通过，`cd frontend && npm run build && npm test` 8 个入口通过。隔离 V11 下 `node verification/v1.2/access.mjs` 批次 acl01abf28467b9ae 通过授权与恢复回归。
- `node frontend/test/rel01.mjs 01-A fixed` 首次 rel01d0155fac83b3 因新增 false 标志与旧消息结构不一致失败。`5d31ca6` 只在无效引用时输出标志，重打包复跑 rel01e22a77da9678 通过。以上为默认向量模式，固定模型。
- 用户已核对并确认封存 [24 道保留题](holdout.md)，原件 `e9ce832`，摘要见[封存文件](../../../verification/v1.3/holdout.sha256)。仅在锁定配置后执行正式对照。不得用保留集调参。

## 2026-12-21 RET-01～07 首轮正式对照

**未通过。** [对照表](report.md)与[逐轮排序](details.json)保留冻结结果。默认保持向量模式和关闭展示过滤。未修改已封存的标注或据此调参。

- `21492e8` 接通双路检索、重排与计量。真实调优集 `node verification/v1.3/run.mjs tune ranked` 的 [36 轮](evidence/tune-ranked-ret075fde798032c0.jsonl)中，临时办公电脑误入采购章节。批次记录启动时 HEAD，包含当时未提交的实现。仅用调优集调整标题、正文与向量首位权重，补充回归。调整后 JDK 21 `mvn -o -q package` 41 项通过，`node verification/v1.3/paths.mjs` ret06478880cff2d9 固定响应通过。覆盖全角编号、缺失和多编号、澄清、换题、缓存、发布后历史版本、跳号及无效引用。预算溢出与重排超时由 RetrievalTest 覆盖。
- `node verification/v1.3/lock.mjs` 一次性写入[锁定清单](../../../verification/v1.3/lock.json)，随调整提交为 `46bc94b`。Darwin 25.4.0、16 GiB、Node v24.14.0、pgvector 1.0.0-pg17-trixie、RabbitMQ 4.1-management、Ollama 0.40.22。bge-m3:latest 与 qwen3.5:4b 预热后检查驻留，单并发、关闭答案缓存。两次隔离导入以章节、片段序号与文本核对相同快照，独立数据库 UUID 不共用。
- 顺序运行 `node verification/v1.3/run.mjs formal vector` 与 `node verification/v1.3/run.mjs formal ranked`，各 180 个目标轮、30 个前置轮、1 个预热轮。请求错误 0。各组实际生成前置回答可能不同。混合召回用新路径同请求的融合阶段，未另跑第三组生成。两次 `node verification/v1.3/report.mjs` 的 report.md、details.json、review.html SHA-256 一致。后续复核直接离线重算，不重建锁或复跑保留集。
- 调优集固定 Precision@6 从 99/540 降至 96/540。code1 明确限定 BX-07，三轮排除已标为补充的 FE-02。保留集 hold-rewrite1 三轮均将 BX-17 放首位、BX-07 放第二位，仅送入 BX-17。直接证据保留 57/60，低于全保留要求。差旅材料 direct1 三轮仅送 BX-07。展示来源编号与送模位置不一致 0 轮，不代表每条事实都有支持。
- `node verification/v1.3/calibrate.mjs` 的[分段校准](evidence/calibration.json)覆盖 357 个实际生成目标轮。2 和 200 字输入重复计数分别为 13、112，未执行强制卸载冷启动。固定顺序追加模板、系统、问题、历史，资料取终态实测总量减去前四段。分段归因依赖追加次序。8 个完整重放绝对偏差均为 0。规则重排无模型调用。保留集配对 57 轮按此顺序分别为 3306 / 5985 / 519 / 400 / 12000 和 3306 / 5985 / 519 / 338 / 2457。原路径 hold-code2 三轮无证据未生成，排除于配对，仍计入全量。输入下降 43.25%，首段 P95 下降 40.65%，送模无关占比相对下降 59.87%。节省无法抵消必要证据丢失。
- `node verification/v1.3/report-test.mjs` 验证缺轮、错误编号及模拟评分汇总。`node frontend/test/review-v13.mjs --verify` 用临时 Chrome 下载校验导出与续审，未写入正式评分。[审核页](review.html)共 214 组，尚未人工确认。导出的 review-v1.3.json 全量核准后放入本目录再重算。人工质量与错误复用结论未出，正式对照禁用缓存，不能推断零错误复用。

## 固定代理与回退

以下均为本地隔离环境，不纳入模型质量统计。验证脚本见 `7c7e7db` 及同期前端测试。

- `node verification/v1.3/faults.mjs` 首次 ret050abf2ab402d0 的固定向量全部相同，电脑题取到差旅缓存。测试改用分主题向量，ret0542148385ad3a 通过生成中发布、词面语句超时回滚、单路重查、显式编号保护及降级不写缓存。该测试不代表真实模型缓存复用正确率。
- `node verification/v1.3/isolation.mjs` 首次 ret03b657e22fa288 测试变量引用早于初始化，修正后 ret033cc9172551eb 通过进行中撤权、管理员无阅读权、恢复授权、同库回退 vector 并关闭过滤。回退后旧正文不变，完整三条来源可读，新问恢复六条，未跨模式命中缓存。
- `node verification/v1.2/access.mjs` acl01271cf1b6e224 与 `node frontend/test/access.mjs --verify` acl03c093fcf92ee2 通过默认路径权限、审计、跨租户、恢复、移动端撤权及重登回归。
- 首次批处理将文件与参数合并导致模块未找到。单独运行 `node frontend/test/retrieval.mjs --verify` ret03ee56dcbbb9e1，Chrome 159.0.8154.110 通过流式与刷新后 [1]、[3] 原号、版本及无效编号提示。

[变更评审 CR-01](changes.md) 待决定。人工审核未完成，不能据自动检查宣称版本通过。

## 2026-12-22 v1.3 CR-01 第二轮定稿

用户批准[第二轮规则与复评方案](detailed-design.md#round2)。RET-01、04～07 保留原门槛，明确限定编号题只标指定范围内的直接和补充证据，两组同标，另报旧口径差异。首轮证据封存，旧保留题只作回归。另建 24 题独立审核后封存，36 题调优。采用领域扩词、连续语义分、主题动作匹配、必要覆盖与低置信度保护。先分阶段回归，再冻结新配置进行 360 目标轮对照。验证无词面、平分、多子问、冲突、预算、缓存隔离及 V11 权限。维持默认 vector。增加 18～28 有效小时，人工等待另计。首轮未通过结论不变。

## 第二轮候选验证（2026-12-22）

- 依据 `12364d4`，候选 `78b9be8`，旧集回归与统计 `8a4c823`，模拟报告校验 `2c8f64a`。JDK 21、Node v24.14.0、Ollama 0.40.22，pgvector 1.0.0-pg17-trixie、RabbitMQ 4.1-management。无数据库变更。首次包测试未将借用单识别为材料，修正规则后 `mvn -o -q package` 成功，增加单测后 `mvn -o -q test` 45 项通过，含 RetrievalTest 10 项。两次运行 `node verification/v1.3/report-test.mjs`（默认与追加 `--round2`）均通过，使用模拟数据。
- 固定响应。在 verification/v1.3 目录下用 node 运行 paths.mjs（ret06f07a1d3f35f7）、faults.mjs（ret05968577c0db68）、isolation.mjs（ret03090951f27a6c），编号与追问、引用、版本、超时与禁写缓存、撤权及回退均通过。
- 真实调优命令 `node verification/v1.3/run.mjs tune ranked --round2`。首次 ret077e7884f3fa4e 预热后双模型驻留检查失败，只存预热，不计目标轮。补热嵌入模型并逐个核验名称后完成第二次运行。旧保留题仅执行 `node verification/v1.3/run.mjs regression ranked --round2`，不作为独立盲测。运行中也有其他隔离回归任务，禁止按本批时延判定正式门槛。
- `node frontend/test/retrieval.mjs --verify` ret03d2d5340e5ca2，Chrome 159.0.8154.113 原编号、提示与刷新通过。默认路径 `node verification/v1.2/access.mjs` acl01b6c83bffe632 及 `node frontend/test/access.mjs --verify` acl03a1ed79526f26 权限隔离、撤权、恢复和移动端通过。
- [阶段结果与原始记录](round2/stages.md) 的两个完整批次与本机候选 JAR 的 SHA-256 一致。运行 `node verification/v1.3/round2/stages.mjs docs/versions/v1.3/round2/evidence/*9b440* docs/versions/v1.3/round2/evidence/reg*` 两次输出一致。60 目标轮请求错误及展示编号位置错配均为 0。调优集必要证据送模 30/30，旧集回归 20/20。hold-rewrite1 向量仍排 BX-17、BX-07，新路径重排 BX-07 第一，仅送该条，回答部门经理。未进行正式人工判分。
- 旧集 hold-unknown2 虽拒答打车上限，却附带将 FE-01 的 1.5 万元误述为 5 万元。金额断行风险仍在，沿用 v1.1-CR-02 延期决定，不改切片，不用已揭盲题调参。两批无答案题仍送入 4 条无关片段。
- 独立审核入口为[第二轮 24 题及标注](round2/holdout.md)。截至本次记录，未封存、未执行第二轮正式对照。审核后校验摘要并写入 round2/holdout.sha256，再运行 lock.mjs、run.mjs formal vector、run.mjs formal ranked、calibrate.mjs、report.mjs，各命令均在 verification/v1.3 下以 node 执行并追加 `--round2`。正式性能对照期间不并发其他负载。

## 2026-12-22 CR-01 第二轮正式对照

**检索与成本自动指标达标，整版待人工复核，未发布。** [第二轮报告](round2/report.md) · [逐轮明细](round2/details.json) · [审核页](round2/review.html)

用户已独立核准[新 24 题](round2/holdout.md)。重新生成审核表与原件无差异，摘要 93bcc4a6…2219e7e8，`fb5ba03` 封存[配置与全文摘要](../../../verification/v1.3/round2/lock.json)。与回归批次构建、模型及参数一致。Darwin 25.4.0、16 GiB、JDK 21、Node v24.14.0、pgvector 1.0.0-pg17-trixie、RabbitMQ 4.1-management、Ollama 0.40.22，bge-m3:latest 和 qwen3.5:4b 预热驻留，单并发、禁用答案缓存。两组各 60 题三轮，每组额外预热 1 轮、追问前置 30 轮。

以下为本次运行记录，在仓库根目录执行。封存及推理仅记录历史，离线复算只运行 report 命令。

```sh
node verification/v1.3/lock.mjs --round2
node verification/v1.3/run.mjs formal vector --round2
node verification/v1.3/run.mjs formal ranked --round2
node verification/v1.3/run.mjs retry ranked --round2
node verification/v1.3/report.mjs --round2
node verification/v1.3/calibrate.mjs --round2
node frontend/test/review-v13.mjs --verify --round2
```

### 中断与补测

原始目标轮成功 359/360。新路径调优集 follow3 第 1 轮，首段 625.54 ms，服务端已保存回答并记录 [230 个输入 Token](round2/evidence/interrupted.txt)，客户端连接 terminated，缺完成时延，根因未确认。首次报告按预期阻断。`8c497c2` 仅增加失败轮补测和合并校验。独立容器使用相同锁和语料，额外预热、前置及目标各 1 次，复核片段顺序和全文，补测目标首段 1042.28 ms、总耗时 1572.76 ms、输入 230。原文件保留，追踪号和映射见报告。有效样本按补测后 360 轮计算，首尝试额外 230 不含在有效轮输入总计内。新保留集无补测。计入中断的服务可用性不能按 100% 汇报。

### 指标及边界

- 必要证据保留调优 90/90、新保留 60/60。两集 Hit@6 和全覆盖均 100%，重排 Precision@6 与同期向量持平，分别为 96/540、60/360。编号题按批准范围计分，旧口径仍为向量 99/540、重排 96/540。展示映射不一致 0。保留集无答案题仍有 9/12 轮送入无关片段，拒答质量须逐组确认。
- 保留集无关率 369/429 → 9/69，相对下降 84.84%。双方生成配对 60/60，模板、系统、问题、历史、资料分段合计分别为 3480 / 6300 / 615 / 363 / 12918 和 3480 / 6300 / 615 / 258 / 2124。输入 23676 → 12777，首段 P95 1517.24 → 978.79 ms，总耗时 P95 2230.49 → 1831.23 ms。
- 360 个唯一有效追踪号，342 次生成与[校准记录](round2/evidence/calibration.json)逐条吻合，18 次未调用。8 个完整重放绝对偏差均为零。两次离线重算三份产物 SHA-256 一致。Chrome 导入导出测试 `f49832b` 通过，未写入正式评分。
- 人工确认合并后的 212 组，导出 review-v1.3-r2.json，完整核准后放入 round2 目录，执行上述 report 命令。事实支持率、完整正确率、无依据拒答率及错误复用尚不能宣称达标。默认向量路径不变。

## CR-02 学习项目验收调整（2026-12-22 用户批准）

本条优先于此前全量人工判分要求，仅改变本版模型效果验证。保留两轮原始结果与自动门槛，取消 212 组必审及以全量人工指标作为完成条件。抽取第二轮原始首轮两套题各六类第 1 题，逐题对照向量和 ranked 共 24 个回答，另核对中断补测与既有误删、金额风险。对照原文检查必答、禁止结论、引用及拒答，区分命中、局部效果偏差和核心错误。抽查由 AI 执行，不冒充用户评分或推断总体准确率。

保留 RET-01～07 核心用例和 V11 权限、缓存、版本、回退实证。复跑单元、隔离检索、撤权回退、Chrome 断流恢复及缓存回归。未授权读取、错误跨权限复用、编号错配、残缺答案成功落库等核心故障均阻塞验收。个别效果偏差须记录修正与复验方法。接口、默认开关与发布流程不变。

## 2026-12-22 CR-02 本地学习验收通过

[抽查明细](spot-check.md)覆盖 12 对回答。follow3 补测年假提交人事系统 [1]，来源 HR-03 正确。沿用第二轮 JAR 6a060a82f4b2、JDK 21、Node 24、Chrome 159.0.8154.113 及隔离数据库和消息队列。以下命令均退出 0，浏览器和集成用固定代理，真实模型沿用第二轮记录。

|命令|证据与结果|
|---|---|
|`mvn -o -q test`|45 通过，失败和跳过均为 0|
|`node verification/v1.3/paths.mjs`|ret06e3c1716a08d8 编号、追问、缓存、版本及投影通过|
|`node verification/v1.3/isolation.mjs`|ret0311cb4382c1f1 撤权、管理员隔离、向量回退通过|
|`node frontend/test/rel01-failures.mjs 01-C`|rel01a3ef245c757a 模型截断、失败重读与后续请求通过|
|`node verification/v1.1/cache.mjs fixed`|rel03da39cd9cb845 03-A/B/C 命中、隔离和发布失效通过|
|`node frontend/test/retrieval.mjs --verify --capture`|ret0313bdcafb0b0d 跳号、无效引用提示和重读通过|

保留两轮原结论与未知项，不宣称完成全量人工评分或已定位连接中断。无生产发布。
