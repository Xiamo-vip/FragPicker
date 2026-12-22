# AI 出题：本人来源与费用预览

已提供 `POST /api/v1/reviews/drafts/preview`，请求仅需 `{segmentId:123}`。沿用 Bearer 当前账号，服务端自行读取本人知识片段；模型或客户端不能提供账号、替代原文、时间或任意图片地址。小数、无效片段ID返回400，其他账号/不存在的片段返回404，没有可用原文/OCR返回409 `REVIEW_EVIDENCE_UNAVAILABLE`。成功响应 `Cache-Control: no-store`。

接口返回片段/视频 ID、片段版本、时间区间、当前可用来源、`inputFingerprint`、草稿协议版本、截断/采样范围及既有模型预算报价。报价保留现有未配置单价、预算开关和供应商未启用等状态，不把未知费用显示为零。预算读取返回现有策略或默认策略视图，不创建预算策略、模型用量、生成任务、卡片或复习事件。

当前范围固定 `CURRENT_RANGE_FIRST_6_TRANSCRIPT_6_OCR_500_CHARS`：选区内最早六条转写和六个有效OCR帧，每条最多500字；排序稳定，OCR保留帧点，毫秒与序号使用Long。无效/空白截断前缀不作为可用证据，不能据此断言整个视频没有知识。`notExhaustive=true` 明示并非完整覆盖。读取当前原始表，不用旧的片段快照或失效语义索引冒充当前原文。

来源指纹包含当前账号范围、片段/视频、片段版本/时间、协议/选择版本、样本文字和完整来源文本哈希；即使原文改变发生在500字摘录之外，指纹也会变化。它是版本一致性标识，不是访问授权或费用许可。后续生成任务必须在当前用户范围重新取样比较指纹，同时验证当前报价指纹，不能只信任客户端传来的指纹。

返回固定 `confirmationRequired=true`、`reviewRequired=true`、`semanticSupport=NOT_ASSESSED`。这表示需要用户确认模型调用与核对草稿，不表示生成任务已经启动或答案已被验证。

生成任务公开提交/查询/取消、默认关闭的能力开关及异步轮询已接通，见 [出题任务 API](REVIEW_GENERATION_API.md)；[Android 生成确认页](REVIEW_GENERATION_ANDROID.md) 已接通。 内部持久队列和独立 REVIEW_GENERATE 计费围栏已接入，见 [出题用量集成](REVIEW_GENERATION_METERING.md)。 既有报价用于前置预览，不将出题调用冒充其他已计费业务。生成工作线程使用独立费用归属、事务调用围栏、未知结果处理和来源复核，不会借此预览触发未计费云调用。

```powershell
$env:MAVEN_ARGS='-o -Dtest=ReviewDraftPreviewIntegrationTest,ReviewDraftsTest,ReviewCardIntegrationTest'
& ./Server/scripts/Test-MySql.ps1
```

验证使用真实隔离 MySQL 和实际 HTTP 注册/登录，检查账号归属、稳定/变化指纹、完整原文尾部变化、片段版本变化、OCR状态/长序号、采样上限、空白前缀、输入整数校验与不产生卡片/复习/模型用量。模型SDK协议仍只在本机固定响应服务验证，不冒充真实供应商或出题质量评测。
