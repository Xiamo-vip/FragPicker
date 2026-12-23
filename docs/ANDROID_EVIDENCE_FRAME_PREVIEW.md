# 来源卡片命中关键帧预览

## 已实现范围

- `OCR`、`IMAGE_SIMILARITY` 来源卡使用真实命中时间点读取已有私有关键帧，无障碍描述为“命中关键帧 mm:ss”；图像保持比例，不裁掉代码、表格或界面边缘。
- 只调用现有的 `GET /api/v1/visual/{id}?afterMs={atMs-1}&limit=1`，严格检查返回视频 ID、唯一帧和完全相同的毫秒时间。时间零对应游标 `-1`。不接受下一帧冒充当前帧，不启动视觉任务或模型调用。历史单帧引用即使保存了 `endMs == startMs`，仍按开始时间精确读图，不套用转写区间的结束时间规则。
- 图片从服务端返回的临时 HTTPS 地址读取，复用现有有界解码器（不跟随重定向、超时、8 MiB 上限、最大解码边长 1024）。最多两个并发预览；不把签名地址保存成永久来源链接。
- 加载、缺帧、签名不可用及解码失败分别显示等待或“命中画面暂不可用”；有效时间点允许用户重试，重新取得签名。没有时间点不发请求。失败不退回视频封面，不把失败伪装成已有视觉结果。
- 状态以账号仓库、API 基址、用户、视频和时间点区分，取消旧加载后禁止晚到结果发布；发布图片时在账号互斥锁内检查当前用户。图片不写入跨账号磁盘缓存。
- 普通收藏、未知来源及无定位的摘要卡保留原视频封面；已有播放、原文、标记、来源提示和保存片段入口保留。相似画面仍是候选，不升级成事实依据。

## 转写、知识要点与个人笔记的上下文插图

`TRANSCRIPT`、`KEY_POINT`、`USER_NOTE` 卡片通过只读的 [来源区间关联接口](VISUAL_FRAME_REFERENCE_API.md) 请求已有帧；OCR/相似画面绝不调用该接口放宽精确命中。

- 严格核对回传视频、开始/结束时间、`purpose=CONTEXT_ONLY`、关系、实际帧时间、计算距离和不超过10秒的区间外阈值。错误身份/用途、未知关系、非整数时间、伪造距离及不安全图片地址均拒绝显示。
- 图片与元数据作为同一对象发布，在账号归属锁内检查当前用户；账号/基址/视频/区间变化会清除旧结果，取消加载后的晚到结果不能发布。两种预览共用两个并发槽。
- 显示实际帧时间到毫秒，如“区间内画面 · 00:03.667”；附近帧另显示距离，始终附上“仅作上下文插图，不代表视觉证据”。不把来源起点冒充实际画面时间。
- 缺少有效时间不请求；服务器明确无帧与网络/签名/解码失败分开展示，允许刷新或重试。没有帧也不伪装成封面，不补抽帧或启动模型任务。
- 播放按钮仍跳到原文/笔记的来源起点，而非插图时间；个人笔记保留“我的笔记”前缀，未改变来源类别或支持状态。普通收藏与旧入口保留。

## 测试入口

`EvidenceFramePreviewTest` 覆盖：零时间与精确游标、错误资源/相邻帧/空页/空图片拒绝、加载失败与重试、无时间不请求、账号失效拒绝发布、切换账号/基址/时间后拒绝晚到图片。`ContextFramePreviewTest` 覆盖精确/区间内/附近/空结果、请求回显与用途校验、距离和长整数边界、无时间不请求、失败重试、失效账号拒绝发布、取消后图片与标签不串线、大字体深色模式。`FragmentCardLayoutTest` 保留旧卡片和大字体播放验证，并检查转写、知识点、笔记的播放时间与身份标签不被插图替换。

```powershell
Android/gradlew.bat -p Android --offline --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
D:/Android/Sdk/platform-tools/adb.exe -s emulator-5586 shell am instrument -w -r -e class com.fragpicker.android.ChatDataTest,com.fragpicker.android.CitationChecksTest,com.fragpicker.android.FragmentCardLayoutTest,com.fragpicker.android.EvidenceFramePreviewTest,com.fragpicker.android.SearchScreenTest,com.fragpicker.android.ContextFramePreviewTest com.fragpicker.android.test/androidx.test.runner.AndroidJUnitRunner
```

真实门禁沿用 `VisualChatDeviceIntegrationTest` 的显式 `REPLAY`：读取已保存对话及原收据，等待命中时间点图片节点，滚动展示、检查前台窗口、保存来源截图；再点击原有播放按钮，验证实际视频 Surface 与原生播放进度。不得为重试截图重新提交 CREATE 问句。只对配置了本机隔离实例的专用验收 APK 执行真实门禁；正常交付 APK 使用原 HTTPS 地址，不嵌入测试账号。

`ContextFrameDeviceIntegrationTest` 必须显式选择该类并传入 `realBackend=true`、`contextLive=true` 和隔离实例参数。测试只读取已有转写/本地语义检索/已有私有帧，核对转写来源卡的实际图片、用途标签及原文起点回放；实际Surface与前台窗口门禁沿用同一受控样例要求。它不创建视频、聊天问题或视觉任务。

最初精确帧模块记录位于 `.fragpicker-runtime/frame-preview-0ae3522/`；本次上下文插图的本机执行记录、原始哈希、回滚及截图位于 `.fragpicker-runtime/context-frame-3075196/`，该目录被 Git 忽略，不属于公开仓库可复现证据。当前完整计划清单仍见 [参赛进度](COMPETITION_PROGRESS.md)。

## 明确未包含

本模块不生成缺失画面，不用附近帧证明转写事实，也不代表无解说 Excel、代码录屏和所有来源/设备的真实多模态用例已验收。`02-02` 的状态以进度清单中实际完成的验证为准。单个受控样例不代替正式检索评测、跨平台验收或用户实验。
