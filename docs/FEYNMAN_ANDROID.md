# Android 文字费曼复述

已接通[费曼任务 API](FEYNMAN_API.md)的文字流程：选择本人已保存片段 → 输入自己的理解 → 预览证据与报价 → 明确确认发送 → 查看三类反馈 → 回看原片依据。保留现有主题与五项底栏，不增加粒子、海报或装饰性页面。语音输入及真实外部模型质量验收仍待完成。

## 入口与数据流

- 视频详情 → 笔记 → 已保存片段 →「费曼复述 · 试着讲明白」。默认选中这一片段，不自动发送文字或调用模型。
- 我的/设置 → 主动复习 →「费曼复述」可选择其他片段，查看当前账号任务及原话。
- 输入支持1～4000 Unicode码点、原样保留空格和换行；不截断非法代理项或自动改写原话。点击预览会把文字发给业务服务器核对来源/指纹，不调用模型、不创建任务。确认勾选后才提交模型任务。
- 预览展示有限转写/OCR摘录、真实时间及当前模型/报价/预算。未定价明确显示未知，不按免费处理；功能默认关闭时不允许提交，但仍可读取历史任务。
- 修改输入或来源会清除预览和同意状态，必须重新预览。报价/证据变化的服务端409不自动换 UUID 或覆盖原请求。

## 结果与引用

展示模型建议已覆盖、建议补充、需要核对三类内容；每条包含原文引用、对应复述引用（遗漏项为null）、来源类型和真实时间。逐字锚点不是语义正确性证明。空结果是资料不足，不表示掌握；本页不写评分、掌握率、观看时长或 FSRS 调度。

CURRENT 反馈须有合法版本、成功任务状态、逐字引用及原话锚点；STALE / INVALID_RESPONSE / INVALID_SNAPSHOT 不展示旧反馈。记录损坏时不显示伪造的原话。加载失败清除本次详情，不补造在线回答；重新进入前台会读取所选任务，活动任务每三秒只读轮询，后台停止。

回看复用 VideoDestination：转写使用真实起止时间，OCR 零长度帧点只传起点，不伪造一秒播放区间；播放器沿用实际时长边界处理。历史原话可明确选择「继续完善」，仅填回输入框，不自动生成新任务。

## 写入日志与账号隔离

提交/取消在 HTTP 前同步持久化不可变请求；超时、丢失回执或保存失败保留原 UUID、原话、来源/报价指纹或取消版本。重进页面只展示待确认记录，不自动重发；「重试原请求」沿用同一请求，若此前服务器未收到，可能首次执行这条已明确确认的操作。

本机日志按账号及后端地址隔离，页面状态也以两者及入口片段为 key。切换账号取消旧页面协程，不将旧原话/请求交给新账号。退出账号沿用现有本地清理链清除费曼日志。DTO/toString 不输出原话、证据或请求正文。

损坏日志会暂停写入，不静默覆盖。清除本机待确认记录须二次确认，明确不撤销服务器任务；应先刷新任务核对，再考虑新提交。取消也须二次确认和当前版本，可能已经发生的模型调用不作退款承诺。

## UI 与验证

使用现有 Material/明暗主题、标准输入控件、可滚动证据/反馈及虚拟化任务列表。显式加载、空数据、失败、功能关闭、过期和未知结果状态；大字体/深色模式组件测试不依赖装饰动效。

```powershell
# 组件/协议、日志与已有复习模块回归（在 Android 目录）
./gradlew.bat --offline :app:assembleDebug :app:lintDebug :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.fragpicker.android.FeynmanClientTest,com.fragpicker.android.FeynmanStoreTest,com.fragpicker.android.FeynmanScreenTest,com.fragpicker.android.ReviewGenerationClientTest,com.fragpicker.android.ReviewGenerationScreenTest,com.fragpicker.android.ReviewScreenTest'

# 实际 App + 认证 API + MySQL + 调度 worker + SDK 本地 HTTP 模型夹具
$env:MAVEN_ARGS='-o -Dtest=FeynmanApiIntegrationTest,FeynmanMeterIntegrationTest,FeynmanPreviewIntegrationTest,AndroidKnowledgeFixtureTest'
& ./Server/scripts/Test-MySql.ps1 -AndroidAuth -AndroidKnowledgeFixture -AndroidTestClass com.fragpicker.android.FeynmanDeviceIntegrationTest
```

设备联调由独立 test-classpath 启动器在一次性数据库上开启费曼 worker 与本地模型。要求生产云/媒体开关关闭、明确 opt-in；生成费曼反馈、回到页面/重建活动、原片导航后，核对仅一个用量回执与一次本地模型请求、不产生卡片或复习评分。教学原文、私有媒体元数据和模型回复都是明确夹具，不代表真实云端语义质量或实际 OSS 播放成功。

尚待：按需麦克风权限/主动语音输入、真实视频与模型质量评测、真实用户学习实验。默认配置不启用新付费能力。
