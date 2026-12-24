# 拾片 0.2.0 ｜ 从一个问题开始

无需账号或网络。在登录页点「免登录体验 · 无需联网」，从一节 32 秒的 Python 课试用本地检索、原片定位和练习。保留原有包名、最低系统版本（Android 8.0）、服务器账号入口、系统分享与离线包入口。已登录设备请使用另一台设备或新的模拟器演示，**不要为了看微课而退出已有账号**，退出会清理该账号的离线资料。

## 评委试用

1. 问：「我记得有个函数可以比较近似值，怎么用？」在微课内点击 `isclose` 或键入该词。
2. 打开命中的 **00:16**。画面显示 Python 代码、返回值 True 和解释；点「播放片段」观察时钟，选择「循环本段」可重复看这 8 秒。
3. 点「试试我记住了吗？」。选择 `math.isclose(a, b)`，对照容差说明。答错时可回看同一段，答对后可继续复习。
4. 返回列表，清空关键词，再搜「金额」，验证可定位 **00:24**。换一个不存在的词查看空结果。

## 数据从哪里来

- 课程为团队自制的无声代码示例。随包提供 MP4 和四段手工标注，不是听悟转写，也没有在线模型回答。默认直接使用已提交的 MP4，无需安装 FFmpeg。可选重做：在带微软雅黑、Consolas 和脚本所列 FFmpeg 的 Windows 电脑运行 `python Android/scripts/Make-Lesson.py`；重制后应同时升级 StarterLesson 的 REVISION。
- 从应用签名保护的内置资源生成 V2 清单，通过已有 OfflineLibrary 的校验、Room 与 FTS 查询路径，按命中的原文区间匹配已缓存片段。播放使用 Android 本地解码器，非计时器模拟。四个锚点为 0、8、16、24 秒。
- 左上角返回可回到登录界面。微课使用独立的本地命名空间，不是访客登录，不使用个人库、私有媒体或服务器令牌。每道练习只在本机保存上次对错；四颗星对应四题，不代表算法估算的知识掌握度，也不会同步到正式复习队列。
- 在线投喂、跨视频检索、图谱及账户复习仍使用原有后端。此入口不替代远程服务联调。既有真实样本验收见 [同一视频的实际播放记录](CORE_CHAIN_ACCEPTANCE.md)。

## 构建和验证

按项目已有 Android 环境配置 JDK 21 与 SDK 36。release 构建应设置自己的 HTTPS 地址，不把登录信息放到 URL 中。输出为待签名包，用现有证书签名并核对证书指纹后再安装。

```powershell
Android/gradlew.bat -p Android :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
Android/gradlew.bat -p Android "-PAPI_BASE_URL=https://your-backend.example" :app:assembleRelease
```

设备测试类 `com.fragpicker.android.StarterLessonTest` 覆盖 V2 重开、隔离、四个关键词、空结果、原生解码位置与推进、答题和无同步事件。另跑 OfflineClipLinkTest、OfflineClipLinkScreenTest、OfflineClipSeekTest 验证原有离线包定位行为。正式交付 APK 需单独检查安装、签名与断网冷启动。
