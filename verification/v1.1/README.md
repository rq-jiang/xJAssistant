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
