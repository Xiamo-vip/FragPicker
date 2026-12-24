# 用自己的视频：Windows 部署教程

[返回首页](../README.md) · [只试手机微课](../README.md#手机体验) · [只看电脑演示](../README.md#电脑演示) · [使用 Docker Compose](../Deploy/README.md)

这篇教程适合**要注册账号、保存自己的视频和使用 AI 对话**的人。只想体验内置课程，请走上面的两个体验入口，不用往下配。

## 出发前

在 Windows 的 PowerShell 7 里操作。点 GitHub 的 **Code → Download ZIP** 并解压，进入能看到 `Server`、`Android`、`Deploy` 的那一层目录。也可以用 Git：

```powershell
git clone --depth 1 https://github.com/Xiamo-vip/FragPicker.git
cd FragPicker
```

以下命令都从这里运行。项目自带 Maven 和 Gradle，第一次构建需要联网。

| 步骤 | 做什么 | 准备什么 | 做到这里就算成功 |
| --- | --- | --- | --- |
| 1 | 把分享链接变成视频地址 | [Docker Desktop](https://docs.docker.com/desktop/setup/install/windows-install/)，使用 Linux 容器 | 解析器返回视频地址 |
| 2 | 给拾片建一个数据库 | 本机 MySQL 8.0 或 8.4，`bin` 目录在 `Path` 中 | 有 `fragpicker` 库和专用账号 |
| 3 | 启动后端 | JDK 21、私有 OSS、听悟应用和聊天模型凭据 | 健康检查返回 JSON，状态 `UP` |
| 4 | 连手机，试一条视频 | Android Studio、SDK 36、Android 8.0 以上设备或模拟器 | 资料整理完成，能按原文定位播放 |

**记住两个门牌号：** 手机找拾片后端 `18080`；后端找视频解析器 `8001`。这里的端口按下文设置。若使用另一份 Compose 方案，默认入口是 `127.0.0.1:6678`，不要混用两套步骤。

已有数据请先备份。云端存储、转写和聊天可能收费，建议先用一条短视频验证。把密钥留在服务器上，别放进 APK、截图或 Git。

## 1 搭建 parse-video-py

[parse-video-py](https://github.com/baige778/parse-video-py) 是独立的视频解析服务。**APP 只连接 FragPicker 后端，由后端调用解析服务**，不将解析服务地址填进 APP。

### 启动服务

先安装并启动 Docker Desktop，再执行：

```powershell
docker version
docker pull ghcr.io/baige778/parse-video-py:latest
docker run -d --name fragpicker-parsevideo --restart unless-stopped `
  -p 127.0.0.1:8001:8000 `
  -v fragpicker-parsevideo-data:/data `
  ghcr.io/baige778/parse-video-py:latest
docker logs --tail 50 fragpicker-parsevideo
```

浏览器打开 `http://127.0.0.1:8001/`，确认解析页面可访问。

- 本例把**宿主机 8001** 映射到**容器 8000**，仅向本机开放。
- 命名卷保存 `/data` 中的运行数据，重建容器时继续使用同一卷。
- 已有同名容器时，先用 `docker ps -a` 检查状态；已停止的容器可用 `docker start fragpicker-parsevideo` 启动，不重复执行 `docker run`。
- 稳定部署可固定镜像版本或 digest；源码部署见[上游本地运行说明](https://github.com/baige778/parse-video-py#本地运行)。

### 验证解析接口

只粘贴**一个完整的视频网址**，不要带分享文案。域名要在后端[允许列表](../Server/src/main/resources/application.yml)（`INGESTION_ALLOWED_HOSTS`）内，例如 `www.bilibili.com`、`b23.tv` 或 `v.douyin.com`。这一步还不需要数据库或云服务。

```powershell
$shareUrl = Read-Host '粘贴视频分享链接'
$encodedUrl = [Uri]::EscapeDataString($shareUrl)
$result = Invoke-RestMethod "http://127.0.0.1:8001/video/share/url/parse?url=$encodedUrl" -TimeoutSec 120
$result | ConvertTo-Json -Depth 6
$isInteger = $result.code -is [int] -or $result.code -is [long]
if (-not $isInteger -or $result.code -ne 200 -or [string]::IsNullOrWhiteSpace($result.data.video_url)) {
    throw '解析未成功，请检查上方响应中的 code 和 msg。'
}
```

成功响应应包含**整数 `code: 200`** 和非空的 `data.video_url`，封面、作者等元数据可为空。以下仅为字段示意，资源地址以实际返回为准：

```json
{
  "code": 200,
  "msg": "解析成功",
  "data": {
    "video_url": "https://media.example.com/video.mp4",
    "cover_url": "https://media.example.com/cover.jpg",
    "title": "视频标题",
    "author": { "name": "作者名称" }
  }
}
```

页面能打开或 HTTP 返回 200，不代表视频解析成功；应检查上述业务字段。FragPicker 当前接收视频，不接收纯图集。接口封装依据[上游 Web 路由源码](https://github.com/baige778/parse-video-py/blob/main/src/parse_video_py/web.py)，不要将库函数的平铺返回示例当作 HTTP 接口格式。

## 2 初始化 MySQL

启动本机 MySQL，用管理员账号执行初始化，再进入 MySQL 终端：

```powershell
mysql -u root -p --execute="source Server/scripts/init-local-mysql.sql"
mysql -u root -p
```

在出现的 `mysql>` 提示符后执行下面的 SQL。请先把 `<your-password>` 换成自己的强密码。初始化文件只建库，不会替你创建账号。已有账号可以跳过 `CREATE USER`，只核对权限。

```sql
CREATE USER 'fragpicker'@'localhost' IDENTIFIED BY '<your-password>';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES,
      TRIGGER, CREATE ROUTINE, EXECUTE
  ON fragpicker.* TO 'fragpicker'@'localhost';
```

输入 `exit` 回到 PowerShell。启动时 Flyway 会按[迁移脚本](../Server/src/main/resources/db/migration/)建表和升级。应用使用自己的账号，不使用 root。

**为什么需要这些权限？** [V54](../Server/src/main/resources/db/migration/V54__portable_knowledge_exports.sql) 使用触发器，[V55](../Server/src/main/resources/db/migration/V55__offline_topic_packages.sql) 还会创建并调用存储过程。若报 `1419`，请让数据库管理员核对[二进制日志与触发器策略](https://dev.mysql.com/doc/refman/8.4/en/stored-programs-logging.html)。不要给应用账号全局管理员权限。

## 3 配置并启动 FragPicker 后端

### 填写环境变量

首次配置时复制模板；已有 `.env` 时直接编辑，保留本机配置：

```powershell
if (-not (Test-Path -LiteralPath Server/.env)) {
    Copy-Item Server/.env.example Server/.env
}
notepad Server/.env
```

在记事本里**改现有的行**，不要把示例整段追加进去。保留[模板](../Server/.env.example)里的其余开关。先核对这四组值：

1. **数据库**：账号和密码用第 2 步创建的。`JWT_SIGNING_KEY` 按下方命令生成一次并保存。
2. **解析器**：务必把 `PARSEVIDEO_BASE_URL` 改为第 1 步实际使用的地址。本机示例是 `http://127.0.0.1:8001/`，不是模板里的示例主机。
3. **视频和转写**：填写自己的私有 OSS Bucket、对应地域的 Endpoint、阿里云凭据和听悟应用的 AppKey。
4. **聊天**：填写自己的供应商地址、该账号可用的模型名和 API Key。下方模型名仅为示例。

以下是需要核对的键，不是一份完整配置。请核对后再保存文件：

```dotenv
SERVER_PORT=18080
DB_URL=jdbc:mysql://localhost:3306/fragpicker?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true
DB_USERNAME=fragpicker
DB_PASSWORD=
JWT_SIGNING_KEY=

PARSEVIDEO_ENABLED=true
INGESTION_WORKER_ENABLED=true
PARSEVIDEO_BASE_URL=http://127.0.0.1:8001/
PARSEVIDEO_USERNAME=
PARSEVIDEO_PASSWORD=

AI_CHAT_BASE_URL=https://api.deepseek.com
AI_CHAT_MODEL=deepseek-flash
AI_CHAT_API_KEY=

OSS_ENDPOINT=oss-cn-shenzhen.aliyuncs.com
OSS_BUCKET=your-private-bucket
ALIBABA_CLOUD_ACCESS_KEY_ID=
ALIBABA_CLOUD_ACCESS_KEY_SECRET=
TINGWU_APP_KEY=
```

`JWT_SIGNING_KEY` 使用至少 32 个随机字节的 Base64 值。在 PowerShell 中运行以下命令。把输出填入 `JWT_SIGNING_KEY=` 右边，保存并关闭记事本。以后继续沿用这个值：

```powershell
[Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
```

<details>
<summary>进阶：解析器在另一台电脑、容器内，或需要账号密码</summary>

- 本机部署按上面的 `PARSEVIDEO_BASE_URL=http://127.0.0.1:8001/` 配置，**只填根地址**，不拼接 `/video/share/url/parse` 或 `?url=...`。
- 后端自动调用 `GET /video/share/url/parse?url=...`，处理分享链接编码；得到视频地址后，继续执行媒体保存、转写、摘要与索引。
- 解析服务在其他主机时，填写后端可访问的服务根地址，远程部署使用 HTTPS 与认证。本机的回环端口映射不直接供其他主机访问。
- 若后端也在容器内，`127.0.0.1` 指向后端容器自身；两容器加入同一自定义网络后，可按本例容器名配置 `http://fragpicker-parsevideo:8000/`。

若解析服务启用了 Basic Auth，两端使用不同的变量名，值需一致：

| 解析服务容器中的变量 | FragPicker 的 `Server/.env` 变量 |
| --- | --- |
| `PARSE_VIDEO_USERNAME` | `PARSEVIDEO_USERNAME` |
| `PARSE_VIDEO_PASSWORD` | `PARSEVIDEO_PASSWORD` |

本教程默认本机无认证。若需认证，将上游两项变量与自己的值写入本机 `.env.parsevideo`，在创建容器的 `docker run` 命令中加入 `--env-file .env.parsevideo`，再填写后端对应变量。已有容器需重新创建才能加载新环境，继续使用原数据卷。后端账号和密码须成对配置；认证连接仅接受 HTTPS 或本机回环 HTTP。

</details>

其他配置注意事项：

- `.env` 已被 Git 忽略；真实密钥保存在本机或秘密管理系统中。
- 启动脚本加载 `.env`，已有非空进程环境变量优先；IDE 或直接运行 JAR 时自行注入环境变量。修改后重启服务。
- `.env` 使用字面值，不支持变量替换或行内注释，不重复追加同名项；解析容器的 `PARSE_VIDEO_*` 变量不要写进后端 `.env`。
- OSS Endpoint 须与 Bucket 地域匹配；STS 身份额外配置 `ALIBABA_CLOUD_SECURITY_TOKEN`。
- 本地模型缓存目录须可写，可用 `INDEX_RUNTIME_DIRECTORY` 指定；Linux 部署还需兼容原生库（glibc ≥ 2.34）。

### 构建并启动

先准备好数据库、解析服务与完整流程所需的云配置，将 `JAVA_HOME` 指向本机 JDK 21，并把它的 `bin` 目录放进 `Path`。逐行运行：看到 Java 21 后再构建，看到 `BUILD SUCCESS` 后再检查配置，检查通过后才运行最后一行。

```powershell
java -version
.\Server\mvnw.cmd -f Server/pom.xml -B -ntp verify
.\Server\scripts\Start-Server.ps1 -Check
.\Server\scripts\Start-Server.ps1
```

启动器使用 `database` profile，默认读取 `Server/target/fragpicker-server-0.1.0-SNAPSHOT.jar`。另一终端检查：

```powershell
$health = Invoke-RestMethod http://127.0.0.1:18080/actuator/health
if ($health.status -ne 'UP') { throw '预期返回包含 status=UP 的 JSON，请核对后端地址。' }
$health.status
```

输出 `UP` 表示健康检查通过；`-Check` 只校验配置格式和依赖，不检查真实连接。解析成功也不等于上传、转写和索引均已完成，仍需按下一节联调。

IDEA 导入 `Server/pom.xml`，或选择 `Server/build.gradle` + Gradle Wrapper / JDK 21；同一后端二选一。项目目录是 `Server`，不是 Gradle 的 `bin` 目录。

### 进阶：换个方式启动

- `Start-Server.ps1` 默认使用 `database` 配置。可用 `-JarPath` 指定 JAR 的绝对路径，或用 `-EnvFile` 指定另一份配置文件。
- Linux 可向进程注入 [模板](../Server/.env.example) 所列环境变量，再运行 `java -jar fragpicker-server-0.1.0-SNAPSHOT.jar --spring.profiles.active=database`。单独执行 `java -jar` 不会自动加载 `Server/.env`。
- 远程 Android 客户端使用 HTTPS。反向代理需将 `/api/v1/chat/` 的流式响应关闭缓冲，读取超时至少 240 秒。

## 4 运行 Android 并联调

**使用模拟器最简单。** 先照[安装安卓版](../README.md#安装安卓版)启动模拟器。未额外配置地址的 Debug 包已指向 `http://10.0.2.2:18080`。请保持后端窗口打开。

命令行用户请先设置 `ANDROID_HOME` 或在 `Android/local.properties` 写入 `sdk.dir`。将 SDK 下的 `platform-tools` 加入 `Path`，确保 `adb devices` 只显示一台状态为 `device` 的设备，然后安装：

```powershell
adb devices
.\Android\gradlew.bat -p Android '-PAPI_BASE_URL=http://10.0.2.2:18080' :app:assembleDebug :app:lintDebug
adb install -r Android/app/build/outputs/apk/debug/app-debug.apk
```

| 场景 | APP 的 `API_BASE_URL` |
| --- | --- |
| Android 模拟器 | `http://10.0.2.2:18080`，访问开发机后端 |
| USB 真机 | 先执行 `adb reverse tcp:18080 tcp:18080`，构建地址设为 `http://127.0.0.1:18080` |
| 远程 / 发布 | 自己部署的有效 HTTPS 后端地址 |

地址在构建时写入 APK，修改后重新构建安装。Debug 明文例外仅包含模拟器主机与回环地址，普通局域网 HTTP 不在例外中；Release 须指定 HTTPS 地址并使用自己的发布签名。

### 用一条视频验收

1. 点 **创建账号**，注册、登录。打开 **投喂**，粘贴第 1 步验证过的链接，点 **收进知识空间**。
2. 等视频状态变为整理完成（`READY`），打开详情核对标题、摘要和原文。「已接收」不等于整理完成。
3. 记下原文里一个特别的词。回到首页搜这个词，切到按片段查看，点 **播放片段**，核对时间和画面。
4. 打开 **对话**，问一个这条视频能回答的问题，点来源卡片对照原文。再到 **回顾** 找今天的记录。

以上步骤要用自己的视频和服务实测。[单条视频的历史验收记录](CORE_CHAIN_ACCEPTANCE.md)只说明当次结果，不能替代你当前环境的测试。

## 5 常见问题

| 现象 | 检查方向 |
| --- | --- |
| 健康检查能打开，但注册失败 | 确认运行的是 `database` 配置，应用连接的是这一台后端，不是演示端口或静态网页 |
| Docker 连接失败 / 容器退出 | 确认 Docker Desktop 已启动并使用 Linux 容器；查看 `docker logs fragpicker-parsevideo` |
| 8001 端口被占用 | 修改 `-p` 中的宿主机端口，并同步修改接口测试地址和 `PARSEVIDEO_BASE_URL`；容器端口仍是 8000 |
| 解析接口返回 401 | 检查 Basic Auth 是否启用，两端变量名和账号密码是否对应 |
| HTTP 200 但解析失败 | 查看 JSON 的 `code`、`msg`、`data.video_url`；确认分享链接有效且属于服务支持的视频平台 |
| 解析成功但任务未完成 | 分别检查 OSS、听悟、聊天配置及工作器状态；媒体地址可能过期或不可下载，资源须能从后端通过公网访问 |
| 后端找不到解析服务 | 区分回环地址、容器网络和远程地址；APP 地址填后端 18080，而不是解析服务 8001 |

## 可选功能：用到时再打开

| 配置 | 默认 | 依赖与行为 |
|---|---|---|
| VISUAL_CLIENT_ENABLED | false | 需要 `MEDIA_WORKER_TOKEN`，连接内部 Python 媒体服务，不直接向 Android 开放 |
| VISUAL_WORKER_ENABLED | false | 需要 `VISUAL_CLIENT_ENABLED` 和 `OSS_ENABLED`；只在后台运行媒体分析 |
| VISUAL_SEMANTIC_ENABLED | false | 可选本地 CLIP，模型未准备好时保留 OCR 和画面结果 |
| CONCEPTS_EXTRACT_WITH_ENRICHMENT | false | 在已有增强请求中提取有据概念，不单独启用模型 |
| CLAIMS_EXTRACT_WITH_ENRICHMENT | false | 在已有增强请求中提取原文观点 |
| CLAIMS_COMPARE_WITH_ENRICHMENT | false | 必须同时开启观点提取，不自行开启聊天模型 |
| CLAIMS_MANUAL_COMPARE_ENABLED | false | 必须已有 `AI_CHAT_ENABLED`；客户端预览并明确确认后才创建任务 |

`VISUAL_INDEX_REFRESH_ENABLED` 和 `CONCEPTS_ON_FIRST_INDEX` 用于本地整理，默认开启。这不代表已开启额外的云端分析。`AI_USAGE_` 配置的是费率估算，未配置不等于免费；预算与确认机制见[用量说明](USAGE_BUDGETS.md)。不要为通过启动检查而一次性开启所有可选能力。

核心启动配置回归：

```powershell
./Server/scripts/Test-StartupConfiguration.ps1
```

该测试仅使用合成配置，验证当前 `.env.example`、可选能力默认值、依赖、环境变量优先级及异常后还原。不连接数据库、听悟、OSS或聊天供应商。`Start-Server.ps1 -Check` 同样只检查配置。视觉服务运行方法见 [MediaWorker 说明](../MediaWorker/README.md)。

## 复习卡片后端

当前已提供来源绑定的手工问答卡 CRUD，详见 [复习卡片接口与验证](REVIEW_CARDS.md)。已增加 [FSRS 评分与调度](REVIEW_SCHEDULING.md)，Android 手工制卡与复习页面已接入，真实隔离后端设备验证命令见调度文档。私有 OSS 回放与 AI 出题要在自己的环境中单独验证。

## 引用项目与文档

| 项目 | 用途 |
| --- | --- |
| [Spring Boot](https://github.com/spring-projects/spring-boot) / [MyBatis-Plus](https://github.com/baomidou/mybatis-plus) | 后端服务与数据访问 |
| [LangChain4j](https://github.com/langchain4j/langchain4j) | AI 对话、工具调用与本地 embedding |
| [parse-video-py](https://github.com/baige778/parse-video-py) | 多平台视频链接解析服务 |
| [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) / [LiquidBottomTabs](https://github.com/Kyant0/AndroidLiquidGlass/blob/kmp/app/src/commonMain/kotlin/com/kyant/backdrop/catalog/components/LiquidBottomTabs.kt) | 液态玻璃导航与交互组件 |
| [Shapes](https://github.com/Kyant0/Shapes) | 胶囊轮廓；来源与许可证见 [第三方声明](../Android/THIRD_PARTY_NOTICES.md) |
| [Markwon](https://github.com/noties/Markwon) | AI Markdown 渲染 |
| [阿里云 OSS SDK](https://github.com/aliyun/aliyun-oss-java-sdk) / [听悟 SDK](https://github.com/aliyun/alibabacloud-java-sdk/tree/master/tingwu-20230930) | 媒体存储与转写 |

更多说明：[后端接口与配置](../Server/README.md) · [Android 开发与测试](../Android/README.md) · [作品介绍](work-introduction/FragmentsPicker_作品介绍.md) · [项目规划](PROJECT_PLAN.md) · [听悟接入](https://help.aliyun.com/zh/tingwu/offline-transcribe-of-audio-and-video-files)。依赖版本以 `Server/pom.xml` 和 Android Gradle 文件为准。
