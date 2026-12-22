# 复习出题：单任务执行器

本模块实现 `ReviewGenerationExecutor.runOnce()`，供后续异步调度层调用。默认关闭的定时轮询和公开提交/查询/取消接口由 [出题任务 API](REVIEW_GENERATION_API.md) 接入；仍不自动保存学习卡片。

## 状态与事务

1. 队列事务领取本人已确认来源与报价的任务，租期十分钟，覆盖聊天模型最长五分钟超时及本地处理。
2. 事务外调用既有计费网关；用量预留和 STARTED 防重复栅栏先提交，随后才发送模型请求。
3. 原始响应独立保存；严格解析题型、逐字引用、来源下标，完成时再次核对当前来源指纹并重新解析。
4. 只有校验通过的草稿任务进入 SUCCEEDED。SUCCEEDED 代表草稿协议及来源一致，不代表答案语义已被证实；仍需用户核对后保存。
5. 调用次数/费用预算不足进入 BUDGET_WAIT，按计费层给出的 UTC 到期时间重新检查；不会消费模型调用或自动跳过预算。修改预算会唤醒本人等待任务，唤醒仍需重新校验。
6. 已开始但结果未知进入 UNKNOWN，不自动重发。原始响应非法或本地发布失败进入 FAILED，保留检查点但不自动再次付费调用。
7. 已保存响应的过期租约只做本地解析，不受后来报价变化阻止，不创建第二张用量收据。来源变化仍阻止发布。
8. 取消、账号停用、来源删除、租约丢失均优先，不由迟到响应恢复任务。已实际发生的调用照常结算。

## 验证

```powershell
$env:MAVEN_ARGS='-o -Dtest=ReviewGenerationMeterIntegrationTest,ReviewGenerationQueueIntegrationTest'
& ./Server/scripts/Test-MySql.ps1
```

测试使用真实隔离 MySQL 和 LangChain4j SDK → 本机 HTTP 模型协议夹具，包括非空有依据草稿、无依据空草稿、非法 JSON、预算等待、请求中来源修改/取消、未知结果不重发、价格变更后本地恢复及旧租约拒绝发布。不是外部模型质量或云账单验证。

## 下一核心模块

轮询、任务 API 及中断对账已接通；六题型持久化和逐题审核保存 API 已接通，见 [六题型卡片](REVIEW_TYPED_CARDS.md)；[Android 出题确认与草稿审核页面](REVIEW_GENERATION_ANDROID.md) 已接通；真实外部模型质量、内联关键帧预览及学习效果仍需独立验收。
