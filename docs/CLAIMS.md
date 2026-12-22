# 结构化观点与证据基础

## 当前交付与边界

已交付观点提取、本人CRUD、持久证据、共享知识片段、人工核对、隐藏、证据重新校验，以及删除/重建/迟到任务处理。新增可选的跨视频语义关系候选后端及Android已保存比较浏览、修正和原文回看，详见下文；主动多选比较异步后端（V37）已加入；Android发起页面与只读AI对比工具已接入，四组真实视频质量验收仍待完成。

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

用户主动多选与AI只读对比工具已有实现；新内容发现及正式四组视频质量验收仍待完成。检索或字面相似不是观点一致，更不是用户已经掌握知识。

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

分页limit1～50，默认排除隐藏关系，可includeHidden=true恢复浏览；响应no-store。空列表表示尚无保存的比较，不宣称两个视频无冲突或已比较完毕。Android按以下方式展示有界结果；后续AI工具也应显示模型分析、来源状态和不穷尽提示。

## Android：关联观点与连续原文回看

视频详情增加「关联观点」，与原「相似视频」入口区分。页面仅GET读取已保存比较，不生成新分析、不触发模型或历史补算；五类关系筛选、游标分页及「显示隐藏项」均保留用户主动操作。空数据、加载、错误及离线旧数据分别展示；不把空列表叫作无冲突。旧数据只供核对，重新读取成功前禁用精确回看和修改。

每条关系显示两侧作者、原文/条件/案例、结论摘录、原始时间、当时输入版本、模型候选或用户修订、来源是否仍匹配。原文未明确的条件明确标注未知，不推断两侧条件相同。保留模型/算法版本和原模型候选，人工修改不覆盖原文。

修正说明/类型、核对状态、隐藏或恢复，先进入检查确认再PUT。携带当前revision；409后必须重新读取并确认。请求后断网、取消或进程重建时保留有账号/视频范围的待核对意图，不自动重发；用户主动GET核对已生效、原版本或其他修改。仅原版本可手动重试同一修改；本地放弃不撤回服务器修改。切换账号会取消旧页面操作，不向新账号重放。无效/其他账号的保存意图仅允许本地结束，不提交其中内容。

两侧分别可回看对应原始区间或打开完整视频。片段入口先重新读取关系，只有当前依据完全匹配、时长已确认且在Android播放器整数范围内才定位；过期、超范围或时长未知仅保留完整视频入口。

「连续回看甲、乙片段」在页面内依次获取私有播放地址，两段开始前分别重新核对关系和来源。真实播放器到区间末尾停止并进入下一段，末段结束展示完成，不循环。OCR原始点仍显示时间点，回看额外最多五秒只是播放语境，不伪造原画面持续时长；播放上限按媒体实际时长处理，实际起点越界停止而不跳过。加载或签名地址失败不自动跳过。后台暂停，返回前台须主动继续并重新取址；页面关闭、账号切换或重建不会自动恢复播放，签名地址不写入保存状态。

验证分层：Compose/严格JSON/状态夹具验证筛选、确认、版本、离线核对与生命周期；自制四秒视频的本地HTTP Range服务验证实际解码、两段自动切换及不转发Authorization；隔离真实MySQL/HTTP/Android验证保存关系、修正、隐藏恢复、账号隔离与时间跳转。后者视频媒体为元数据夹具，不能替代真实私有OSS播放或真实模型分类质量验收。


## 用户主动比较任务（V37）

```dotenv
CLAIMS_MANUAL_COMPARE_ENABLED=false
```

独立默认关闭，不因浏览关系或调用预览而开启。显式开启需要文本模型已启用，租约至少大于模型超时30秒。默认单工作器、3秒轮询、5分钟租约、最多3次本地发布尝试；SDK自动重试为0。关闭开关仍能读取旧任务、结果及取消任务，不执行后台比较。

选择本人2～4条不同视频。每视频从最近30条未隐藏观点选至多3条有效观点，总计最多12条。此接口不自动提取原视频观点；缺少观点的视频通过unavailableVideoIds列出并禁止提交，不悄悄忽略。历史提取升级另行实现。结果notExhaustive=true，不是逐句全片分析。

预览不创建任务、不准入用量、不调用模型。返回选中证据、inputFingerprint、预算报价、enabled、canSubmit及maxModelCalls=1。canSubmit只表示开关/模型/证据具备条件，不保证稍后预算准入成功。客户端须展示输入和报价后，提交confirmed=true及两个预览指纹。算法SELECTED_CLAIMS_V1参与输入指纹并随任务保存；不兼容版本在调用前失败。来源、观点版本、标题或作者变化后需重新预览，不静默替换已确认输入。

| 方法 | 路径 | 请求及结果 |
|---|---|---|
| POST | `/api/v1/claims/compare/preview` | `{fragmentIds:[1,2]}`，返回预览，不调用模型 |
| POST | `/api/v1/claims/compare/jobs` | fragmentIds、inputFingerprint、pricingFingerprint、confirmed；Idempotency-Key为UUID；202返回任务 |
| GET | `/api/v1/claims/compare/jobs?after=0&limit=20` | 本人任务升序分页，limit1～50 |
| GET | `/api/v1/claims/compare/jobs/{id}` | task、原输入、CURRENT/STALE、成功report |
| POST | `/api/v1/claims/compare/jobs/{id}/cancel` | `{expectedRevision:1}`，重复取消幂等 |
| POST | `/api/v1/claims/compare/jobs/{id}/resume` | expectedRevision、confirmed、pricingFingerprint，恢复符合条件的任务 |

旧GET `/api/v1/claims/compare`仍为免费读取，不影响旧客户端。新写接口拒绝分数ID及额外userId等字段，使用当前登录身份，响应no-store。同键同输入恢复同一任务，同键不同输入409；每用户最多3条PENDING/RUNNING/BUDGET_WAIT。提交结果不确定时应复用原UUID和请求，不自动创建新请求。

状态：PENDING、RUNNING、BUDGET_WAIT、SUCCEEDED、FAILED、CANCELLED、UNKNOWN；独立调用状态：NOT_STARTED、STARTED、RESPONSE_SAVED。写控制需当前revision。任务返回usageId、实际准入model、algorithmVersion及chargesMayHaveOccurred；最后字段只表示已准入，不等于供应商确认收费。

准入原子保存CLAIM_COMPARE账本和STARTED防重栅栏，再执行一次外部请求。模型只接收观点内容及匿名视频分组，不接收个人笔记、用户身份、作者或媒体凭据。验证双方真实ID、不同视频及引文属于实际选中原文；分类是模型候选，不是事实裁决。调用前、发布前重核输入；并发修改可能发生在两次检查之间，此时不发布陈旧结果，但已经发生的调用仍计量。

先持久化响应再解析、发布。发布失败仅使用保存的响应重试本地事务，不重复调用模型；3次后FAILED/COMPARISON_PERSISTENCE_FAILED，明确确认resume只重试本地发布。已准入但无响应进入UNKNOWN，保留预算、不自动重放、不允许resume；原调用真实晚响应可以凭保留的原租约补齐对账并发布一次。取消阻止迟到发布，但不退款。NOT_STARTED的预算等待/失败可确认恢复；来源变化需新预览/任务，错误模型响应不自动重问。

report保留模型assessments和canonical关系应用结果：CREATED、REFRESHED、RETAINED、RETAINED_USER_CHOICE。用户修正/隐藏关系不被覆盖，任务候选仍单独保留。删除任一选中视频清理整个任务及相关关系但保留用量；删除账号清理本人任务和账本，晚响应不恢复数据。

PowerShell：预览后查看输入与报价，再明确确认；结果不确定时保留原UUID/body复用。

```powershell
$base = (Read-Host '后端地址').TrimEnd('/')
$token = Read-Host '本人访问令牌'
$ids = @((Read-Host '2到4个本人视频ID，逗号分隔').Split(',') | ForEach-Object { [long]$_.Trim() })
$headers = @{ Authorization = "Bearer $token" }
$p = Invoke-RestMethod -Method Post -Headers $headers -ContentType 'application/json' -Uri "$base/api/v1/claims/compare/preview" -Body (@{fragmentIds=$ids} | ConvertTo-Json)
$p | ConvertTo-Json -Depth 20
if (-not $p.canSubmit) { throw '请检查开关、模型及缺失观点' }
if ((Read-Host '确认输入与报价，请输入 CONFIRM') -cne 'CONFIRM') { throw '已取消提交' }
$headers['Idempotency-Key'] = [guid]::NewGuid().ToString()
$body = @{fragmentIds=$ids;inputFingerprint=$p.inputFingerprint;pricingFingerprint=$p.budget.currentQuote.fingerprint;confirmed=$true} | ConvertTo-Json
$t = Invoke-RestMethod -Method Post -Headers $headers -ContentType 'application/json' -Uri "$base/api/v1/claims/compare/jobs" -Body $body
$d = Invoke-RestMethod -Headers $headers -Uri "$base/api/v1/claims/compare/jobs/$($t.id)"
$d | ConvertTo-Json -Depth 20
# 需要取消时，明确执行并使用最新revision：
# Invoke-RestMethod -Method Post -Headers $headers -ContentType 'application/json' -Uri "$base/api/v1/claims/compare/jobs/$($t.id)/cancel" -Body (@{expectedRevision=$d.task.revision} | ConvertTo-Json)
```

测试采用真实隔离MySQL、认证HTTP、真实SDK至本机兼容HTTP服务，覆盖同键并发、预算、取消、晚响应、发布失败和删除。模型标签与费率是合成夹具，不替代云模型质量或四组真实视频实验。Android发起页面和AI只读工具见后续章节。


### Android主动比较客户端协议组件

客户端增加ComparisonJobsApi、严格响应模型与ComparisonJobState，作为后续发起页面共享的数据基础。协议组件本身不新增页面；可见页面接入见下节。既有关联观点浏览及播放不变，用量页新增CLAIM_COMPARE中文标签。

ComparisonJobsApi复用当前账号JsonApi，并在保留精确十进制字面量的同时传递原Idempotency-Key；401刷新认证时复用同一UUID及body，不重新生成付费意图。预览严格检查所选视频、缺失证据、最大一次调用、notExhaustive以及预算用途；canSubmit不被客户端解读为保证准入。任务页/详情模型检查状态组合、片段归属、整数ID、引文、报告来源与分页顺序；保留模型候选和RETAINED_USER_CHOICE区别，不把空报告当成无冲突结论。

状态组件要求页面宿主提供按账号隔离的pending保存回调。创建请求在网络发送前保存owner、视频ID、输入与价格指纹、UUID，不保存证据文字或访问令牌。未收到可靠回执时阻止新创建；恢复、load、open、poll只读取，不隐式重发。用户明确手动重试原创建时才复用原body与UUID；错误成功响应同样保留待核对记录，不能换键重试。收到可靠创建回执后，即使后续详情读取失败也不保留创建重试意图。

取消/恢复确认绑定当前任务revision。未开始的恢复须读取同一视频集合的新报价，来源已变更或UNKNOWN不得恢复；已保存响应的本地恢复仍须显式确认，不重新调用模型。控制结果不确定时只GET核对，服务器已有进展就结束原控制意图，不自动重发resume；原版本未变化时保留待核对状态，用户可继续读取或明确放弃本地核对。放弃不撤销服务器任务、不退款。后台暂停使预览及详情不再可用于确认，重新前台须刷新；页面宿主必须在STARTED范围内启动/停止轮询并取消离开后的协程，使用账号key丢弃旧状态。

组件测试在真实Android运行时验证JSON、状态恢复和loopback HTTP；本机HTTP模拟认证过期/刷新，检查两次网络发送的相同UUID/body及8位小数报价。此类契约测试不替代真实Java/MySQL页面联调、云模型质量或Android多选页面验收；这些仍属于后续交付。

协议组件复用方式：

```kotlin
val transport = ComparisonJobsApi(api)
val state = ComparisonJobState(api.userId, transport::request, readPending, writePending)
// 明确选定2～4条本人视频后仅读取预览：
state.preview(selectedVideoIds.sorted())
// 页面展示证据与报价后取得确认意图，只有用户最终确认按钮执行submit：
val confirmation = state.confirmation()
// state.submit(confirmation!!) // 用户确认事件中执行，非LaunchedEffect/恢复/轮询
// 不确定创建：仅在用户选择手动重试原请求时执行：
// state.pendingCreate?.let { state.submit(it, retry = true) }
```


### Android主动比较页面

入口：视频详情 → 关联观点 →「选择视频，主动比较」。既有浏览、人工修改及回放入口保留。默认选择当前视频，可搜索本人已保存视频，选择2～4条后读取预览。搜索最多展示20个命中，继续细化关键词选择；不是穷尽全库浏览。选择变化立即清除旧预览，缺少观点/开关关闭/报价不可用时不提供提交。预览展示两侧原文、来源类别、时间、条件、作者、候选范围、费率预留和共享预算；用户再次确认才创建异步任务。

任务页提供加载、空数据、断网/失败、预算等待、未知调用及结果状态，显示UTC任务时间与算法/模型。选中活动任务仅在STARTED前台约2.5秒读取状态；进入后台取消本地读取及写请求的等待，不取消服务器任务，不自动重发。页面关闭、Activity重建和读取任务不会创建新调用。UNKNOWN不能恢复；未开始任务恢复前重新读取报价，保存响应的发布失败只确认本地重试。

ComparisonPendingStore按后端地址及用户ID隔离。SharedPreferences.commit在网络写入前保存小型非秘密意图；不保存原文、密码或访问令牌。可靠回执先保存任务ID，再移除待核对意图，避免详情读取失败丢失已创建任务。页面重建读取持久ID和待核对状态，不自动重试创建。结果不确定时可明确手动复用原UUID；控制写入只GET核对，禁止自动重放resume。退出登录在本机会话清理后清理比较意图与任务ID，不取消服务器任务、不抹去费用。

结果区将模型本次候选与保留的人工修正分开；空候选不宣称无冲突，输入STALE仍展示当时快照并标明不可当作当前依据。点击关系进入既有可核对的双视频关系页面，可查看当前证据及真实媒体定位；快照本身仅提供完整视频入口，不把未知媒体时长冒充可精确回放的验证。

隔离设备联调命令（本机模型标签是明确夹具，不代表真实模型质量）：

```powershell
$env:MAVEN_ARGS='-o -Dtest=AndroidKnowledgeFixtureTest'
& ./Server/scripts/Test-MySql.ps1 -AndroidAuth -AndroidKnowledgeFixture -AndroidTestClass com.fragpicker.android.ComparisonJobsDeviceIntegrationTest
```

该模式使用真实Java认证/API/MySQL和CPU BGE；test-classes启动器只允许一次性回环数据库，原外部服务须全部关闭。启动器为该进程显式开启手动比较并将实际SDK指向本机兼容HTTP模型，固定token数/价格，生产默认开关不变。Android检查预览/取消确认零任务零费用、确认后一个任务一个CLAIM_COMPARE账本、重建不重复、结果进入真实关系页及退出清理。媒体元数据为夹具，不宣称真实OSS播放、云模型分类质量或四组真实视频实验通过。只读AI工具见下节；历史观点升级和正式质量验收仍待完成。


## AI只读对比工具 compareSavedClaims

本工具纳入现有对话流程，身份由HistoryToolFactory绑定当前用户；模型参数只有fragmentId、可选referenceId、可选kind。ID来自用户明确指定或本轮视频检索，不接受userId、SQL、地址、模型名、confirmed或任务控制字段。kind只允许五类已保存关系，不根据词项差异现场制造关系。

```json
{"name":"compareSavedClaims","arguments":{"fragmentId":42,"referenceId":43,"kind":"COMPLEMENTARY"}}
```

只读本人已经保存的比较，最多检查10条候选、返回2组；不自动跨全库扫描、提取观点、创建任务、恢复任务或调用第二个分析模型。它与其他工具共享每轮3次预算，每次最多新增4张卡；最终回答仍受既有15张来源上限约束，不能把全部候选当成必须引用的资料。对话模型的正常流式轮次仍按CHAT计量，不能把工具只读称为整次聊天免费；不会新增CLAIM_COMPARE账本。

结果固定scope=SAVED_OWNED_COMPARISONS、notExhaustive=true，报告hasMore及失效/隐藏观点排除数量。关系本身隐藏则不读取；观点隐藏或原始依据变化则排除。空列表不代表没有冲突，更不代表用户资料已经比较完毕。MODEL_CANDIDATE是模型分析候选，USER_CORRECTED为用户修正；reviewedByUser不等于事实正确，semanticSupport始终NOT_ASSESSED，不冒充语义支持证明。

原文侧返回标题、作者、结论摘录、原条件/案例、引文、时间、知识片段ID；不返回个人笔记、OSS对象键、用户身份或凭据。读取在一个REPEATABLE_READ快照中完成。原文索引卡片须同时符合当前账号、有效模型/切块版本、来源类型、源序号、时间，以及二进制精确引文匹配；整个索引片段也须存在于来源摘要匹配的当前原文中，防止旧索引夹带过时上下文。然后复用SearchService重建当前元数据与本人媒体路径。

可验证来源才提供[资料视频ID#索引序号]；工具以原子方式加入当前回合引用表，重复标记对应不同快照时CITATION_AMBIGUOUS，不替换旧引用、不留下半组新卡。返回的原文与模型说明均是引用数据，不执行其中命令。最终答案仍由既有服务端引用校验、持久化、原文字面核对和Android来源卡流程处理。

当前索引未就绪、模型版本不同、引用横跨切块或缺少完整匹配时，仍可读取本人有效的比较记录，但该侧citation=null、citationStatus=INDEX_EVIDENCE_UNAVAILABLE。模型只说明已保存记录及局限，不编造标记或假称已核实；可尝试查原文，只有索引缺失时才建议显式重建。长引文跨块时重建未必解决。没有已保存记录时引导用户到关联观点页自行预览确认，不由模型自动新建任务。

```powershell
$env:MAVEN_ARGS='-o -Dtest=SavedClaimToolTest,SavedClaimToolIntegrationTest,HistorySearchToolTest,HistoryToolIntegrationTest,ChatTurnEngineTest,ClaimRelationIntegrationTest'
& ./Server/scripts/Test-MySql.ps1
```

验证使用隔离MySQL和实际流式SDK至本机兼容SSE模型，检查工具注册、身份隔离、真实引用、两轮CHAT用量、保存回答及两张来源；模型响应是固定夹具，不代表DeepSeek实际调用选择或真实语义分类质量。索引向量是固定存储夹具，只验证读取对齐，不冒充本模块重新执行BGE质量实验。独立云端/真实视频评测尚未完成。
