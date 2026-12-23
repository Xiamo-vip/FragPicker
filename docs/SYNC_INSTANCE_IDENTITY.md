# 离线复习的数据库实例绑定

## 为什么需要

本项目的视频、卡片和专题 ID 属于单个逻辑数据库实例。相同地址部署了重建后的数据库时，旧设备不能仅凭卡片 ID/版本把历史评分写入同 ID 的新资料。这里新增的是离线同步基础协议，不是已完成离线评分 UI 或自动上传。

V56 仅新增 `server_instance` 单行表，用 MySQL 生成并持久化标准小写 UUID。正常进程重启、用户新增、包过期都不改变它；完整数据库备份/恢复必须包含此行。新建数据库自然得到新标识。读取时不补写、不按 JVM 重新生成、不对损坏记录回退，且没有修改实例标识的业务 API。它不是密码、bearer 或任何用户的权限证明。

## API

认证后的 `GET /api/v1/sync/identity` 返回：

```json
{"version":"SERVER_IDENTITY_V1","instanceId":"10000000-0000-4000-8000-000000000001"}
```

示例 UUID 只是格式示例。返回 `Cache-Control: no-store`，无账号/账号停用时仍拒绝访问。离线包创建、列表、状态/动作返回的原 Meta 增加 `serverInstanceId`；原知识包清单及资源字节不变，`OFFLINE_TOPIC_V1` 和原鉴权与摘要校验方式保留。旧 Android 元数据解析忽略新增字段，原严格清单仍可读取。

客户端对以下三个接口可以提供 `X-FragPicker-Instance`：

- `POST /api/v1/sync/reviews`
- `POST /api/v1/sync/reviews/state`
- `POST /api/v1/sync/reviews/receipts`

标准小写 UUID 不匹配时返回 HTTP 409 / `SYNC_INSTANCE_CHANGED`；非法/拼接/非标准标识返回 HTTP 400 / `SYNC_INSTANCE_INVALID`。不将这些情况转换为成功回执或普通单项可重试结果。全部接口仍使用当前认证用户，不接受模型指定用户 ID。

为保留既有客户端兼容性，不带此头的请求保持原行为，**并不具有实例绑定保护**。原 JSON 协议严格字段与版本不变；新客户端必须将下载时得到的实例标识与包及 outbox 一起保存，并对上传和对账提供同一个值，不能在服务器变化后把旧事件直接重新绑定到当前实例。

## 事务边界

批量入口保留 `NOT_SUPPORTED`，每条评分经独立事务代理提交。写入事务内使用 `SELECT ... FOR SHARE` 校验实例，再调用原共享 FSRS 调度服务；标识行的共享锁在评分提交前保留，不只依赖上传前的一次 HTTP 预检。原事件 UUID、题目版本、用户归属与幂等账本继续生效。只读状态/收据也在各自一致性事务中验证预期实例。

锁语义参见 [MySQL 8.0 锁定读取](https://dev.mysql.com/doc/refman/8.0/en/innodb-locking-reads.html)。测试通过独立数据库连接实际更新标识，验证评分事务提交前更新被共享锁阻塞、提交后可更新；并验证预检后更换标识会在实际写入处被再次拒绝。

## 客户端后续接入

当前 Android 本机库已有持久事件 UUID，但旧包没有绑定实例字段。后续客户端迁移必须保留旧事件；仅凭读取当前 `/sync/identity` 不能证明旧包来自当前数据库，应重新核对原下载元数据/清单或重新下载，不将不明来源旧事件自动升级为可上传。已绑定事件不因下载链接到期而换身份，也不因缓存清理而丢失原绑定。实例冲突保留事件并显式告知，不改 UUID、不改复习时间、不自动发往新实例。

本模块不改变在线普通评分端点，不增加付费模型调用、推送、自动批量升级或学习效果宣称；真正的离线评分交互、自动同步与飞行模式复习还需客户端闭环验收。

## 验证入口

```powershell
$env:MAVEN_ARGS='-o -Dtest=SyncIdentityServiceTest,SyncIdentityIntegrationTest,OfflineReviewProtocolTest,OfflineReviewSyncIntegrationTest,ReviewScheduleIntegrationTest,OfflinePackageIntegrationTest,DatabaseMigrationTest'
./Server/scripts/Test-MySql.ps1
```

实际客户端门禁使用正常鉴权、打包 JAR、MySQL、真实包工作器、FSRS 和旧严格清单读取器，不以模拟 HTTP 替代：

```powershell
$env:ANDROID_HOME='D:/Android/Sdk'
$env:ANDROID_SERIAL='emulator-5586'
$env:MAVEN_ARGS='-o -Dtest=SyncIdentityServiceTest,SyncIdentityIntegrationTest,OfflineReviewProtocolTest,OfflineReviewSyncIntegrationTest,ReviewScheduleIntegrationTest,OfflinePackageIntegrationTest,DatabaseMigrationTest,AndroidKnowledgeFixtureTest'
./Server/scripts/Test-MySql.ps1 -AndroidAuth -AndroidKnowledgeFixture -AndroidTestClass com.fragpicker.android.SyncIdentityApiDeviceIntegrationTest
```

资源服务采用本机确定性 OSS SDK 契约服务，并非真实 OSS 云验收；没有新增付费服务调用。门禁测试的评分是合成行为，不据此宣称用户实际记忆改善。

实际设备门禁已通过：90 项本次后端检查、1 项实际 Android SDK 检查均无失败或跳过。校验包元数据实例标识、原严格清单读取、错误实例零写入、原 UUID 重放只计一次，以及不带新请求头的旧正文兼容。
