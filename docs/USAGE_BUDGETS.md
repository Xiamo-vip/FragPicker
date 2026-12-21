# 模型用量与预算：知识增强调用

## 当前覆盖与统计口径

当前生产知识增强工作器（摘要、标题、要点及同次可选概念提取）接入`UsageGateway`。`/api/v1/usage`明确返回`coveredPurposes=["ENRICHMENT"]`、`newRequestsOnly=true`。聊天、日总结、听悟、视觉服务与本地向量的计量，以及Android用量页面和统一全应用预算，仍待后续模块接入；本模块不把这些调用描述为已统计/限额。

V32只增加`model_usage`和`model_budgets`，不创建历史费用、不调用模型、不清除原数据。原有增强默认继续工作，预算默认关闭；开启预算不启用任何原先关闭的供应商或新增付费功能。生产Bean强制接入计量网关，独立构造器保留给已有功能测试。

每次准入记录本人、来源ID、请求UUID、模型、北京时间准入日期、输入UTF-8字节数、输入/输出上限、费率快照、预留金额。只保存数量与状态，不保存提示词、转写、模型答案、供应商地址或密钥。实际返回的`TokenUsage`用于记录输入/输出token；SDK调用墙钟毫秒来自单调时钟，不等于用户观看时长，也不是CPU总时长、峰值内存或模型服务器执行时间。

| 状态 | 含义 |
|---|---|
| STARTED | 调用已获准，可能已发出；结果/用量尚未落账，可能是仍在调用，也可能是进程中断 |
| REPORTED | 已收到完整有效的供应商token计数；费用仍是配置费率估算 |
| UNKNOWN | 调用失败、超时或响应缺失/不一致的token计数；不按零费用处理 |
| OVERRUN | 供应商返回的计数超过声明的预留上限；保存真实报告计数并暂停后续受管调用，等待显式核对 |

`admittedCalls`是获准次数，不冒充供应商已计费请求数。STARTED/UNKNOWN保留完整预留金额，不自动超时退款；缺少价格时金额为null，`unpricedCalls`显示未定价数量。`knownEstimatedCost`仅为已有价格和完整计数部分，`heldReserve`是保守占用，二者都不是供应商账单。零费率必须显式配置；未配置不是免费。不同币种分组返回，不自动换汇。

来源删除后清除来源关联但保留匿名数量/计价记录，避免通过删视频绕过当日预算；删除账号级联清除本人账本和预算，晚响应不重建记录。

## 配置价格与预留

在服务器进程或`Server/.env`中配置：

```dotenv
AI_USAGE_CURRENCY=CNY
AI_USAGE_PRICING_MODEL=
AI_USAGE_INPUT_PER_MILLION=
AI_USAGE_OUTPUT_PER_MILLION=
AI_USAGE_INPUT_TOKEN_CEILING=131072
```

两项费率单位为指定币种/百万token，必须同时提供、非负且最多8位小数。`PRICING_MODEL`必须与当前`AI_CHAT_MODEL`完全相同，否则报价为未定价；此处不填任何猜测的实时供应商价格。模型、供应商配置、费率、币种与上限组成计价指纹，修改后已开启的预算需要用户核对新指纹，不能静默沿用旧授权。已经准入的记录始终使用自身费率快照，不追溯改价。

金额预算按声明输入上限和当前`AI_CHAT_MAX_OUTPUT_TOKENS`预留最大估算额，除以百万后向上保留8位小数。输入上限应结合实际供应商约束配置；启用金额预算时还有UTF-8字节量加1024控制信息余量的保守输入检查。这不是精确tokenizer。实际发出的请求显式限制输出token，SDK自动重试保持关闭。

这是**受管请求的保守估算准入控制**，不是对供应商账单的承诺：缓存、推理、额外计费或供应商超出声明上限可能与配置不同。无完整计数就保留预留；超出上限则记录OVERRUN并停止后续调用。用户核对后可用最新预算版本和`acknowledgeOverrun=true`明确恢复，不能因读取页面而恢复。

## API

所有端点使用当前登录用户，不接受模型指定用户ID；响应`Cache-Control: no-store`。

| 方法/路径 | 行为 |
|---|---|
| GET /api/v1/usage | 默认最近7个北京时间准入日期；fromDate/toDate含起止日，最多366日；按日期/币种分组 |
| GET /api/v1/usage/records | 同日期范围，after为记录ID，limit默认20、最大50；按ID升序分页 |
| GET /api/v1/usage/records/{id} | 本人单次记录，跨账号404 |
| GET /api/v1/usage/budget | 本人预算、revision、当前报价/指纹与今日受管准入占用；读取不创建预算 |
| PUT /api/v1/usage/budget | expectedRevision、enabled、dailyCallLimit、可空dailyCostLimit、pricingFingerprint、acknowledgeOverrun |

次数限额允许0，表示暂停所有新增受管调用。金额限额缺少有效价格时拒绝启用；当日有未定价记录或不同币种时也拒绝金额限额，避免把未知支出当零。次数和金额检查在本人行锁下与预留记录原子提交，并发请求不会同时越过剩余额度。金额占用包括已估金额及未确认预留。日期归属是**准入时北京时间日期**，不是供应商结算日期；次日重置准入额度，不删除昨日未知记录。

示例只开启次数限制，不猜测价格。更改预算会唤醒本人的预算等待任务，因此确认后才提交：

```powershell
$base='http://localhost:18080'
$token=Read-Host '输入当前账号登录令牌'
$headers=@{Authorization="Bearer $token"}
$budget=Invoke-RestMethod "$base/api/v1/usage/budget" -Headers $headers
$budget # 核对coveredPurposes、当前模型/报价与今日占用
if((Read-Host '输入 YES 确认每日最多20次受管知识增强，并恢复符合条件的等待任务') -ceq 'YES') {
    $body=@{expectedRevision=$budget.policy.revision;enabled=$true;dailyCallLimit=20;dailyCostLimit=$null;pricingFingerprint=$budget.currentQuote.fingerprint;acknowledgeOverrun=$false}|ConvertTo-Json
    Invoke-RestMethod -Method Put "$base/api/v1/usage/budget" -Headers $headers -ContentType 'application/json' -Body $body
}
```

过期revision返回409，客户端应刷新并重新确认。已有知识读取、搜索和旧索引不依赖剩余预算。知识增强预算不足时保留原文与任务，等待下一日或显式更新预算，不消耗增强失败重试次数；预算更新只唤醒当前用户。调用前还核对任务租约，过期任务不发出模型请求。模型响应后的计量写入失败保留STARTED占用，不为补账重新调用模型，也不丢弃已收到的有效知识响应。

## 验证与回退

```powershell
$env:MAVEN_ARGS='-o -Dtest=UsageIntegrationTest,UsageUnpricedIntegrationTest,UsagePropertiesTest,EnrichmentConfigurationTest,EnrichmentIntegrationTest,KnowledgeEnricherTest,DatabaseMigrationTest'
& ./Server/scripts/Test-MySql.ps1
```

使用隔离MySQL和本地OpenAI兼容HTTP夹具验证实际SDK请求、供应商计数映射、并发准入、超限前零HTTP请求、未知费用占用、SDK不重试、无事务内I/O、过期租约、模型异常、写入失败、跨账号隔离、删除、时间边界及迁移。模拟供应商响应不代表真实云供应商账单、价格或计费规则已验收；完整云端联调仍在最终计划内。

应用版本回退应先停止新的增强调用，并保留V32及所有未确认预留记录；不要删表清零或自动释放STARTED/UNKNOWN来恢复额度。旧应用不执行新预算，回退不等于预算继续生效。源码副本回滚和实际测试输出见本模块VERIFICATION.txt。
