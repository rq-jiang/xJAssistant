# v1.1 开工前核对记录

2026-12-21 在本机核对[需求](requirements.md)和[概要设计](design.md)。核验点 `eb802ec` 在 main 历史中，至 `6db690d` 只有台账变化。从业务基线 `4ec3a78` 至该提交的差异均在 docs 下。以下结果只覆盖已有测试与本机条件，尚未执行 01-A～04-D。

## 已有测试复跑

在仓库根目录执行，前两条命令均显式选择 JDK 21.0.10。默认 Maven 3.10.0 使用 Java 27。

| 命令 | 结果 |
|---|---|
| `env JAVA_HOME=$(/usr/libexec/java_home -v 21) mvn -o test` | 解析 5 项、问答 18 项，全部通过，无跳过 |
| `env JAVA_HOME=$(/usr/libexec/java_home -v 21) mvn -o -f gateway/pom.xml test` | 构建成功，未见测试计数，不能据此判断网关转发或鉴权 |
| `(cd frontend && npm test)` | Node 24.14.0，Chrome 退出与 401 用例 1 项通过。该测试拦截 API，未连接真实网关 |

`docker info`、`docker compose version` 和 `docker image ls` 确认 Docker 29.3.1、Compose 5.1.1 和本地镜像 pgvector/pgvector:1.0.0-pg17-trixie、rabbitmq:4.1-management。`ollama list` 可见 qwen3.5:4b 和 bge-m3:latest。尚未创建容器、执行 V1～V9 迁移或测量模型推理。

## REL-01 启动前检查建议

1. [前端默认代理](../../../frontend/vite.config.js)固定指向 localhost:8081。测试入口应在内存中覆盖 Vite 的 /api 目标，核对解析后的地址与本轮网关一致。网关的 CHAT_API_URL 也必须指向本轮应用。任何一段不匹配都在注册前退出。避免沿用现有浏览器测试的全量 API 拦截。
2. 前端现有测试命令使用 Node 自动发现。放在 test 目录的集成入口应显式选择后才启动服务，普通 npm test 不启动容器。网关与应用共用本次 JWT_SECRET 和 JWT_ISSUER。显式设置数据库与队列凭据，传入绝对路径 app.knowledge.storage.local-root，避免默认写入 ./data/knowledge-objects。
3. [会话服务](../../../src/main/java/com/acme/support/application/ChatService.java)对问候语直接回复。01-A 应先发布合成制度，再用新会话问制度细节，检查代理确实收到生成请求、引用非空。分别核对两次保存、页面增量、结束事件与刷新结果，防止问候分支或缓存命中造成误判。
