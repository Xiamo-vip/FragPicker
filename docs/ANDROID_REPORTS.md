# Android 知识成长报告

## 入口与范围

设置 → 知识成长报告。保留现有五项导航、主题、登录、复习、历史和投喂入口。复用 [成长事实层](GROWTH_FACTS.md) 和 [持久周期报告](PERIODIC_REPORTS.md)，不增加星图装饰。

- 周／月／年历史分别倒序分页，每页最多20条。
- 输入周期内任一天（`YYYY-MM-DD`），先只读查询规范化窗口及当前版本；不自动创建报告。
- 用户核对起止日期、期望版本后，独立确认生成／重建。免费统计不调用模型。
- 排队／运行中的任务可另行确认取消；取消后自动发现不会重新启用，用户仍可重新确认重建。
- 任务状态仅在页面前台每3秒读取，每个选中任务每轮最多100次；之后可手动刷新。退出页面／账号或后台时取消请求；回到前台重新核对，不复用旧事实。

## 展示与统计含义

报告展示真实保留记录中的收藏、知识片段、复习评分／卡片／视频、四档自评、用户自报实践完成／重新打开、活跃天数和周期内最长连续天数。逐日列表显示有记录的日期，零活动不虚构为学习行为。

两个比例分别表示“当期收藏且当期复习过的视频／当期收藏视频”和“相同资源重复提交／提交请求”，分母为零显示“暂无分母”。它们不是观看比例、掌握率或语义知识重复率。

复习评分最多的视频可打开原视频；这些不是最常观看的视频。时间戳和周期边界均按北京时间展示。当前周期明确标注尚未结束，统计基于当前保留记录，不是终身累计。

只有 `CURRENT` 且响应通过协议、范围、版本、计数、逐日汇总和引用校验时展示事实。`STALE`、损坏、未完成、离线或读取失败都隐藏旧数字，不把旧缓存或零当作新报告。实时核对由服务端负责；客户端校验不替代用户归属和数据库一致性检查。

观看时长、视频打开、最常观看、历史复习完成率、客观掌握度和历史兴趣变化仍缺少相应数据来源；页面明确说明，不从视频长度或评分次数推算。免费统计模块不调用模型；另已接入独立确认的 [AI 报告解读与恢复](ANDROID_REPORT_ANALYSIS.md)。海报和完整知识时间线仍待实现。

## 持久请求与错误恢复

`ReportStore` 以服务器和账号分区保存不可变请求。生成保存UUID、明确日期、规范化窗口和期望版本；取消保存报告ID和原版本。HTTP之前必须同步写入成功。客户端不添加模型指定的用户ID。

- 应答丢失、断网、进程／页面重建只读恢复，不自动重发。
- 用户明确重试复用同一UUID和原正文，不自动更新版本或另建窗口。
- 请求冲突保留原记录，先刷新核对。服务端回执可能对应旧操作，当前报告版本可能更高；客户端分别验证二者。
- 本机记录损坏时阻止新写入，但允许读取已有报告。仅在用户确认后清除本机记录；清除不撤销服务器任务。
- 成功响应验证通过后才清除记录。退出账号使用实际统一退出回调清除全部报告待确认记录。
- 后台工作器关闭时明确显示任务等待恢复，不声称正在生成；读取已有报告不依赖工作器开启。

## 验证

```powershell
$env:ANDROID_HOME='D:/Android/Sdk'
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
$env:ANDROID_SERIAL='emulator-5586' # 替换为实际设备
& ./Android/gradlew.bat -p Android --offline :app:assembleDebug :app:lintDebug :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.fragpicker.android.ReportClientTest,com.fragpicker.android.ReportStoreTest,com.fragpicker.android.ReportScreenTest,com.fragpicker.android.ActionStoreTest,com.fragpicker.android.NavigationTest'
```

组件门禁运行真实Compose、私有存储和协程；固定JSON只验证协议与UI行为，不证明云端模型质量。

```powershell
$env:MAVEN_ARGS='-o -Dtest=PeriodicReportCoreTest,PeriodicReportIntegrationTest,PeriodicReportWorkerIntegrationTest,DatabaseMigrationTest,AndroidKnowledgeFixtureTest'
& ./Server/scripts/Test-MySql.ps1 -AndroidAuth -AndroidKnowledgeFixture -AndroidTestClass com.fragpicker.android.ReportDeviceIntegrationTest
```

设备门禁使用一次性真实MySQL、生产Spring应用、用户名密码登录和生产报告工作器；只针对该测试类显式开启免费工作器并缩短轮询间隔，不增加测试专用生产端点。验证查询零写入、确认生成、定时工作器完成、页面重建、来源新增后的过期隐藏、确认重建、来源删除后的隐藏、统计零模型用量且不产生学习事件。示例教学媒体不代表真实OSS解码；正式云联调、真实用户实验及完整参赛验收仍按总计划独立执行。
