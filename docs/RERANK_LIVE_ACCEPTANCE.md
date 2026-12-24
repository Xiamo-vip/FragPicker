# 真实客户端重排序链路验收

综合搜索另见 [UNIFIED_RERANK_LIVE.md](UNIFIED_RERANK_LIVE.md)：使用显式正常APK固定值，
区分旧综合接口忽略模式与旧片段接口400的行为，验证融合后的真实设备链路。

## 目的与边界

沿用已有隔离 Core 验收库的真实视频、转写、BGE 索引和私有媒体，验证：

```text
Android MainActivity → 登录归属 → 片段混合检索 → CPU 交叉编码器
    → APPLIED 状态 → 原始来源时间 → 私有视频实际解码和播放推进
```

这不是 Compose 固定响应、Mockito 向量或测试播放器。它仍只是已有单条视频的
端到端功能验收，不替代跨主题质量集、消融、P95 或真实参与者实验。
不新增视频投喂、云端提问、转写、视觉分析、索引重建或复习任务。
读取已有 OSS 媒体可能产生正常存储读取流量。

## 停机固定值迁移

`CoreRuntime.py` 为持久化验收环境增加受控 JAR 迁移，不覆盖项目根目录原 JAR：

- 原进程按 PID、创建时间及命令标识核验；原三个端口必须明确拒绝连接。
- 超时、连接观察失败和外国占用均不算“已停机”。
- 只接受工作区中非链接的 JAR 和两个显式 SHA-256，旧固定值执行比较交换。
- 检查 Spring Boot 包入口、ZIP 完整性，保存旧 JAR 原始字节及摘要。
- 保存原私有状态和 PREPARED/APPLIED 日志，状态使用原子文件替换。
- 未完成的迁移日志、文件漂移、未知固定值均不自动放行。
- 同一运行目录通过 OS 文件锁排除同时迁移或启动。
- 现有数据目录缺失或为链接时，现库模式拒绝启动，不初始化替代数据库。

显式迁移命令（参数使用实际已测试构建的摘要，不接受“任意新文件”）：

```powershell
python -X utf8 Server/scripts/CoreChain.py repin-runtime --run-dir .fragpicker-runtime/core-chain-bf26428 --runtime-jar D:/Project/FragPicker/.fragpicker-runtime/rerank-java-3ac5d99/modified-work/Server/target/fragpicker-server-0.1.0-SNAPSHOT.jar --expected-current-sha 81290870ddbd8812b3f2c4ff0ef796a6bcba7cc7760c07587b7fe9809018a896 --expected-sha 61fce410920d8f2fb9d5f3119c17f7854c4d3d1e98bdc60382524bb27d4408b8
```

运行中的服务会被拒绝，而不是被此命令终止。状态迁移和源码回滚是不同操作；
若要恢复旧运行器，应先停机并以相反两个摘要迁移回原 JAR，再恢复源码。

## 现库模式与模型

`CoreChain.py serve --read-only` 要求已有用户、视频、数据库和固定值。
它关闭云端 AI、解析、听悟、采集、媒体处理、转写、整理、索引、清理及后台业务工作器；
保留登录、查询、已有私有媒体读取和真实播放。它不是 MySQL 全局只读开关：
登录会话及真实查看/观看等行为记录仍可能增加，不将这些记录伪装成资料变化或假时长。

`--rerank-dir` 显式选择本地固定摘要模型，执行 CPU 预检，再将内部媒体端点接入 Java；
不运行时下载模型、不自动启用云端重排序。旧普通 `serve` 的默认不重排行为保留。
现库启动不再调用视频解析上游探测；私有 OSS 等域名仍经原有测试 JVM DNS 快照和
正常 TLS 校验，不更改系统 DNS 或降低公共地址策略。

## 一条完整验收入口

```powershell
$env:JAVA_HOME='D:/Java/jbr-21.0.8'
$env:ANDROID_HOME='D:/Android/Sdk'
python -X utf8 Server/scripts/RerankLive.py --run-dir .fragpicker-runtime/core-chain-bf26428 --output-dir .fragpicker-runtime/rerank-live-de0cdde --jar .fragpicker-runtime/rerank-java-3ac5d99/modified-work/Server/target/fragpicker-server-0.1.0-SNAPSHOT.jar --expected-current-sha 81290870ddbd8812b3f2c4ff0ef796a6bcba7cc7760c07587b7fe9809018a896 --expected-sha 61fce410920d8f2fb9d5f3119c17f7854c4d3d1e98bdc60382524bb27d4408b8
```

前置条件：现库已经完成真实投喂，模型已下载校验，`emulator-5586` 已在线；
正常 HTTPS APK 的已验证交付文件仍在，主机有至少 2 GiB 余量。
首次完整验收按以下顺序执行：

1. 原 JAR 启动原库，确认原混合检索可用、新模式返回 400。
2. 停机、保存旧字节，显式迁移至已验证的新 JAR。
3. 原库启动新后端，预热真实 CPU 模型；原混合结果保持兼容。
4. 新模式实际返回固定模型 APPLIED、片段、原文和时间。
5. 编译回环测试 APK，真实 MainActivity 登录、操作新入口并点击对应片段。
6. 读取实际 VideoView 时长及推进位置，PixelCopy 验证解码画面，保存真实截图。
7. 比较视频、转写、视觉任务、CLIP 向量摘要、聊天、付费用量和专题等计数。
   这不是所有数据库表逐字节不变的证明；查询及登录/观看行为另行归类。
8. 停机回迁旧 JAR，重新确认旧接口行为与核心资料计数。
9. 成功后再迁移到新固定值并停机，恢复之前已验证的正常 HTTPS APK。

失败不伪造 APPLIED、不新投喂来替换原库；保留私有日志和迁移记录。
观察超时不等于子进程终止，清理仍按准确身份和实际端口状态验证。
重新执行时应核对当前固定值并使用新的输出目录，不能假定第一次的旧固定值仍有效。

## 证据

`RerankLiveDeviceIntegrationTest` 仅在显式 live 参数及精确测试类匹配时执行；
普通测试不将跳过该用例等同真实联调通过。
真实参数、账号和源码原文保存在忽略的私有运行目录，不提交密钥或私有日志。
公开文档只记录验收方法；实际结果、二进制摘要、计数、命令、退出状态及回滚结果
以当次 `VERIFICATION.txt` 为准。

独立单元测试使用小型合成 JAR、临时目录、真实 OS 文件锁和本地 TCP socket，
覆盖固定值漂移、错误包、并发、占用、缺失库、备份损坏、空间不足及参数引用。
这些测试不替代上面的真实 JAR、原库、模型和设备运行。
