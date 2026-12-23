# 受约束的结构化 AI 报告解读

## 入口、计费与模型职责

在现有AI对话中请求“请结构化解读2024年1月月报”。助手使用已有 `getPeriodicReport`，设置 `structured:true`。没有新建报告时先由用户到设置的知识成长报告页面确认生成；工具不会代为创建、重建、取消或产生学习事件。

本模块复用现有聊天的显式模型配置、流式协议、用量记录和预算，purpose仍为 `CHAT`。读取工具不调用第二个模型，格式校验也不触发新调用；没有新增报告专用的付费后台能力或默认批量生成。普通聊天的费用规则保持不变，不声称整段AI对话免费。无效输出不会通过自动重试模型来修复。

**模型选择分析重点和建议类型；服务端负责显示的真实数字、比例、差值、限定说明和Markdown。** 这是有明确边界的模型辅助解读，不伪装成任意自由文字的语义证明，也不把固定说明模板冒充模型自由撰写。

## 工具输入及契约

```json
{"period":"MONTH","date":"2024-01-15","structured":true}
```

`structured` 默认false，省略／null保持原有只读结果。字符串 `"true"`、数字、额外字段等不能充当布尔值。true且报告为CURRENT时，工具返回 `report`（有界聚合）和 `interpretationContract`（可选观察／建议代码）；同一轮最多使用三个已核对报告。

进入结构化模式后，系统指令明确覆盖一般聊天的Markdown要求；模型最终只能返回以下形状，ID、版本和代码均须来自本轮契约：

```json
{
  "reports": [
    {
      "reportId": 9,
      "revision": 3,
      "observations": ["COLLECTIONS", "REVIEWS", "COLLECTED_REVIEW_RATIO"],
      "suggestions": ["RECALL_SAVED"]
    }
  ],
  "comparisons": []
}
```

这是结构示例，不是实际报告ID。模型不能填写数值、百分比、方向、总结、任意标题、原因或额外文本。未知／重复字段、重复JSON键、尾随对象、Markdown包裹、错误类型、过长响应、错ID／版本、未知／重复代码、不满足条件的建议都使整个输出失败；不截取合法部分冒充成功。

每个选定报告必须且只能出现一次，观察1～9项、建议0～3项。当前可选择收藏、保存片段、复习、四档自评、自报实践、活动天数／连续天数、当期收藏复习比例、重复资源提交比例和缺失指标。建议包括短时回忆、核对“忘记了”的卡片、从片段制定实践、核对重复资源等；服务器根据真实记录限制适用代码。所有建议明确未执行，不创建任务或评分。

未创建、未完成、取消、失败、过期或损坏的报告没有统计数据，也不启动结构化输出模式。普通只读模式仍兼容；结构化模式只处理所选报告，不混入其他视频解说或自由文字。其他话题可另起一轮。

## 数字和跨期核对

- 数字直接从本人CURRENT报告注入，不接受模型提供或改写数字。
- 比例保留分子／分母，分母为零时说明不计算比例，不写成0%。
- 复习评分和自报实践不是观看时长或客观掌握，收藏不等于观看，重复资源提交不等于语义知识重复。
- 跨期只接受本轮已核对、同类型、均已结束且自然日期相邻的两期。模型只选择双方ID及指标，不提供差值或增幅。
- 差值和相对基期变化使用整数／BigDecimal计算；基期为零不计算增幅。展示各期实际天数，不把月长不同忽略掉。
- 跨期仅描述当前保留记录的差异，不能据此判断效率、兴趣变化、能力提升、知识覆盖或因果关系。

最终仍经过已有的报告版本／事实指纹检查；来源在模型响应期间变化时，返回 `CHAT_REPORT_CHANGED`，不保存成功解读。格式失败为 `CHAT_REPORT_ANALYSIS_INVALID`。已发生的聊天调用仍按真实返回用量记录，不把解析失败当作免费。

## 流式展示与持久化

进入结构化模式后的原始JSON增量不发送给客户端，等待期间仍发送心跳。通过完整解析、来源核对后，既有 `done` 响应一次提供服务端渲染的Markdown，按原聊天机制持久保存；普通聊天的文字增量保持不变。内部模型JSON、额外数值或自由文字不作为已验证答案显示或保存。

完成前检查不是长期锁；历史聊天是当时回答，后续资料变更后查看当前报告应重新核对。此模块没有新增Android专用解读按钮、自动报告播客、兴趣领域分析或海报，正式真实模型质量评测仍须执行。

## 验证

```powershell
$env:MAVEN_ARGS='-o -Dtest=ReportInterpretationTest,ReportInterpretationIntegrationTest,PeriodicReportToolTest,PeriodicReportToolIntegrationTest,HistorySearchToolTest,LearningPlanToolTest,SavedClaimToolTest,ChatTurnEngineTest,PeriodicReportCoreTest,PeriodicReportIntegrationTest,PeriodicReportWorkerIntegrationTest,DatabaseMigrationTest'
& ./Server/scripts/Test-MySql.ps1
```

单元门禁验证数值／比例和跨期算术、零分母、最大整数、相邻周／月／年、未结束周期、错误引用、额外字段、自由文字、无依据建议和日志脱敏。集成门禁使用真实MySQL、真实LangChain4j流式SDK、显式本机HTTP供应商、生产 `StreamingUsageGateway` 与 `ChatTurnStore`，验证两次聊天调用如实记账、JSON增量不外发、正确Markdown持久化、伪造数字和自由文字拒绝、响应期间删除来源时失败。

本机供应商只验证协议和工程行为，不代表真实DeepSeek语义选择质量、云端实际费用、真实OSS播放或参与者学习效果。正式云联调和用户实验不以这些夹具结果替代。
