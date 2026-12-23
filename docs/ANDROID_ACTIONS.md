# Android 收藏转行动

## 功能入口

- 首页“收藏转行动 · 实践与结果”：全库任务，默认待实践，可切换全部／已完成／逾期、分页；从已保存片段选择来源，不让用户手填账号。
- 视频详情“笔记”每条已保存片段：“收藏转行动 · 实践任务”，只列当前片段任务。全库自报统计单独标明，不把筛选结果计为全库数量。
- 原文依据包含最多三条转写、三条 OCR、完整句子或帧时间、截断和跨选中片段上下文标记；原始片段跳转沿用毫秒播放器导航。
- 手动创建与本地操作候选分开。候选只读生成、填入草稿、用户核对修改、单条确认创建；不自动执行原文命令或生成实践成果。免费字面规则不冒充语义模型。
- 支持标题、步骤／环境、可选截止日期（北京时间）、实践结果；保存编辑与标记完成是不同按钮，状态按钮仅提交结果，不偷偷保存其他字段。
- 完成必须有结果；重新打开保留已有自报转换历史。显示当前状态与历史转换次数，均非实际观看时长或知识掌握。
- 来源失效隐藏旧原文、暂停完成与重新打开；允许编辑自己的任务，或只读读取最新来源、人工核对、确认重绑定。候选元数据只描述创建来源。
- 删除任务清除私密文本和相关实践事件，保留原视频／知识片段／复习卡。

## 请求恢复与账号隔离

所有创建、采纳、编辑、状态、来源重绑定和删除在用户确认后，先同步持久保存不可变 `ActionPending`，写成功才发 HTTP。接收并验证对应身份、目标和收据后才清除待确认记录。

断网／取消／响应丢失保留原 UUID、目标、版本和正文；重新打开只展示，不自动重发。用户可明确“重试原请求”。409 不自动取新来源或新版本覆盖旧意图。损坏记录暂停写入，不覆盖；用户明确清除本机记录不撤销服务器结果，需先核对避免重复创建。

`ActionStore` 按账号 ID 与后端地址分区，禁止第二个操作覆盖第一个；退出账号清空本地请求。账号切换取消旧页面请求，不携带旧账号草案。日志对象隐藏任务内容／结果／原文；私有 SharedPreferences 属待确认请求缓存，不是离线知识库，未实现多设备离线同步。

页面保留加载、空数据、错误、离线提示、滚动布局、深色与大字体支持；失败不显示伪造成功。来源草案在重新创建页面后需重新读取，尚未确认的草案不自动提交。刷新会清除未提交编辑。

## 验证入口

```powershell
$env:ANDROID_HOME='D:/Android/Sdk'
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
& ./Android/gradlew.bat -p Android --offline :app:assembleDebug :app:lintDebug :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.fragpicker.android.ActionClientTest,com.fragpicker.android.ActionStoreTest,com.fragpicker.android.ActionScreenTest'
```

组件测试使用明确的固定 JSON 传输，验证真实 Compose 交互和本机持久恢复，不等同真实服务集成。

```powershell
$env:MAVEN_ARGS='-o -Dtest=AndroidKnowledgeFixtureTest'
& ./Server/scripts/Test-MySql.ps1 -AndroidAuth -AndroidKnowledgeFixture -AndroidTestClass com.fragpicker.android.ActionDeviceIntegrationTest
```

独立设备测试显式启用行动原文夹具，使用实际 MainActivity／生产 API／登录身份／一次性 MySQL，所有外部供应商关闭。它验证真实任务与事件读写、来源失效和删除，不证明 OSS 媒体解码、云模型质量或真实用户实践效果。普通测试不修改原有教学资料。

## 后续完整计划

模型语义候选后端已独立交付（见 [ACTION_AI.md](ACTION_AI.md)），本页已兼容模型任务来源；Android 模型生成/费用确认专页已接入，见 [ANDROID_ACTION_AI.md](ANDROID_ACTION_AI.md)。其他后续内容包括统计报告、语音／播客／导出、离线包、剩余媒体验证、独立评测和真实参与者实验。此页不构成完整参赛版本完成声明。
