# 结构化观点与证据基础

## 当前交付与边界

本模块交付观点提取、本人CRUD、持久证据、共享知识片段、人工核对、隐藏、证据重新校验，以及删除/重建/迟到任务处理。它是跨视频对比的数据基础，不把它描述为已完成自动观点对比、冲突判定、Android对比页面、AI对比工具或四组真实视频验收。

自动输出是**原文摘录候选**，不是事实判决。`supportStatus=NOT_ASSESSED`固定表示未执行语义支持检查；`reviewedByUser`只表示用户核对，不等于事实正确。`evidence.status=CURRENT/STALE`只描述原始来源是否变化，不能当成SUPPORTED。逐字包含只能证明字面存在，不保证否定、完整前提或语义支持；完整引文、条件和上下文必须保留供后续检查。

## 自动提取

```dotenv
CLAIMS_EXTRACT_WITH_ENRICHMENT=false
```

默认关闭。显式开启后，在**现有知识增强调用**中增加`claims`字段，不单独调用另一个模型，不启用已关闭的服务，不迁移或重跑历史内容；每次实际增强调用仍按ENRICHMENT计量并受现有预算约束。已有有限失败重试策略继续生效，格式失败或持久化失败后的重试可能再次调用模型，已发生的调用不会被当成免费。

最多8条候选，依据现有最多8条、每条500字符的转写/OCR样本。只接受TRANSCRIPT/OCR，引用必须来自实际送入本次请求的同一条样本；坐标照抄样本、时间由服务器读取原始记录，模型不能指定用户、视频、时间、作者或播放地址。视觉模型描述、摘要、个人备注不能冒充原文依据。

每条结构：

```json
{
  "topic": "检索策略",
  "conclusion": "顺序扫描更合适",
  "conditions": ["当数据量较小时"],
  "examples": ["例如小表"],
  "sourceKind": "TRANSCRIPT",
  "sourceOrdinal": 0,
  "quote": "当数据量较小时，顺序扫描更合适，例如小表。"
}
```

主题最多160字符；引文/结论最多500字符；条件/案例分别0～4条、每条最多200字符，均须逐字出现在引文中。结论也必须是引文字面子串；不自动归纳未出现的条件。缺少claims字段不是完成；空数组表示本次样本无可提取结果。重复、附加字段、分数序号、伪来源、拼接引文、截断响应等按无效响应处理。

`fragment_knowledge.claim_extraction_json/claim_extracted_at`保留最后一次样本提取的版本、模型、样本数、候选数、新增/保留/因用户删除而排除数。空结果与未提取区分；关闭开关不清除过去结果。`notExhaustive=true`明确并非全片、全库或最终冲突分析。

## 片段、证据与持久性

观点关联真实`knowledge_segments`，并通过三列外键约束片段、视频和用户一致。自动新片段标记AI_CLAIM，既有片段/备注不覆盖；用户主动保存/修改生成片段时标记USER。OCR保存原始时间点，播放器片段扩为1毫秒；原始证据时间不改成模型生成值。`timeStatus`区分WITHIN_DURATION、DURATION_UNKNOWN、OUT_OF_RANGE，不把错误/缺失时长伪装成精确定位；实际播放仍需按媒体时长处理。

证据保存最多500字符快照与原文引文，完整原始来源摘要用于变更检测，全文后半段变化也会STALE。手动选取可引用原文首500字符以外的位置，服务器返回包含该引文的有界上下文；大小写/Unicode字面严格匹配，不把归一化相似视为相同原话。OCR与转写始终区分，OCR含frameAtMs供画面入口使用。

观点ID不依赖可重建的向量索引；重建索引不会删除观点、用户笔记或核对记录。相同提取内容重复入库复用原记录，不覆盖用户修订、隐藏或原始模型输出。来源变化不会悄悄替换已核对证据；显式revalidate在确认原引文仍存在后更新证据并取消旧核对标记，版本增加。引文已不存在则409。

隐藏是保留版本的用户选择，自动提取不反向取消隐藏。删除共享片段会删除关联观点，并记录该范围的自动生成排除项，阻止在途增强响应恢复已删片段；用户明确手动创建可恢复该范围。删除视频/账号级联清理观点、片段、证据及排除项，晚任务不能重新创建账号数据。

## API

全部使用当前登录用户，不接受模型提供的userId；响应no-store。

| 方法 | 路径 | 行为 |
|---|---|---|
| GET | `/api/v1/claims?fragmentId=42&query=检索&after=0&limit=20` | 按ID升序分页，limit1～50；默认排除隐藏项，可includeHidden=true |
| GET | `/api/v1/claims/{id}` | 原始候选、当前字段、个人备注、原作者、片段ID、时间/引文及来源状态 |
| POST | `/api/v1/claims` | 明确手动创建：fragmentId、content、note；不调用模型 |
| PUT | `/api/v1/claims/{id}` | expectedRevision、topic、conclusion、conditions、examples、note、reviewedByUser、hidden |
| POST | `/api/v1/claims/{id}/hide` | expectedRevision；保留原始依据的隐藏 |
| POST | `/api/v1/claims/{id}/revalidate` | expectedRevision；核对并更新当前来源，重置旧核对标记 |

修改必须匹配当前revision；旧版本409，外部账号404。个人备注是独立用户内容，不作为视频原文证据。手动创建相同内容复用已有记录；不同备注不隐式覆盖，使用PUT显式修改。UI/模型不应自动执行变更。

PowerShell读取自己的观点：

```powershell
$base = Read-Host '后端地址，例如 http://localhost:8080'
$token = Read-Host '本人访问令牌'
$headers = @{ Authorization = "Bearer $token" }
Invoke-RestMethod -Headers $headers -Uri "$base/api/v1/claims?after=0&limit=20"
```

## 测试与后续

单元测试验证抽取约束、显式开关、严格来源与一次调用；真实MySQL/HTTP测试验证创建/分页/修订/核对/隐藏、跨账号、跨视频外键、长OCR坐标、完整来源变更、后段手动引文、事务回滚、并发、索引替换与删除防复活。本机HTTP SDK夹具验证观点与摘要共享一次实际请求和同一用量记录；这些不替代外部云模型质量或真实视频实验。

后续独立模块继续完成语义观点对比、一致/互补/条件不同/真正冲突及证据不足判断、可验证对比报告、Android入口和连续来源播放、AI只读工具、新内容发现及正式四组视频验收。检索或字面相似不是观点一致，更不是用户已经掌握知识。
