# Android 专题离线下载与图文阅读

## 当前交付

设置 → 离线知识包，选择已有专题、是否包含图片和网络条件，先预览再确认生成。预览不创建任务；确认持久化唯一请求号后交给 WorkManager。后台使用正常账号认证访问现有 `/api/v1/offline-packages`，不把令牌放进工作参数。

支持任务进度、暂停、继续、失败重试、取消、本机缓存清理、下载记录清理；已安装包可以全文搜索原文、OCR、个人笔记并阅读图片与卡片。卡片可在独立的 [离线复习流程](ANDROID_OFFLINE_REVIEWS.md) 中主动评分并同步。原视频按钮明确为联网操作，不把图文缓存描述为视频缓存。

## 下载与恢复

- 默认仅不计费网络（通常为 Wi-Fi），用户可选择任何已连接网络。WorkManager 网络约束不保证一定由 Wi-Fi 承载。
- 请求号、任务代次、服务端包 ID、网络选择和进度保存在私有持久日志。重启沿用同一提交号，不重复创建包。
- 每账号最多五个活动或暂停任务，保留最多二十条任务元数据。资源上限沿用单包 64MiB、单资源 16MiB 和离线库自身限制，不静默截断。
- 资源按强 ETag、大小、MIME、完整 SHA256 校验；断点以已落盘字节为准。Range 响应必须是精确后缀；服务端忽略 Range 返回 200 时丢弃前缀，从零开始，不拼接整文件。
- 下载在离线库锁外进行，全部资源有效后才用本地流事务安装。中断不暴露半包。同账号已校验资源可复用，其他账号与服务地址隔离。
- 暂停保留临时文件；继续更换执行代次。取消、退出先使旧执行令牌失效，再取消 WorkManager，迟到的数据块或安装不能重新激活任务。
- “取消下载”只取消本机传输，不取消服务端已生成的免费快照；服务端继续按自身保留期管理。清除下载记录不删除已完成的知识包与待同步评分；清理某个知识包不删除云端资料。

## 来源撤销与账号切换

进入页面、手动核对以及最终安装前读取增量撤销流，应用撤销后才提交游标。原始资料变化导致的 INVALIDATED、CANCELLED、FAILED 会撤销对应本机内容与搜索索引；下载链接 EXPIRED 不等于撤销用户已下载的有效快照。独立复习工作器还会周期核对实例与撤销来源；离线阅读始终展示快照状态，不假装已经联网核对。

最终安装与账号退出通过现有认证互斥串行化。统一退出先清理下载日志/临时文件，再清理离线数据库和其他缓存；旧实例受持久 epoch 约束。下载日志不保存证据正文、密码或 bearer，私有缓存不随设备备份迁移。

## 当前尚未覆盖的最终需求

本模块不是全部离线验收：用户选择的视频片段缓存/播放、自动增量资源更新仍需后续模块。离线评分界面与批次同步另见独立复习模块。实时 AI 不离线运行。阅读卡片不修改学习调度，不伪造同步成功。

## 验证

原生测试使用模拟器真实 Room、FTS、私有文件与持久日志；引擎故障测试注入传输，验证断点、Range 重启、损坏、源变更和代次隔离。页面测试验证无在线会话时阅读已安装图文；这不等价于断网冷启动整个应用。

```powershell
$env:ANDROID_HOME='D:/Android/Sdk'
$env:ANDROID_SERIAL='emulator-5586'
./Android/gradlew.bat -p Android --offline :app:assembleDebug :app:lintDebug :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.fragpicker.android.OfflineDownloadTest,com.fragpicker.android.OfflineDownloadScreenTest,com.fragpicker.android.OfflineBundleTest,com.fragpicker.android.OfflineLibraryTest,com.fragpicker.android.ExportStoreTest'
```

真实客户端门禁运行打包 JAR、独立 MySQL、正常认证、WorkManager 和 HTTP 下载，再修改源笔记核对本机撤销。资源服务为本机确定性 OSS SDK 契约服务，不代表真实 OSS 云联调；新增下载不调用模型。

```powershell
$env:MAVEN_ARGS='-o -Dtest=OfflinePackageProtocolTest,OfflinePackageRangesTest,OfflinePackageCodecTest,OfflinePackageIntegrationTest,AndroidKnowledgeFixtureTest'
./Server/scripts/Test-MySql.ps1 -AndroidAuth -AndroidKnowledgeFixture -AndroidTestClass com.fragpicker.android.OfflineDownloadDeviceIntegrationTest
```

依赖锁定 WorkManager 2.12.0；[Android 官方说明](https://developer.android.com/jetpack/androidx/releases/work)。Room 数据模型和退出边界参见 [离线存储](ANDROID_OFFLINE_STORAGE.md)，服务端契约参见 [离线包](OFFLINE_PACKAGES.md)。

本模块验收结果：55 项原生存储/下载/页面检查、48 项本次后端门禁和 1 项真实 WorkManager 客户端链路均通过，无失败或跳过。后端门禁仅统计本次明确执行的五个测试类，不把 target 中历史 surefire 报告混入。完整飞行模式验收仍未完成。

断网冷启动身份与明确的本机阅读入口现已由 [离线身份模块](ANDROID_OFFLINE_ENTRY.md) 接入；该入口不代表服务器登录，不启动在线下载或来源核对。离线评分同步另见独立复习模块，视频缓存仍待完成。
