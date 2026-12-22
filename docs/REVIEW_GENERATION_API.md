# AI 复习出题任务 API 与后台执行

## 开启方式

默认 `REVIEW_GENERATION_ENABLED=false`，不创建轮询线程、不接受新的公开出题任务。只在运营者显式开启且现有聊天模型配置有效时启用：

```dotenv
REVIEW_GENERATION_ENABLED=true
REVIEW_GENERATION_POLL_DELAY=10s
```

沿用已有 `AI_CHAT_*` 模型与统一预算，不自动开启其他云端能力。轮询周期限定 1 秒到 1 小时；任务租约十分钟，媒体任务并发配置不受影响。单个调度器每轮最多处理一条任务；多实例通过 owner 行锁、任务租约、调用栅栏避免同一任务重复付费。

## 接口

所有接口需要登录身份，响应 `Cache-Control: no-store`。不接受客户端指定业务所属用户。

| 方法与路径（前缀 `/api/v1/reviews/drafts`） | 用途 |
|---|---|
| GET `/capabilities` | enabled、协议版本、需要确认及审核标记 |
| POST `/preview` | 现有接口，读取当前本人来源与报价指纹 |
| POST `/jobs` | 确认提交，202；请求头 `Idempotency-Key: UUID` |
| GET `/jobs?after=0&limit=20` | 本人任务，ID 升序游标；limit 1～50 |
| GET `/jobs/{id}` | 状态与来源仍然有效的成功草稿 |
| POST `/jobs/{id}/cancel` | 按 expectedRevision 确认取消 |

提交正文：

```json
{
  "segmentId": 123,
  "inputFingerprint": "预览返回的64位小写十六进制指纹",
  "pricingFingerprint": "预览中budget.currentQuote.fingerprint",
  "confirmed": true
}
```

ID 和 revision 只接受整数，不把小数、字符串静默转为整数；confirmed 只接受 JSON 布尔值。取消正文为 `{"expectedRevision":1}`。旧 revision 返回 409，外账号对象返回 404。重复取消幂等，成功任务不可取消。

相同 UUID 和相同提交内容返回原任务，不重排队；即使能力关闭也可重取已有任务。相同 UUID 改参数返回 409。关闭能力时，新 UUID 返回 `REVIEW_GENERATION_DISABLED`。HTTP 提交不直接调用模型。

## 任务和结果

公开 Job 只包含任务/片段/视频 ID、输入与报价指纹、版本、状态、revision、到期时间、错误代码、本人用量收据 ID、模型名及时间。`chargesMayHaveOccurred` 是保守提示，不代表供应商真实账单。不返回 owner、leaseToken、inputJson 或原始 responseText。

详情 `evidenceStatus`：

- `NOT_CHECKED`：任务未成功，无可发布草稿。
- `CURRENT`：成功响应再次按当前来源和协议验证；drafts 仍标记 reviewRequired，语义支持 NOT_ASSESSED。
- `STALE`：当前原文、OCR、片段范围或协议版本已变化，隐藏旧草稿。
- `INVALID_RESPONSE`：存储响应未通过严格协议解析，隐藏草稿。

页面读取和轮询不再次调用模型，不自动创建学习卡片。来源删除后任务随来源清理，后续访问返回 404。修改预算会唤醒本人 BUDGET_WAIT 任务，但仍重新检查限额、来源与报价。

## 中断与用量

轮询先对最多十条超过十分钟且不再有有效 RUNNING 租约的 STARTED 出题收据标记 UNKNOWN，覆盖来源删除级联清理任务后的孤立收据。保留保守费用占用，不伪造 token 或退款。有效租约不受影响；后续可信实际 token 可按既有晚到结算规则更新。UNKNOWN 任务不自动重新请求模型。

## 验证与待办

`ReviewGenerationApiIntegrationTest` 使用真实登录 HTTP、隔离 MySQL 和实际 SDK → 本机模型协议夹具验证提交、幂等、隔离、分页、取消、执行、草稿失效、预算唤醒及孤立收据对账；`ReviewGenerationSettingsTest` 验证周期边界。Windows 启动配置检查覆盖显式开启、默认关闭和依赖关系；检查脚本恢复原先不存在的环境变量时使用删除语义，避免留下空字符串覆盖 Spring 默认值。

这不是外部模型语义质量或真实云账单验收。[六题型审核保存 API 与持久化](REVIEW_TYPED_CARDS.md) 已接通；[Android 来源与费用确认、任务跟踪、草稿编辑审核](REVIEW_GENERATION_ANDROID.md) 已接通；复述反馈仍待完成。没有新增静默历史批处理或付费重试。
