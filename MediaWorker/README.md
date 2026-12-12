# 拾片 · 内部关键帧服务

在 MediaWorker 目录使用独立 Python 3.12 环境。安装依赖后，从部署环境注入随机的 MEDIA_WORKER_TOKEN，缺失时服务拒绝处理。不要将端口发布到公网或在 Android 端配置令牌。

```powershell
python -m pip install -r requirements.txt
python -m unittest -v test_frames
python -m uvicorn main:app --host 127.0.0.1 --port 8091 --workers 1
```

Java 调用 POST /internal/v1/frames?limit=60，Authorization: Bearer 加令牌，Content-Type: video/mp4，请求体为自包含 MP4 二进制流（最大 512 MiB、4 小时）。不接收 URL、文件路径或 OSS 凭证。每进程单并发，繁忙时返回 429 和 Retry-After；非法视频返回 422；上传和解码超时分别返回 408 和 504。

返回 durationMs 和按时间排序的 frames，每项含 atMs（相对第一帧的毫秒数）、dHash（256 位十六进制差异哈希）和 jpegBase64。图片仅在处理期间落临时目录。不要记录响应体。调用方需负责私有持久化。

FFmpeg 按时长自适应采样，最短间距 250 毫秒，最多解码输出 360 张候选 JPEG，长边不超过 1280 像素。各时间段优先选择与上一采样画面差异最大的帧，再按全局差异补齐；按差异哈希和平均色过滤近重复。limit 范围 1–60。短于采样间隔的变化或局部文字修改可能遗漏。此端点只输出视觉候选，不代表已完成 OCR 或视频理解。

测试使用仓库内 Android 播放素材及 FFmpeg 生成的无声色块视频。生产部署应在隔离的低权限容器中配置 CPU、内存和临时盘限额。
