# v1.2 验收记录

[开发前数据预检](preflight.md)仅验证旧结构。2026-12-21 本地 8 项通过。未发布。后续 [v1.1 人工判分与验收](../v1.1/verification.md#acceptance)已完成。

## 环境和被测代码

macOS、JDK 21、Node 24、Chrome 159，独立 Docker Compose 项目使用 pgvector/pgvector:1.0.0-pg17-trixie 和 rabbitmq:4.1-management。实际启动应用、网关、数据库和消息队列。模型由本地代理返回固定向量和合成回答，暂停、超时和依赖故障为受控注入。未使用员工数据。

依据[需求](requirements.md)和[概要设计](design.md) `04e9f36`。V11 与管理接口 `3224ffb`，范围快照、检索、缓存和历史 `85d6a40`，前端 `4c0cb86`，管理资格重校验和恢复演练 `9d2cd75`。最后两轮用例运行时的 HEAD 为 `9d2cd75`，当时工作区中的测试补充分别提交为 `6a650fe` 和 `50665eb`。只有受控测试使用数据库直写来制造故障和构造旧样本。

## 场景与结果

[后端脚本](../../../verification/v1.2/access.mjs)批次 `acl011dc9742b6f2c`，[浏览器脚本](../../../frontend/test/access.mjs)批次 `acl0339caa19e94c0`。禁止出现受限标记的断言均通过，未观察到标记泄露。

| 用例与设计 | 实际结果 |
|---|---|
| [ACL-01-A](design.md#ACL-01) | 以 Flyway target 10 建库，在旧结构写入库后升级，旧库 PUBLIC，新库 RESTRICTED 且名单为空。原库发布后仍能检索。新库未获授权的普通账号和管理员均未读到受限标记 |
| [ACL-01-B](design.md#ACL-01) | 部门单独授权、同时授权、仅角色授权均可读，移除最后一项后隐藏。普通用户修改返回 403，外租户管理员读库返回 404 且看不到审计。管理员降权后原令牌访问组织、知识管理、诊断均返回 403 |
| [ACL-01-C](design.md#ACL-01) | 跨租户成员 404，重复主体和公开带名单 400。相同名单重复保存不增版。两个并发写返回 200 和 409，修订及审计只增加一次 |
| [ACL-02-A](design.md#ACL-02) | 同范围首问和两次复用只生成一次。普通非成员及未授权管理员同题、近义题均无受限标记，模型调用数不增。混合检索时实际送入模型的上下文包含公开标记，不含受限标记 |
| [ACL-02-B](design.md#ACL-02) | 代理暂停旧请求后撤权，新问答拒绝受限资料。放行旧请求后 SSE 正常 done，迟到缓存写入数为 0。临时改名成员表时发送和列表均返回 503，生成调用不增 |
| [ACL-03-A](design.md#ACL-03) | 同题命中两个库，追问后撤销其一，列表、详情、后续流和提示词检查通过。详情标题改为通用文案，受影响消息无引用。拒绝视图未写回，全部恢复后原文可读 |
| [ACL-03-B](design.md#ACL-03) | 移除关联表行模拟旧消息，引用可解析时可读，去掉引用后隐藏。仅恢复部分授权仍隐藏。审计按时间和 ID 续查结果一致，操作人和追踪号已核对 |
| [ACL-03-C](design.md#ACL-03) | 原令牌、重新登录的令牌及重连查询均受新授权限制。两次独立 Chrome 登录，管理员在 390 像素宽页面撤权，读者刷新后正文、标题、引用均无受限内容。并发冲突后刷新恢复最新名单 |

首轮浏览器测试 `acl033b620d6eb205` 中旧窄屏样式隐藏了退出按钮。修复后复测 `acl03ea4841d5a93d` 及最终批次均通过，截图见[交付说明书](delivery.md)。数据库恢复演练用 pg_dump 保存 V10，V11 测试完成后停掉网关与应用，用 pg_restore 在另一数据库恢复，核对 10 条成功迁移、唯一旧库和原 ID，无 V11 审计表，原 V11 审计仍在。未演练生产增量和外部文件恢复。

## 复跑与关键回归

按[基础环境](../../../verification/v1.1/README.md)准备依赖，仓库根目录运行。普通 Maven 测试 33 项通过，前端打包成功，npm test 7 个测试入口通过。独立脚本需另带参数执行。

```sh
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
mvn -o package
mvn -o -f gateway/pom.xml package
(cd frontend && npm run build && npm test)
node verification/v1.2/access.mjs
node frontend/test/access.mjs --verify
node frontend/test/rel01.mjs 01-A fixed
node frontend/test/rel01-failures.mjs all
node verification/v1.1/ingestion.mjs
node verification/v1.1/cache.mjs fixed
node frontend/test/diagnostics.mjs 05
sh verification/v1.1/upgrade.sh
```

- REL-01 正常会话 `rel0103c3757ef74f`，过期、截断、取消、丢失结束帧、生成及向量 504 依次为 `rel015f1bd2709b5e`、`rel01b7e1557bef47`、`rel011d0147d44843`、`rel013135f777088c`、`rel01d2f653c109e2`、`rel0159425e68a19d`，均通过。
- REL-02 `rel029c162108127a` 五项及任务异常历史通过。REL-03 `rel030c2e6b9b7390` 固定响应的精确、语义、数字绕过和发布并发检查通过。前版样本库在 V11 下显式配置租户公开。
- REL-05 `rel05c95c7674c5f6` 应用启动失败，未确定原因。重跑 `rel054c9aed4433b3` 的隔离、游标、筛选、Chrome 和两端日志核验通过。历史回退脚本另固定 V9 和 V10 构建，`rel057750c75b01a8` 验证旧版登录、问答、入库与异常恢复通过，未连接 V11 受限数据。
- REL-04 沿用[前版模型基线](../v1.1/baseline.md)，本轮没有重做真实模型采样，也没有代替人工判分。前版单独归档了人工结果，未改变本轮测试数据。

最终源码 `50665eb` 重新打包网关与后端，Chrome 159 复跑 01-A 固定响应，批次 `rel016781e9de16fc`，追踪号 `cee587ccdc8a41519802440f3454cc41`。一次发送、两个增量、一个结束帧、两条消息、一条引用，其他账号读取返回 404。
