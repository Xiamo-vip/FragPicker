# 离线主动复习：上传、收据与状态对账

## 已交付与后续衔接

本模块交付后端 `/api/v1/sync/reviews` 协议、逐事件独立提交、与在线评分共用的唯一事件账本、迟到 FSRS 重算、收据查找及卡片删除／版本／记忆状态对账。没有另建一套调度算法，也没有清理既有复习历史或引入数据库迁移、模型调用、推送和云端付费能力。

这是完整离线知识包的同步基础，不等于专题下载、Room/FTS、WorkManager、飞行模式阅读／播放／复习 UI 已交付。那些能力需要在客户端独立实现并做飞行模式验收。视频导出见 [ANDROID_EXPORTS.md](ANDROID_EXPORTS.md)，现有评分与固定 FSRS 配置见 [REVIEW_SCHEDULING.md](REVIEW_SCHEDULING.md)。

## 版本与有界输入

固定 `version=OFFLINE_REVIEW_SYNC_V1`；客户端只发送当前登录账号的业务对象，任何 `userId`、`owner` 或未知字段均拒绝。JSON 重复键、字符串化数字、小数 ID、布尔值、溢出、null、缺字段、重复事件／查找 ID、尾随第二份 JSON 和不支持的协议版本均不会被默默修正。

- 一批最多 32 条事件，一次状态／收据查询最多 64 项，均非空。
- 每个事件独立绑定标准小写 UUID、64 位卡片 ID、卡片版本、四种评分之一、用户报告的复习时间和算法版本。
- 必须提供 `reviewedAt`，UTC `Z` 时间，可精确表示到毫秒；不默默丢弃纳秒，不用上传时间替代断网时的评分时间。服务端仍检查不得早于该题目版本更新时间，不得超过当前时间五分钟。
- `algorithmVersion=JAVA_FSRS_1.0.0_DEFAULT_V1`。不同版本逐项报告冲突，不私自升级、改参数或写入评分。
- 流式读取器在第 33／65 项开始时停止解析，不先把整份无界数组建成对象树；标量长度与字段数量也受协议约束。数据库单版本最多 10000 条评分的既有上限保留。

## 1. 批量上传

`POST /api/v1/sync/reviews`：

```json
{
  "version": "OFFLINE_REVIEW_SYNC_V1",
  "events": [{
    "eventId": "12345678-1234-4234-8234-123456789abc",
    "cardId": 3000000001,
    "cardRevision": 1,
    "rating": "GOOD",
    "reviewedAt": "2026-12-23T08:00:00.123Z",
    "algorithmVersion": "JAVA_FSRS_1.0.0_DEFAULT_V1"
  }]
}
```

示例 ID／时间用于说明格式，实际发送本机已保存且归属当前账号的卡片与用户评分。整份结构先验证，结构错误返回 400 且不会先提交前半份事件。结构有效后，按原输入顺序逐项处理；一项业务冲突或数据库失败不会替其他已成功的项撤销提交。HTTP 200 不表示每一项成功，必须检查每项结果。

| `results[].status` | `acknowledged` | `retryable` | 含义 |
|---|---|---|---|
| `APPLIED` | true | false | 本次实际提交了一次评分 |
| `REUSED` | true | false | 同一 UUID／卡片／版本／评分／时间已提交，不再计数 |
| `CONFLICT` | false | false | 绑定变化、题目版本变化、算法版本变化或单题历史上限，需要显式处理 |
| `UNAVAILABLE` | false | false | 卡片已删除、源已删除、未知或非本人对象，统一表现 |
| `INVALID` | false | false | 复习时间等业务输入无效，不擅自换成服务器时间 |
| `RETRYABLE` | false | true | 本次未确认成功；保留原事件并稍后核对／重试，响应不泄露 SQL 或内部异常 |

每项回显 `eventId`、`cardId`。只对已确认提交的项提供 `receipt`：服务端事件 ID、卡片版本、评分、归一后的复习时间、原客户端时间、接收时间、算法版本及当前重放顺序号。客户端必须核对回执与原持久化事件的完整绑定后才出队，不能仅凭 HTTP 200 或 UUID 相同就删掉待上传记录。

`sequenceNo` 是可随迟到重算改变的派生顺序，不是不可变请求身份。返回的 `snapshot` 是整批处理后的只读一致视图；同一卡片多次评分时不要把第一项收据误当成最终记忆状态。其他设备在响应后仍可能继续修改，客户端需在下一次同步刷新。

批量编排显式使用 `NOT_SUPPORTED` 暂停可能存在的外层事务，每个已有 `ReviewScheduleService.submit` 代理调用独立提交或回滚后才确认。事务传播语义参照 [Spring 6.2.19 Propagation](https://docs.spring.io/spring-framework/docs/6.2.19/javadoc-api/org/springframework/transaction/annotation/Propagation.html)；实际 MySQL 测试覆盖外层回滚不能撤回已确认事件、单项 SQL 故障与整批原请求重试。

同一账号的在线／离线事件共用 `review_events(user_id,event_id)` 唯一约束和账号行锁。迟到事件继续按既有 `(reviewed_at,event_id)` 重放当前题目版本，不增加第二套计数，也不把旧题目的成绩挪到新题目。

## 2. 结果未知时查收据

`POST /api/v1/sync/reviews/receipts`，正文为：

```json
{"version":"OFFLINE_REVIEW_SYNC_V1","eventIds":["12345678-1234-4234-8234-123456789abc"]}
```

逐项返回 `APPLIED + receipt` 或 `UNKNOWN + null`，保持输入顺序，只查询本人记录。未知、他人 UUID、已随资料删除而清理的 UUID 均为 `UNKNOWN`。**UNKNOWN 不证明从未提交过**；需要结合卡片状态决定是否继续重试，不能自动换新 UUID 来重复计数。

账号失效或查询失败时不返回伪造确认。传输中断也可能发生在服务器已经提交之后，原 UUID／原正文重试依旧是必要的不变式。

## 3. 卡片状态与删除对账

`POST /api/v1/sync/reviews/state`：

```json
{"version":"OFFLINE_REVIEW_SYNC_V1","cardIds":[3000000001,3000000002]}
```

响应包含 `asOf` 与每张卡片：

- `AVAILABLE`：当前 `cardRevision`、`evidenceStatus` 和 `memory`。记忆状态沿用当前 FSRS 版本和 `MODEL_ESTIMATE_NOT_MASTERY` 解释，不宣称真实掌握度。
- 题目修改后新版本没有评分，返回 `NEW`／次数 0；历史已成功的旧事件仍可核对收据。尚未提交的旧版本事件返回冲突，不自动重绑。
- 算法／配置无法读取时，卡片仍为 `AVAILABLE`，但 `memory=null`、`stateErrorCode=REVIEW_SCHEDULER_VERSION`，不把旧状态伪装成当前调度。
- `UNAVAILABLE`：版本、证据状态和 memory 均为 null，不区分未知、已删或他人卡片，客户端应清理该卡片的离线内容和派生搜索记录；不能由上传动作复活资料。

状态与收据查询使用只读可重复读事务，不创建任何评分、卡片或调度行。状态响应没有题面／答案／原文／私有媒体地址或调度内部 JSON；完整内容更新由后续专题包版本机制负责。读取正常缺失／版本不匹配状态时不通过抛出并吞掉内层事务异常来分类，避免把整个只读快照意外标记为 rollback-only。

## 客户端必须保持的同步规则

1. 用户评分时先在账号／后端隔离的本地事务中保存原 UUID、卡片版本、评分、时间和算法版本，再安排联网上传。
2. 登录恢复、工作器重启、网络断开不会自动修改事件内容。只对完整回执相符且确认成功的项出队。
3. `RETRYABLE` 使用原 UUID／正文重试；冲突和无效项保留可解释状态，不自动改时间、改题目版本或改 UUID。
4. 先核对服务端状态再更新本地卡片；版本变化时更新内容，`UNAVAILABLE` 清理本地资料。已删除资料不会因旧 outbox 重新生成。
5. 状态查询、批量评分与专题包更新是不同操作；不能把收到新调度说成已下载新正文。退出账号必须清理对应离线内容和 outbox；该客户端实现尚待后续模块验证。

## 验证命令

```powershell
$env:MAVEN_ARGS='-o -Dtest=OfflineReviewProtocolTest,OfflineReviewSyncIntegrationTest,FsrsEngineTest,ReviewScheduleIntegrationTest,ReviewCardIntegrationTest,ReviewCardValidationTest,DatabaseMigrationTest'
./Server/scripts/Test-MySql.ps1
```

测试使用隔离真实 MySQL、实际 Java FSRS、实际鉴权 HTTP；涵盖顺序／乱序／在线与离线交错、同毫秒 UUID 顺序、并发去重、部分提交失败、原样重放、版本冲突、删除、只读对账、跨账号隔离、长 ID、严格输入与零模型费用。合成评分时间不是实际参与者学习行为，不用这些结果宣称学习效果。

```powershell
$env:ANDROID_HOME='D:/Android/Sdk'
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
$env:ANDROID_SERIAL='emulator-5586'
$env:MAVEN_ARGS='-o -Dtest=OfflineReviewProtocolTest,OfflineReviewSyncIntegrationTest,ReviewScheduleIntegrationTest,AndroidKnowledgeFixtureTest'
./Server/scripts/Test-MySql.ps1 -AndroidAuth -AndroidKnowledgeFixture -AndroidTestClass com.fragpicker.android.OfflineReviewSyncApiDeviceIntegrationTest
```

该设备门禁使用打包后的真实后端、SDK、账号鉴权、MySQL 与 FSRS；验证正常在线评分和迟到批次共用同一账本、重建后原请求重放、卡片修改／删除对账、零模型用量。它不是 Room／WorkManager 或飞行模式 UI 验收，不用 API 联调替代完整离线包交付。

## 专题知识快照

参见 [专题离线知识包后端](OFFLINE_PACKAGES.md)。知识包中的调度状态是构建时快照；评分继续复用本协议的唯一事件账本。Room、WorkManager 和飞行模式闭环另行交付。

## 数据库实例绑定

V56 起新增可选 `X-FragPicker-Instance` 请求头和认证的 `/api/v1/sync/identity`，并在每条评分提交事务内核对逻辑数据库实例。原不带头的客户端保持兼容但没有此项保护；新客户端应持久保存下载来源实例，遇到 `SYNC_INSTANCE_CHANGED` 保留原事件而不是自动重绑。协议与迁移要求见 [实例绑定说明](SYNC_INSTANCE_IDENTITY.md)。
