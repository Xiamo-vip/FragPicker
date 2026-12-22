# 费曼复述：默认关闭的后台执行与任务 API

已串联[来源预览/协议](FEYNMAN_RECALL.md)、[持久队列](FEYNMAN_QUEUE.md)和[原子费用网关](FEYNMAN_METERING.md)。[Android 文字复述页面](FEYNMAN_ANDROID.md)已接通；主动语音采集与真实外部模型质量验证仍未完成；本模块不是整个参赛计划的完成声明。

## 开关与默认行为

```dotenv
FEYNMAN_GENERATION_ENABLED=false
FEYNMAN_GENERATION_POLL_DELAY=10s
```

默认不注册费曼 worker，新任务提交返回 FEYNMAN_GENERATION_DISABLED；`POST /preview` 仍可只读预览。开启必须由部署者显式设 true，且既有 AI_CHAT_ENABLED=true、密钥/模型等配置有效。开启原有出题或预算开关不会启用费曼功能。轮询间隔为1秒～1小时，默认10秒；配置不合法时启动失败。

Windows 启动器识别这两个环境变量，拒绝非 true/false 开关及“开启费曼但关闭聊天”的组合，并恢复调用前环境；`-Check` 不连接数据库或云服务。测试脚本默认强制关闭该功能，专用集成测试才以本地模型夹具显式开启。

## API

统一 `/api/v1/reviews/feynman`，使用登录账号，不接受模型或客户端指定用户 ID。成功响应 `Cache-Control: no-store`。

| 方法/路径 | 行为 |
|---|---|
| GET /capabilities | 是否启用、协议版本、来源范围和确认/核对要求 |
| POST /preview | segmentId + learnerText；返回当前证据、输入指纹、本人预算/报价和功能可用状态，不调用模型、不创建任务 |
| POST /jobs | 显式确认本次复述、来源与报价；Idempotency-Key 必须为 UUID；202 返回任务回执，不在请求线程调用模型 |
| GET /jobs?after=0&limit=20 | 本人任务按ID升序分页，limit 1～50，不返回完整复述、快照或模型文本 |
| GET /jobs/{id} | 本人任务详情、原样复述与经过当前证据校验的结构化反馈 |
| POST /jobs/{id}/cancel | expectedRevision 为当前整数版本；已成功任务拒绝取消，取消回执可重放 |

提交体示例（ID、指纹必须取本次预览的实际返回值）：

```json
{
  "segmentId": 123,
  "learnerText": "我的理解是，根据回忆表现安排下一次复习。",
  "inputFingerprint": "预览返回的64位小写十六进制值",
  "pricingFingerprint": "预览budget.currentQuote返回的指纹",
  "confirmed": true
}
```

`learnerText` 保留原样，1～4000 Unicode码点，不能替换为数字/布尔/对象。ID/版本必须为 JSON 整数，确认必须是真布尔值，指纹必须是文本。修改原话的空格、来源/片段版本或报价后，必须重新预览确认。同一 UUID 的精确重放只返回原回执，不创建重复任务；关闭功能后仍可重放已有回执、查询和取消，新 UUID 被阻断。

预览 `generationAvailable` 只有功能及供应商均启用时为 true，未启用原因是 FEYNMAN_GENERATION_DISABLED 或 FEYNMAN_PROVIDER_DISABLED；这不承诺预算足够或模型语义正确。预算不足可以接收待处理任务，执行时进入 BUDGET_WAIT，不产生调用/用量。报价覆盖目的已在上一模块扩展，旧的已开启预算仍须明确核对新指纹。

## 详情隐私与可信反馈

公开 Job 只含来源ID、指纹、版本、状态、时间、错误码、用量回执ID及配置模型；不公开用户ID、请求快照、原始模型回复或租约 token。`chargesMayHaveOccurred` 表示可能已经调用，不表示已计费金额；取消/未知结果不能据此当成免费。

完整 `learnerText` 只在本人明确读取详情时返回，方便重进页面查看原话；列表、提交回执和预览不回传它。详情 DTO 的 toString 隐藏原话和证据。停用/删除账号读取被拒绝，跨账号任务404；删除原片段级联删除任务。

仅 SUCCEEDED 且当前来源指纹仍一致、反馈通过严格结构/逐字锚点校验时返回 `evidenceStatus=CURRENT` 与 feedback。来源后来变化为 STALE、响应损坏为 INVALID_RESPONSE、快照损坏为 INVALID_SNAPSHOT，均隐藏反馈；坏快照也不返回原话。尚未成功为 NOT_CHECKED。上述读取不重新调用模型；坏缓存/预期过期不污染只读聚合事务。

CURRENT 不是“语义已被证明正确”。反馈继续保留 `LITERAL_QUOTES_ONLY`、`reviewRequired=true`、`scheduleChanged=false`；空结果为 INSUFFICIENT_FOR_FEEDBACK，不计算真实掌握度，不写评分或学习完成事件。

## 后台执行与恢复

启用后，每次调度先对最多十条孤立用量做保守核对，再处理一个任务。模型请求在队列事务之外，费用预留与 STARTED 栅栏仍先提交。未知请求不自动重发；预算更新只唤醒本人未调用任务。队列首次抢占发现来源过期可直接终止任务，后续轮询继续处理其他候选。

有有效响应检查点时，即使结算临时失败，也只重做本地来源/格式验证，不再请求模型；可返回有效反馈，同时账本保持 STARTED/UNKNOWN 的保守占用，等待补账。若本地完成事务仍失败，保留租约让后续调度从检查点恢复。无响应检查点且已 STARTED 的失败转 UNKNOWN。取消、账号停用和删除不被旧执行器复活。

## 验证

```powershell
$env:MAVEN_ARGS='-o -Dtest=FeynmanApiIntegrationTest,FeynmanGenerationSettingsTest,FeynmanMeterIntegrationTest,FeynmanPreviewIntegrationTest,FeynmanGenerationQueueIntegrationTest,ReviewGenerationApiIntegrationTest,DefaultServiceConfigurationTest'
& ./Server/scripts/Test-MySql.ps1
& ./Server/scripts/Test-StartupConfiguration.ps1
```

使用真实 MySQL、认证 HTTP、真实调度注册与实际 SDK→本地 HTTP 模型夹具，覆盖默认关闭、显式开启、完整确认/执行/查询、账号隔离、取消、未知结果、预算等待、损坏/过期来源、检查点和结算异常。模型夹具不代表真实外部模型理解质量或用户学习效果；Android 文字设备流程见客户端验证文档；主动语音仍待完成。无新增数据库迁移，生产仍为 V45。
