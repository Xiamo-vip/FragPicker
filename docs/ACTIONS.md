# 收藏转行动：实践任务

## 当前交付

V48 在现有知识片段基础上增加手动实践任务、截止日期、实践结果笔记、完成/重新打开、幂等收据和自报实践事件。Android 已接入任务操作与 V49 本地候选审核（见后节）。这是“知识 → 实践 → 成长反馈”的业务基础，模型语义提取后端与两次确认接口见 [ACTION_AI.md](ACTION_AI.md)；成长报告仍需后续交付。

模型语义行动建议后端已接入，Android 付费任务确认/审核专页仍需后续模块；报告中区分自报状态与实际观察事件的统计仍需后续交付。手动 API 没有模型调用，模型任务另行显式开启与确认；没有推送或默认付费能力；不会自动把收藏、学习计划勾选或预计时长变成实践成果。

## 数据与来源

- `action_items` 关联当前用户真实 `segment_id`、`fragment_id`，不复制原视频、不移动原知识片段。
- `/preview` 只读获取当前片段版本、真实时间区间、视频标题和原文/OCR 窗口。最多三条转写与三条 OCR，各最多 500 字符，返回范围明确为抽样；无效来源会被排除并计数。
- 来源指纹包含账号、片段、版本、范围、标题和有界原始来源（包含完整原文哈希）。客户端确认创建时重新核对指纹，旧预览不会自动绑定到新依据。
- `basisStatus=CURRENT` 只表示输入指纹未变化，不证明任务内容或实践结果正确。`semanticSupport=NOT_ASSESSED` 始终保留。
- 没有有效转写/OCR 时返回 `evidenceStatus=INSUFFICIENT`。用户仍可以明确确认手动填写的任务；它是 `USER_CREATED`，不是“AI 已从视频提取任务”。未来 AI 提取模块应拒绝在缺依据时编造内容。
- 来源变化后，读取返回 `basisStatus=STALE`、`source=null`，不展示旧证据。用户仍能编辑自己的任务文字/日期，但新的状态变更暂停，须重新预览并显式确认来源。
- 来源重新确认只更新依据和任务版本，不提交复习评分、不创建实践完成事件。

## API

所有路径位于 `/api/v1/actions`，复用当前登录身份。成功响应均 `Cache-Control: no-store`。模型或客户端输入的 `userId` 不能改变实际归属。

| 方法与路径 | 行为 |
| --- | --- |
| POST `/preview` | `{segmentId}`，只读来源预览 |
| POST 根路径 | 确认创建；UUID `requestKey`、来源 ID/指纹、标题、说明、可选截止日期、`confirmed:true` |
| GET 根路径 | 按状态、视频、片段、当前专题成员关系、逾期状态筛选；按 ID 降序分页 |
| GET `/{id}` | 当前任务与可用来源；来源失效不返回旧快照 |
| PUT `/{id}` | 完整更新标题、说明、截止日期、结果笔记，带 UUID 事件、版本和确认 |
| PUT `/{id}/completion` | 完成/重新打开；原子写入结果、状态、版本、收据及必要的实践事件 |
| PUT `/{id}/source` | 核对新预览后确认当前原片段来源；不更换片段 ID |
| DELETE `/{id}?expectedRevision=...` | 版本检查、清理任务文字及实践事件；保留最小幂等信息 |
| GET `/events` | 本人自报实践事件，支持 `fromDate`/`toDate`（北京时间业务日期）、`before`、`limit` |
| GET `/progress` | 即时读取当前任务数、逾期数、状态转换次数；不是 AI 掌握度报告 |

创建输入示例（ID 与指纹须使用本人实际预览结果）：

```json
{
  "requestKey": "5ac90037-130b-47c0-9519-529a4c06fe20",
  "segmentId": 1,
  "sourceFingerprint": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
  "title": "在本地完成哈希存取练习",
  "description": "按原视频步骤操作，并核对输出",
  "dueDate": "2026-12-25",
  "confirmed": true
}
```

编辑、状态与来源请求使用新的 UUID `eventId` 和当前 `revision`。完成请求形状为 `{eventId,revision,completed,resultNote,confirmed}`。完成必须有有效结果笔记；重新打开也需提交明确的结果笔记字符串（允许空），避免漏字段时意外清空旧结果。编辑是完整替换，说明和结果笔记不能省略；`dueDate:null` 明确清除截止日期。

数字与确认/完成布尔值严格解析，不接受字符串或小数冒充 ID/确认。标题 1–200 Unicode 字符，说明最多 2000，结果最多 4000，拒绝无效 Unicode/控制符；标题和完成结果不能只包含不可见文字。日期允许空或 MySQL 支持的 1000–9999 年有效日期。截止日期是北京时间业务日，不是后台通知承诺。

列表参数：`status=OPEN|COMPLETED`、`fragmentId`、`segmentId`、`topicId`、`overdue`、`before`，`limit` 默认 20、范围 1–50。筛选组合取交集；`overdue=true` 表示未完成且截止日早于北京时间今天，`false` 包括无截止日期的任务与已完成任务。专题筛选按当前视频成员关系计算；删除专题不删除独立实践任务。一次列表查询的筛选与逾期标签共享同一北京时间业务日快照，跨午夜不会出现筛选和标签互相矛盾。

## 幂等、并发与恢复

创建同 UUID、同规范化内容只创建一次；改变内容使用旧 UUID 返回 `ACTION_REQUEST_REUSED`。确认后的来源变化返回 `ACTION_SOURCE_CHANGED`，不静默改写预览或用户意图。

每个变更先锁定账号与任务，再检查收据/版本。事件 UUID 不能换载荷、命令种类或任务，误用返回 `ACTION_EVENT_REUSED`；并发版本不匹配返回 `ACTION_CHANGED`。同一请求精确重试返回原 `applied` 和 `receiptRevision`，详情则是当前状态，可能已经被之后的其他操作更新。

无变化请求会保存 `applied=false` 收据，任务版本不增加。改变结果笔记会更新任务版本，但不会伪造第二次实践完成。重复标记完成不移动首次完成时间；真正重新打开后再完成才产生新的转换事件。数据库写入失败会回滚状态、收据和事件，不能出现“任务已完成但事件丢失”的半次提交。

## 自报事件与成长报告基础

`learning_events` 当前仅实现 `PRACTICE_COMPLETED`、`PRACTICE_REOPENED`。事件明确标注 `provenance=USER_REPORTED`；它证明用户提交了状态转换，不证明现实世界已完成实验或真正掌握知识。

- 服务端统一记录毫秒级 UTC `occurredAt`/`receivedAt`，并按 `Asia/Shanghai` 计算 `businessDate`。当前 API 不接受客户端传入事件时间或业务日期。
- 事件记录任务版本、来源版本和哈希，不保存私密任务说明、实践结果原文或证据正文。
- `/progress.completedActions` 是当前已完成任务数量；`recordedCompletions`/`recordedReopens` 是现存历史转换次数。重新打开会减少当前完成数，但不抹掉仍被保留的转换历史。
- 本模块不生成观看时长、打开次数、FSRS 评分、回答正确率或掌握度。未来这些事件需要各自的真实观测与去重协议，不能从本模块估计推导。
- `/progress` 即时从剩余任务/事件计算，未实现缓存报告。未来持久周/月/年报必须处理晚到数据和删除失效，不能只依赖 `MAX(event_id)` 判断新旧，也不能把当前修改后的结果笔记称作历史原文。

## 删除与升级

软删除清空标题、说明、结果、截止日期和来源指纹，并移除对应实践事件；最小创建/变更收据只保留 UUID、哈希、版本及关联 ID，旧创建请求返回 410，不复活任务。删除原片段、原视频或账号时，经复合归属外键级联清理任务、收据和事件。原视频及复习卡不会因单独删除任务而消失。

V48 只增量建表，不替历史收藏生成任务或完成事件，保留 V47 计划、专题、知识片段和历史迁移。源码回滚不执行生产数据库降级；数据库恢复沿用已有备份流程。

## 验证入口

```powershell
$env:MAVEN_ARGS='-o -Dtest=ActionRulesTest,ActionIntegrationTest,ActionMigrationTest,DatabaseMigrationTest,LearningPlanIntegrationTest,LearningPlanMigrationTest,TopicIntegrationTest,ReviewCardIntegrationTest'
& ./Server/scripts/Test-MySql.ps1
```

测试使用真实隔离 MySQL、HTTP 登录会话、固定原文/OCR 资料和可控服务端时钟，不调用外部模型或伪造参与者结果。模型自动提取质量和正式环境媒体验证仍需后续独立验收；Android 链路验证入口见后节。


## V49：本地操作候选与逐项确认

新增免费 CPU 字面规则候选接口，详见 [ACTION_SUGGESTIONS.md](ACTION_SUGGESTIONS.md)。候选来自当前归属片段的有界转写/OCR 原文，不调用模型、不自动执行指令、不自动创建任务或完成记录。用户核对并确认后才保存 `USER_REVIEWED_LOCAL` 任务；手动任务继续使用 `USER_CREATED`。

`suggestionVersion`、`suggestionIndex`、`suggestionFingerprint` 只记录创建来源。人工修改任务或重新确认来源后，不代表原候选仍与当前内容语义一致；详情明确返回 `ORIGIN_REFERS_TO_CREATION_ONLY`。软删除同时清空这三个字段，硬删除沿用原级联规则。V49 不生成历史任务或实践事件。

本地规则是操作候选基线，不是已实现的模型语义提取。Android 行动页面已接入本地候选审核；模型候选分析及显式启用/预算控制后端见 [ACTION_AI.md](ACTION_AI.md)，Android 专页已接入，见 [ANDROID_ACTION_AI.md](ANDROID_ACTION_AI.md)，不以本模块替代完整计划验收。


## Android 实践入口

首页“收藏转行动”和视频详情“笔记”中的已保存片段入口接入同一任务页面。支持全库／片段列表、状态／逾期筛选、分页、原文回看、手动创建、免费本地候选逐项采纳、截止日期、编辑结果、完成／重新打开、来源失效后重新确认及删除。详见 [ANDROID_ACTIONS.md](ANDROID_ACTIONS.md)。

写操作在 HTTP 前持久保存不可变请求；账号和服务器分区、明确重试、冲突不改写、损坏不覆盖、退出清理。真实外部媒体播放、模型提取质量与外部供应商实测、离线同步仍需后续验收。Android 模型任务专页已通过本机协议夹具链路验证，不替代真实模型质量评测。


## 成长报告的实践统计

[成长事实接口](GROWTH_FACTS.md) 按北京时间周／月／年读取真实实践完成和重新打开事件，区分事件次数、去重任务数与活跃日。它不把任务创建、候选生成、收藏或仅重新打开任务计为完成，也不将用户自报实践推断成观看时长或知识掌握。删除后按当前保留记录重新统计；周期报告生成和客户端页面继续独立接入。
