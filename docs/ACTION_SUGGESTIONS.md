# 有据行动建议：CPU 本地候选基线

## 已实现与边界

本模块是 `ACTION_LOCAL_RULES_V1` 字面规则提取与逐项确认入库接口，模式 `LOCAL_LITERAL_RULES_NO_MODEL`。它不是 LLM，也没有评估语义蕴含、现实可行性、操作安全性或用户掌握度。所有候选 `semanticSupport=NOT_ASSESSED`、`reviewRequired=true`，仅作待核对草案。

默认启用免费本地规则；环境变量 `ACTION_LOCAL_SUGGESTIONS_ENABLED=false` 可关闭。关闭不影响手动任务、已创建任务与精确重试。没有云端生成能力、模型调用或推断费用，capabilities 如实返回 false。这里的“本地”指 Java 服务器 CPU，不是 Android 离线功能。

模型语义行动提取及显式开启/计量/预算后端已单独提供，见 [ACTION_AI.md](ACTION_AI.md)；本规则接口仍不调用模型。Android 操作入口已接入，见 [ANDROID_ACTIONS.md](ANDROID_ACTIONS.md)。没有以固定规则替代完整参赛目标的模型功能验收。

## API（均须当前账号登录）

| 方法与路径 | 内容 |
| --- | --- |
| GET `/api/v1/actions/suggestions/capabilities` | 开关、算法版本、上限与模型/云能力 |
| POST `/api/v1/actions/suggestions/preview` | `{ "segmentId": 123 }`；仅读有界来源并返回草案 |
| POST `/api/v1/actions/suggestions/approve` | 用户明确确认单条当前候选，创建 OPEN 任务 |

成功响应 `Cache-Control: no-store`。`segmentId`、`candidateIndex` 必须是精确整数，`confirmed` 必须是 JSON 布尔值。所属账号只取登录身份，模型或请求体不能指定其他用户。

确认输入的具体值从预览读取，不自行拼凑来源哈希：

```json
{
  "requestKey": "37981f3d-60c8-42a8-a7b6-1c5bb65bcc49",
  "segmentId": 123,
  "inputFingerprint": "预览.source.inputFingerprint",
  "algorithmVersion": "ACTION_LOCAL_RULES_V1",
  "candidateIndex": 0,
  "candidateFingerprint": "预览.items[0].candidateFingerprint",
  "editedTitle": null,
  "editedDescription": null,
  "dueDate": null,
  "confirmed": true
}
```

这是字段结构示例，不是预置可用的来源哈希。截止日期只由用户选择，不从视频相对日期推算。用户可修改标题/说明；长度超限的原句候选必须填写核对后的短标题。未确认、候选篡改、算法不匹配或来源变化不会入库。

## 有界来源与解释

- 复用 `ACTION_SOURCE_V1` 当前用户/视频/已保存片段校验，最多三条转写、三条 OCR，各最多 500 字；并非全视频穷尽分析。来源正文和片段修订参与快照指纹。
- 仅对明确操作动词及步骤前缀生成候选；保留原句、来源索引、UTF-16 半开区间 `[startUtf16,endUtf16)`、真实句子或帧的时间/原始序号/哈希。
- `SOURCE_SENTENCE_OR_FRAME_NOT_WORD_ALIGNMENT` 表示没有词级对齐。来源句子可以跨越已保存片段，`contextExtendsSegment=true` 会明确标识，不把完整句子时间冒充选中片段内的精确操作时刻。
- 条件只提取明确前缀，`EXPLICIT_PREFIX_ONLY_MAY_BE_INCOMPLETE` 不代表完整适用条件。用户必须查看原文；不省略证据中的条件或否定词后自动执行。
- 任一来源窗口有否定词时保守排除整个窗口；问句、不确定表达和常见定义句不生成候选。这会漏掉有效动作，状态 `NO_EXPLICIT_ACTION_FOUND` 只表示该基线没找到，不表示视频没有实践价值。
- 每次最多返回五条，`matchedCandidates`、`hasMore`、`notExhaustive` 说明范围；只对完全相同原句去重，不宣称语义去重。
- 纯预览不持久化、不排队、不运行原文命令、不新增实践或复习事件。描述和日志不会输出私有 OSS 键或个人片段/视频笔记。

## 确认、幂等与来源变更

服务端再次按当前资料重算候选并验证来源指纹、算法、候选索引和候选指纹；不能提交任意正文让服务端当作原文。当前账户行锁串行化相同 UUID 创建。相同规范化载荷精确重试只返回原任务；相同 UUID 换候选、标题或创建种类返回 `ACTION_REQUEST_REUSED`。

新确认遇到来源修订返回 `ACTION_SOURCE_CHANGED`，候选篡改返回 `ACTION_SUGGESTION_CHANGED`，缺失候选返回 `ACTION_SUGGESTION_UNAVAILABLE`，版本不匹配返回 `ACTION_SUGGESTION_VERSION_CHANGED`。已成功的精确重试不重新创建；若来源后来变化，返回现存任务的 `STALE` 状态且不展示旧原文；功能关闭后精确重试仍然有效。已删除任务返回 410，不能复活。

V49 为 `action_items` 增加创建候选元数据并用数据库约束限定 `USER_CREATED` 与 `USER_REVIEWED_LOCAL` 的字段组合。用户可编辑、删除、重新确认来源、标记完成和重新打开，均复用现有版本/收据协议。元数据仅说明创建来源，不表示后续人工改写仍被原文支持。软删除清空候选信息与私密文本，来源/账号硬删除级联清理。

创建不产生 `learning_events`；用户实际提交完成状态并填写实践结果后，才产生 `USER_REPORTED` 事件。没有自动完成、现实验证或掌握度推断。

## 验证

```powershell
$env:MAVEN_ARGS='-o -Dtest=ActionSuggestionsTest,ActionSuggestionIntegrationTest,ActionSuggestionMigrationTest,ActionRulesTest,ActionIntegrationTest,ActionMigrationTest,DatabaseMigrationTest,LearningPlanIntegrationTest'
& ./Server/scripts/Test-MySql.ps1
```

测试使用真实隔离 MySQL、真实 HTTP 登录/鉴权、固定来源与并发请求。覆盖原句偏移、中英文/否定/条件/长句、无证据、篡改、幂等、来源修订、开关、归属、删除与 V48→V49 增量保留。它们不是模型语义质量评测、真实用户实验或 Android 设备验收。

源码回滚只恢复源码，不执行生产数据库降级。部署前保留既有数据库备份；已应用 V49 的数据库保留增量迁移历史，避免删改旧迁移校验值。
