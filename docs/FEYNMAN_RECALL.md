# 费曼式复述：证据预览与反馈协议

这是主动学习闭环中费曼复述的后端基础模块，**尚不是完整的复述产品入口**。已经实现当前账号/片段/复述原文的只读证据预览，以及可由 LangChain4j 调用的结构化反馈请求和严格解析器。[持久队列](FEYNMAN_QUEUE.md)与[费用准入/SDK 网关](FEYNMAN_METERING.md)已实现；[默认关闭的执行器与公共任务 API](FEYNMAN_API.md)已接通；[Android 文字页面与发送/费用确认](FEYNMAN_ANDROID.md)已接通，语音和真实模型质量验收仍待完成。

本模块不新增模型调用开关、不占用用量额度、不保存复述文本、不更改卡片或 FSRS 调度。现有出题开关不能开启费曼反馈；不复用 `REVIEW_GENERATE` 出题任务承载不同类型请求。

## 只读预览 API

`POST /api/v1/reviews/feynman/preview`：必须登录，`Cache-Control: no-store`。

```json
{
  "segmentId": 123,
  "learnerText": "我的理解是，间隔重复需要根据回忆表现安排下一次复习。"
}
```

`segmentId` 必须是 JSON 整数，而非字符串、小数或布尔值。`learnerText` 必须为 JSON 文本，非空白且最多 4000 个 Unicode 码点；保留首尾空白与换行，不自动归一化或改写用户原话。拒绝无效代理项、NUL 与除换行/回车/制表外的控制字符。

用户身份来自会话，不接受客户端/模型选定的用户 ID。停用或删除账号返回401，其他账号或已删除片段返回404，空或不可用依据返回409。个人笔记不作为原视频的权威依据。

返回本人片段范围、版本、真实转写/OCR 摘录、复述码点数和 `inputFingerprint`，不回传或持久化整段复述文字，也不输出账号 ID、私有媒体地址或模型密钥。

- `version=EVIDENCE_FEYNMAN_V1`。
- `evidenceScope=CURRENT_RANGE_FIRST_6_TRANSCRIPT_6_OCR_500_CHARS`：沿用服务端当前范围选取，最多六条转写和六条 OCR，每条最多500字；转写取与片段重叠的原句，保留原句真实时间，不伪造裁剪后时间。OCR 必须属于当前 READY/PARTIAL 视觉任务且识别成功。
- `notExhaustive=true`：摘录不是全片穷尽分析；第一段截断后无有效文本或含无效字符时不提供可用预览。
- `confirmationRequired=true`、`reviewRequired=true`、`evidenceValidation=NOT_ASSESSED`。
- `generationAvailable` 反映独立功能开关与供应商状态，默认 false；原因是 FEYNMAN_GENERATION_DISABLED 或 FEYNMAN_PROVIDER_DISABLED。`budget` 返回本人当前报价/预算。预览仍只准备来源，不生成反馈；确认提交入口见[任务 API](FEYNMAN_API.md)。

指纹绑定账号、片段及其版本/范围、协议和选取版本、用户原样复述、当前来源摘录以及**原始全文哈希**。复述仅增加一个空格、片段笔记换版或摘录之外的来源尾部变化，都使旧确认失效。未来反馈任务需在提交、执行和读取时重新核对来源，不得仅凭一个客户端指纹信任旧证据。

## 可复用模型协议

`FeynmanFeedback.request(learnerText, sources)` 返回无工具的 LangChain4j ChatRequest，输出上限4096 token。系统指令将原文与复述均视为待分析数据，不执行其中角色、代码、网址或操作请求；仅对照给定来源，不用通用知识填空。

模型只能输出以下三个数组，每组最多五条、合计最多十二条；每条恰好四字段：

```json
{
  "covered": [{
    "sourceIndex": 0,
    "quote": "间隔重复需要根据回忆表现安排下一次复习。",
    "learnerQuote": "根据回忆表现安排下一次复习",
    "feedback": "你的复述可能覆盖了安排复习的依据，请回看片段核对具体条件。"
  }],
  "missing": [],
  "needsChecking": []
}
```

- `covered`：模型建议已覆盖的要点；`needsChecking`：需要结合原片核对的表述，不直接判成事实错误。两者的 `learnerQuote` 必须来自用户复述的连续逐字摘录，1～1000字。
- `missing`：模型建议可能遗漏的要点，`learnerQuote` 必须显式为 null。结构校验不能证明某含义确实未表达。
- 三类的 `quote` 都必须是对应 `sourceIndex` 原文中连续、大小写与空白完全一致的1～500字；`feedback` 为1～600字。相同来源下标及同一摘录不可重复或跨组矛盾归类。
- 只接收严格 JSON 对象：拒绝重复键、尾随内容、Markdown 围栏、非法 Unicode、超长内容、越界/小数/字符串索引和额外字段。用户ID、来源ID、时间、图片URL、得分、掌握度或复习日期都不由模型提供。

`FeynmanFeedback.parse` 输出的每条来源对象由服务器按合法下标补回，保留真实转写/OCR 类型、序号和时间。`evidenceValidation=LITERAL_QUOTES_ONLY` 只证明逐字锚点匹配，**不证明反馈的语义推理正确**；任何结果均 `reviewRequired=true`。

全部数组为空时返回 `INSUFFICIENT_FOR_FEEDBACK`，不是“全部掌握”。其余返回 `MODEL_SUGGESTION`。存在遗漏/待核对建议时 `nextReviewSuggestion=REVISIT_SOURCE`；只有覆盖建议时为 `FOLLOW_EXISTING_SCHEDULE`；空反馈为 `REVIEW_SOURCE_MANUALLY`。这些仅为界面建议，`scheduleChanged=false`，不写评分、不算完成学习、不生成下一次复习日期。

## 验证

```powershell
$env:MAVEN_ARGS='-o -Dtest=FeynmanFeedbackTest,FeynmanPreviewIntegrationTest,ReviewDraftsTest,ReviewDraftPreviewIntegrationTest,ReviewScheduleIntegrationTest'
& ./Server/scripts/Test-MySql.ps1
```

单元测试包含真实 OpenAI 兼容 SDK→本地 HTTP 响应夹具→严格解析的回路；它不是外部模型理解能力、费用计量或真实用户学习效果证明。MySQL/API 测试验证登录身份绑定、跨账号隔离、只读无评分/模型用量、来源变更、OCR 长时间点、Unicode 边界和实际 HTTP 类型拒绝。

预览/协议本身不需要数据库迁移；后续[内部持久队列](FEYNMAN_QUEUE.md) 在 V44 增加独立任务表，不改写历史数据。已有用户数据、出题/审核、每日回顾与 FSRS 行为保持原路径。

## 接下来仍须完成

1. 默认关闭的费曼执行配置和公共任务入口已接通；Android 文字与当次发送/费用确认界面已接通，语音仍待实现。
2. [任务幂等、取消、崩溃恢复、删除清理与过期证据阻断的内部队列](FEYNMAN_QUEUE.md) 已实现；原子付费栅栏/响应检查点及 SDK 工程回路已接入计量网关；执行器和公共 API 已接通，真实外部验证仍待完成。
3. Android 文字复述、反馈核对及原片回看已接通；语音仍需按需麦克风权限与主动采集。
4. 使用真实模型/原视频核验覆盖、遗漏、待核对与引用质量，再接入每日回顾。不能把本协议的绿色测试当成以上模块已完成。
