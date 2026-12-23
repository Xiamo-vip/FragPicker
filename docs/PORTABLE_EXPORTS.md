# 可携带知识导出：后端任务与文件链路

## 当前交付与总计划的位置

实现 `/api/v1/exports` 持久任务、预览确认、取消／清除文件、领取租约、重启恢复、文件校验和过期清理。当前格式为 JSON、Markdown ZIP 和 Obsidian ZIP；范围为视频、指定保存片段、专题、全库。原有数据和接口不改写，V54 仅增量新增导出存储及删除清理触发器，不批量生成历史导出，不调用模型。

这不是整个导出阶段完成：Android 保存／分享页面、PDF、Anki APKG、PNG、音频、思维导图、真实 Obsidian／Anki 应用验收仍需后续独立交付。JSON 是版本化的知识数据包，不是包含账号、聊天、全部学习历史的数据库备份，也尚未提供导入 API。

## 数据与来源

- 原标题与 AI 展示标题分别保留；视频作者、平台、收藏笔记、摘要、转写、时间区间保留来源。
- 保存片段包含用户笔记、版本、来源类型和证据；复习卡包含当前题目、答案、题型及结构化内容。
- 画面包含时间、OCR 原文、视觉描述及模型字段；自动描述与摘要明确标注模型推断，不包装成直接事实。
- 专题元数据、所属专题、收藏意图、概念提及和关系原始依据／用户偏好进入 JSON 清单。Obsidian 笔记生成视频↔片段、视频↔概念的可解析链接。
- 指定片段范围只包含选定片段、关联卡片、相交原句和区间内画面；相交原句保留完整上下文，不谎称截断时间就是原始证据时间。整视频摘要和收藏笔记不会混入片段导出。
- 来源用服务器实例内稳定视频 ID、片段 ID 和毫秒区间标识；不把私有 OSS key、Bucket、临时签名播放地址、任务令牌、账号凭据或向量数组作为笔记资产导出。用户原文中自行写入的 URL 原样作为文字保留。
- 未请求图片时明确标识 `NOT_REQUESTED`；请求图片时通过所有权校验后的私有 OSS SDK 读取，校验大小、SHA-256 和 JPEG 边界，按内容摘要复用图片。JSON 内嵌 Base64；ZIP 包含真实 JPEG，相对路径不依赖联网签名。

## 文件布局与兼容性

```text
manifest.json                 版本、选择范围、来源指纹、生成时间、完整结构化内容
index.md                      导航
videos/video-数字.md           原文、图文画面和知识入口
segments/segment-数字.md       笔记、证据和当前复习卡
concepts/concept-数字.md       概念提及与来源入口
assets/摘要.jpg                用户明确请求的私有关键帧
```

Markdown 使用相对路径；Obsidian 包使用库根目录路径 Wikilinks。文件名只使用服务端数字 ID／校验摘要，用户标题不参与路径。用户原文放入缩进代码块，标题转义，不把内容转换为可执行 HTML。语法依据：[Obsidian 内部链接](https://obsidian.md/help/links)、[嵌入文件](https://obsidian.md/help/embeds)。格式契约和资源可读取验证不等同于已经完成桌面应用实际导入验收。

## API

| 方法与路径 | 行为 |
|---|---|
| `POST /exports/preview` | 只读解析范围、数量、资源大小和当前内容指纹；不下载图片、不生成任务 |
| `POST /exports` | 确认后提交不可变 UUID、选择范围、格式和预期指纹；异步返回 202 |
| `GET /exports` | 当前用户任务倒序分页，`before`、`limit=1..50` |
| `GET /exports/{id}` | 读取状态、版本、字节数、校验摘要和到期时间；不返回内容快照或租约 |
| `POST /exports/{id}/cancel` | 确认取消待处理任务，或清除已完成文件；校验 `expectedRevision` |
| `GET /exports/{id}/file` | 鉴权下载，重新核对来源、有效期、长度与摘要；`no-store`、附件文件名、`nosniff` |

全部接口前缀为 `/api/v1`，身份只取实际认证用户；请求拒绝额外字段、字符串／浮点 ID、重复 ID、重复字段和伪布尔值。

范围 JSON 必须恰好包含：`scope`、`ids`、`includeImages`。`VIDEO`／`SEGMENTS` 为 1～200 个唯一正整数，`TOPIC` 恰好一个，`LIBRARY` 为空列表。ID 规范化排序；相同集合顺序不同不构成新意图。

```powershell
$base='https://api.fragpicker.xiamoi.top/api/v1/exports'
$headers=@{Authorization="Bearer $env:FRAGPICKER_ACCESS_TOKEN"}
# 替换为自己的专题 ID；图片复制由此显式选择。
$selection=@{scope='TOPIC';ids=@(1);includeImages=$true}
$preview=Invoke-RestMethod "$base/preview" -Method Post -Headers $headers -ContentType 'application/json' -Body ($selection|ConvertTo-Json -Depth 8)
$body=@{requestKey=[guid]::NewGuid().ToString();selection=$selection;format='OBSIDIAN_ZIP';expectedFingerprint=$preview.inputFingerprint;confirmed=$true}
$receipt=Invoke-RestMethod $base -Method Post -Headers $headers -ContentType 'application/json' -Body ($body|ConvertTo-Json -Depth 8)
$id=$receipt.job.id
$job=Invoke-RestMethod "$base/$id" -Headers $headers
while($job.state -in @('PENDING','RUNNING')){Start-Sleep 2;$job=Invoke-RestMethod "$base/$id" -Headers $headers}
if($job.state -ne 'SUCCEEDED'){throw "导出未完成：$($job.state) / $($job.errorCode)"}
Invoke-WebRequest "$base/$id/file" -Headers $headers -OutFile './FragmentsPicker-knowledge.zip'
```

## 状态、恢复与删除

- 提交在用户锁下校验预览指纹并持久化；同 UUID／正文重放仅返回原任务，不重建成功、失败、过期或已失效文件。改变格式／范围／确认内容而复用 UUID 返回冲突。失败后用户重新预览、用新 UUID 明确提交，不偷偷改写原确认。
- `PENDING → RUNNING → SUCCEEDED`；失败、取消、来源失效、过期分别为 `FAILED / CANCELLED / INVALIDATED / EXPIRED`。工作器开始时已发现源变化会以 `FAILED / EXPORT_SOURCE_CHANGED` 结束；完成／下载核对发现变化则失效文件。
- 单工作器逐个处理；失效租约可重领，最多三次，旧租约不能续期、覆盖取消状态或提交成功。打包过程检查租约；取消不承诺瞬时中止正在进行的存储读取。
- 完成前和下载前再核对当前源数据指纹。源变化不会发布或下载旧包。完成文件只保留有限时长，不提供公开静态下载能力。
- 视频／保存片段／概念删除、卡片／专题软删除，在同一数据库事务内保守清除该用户全部有效导出字节并失效任务。MySQL 用户删除通过外键级联清除任务与文件。此行为故意偏保守，不仅清理单个受影响包。
- 定时和到期下载均会清除过期字节；用户可明确取消／清除完成文件。已下载到用户设备的副本不会被服务器远程删除。

## CPU、内存与配置

| 环境变量 | 默认值 |
|---|---:|
| `EXPORT_WORKER_ENABLED` | `true`（只处理用户主动提交的任务） |
| `EXPORT_POLL_DELAY` | `5s` |
| `EXPORT_LEASE_DURATION` | `5m` |
| `EXPORT_RETENTION` | `24h` |
| `EXPORT_MAX_VIDEOS` | `1000` |
| `EXPORT_MAX_ROWS` | `100000` |
| `EXPORT_MAX_SNAPSHOT_BYTES` | `16777216` |
| `EXPORT_MAX_ARTIFACT_BYTES` | `33554432` |

每账号最多保留 20 个待处理／运行／可用文件任务。数据库轻量长度预检先于读取大型原文；逐个数据集累计行数，超限立即失败，不把截断结果伪装成全库导出。片段范围的内存预检也受所属视频原始材料体积限制。图片单张最多 3 MiB，并受现有 OSS 配置的更小上限约束。压缩级别 1，避免为较小文件过度消耗 CPU；打包续租回调设 15 分钟上限。没有增加 AI 调用或新付费模型能力，复制图片仍会消耗既有存储流量。

## 验证

```powershell
$env:MAVEN_ARGS='-o -Dtest=ExportProtocolTest,ExportIntegrationTest,DatabaseMigrationTest,OssStorageContractTest,PeriodicReportCoreTest'
./Server/scripts/Test-MySql.ps1
```

测试使用一次性真实 MySQL、真实 Spring 鉴权 HTTP、真实 OSS SDK 对本地确定性资源服务读取 JPEG；不是模拟数据库或真实 OSS 云联调。验证确认与重放、跨账号隔离、租约重领与取消隔离、源变化、删除与过期清理、失败提交、资源上限、JSON 重读、ZIP 解压、图片解码、链接引用与中文内容。`EXPORT_EVIDENCE_DIR` 可指向独立目录，保存实际生成的三种格式供再次检查。

### 打包 JAR 的实际客户端 API 链路

```powershell
$env:ANDROID_HOME='D:/Android/Sdk'
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
$env:ANDROID_SERIAL='emulator-5586'
$env:MAVEN_ARGS='-o -Dtest=ExportProtocolTest,ExportIntegrationTest,DatabaseMigrationTest,OssStorageContractTest,PeriodicReportCoreTest,AndroidKnowledgeFixtureTest'
./Server/scripts/Test-MySql.ps1 -AndroidAuth -AndroidKnowledgeFixture -AndroidTestClass com.fragpicker.android.ExportApiDeviceIntegrationTest
```

该门禁运行打包后的生产 JAR 和真实导出工作器；仅为此测试显式开启免费工作器并设为一秒轮询。Android 使用正常认证 API 验证预览零任务、确认提交、完成后 JSON 下载、原请求重放、清除文件后不可下载和零模型用量。该 API 门禁本身不覆盖页面或系统保存。Android 导出页面、系统文件回读与受控分享已接入，入口、边界和独立设备门禁见 [ANDROID_EXPORTS.md](ANDROID_EXPORTS.md)。
