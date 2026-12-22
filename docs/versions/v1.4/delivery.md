# v1.4 多模型与降级交付说明书

[路线图](../../roadmap.md) · [台账](../../progress.md) · [需求](requirements.md) · [概要](design.md) · [验证记录](verification.md)

## 1. 版本概述

继承 v1.3 授权和检索，面向本地部署者处理生成服务不可用。计划 30～42 小时，初始目标 2027-04-04，后续条件预测 2027-05-02。2026-12-22 提前启动，使用隔离模拟服务，无可核实人工工时。未接入外部或真实备用服务。

## 2. 交付功能清单

|需求|能力|实现与证据|
|---|---|---|
|MOD-01|配置本机生成端、拒绝未授权地址|28ca712，[配置用例](verification.md)|
|MOD-02|共享生成预算，输出前最多切一次|28ca712、ad00cf7，[故障注入](verification.md)|
|MOD-03|按追踪号定位实际端点角色，备用不写缓存|28ca712、ad00cf7，[恢复验证](verification.md)|

## 3. 功能使用说明

用户登录后使用原问答页。若正文输出后中断，查看会话再重试。部署者在隔离环境运行 `node verification/v1.4/routing.mjs`，检查首段前 504 的模型尝试与下一次恢复结果。没有新增界面，以下是合成场景的脱敏字段示意，实测以验证记录为准。

```text
role=primary model=qwen3.5:4b reason=initial output=false outcome=http_504
role=backup model=local-backup reason=http_504 output=true outcome=success
```

## 4. 技术变更清单

[详细设计](detailed-design.md) · [OllamaChatModel](../../../src/main/java/com/acme/support/knowledge/generation/OllamaChatModel.java) · [接口字典](../../04-reference.md)。虚拟线程读流，有界队列容量 32，调用线程独占输出和截止判断。端点身份参与缓存指纹，升级后原主缓存可能冷启动。保留 V11，无新迁移。

## 5. 测试与验收结论

JDK 21、Docker 隔离数据库与消息队列。后端 63/63，真实主服务单次链路、模拟主备同题切换、授权及回退通过。首次取消时读线程异常修正及复测见[记录](verification.md)。未验证真实备用生成质量、生产容量及真实客户数据。

## 6. 部署与升级

本机演练前保存原配置和数据库快照。执行 `mvn -o -q package`，准备网关构建与 Docker，按[运行手册](../../05-operations.md)先保持备用关闭。检查健康及有依据问答，隔离脚本以临时端口开启备用。不得对真实客户启用模拟端。

## 7. 回退方案

越权先封闭读取。出现混合输出或缓存串用，关闭 RAG_FALLBACK_ENABLED 后重启，核对未再访问备用、权限重读及主缓存。必要时恢复 v1.3 基线 e07fb7f 和原配置。已演练禁用和主服务恢复，未执行生产版本回滚。

## 8. 已知问题

无跨请求熔断，主端持续故障时每次仍先等主端。监测失败率和耗时，超出学习规模时再评估熔断。启用备用需要合成评测环境及独立演练账号。未经新授权不得扩大服务范围。

## 9. 交付物清单

[本地演练](../../../verification/v1.4/routing.mjs) · [路由单测](../../../src/test/java/com/acme/support/knowledge/generation/ModelRoutingTest.java) · [配置](../../../src/main/resources/application.yml) · [验收矩阵与批次](verification.md)。不归档含临时账号和凭据的运行环境。

## 10. 交付结论

2026-12-22 完成本机学习验收，Chrome 固定故障 6/6 通过。实际人工工时未单独记录。仅适用于本地模拟备用的批准范围，未发布，无真实备用上线结论。
