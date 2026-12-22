# 专题学习：真实资料的共享组织

## 本模块交付

实现手动专题的持久化与 `/api/v1/topics` API，为接下来的 Android 专题页面、学习路径和实践任务提供真实资料基础。一个视频可属于多个专题；专题直接查询视频已有的 `knowledge_segments`，不复制原文、笔记、卡片或索引。暂不生成 AI 推荐专题、七天计划、测验或行动项，不把收藏数量当成掌握程度。

新增增量迁移 **V46**：`learning_topics`、`learning_topic_fragments`；不修改 V1～V45，不批量处理旧资料，不调用模型，不增加计费或复习事件。迁移测试覆盖有真实旧数据的 V45 升级、中文数据保留和重复迁移。

## 接口契约

全部从已认证身份取当前用户，不接受模型或客户端指定业务用户。成功读取/写入响应带 `Cache-Control: no-store`。

| 方法与路径（前缀 `/api/v1/topics`） | 参数与结果 |
|---|---|
| `POST /` | `{requestKey,name,description}`；创建并返回专题 |
| `GET /` | `keyword?`、`fragmentId?`、`before?`、`limit=20`；本人专题列表 |
| `GET /{id}` | 专题信息、手动编辑版本、当前视频/片段数量 |
| `PUT /{id}` | `{revision,name,description}`；改名/说明 |
| `DELETE /{id}` | `expectedRevision`；删除专题，204 |
| `PUT /{id}/fragments/{fragmentId}` | `{revision}`；加入本人的视频，返回最新专题 |
| `DELETE /{id}/fragments/{fragmentId}` | `expectedRevision`；移出视频，返回最新专题 |
| `GET /{id}/fragments` | `keyword?`、`before?`、`limit=20`；当前视频、作者、来源主机、真实处理状态及片段数 |
| `GET /{id}/segments` | `fragmentId?`、`keyword?`、`before?`、`limit=20`；共享片段及原始 ID、时间、笔记和当前版本 |

分页按 ID 倒序，最多 50 条，返回 `items` 和 `nextBefore`，不以总数分页。`keyword` 最多 128 码点，按字面子串匹配，不把 `%`/`_` 当通配符；专题查名称/说明，视频查标题/作者，片段查笔记/标题。这里是组织内筛选，不声称完成自然语言、原文/OCR或向量检索。`fragmentId` 反向过滤能查询该视频已加入哪些专题；未知或其他账号视频均返回空集合，不泄漏归属。

名称去除首尾空白后为 1～80 Unicode 码点，说明为 0～2000 码点、允许换行；拒绝非法代理项与控制字符，名称不允许纯不可见字符。名称区分大小写/重音，同一用户的有效专题不可重名，不同用户可同名。`description=null` 表示空说明。专题输出不含创建请求标识/摘要、用户 ID 或私有 OSS 地址。

## 重试与并发

创建必须带规范小写 UUID `requestKey`。原规范化名称/说明的摘要固定保存：同键同内容重试返回当前专题（改名后仍返回同一专题），同键不同内容返回 `409 TOPIC_REQUEST_REUSED`，不静默覆盖。

所有手动修改先锁用户，再锁专题；加入视频还锁本人视频，和现有来源删除的顺序一致。修改/成员操作携带当前专题 `revision`；真正改变数据时递增，一次紧邻的相同重放只返回现状、不递增。过旧版本或不同内容返回 `409 TOPIC_CHANGED`，客户端必须刷新，不自动重放过时操作。创建重名或重命名冲突返回 `409 TOPIC_NAME_EXISTS`。

专题 `revision` 描述手动专题修改，不是全库同步游标。视频删除/片段增删改由共享查询与外键立即反映，可能改变数量而不递增专题版本；后续离线同步需要单独的事件游标，不能借用此字段。

删除专题只移除成员关系并清空专题名称/说明；保留最小请求摘要/版本墓碑，防止丢失回执的旧创建请求意外复活。旧创建请求返回 `410 TOPIC_DELETED`，墓碑不出现在列表/详情中；新请求可以复用已删除的专题名称。重复紧邻删除幂等，旧视频、笔记和复习卡不会删除。删除账号时，专题墓碑也随账号清理。

## 共享及来源删除

- 视频在处理中也可加入专题，列表保留其真实 `QUEUED`/`FAILED` 等状态，不假装整理完成。
- 同一视频的现有片段（包含真实标记的 `sourceOrigin`）可在多个专题读取；以后保存的片段自动出现，编辑笔记只修改一份。
- 移出视频不删除视频或片段，不影响其他专题；删除片段只使专题中的该片段消失。
- 复用现有视频删除流程时，外键清除该视频的全部专题成员关系；复合外键同时保证用户、专题和视频归属一致。专题本身保留为可继续使用的空专题。
- `GET /{id}/segments` 可继续用返回的片段 ID 调用原 `/segments/{id}` 读取证据，或用视频 ID/起止时间回看，引用不使用临时 OSS 签名地址。

## 可重复验证

```powershell
$env:MAVEN_ARGS='-o -Dtest=TopicIntegrationTest,TopicMigrationTest,DatabaseMigrationTest,ContentIntegrationTest,DailyRecapIntegrationTest,LoginIntegrationTest'
& ./Server/scripts/Test-MySql.ps1
```

该命令使用真实隔离 MySQL、Flyway、MyBatis 和带鉴权的随机端口 HTTP；覆盖同视频多专题、共享编辑/新增/删除、请求重放、并发版本竞争、分页、非法输入、复合外键、跨账号隔离和旧功能回归。本模块不新增外部服务；不把这里的 HTTP/MySQL 验证当作 Android 页面或 AI 学习计划验收。

[Android 专题页面](LEARNING_TOPICS_ANDROID.md)已接通手动创建/编辑/删除、视频成员管理、共享片段及原片回看；写入确认与精确请求恢复独立于 AI。尚待：AI 推荐草案及显式采纳、受时间约束的有依据学习路径、来源关联的实践任务与真实完成记录、专题离线包。它们仍是完整参赛范围，后续按独立模块测试、提交并推送。
