# Android 离线复习与原事件同步

## 用户入口

设置 → 离线知识包 → 已下载专题的“离线复习”。先看题目，再主动显示已保存答案，最后选择“忘记了 / 有点难 / 记住了 / 非常熟练”。只有点击评分才写入本机队列；打开、阅读、显示答案不计为复习。

评分先在真实 Room 事务中保存，然后安排 WorkManager。离线页面不伪造在线会话；后台联网后用已有正常刷新凭据恢复真实会话。界面显示的是服务器上次调度，待同步评分不套用另一个本地 FSRS 实现，不宣称掌握程度或即时同步成功。

同步队列支持查看、使用原事件重试、明确确认后放弃本机待确认记录。放弃不会撤销可能已经保存到服务器的评分。每张卡片同版本最多一条未确认的界面评分；恢复、重试不产生新 UUID、不改评分时间。

## 数据与实例边界

- Room schema 1 → 2 使用增量迁移，保留原数据库文件、FTS、内容、原始评分；没有 destructive migration。
- 包、卡片状态、评分、撤销记录增加 `serverInstanceId`。单库的 `offline_binding` 保存原始逻辑数据库实例，即使清理全部包也保留，避免同服务地址重建数据库后数字 ID 被误用。
- 评分正文不可变；独立 `offline_review_delivery` 保存 PENDING / RETRY / BLOCKED / LEGACY 状态。已确认删除 outbox 时级联清理投递日志。
- 旧版无实例评分迁移为 LEGACY，只保留，不自动绑定或上传。重新核对并下载相同包可以绑定内容，但不会给旧评分补写实例。
- 在线身份额外核对 `/api/v1/sync/identity`，仍使用既有 Android Keystore/AES-GCM 保存。旧三字段身份显式标记 legacy，新身份没有确认实例时不会读取未知旧缓存。
- 同数字用户 ID、不同逻辑数据库的包、搜索结果和原评分队列不混入当前身份。后台 UUID 不符时保留并阻止旧评分，不重新绑定。
- 任务仅持有账号、服务地址和本机 epoch，不含访问/刷新令牌；退出统一取消下载/同步任务并清理本机数据，旧 epoch 迟到结果不能发布。

## 联网流程

每批最多32条，先查原事件回执，再拉卡片当前版本与记忆状态，最后只提交尚未确认且来源仍有效的原事件。发送 `X-FragPicker-Instance`，由服务端 V56 实例校验保护。所有回执必须完整匹配原事件、卡片版本、评分、时间和算法；缺项、重复、伪造或部分响应不视为确认。

响应完整验证后，回执、投递状态和新卡片状态在一个本机事务中发布。卡片删除、版本变化或依据失效会撤销含该卡片的已下载包及 FTS，保留原评分用于核对。旧时间快照或较低记忆 revision 不覆盖新状态，已清理包不被状态拉取复活。

即时任务要求 CONNECTED；15分钟周期任务作为重连/KEEP竞争后的补偿，系统可能延迟执行，不承诺联网即刻完成。每次另分页刷新最多64张缓存卡状态并核对来源撤销流；刷新不等于自动下载新增资源。本模块不新增模型调用、付费服务或推送。

## 设备与接口验证

原生门禁覆盖真实 SQLite 1→2 迁移、FTS、持久事件、旧版来源、重复评分、丢失提交回复后的回执恢复、错误回执、版本变化、删除、重试、退出竞态、记忆版本单调与跨数据库页面隔离。传输故障测试使用注入响应，与真实接口门禁分开记录。

```powershell
$env:ANDROID_HOME='D:/Android/Sdk'
$env:ANDROID_SERIAL='emulator-5586'
./Android/gradlew.bat -p Android --offline :app:assembleDebug :app:lintDebug :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.fragpicker.android.OfflineReviewSyncTest,com.fragpicker.android.OfflineReviewScreenTest,com.fragpicker.android.OfflineInstanceIdentityTest,com.fragpicker.android.OfflineIdentityTest,com.fragpicker.android.OfflineLibraryTest,com.fragpicker.android.OfflineDownloadTest,com.fragpicker.android.OfflineDownloadScreenTest,com.fragpicker.android.OfflineBundleTest,com.fragpicker.android.ExportStoreTest'
```

真实接口门禁启动隔离 MySQL、打包后的 JAR 与免费离线包工作器。只安装一次客户端，依次运行 WRITE → 实际 force-stop → 飞行模式且 Wi-Fi/数据关闭的 OFFLINE → 再次 force-stop → 联网 SYNC。WRITE 正常登录并通过真实 WorkManager 下载；OFFLINE 在全新进程经登录页进入本机模式、揭示答案并评分；SYNC 由正常应用启动恢复会话与调度 worker，核对原 UUID、原时间、服务器真实 FSRS/复习计数恰为一次。宿主 finally 恢复原无线设置。脚本只接受模拟器，不用于清除真实用户设备。

```powershell
$env:MAVEN_ARGS='-o -Dtest=SyncIdentityServiceTest,SyncIdentityIntegrationTest,OfflineReviewProtocolTest,OfflineReviewSyncIntegrationTest,ReviewScheduleIntegrationTest,OfflinePackageIntegrationTest,DatabaseMigrationTest,AndroidKnowledgeFixtureTest'
./Server/scripts/Test-MySql.ps1 -AndroidAuth -AndroidKnowledgeFixture -AndroidTestClass com.fragpicker.android.OfflineReviewCycleDeviceTest
```

## 本模块实际门禁结果

2026-12-23，Android 16 模拟器 `emulator-5586`：78 项原生回归全部通过，0失败/错误/跳过；真实 MySQL 八类后端检查共90项全部通过，0失败/错误/跳过。三次独立 instrumentation 的 WRITE、OFFLINE、SYNC 均为 `OK (1 test)`；两次宿主 `pidof` 均确认目标进程不存在，OFFLINE 直接断言无默认网络，SYNC 核对原事件回执和真实复习计数为1，并再次对账仍为1。测试前后网络设置同为 `airplane=0 wifi=1 mobile_data=1`。

真实下载由生产 WorkManager 与打包 JAR/私有测试 MySQL 完成，此轮选择不含图片；不把它描述为真实 OSS、OCR 或云模型质量验收。新增同步不调用模型。独立副本源码回滚和生产默认配置 APK 的最终构建另记录在本模块交付证据中。

## 回退与剩余需求

本模块源码回滚在独立工作副本验证，不对已经升级的真实 schema2 数据库执行 schema1 降级或清空。线上回退需保留兼容 schema2 的客户端；旧客户端不应强行打开高版本数据库。

视频片段缓存/离线播放、完整资源增量下载、语音和播客、其他导出格式、真实云媒体完整联调、正式评测与真实用户实验仍属于后续验收，不由本模块替代。
