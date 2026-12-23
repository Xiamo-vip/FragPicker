# Android 离线知识存储基础（Room / FTS）

## 本模块与未完成范围

已实现真实Room/SQLite数据库、FTS4本地全文检索、V55知识包校验与原子启用、私有图文资源引用计数、不可变复习事件待同步账本、来源撤销和统一退出清理。

**本模块没有离线管理页面，没有自动网络下载，没有WorkManager任务，没有离线登录入口和视频缓存。** 不把数据库测试当成“飞行模式完整可用”。后续下载器、页面、离线身份恢复和同步调度仍属于完整计划。

## 数据与接口约定

代码位于 `Android/app/src/main/java/com/fragpicker/android/feature/offline/`。

- `OfflineLibrary`是阻塞式私有存储，必须在`Dispatchers.IO`调用；主线程操作显式报错。上层按真实已登录身份与当前后端基址创建实例，不接收外部Intent传入的任意用户ID。
- 数据库按规范化后端地址和用户ID隔离；不同账号、不同服务或不同API根路径不共享库和文件。默认端口、域名大小写和末尾斜杠归一。
- `OfflineDatabase` schema version 1，导出的Room schema纳入仓库；它是新增本地库，不修改已有登录、设置或其他业务数据。未启用破坏性迁移；遇到未知版本阻止读取，不清库“修复”。未来升级必须追加迁移并测试。
- `install(receipt, manifestBytes, open)`接收**已由认证下载器取得的READY任务元数据及已下载的本地资源流**。本模块不提供任意文件导入入口，不验证凭据，也不从清单中读取URL。网络下载必须在存储锁之外完成，不能把联网HTTP读取放到`open`回调。
- 清单必须匹配任务ID、专题ID、版本、清单摘要；文档、图片的字节数、SHA-256、MIME、引用路径均验证后才发布。严格JSON读取拒绝重复字段、尾随文档、无效UTF-8、数值强制转换和无界嵌套。
- 图文保留原文、OCR、视觉描述、来源标记、时间点、笔记、概念、关系和各类卡片的原始结构。调度状态是构建时估计，不重新宣称用户已经掌握。

示例调用关系：

```kotlin
withContext(Dispatchers.IO) {
    // receipt来自当前账号的认证READY任务，streams只读取已经下载的私有临时文件。
    library.install(receipt, manifestBytes) { resource -> streams.open(resource.sha) }
    val results = library.search("瞬时变化率", packageId = receipt.packageId)
    val notes = library.rows(receipt.packageId, kind = "SEGMENT")
}
```

`OfflineLibrary`与DTO为应用内部API，不是外部SDK。

## 原子性与恢复

资源先写私有临时目录，逐个核验并同步文件，再按内容摘要发布；包、内容行、FTS、资源引用和卡片状态在一个Room事务中替换。失败不会把半个包显示为已就绪，替换失败保留旧包和旧索引。

相同摘要的已验证图片可由多个包复用，替换或删除一个包不破坏另一个包；最后一个引用移除后清理资源。相同任务重放不重复插入；缓存损坏不会作为有效图片返回。崩溃可能留下未引用文件，`recoverStorage()`和下一次安装清理孤立文件及临时目录；不依赖临时目录“存在”推断下载成功。

`revoke(packageId, revision)`持久保存撤销版本、清除相应知识与图像，阻止旧下载晚到后重新发布。只有新的、更高任务版本才可能通过该屏障；实际下载器还必须重新验证当前READY状态及处理服务端变更流，不能只靠本地版本判断来源仍有效。

普通缓存移除和来源撤销都不静默丢弃未确认的评分事件。待同步账本只保留UUID、卡片ID/版本、评分、实际时间和算法版本，不保留题目、答案、原视频文字或音频；资料不可用时由后续同步返回冲突/不可用状态供用户处理。退出账号同时清除该账本。

## 搜索与复习事件

FTS4用于候选检索，中文按汉字拆分建立索引，查询再用规范化原文子串约束；英文使用Unicode词条。索引词之间使用[SQLite标准及增强语法都支持的隐式交集](https://www.sqlite.org/fts3.html#section_3_2)，不假设设备开启了显式AND语法。查询参数绑定，不把输入当成FTS/SQL运算符。支持原文、OCR/描述、个人笔记及已存知识文本；这不是语义模型或离线AI回答，不生成缺失知识。

评分先以唯一UUID持久化再告知上层成功；相同UUID与相同内容重放返回原事件，修改评分内容会报冲突。数据库关闭重开、普通缓存移除不丢事件。只有`OFFLINE_REVIEW_SYNC_V1`的匹配成功回执（事件、卡片/版本、评分、客户端时间、算法均一致）才允许确认移除。未知算法不偷偷换默认参数；本模块不自行计算未经验证的FSRS调度。联网后的记忆状态更新与批次上传由后续同步器连接[服务端协议](OFFLINE_REVIEW_SYNC.md)。

## 退出与资源边界

已经接入现有统一退出回调。退出先改变持久epoch，关闭所有本地库，删除所有离线账号/服务的库、资源和待同步记录；旧实例不能继续读取或写入。清理失败时保留cleanupPending标记，禁止重新打开残余数据，直到清理实际成功。备份与设备迁移继续沿用应用现有排除规则；资源放于应用私有noBackup目录，无导出的Provider。

当前默认上限：5个专题包、单包64MiB、文档16MiB、图片3MiB、4096项资源、2万条内容行、每行原始JSON256KiB、全库资源256MiB、1万条未确认评分。大包不静默截断；空间不足报错并由后续空间管理页面让用户选择清理。图片同时做解码边界检查，限制最大8192像素单边及1600万像素。文本查询最多200字符、8个词组及64个索引词。

## 依赖与验证

锁定 [Room 2.8.5](https://developer.android.com/jetpack/androidx/releases/room)、[KSP 2.3.16](https://github.com/google/ksp/releases/tag/2.3.16)，使用Room Gradle插件导出schema。FTS遵循[Android实体与全文索引说明](https://developer.android.com/training/data-storage/room/defining-data)，保留既有Kotlin、Compose、applicationId和数据。

```powershell
$env:ANDROID_HOME='D:/Android/Sdk'
$env:ANDROID_SERIAL='emulator-5586'
./Android/gradlew.bat -p Android --offline :app:assembleDebug :app:lintDebug :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.fragpicker.android.OfflineBundleTest,com.fragpicker.android.OfflineLibraryTest,com.fragpicker.android.ExportStoreTest'
```

测试使用模拟器上的真实Room/FTS/私有文件，不用内存Map代替数据库。静态图文夹具来自隔离MySQL与本地OSS SDK契约服务，不是生产用户数据；另有服务端输出兼容性、中文全文、数据库重开、独立instrumentation写入后由adb强制结束目标进程并在新进程读回、损坏/中断、事务失败、共享资源、撤销、评分回执、并发、未知schema和统一退出测试。外部云端、完整下载管理和飞行模式UI均不由这些测试代替。
