# 拾片 · FragmentsPicker

**记得一个词，找回视频里的那几秒。**

拾片把收藏的视频做成能搜索、能回放、能复习的笔记。比如，你只记得一节课里提过「金额」。在内置课里点 **金额**，再点 **00:24**，就能从第 24 秒开始看。看完还能答一道题。

[先看这节 32 秒的课](Android/app/src/main/assets/lesson/float.mp4) · [看电脑演示截图](docs/images/quick-start/desktop.png) · [三分钟演示脚本](Deploy/Jury/README.md)

## 先选一条路

| 你现在想做什么？ | 从这里开始 | 需要准备 |
| --- | --- | --- |
| 手机上已经装好拾片，想试一下 | [跟着图片点](#手机体验) | 一台未登录的安卓设备，断网也行 |
| 只有 GitHub 源码，想装到手机上 | [安装安卓版](#安装安卓版) | 电脑、Android Studio、安卓手机或模拟器 |
| 想在电脑上看搜索和知识星图 | [电脑演示](#电脑演示) | Windows、Java、Python、MySQL |
| 想收藏自己的视频、向 AI 提问 | [搭建自己的服务](docs/QUICK_START.md) | 服务器或开发电脑、解析服务和云服务账号 |

**只想试一试？** 手机或电脑，挑一个就好。手机微课和电脑演示各自运行，都不需要填写云服务密钥。

## 手机体验

1. **进来。** 从手机桌面打开拾片。在登录页点 **免登录体验 · 无需联网**。
2. **找一找。** 点搜索框下的 **isclose**。不用打字，会看到「命中 1 个片段」。
3. **看一看。** 点 **00:16 在误差范围内比较**，再点 **播放片段**。看看进度条，视频从第 16 秒开始。
4. **试一试。** 点 **试试我记住了吗？** 选一个答案。答错了可以回看，答对了会看到「答对了！」。

| ① 免登录进入 | ② 找到第 16 秒 | ③ 播放这 8 秒 | ④ 核对答案 |
| :---: | :---: | :---: | :---: |
| ![登录页下方的免登录体验入口](docs/images/quick-start/start.png) | ![搜索 isclose，命中第 16 秒的原文](docs/images/quick-start/search.png) | ![视频已定位到第 16 秒，可播放本段](docs/images/quick-start/play.png) | ![答对后查看解释和回放入口](docs/images/quick-start/answer.png) |

试完可以回到列表，换点 **二进制** 或 **金额**。这节[离线微课](docs/ANDROID_STARTER_LESSON.md)有 4 段，原文由作者标注，答题结果只保存在这台设备上。

> **没看到体验按钮？** 如果是从分享链接进来的，先保存需要的内容。确认可以放弃分享草稿后，在最近任务里划掉拾片，再从桌面打开。已登录的用户请换设备或新模拟器体验，退出登录会清理账号的离线资料。

## 安装安卓版

**先认清文件。** `.apk` 是安卓安装包；GitHub 绿色 **Code → Download ZIP** 下载的是源码，解压后还要构建。已有可信的 APK，就在 Android 8.0 或更新的设备上打开它，按系统提示安装，然后回到[手机体验](#手机体验)。

**只有源码？** 可以先用电脑里的「虚拟手机」，不用接真机。

1. 在仓库首页点 **Code → Download ZIP**，下载后右键选 **全部解压**。打开解压后的文件夹，找到并排的 `Android` 和 `Server`。
2. 安装并打开 [Android Studio](https://developer.android.com/studio)。选 **Open**，只打开 **Android** 文件夹。第一次请联网，等项目同步结束。
3. 选 **Tools → Device Manager**。点 **＋** 创建一台虚拟手机，选 **Pixel** 系列和 Android 8.0 以上的系统，按提示下载并启动。已有虚拟手机就直接用它。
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

**第二步：生成后端程序。** 复制下面这行，按回车。 第一次要联网下载依赖。等到 `BUILD SUCCESS` 再继续。

```powershell
.\Server\mvnw.cmd -f Server/pom.xml -B -ntp verify
```

**第三步：打开演示。** 复制这一行，按回车。 等浏览器自己打开。没弹出窗口，就复制 `OPEN` 后面的整个地址到浏览器。

```powershell
python Deploy/Jury/launch.py --jar Server/target/fragpicker-server-0.1.0-SNAPSHOT.jar
```

![电脑演示：左侧播放课程，右侧搜索原文，下方点击知识星图切换片段](docs/images/quick-start/desktop.png)

点右边的 **00:16** 看这一段的字幕和代码，再点星图上的 **金额**。第一条结果应该变成 **00:24**。点它，视频就会跳到新位置。

**怎样关掉演示？** 回到命令窗口按回车。看到 `STOPPED cleanly` 就关好了，演示数据也会清除。不要直接打开 `index.html`；双击 `Start.cmd` 的方法只适用于带 `server.jar` 的完整演示包，详见[两种启动方式](Deploy/Jury/README.md)。

## 换成自己的视频

先按[部署教程](docs/QUICK_START.md)连好自己的后端。打开应用，创建账号并登录，再试这三步：

1. **收藏**：在视频应用点「分享」并选「拾片」，或到 **投喂** 粘贴链接。点 **收进知识空间**。
2. **找回**：等视频显示整理完成，再到首页搜索知识库，按片段查看原文，点对应时间播放。
3. **复习**：保存重点片段，给它做一张问答卡。也可以到 **对话** 提问，从来源卡片回看原视频。

想找昨天看过的内容？打开 **回顾**，在日历上选一天。每日总结按北京时间 22:00 安排，次日补齐迟完成的内容。

「已接收」只表示任务排上队了。视频保存、转写和索引完成后，才适合验证自己的搜索结果。

## 卡住了怎么办？

| 你看到的情况 | 先做这件事 |
| --- | --- |
| 下载后找不到安装包 | 看文件名。`.zip` 里是源码；照[安装安卓版](#安装安卓版)生成 `.apk`，不要把 ZIP 改名。 |
| 电脑提示找不到 `mvnw.cmd` 或 `launch.py` | 在当前文件夹找一找 `Android`、`Server` 和 `Deploy`。没同时看到这三个文件夹，就换到解压后的项目目录。 |
| 只看到 `Preparing isolated local MySQL` | 第一次会初始化数据库和模型。先等 `OPEN`；若窗口报错，按[电脑演示](#电脑演示)检查 Java、Python 和 MySQL。 |
| 演示能用，账号却登录失败 | 演示和账号服务是分开的。请检查[后端是否启动](docs/QUICK_START.md)，别把 `OPEN` 的临时地址填到手机里。 |

## 如何核对结果

| 测的是什么 | 成功的标志 | 用到的数据 |
| --- | --- | --- |
| 手机免登录微课 | 搜 `isclose` 能定位、播放并完成练习 | 随包视频和 4 段标注，本机全文检索 |
| 电脑本地演示 | 「二进制」「isclose」「金额」分别优先命中第 8、16、24 秒 | 临时 MySQL、Java 后端、本地 BGE 模型和混合检索 |
| 自己的视频 | 同一条视频整理完成，能查到原文并回看 | 自己部署的解析、存储、转写和聊天服务 |

<details>
<summary>开发者：复现检查、查看实现和验收记录</summary>

**复验基线：[`0770c2f`](https://github.com/Xiamo-vip/FragPicker/commit/0770c2f8ed81d47e907d1b839aeff7d5230c1dfd)**。Windows，JDK 21，MySQL 8.0.30，Android API 36 模拟器，构建工具已有依赖缓存。

| 检查 | 本次结果 |
| --- | --- |
| Android Debug 构建与 Lint | 已生成 APK；0 个错误、82 个警告、1 条提示 |
| 手机微课 | 2 项设备测试通过，包含真实解码、定位、播放和答题 |
| Java 后端与独立 MySQL | 1,456 项通过，41 项按环境条件跳过，0 失败、0 错误 |
| 本地演示 | 4 段原文、8 个概念、7 条关系；浏览器已验证从星图切换到第 24 秒 |

上述数据只对应这次代码复验。没有重跑云端付费接口，也没有把跳过的用例计入通过数。

在能看到 `Android` 和 `Server` 的目录执行。下面每行都是独立检查；最后一行需要先构建好后端 JAR。

```powershell
.\Android\gradlew.bat -p Android :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
.\Server\scripts\Test-StartupConfiguration.ps1
.\Server\scripts\Test-MySql.ps1
python Deploy/Jury/launch.py --jar Server/target/fragpicker-server-0.1.0-SNAPSHOT.jar --check
```

- **后端**：普通 `verify` 在未设 `DB_TEST_URL` 时跳过数据库用例。`Test-MySql.ps1` 会启动独立 MySQL；启动配置检查只查配置，不接云服务。
- **演示**：`--check` 自动核对检索、星图与视频读取。成功时能看到 `BGE_READY transcripts=4`、三行 `HYBRID` 和 `STOPPED cleanly`。这是小样本自检，不是检索准确率评测。
- **实现**：[Android · Kotlin / Compose](Android/README.md) · [后端 · Java 21 / Spring Boot](Server/README.md) · [媒体处理 · Python](MediaWorker/README.md) · [Docker Compose](Deploy/README.md)
- **证据**：[手机播放测试](Android/app/src/androidTest/java/com/fragpicker/android/StarterLessonTest.kt) · [电脑启动与自检](Deploy/Jury/launch.py) · [单条真实视频历史验收](docs/CORE_CHAIN_ACCEPTANCE.md) · [参赛进度与待验证项](docs/COMPETITION_PROGRESS.md)

</details>

[引用项目](docs/QUICK_START.md#引用项目与文档) · [作品介绍](docs/work-introduction/FragmentsPicker_作品介绍.md) · [项目规划](docs/PROJECT_PLAN.md) · [第三方声明](Android/THIRD_PARTY_NOTICES.md)

*拾起碎片，点亮知识星河。*
