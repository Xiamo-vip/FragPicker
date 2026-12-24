# 数据库升级与完整后端回归

## 修复对象

本轮不修改 V1～V58 的任何历史 SQL，不增加迁移，也不连接生产数据库。
修复三处过期的测试预期：空库最新版本仍期待 V56、V54 升级仍期待两条迁移、
V55 的实例身份升级仍期待一条迁移。当前明确的发布门禁为 **V58**，
因此分别检查 58、4、3，并保留重跑零迁移、身份稳定及旧数据保留检查。
将来新增 V59 时必须再次人工审阅和更新门禁，不自动使用“扫描到的最新版本”让测试变绿。

原始基线的完整隔离运行观察到 1398 项、3 处失败、0 错误、39 项条件跳过；
三处失败均为上述过期断言。跳过的外部服务、模型或设备验收不算通过。
最终完整运行观察到 **1400 项：1361 通过、0 失败、0 错误、39 条件跳过**，
Maven verify 与隔离 MySQL 包装脚本均退出 0；不是“1400 项全部通过”。
结果与 Surefire XML 汇总逐项核对，最终三个 Java 测试文件与工作区字节一致。

## 新增升级用例

`LegacyUpgradeIntegrationTest` 不是 SQL 模拟器：它在真实 MySQL 上创建 UUID 临时库，
使用项目原始 Flyway 脚本先构造指定旧版本，再升级。
旧业务数据为人工构造夹具，不是复制生产用户资料。

### V16 → V58：数据保留与真实 HTTP 读取

- 旧版本中放入两名用户、BCrypt 密码、刷新令牌、投喂与幂等记录、视频元信息、
  私有媒体指针、转写、知识摘要、逐字稿、旧索引向量、聊天来源、日总结与历史记录。
- 升级前记录每张旧业务表的全部原有列，按原主键排序，保留 NULL、JSON、Unicode、
  时间及二进制向量值；升级后逐列逐行比较。新增列不误判为旧数据变化。
- 特意保留没有 `chunkOrdinal` 的旧来源 JSON；V22 派生列可以是 NULL，
  当前读取接口仍将旧卡片读为兼容的引用。
- 当前 Spring Boot 启动完成后，实际调用登录、按日历史、视频详情、逐字稿、
  聊天历史及日总结 HTTP 接口，不只检查数据库里“还有一行”。
- 第二用户只能读取自己的历史；跨账号的视频和会话返回 404。
- 不重建旧索引、不替换原模型/切块版本、不凭迁移宣称新版语义检索质量。
  媒体指针是夹具，不宣称真实 OSS 文件已下载或可播放。
- 检查没有自动生成视觉、索引补齐、复习、费曼、行动、导出、离线或用量任务。
  反复迁移为零执行，服务实例 UUID 保持稳定。

### V57 → V58：已有任务与控制版本

构造一个已有关键帧任务：PAUSED、进度版本 19、完成一帧、总计两帧，
使用当前帧模型标识、真实格式的帧 SHA 快照及已完成的二进制向量。
升级后原列与向量保持不变，新增 `control_revision` 默认为 1；
数据库按具名约束拒绝 0，过期控制版本的条件更新影响零行，
且没有把进度版本误当成控制版本。
该用例验证持久化与条件更新，不宣称执行了真实媒体模型或完整恢复任务。

## 隔离与资源边界

新用例只接受 `127.0.0.1`、有效端口和 `fragpicker_test` 基础连接，
之后仅迁移刚创建成功的随机库。不使用 Flyway clean、不复用生产库，
所有相关后台 worker 与付费集成均显式关闭。
独立测试库由 `Test-MySql.ps1` 所属的新 MySQL 实例统一回收；
该脚本验证目录标记、实际 datadir/端口、进程结束和端口关闭后才清理本次数据。

完整回归使用 Java 21、离线 Maven、1.5 GiB JVM 堆和最多四个缓存测试上下文。
限制上下文缓存是资源配置，不是减少测试选择或跳过失败用例。
外部服务和设备条件门禁未开启，本轮不把受控替身当作真实云端联调。

## 可复现运行

请使用新的 Server 副本，避免覆盖已验收或正在使用的 JAR。
以下命令从仓库根目录执行，复制时排除真实环境配置与旧构建产物：

```powershell
$env:JAVA_HOME='D:/Java/jbr-21.0.8'
$env:JAVA_TOOL_OPTIONS='-Xmx1536m -Dspring.test.context.cache.maxSize=4'
$copy=Join-Path $env:TEMP ('fragpicker-regression-'+[guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $copy | Out-Null
$env:FRAGPICKER_TEST_COPY=$copy
@'
import os, shutil
from pathlib import Path
target=Path(os.environ['FRAGPICKER_TEST_COPY'])/'Server'
shutil.copytree('Server',target,ignore=shutil.ignore_patterns(
    'target','build','.gradle','.env*','*.log','__pycache__'))
'@ | python -X utf8 -
# 不提供 TestSelection：完整 Maven verify；不传真实服务/设备联调开关。
& pwsh -NoProfile -File "$copy/Server/scripts/Test-MySql.ps1" -MySqlBin 'C:/Program Files/MySQL/MySQL Server 8.0/bin' -Offline
# 只需复验迁移时，另建副本/测试实例并显式选择以下三类：
# -TestSelection 'DatabaseMigrationTest,LegacyUpgradeIntegrationTest,SyncIdentityIntegrationTest'
```

记录完整总数、失败/错误/跳过数、运行环境、实际退出码与清理收据。
本轮的具体运行命令和恢复记录保存在对应本机 `VERIFICATION.txt`。
源码回滚只恢复测试和文档，不是生产数据库降级方案；
恢复旧断言后重现原先的三处失败是预期的回滚对照，不包装成绿色基线。

完整参赛目标还包含真实多平台教学视频、独立评测、性能、部署和真实参与者实验；
本模块不能替代这些验收。
