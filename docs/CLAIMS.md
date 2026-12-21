# 结构化观点与证据基础

## 当前交付与边界

已交付观点提取、本人CRUD、持久证据、共享知识片段、人工核对、隐藏、证据重新校验，以及删除/重建/迟到任务处理。新增可选的跨视频语义关系候选后端，详见下文；Android对比页面、AI对比工具、用户主动多选比较及四组真实视频验收仍待完成。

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

后续独立模块继续完成用户主动多选比较、Android入口和连续来源播放、AI只读工具、新内容发现及正式四组视频质量验收。检索或字面相似不是观点一致，更不是用户已经掌握知识。

## 可选跨视频语义比较（V36）

```dotenv
CLAIMS_EXTRACT_WITH_ENRICHMENT=true
CLAIMS_COMPARE_WITH_ENRICHMENT=false
```

比较也默认关闭。显式改为true且启用观点提取后，已有增强工作器先检索本人历史资料，再把最多8条有效、未隐藏的历史观点送入**同一次现有ENRICHMENT调用**；比较开启而提取关闭会启动失败。不创建第二次模型请求，不自动扫描或重跑历史视频，关闭开关不清除已有关系。失败重试仍可能重新调用付费模型，不承诺免费重试。

历史候选优先使用现有Lucene/BGE混合检索命中的最多12条视频。仅从这些视频最多200条近期观点筛选，每个视频最多2条，总数最多8条，剔除本视频、他人、隐藏或原文已变更的观点。没有索引命中时，从本人最近200条历史观点进行有词项重叠的候选筛选；搜索繁忙/不可用也可降级，明确记录RECENT_LEXICAL_FALLBACK或SEARCH_UNAVAILABLE，不把降级叫作语义召回成功。模型才负责关系分类，词项重叠不直接产生冲突判定。所有结果均notExhaustive=true。

`claimRelations`每项只有newClaimIndex、priorClaimId、kind、explanation、newQuote、priorQuote。两侧引文都必须逐字存在于本次新观点或实际提供的历史观点引文中；伪造ID、其他样本、分数ID、额外置信度和重复关系拒绝入库。服务器读取真实视频、作者及时间，模型不指定用户、视频、媒体路径或时间。

| kind | 含义 |
|---|---|
| AGREEMENT | 一致 |
| COMPLEMENTARY | 互补 |
| APPARENT_CONFLICT | 表面冲突，条件或范围不同 |
| DIRECT_CONFLICT | 明显冲突候选，同条件下结论互斥 |
| INSUFFICIENT | 证据不足 |

提示词要求核对否定、范围、条件和案例，未知条件不能假定相同；观点差异不等于作者事实错误。分类和explanation均是**模型分析候选**，不是原文、可靠性分数或事实裁决。服务端检查引用和归属，不声称用逐字匹配证明了语义结论。五种类别的合同测试不替代真实模型分类准确率实验。

`claim_relations`保存两侧claim ID、输入版本、完整观点结构、当时原文时间/引文/来源摘要、模型、算法版本、分析候选及人工修订。同一对按ID升序保存，保证不重复；数据库两侧复合外键防跨用户引用并级联删除。MySQL未对级联外键列添加成对排序CHECK，排序/不同视频约束由服务器投影保证。

增强完成时再次检查历史观点版本、来源及隐藏状态；在途变更或删除时跳过过期关系并记录staleInputsSkipped，同时保留本次有效的新知识，不仅为修补旧输入而重跑付费请求。关系写入和摘要/观点/片段处于同一数据库事务，持久化失败整体回滚。重复自动分析保留已存在的同版本关系；人工修改、核对或隐藏后的记录不会被自动覆盖。

读取时basisStatus=CURRENT/STALE表示两侧输入版本/来源是否仍对应；修改笔记、隐藏观点或来源更新均可使关系STALE。原比较依据快照仍保留，不能用当前片段替换旧比较依据。STALE关系可以隐藏或改为证据不足，但不能标记已核对；暂不提供自动重算/人工重绑依据入口。assessmentStatus区分MODEL_CANDIDATE与USER_CORRECTED，均不等于事实正确。

### 比较 API

| 方法 | 路径 | 行为 |
|---|---|---|
| GET | `/api/v1/claims/compare?fragmentId=42&otherFragmentId=43&kind=APPARENT_CONFLICT&after=0&limit=20` | 查询已保存关系，不调用模型、不写数据；两个视频筛选可反向；第二个筛选必须同时指定第一个 |
| GET | `/api/v1/claims/relations/{id}` | 两侧当前观点和当时依据、原模型候选、用户修订、来源状态与播放时间 |
| PUT | `/api/v1/claims/relations/{id}` | expectedRevision、kind、explanation、reviewedByUser、hidden；旧版本409，其他账号404 |

分页limit1～50，默认排除隐藏关系，可includeHidden=true恢复浏览；响应no-store。空列表表示尚无保存的比较，不宣称两个视频无冲突或已比较完毕。后续Android和AI工具应使用这些有界结果，并显示模型分析、来源状态和不穷尽提示。
