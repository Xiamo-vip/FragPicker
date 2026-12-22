# AI 复习出题：独立计费与调用围栏

V41 为出题任务增加 `usage_id`、实际模型名和独立用量回执关联。新用途 `REVIEW_GENERATE` 与知识增强、总结、聊天、观点比较分开记录，但共享现有每日次数、费用与超额保护。旧记录不回填或改名，Android 用量页面显示“AI复习出题”。

预算报价版本升级为 `managed-text-v5`，覆盖新增用途；原已开启预算若指纹不匹配，需要用户重新确认计价范围，不能静默接受扩大的调用范围。未配置单价仍显示未知，不当成免费；缺少token用量仍保留未知/预留费用，不凭空算实际成本。

## 调用次序

内部 `ReviewUsageGateway.generate` 只接收服务端任务租约和确认过的报价指纹，不接受任意 prompt、模型、账号或工具。它从任务的不可变来源快照构建固定出题请求，并验证快照账号、片段、视频、协议与版本指纹。

1. 缺少实际模型配置时不预留用量；已保存响应可本地解析，不需要再调用模型。
2. `UsageLedgerService.admitReview` 在新事务中锁当前账号和任务，检查有效租约、未开始状态、当前供应商、报价、当前来源版本、预算次数/费用与超额状态。
3. 在**同一事务**插入 `REVIEW_GENERATE` 用量预留并将任务标记 `STARTED`、关联用量回执和模型名。围栏失败则全部回滚；事务提交后才进行外部 HTTP。
4. 使用既有兼容接口模型（重试次数为0），输出上限不超过4096或供应商配置上限。模型不能修改请求身份、来源或工具。
5. 原始响应在独立事务保存，取消、删除或租约变化后不会复活任务；之后执行严格草稿校验。已保存响应的重复处理只重新解析，不再次付费。
6. 无论校验或响应保存是否成功，都根据实际返回的token用量结算。调用失败或用量缺失记UNKNOWN，不能作为未调用重试；晚到的可信服务端用量可单独结算为 `LATE_REVIEW_USAGE`，不重新调用模型。

结算数据库失败会向调用方报告，不能通过重发模型来修复本地持久化；已有预留继续保守保留，后续 [轮询工作线程](REVIEW_GENERATION_API.md) 已接入超过十分钟无有效租约的异常回执对账。取消不是退款，已发生的请求仍记录实际用量。

## 已验证与边界

真实隔离 MySQL 配合实际 Java OpenAI兼容SDK访问本机固定响应服务，验证 HTTP 到达前预留与STARTED已经提交、独立用途与精确费用、重复/并发请求不二次调用、报价/来源/租约变更与零预算拦截、围栏失败回滚、调用失败未知结果、缺失token和晚到用量，以及调用中取消不隐藏费用或保存结果。

```powershell
$env:MAVEN_ARGS='-o -Dtest=ReviewGenerationMeterIntegrationTest,UsageIntegrationTest,ReviewGenerationQueueIntegrationTest,DatabaseMigrationTest'
& ./Server/scripts/Test-MySql.ps1
```

这不是实际云端供应商或出题质量评测。默认关闭的能力开关、公开提交/查询/取消接口、轮询工作线程及中断收据对账已接通，见 [出题任务 API](REVIEW_GENERATION_API.md)。[多题型审核保存 API](REVIEW_TYPED_CARDS.md) 已接通，[Android 费用确认/草稿审核页面](REVIEW_GENERATION_ANDROID.md) 已接通。不会因开启普通聊天就自动出题；任务需要显式来源与报价确认，工作线程必须经由此网关调用。
