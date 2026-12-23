# Android 可携带知识导出

## 已接入的核心入口

- 我的／设置 →「知识导出与分享」：全库、视频、多选保存片段、单专题。
- 视频详情 →「导出」：预选当前视频；时间笔记 →「导出」：预选该保存片段。
- 专题详情 →「导出」：预选当前专题。保留原导航、播放器、复习与专题功能。
- 视频使用已有语义查询，片段／专题使用真实归属列表；不要求用户手输数据库 ID。切换范围清空原选择和预览；图片默认关闭。
- JSON、Markdown ZIP、Obsidian ZIP；后两者含清单、Markdown、稳定的包内相对链接与可选图片。后台服务见 [PORTABLE_EXPORTS.md](PORTABLE_EXPORTS.md)。

这是用户主动生成并带走的静态资料，不是离线知识包同步、原视频备份、完整账号恢复或本地 AI。PDF、Anki APKG、PNG、音频、思维导图尚未接入；Obsidian 桌面端与外部接收应用的验收另行记录。

## 预览与明确确认

只读预览展示视频、片段、复习卡、图片和正文体积，显示工作器是否暂停。预览与打开确认对话框均不创建任务、不调用模型、不下载文件。确认后先同步持久化 UUID、原范围、格式、源指纹，再提交创建请求。

网络结果未知时保留原请求；重新进入只读取，用户可明确重试完全相同的 UUID／请求体。取消或清除服务器文件另行确认，绑定任务原版本。不能静默改指纹或换范围后重发。记录损坏时禁止写入，仍允许读取归属任务；清除本机记录不冒充取消服务器任务。

任务排队／运行时仅前台有限轮询（3 秒，最多 80 次）；可手动读取。停止页面后取消本机请求，不承诺取消服务器任务。没有成功响应或校验时隐藏旧详情，不显示过时下载按钮。加载、空结果、工作器暂停、离线与错误均有可读状态。

## 系统文件保存

采用 [Storage Access Framework](https://developer.android.com/training/data-storage/shared/documents-files) 的 `ACTION_CREATE_DOCUMENT`：用户自行选择新文档位置，应用没有广泛存储权限。建议文件名只含固定产品名、数字任务 ID 与固定扩展名。

1. 新鲜读取任务元数据，必须仍匹配所确认的 ID、格式、版本、长度、SHA-256、到期时间。
2. 先保存独立的文件操作 UUID，再打开系统选择器。注册键绑定 UUID，迟到的旧回调不归入新操作。
3. 收到真实 `content://` URI 和写权限后先持久化；尽力保留系统授予的持久权限，不能凭空添加权限。
4. 经正常认证 GET 下载，`Accept` 同时声明目标格式和 JSON 错误格式，成功文件仍严格核对目标 MIME；禁止重定向和压缩替换，不把 HTML／JSON 错误当成导出文件。错误响应正文无法读取时仍保留已收到的 HTTP 状态，不把来源失效误报为普通断网。流式写入应用私有暂存，核对 MIME、可用长度头、实际总长和 SHA-256；上限 48 MiB，下载时限 180 秒，每 32 KiB 核对生命周期／会话租约。
5. 完整校验后才覆盖这次新建的目标文档，关闭输出流后重新读取整个文档验证长度与 SHA-256。只有回读成功才显示「已保存」并持久化保存记录。

保存可能受文档提供器空间、权限、网络和可回读能力限制。暂停／失败后保留原文件操作，不自动重试；目标可能为空或尚未写完，继续保存需用户点击，重新核对服务器文件后覆盖本次新建文档。显式放弃和退出账号不删除用户选择的外部文档。已保存的完整副本不会自动同步源编辑、撤回或删除。

## 分享与账号清理

[FileProvider](https://developer.android.com/reference/androidx/core/content/FileProvider) 仅暴露 `cache/exports/share/`；provider 不导出，只经临时读取授权访问。文件使用 UUID 名称，不接受任意文件路径；访问时检查目录、目录项、epoch、到期、实际大小，打开时再核对 SHA-256。拒绝写入和删除。

分享每次重新读取服务器元数据并认证下载，不回退到旧缓存／OSS 签名地址。校验完成才发布缓存并打开真实系统 chooser：`ACTION_SEND` + `EXTRA_STREAM` + `ClipData`，只有 `FLAG_GRANT_READ_URI_PERMISSION`，不授写入、前缀或持久权限。界面只报告「已打开系统分享」，不报告目标应用已收取。

最多保留 3 份、合计 96 MiB 分享缓存；有效期取服务端到期与一小时两者较早者。来源元数据变化或明确不可下载时清理该任务缓存，拒绝旧缓存替代下载。已交给其他应用的独立副本不承诺撤回。

本机请求、待完成文件操作、最后保存记录按后端地址和账号隔离。统一退出账号递增 epoch，清理导出私有记录／暂存／分享文件，撤回缓存读取与持久 URI 权限。旧异步任务不能重新写回已清理账号。用户的外部保存文档保留；其他已有账号清理逻辑不变。

## 自动化验证

组件门禁（模拟 API／连接与真实 Android provider，不替代后端联调）：

```powershell
$env:ANDROID_HOME='D:/Android/Sdk'
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
$env:ANDROID_SERIAL='emulator-5586'
./Android/gradlew.bat -p Android --offline :app:assembleDebug :app:lintDebug :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.fragpicker.android.ExportClientTest,com.fragpicker.android.ExportStoreTest,com.fragpicker.android.ExportTransferTest,com.fragpicker.android.ExportScreenTest,com.fragpicker.android.ReportClientTest,com.fragpicker.android.ReportStoreTest,com.fragpicker.android.ReportScreenTest,com.fragpicker.android.TopicClientTest,com.fragpicker.android.TopicStoreTest,com.fragpicker.android.TopicScreenTest,com.fragpicker.android.ChatDataTest,com.fragpicker.android.NavigationTest'
```

实际打包后端／一次性 MySQL／工作器／Android SDK 联调：

```powershell
$env:MAVEN_ARGS='-o -Dtest=ExportProtocolTest,ExportIntegrationTest,DatabaseMigrationTest,OssStorageContractTest,PeriodicReportCoreTest,AndroidKnowledgeFixtureTest'
./Server/scripts/Test-MySql.ps1 -AndroidAuth -AndroidKnowledgeFixture -AndroidTestClass com.fragpicker.android.ExportDeviceIntegrationTest
```

联调用正常账号鉴权、真实免费工作器与生产接口，不引入测试专用生产端点；合成知识来源与本地确定性 JPEG 不能算作真实云模型／OSS 联调。设备测试要求实际系统 DocumentsUI 新建文档、写入与回读中文 JSON、Activity 重建后只读恢复、实际 chooser、重新读取 ZIP、源改变后拒绝旧文件、零模型用量和退出清理。接收应用最终交付、桌面 Obsidian、所有手机／文档提供器的兼容性不由这项门禁代替。
