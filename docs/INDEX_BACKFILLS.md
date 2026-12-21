# 不打断旧知识访问的索引升级

## 当前范围

本模块实现单条索引重建、Android单条与日期批次管理、日期范围批次后端，以及新完成OCR结果的本地自动衔接。手动提交处理用户指定资料，自动衔接仅响应新的视觉完成／索引发布事件；服务器不扫描历史内容、不新增付费模型调用，不重新解析视频或转写。专题范围及其他升级类型仍由后续模块实现。

## 日期范围批次 API

前缀`/api/v1/backfills/index-batches`。所有接口绑定当前登录用户，响应`Cache-Control: no-store`，不接受模型指定用户ID。原有单条接口保持兼容。

| 方法与后缀 | 行为 |
|---|---|
| POST /previews | UUID幂等键；正文fromDate、toDate、可选fragmentIds；冻结快照，不创建索引任务 |
| GET / | after为批次ID，limit默认20、最大50；按创建顺序分页 |
| GET /{id} | 批次状态、revision、逐项计数、费用和预览有效期 |
| GET /{id}/items | after为条目ordinal，limit默认20、最大50；原视频、状态、原因、子任务ID |
| POST /{id}/confirm | 正文expectedState=DRAFT、expectedRevision；确认后才允许后台调度 |
| POST /{id}/pause、resume、cancel | 正文expectedState与expectedRevision；同时控制本批次持有的活动子任务 |
| POST /{id}/items/{ordinal}/retry | 正文expectedState与expectedRevision；只将指定FAILED/SKIPPED项重新排队 |

日期包含起止日，按资料保存的business_date筛选。fragmentIds省略或null表示范围内全部；提供时必须为1～1000个不重复的本人资料ID，且全部属于该日期范围；空数组不表示全选。范围最多1000条，超出时拒绝整个预览，不截断。预览只保存固定ID清单及当时可处理性，之后新增收藏不加入旧批次；标题从本人当前资料读取，不保存永久副本或OSS签名地址。

预览有效15分钟；过期只禁止确认，不会自动处理。相同UUID与规范化选择清单返回同一预览，ID顺序不同仍视为同一选择；更换范围必须使用新UUID。预览返回实际总数和QUEUED/ACTIVE/SUCCEEDED/FAILED/SKIPPED/CANCELLED计数，本地索引的新增云费用为0；没有基准时estimatedDurationSeconds为null，不生成虚假时间估计。

批次状态：DRAFT → PENDING → RUNNING → COMPLETED或COMPLETED_WITH_ERRORS；PAUSED可恢复，CANCELLED不可自动恢复。COMPLETED表示队列结束，应结合成功、跳过计数阅读，并非所有历史资料都升级成功。每个用户最多一个活动批次，暂停也保留活动位；可以另外创建预览，但确认会返回409。批次中最多持有一个活动子任务，使用现有CPU索引工作器处理，再检查下一条。

服务端逐条重新检查用户归属、可读索引和活动任务。未就绪、已有独立任务或已删除的资料会跳过并记录原因，不接管独立任务。子任务被用户独立暂停时，整个批次暂停；独立取消/失败不会被静默重启。显式恢复批次可以恢复它持有的暂停子任务；取消批次会停止它持有的活动子任务并取消剩余排队项，但保留成功项和旧知识。过期worker租约不能重新发布已暂停/取消的索引。

单项重试需要最新批次版本，仅重试指定失败/跳过项；成功项不重建。重试采用新子请求键，普通进程重启、事务重试继续使用原键。已取消批次需要新预览，不隐式重新开始。删除原视频后清除条目的来源关联和可见标题，保留匿名计数位置；删除用户后批次与条目级联清理。

调度每次只执行短数据库事务，不在其中做模型推理。元数据失败回滚后延后30秒，批次返回errorCode与nextAttemptAt（UTC，为调度检查时间而非完成时间），成功恢复后清除错误；重建消费者可从已提交快照继续。迁移V31只建表，不创建历史批次。专题选择、其他升级类型、通用成本账本和基于真实吞吐的耗时估计仍待实现。

```powershell
$base='http://localhost:18080'
$token=Read-Host '输入当前账号登录令牌'
$headers=@{Authorization="Bearer $token"; 'Idempotency-Key'=[guid]::NewGuid().ToString()}
$preview=Invoke-RestMethod -Method Post -Uri "$base/api/v1/backfills/index-batches/previews" -Headers $headers -ContentType 'application/json' -Body '{"fromDate":"2026-10-01","toDate":"2026-10-31"}'
$preview # 先核对范围、计数和逐项清单，再明确确认；此时没有索引任务
$confirm=Read-Host '输入 YES 确认处理这个固定范围'
if($confirm -ceq 'YES') {
    Invoke-RestMethod -Method Post -Uri "$base/api/v1/backfills/index-batches/$($preview.id)/confirm" -Headers $headers -ContentType 'application/json' -Body (@{expectedState=$preview.state;expectedRevision=$preview.revision}|ConvertTo-Json)
}
```

## Android 使用

- 登录后进入「设置 → 知识库升级中心 → 按日期分批升级」。可手输ISO日期、使用日历范围选择器或选择最近7/30天；默认日期按北京时间计算，起止日均包含在内。当前客户端按日期全选，逐条勾选/排除以及专题范围仍待后续模块；后端指定ID接口保持可用。
- 「生成预览」只创建固定清单，不开始处理。页面显示范围、实际分项计数、15分钟有效期、无新增付费调用和耗时基准缺失说明。检查清单后还需点击「确认开始升级」并再次确认；过期预览不可确认，可返回新建。
- 批次详情可暂停、恢复、取消剩余任务，以及仅重试指定失败/跳过项；成功项不提供重试按钮。已删除来源不可打开或重试。原视频入口使用既有详情，系统返回会回到原批次，不丢失查看上下文。
- 预览请求的UUID和控制请求的原状态/版本保存在账号绑定的恢复意图中。Activity重建不会自动重发；网络结果不确定时明确提供同请求重试和放弃后刷新。409等明确拒绝不静默换用新版本；预览重复请求找回已开始批次时如实显示状态，不谎称尚未开始。
- 历史批次和清单均分页。新建高ID批次不改变未加载历史的游标；前台每5秒轮询，历史每轮至多5个待观察批次，详情每轮一个批次和一个已加载清单页，优先当前可见页并轮转。离开页面/进入后台停止轮询，恢复时保留清单分页位置；刷新从第一页重读。元数据错误显示错误码和北京时间的下次检查时间。
- 新页面包含加载、空清单、断网/读取失败及保留原数据状态；未确认结果期间禁用其他写操作，离开时提示服务器任务不会随页面关闭而取消。模型处理进度不是用户掌握程度。

批次页面设备契约测试覆盖日期/日历、预览与确认分离、控制版本、重建恢复、同键重试、冲突、过期、删除、失败单项重试、两类分页、断网、前后台轮询及账号切换。真实设备联调使用隔离HTTP/MySQL及本地BGE教学源，验证实际页面到批次状态的闭环；默认测试后端关闭调度工作器，不将此控制测试描述为真实云媒体/OCR质量或千条视频吞吐验收。

```powershell
$env:MAVEN_ARGS='-o -Dtest=AndroidKnowledgeFixtureTest'
& ./Server/scripts/Test-MySql.ps1 -AndroidAuth -AndroidKnowledgeFixture -AndroidTestClass com.fragpicker.android.BatchDeviceIntegrationTest
```

- 登录后，设置中的「知识库升级中心」列出当前账号任务；已完成视频详情中的「升级知识索引」可以为该视频创建任务。
- 每次创建、暂停、恢复、取消都先确认。失败或取消的任务可以用新请求重新升级；服务器仍负责校验视频和当前活动任务，客户端不会强行覆盖。
- 显示手动升级／画面更新来源、实际分块进度和错误代码。不估算虚假的耗时或完成率。任务按创建顺序分页，点击「加载更多任务」读取后续记录。
- 页面在前台时每5秒检查已加载活动任务，每轮最多10条并轮转；已读完历史时再检查新任务。离开页面或应用进入后台停止轮询。手动刷新从第一页重读。
- 网络结果不确定时，保留原UUID或原状态版本，只有点击「重试原操作」才重发。旋转／Activity重建后不自动发送写请求，保存的意图同时校验账号和视频入口。409等明确拒绝需要放弃旧操作、刷新并重新确认，不借用新版本静默重试。
- 未确认结果期间禁止其他任务写操作；离开页面提示服务器任务不会随页面关闭而取消。离开后可从设置刷新实际状态。返回原视频不改变已有时间定位入口。

设备契约测试覆盖确认、三种控制、保存恢复、同键重试、冲突、游标连续性、错误刷新与前后台轮询。另有显式启用的真实HTTP/MySQL设备测试，使用本地BGE教学资料；不代表真实云媒体或OCR质量验收。

```powershell
$env:MAVEN_ARGS='-o -Dtest=AndroidKnowledgeFixtureTest'
& ./Server/scripts/Test-MySql.ps1 -AndroidAuth -AndroidKnowledgeFixture -AndroidTestClass com.fragpicker.android.BackfillDeviceIntegrationTest
```

## API

所有接口要求当前用户登录，响应Cache-Control为no-store；不接受模型指定用户ID。

| 方法与路径 | 请求与行为 |
|---|---|
| POST /api/v1/backfills/index | Idempotency-Key为UUID；正文fragmentId；返回202及任务 |
| GET /api/v1/backfills/index | after默认0、limit默认20且范围1～50；返回items、nextAfter |
| GET /api/v1/backfills/index/{id} | 读取本用户任务、状态、尝试次数、分块进度和错误码 |
| POST /api/v1/backfills/index/{id}/pause | 正文expectedState与expectedRevision；暂停排队/执行中任务 |
| POST /api/v1/backfills/index/{id}/resume | 正文expectedState=PAUSED及expectedRevision；恢复为PENDING |
| POST /api/v1/backfills/index/{id}/cancel | 正文expectedState与expectedRevision；终止尚未完成任务，保留原知识 |

任务状态为PENDING、RUNNING、PAUSED、SUCCEEDED、FAILED、CANCELLED。重复提交相同UUID/资料返回同一任务，UUID对应不同资料返回409。每条视频只允许一个活动任务；任务完成或失败后可以用新UUID显式重试。控制请求携带读取到的状态和revision，过期状态或版本返回409，客户端应重新读取；已经达到相同目标状态的重复控制请求保持幂等。状态版本可防止“运行→暂停→恢复→运行”后，先前延迟到达的暂停请求影响新一轮任务。

```powershell
$base='http://localhost:18080'
$token=Read-Host '输入当前账号登录令牌'
$videoId=[long](Read-Host '输入需要升级的视频ID')
$headers=@{Authorization="Bearer $token"; 'Idempotency-Key'=[guid]::NewGuid().ToString()}
$task=Invoke-RestMethod -Method Post -Uri "$base/api/v1/backfills/index" -Headers $headers -ContentType 'application/json' -Body (@{fragmentId=$videoId}|ConvertTo-Json)
Invoke-RestMethod -Uri "$base/api/v1/backfills/index/$($task.id)" -Headers $headers
```

任务由已有IndexWorker消费，沿用本地CPU BGE、16块一批、租约续期和有限失败重试。processedChunks/totalChunks反映实际完成的嵌入分块，不代表用户已掌握知识。

## 一致性与费用边界

V29仅新增backfill_jobs和可空任务关联，不改变旧视频状态、不自动创建任务。排队、运行、暂停和失败期间，fragments.status仍为READY，已有索引和星图继续可读。新向量在数据库写事务之外生成；完成后在同一个事务中替换索引、更新概念引用并提交任务成功状态。发布失败则整体回滚，旧索引保留。

搜索使用REPEATABLE_READ只读快照，避免多页读取恰好跨越索引切换而混入两代数据；只读事务包含本地CPU推理，不包含外部聊天或媒体请求。搜索自身仍受原有最长60秒的配置边界控制，事务兜底65秒。星图原有只读快照保持不变。并发测试验证了另一线程可提交新索引，而正在执行的搜索仍读到完整旧版本。

暂停或取消会提升租约版本，使正在计算的旧批次失去提交资格。CPU批次可能执行至下一个续租点，但旧工作线程不会覆盖取消或恢复后的新任务。恢复不删除旧知识。升级只刷新派生索引，不使每日总结失效，从而不隐式安排额外付费总结。这里不是模型重新增强或历史语义内容的付费升级。

删除原视频时任务及关联一并清理。API和工作线程沿用当前用户归属、用户锁/任务锁顺序以及失效租约检查。没有新增外部向量数据库或GPU要求。

## 迟到OCR的自动衔接（V30）

```dotenv
VISUAL_INDEX_REFRESH_ENABLED=true
```

默认启用本地衔接；工作线程还要求KNOWLEDGE_INDEX_ENABLED=true。关闭新开关会停止新事件入队及衔接消费，不删除知识，也不取消已经创建的索引任务；已创建任务仍可通过上述API暂停或取消。

视觉完成与索引发布在各自提交事务中写入visual_index_refresh持久队列，事务回滚时事件也回滚。独立轻量工作线程只检查元数据和缺失的OCR时间点，不在事务内调用模型。只有视频已有可读索引且缺少已完成OCR片段时，才复用后台索引任务进行本地BGE重建。

三种顺序都处理：视觉先完成时由首次索引直接纳入，无须重复重建；视觉后完成时排队刷新；视觉在首次索引计算期间完成时，索引发布事件会再次核对，避免丢失。索引发布后的覆盖检查会收敛，不因为自己的完成事件反复创建任务。V30迁移只增加队列表和来源字段，不为旧视频自动建任务。

任务响应origin为MANUAL或VISUAL。每个视觉完成版本使用稳定幂等键；重复事件不重复建任务。持久队列记住正在等待的任务与视觉版本：暂停、取消、失败的任务不会被旧事件重放自动覆盖或无限重启，用户仍可用新UUID显式重试。瞬时数据库错误保留待处理条目并延后30秒，服务重新启动后可继续消费。

删除视频时队列及任务一并清理。自动衔接不追加付费增强、不触发额外日总结，也不把模型画面描述当作OCR原文。现有已完成视觉结果如果没有新事件，不会在启动时进行全库扫描；需要用户显式选择升级。

## 验证与回退

```powershell
$env:MAVEN_ARGS='-o -Dtest=IndexIntegrationTest,SearchIntegrationTest,DatabaseMigrationTest,VisualIndexRefreshConfigurationTest'
& ./Server/scripts/Test-MySql.ps1
```

测试包含真实MySQL/HTTP、旧搜索与星图持续可读、OCR新增证据、暂停恢复取消、租约过期、发布事务回滚、跨用户隔离、分页、幂等并发、删除清理和无额外日总结调度。新任务流程使用受控向量夹具，既有索引/搜索测试还覆盖本地BGE实际推理，不代表云端或真实OCR服务验收。

停止新升级请求后，可先暂停/取消活动批次及独立任务，再进行应用版本回退；保留已应用的V29/V30/V31数据库迁移及已保存知识，不执行删表删列降级。旧应用没有批次调度器，不应在保留运行中批次的情况下直接回退。源码副本回滚和实际测试输出见本模块VERIFICATION.txt。
