# 专题离线知识包后端（OFFLINE_TOPIC_V1）

## 交付状态

本模块提供已确认专题的异步知识快照、已有私有关键帧、复习卡与构建时记忆状态、资源增量对比、HTTP 断点下载和资料失效变更流。

**尚未交付：Android 离线包管理页面、Room/FTS、WorkManager 下载队列、飞行模式使用、视频片段缓存和离线事件自动上传。** 本模块和[离线复习同步](OFFLINE_REVIEW_SYNC.md)是其服务端基础，不代表第十二阶段整体验收。减少动画和装饰星空不影响此核心路线。

## 使用流程

所有接口使用现有 Bearer 登录身份；服务端不接受调用方或模型指定 userId。所有路径以 `/api/v1` 开头。

1. `POST /offline-packages/preview`，请求 `{"topicId":1,"includeImages":false}`。预览只读、不调用模型、不读取私有图片字节；返回范围、预计大小、inputFingerprint、限制说明与是否启用工作器。
2. 用户确认后 `POST /offline-packages`：

```json
{
  "version": "OFFLINE_TOPIC_V1",
  "requestKey": "00000000-0000-0000-0000-000000000001",
  "selection": {"topicId": 1, "includeImages": false},
  "expectedFingerprint": "使用预览返回的64位小写十六进制值",
  "confirmed": true
}
```

3. 读取 `GET /offline-packages/{id}`，等待 READY。重复 requestKey+相同请求返回原任务，修改请求体返回409。
4. 下载 `GET /offline-packages/{id}/manifest`。清单包括文档摘要、资源SHA-256、字节数、MIME和总字节数。`includesVideoClips=false`。ID仅对当前服务器实例有效。
5. 下载 `/offline-packages/{id}/resources/{sha256}`，校验字节数和摘要，写临时文件，校验全部文档与帧引用后再原子启用本地包。服务端资源名不含用户路径，返回不含私有OSS地址或模型向量。
6. 从清单 DOCUMENT 读取 JSON：`knowledge`沿用 `PORTABLE_KNOWLEDGE_V1`；包含原文、时间片段、笔记、OCR、来源、专题、概念与卡片。`reviewStates`只是构建时调度快照，不是真实掌握程度；联网后单独对账复习状态。

## 资源与同步协议

- GET/HEAD 清单和资源均提供强ETag、Accept-Ranges、Content-Length、no-store。GET支持单一闭区间、开放区间和后缀Range；越界/多区间返回416及 `Content-Range: bytes */长度`。
- 客户端续传使用 `Range: bytes=已存长度-` 与 `If-Match: "清单中的SHA"`。不匹配412，删除临时文件后重新读取清单。If-Range强ETag不匹配时返回完整200，客户端必须重置临时文件而不是追加。HEAD忽略Range；If-None-Match命中返回304。
- HTTP语义依据 [RFC 9110](https://www.rfc-editor.org/rfc/rfc9110.html)，区间解析使用 [Spring HttpRange](https://docs.spring.io/spring-framework/docs/6.2.19/javadoc-api/org/springframework/http/HttpRange.html)。不支持多段multipart范围。
- `POST /offline-packages/{id}/delta`：`{"version":"OFFLINE_TOPIC_V1","knownResources":["本地已经校验的资源SHA"]}`，返回 download/reuse/remove 与 downloadBytes。服务端不会把客户端声称拥有的SHA当作真实校验结果。remove只针对当前包；共享缓存必须由客户端引用计数，禁止删除其他专题仍引用的资源。
- `GET /sync/offline-packages?after=0&limit=50` 返回当前用户 highWatermark、固定 through、nextAfter、items。后续分页固定through直到nextAfter=through，再开始下一轮。游标超过服务端head返回409；迁移服务器后先清理本地游标。
- 每用户head行锁串行分配序号，变更与业务事务一起提交，避免全局自增序号先分配后提交造成永久漏读；不同用户独立。续租不增长revision、不产生变更。
- 资料更新/删除通过数据库触发器在同事务内INVALIDATED、清除字节并生成撤销事件。概念和关系偏好变更采用保守的当前用户全包失效；一般视频/专题资料局部失效。已过期或取消包仍在来源删除时接收撤销。复习评分不使知识包失效。
- 客户端恢复联网后必须先处理撤销，再展示在线知识；断网时客户端无法获知远程删除。退出账号应立即清理对应离线文件和事件，不能只等待服务器变更。用户删除会级联清理服务端包、字节和变更流。

## 任务与运行配置

`GET /offline-packages?before=ID&limit=20`分页。`POST /{id}/pause|resume|cancel|retry` 请求 `{"expectedRevision":1,"confirmed":true}`。

状态：PENDING → RUNNING → READY；还包括PAUSED、FAILED、CANCELLED、EXPIRED、INVALIDATED。操作有revision防覆盖、相同目标状态的一次重放支持；暂停/取消会隔离旧租约并清除资源。正在进行的一次OSS读取不会瞬间中断，但后续步骤及发布会拒绝旧租约。失败需用户显式重试，最多三次失败；过期租约自动回收，尝试计数不重置。每任务总构建时间上限十五分钟。

默认单后台工作器，CPU运行，无新付费调用；只复制已存在的分析结果和用户资料，不重新推理。默认200视频、2048资源、单资源16MiB、单包64MiB、每用户5个保留任务、7天服务端资源期限。私有JPEG延续现有3MiB限制。底层导出服务已有快照/行数上限仍生效，超限报错而非静默截断。包期限仅为服务端下载期限，不替代客户端来源撤销策略。

配置见application.yml的 `fragpicker.offline-packages`，环境变量 `OFFLINE_WORKER_ENABLED`、`OFFLINE_POLL_DELAY`、`OFFLINE_LEASE_DURATION`、`OFFLINE_RETENTION`、`OFFLINE_MAX_VIDEOS`、`OFFLINE_MAX_RESOURCES`、`OFFLINE_MAX_ASSET_BYTES`、`OFFLINE_MAX_PACKAGE_BYTES`、`OFFLINE_MAX_RETAINED`。资源目前受限存于MySQL；生产需评估备份、数据库包大小与磁盘预算，不能当作无限媒体仓库。

V55增量创建offline_packages、offline_package_assets、offline_sync_heads、sync_changes及来源触发器/过程，不回填历史包。迁移账号需要CREATE ROUTINE和TRIGGER权限；运行账号按部署环境配置触发器DEFINER权限。先备份数据库再正常Flyway前向升级，不在生产删除V55或修改既有迁移。代码回退仅恢复源码，数据库恢复使用经核验备份及对应版本服务。

## 验证入口

```powershell
$env:MAVEN_ARGS='-o -Dtest=DatabaseMigrationTest,OfflinePackageProtocolTest,OfflinePackageCodecTest,OfflinePackageRangesTest,OfflinePackageIntegrationTest,ExportIntegrationTest,OfflineReviewSyncIntegrationTest'
./Server/scripts/Test-MySql.ps1
```

测试使用独立真实MySQL；图片适配器通过真实OSS SDK访问本地JPEG契约服务，并非真实生产OSS联调。设备测试 `OfflinePackageApiDeviceIntegrationTest`使用打包后端、真实工作器与模拟器上的认证HTTP，验证中文文档、分段续传重组校验与来源撤销；它不是飞行模式或离线UI验收。真实外部云端测试与有条件跳过测试另行记录，不由模拟契约测试替代。
