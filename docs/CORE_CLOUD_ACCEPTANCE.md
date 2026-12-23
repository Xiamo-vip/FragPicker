# 核心云服务真实验收与复跑入口

## 当前结果（2026-12-23）

本轮使用用户配置的真实服务；没有启动远程现有数据库、迁移生产库、删除既有视频或启动生产后台队列。

| 门禁 | 实际结果 | 边界 |
|---|---|---|
| 私有 OSS | 1项通过；在新入口中再次通过 | 上传/幂等键、签名读取、匿名403、过期403；只清理本轮唯一测试对象 |
| 听悟 | 1项通过 | 自制中文讲解 MP4，云端完成并取回真实转写、摘要和关键词；不是平台视频解析 |
| DeepSeek | 3项通过 | 真实普通回答、流式增量/唯一完成、调用工具并续答；不是检索质量评测 |
| 抖音实际分享链接 | 3项通过 | 用户提供样本；真实解析、完整视频/封面下载、资源预览；未替代后续OSS保存/入库/播放 |
| B站公开样例解析 | 3项未通过 | 解析接口 HTTP200，但业务code500，消息记录上游HTTP412；未取得媒体直链，未将其标为成功 |

听悟输入由本机 CPU 语音合成和 FFmpeg 生成，文件220234字节，音频13.92秒；实际云结果报告 `duration=14733 ms, sentences=2, keywords=3, points=1`。同一个持久检查点首次已取得COMPLETED，但读取结果遇到本机DNS问题；后续只查询同一任务并读取结果，没有为这个重试新建任务。两个时长分别是本机源音轨与供应商返回音频元数据，不强行当作相同口径。

新入口真实执行OSS和DeepSeek两类共4项、抖音解析/下载/预览3项，均全部通过，0失败/错误/跳过；听悟单独真实门禁1项通过。原生脚本检查与供应商检查分别记录，不混算成检索准确率或全链路验收。

## DNS问题与测试环境

本机系统解析将听悟结果OSS域名指向 `198.18.*` 测试地址，生产 `PublicNetworkPolicy` 正确拒绝。没有允许该网段、移除地址校验、关闭TLS认证或更改系统DNS。

JDK提供只作用于单个测试JVM的 `jdk.net.hosts.file`；它不是长期通用解析方案，正式部署应使用正常公网DNS。[Java 21 官方说明](https://docs.oracle.com/en/java/javase/21/core/java-networking.html)

`New-CloudTestHosts.py` 通过固定HTTPS AliDNS接口获取A记录，校验问题域名、别名链、全部地址、公网范围、大小和TTL；混入任何私有/保留地址时整批拒绝。它记录抓取时间和最短TTL，不承诺长期固定地址，复跑时重新生成新文件。指定视频CDN可显式重复传入 `--extra-host`（只接受单个公网域名，不接收URL），用于该次JVM；总计最多8个主机。TLS与Java生产公网校验继续生效。[AliDNS JSON接口说明](https://www.alibabacloud.com/help/en/dns/httpdns-ali-public-dns-function-problem-summary)

```powershell
# 先创建独立且被Git忽略的本次证据目录；输出文件必须不存在。
New-Item -ItemType Directory -Force .fragpicker-runtime/cloud-run
python Server/scripts/New-CloudTestHosts.py --env-file Server/.env --output .fragpicker-runtime/cloud-run/test.hosts --evidence .fragpicker-runtime/cloud-run/dns.json --chat
./Server/scripts/Test-Cloud.ps1 -Oss -Chat -ConfirmBillable -HostsFile .fragpicker-runtime/cloud-run/test.hosts -EvidenceDirectory .fragpicker-runtime/cloud-run/results
```

正常DNS环境省略HostsFile，不添加这个测试覆盖。参数只是限定测试子JVM，脚本不会设置全局JAVA_TOOL_OPTIONS或修改操作系统hosts文件。

## 明确选择与费用控制

入口为 `Server/scripts/Test-Cloud.ps1`。至少选择Oss、ParseVideo、Chat、Tingwu之一；ParseVideo可用VideoUrl显式选择输入，不再限于默认公开样例，输入需为HTTPS且属于项目默认平台主机列表。Chat/Tingwu必须同时显式传入ConfirmBillable。原有本机进程变量在脚本结束后恢复；测试凭据按显式选定的EnvFile读取，DB/JWT/生产服务端口不会导入。只运行固定的选定测试类，不启动应用工作器或读取个人知识库。

```powershell
# 只检查配置、路径、待运行类；不调用数据库/供应商，不创建转写任务。
./Server/scripts/Test-Cloud.ps1 -Oss -ParseVideo -PlanOnly
# 公共解析服务的真实门禁；平台拒绝时如实失败，不返回成功样例。
./Server/scripts/Test-Cloud.ps1 -ParseVideo -VideoUrl (Read-Host "教学视频分享URL")
# 听悟夹具需要含“导数”的清晰中文讲解，1字节至5MiB；稳定检查点目录须预先创建。
./Server/scripts/Test-Cloud.ps1 -Tingwu -ConfirmBillable -MediaPath .fragpicker-runtime/cloud-run/speech.mp4 -CheckpointPath .fragpicker-runtime/cloud-run/tingwu-checkpoint.json
```

听悟门禁沿用既有真实测试的提交前检查点：未知提交结果不盲目重建，已知任务继续查询。成功后的下一次显式门禁会是新的计费测试意图，不要把反复执行当成免费操作。脚本不会自动重试整个测试任务。模型与云费用按供应商账单核对，本报告不编造金额。

每次EvidenceDirectory须是新目录；原始日志及XML可能含临时服务信息，仅留在忽略目录。summary.json只输出选中类、计数和状态。缺少新XML、条件跳过、供应商失败均不作为通过。PlanOnly只说明校验通过，绝不替代真实测试。

## 入口本身的测试

```powershell
python -m unittest discover -s Server/scripts/tests -p test_cloud_hosts.py -v
./Server/scripts/tests/Test-CloudHarness.ps1
```

16项Python检查以及28项PowerShell断言验证配置不执行、重复键拒绝、私有/保留/混合DNS拒绝、别名及TTL、显式计费门禁、媒体路径/大小、日志不回显凭据、进程环境恢复、PlanOnly不创建结果/任务。它们不连接真实供应商。

## 仍未完成的核心链路

- B站公开样例被上游412拒绝，用户提供的另一条B站样本也返回业务code500，仍需解析服务侧恢复；这不代表所有B站链接均不可用。抖音样本的解析/下载/预览已通过，不能将它伪装成B站成功。
- 平台分享→实际媒体保存→转写/视觉理解→入库→检索→Android私有OSS播放与秒级定位，尚未在同一条真实视频上完成全链路验收。
- 100条视频/200问题独立评测、消融、实际性能测量和真实参与者实验仍未完成。
- 本轮未部署远程后端。额外语音、播客、装饰动效等继续后置。
