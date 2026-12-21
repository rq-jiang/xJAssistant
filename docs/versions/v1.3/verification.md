# v1.3 验收记录

按[定稿门槛](requirements.md#evaluation)与[设计](design.md)区分模拟、真实对照和人工审核。初始状态为未验证。

## 2026-12-21 第一批核验

- `9ad5dd6`、`91c4a64` 增加版本与片段标识、引用投影和界面兼容。JDK 21 执行 `mvn -o -q package` 35 项通过，`cd frontend && npm run build && npm test` 8 个入口通过。隔离 V11 下 `node verification/v1.2/access.mjs` 批次 acl01abf28467b9ae 通过授权与恢复回归。
- `node frontend/test/rel01.mjs 01-A fixed` 首次 rel01d0155fac83b3 因新增 false 标志与旧消息结构不一致失败。`5d31ca6` 只在无效引用时输出标志，重打包复跑 rel01e22a77da9678 通过。以上为默认向量模式，固定模型。
- 用户已核对并确认封存 [24 道保留题](holdout.md)，原件 `e9ce832`，摘要见[封存文件](../../../verification/v1.3/holdout.sha256)。仅在锁定配置后执行正式对照。不得用保留集调参。
