# Android 专题资料管理

## 入口与核心流程

首页「我的专题」进入本人专题列表；视频详情「加入专题」携带当前来源视频。保留现有五项底栏、Material/明暗主题和旧搜索、复习、投喂入口，不新增装饰性导航。

支持创建、编辑、删除专题，按名称/说明字面筛选及游标分页；专题内切换视频/知识片段，按作者/标题或笔记/标题筛选、加载更多和回看。专题中的片段直接使用后端共享原片段 ID、起止毫秒、笔记与来源标记，模型提取来源明确标注待核对。专题删除/移出成员不删除原视频、笔记或复习卡。

视频详情入口可筛选「本视频已加入」的专题，也可打开其他专题后明确加入/移出当前视频。专题内可主动检索已有知识库视频，展示前20条候选，选中后仍需确认加入；未整理视频可从其详情加入。该搜索沿用当前检索接口及本地索引，不创建新投喂、不调用聊天模型，不假装提供全库候选分页。

专题数量是当前资料数量，不是用户能力或掌握程度。本页不生成 AI 专题推荐、学习计划或行动任务，不写复习事件、不改变 FSRS，也不声称支持专题离线包。联网失败显示错误，不生成伪造在线资料；按下刷新后旧详情清空，只有重新读取成功才启用基于该详情的成员/编辑操作。

## 写入与恢复

创建/编辑在表单中明确确认保存；加入、移出和删除都有二次确认及影响说明。每次已确认操作先同步写入 App 私有请求日志，再发 HTTP。日志包含原操作、创建 UUID 或原专题版本；请求体读取返回独立 JSON，不能通过 UI 修改已确认原文。

丢失回执/超时/取消协程后，重进页面只读日志和当前资料，不自动重发；用户点击「重试原请求」才发送完全相同的请求。服务器此前可能已收到或可能首次收到这条已确认操作。409/410 不自动刷新版本重写意图，也不换创建 UUID。客户端只在有效成功回执且本机仍是同一操作时清除日志；无法确认时原请求仍保留。

同账号及同后端只允许一条待确认写入，存储层原子检查，防止另一个页面覆盖原日志。损坏日志暂停所有写入，显式清除前不静默替换；清除本机记录须确认，说明它不撤销服务器可能已完成的操作，新建前应先刷新核对。

日志按账号及后端地址隔离；页面状态以账号/后端/入口视频为 key，账号切换取消旧页面协程。退出账号沿用应用的清理回调清除专题日志。Manifest 已有 `allowBackup=false`，不增加麦克风或存储权限。创建与编辑的表单在重建时保留内容；编辑 ID 与原版本同时保留，不会因重建误变成创建。

前台恢复只重新读取，不自动写入，不增加后台轮询。LazyColumn 为专题、视频、片段使用稳定 ID；编辑和确认对话框支持滚动、大字体，颜色继承既有主题。数量、状态和动作均有文字，不依赖粒子、颜色或动画传达含义。

## 验证入口

```powershell
# 组件、协议、私有日志和既有导航/搜索/复习回归
./Android/gradlew.bat -p Android --offline :app:assembleDebug :app:lintDebug :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.fragpicker.android.TopicClientTest,com.fragpicker.android.TopicStoreTest,com.fragpicker.android.TopicScreenTest,com.fragpicker.android.ReviewScreenTest,com.fragpicker.android.SearchScreenTest,com.fragpicker.android.NavigationTest'

# 实际 App + 认证 API + 隔离 MySQL + 原有本地知识库检索
$env:MAVEN_ARGS='-o -Dtest=TopicIntegrationTest,TopicMigrationTest,AndroidKnowledgeFixtureTest'
& ./Server/scripts/Test-MySql.ps1 -AndroidAuth -AndroidKnowledgeFixture -AndroidTestClass com.fragpicker.android.TopicDeviceIntegrationTest
```

设备测试显式使用保存内容夹具、一次性数据库和禁用外部付费服务的后端；验证首页建专题、搜索确认加入、修改/重建、多专题共享同一笔记、原片段导航、移出/删除不丢原知识、无费用/复习计数和日志清理。截图只含合成资料。导航成功不代表真实 OSS 视频播放成功，模拟器测试不代表实体机或真实用户学习实验。

专题后端的并发/权限/迁移测试见[专题 API](LEARNING_TOPICS.md)。真实学习路径、AI 专题推荐、实践任务、离线和参与者评测继续按完整参赛计划实现与验收。
