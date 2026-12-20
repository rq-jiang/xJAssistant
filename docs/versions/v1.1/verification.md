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
