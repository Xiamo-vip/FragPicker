# 核心主动复习：FSRS 调度与评分事件

本模块提供复习评分、到期队列、持久记忆状态、复习记录和迟到事件重算，建立在已有来源绑定的手工问答卡之上。用户反馈映射为 `AGAIN`（忘记了）、`HARD`（有点难）、`GOOD`（记住了）、`EASY`（非常熟练）。不自动代替用户评分，不推送通知，不调用模型或云端付费服务。

**交付边界：**这是后端学习调度模块。AI 出题任务、[多题型审核保存与复习](REVIEW_TYPED_CARDS.md) 已接通；[Android 出题审核页面](REVIEW_GENERATION_ANDROID.md) 已接通；[每日三分钟回顾](DAILY_RECAP.md) 已接通；离线评分的[批量上传、收据核对与卡片状态对账](OFFLINE_REVIEW_SYNC.md)已接通；专题包下载及 Android 飞行模式能力仍需独立交付，不能把后端事件去重和迟到重算当成完整离线使用已经完成。

## 固定算法版本

- Maven Central 依赖 `io.github.open-spaced-repetition:fsrs:1.0.0`，不复制或自行近似实现 FSRS 公式。
- 上游：[java-fsrs v1.0.0](https://github.com/open-spaced-repetition/java-fsrs/tree/v1.0.0)，固定提交 `c561ee6c56239b621a0a45b16a6c2e688441eae5`。MIT 许可随应用资源打包于 `META-INF/licenses/java-fsrs-LICENSE.txt`。
- 本地算法标识 `JAVA_FSRS_1.0.0_DEFAULT_V1`。使用该版本默认的 21 个权重、目标保留率 0.9、学习步骤 1/10 分钟、重学步骤 10 分钟、最大间隔 36500 天；关闭 fuzzing，确保相同事件得到相同结果。不使用未经样本验证的个人优化参数。
- 完整 scheduler 配置、算法版本、派生 Card JSON 与规范化状态均持久保存。版本或配置不匹配返回 409 `REVIEW_SCHEDULER_VERSION`，不悄悄用新算法改写旧记录。
- 上游内部卡片 ID 是 int，本项目 ID 是 Long；适配器使用独立内部标识 0，项目 ID 始终保留为 64 位，不截断数据库主键。
- `stability`、`difficulty` 是模型状态，不是实测掌握度；所有状态都带 `interpretation=MODEL_ESTIMATE_NOT_MASTERY`。目标保留率 0.9 不是系统实测准确率或用户已掌握 90% 的声明。

## 数据与学习周期

V39 只增加 `review_events`、`review_states`，不批量评分、不生成历史学习行为。没有评分记录的卡片返回 `NEW`、复习次数 0、稳定度和难度 null，立即进入应用内到期队列；读取不会凭空创建复习记录。

每次成功评分同时提交事件和状态，记录稳定度、难度、学习/复习/重学阶段、步骤、复习次数、遗忘次数、上次和下次时间、算法/参数版本。新评分与旧状态按现有账号行锁串行提交，不存在“事件已计数、调度未更新”的半成功状态。

问答修改会开始新的卡片版本学习周期：保留旧版本评分历史，清除当前调度，使新问题重新到期；新版本只重算本版本记录，不把旧问题成绩当成新问题的记忆状态。旧成功请求的重试只返回收据与当前状态，不重新计数；未成功提交的旧版本评分返回 409 `REVIEW_CARD_CHANGED`，由客户端显式处理。

卡片删除会清理评分和记忆状态，保留既有最小创建墓碑；再次评分返回 404。片段、视频和账号删除由复合外键级联清理。数据库同时防止跨账号卡片和学习数据关联。

## API

沿用当前用户 Bearer 身份，成功响应 `Cache-Control: no-store`，模型不能指定账号或直接评分。

| 方法和路径 | 行为 |
| --- | --- |
| `POST /api/v1/reviews/cards/{id}/events` | `{eventId,cardRevision,rating,reviewedAt?}`；首次 201，等价重试 200 |
| `GET /api/v1/reviews/cards/{id}/state` | 当前问题版本的状态、计数和下次复习时间 |
| `GET /api/v1/reviews/cards/{id}/events?limit=20&before=123` | 所有问题版本的评分历史，按接收 ID 倒序，limit 1–50；`nextBefore` 游标 |
| `GET /api/v1/reviews/due?limit=20` | 本人已到期卡片和当前状态，不加载全部证据原文 |

创建请求的 `eventId` 必须是客户端预先生成并持久保存的标准 UUID；`cardRevision` 必须是卡片当前版本的 JSON 整数，拒绝小数/字符串/溢出；rating 必须为上述四种值。来源卡片、原文和视频时间通过既有卡片详情接口取得，播放复用原有片段定位能力。

`reviewedAt` 省略时使用服务端接收时间；提供时必须为 UTC 可解析时间，规范到毫秒，不得早于本问题版本更新时间，也不得超过服务端当前时间五分钟。未来容差仅用于轻微时钟偏差，不伪造学习时长；不记录或推断用户观看时长。所有时间保存为 UTC，Android 按用户时区显示。

到期队列按到期时间、卡片 ID 升序分页。第一页返回 `asOf`，后续原样携带 `asOf`、`nextAfterDue` 对应的 `afterDue`、`nextAfterId` 对应的 `afterId`；两个游标必须同时提供。`asOf` 不得晚于当前时间或早于七天前。跨请求发生真实评分/删除时队列会变动，不是不可变快照；客户端结束一轮后应刷新第一页。

## 去重、迟到与重算

事件 UUID 在当前账号内唯一。同一 UUID 必须对应相同卡片、问题版本、评分和显式客户端时间；不同内容返回 409 `REVIEW_EVENT_CHANGED`。不带客户端时间的网络重试保持第一次服务端评分时间，不因重试变成新复习。

正常顺序到达只追加一次 FSRS 运算；迟到事件按 `(reviewed_at,event_id)` 排序重放当前问题版本，重新计算各事件的派生状态、顺序号和当前调度。同一毫秒使用规范化 UUID 的二进制顺序确定次序，因此到达顺序不影响结果。原始评分、客户端时间和接收时间不被改写；`after` 是该事件在当前排序中的派生状态，`current` 是当前最终状态，二者可能不同。历史按接收顺序展示，`sequenceNo` 表示算法重放顺序。

单个问题版本最多处理 10000 条评分，达到后返回 429 `REVIEW_HISTORY_LIMIT`，防止无限重放耗尽普通 CPU 服务器。应用界面应保留用户未成功提交的事件，明确展示冲突和失败，不悄悄改 UUID 后重复计数。

## 验证

```powershell
$env:MAVEN_ARGS='-o -Dtest=FsrsEngineTest,ReviewScheduleIntegrationTest,ReviewCardIntegrationTest,ReviewCardValidationTest,DatabaseMigrationTest'
& ./Server/scripts/Test-MySql.ps1
```

测试使用真实隔离 MySQL、实际 HTTP 注册/登录和 Java FSRS 库，外部模型/OSS/转写不参与。覆盖上游参考间隔/记忆状态、序列化恢复、四种评分、顺序/乱序/同毫秒重放、并发去重、问题版本周期、回滚、权限、长 ID、分页和删除清理。上游原始测试可独立对 Maven 1.0.0 JAR 执行，测试日志与本模块业务验证分开保存。

测试夹具不是实际用户学习记录，算法一致性通过不代表已经证明学习效果。完整比赛评测与真实用户实验仍需执行。

回退服务不能等同于数据库降级：保留已执行迁移与数据库备份，禁止直接移除 V39 历史；源码回滚只在独立副本演练。

## Android 真实后端复习闭环验证

已接入视频详情片段笔记的手工制卡入口，以及设置中的主动复习页面。使用以下命令运行隔离 MySQL、真实 Java API、本地 BGE 与 Android16 模拟器；不使用当前业务数据库，不启用云端模型或 OSS：

```powershell
$env:MAVEN_ARGS='-o -Dtest=AndroidKnowledgeFixtureTest,ReviewScheduleIntegrationTest,ReviewCardIntegrationTest'
& ./Server/scripts/Test-MySql.ps1 -AndroidAuth -AndroidKnowledgeFixture -AndroidTestClass com.fragpicker.android.ReviewDeviceIntegrationTest
```

设备测试从实际登录开始，通过真实 API 保存一个来源片段，在真实详情页面制作问答卡，检查服务端卡片与来源 ID；进入主动复习，先回忆再揭示答案，评分后读取持久状态验证 GOOD 的首次十分钟调度。重复提交同一真实事件确认只计一次，活动重建后仍无到期卡，跨账号读取返回404，模型用量保持0。

教学原文是隔离数据库的固定夹具，不是抓取的真实视频或学习效果证明。原视频详情导航实际执行，但此夹具没有可播放私有媒体；不将导航成功冒充 OSS 播放成功。题目来自手工输入，不代表 AI 出题已经完成。[每日回顾](DAILY_RECAP.md) 已接通；[费曼复述的证据预览/反馈协议](FEYNMAN_RECALL.md) 已实现，其受控执行与 Android 入口另见 [FEYNMAN_ANDROID.md](FEYNMAN_ANDROID.md)；新增离线评分同步接口见 [OFFLINE_REVIEW_SYNC.md](OFFLINE_REVIEW_SYNC.md)，离线专题包、飞行模式客户端及真实用户实验仍需独立验收。
