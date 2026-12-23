# 已确认报告绑定的单次 AI 解读入口（V53）

## 为什么增加服务端绑定

普通对话仍可用 `getPeriodicReport(structured:true)`，见 [结构化报告解读](REPORT_INTERPRETATION.md)。报告页面的明确入口不能仅依赖模型主动选对报告或工具，因此本模块把用户确认的报告、版本、当前依据及报价绑定到持久聊天请求中。

这是 Android 专用入口的后端协议；本模块未新增 Android 按钮，不把后端接口测试称作已完成设备验收。

## 1. 只读预览

`GET /api/v1/reports/{id}/interpretation-preview`

使用当前登录身份，成功响应 `Cache-Control: no-store`。返回：

- `version=REPORT_INTERPRETATION_V1`、当前报告的有界聚合及依据状态；无原文、笔记、视频排名、租约或内部来源指纹。
- `inputFingerprint`：本人报告、版本及当前依据的确认指纹。非CURRENT时为null，不拿旧数字代替。
- `budget`：复用既有模型、价格、币种、单次预留、今日用量和预算上限。未知价格不称免费。
- `confirmationRequired=true`、`modelCallsUpperBound=1`、模型／依据可用状态与原因。

费用字段应沿用客户端的精确小数读取方式（`requestExact`），不经浮点换算。预览不创建聊天、报告、任务或学习事件，不调用模型。可用状态不等于已预留预算；额度、价格、来源和账号仍会在真正准入时检查。

## 2. 明确确认后发送

客户端在用户确认后使用原有接口创建／选择聊天会话，再发送：

`POST /api/v1/chat/sessions/{sessionId}/messages`

请求头沿用 `Idempotency-Key` UUID。正文增加可选 `report` 字段；普通旧客户端只传 `message` 不受影响。

```json
{
  "message": "请解读我选定的这份成长报告",
  "report": {
    "reportId": 9,
    "expectedRevision": 3,
    "inputFingerprint": "复制预览返回的64位指纹",
    "pricingFingerprint": "复制budget.currentQuote.fingerprint",
    "confirmed": true
  }
}
```

这是结构说明，不使用示例ID／说明文字代替真实预览。嵌套确认对象恰好五个字段；ID、版本须为正整数，指纹须为64位小写十六进制，确认须为真实布尔值。拒绝额外字段、重复字段、字符串／浮点ID、字符串布尔、缺失及无效值，不接受用户ID。

聊天票据、解读模式标记和报告绑定在同一事务中提交。未确认、错误报告、错版本／依据／报价、跨账号或上下文写入失败均回滚，不留下已接受的票据，也不调用模型。

## 3. 服务端强制结构化，而非提示词约定

V53 为 `chat_turns` 增加默认false的 `report_interpretation`，并增加 `report_chat_contexts` 保存不可变的报告身份、版本、周期锚点、依据／输入／报价指纹、请求语义哈希与协议版本。

开始执行时，服务端核对持久标记和绑定记录，重新授权读取当前报告，再直接填入结构化上下文：

- 不需要模型先选择工具，第一轮即启用受约束协议。
- 不提供其他工具；模型返回工具调用也不能增加第二轮。
- 不把原会话中的旧问题、答案或其他资料发给模型；仅使用当前问题、服务端报告数据和协议，已有历史明确计为被排除的上下文。
- 原始JSON和自由文字不能通过增量输出绕过校验，等待时仍有心跳；成功后沿用 `done` 返回并持久保存服务器生成的Markdown。
- 服务端最多启动一次SDK模型调用。无效输出、来源变化、预算不足、断开或未知结果都不自动重发付费调用。

报告绑定缺失、模式标记被降级、绑定版本损坏或报告已消失时明确失败，不回退普通自由聊天。报告ID保持逻辑关联而不对报告表做删除级联：删除报告必须留下“这是报告解读”的约束，不能因级联删掉绑定而绕过；账号／聊天删除仍通过聊天外键清理绑定。

## 4. 真正调用前再次检查费用与来源

复用生产 `StreamingUsageGateway` 和 `UsageLedgerService`，purpose仍为 `CHAT`，不新增另一条未计量网络路径。

在每账号锁与实际准入事务内重新检查票据、持久模式、上下文、报告当前依据、确认的报价、预算和调用次数。即便用户没有启用个人费用上限，显式确认的报价仍须匹配。价格或来源在确认后改变时不自动改写确认，不计一次“免费重试”。

已返回的实际token用量继续记录；解析失败不意味着未发生调用或没有费用。本机协议夹具没有真实云费用，不能作为真实价格或模型质量证明。

## 5. 幂等与恢复

- 同一会话、同一UUID、原问题及原确认语义重放只读取原票据，不重新调用模型。
- 不允许去掉 `report` 将原请求降级，也不允许给普通聊天的旧UUID补上报告绑定。
- 不允许换报告、版本、依据或报价后沿用旧UUID。需要重新分析时先刷新预览、重新确认并使用新UUID。
- 已完成回答是当时的历史解读；报告后来重建不改变旧回执。查看当前统计仍须重新读取报告。
- 待处理／断开的重放沿用原聊天的pending/failed/历史读取机制，不冒充已恢复模型执行。

## 验证

```powershell
$env:MAVEN_ARGS='-o -Dtest=ReportChatIntegrationTest,ReportInterpretationTest,ReportInterpretationIntegrationTest,PeriodicReportToolTest,PeriodicReportToolIntegrationTest,ChatTurnStoreIntegrationTest,ChatMessageSseIntegrationTest,ChatTurnEngineTest,DatabaseMigrationTest'
& ./Server/scripts/Test-MySql.ps1
```

门禁使用真实MySQL、真实HTTP/SSE、生产聊天引擎／存储／用量准入和真实LangChain4j SDK连接显式本机供应商，验证只读预览、严格确认、原子回滚、归属、幂等、不降级、单轮用量、无工具逃逸、旧上下文排除、首次增量保护、源／价二次检查、预算阻断及删除清理。模拟输出不证明真实DeepSeek选择质量、真实费用、Android界面、OSS播放或用户学习效果；这些仍须各自验收。
