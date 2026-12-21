# 不打断旧知识访问的索引升级

## 当前范围

本模块实现指定单条已完成视频的本地索引重建后端，作为知识库升级中心及迟到OCR升级的运行基础。每次提交只处理用户明确指定的资料，服务器不扫描历史内容、不新增付费模型调用，不重新解析视频或转写。Android升级中心、日期/专题批量选择以及视觉完成事件的自动衔接仍由后续模块实现；这里不把这些入口描述为已完成。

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

## 验证与回退

```powershell
$env:MAVEN_ARGS='-o -Dtest=IndexIntegrationTest,SearchIntegrationTest,DatabaseMigrationTest'
& ./Server/scripts/Test-MySql.ps1
```

测试包含真实MySQL/HTTP、旧搜索与星图持续可读、OCR新增证据、暂停恢复取消、租约过期、发布事务回滚、跨用户隔离、分页、幂等并发、删除清理和无额外日总结调度。新任务流程使用受控向量夹具，既有索引/搜索测试还覆盖本地BGE实际推理，不代表云端或真实OCR服务验收。

停止新升级请求后，可先暂停/取消活动任务，再进行应用版本回退；保留V29数据库迁移及已保存知识，不执行删列降级。源码副本回滚和实际测试输出见本模块VERIFICATION.txt。
