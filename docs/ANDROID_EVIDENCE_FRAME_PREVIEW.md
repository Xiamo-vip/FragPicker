# 来源卡片命中关键帧预览

## 已实现范围

- `OCR`、`IMAGE_SIMILARITY` 来源卡使用真实命中时间点读取已有私有关键帧，无障碍描述为“命中关键帧 mm:ss”；图像保持比例，不裁掉代码、表格或界面边缘。
- 只调用现有的 `GET /api/v1/visual/{id}?afterMs={atMs-1}&limit=1`，严格检查返回视频 ID、唯一帧和完全相同的毫秒时间。时间零对应游标 `-1`。不接受下一帧冒充当前帧，不启动视觉任务或模型调用。
- 图片从服务端返回的临时 HTTPS 地址读取，复用现有有界解码器（不跟随重定向、超时、8 MiB 上限、最大解码边长 1024）。最多两个并发预览；不把签名地址保存成永久来源链接。
- 加载、缺帧、签名不可用及解码失败分别显示等待或“命中画面暂不可用”；有效时间点允许用户重试，重新取得签名。没有时间点不发请求。失败不退回视频封面，不把失败伪装成已有视觉结果。
- 状态以账号仓库、API 基址、用户、视频和时间点区分，取消旧加载后禁止晚到结果发布；发布图片时在账号互斥锁内检查当前用户。图片不写入跨账号磁盘缓存。
- 非视觉来源和普通收藏卡保留视频封面；已有播放、原文、标记、来源提示和保存片段入口保留。相似画面仍是候选，不升级成事实依据。

## 测试入口

`EvidenceFramePreviewTest` 覆盖：零时间与精确游标、错误资源/相邻帧/空页/空图片拒绝、加载失败与重试、无时间不请求、账号失效拒绝发布、切换账号/基址/时间后拒绝晚到图片。既有 `FragmentCardLayoutTest` 保留旧卡片及大字体播放行为验证。

```powershell
Android/gradlew.bat -p Android --offline --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
D:/Android/Sdk/platform-tools/adb.exe -s emulator-5586 shell am instrument -w -r -e class com.fragpicker.android.ChatDataTest,com.fragpicker.android.CitationChecksTest,com.fragpicker.android.FragmentCardLayoutTest,com.fragpicker.android.EvidenceFramePreviewTest com.fragpicker.android.test/androidx.test.runner.AndroidJUnitRunner
```

真实门禁沿用 `VisualChatDeviceIntegrationTest` 的显式 `REPLAY`：读取已保存对话及原收据，等待命中时间点图片节点，滚动展示、检查前台窗口、保存来源截图；再点击原有播放按钮，验证实际视频 Surface 与原生播放进度。不得为重试截图重新提交 CREATE 问句。只对配置了本机隔离实例的专用验收 APK 执行真实门禁；正常交付 APK 使用原 HTTPS 地址，不嵌入测试账号。

本机执行记录、原始哈希、回滚及截图位于 `.fragpicker-runtime/frame-preview-0ae3522/`，该目录被 Git 忽略，不属于公开仓库可复现证据。当前完整计划清单仍见 [参赛进度](COMPETITION_PROGRESS.md)。

## 明确未包含

本模块不为语音转写片段自动选择“最近关键帧”，也不生成缺失画面。不代表无解说 Excel、代码录屏等全部真实多模态用例已经验收；`02-02` 完整需求继续标为部分实现。单个受控样例不代替正式检索评测、跨平台验收或用户实验。
