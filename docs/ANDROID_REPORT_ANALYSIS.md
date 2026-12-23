# Android 成长报告 AI 解读

入口：我的 → 知识成长报告 → 报告详情 →「AI 解读／恢复 · 先核对费用」。报告统计仍是免费的独立流程；打开解读页、刷新和恢复已知结果均不调用模型。

## 确认与计费

- 只读预览核对报告 ID、版本、自然周期、来源指纹、模型与报价。通过 `requestExact` 保留八位小数，不经过 Double 金额运算。
- 展示输入／输出单价、单次预留上界、今日占用与个人预算。未知价格不等于免费；失败也可能已经产生费用。
- 用户勾选确认后，再通过独立对话框确认。只向现有 CHAT 计量通路提交固定问题与五字段 `report` 对象；不接受模型指定用户，不新增默认云端服务。
- 服务端绑定来源和报价，最多启动一次 SDK 调用，不发送旧聊天历史或视频笔记。模型只选择分析代码，服务端生成数字与说明。客户端不展示原始 JSON／流式草稿。
- 预览不支持、来源变化、报价变化、预算拒绝时不退回普通聊天，也不自动换成新报价重试。

## 中断与恢复

`ReportAnalysisStore` 在私有 SharedPreferences 中按后端地址和用户隔离，先持久化不可变原确认与 UUID，再开始网络写入。只保存请求和结果定位指针，不保存回答正文。退出账号清除此模块数据，原有普通聊天加密存储保持不变。

1. 尚无 turnId：页面重建只读取预览；用户明确「确认重试原请求」才以原 session-create key、消息 key、版本、指纹和报价重放。不会偷偷刷新原确认。
2. 已知 turnId：只 GET 原结果，最多 80 次、每次间隔三秒，不重新 POST。
3. 收到终态后原子保存定位指针并清除待确认记录；进程重建从服务器读取，不再调用模型。
4. 背景／离页取消本机连接并保留原请求；这不代表供应商调用已取消。未知请求不会被另一个报告覆盖。
5. 本机记录损坏或写入失败阻止新提交。用户可明确清除本机记录，但这不删除服务器聊天，也不撤销已发生费用。

恢复结果后再次读取当前来源。报告版本、周期或来源指纹不匹配、网络失败时隐藏旧文本。只能核对来源版本和协议，不能把它宣传为对任意自由文本的语义证明。复习、自报实践不是客观掌握或观看时长。

## 自动化验证

组件／协议测试：`ReportAnalysisClientTest`、`ReportAnalysisStoreTest`、`ReportAnalysisScreenTest`。保留旧报告、聊天和导航回归。测试覆盖精确报价、确认门槛、只读恢复、相同键重放、写前持久化失败、恶意草稿隐藏、陈旧／离线隐藏、预算与服务关闭、跨账号隔离、大字体深色模式。

设备链路在一次性 MySQL、真实认证 API、真实 LangChain4j SDK 和真实 SSE 上运行：

```powershell
$env:ANDROID_HOME='D:/Android/Sdk'
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
$env:ANDROID_SERIAL='emulator-5586'
$env:MAVEN_ARGS='-o -Dtest=ReportChatIntegrationTest,ReportInterpretationIntegrationTest,DatabaseMigrationTest,AndroidKnowledgeFixtureTest'
./Server/scripts/Test-MySql.ps1 -AndroidAuth -AndroidKnowledgeFixture -AndroidTestClass com.fragpicker.android.ReportAnalysisDeviceIntegrationTest
```

`ReportAnalysisDeviceBackend` 只在测试类路径，需显式环境标记、回环一次性数据库且全部真实服务关闭。它启动确定性的本地兼容 SSE 供应商；脚本断言恰好一次模型 HTTP 请求。测试验证确认前零用量、确认后一次 CHAT、完成后重建只读、来源变化隐藏。此验证不是实际云模型质量、真实用户实验或 CPU 模型推理验证。

## 后续核心工作

报告解读不是全项目完成。后续继续推进真实播放行为口径、知识导出、语音／播客、离线专题包及整体评测／参赛材料。星图装饰动效与次要视觉扩展后置，既有功能不删除。
