# 费曼复述内部持久任务队列

在[证据预览/反馈协议](FEYNMAN_RECALL.md)之上增加 V44 `feynman_generation_jobs` 和 `FeynmanGenerationQueue`。这是可由后续执行器调用的内部业务模块，**尚无公共提交 API、自动 worker 或模型调用**。预览仍返回 `generationAvailable=false`；现有出题开关不启动本队列。

## 已实现的业务行为

- `enqueue` 要求有效 UUID、本人片段、原样复述文本、当前来源指纹、当前文本模型配置报价指纹和显式 `confirmed=true`。只是冻结确认，不代表已通过付费预算准入。
- 按用户行锁串行执行幂等检查及入队；相同用户/UUID 只创建一行，UUID 大小写归一。重复请求必须匹配片段、指纹、报价和**原样复述文本**，不能复用旧指纹替换文本。
- 完全一致的重试返回原任务回执，即使来源后来变化也不产生新任务；执行前另行校验来源。每个账号最多三个 PENDING/RUNNING/BUDGET_WAIT 任务，并发不同 UUID 也不能突破。
- 快照包含原样复述、片段版本/范围、完整来源哈希及有限摘录、协议及选取版本。读取快照使用严格 JSON 解码并重算指纹，账号/片段/协议不符、未知字段或内容篡改会阻断执行。
- `claim` 使用数据库 UTC 时间，锁用户再锁任务，发放十分钟租约；过期且尚未调用模型的任务可用新 token 接管，旧 token 无权完成或改变状态。
- 未调用模型且遇到认可的预算原因可进入 BUDGET_WAIT，并要求未来的重试时间；到期后重新检查来源/配置。此处只实现状态转移，尚未接入费用准入、自动唤醒或真正预算阻断。
- 已标记 STARTED 的过期任务转 UNKNOWN；`failed` 也不会把 STARTED 改回可调用状态。不确定结果不自动重发。
- RESPONSE_SAVED 可在租约失效后交给新执行器，只做本地验证，不要求原报价仍生效，不重新生成。完成时重新检查当前来源，并通过 `FeynmanFeedback` 严格解析；坏响应、取消、过期租约或来源变更不能发布为成功。
- `SUCCEEDED` 仅表示这次结构化任务处理完毕，空反馈仍是 `INSUFFICIENT_FOR_FEEDBACK`，不表示学习完成、客观掌握或语义反馈已被证明正确。队列不创建卡片、评分、复习日期或模型用量。
- `cancel` 要求当前 revision；取消回执可重复读取，旧执行器不可复活取消任务。已成功任务不能再取消；失败/未知任务仍可由当前 revision 取消，不把可能已发生的费用改写为零。
- 停用账号不能入队；队头停用账号转 CANCELLED 后不持续阻塞后续账号。删除片段、视频或账号通过复合外键级联清理快照和响应；不重建已删除资料。

## 任务状态与边界

```text
PENDING ──claim──> RUNNING ──已保存响应并校验──> SUCCEEDED
                    │
                    ├─尚未开始+预算等待──> BUDGET_WAIT ──到期──> RUNNING
                    ├─已开始但结果不确定──> UNKNOWN
                    ├─来源/协议/响应错误──> FAILED
                    └─用户取消/账号停用──> CANCELLED
```

`call_state` 单独记录 NOT_STARTED / STARTED / RESPONSE_SAVED。当前模块**不提供**将 NOT_STARTED 变为 STARTED 的生产方法，也不保存生产模型响应：这些必须由下一模块在原子用量准入及持久响应检查点中实现，不能把租约当作调用许可。测试里的 STARTED / RESPONSE_SAVED 通过明确标注的 SQL 夹具模拟，不冒充真实模型调用或计费验证。

当前报价来自已有文本模型配置指纹，尚不包含费曼专用目的的预算覆盖承诺。后续将增加独立用量目的、默认关闭配置、原子预算/调用栅栏和响应保存，再开放公共 API。报价配置变化会使未调用的旧任务失效，要求用户重新预览确认；不会重新执行已保存响应来修复计费。

`Row`、确认对象和租约的 `toString` 隐藏复述文本/证据/租约 token。内部 `get` 返回的原始快照不是公共 DTO；后续控制器必须提供归属校验后的专用投影，禁止直接序列化内部 Row。当前没有日志、搜索索引或统计表额外复制复述。

## 数据库与升级

V44 仅创建空任务表，不生成历史复述、不改写旧卡片/评分/用量。复合外键绑定 `(segment_id,user_id,fragment_id)`；唯一键绑定 `(user_id,request_key)`。数据库约束限制合法状态、正版本号、对象快照大小、RUNNING 租约配对及响应检查点的大小/状态一致性。

数据库迁移测试覆盖 V43→V44、二次迁移无变化，以及更早版本的媒体/知识/用量数据在完整升级链后保持原状。生产回退保留 Flyway 历史与备份；删除 V44 文件不等同于数据库降级。独立源码副本回滚不操作当前业务数据库。

## 可复现测试

```powershell
$env:MAVEN_ARGS='-o -Dtest=FeynmanGenerationQueueIntegrationTest,FeynmanFeedbackTest,FeynmanPreviewIntegrationTest,ReviewGenerationQueueIntegrationTest,DatabaseMigrationTest'
& ./Server/scripts/Test-MySql.ps1
```

使用真实隔离 MySQL 验证相同 UUID 并发、不同请求队列上限、并发抢占、取消版本、租约接管、未知结果、不重生成响应、来源/快照变更、预算等待、外键删除与数据库约束。不会连接外部模型，不代表付费集成、实际语义质量或 Android 闭环已完成。

## 尚待接入

1. 默认关闭的费曼配置、用量目的、原子预算准入及 STARTED 栅栏。
2. 响应检查点、实际 SDK 执行、结算及孤立用量恢复。
3. 当前账号任务的公共提交/读取/取消投影及来源过期屏蔽。
4. Android 文字/主动语音复述、费用确认、反馈核对、原片回看和真实模型质量验证。
