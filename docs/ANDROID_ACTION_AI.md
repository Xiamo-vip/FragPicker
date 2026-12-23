# Android 模型行动提炼与人工审核

## 入口与核心闭环

首页“收藏转行动”或已保存片段的任务页 → “模型提炼行动 · 先看来源和费用”。既有手动任务、免费本地规则、原账号数据与五项底部导航保持不变。本模块不增加星图装饰或粒子功能。列表底部避让现有液态玻璃导航，末项审核按钮可通过真实触摸滚动与点击到达。

1. 选择自己的已保存片段，可填写练习方向（最多1000字），点击只读预览。
2. 核对来源窗口、时间、截断标识、无效排除数量和费用；预览本身不调用模型。
3. 主动勾选第一次确认后才提交生成任务；默认关闭的新能力仍须服务端显式开启。
4. 前台限次轮询只读状态，或手动刷新历史。生成完成不创建实践任务，也不产生完成事件。
5. 对每个候选核对完整引文、条件和步骤，编辑标题、说明及可选截止日期。
6. 第二次独立确认后，创建 `USER_REVIEWED_MODEL` / `OPEN` 任务。编辑任一字段会撤销第二次勾选。
7. 打开真实任务详情，另行填写实践结果、确认完成后才记录自报实践事件。

模型建议和完整窗口文字匹配，不等于语义支持已证实、原作者认可或用户已掌握。仅取最多3条转写/3条OCR、每条500字，不是完整视频。回看使用原文句子或OCR帧的时间，不宣称逐词对齐。

## 费用、状态与错误

所有费用接口使用 `requestExact`，保留8位小数，不经浮点换算；展示模型、单次预留、输入/输出单价、北京时间已准入次数与金额占用、每日上限和阻断状态。未配置价格明确显示未知，不称免费。预算页复用现有用量页面；退出后重新预览以更新报价。

支持排队、运行、预算等待、成功、失败、已取消和调用结果未知。取消需单独确认；已发给供应商的请求可能计费。未知或失败不会自动重发。来源版本变化、快照损坏、模型响应无效时隐藏旧引文和采纳入口；空建议不虚构行动。

历史明确按全库显示，不伪装成仅当前片段。支持两种分页：已保存来源片段的倒序游标，以及生成历史的正序游标。选中的活动任务只在前台每3秒轮询，单轮最多100次，之后可明确刷新；操作纪元、选择ID和服务端版本防止迟到响应覆盖新状态。

## 持久请求与账号隔离

`ActionAiStore` 以服务器和当前账号分区保存不可变请求。HTTP 前必须同步写入成功。提交保留同一 UUID、原始目标、来源/价格指纹和练习方向；采纳保留候选下标、任务版本及编辑正文；取消保留预期版本。

- 断网、应答丢失或页面重建只读恢复，不自动重发。
- 明确重试复用原字节语义/UUID，不自动换报价、来源或版本。
- 冲突保持待确认请求，人工核对后处理。
- 损坏记录阻止新写入，不覆盖；只在用户确认后清理本机记录。
- 本机清理不撤销服务器调用、费用和已创建任务；重新生成可能产生新调用。
- 成功确认后才清理记录；切换账号取消原页面协程，退出账号清理全部模型行动待确认记录。

客户端严格校验ID类型、范围、协议版本、来源类别、完整引文、状态与费用字段。服务端仍是用户归属、幂等、版本和预算的权威；客户端不接收模型指定账号。

## 验证命令

```powershell
$env:ANDROID_HOME='D:/Android/Sdk'
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
$env:ANDROID_SERIAL='emulator-5586' # 替换为实际设备
& ./Android/gradlew.bat -p Android --offline :app:assembleDebug :app:lintDebug :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.fragpicker.android.ActionClientTest,com.fragpicker.android.ActionStoreTest,com.fragpicker.android.ActionScreenTest,com.fragpicker.android.UsageScreenTest,com.fragpicker.android.NavigationTest,com.fragpicker.android.ActionAiClientTest,com.fragpicker.android.ActionAiStoreTest,com.fragpicker.android.ActionAiScreenTest'
```

组件门禁使用固定JSON传输，验证真实Compose、私有持久存储和协程状态；不把固定输出视为模型能力。

```powershell
$env:MAVEN_ARGS='-o -Dtest=ActionAiApiIntegrationTest,ActionAiMeterIntegrationTest,AndroidKnowledgeFixtureTest'
& ./Server/scripts/Test-MySql.ps1 -AndroidAuth -AndroidKnowledgeFixture -AndroidTestClass com.fragpicker.android.ActionAiDeviceIntegrationTest
```

设备门禁启动一次性MySQL、生产Spring应用、真实登录/API、实际Java SDK到显式本机HTTP供应商夹具。测试夹具只存在test classpath，所有真实外部服务关闭；脚本断言只发生1次本机供应商调用。验证预览零调用、双确认、生成零任务、重建零重复调用、人工编辑采纳、真实任务打开、另行确认实践完成、来源修改后隐藏旧草案。

该结果不证明真实云端模型的语义质量、OSS视频解码或参与者学习效果。真实供应商门禁见 [ACTION_AI.md](ACTION_AI.md)，默认跳过；正式质量评测、成长报告、语音/导出/离线包和完整参赛材料继续按总计划推进。
