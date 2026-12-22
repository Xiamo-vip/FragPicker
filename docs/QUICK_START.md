# FragPicker 可用版本启动

当前主线提供账号、分享投喂、人工重试、历史与日总结、片段检索/字幕定位/笔记、多模态证据、知识星图、观点对比和有来源的 AI 对话。先保障收集—理解—检索—回放—可信问答核心链路，附加功能后置。原有12个基础服务默认 true；新增视觉处理和新增模型分析能力仍按下面的独立开关显式开启。云工作器关闭时，任务停留在相应阶段，不代表完整处理成功。

## Android

安装交付的 `FragPicker-preview.apk`，Android 最低为8.0（API 26）。这是使用开发签名的可安装预览版，升级时需要同一签名；正式签名发布随后单独处理。APK 连接当前工作目录配置的 `https://api.fragpicker.xiamoi.top`。首次使用创建账号，然后登录；设置页切换主题或退出。投喂支持粘贴与系统分享，回顾页选择日期，对话页查找已完成整理的内容。

自行构建：

```powershell
$env:JAVA_HOME = '<本机 JDK 21 目录>'
.\Android\gradlew.bat -p Android '-PAPI_BASE_URL=https://api.fragpicker.xiamoi.top' :app:assembleDebug
```

输出为 Android/app/build/outputs/apk/debug/app-debug.apk。真机使用局域网 HTTP 地址时不能绕过应用网络限制；请提供 HTTPS 后端。模拟器联调可用 `-PAPI_BASE_URL=http://10.0.2.2:18080`。

## Windows 后端

需要 JDK 21 与 MySQL 8.0/8.4。先用本机管理员执行 Server/scripts/init-local-mysql.sql，按注释单独建立 fragpicker 账号及授权；脚本不会清空已有数据库。表结构由 Flyway 增量迁移；当前主线最新为 V43，以 `Server/src/main/resources/db/migration/` 为准，不清空旧数据库。先做好现有数据库备份，不手工重建旧表。

1. 将 Server/.env.example 复制为 Server/.env；填写本机数据库密码、稳定的 JWT_SIGNING_KEY 和阿里云/听悟凭据，原有基础流程默认启用，新增分析能力仍默认关闭。凭据文件被 Git 忽略，不要提交。
2. 保留现有 AI_CHAT_API_KEY 环境变量，或在本机 .env 填写。聊天模型示例使用已验证的 deepseek-flash，可替换成供应商实际支持的模型。
3. 在仓库根目录执行下面命令。已有进程环境变量优先于 .env；值按字面读取，不执行表达式，也不支持行末注释。Java 进程启动后修改变量需重启生效。

```powershell
$env:JAVA_HOME = '<本机 JDK 21 目录>'
.\Server\mvnw.cmd -f Server/pom.xml verify
.\Server\scripts\Start-Server.ps1 -Check
.\Server\scripts\Start-Server.ps1
```

单独生成 JWT 密钥的示例：`[Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))`。生成一次后保存在本机配置，同一部署保持不变。

已有 JAR 可以用 `-JarPath '<JAR 的绝对路径>'`，配置文件可用 `-EnvFile '<本机 .env 的绝对路径>'`。Check 只验证变量与工作器依赖，不代表连通性成功。启动后访问 http://localhost:18080/actuator/health 确认 UP；默认 bootstrap 只提供健康检查，启动脚本固定启用真实业务的 database profile。

Linux 使用同一 JAR，向服务进程注入 .env.example 所列环境变量，再运行 `java -jar fragpicker-server-0.1.0-SNAPSHOT.jar --spring.profiles.active=database`。Android 的 HTTPS 地址需由反向代理转到该服务；SSE 路径 `/api/v1/chat/` 关闭代理缓冲并允许至少240秒读取超时。

## 稍后启用云链路

源码默认值、.env.example 与启动脚本均默认启用全部12个服务开关：AI_CHAT_ENABLED、PARSEVIDEO_ENABLED、OSS_ENABLED、TINGWU_ENABLED、INGESTION_WORKER_ENABLED、MEDIA_WORKER_ENABLED、TRANSCRIPTION_WORKER_ENABLED、KNOWLEDGE_ENRICHMENT_ENABLED、KNOWLEDGE_INDEX_ENABLED、DIGEST_WORKER_ENABLED、DIGEST_SCHEDULE_ENABLED、MEDIA_CLEANUP_ENABLED。

启动器支持当前模板中的 `VISUAL_`、`CONCEPTS_`、`CLAIMS_`、`AI_USAGE_`、`IMAGE_SEARCH_` 等应用配置，不允许覆盖 PATH 等非应用变量。已有 .env 或进程环境中的 false 优先于源码默认值，更新后请检查这些配置并重启。需要正确的私有 Bucket、Endpoint、AccessKey、听悟 AppKey 和模型配置；缺少必需配置会在启动时提示错误。仅开启开关不能代替真实云联调。重新提交不确定的云转写前会要求确认可能产生的费用。

真实 OSS/听悟→转写→入库→安卓播放验收按用户要求延期。现有服务健康检查不代表它已更新到本次源码；部署时应替换 JAR 并重启。已签名媒体地址过期时重新获取，删除后不再向客户端生成播放地址。


## 新增能力保持显式开启

| 配置 | 默认 | 依赖与行为 |
|---|---|---|
| VISUAL_CLIENT_ENABLED | false | 需要MEDIA_WORKER_TOKEN，连接内部Python媒体服务，不直接向Android开放 |
| VISUAL_WORKER_ENABLED | false | 需要VISUAL_CLIENT_ENABLED和OSS_ENABLED；只在后台运行媒体分析 |
| VISUAL_SEMANTIC_ENABLED | false | 可选本地CLIP，模型未准备好时保留OCR/画面结果 |
| CONCEPTS_EXTRACT_WITH_ENRICHMENT | false | 在已有增强请求中提取有据概念，不单独启用模型 |
| CLAIMS_EXTRACT_WITH_ENRICHMENT | false | 在已有增强请求中提取原文观点 |
| CLAIMS_COMPARE_WITH_ENRICHMENT | false | 必须同时开启观点提取，不自行开启聊天模型 |
| CLAIMS_MANUAL_COMPARE_ENABLED | false | 必须已有AI_CHAT_ENABLED；客户端预览并明确确认后才创建任务 |

VISUAL_INDEX_REFRESH_ENABLED和CONCEPTS_ON_FIRST_INDEX为已有本地整理行为，默认true，不代表云端付费分析自动开启。`AI_USAGE_`配置的是费率估算，未配置不等于免费；预算与确认机制见[用量说明](USAGE_BUDGETS.md)。不要为通过启动检查而一次性开启所有可选能力。

核心启动配置回归：

```powershell
./Server/scripts/Test-StartupConfiguration.ps1
```

该测试仅使用合成配置，验证当前`.env.example`、可选能力默认值、依赖、环境变量优先级及异常后还原。不连接数据库、听悟、OSS或聊天供应商；`Start-Server.ps1 -Check`也不是连通性、模型推理、迁移或完整核心链路验收。视觉服务运行方法见[MediaWorker说明](../MediaWorker/README.md)。

## 复习卡片后端

当前已提供来源绑定的手工问答卡 CRUD，详见 [复习卡片接口与验证](REVIEW_CARDS.md)。已增加 [FSRS 评分与调度](REVIEW_SCHEDULING.md)，Android 手工制卡与复习页面已接入，真实隔离后端设备验证命令见调度文档；私有 OSS 实际回放和 AI 出题仍需单独验收。
