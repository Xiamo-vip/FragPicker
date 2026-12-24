# 显式选段离线包 · 服务端 V2

`OFFLINE_TOPIC_V1` 仍保持原来两字段选择、文字/图片资源和 `includesVideoClips=false`。已有请求回执与文件不会被迁移脚本重写。新增 `OFFLINE_TOPIC_CLIPS_V2` 只用于包含显式视频片段选择的请求；不是把新字段塞进旧版本。

## 用户确认的请求

先对 `/api/v1/offline-packages/preview` 提交：

```json
{"topicId":7,"includeImages":false,"clipSegmentIds":[11,12]}
```

服务器返回版本、内容指纹和确认要求。客户端展示后，使用新的 UUID，将相同 selection、预览返回的 version/inputFingerprint、`confirmed:true` 提交到既有 `/api/v1/offline-packages`。V1 携带选段、V2不选段、空数组、重复/非整数/负数、未知或重复字段会失败。每包最多8段，每段250毫秒～120秒；这是CPU及包容量的默认工程边界，可后续按真实资源基准调整，不代表全库默认同步。

任务仍使用既有状态读取、暂停/恢复、取消、失败重试、租约及原请求幂等。预览不读取OSS、不编码、不调用模型。视频大小只有编码后可精确得出；预览 `assetBytes` 仍只统计已有关键帧，不能当作视频下载总量。最终Manifest提供实际 `totalBytes`。单资源16MiB、整包64MiB默认上界继续生效；超限失败，不截断后返回成功。

## 归属与源版本

每个选择ID必须是当前用户专题成员视频中的已保存知识片段。服务端联查当前用户、专题成员、片段范围/修订及私有原视频记录，不接受客户端的用户ID、URL、存储位置或自行指定裁剪区间。

指纹包括原知识快照、选段ID/范围/修订、源视频SHA256及CPU编解码版本。原文件通过既有私有OSS SDK获取并校验拥有者键、大小和内容哈希。获取前、获取后、编码后及发布事务再次校验版本；源发生变化或资料被撤销时拒绝迟到发布。下载时再核对指纹，旧资源失效后清除数据库字节。

SDK读取期间仍受现有SDK连接/读取超时约束；获取前后检查取消，不声称可以立即打断每个底层SDK读取。HTTP编码期间由同一Java请求观察租约，取消不重发；媒体服务只清理自己拥有的进程与临时文件。

## 文件协议与时间映射

Manifest仍包含版本、包/专题ID、指纹、生成时间、文档SHA256、实际总字节数及 `resources`。新资源：`kind=VIDEO_CLIP`、`contentType=video/mp4`。下载走既有鉴权资源接口，提供SHA256/强ETag/Range；不暴露OSS签名URL。

文档 `videoClips` 每条包含：

- segmentId、fragmentId；
- sourceStartMs、sourceEndMs、durationMs；
- sourceSha256、codecVersion；
- resourceSha256及稳定相对路径 `resources/<sha256>`。

片段文件从本地0毫秒播放，原视频时间应映射为 `sourceStartMs + localPositionMs` 并钳制到该片段范围。文档同时保留知识快照中的 `offlineClipSources` 用于绑定验证。资源类型、哈希、选择ID、范围、来源哈希、版本、时长、相对路径和无孤儿引用均在发布前检查。

取消、过期、用户/专题/视频/片段删除沿用原有清理；新增源视频记录变化在资源读取时触发失效。delta请求版本必须与包版本一致，只报告本包可复用的内容寻址资源，不替客户端决定其他包的共享引用回收。

## 数据库升级及回滚

V60 仅扩展既有资产检查约束以允许MP4视频类型；原V1行和文档资源保留。迁移测试从真实MySQL V59携带旧READY包/资源升级到V60，验证字节/状态保留、重复迁移无操作及资源MIME/大小约束。

交付的本地 `ROLLBACK.sh` 是哈希锁定的**源码副本回滚**，不是生产数据库降级脚本。已有V60数据库不能直接配缺失V60迁移的旧应用启动。生产升级前应按备份恢复规程保留数据库；本模块未操作生产库或替换当前私有核心演示JAR。

## 真实验证与剩余

```powershell
$env:JAVA_HOME='D:/Java/jbr-21.0.8'
.tools/media-env/Scripts/python.exe MediaWorker/test_offline_clips_java.py --server .fragpicker-runtime/offline-clips-95d4255/final-work/Server
```

该显式脚本启动本地Python/FFmpeg、独立MySQL以及本地HTTP对象存储夹具。Java使用真实OSS SDK读取受控静音MP4，真实CPU裁剪、提交数据库资源，再重新下载并解码检查画面、时长和无音轨；不访问真实云、不生成音频、不产生模型费用。普通全量回归的编码器使用受控替身，真实编码专项与模拟测试分别记录，条件跳过不算真实通过。

服务端单元/实际HTTP鉴权及范围下载/跨用户专题隔离/哈希和绑定篡改/取消迟到发布/源变更删除清理与V1兼容均单独测试。实际命令、结果及回滚位于本机 `.fragpicker-runtime/offline-clips-95d4255/VERIFICATION.txt`。

**尚未完成：**Android的V2显式选择入口、严格Manifest/文档解码、Room视频资源引用、下载空间管理与缓存播放器相对时间映射、自动增量更新、真实飞行模式闭环；旧Android客户端继续使用V1，不会据此自动开始下载视频。含声素材音画同步、真实教学内容质量和用户实验也不能由静音夹具替代。
