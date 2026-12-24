# 拾片 · FragmentsPicker

**收藏的是一整条视频，想找的可能只是一句话。**

[**参赛视频 · 03:00 · 1080p**](./FragmentsPicker-Festival.mp4)　·　[下载 MP4](https://github.com/Xiamo-vip/FragPicker/raw/refs/heads/main/FragmentsPicker-Festival.mp4)　·　[中文字幕（SRT）](./FragmentsPicker-Festival.srt)　·　[手机体验](#手机体验)　·　[电脑演示](#电脑演示)　·　[部署指南](docs/QUICK_START.md)

## 1. 项目详情及使用方式

拾片是一款面向学生和自学者的 Android 应用。它把视频里的**原话、画面文字和你的笔记**放在同一条时间线上，让你能从一个问题回到原片，再把值得记住的内容做成复习卡。

参赛视频里，用户忘了标题，也想不起作者，只问了一句：**怎么做笔记才不会照抄？** 拾片从收藏里找出相关段落。点回答下方的 **00:42**，就能从原作者讲方法的地方开始听。

| 想做什么？ | 从哪里开始？ | 需要什么？ |
| --- | --- | --- |
| 先在手机上试一下 | [手机体验](#手机体验) · [还没安装？](#安装安卓版) | 安卓设备，安装后可断网体验 |
| 在电脑上试搜索和星图 | [电脑演示](#电脑演示) | Windows、Java、Python、MySQL |
| 收藏自己的视频，向 AI 提问 | [部署服务](docs/QUICK_START.md) → [换成自己的视频](#换成自己的视频) | 自己的后端和相应的解析、存储、转写、对话服务 |

### 手机体验

1. 从桌面打开拾片，在登录页点 **免登录体验 · 无需联网**。
2. 点搜索框下的 **isclose**。不用打字，就能看到「命中 1 个片段」。
3. 点 **00:16 在误差范围内比较**，再点 **播放片段**，看这 8 秒的代码示范。
4. 点 **试试我记住了吗？** 选一个答案。答错可以回看，答对会看到解释。

[对照手机截图](#5-项目图片) · [查看微课说明](docs/ANDROID_STARTER_LESSON.md)

> 手机体验用的是一节 32 秒的自制静音课，4 个片段由人工标注。搜索、播放和答题都在本机完成，不需要账号或云端密钥。已登录的用户请用另一台设备或新模拟器试用，退出账号会清理该账号的离线资料。

### 换成自己的视频

先按[部署指南](docs/QUICK_START.md)连接后端，注册并登录。

1. **收藏**：在视频应用中点「分享」并选「拾片」，或到 **投喂** 粘贴链接。可以写下想记住的内容，也可以直接点 **收进知识空间**。
2. **找回**：「已接收」表示正在排队。等整理完成后，在首页搜关键词，或到 **对话** 提问。点结果里的时间，核对原片。
3. **复习**：把重要片段做成问答卡，先回想，再翻卡核对。选好难度后，拾片会安排下次复习。

还记得是哪天收藏的？在 **回顾** 的日历上选一天，就能查看当日收藏和小结。每日总结按北京时间 22:00 安排，次日补齐迟完成的内容。

## 2. 项目亮点

下表是**参赛视频的播放进度**，与示例中原视频的时间戳不同。

| 进度 | 用户遇到的问题 | 拾片的做法 |
| --- | --- | --- |
| 00:48 | 记得大意，忘了标题 | 用自己的话提问，查看带原文和时间的来源卡，点一下回到原片。 |
| 01:12 | 老师没念出课件上的字 | 搜「主动回忆」，从识别出的画面文字找到对应页面。 |
| 01:38 | 两位作者讲的是同一种方法吗？ | 知识星图用连线表示概念在片段中共同出现。选中「主动回忆」，打开关联片段，分别回看两位作者的说法。 |
| 02:01 | 当时听懂，过几天就忘了 | 先回答再看原文，用本次反馈安排下次复习。 |
| 02:20 | 现场没有网络 | 用内置微课搜索 `isclose`，从第 16 秒回看，再做一道应用题。 |

## 3. AI 测试技术落地使用情况概述

拾片先从当前用户的收藏里找证据，再让对话模型结合来源回答。测试时，除了看回答，还要检查**找到了哪一段、依据是否充分、点开后能否播放**。

| 测试场景 | 检查方法与实际结果 |
| --- | --- |
| [本地语义检索与星图](Deploy/Jury/README.md) | 关闭云服务，在独立 MySQL 中载入 4 段微课原文。混合检索的首条结果分别是「二进制」第 8 秒、`isclose` 第 16 秒、「金额」第 24 秒；星图返回 8 个概念、7 条关系。 |
| [真实视频定位](docs/CORE_CHAIN_ACCEPTANCE.md) | 一条视频得到 24 条转写、12 张关键帧。检索命中 13.260–16.699 秒；播放器首次读数为 13.305 秒，随后推进至 14.071 秒。 |
| [AI 回答的来源核验](docs/AI_UNIFIED_LIVE.md) | 一次真实对话返回 2 条画面文字和 3 张相似画面。3 张相似画面均标为「证据不足」，没有把画面相似当成文字依据。 |
| [出题失败时的数据检查](docs/CHAT_REVIEW_LIVE.md) | 一条样例的音轨与教学画面无关，模型返回空草稿，自动出题未通过。重新打开空草稿后，没有新增复习卡或评分，这项检查通过。 |

本地演示可按[复验步骤](#如何核对结果)重跑。真实视频和云端对话是已有的单次验收记录，不代表全库准确率。**100 条视频、200 个人工问题**是[独立评测方案](Evaluation/README.md)的目标，尚未发布正式成绩。

## 4. 关键技术

| 环节 | 技术与作用 |
| --- | --- |
| [手机端](Android/README.md) | Kotlin、Jetpack Compose 构建界面；Room 与全文索引（FTS）支持本地查找；VideoView 负责原片定位与播放。 |
| [视频整理](Server/README.md) | Java 21、Spring Boot 编排保存和转写任务。私有 OSS 保存媒体，通义听悟提供带时间的转写，MyBatis-Plus 将业务数据写入 MySQL。 |
| [画面理解](MediaWorker/README.md) | Python、FastAPI 与 FFmpeg 提取关键帧。可按需开启 RapidOCR 识别文字、Chinese CLIP 匹配相似画面，支持 CPU 推理。 |
| [混合检索](docs/UNIFIED_RERANK.md) | Lucene 与本地 BGE 中文模型支持字词和语义查找。系统合并片段、笔记、画面文字与相似图像的排名（RRF），可选本地重排。 |
| [带来源的问答](docs/AI_UNIFIED_LIVE.md) | LangChain4j 对接可配置的对话模型。模型调用 `findKnowledgeSegments` 查片段，用户可以从历史回答的来源卡返回原片。 |
| [间隔复习](docs/REVIEW_SCHEDULING.md) | FSRS 根据用户评分和复习历史计算下次复习时间。评分由用户自己选择。 |

## 5. 项目图片

**Android 离线微课** · 从搜索到答题，点图可查看大图。

| ① 免登录进入 | ② 找到第 16 秒 | ③ 播放这 8 秒 | ④ 核对答案 |
| :---: | :---: | :---: | :---: |
| ![登录页下方的免登录体验入口](docs/images/quick-start/start.png) | ![搜索 isclose，命中第 16 秒的原文](docs/images/quick-start/search.png) | ![视频已定位到第 16 秒，可播放本段](docs/images/quick-start/play.png) | ![答对后查看解释和回放入口](docs/images/quick-start/answer.png) |

**电脑本地演示** · 左侧播放原片，右侧显示命中区间。点下方星图中的「金额」，首条结果会切换到 **00:24**。

![电脑演示：左侧播放课程，右侧搜索原文，下方点击知识星图切换片段](docs/images/quick-start/desktop.png)

## 6. 项目之前是否发表过或获奖？

**无。**

## 7. 项目是否在其他项目基础上优化？

**否。** 本次优化是在拾片自己的上一版基础上完成的。

---

## 安装安卓版

**先看文件名。** `.apk` 是安卓安装包；GitHub 绿色 **Code → Download ZIP** 下载的是源码，解压后还要构建。已有可信的 APK，就在 Android 8.0 或更新的设备上打开它，按系统提示安装，然后回到[手机体验](#手机体验)。

**只有源码？** 可以先用电脑里的「虚拟手机」，不用接真机。

1. 在仓库首页点 **Code → Download ZIP**，下载后右键选 **全部解压**。打开解压后的文件夹，找到并排的 `Android` 和 `Server`。
2. 安装并打开 [Android Studio](https://developer.android.com/studio)。选 **Open**，只打开 **Android** 文件夹。第一次请联网，等项目同步结束。
3. 选 **Tools → Device Manager**。点 **＋** 创建一台虚拟手机，选 **Pixel** 系列和 Android 8.0 或更新的系统，按提示下载并启动。已有虚拟手机就直接用它。
4. 在顶部选 **app** 和刚才的设备，点绿色 **▶ Run**。看到拾片登录页，就可以[跟着图片点](#手机体验)了。

<details>
<summary>需要安装包，或 Android Studio 提示缺少 SDK？</summary>

在 **SDK Manager** 安装 Android SDK Platform 36、Build-Tools 35.0.0 和 Platform-Tools。命令行构建使用 JDK 21，通过 `ANDROID_HOME` 或 `Android/local.properties` 指定 SDK 目录。

在能看到 `Android` 和 `Server` 的文件夹里打开 PowerShell，执行：

```powershell
.\Android\gradlew.bat -p Android :app:assembleDebug
```

看到 `BUILD SUCCESSFUL` 后，把 `Android/app/build/outputs/apk/debug/app-debug.apk` 复制到手机上安装。这是调试包；发布签名、后端地址与设备测试见 [Android 指南](Android/README.md)。

</details>

## 电脑演示

这里可以用鼠标点知识星图、搜原文、播放片段。电脑会创建临时数据库，**不用填原来数据库的密码，也不用先装手机应用**。

**第一步：打开命令窗口。** 点仓库首页的 **Code → Download ZIP**，下载后解压。进入同时有 `Android`、`Server`、`Deploy` 的文件夹。在文件夹顶部地址栏输入 `pwsh`，按回车。若提示找不到该程序，先展开下面的安装说明。

<details>
<summary>第一次用？点这里检查电脑需要装什么</summary>

安装 [PowerShell 7](https://learn.microsoft.com/zh-cn/powershell/scripting/install/install-powershell-on-windows)、[JDK 21](https://adoptium.net/temurin/releases/?version=21)、[Python 3.11 或更新版本](https://www.python.org/downloads/windows/) 和 [MySQL Community Server 8](https://dev.mysql.com/downloads/mysql/)。安装 MySQL 时请选 **Server**，只有 Workbench 不够。

把 `JAVA_HOME` 指向 JDK 21 的安装目录，把 JDK 和 MySQL 安装目录下的 `bin` 加到系统的 `Path`。重新打开 PowerShell，逐行检查：

```powershell
java -version
python --version
Get-Command mysqld, mysql, mysqladmin
```

应看到 Java 21、Python 3.11 或更新版本，以及三个 MySQL 程序的位置。仓库带有 Maven 启动脚本，不必另装 Maven。

</details>

**第二步：生成后端程序。** 复制下面这行，按回车。第一次要联网下载依赖。等到 `BUILD SUCCESS` 再继续。

```powershell
.\Server\mvnw.cmd -f Server/pom.xml -B -ntp verify
```

**第三步：打开演示。** 复制这一行，按回车。等浏览器自己打开。没弹出窗口，就复制 `OPEN` 后面的整个地址到浏览器。

```powershell
python Deploy/Jury/launch.py --jar Server/target/fragpicker-server-0.1.0-SNAPSHOT.jar
```

点右边的 **00:16** 看这一段的字幕和代码，再点星图上的 **金额**。第一条结果应该变成 **00:24**。点它，视频就会跳到新位置。

**怎样关掉演示？** 回到命令窗口按回车。看到 `STOPPED cleanly` 就关好了，演示数据也会清除。不要直接打开 `index.html`；双击 `Start.cmd` 的方法只适用于带 `server.jar` 的完整演示包，详见[两种启动方式](Deploy/Jury/README.md)。

## 卡住了怎么办？

| 你看到的情况 | 先做这件事 |
| --- | --- |
| 没看到免登录体验按钮 | 如果是从分享链接进来的，先保存需要的内容。确认可以放弃分享草稿后，在最近任务里划掉拾片，再从桌面打开。 |
| 下载后找不到安装包 | 看文件名。`.zip` 里是源码；照[安装安卓版](#安装安卓版)生成 `.apk`，不要把 ZIP 改名。 |
| 电脑提示找不到 `mvnw.cmd` 或 `launch.py` | 在当前文件夹找一找 `Android`、`Server` 和 `Deploy`。没同时看到这三个文件夹，就换到解压后的项目目录。 |
| 只看到 `Preparing isolated local MySQL` | 第一次会初始化数据库和模型。先等 `OPEN`；若窗口报错，按[电脑演示](#电脑演示)检查 Java、Python 和 MySQL。 |
| 演示能用，账号却登录失败 | 演示和账号服务是分开的。请检查[后端是否启动](docs/QUICK_START.md)，别把 `OPEN` 的临时地址填到手机里。 |

## 如何核对结果

在仓库根目录打开 PowerShell。第一行用 Python 3.10 以上版本测试评测工具的输入检查和计分逻辑；第二行需先按[电脑演示](#电脑演示)构建后端，并准备好 Java 和 MySQL。

```powershell
python -m unittest discover -s Evaluation -p 'test_*.py' -v
python Deploy/Jury/launch.py --jar Server/target/fragpicker-server-0.1.0-SNAPSHOT.jar --check
```

- **评测工具**：本次离线回归通过 59 项测试，末尾显示 `OK`。这些是测试用例数，不是模型答对的问题数。
- **电脑演示**：看到 `BGE_READY transcripts=4`、`LOCAL_GRAPH 8 7`、三行 `HYBRID` 和 `STOPPED cleanly`，说明检索、星图和本地视频读取自检完成。这一步不访问云端服务。

<details>
<summary>开发者：历史构建记录和更多检查命令</summary>

**历史复验基线：[`0770c2f`](https://github.com/Xiamo-vip/FragPicker/commit/0770c2f8ed81d47e907d1b839aeff7d5230c1dfd)**。Windows，JDK 21，MySQL 8.0.30，Android API 36 模拟器，构建工具已有依赖缓存。

| 检查 | 该版本结果 |
| --- | --- |
| Android Debug 构建与 Lint | 已生成 APK；0 个错误、82 个警告、1 条提示 |
| 手机微课 | 2 项设备测试通过，包含真实解码、定位、播放和答题 |
| Java 后端与独立 MySQL | 1,456 项通过，41 项按环境条件跳过，0 失败、0 错误 |
| 本地演示 | 4 段原文、8 个概念、7 条关系；浏览器已验证从星图切换到第 24 秒 |

以上数据只对应上方注明的历史版本，跳过的用例不计入通过数。

在能看到 `Android` 和 `Server` 的目录执行。下面每行都是独立检查。

```powershell
.\Android\gradlew.bat -p Android :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
.\Server\scripts\Test-StartupConfiguration.ps1
.\Server\scripts\Test-MySql.ps1
```

- **后端**：普通 `verify` 在未设 `DB_TEST_URL` 时跳过数据库用例。`Test-MySql.ps1` 会启动独立 MySQL；启动配置检查只查配置，不接云服务。
- **证据**：[手机播放测试](Android/app/src/androidTest/java/com/fragpicker/android/StarterLessonTest.kt) · [电脑启动与自检](Deploy/Jury/launch.py) · [单条真实视频历史验收](docs/CORE_CHAIN_ACCEPTANCE.md) · [参赛进度与待验证项](docs/COMPETITION_PROGRESS.md)

</details>

[Docker Compose](Deploy/README.md) · [引用项目](docs/QUICK_START.md#引用项目与文档) · [作品介绍](docs/work-introduction/FragmentsPicker_作品介绍.md) · [项目规划](docs/PROJECT_PLAN.md) · [第三方声明](Android/THIRD_PARTY_NOTICES.md)

*拾起碎片，点亮知识星河。*
