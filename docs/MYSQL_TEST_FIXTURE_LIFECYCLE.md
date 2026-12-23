# Windows MySQL 验收环境：空间与临时数据生命周期

`Server/scripts/Test-MySql.ps1` 仅建立独立的本机 MySQL 测试实例，不导入或清理生产库、Core 长期真实验收库或历史测试目录。

## 默认行为

1. 在创建目录前检查工作区所在磁盘的可用空间，默认至少 2048 MiB；在构建和 Android 联调前再次检查。
2. 创建唯一 `.tools/mysql-test-<32位GUID>` 与 `fixture-owner.json`，本次调用在内存中持有相同 nonce。
3. MySQL 就绪后，在建库、改密码前通过只读 `SELECT @@datadir, @@port` 确认实际服务就是新建目录与分配端口。不匹配则终止，不执行 schema 写入，也不向未知端口发送 shutdown。
4. 无论测试成功或抛错，都先停止本次持有的 API/MySQL 进程对象并等待退出；仅在已核对服务身份时调用该实例的 mysqladmin shutdown。
5. 校验目录边界、所有权标记、进程退出、端口关闭，以及数据目录无重解析点/目录联接后，只移除本次 `data` 子目录。
6. 保留初始化/运行日志、所有权标记和 `cleanup.json`；始终在嵌套 finally 中还原环境变量。

空间不足、身份不符、服务仍在运行、端口不确定、链接或删除失败都会使验收失败，不以“未清理”或“没有运行测试”冒充通过。检查不等于独占磁盘配额，其他进程仍可能在检查后消耗空间。

## 命令

```powershell
# 原有完整回归默认行为不变；本次只改生命周期，不代表全部旧测试都已修复。
./Server/scripts/Test-MySql.ps1 -MySqlBin 'C:/Program Files/MySQL/MySQL Server 8.0/bin'

# 明确限定当前模块的 Maven 测试，离线使用已缓存依赖
./Server/scripts/Test-MySql.ps1 -MySqlBin 'C:/Program Files/MySQL/MySQL Server 8.0/bin' -Offline -TestSelection 'SearchServiceTest,SearchSourceFilterTest'

# 明确保留本次测试数据库用于排查；日志默认一直保留
./Server/scripts/Test-MySql.ps1 -MySqlBin 'C:/Program Files/MySQL/MySQL Server 8.0/bin' -KeepTestData -MinimumFreeMB 4096

# 纯 PowerShell 文件系统/端口/进程/路径保护用例，无需 Pester 或真实云服务
./Server/scripts/tests/Test-MySqlFixtureLifecycle.ps1
```

- `-TestSelection` 是单个受限 Maven Surefire 模式参数（类/包名、`*`/`?`、逗号、`#` 与 `+` 方法组合），不改变未指定时的完整 `verify`；不与 `-Gradle` 组合。不限制 Android 测试类，后者仍由已有 `-AndroidTestClass` 指定。
- `-Offline` 映射 Maven `-o` 或 Gradle `--offline`；未缓存依赖时应失败，不隐式联网。
- `-KeepTestData` 对成功和失败运行都有效，但仍先停止实例并检查身份/目录边界。只用于明确需要保留数据的排查。
- 默认也清理失败运行的数据；如需保留具体失败数据，应事先开启 `-KeepTestData`。失败日志保留，不自动重试写操作。
- 强制结束 PowerShell、断电或宿主故障可能使 finally 未执行；旧目录不会被其他运行自动回收。没有所有权标记的历史目录也不会被新脚本扫描删除。
- 链接、占用端口、活跃进程或所有权异常会保留数据并报错，交由操作者核对，不能靠放宽路径检查处理。

## 验收范围

测试区分 PowerShell 合成文件/监听器保护用例和实际 MySQL/HTTP/Java 回归。实际验证覆盖默认清理、显式保留、Maven 失败后的清理、空间不足时不创建目录，以及环境变量还原。并不代替全部 AndroidAuth 设备链路、正式部署、冷启动或完整参赛功能验收。
