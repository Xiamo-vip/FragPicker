# 同一真实视频核心链路验收

本报告是 `CORE_CLOUD_ACCEPTANCE.md` 之后的同视频链路进展，旧报告的未验收状态是历史记录。

真实链路门禁使用用户指定的抖音分享视频，运行正式 Java JAR、独立本机 MySQL、真实 OSS/听悟/聊天接口、本地 BGE、Python CPU OCR，以及 Android 原生 VideoView。没有供应商、播放器或业务数据夹具。它不是 100 视频/200 问题独立评测的替代品。

## 复跑入口

先构建后端 JAR，并将已有云配置放在被 Git 忽略的 `Server/.env`。程序只复制供应商配置；不采用其中的远程 DB、JWT 或端口，生成独立本机数据库、凭据和高位测试用户命名空间。此门禁仅支持 Windows、已安装 MySQL 8、Java 21、CPU 媒体环境及 Android SDK 模拟器。

```powershell
python Server/scripts/CoreChain.py serve --run-dir .fragpicker-runtime/core-chain-run --env-file Server/.env --video-url https://v.douyin.com/fxFos3j9vl0/ --confirm-billable
# 保留服务终端，在另一终端顺序运行：
./Android/scripts/Test-CoreCloud.ps1 -RunDirectory .fragpicker-runtime/core-chain-run -Phase SUBMIT -Serial emulator-5586 -CompileForEmulator
python Server/scripts/CoreChain.py capture --run-dir .fragpicker-runtime/core-chain-run --wait-seconds 1800
./Android/scripts/Test-CoreCloud.ps1 -RunDirectory .fragpicker-runtime/core-chain-run -Phase VERIFY -Serial emulator-5586 -CompileForEmulator
python Server/scripts/CoreChain.py stop --run-dir .fragpicker-runtime/core-chain-run
```

`SUBMIT` 从真实登录、拾取表单提交，检查所属用户和分享 URL，并重建 Activity 后核对保存的记录。已有同一用户的唯一视频时只复用，不再次投喂；主机存在 fragment 检查点时直接拒绝再次 SUBMIT，指引仅运行 capture/VERIFY，避免跨日重提。`capture` 仅观察已提交视频，记录转写、视觉状态和真实混合检索命中；不会重提任务。`VERIFY` 从搜索页面打开非零时间区间，读取实际 VideoView 的时长、位置和播放状态，并要求播放位置继续前进至少 700ms、误差不超过 5 秒，检查字幕窗口、关键帧与用量记录。

新增参数 `-CompileForEmulator` 仅预编译此模拟器的主程序与测试包，逐一要求返回 Success，不更改全局动画、DNS 或系统设置。APK 更新后的另一次测试也在测试体开始前出现启动 ANR，因此保留这项环境/启动性能问题，不将 AOT 后的结果当作普通冷启动性能。

新增参数 `-SkipBuild -SkipInstall` 用于已经明确终止的设备测试重试；它拉取已安装主程序与测试 APK 并核对本机产物 SHA256 后才运行，不因为等待超时擅自重新启动。APK 编译时 API 地址为本次模拟器测试端口，不用于正式分发。可用 `-MinimumStartMs 208280` 明确要求检索到 208.28 秒或之后的来源区间，复现长位置回归，不用更早的片段替代失败区间。

```powershell
./Android/scripts/Test-CoreCloud.ps1 -RunDirectory .fragpicker-runtime/core-chain-run -Phase VERIFY -Serial emulator-5586 -MinimumStartMs 208280
```

## 任务持久性与环境

- 所有本次数据库、账号、日志、DNS 文件及服务商任务检查点保留在 `.fragpicker-runtime`，不提交。状态以原子写入保存；实例 UUID、用户 ID、来源、JAR SHA256 变化时拒绝继续。
- 服务身份同时核对 PID、创建时间（保留 Windows 100ns 精度）及本次专属命令标记。PowerShell JSON 去除尾随零不改变身份；不同创建时刻仍拒绝。停止仅作用于核对过的本次 Java/媒体进程树（包括 Windows Python 启动器的子进程），MySQL 使用正常 shutdown。
- 失败、超时或未知供应商提交状态均保留数据库，不自动重投。恢复观察只运行 capture，不重新运行投喂。只有证实原进程已退出才允许 serve 续用同一数据库。
- 当前机器 DNS 返回保留地址，因此本次单 JVM 使用 fresh HTTPS AliDNS 公网记录；保留 TLS 和生产 PublicNetworkPolicy，未修改系统 DNS。[环境细节](CORE_CLOUD_ACCEPTANCE.md)
- 停止不删除测试数据库及私有 OSS 资源，也不撤销已经发生的云费用。保留资源用于失败核对；后续清理应通过当前测试用户的正常删除接口及清理队列完成，勿删除其他用户资源。
- 审核只查看脱敏摘要。private 日志、账号文件、签名媒体 URL 和供应商配置不进入报告或 Git。

## 当前实测记录

首次设备测试在测试体执行前发生启动 ANR；exit-info 明确记录 reason=6。数据库核对当时投喂数为 0，没有创建云任务。模拟器对主程序与测试包进行 `cmd package compile -m speed -f` 后，在核对 APK 哈希的条件下复试，正常真实投喂与 Activity 重建通过。此准备条件不作为正常设备冷启动性能测量。

随后同一视频达到 READY：24 条转写句、250567ms 时长、12 张关键帧，视觉状态 READY。真实混合检索命中 13260–16699ms。首次观察脚本使用超出后端上限的 transcript limit=50，得到 HTTP400；修正为正式接口允许的 limit=20 后，继续读取同一视频通过，没有重新提交或生成新的付费任务。

Android 第一次 VERIFY 在来源按钮触摸后等待详情超时；随后采用明确的语义按钮动作，并显式进入首页，已成功从实际搜索结果进入详情及 VideoView。实际媒体时长为 250567ms，208280ms 的定位快照精确匹配，但两次 15 秒观察都未满足继续推进至少 700ms，因此未记作播放通过。随后用独立参数复现了 208.28 秒区间，90 秒仍未推进，因此没有把问题归为仅观察时间不足。13.26 秒与 201.98 秒区间均已真实推进。

下载同一 OSS 原文件核对大小 13900588 字节，CPU FFmpeg 完整解码 7517 帧、250.56 秒成功；MP4 moov 位于文件头。12 张帧的 OCR 状态均为 OK，均有原始识别文字。播放器日志出现 -1004，官方定义为文件或网络 IO 错误，单凭日志不推定根因。[MediaPlayer 官方错误定义](https://developer.android.com/reference/android/media/MediaPlayer#MEDIA_ERROR_IO)

本次本机数据库始终只有 1 条视频和 1 条已持久化听悟任务检查点。所有以上设备重试只读取已有内容，没有重新转写。

最终代码的同视频短区间门禁也已通过：实际时长 250567ms，目标 13260ms，确认移动后首次位置 13305ms，随后 14071ms（+766ms），未触发恢复，原始知识区间仍被播放；字幕、12 张关键帧和用量读取成功，`OK (1 test)`，退出 0。这些样本不用于推算全库定位命中率。

## 本次播放器修复

保留逐帧精确定位。仅网络来源预览在起播 15 秒未推进时最多恢复一次：重建同一 URI 的解码器以取消旧寻址，从前置同步帧静音预解码，并遮住早于目标的画面；寻址完成且真实进度到达原始开始位置后才恢复声音、画面和字幕。预解码期间禁用打点和进度跳转。旧解码器迟到的错误不覆盖新实例状态。本地视频和有结束回调的限时片段保留原起播策略，系统音量未改变，不重投视频或 AI 任务。

Android 官方区分精确帧、邻近同步帧和前置同步帧；精确帧可能有更高寻址开销。[MediaPlayer seekTo 定义](https://developer.android.com/reference/android/media/MediaPlayer#seekTo(long,int))

先行邻近关键帧试验使 208.28 秒推进到 209099ms，但对 13.26 秒来源出现 16718ms 的观测，已越过原命中区间终点 16699ms。因此没有仅凭“误差小于五秒”就采用会跳过知识的策略，改成前置预解码后再显示原始片段。

最终预解码策略已在同一 208280ms 目标通过：确认真实进度开始移动后的首次位置 208290ms，随后到 209007ms（+717ms），恢复提示已出现、遮罩已消失，字幕、关键帧和用量读取成功，`OK (1 test)`，主机退出 0。没有用 201.98 秒区间代替这个先前失败区间。

设备门禁同时加强：不把 `isPlaying=true` 或待完成 seek 报告的请求坐标当作播放证据，先观察真实时钟的单调移动、排除大幅寻址跳变，再观察至少 700ms 推进，并核对推进后的坐标仍在原来源 ±5 秒内、预解码遮罩已消失。

旧本地用例因没有捕捉到四秒素材的瞬态“00:01”文字而超时；改为观察实际解码器，再在主线程执行同一生产按钮的语义动作暂停，额外检查暂停后的原生时钟稳定。测试不直接暂停播放器，不编造进度，后续章节、倍速、定位、全屏等断言保留。该本地夹具回归与云端门禁分开统计。

## 自动检查

```powershell
python -m unittest discover -s Server/scripts/tests -p 'test_*.py' -v
```

31 项脚本检查通过，其中 15 项针对持久状态、归属、进程身份、同任务观察、禁止远程 API、拒绝重定向及输出大小控制；其余 16 项是既有 DNS 辅助测试。真实 Windows 父子进程树停止测试也通过：本次父/子进程均退出，独立哨兵进程仍存活，随后单独清理哨兵。这些脚本单测和进程测试不算真实云端或播放器验收。13 项本地播放/图文组件回归全部通过（`OK (13 tests)`，189.971 秒，主机退出 0），包括播放、暂停、定位、倍速、全屏、循环、字幕、越界及限时片段结束，和双来源 HTTP 顺序播放不转发认证。它们使用自制本地视频/本机 HTTP 服务，不算真实云端门禁。

Android assemble、assembleAndroidTest 和 lint 已通过；该构建的 `testDebugUnitTest` 显示 NO-SOURCE，不记为执行了 Android JVM 单测。

## 停机恢复实测

真实服务已正常停止并以同一个持久数据库重新启动。实例 UUID、用户归属、视频检查点均通过原有校验；只运行 capture 读取同一 READY 视频，混合检索再次通过。重启前后仍为 `FRAGMENTS=1`、`TINGWU_TASK_CHECKPOINTS=1`，没有重新投喂或重新转写。

新监督器随后正常退出 0：Java/媒体进程树及 MySQL 均停止，三个监听端口全部关闭，数据库和私有媒体保留。早期监督器在停止逻辑升级前已启动，它遗留的 Python 启动器子进程按预先记录的精确身份单独清理；新监督器的树停止已实测覆盖该情况。

stop.request 用于拒绝未经核对的重启；恢复已停止环境前先核对旧进程身份全部不存活、三个端口关闭，再显式移除本次停止标记，续用原 state/mysql 数据运行 serve，随后 capture。不要清空数据库、换账号或删除供应商检查点来处理等待超时。

回滚只在独立源码副本验证，不撤销云任务或删除资料。两份既有源码按原始 SHA256 恢复（包括原测试文件未改区域的混合换行），五个新增文件移除；1087 个基线文件字节核对一致，旧辅助测试 16 项通过。当前工作区保留修复。

## APK 配置与交付

正常配置 APK 已重新构建并通过 lint，保留现有 HTTPS API 配置、包名、0.1.4/5 版本及既有签名。ZIP CRC、DEX 配置检查、旧新签名一致性检查通过；安装后重新拉取的 APK SHA256 与交付文件一致：`5d2516107415f7ee4b2c8e38a71269d15e0dbeb2a8ceeeefc3fedb170b07457a`。没有将模拟器 47894 端口打入该交付包，也没有据此声称远端后端已经升级。

## 未完成范围

B站样本仍被解析上游拒绝；独立检索评测、消融、正式性能与真实用户实验未完成。远端部署、全库历史升级、离线视频资源缓存/增量同步、剩余导出及最终比赛材料仍按核心目标优先推进，语音播客和装饰性扩展后置。

## 可选 CPU 画面语义通道

默认启动行为不变：画面语义关闭。只有显式指定本地模型目录时开启：

```powershell
python Server/scripts/CoreChain.py serve --run-dir .fragpicker-runtime/core-chain-bf26428 --confirm-billable --clip-dir .tools/clip
```

仍须先按上节核对停机状态并移除本次停止标记。新参数不会绕过云端联调确认，
也不会投喂视频或重新排队历史任务。模型目录须包含 MediaWorker/semantic.py 固定
SHA256 的 model_quantized.onnx 和 tokenizer.json；按 requirements-semantic.txt
安装依赖，模型文件不提交 Git。启动时先核验文件，再用媒体虚拟环境执行一次实际
文本向量推理，要求唯一 CPUExecutionProvider、512 维有限单位向量。任何一步失败，
在服务启动前终止，不把开关为 true 当作模型健康证据；不下载模型、不启用云视觉。

首次启用要求本次已记录的服务全部停止。通过预检后将路径、模型版本和文件摘要
写入本次私有状态，Java 显式开启 VISUAL_SEMANTIC_ENABLED，媒体进程取得
MEDIA_CLIP_DIR。恢复该环境必须再次明确传 --clip-dir，且路径和模型保持一致；
缺参数、变更模型或在线首次启用均被拒绝。不把普通主机环境变量隐式当成启用指令。

旧版本验收环境未安装 tokenizers，实际推理曾返回 503；安装已有固定版本
0.22.2 后，本地五项语义测试通过，包含无文字图形和图表类型的中文查询排序。
测试是合成媒体通路验证，不是人工评测集，也不证明通用视觉准确率。

**历史帧不会自动生成图文向量。** 原验收视频在语义关闭时已处理完成，开启服务后
IMAGES 通道可以正常返回空结果；这只能证明通道可访问，不能证明历史图文索引完整。
不能删掉旧帧、修改任务状态或重新投喂来伪装升级成功；历史图文向量补齐仍须独立
实现、用户确认并验证。统一检索无 unavailable 也不等于多模态召回达到比赛指标。

验证命令：

```powershell
python -m unittest discover -s Server/scripts/tests -p 'test_*.py' -v
# 在 MediaWorker 目录，使用已安装依赖的媒体虚拟环境：
$env:MEDIA_CLIP_DIR='D:/Project/FragPicker/.tools/clip'
$env:RUN_CLIP_TESTS='1'
& ../.tools/media-env/Scripts/python.exe -m unittest test_semantic -v
```
