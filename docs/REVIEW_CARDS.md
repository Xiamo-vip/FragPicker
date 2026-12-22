# 核心学习闭环：来源绑定的复习卡片

本模块交付用户主动创建的问答卡后端，使用原有账号、知识片段和 MySQL，不调用模型或新增收费服务。卡片创建、读取、修改、删除和分页可独立运行。后续 [六题型审核保存](REVIEW_TYPED_CARDS.md) 已接通，并保留既有手工问答接口。[Android 生成确认/草稿审核](REVIEW_GENERATION_ANDROID.md) 已接通；[每日三分钟回顾](DAILY_RECAP.md) 已接通；费曼复述仍待后续模块；不将此接口视为完整复习系统验收。

## 数据与来源

- V38 仅新增 `review_cards`、`review_card_evidence`，不修改旧视频、片段或聊天，不自动生成历史卡片。先备份数据库，再由 Flyway 顺序升级，禁止清空历史表。
- 卡片始终绑定当前账号自己的知识片段及视频，返回 `fragmentId`、`segmentId`、`startMs`、`endMs`；客户端可复用已有时间定位播放入口。图片、视频 URL 不作为卡片永久来源。
- 创建时从当前原始转写与有效 OCR 读取快照，而非将旧片段摘录冒充当前来源。最多保存区间内 32 条转写和 60 个 OCR 帧，每条最多 1000 字，返回 `truncated`；这不是整段或全视频的穷尽证明。OCR 的时间是画面点，不是虚构的语音时长。
- 来源状态 `CURRENT` 只证明快照所对应完整原文与时间仍一致；`STALE` 表示有来源变化、失败或缺失，保留快照供核对；`NO_EVIDENCE` 表示没有捕获到原始依据，允许用户保留手工卡片，不生成假证据。
- 问答标记为 `kind=QUESTION_ANSWER`、`origin=USER`，`semanticSupport=NOT_ASSESSED`。来源仍有效不代表用户答案正确，不代表已经掌握知识。
- 编辑问答不改写原始来源快照；来源失效后也不会静默刷新或“洗成有效”。手工卡列表不加载来源全文；六题型卡可带单条已审核的有界来源摘录，详情返回证据快照有效性。

## API

全部接口使用既有 Bearer 登录身份及 `/api/v1`，不接受调用方指定账号。成功响应 `Cache-Control: no-store`。

| 方法与路径 | 输入/行为 |
| --- | --- |
| `POST /reviews/cards` | `segmentId`、客户端生成的标准 UUID `requestId`、`question`、`answer`；首次 201，等价重试 200 |
| `GET /reviews/cards?limit=20&before=123&segmentId=456` | 参数均可选；limit 1–50，倒序主键游标，`nextBefore=null` 表示结束；不返回已删除卡片 |
| `GET /reviews/cards/{id}` | 卡片、证据快照、有效性及非语义支持声明 |
| `PUT /reviews/cards/{id}` | `revision`、完整 `question`、`answer`；成功版本加一 |
| `DELETE /reviews/cards/{id}?revision=1` | 204，已删除卡片的重复删除仍 204；版本不符 409 |

创建返回 `{detail:{card,evidence,evidenceStatus,semanticSupport,evidenceScope},reused}`；详情和编辑直接返回 `detail` 内容。`card` 包含稳定 ID、来源时间、问答、版本、类型、来源标记与 UTC 创建/更新时间；不泄露账号 ID、请求体快照、来源哈希、私有对象键或凭据。

问题去首尾空白后 1–500 Unicode 字符，答案 1–2000 字符，拒绝 NUL 和非法代理字符。JSON 的片段 ID 与版本必须是真正整数，不截断小数，也不接受数字字符串或超出 Long 范围的值。编辑必须携带有效版本；旧版本即使内容相同也返回 409，避免掩盖并发修改。

同一账号的同一 `requestId` 与原始规范化创建内容绑定，避免网络重试重复创建。卡片编辑后，原创建请求的重试返回当前卡片，不覆盖编辑；复用请求 ID 提交不同内容返回 409。不同账号的请求 ID 互不影响。

删除立即擦除问答、原始创建内容与证据，保留最小请求 ID 墓碑，避免迟到的创建重试复活卡片；此时旧创建请求返回 `REVIEW_CARD_DELETED`。用户主动重新创建使用新 UUID。源片段、视频或账号删除时，关联卡片、证据和墓碑通过外键级联清理。删除原卡片不会删除用户原视频或片段笔记。

并发写入遵循既有账号行锁；创建与来源快照在同一事务内提交。数据库复合外键再次限制跨账号/跨视频关联，不能仅依赖 UI 过滤。读取其他账号的卡片或从其他账号片段创建统一返回 404。

## 可运行验证

在仓库根目录启动隔离 MySQL 测试，不连接当前业务数据库，也不需要云端凭据：

```powershell
$env:MAVEN_ARGS='-o -Dtest=ReviewCardValidationTest,ReviewCardIntegrationTest,DatabaseMigrationTest'
& ./Server/scripts/Test-MySql.ps1
```

真实 HTTP 测试使用临时端口、注册/登录后的令牌，验证创建/重试、编辑、删除、鉴权与跨账号隔离。其他数据库测试覆盖并发创建、事务失败回滚、来源尾部变化、OCR 长时间点、分页、墓碑与删除清理。问答内容是人工测试夹具，测试结果不代表 AI 出题质量、FSRS 正确性或学习效果实验。

部署回滚不能简单删除已执行的迁移脚本，也不能将源码回滚等同于数据库降级。需要回退服务时保留 V38 表和 Flyway 历史，使用备份及经演练的恢复流程；本模块的源码回滚脚本仅在独立文件副本验证，不处理生产数据。

## 评分与记忆调度

费曼式复述已增加[只读来源预览与证据反馈协议](FEYNMAN_RECALL.md)，尚待费用受控的异步反馈执行与 Android 文字/语音入口；不以逐字锚点校验冒充语义正确性或自动评分。

已增加 [FSRS 评分、到期队列与版本化记录](REVIEW_SCHEDULING.md)。编辑问答会开始新的学习周期但保留旧版本评分历史；删除卡片同时清理评分与调度。Android 手工制卡、复习评分页面已接入，并已通过真实隔离 API/MySQL 设备验证；卡片列表、编辑和删除页面已接入；编辑需提交当前版本，开始新的学习周期但保留旧评分历史，删除需二次确认并保留原视频和笔记。AI 出题任务和逐题审核保存 API 已接入，[Android 出题确认/审核页面](REVIEW_GENERATION_ANDROID.md) 已接通，真实外部出题质量与学习效果验收仍未完成。
