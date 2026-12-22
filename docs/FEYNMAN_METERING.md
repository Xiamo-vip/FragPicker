# 费曼复述：原子费用准入与模型网关

在[持久队列](FEYNMAN_QUEUE.md)之上，增加 `FEYNMAN_FEEDBACK` 用量目的、V45 回执链接、`FeynmanUsageGateway` 和独立响应检查点。[默认关闭的执行器、轮询 worker 和任务 API](FEYNMAN_API.md)已接通。部署升级、修改预算或开启原有出题开关不会启用费曼功能，必须显式配置独立开关并逐任务确认。

## 调用闭环

1. 内部调用者持有本人有效租约，网关核验已确认快照和当前来源，构建无工具、仅当前证据的请求。
2. 用量服务在独立事务中锁用户和任务，再检查租约、未调用状态、供应商、报价、最新证据及共享次数/金额预算。
3. 同一事务写入用量预留并将任务标记 STARTED、绑定 usage_id/模型；任何一步失败全部回滚。提交后才执行 SDK 请求，租约本身不是调用许可。
4. 响应在独立事务保存为 RESPONSE_SAVED，再做严格解析。原始文本只在本人任务表保留，不进入通用用量账本；反馈仍需人工核对。
5. 无论解析、取消或响应保存是否成功，都尝试结算实际有效 token 与 SDK 墙钟耗时；使用准入时费率快照，不按后来报价重算。
6. 执行器还须通过队列完成校验，重新检查当前来源/取消/租约；网关返回值不是可以直接公开的当前有效反馈。

## 预算版本与开关

六类目的共享本人行锁下的次数/金额限额；Android 用量页显示「费曼复述反馈」。预算开启不等于费曼功能开启，预算关闭沿用原有“记录但不限额”的语义。公共任务入口由独立的默认关闭开关控制。

报价指纹升级为 `managed-text-v6`。已开启但仍持旧指纹的预算必须刷新、明确核对新指纹，才能继续新增受管付费请求；不自动替用户确认。旧账本/费率快照不改写。预算更新会唤醒本人未调用的 BUDGET_WAIT 任务，只有显式开启费曼 worker 后，才会在后续调度处理待办；不在预算请求线程调用模型。

输出上限取4096与配置的较小值。金额预算沿用 UTF-8 字节保守输入检查，非精确 tokenizer；未定价、币种变化、次数/金额不足与超额待核对均在网络前阻断。

## 不确定结果与恢复

- HTTP 失败、缺失或不一致的 token 记 UNKNOWN，保留预留，不按免费处理。SDK 自动重试关闭。
- STARTED 不再准入；本地响应保存失败也不重发。RESPONSE_SAVED 重放仅做本地解析/来源验证，不调用模型、不新增用量，不要求原报价仍有效。坏 JSON 仍只计一次，不生成假反馈。
- 结算失败保留 STARTED 占用，补账不重生成。`reconcileInterrupted()` 每次最多处理十条超过十分钟且无有效运行租约的本目的 STARTED 回执，转 UNKNOWN 并保留预留；不碰其他目的、不发模型请求，由显式开启的 worker 每次执行前调用。
- 本目的迟到完整计数可由 finishFeynman 将 UNKNOWN 改为 REPORTED/OVERRUN，标记 LATE_FEYNMAN_USAGE；其他目的结算入口不能修改它。超出上限按实际计数记录 OVERRUN，并暂停受管新调用，等待显式核对。
- 取消/停用后响应不复活任务，但已发生调用仍结算。删除片段/视频清理私密快照，保留匿名数量账本，避免删资料绕过预算；删除账号清理本人账本，迟到响应不重建记录。

同一未接管的 STARTED 租约刚过期时，已返回响应仍可在用户锁下保存；若任务已恢复为 UNKNOWN、取消或 token 已替换，保存拒绝。它仅保存已返回结果，不再执行网络调用。

## 迁移与验证

V45 仅增加可空 usage_id/model 与回执外键/唯一键。V44 已排队复述快照/状态/版本保留，新列为 null；不补造旧模型用量，不修改已执行的迁移。

```powershell
$env:MAVEN_ARGS='-o -Dtest=FeynmanMeterIntegrationTest,FeynmanGenerationQueueIntegrationTest,FeynmanFeedbackTest,ReviewGenerationMeterIntegrationTest,UsageIntegrationTest,DatabaseMigrationTest'
& ./Server/scripts/Test-MySql.ps1
```

真实 MySQL、实际 OpenAI 兼容 SDK 与本地 HTTP 模型夹具验证提交后预留/STARTED 可见性、并发限额、调用前证据竞争、事务回滚、取消/删除、检查点/结算失败、未知结果、孤立回执和费率快照。这不是外部模型语义质量、供应商账单或用户学习效果证明。

执行配置、worker 和公共 API/当前来源投影已接通；Android 文字与发送/费用确认已接通；仍待主动语音、真实原视频与模型质量评测，详见[客户端说明](FEYNMAN_ANDROID.md)。
