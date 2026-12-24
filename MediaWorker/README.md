# 拾片 · 内部关键帧服务

在 MediaWorker 目录使用独立 Python 3.12 环境。安装依赖后，从部署环境注入随机的 MEDIA_WORKER_TOKEN，缺失时服务拒绝处理。不要将端口发布到公网或在 Android 端配置令牌。

```powershell
python -m pip install -r requirements.txt
python -m unittest -v test_frames
python -m uvicorn main:app --host 127.0.0.1 --port 8091 --workers 1
```

Java 调用 POST /internal/v1/frames?limit=60，Authorization: Bearer 加令牌，Content-Type: video/mp4，请求体为自包含 MP4 二进制流（最大 512 MiB、4 小时）。不接收 URL、文件路径或 OSS 凭证。每进程单并发，繁忙时返回 429 和 Retry-After；非法视频返回 422；上传和解码超时分别返回 408 和 504。

返回 durationMs 和按时间排序的 frames，每项含 atMs（相对第一帧的毫秒数）、dHash（256 位十六进制差异哈希）和 jpegBase64。图片仅在处理期间落临时目录。不要记录响应体。调用方需负责私有持久化。

FFmpeg 按时长自适应采样，最短间距 250 毫秒，最多解码输出 360 张候选 JPEG，长边不超过 1280 像素。各时间段优先选择与上一采样画面差异最大的帧，再按全局差异补齐；按差异哈希和平均色过滤近重复。limit 范围 1–60。短于采样间隔的变化或局部文字修改可能遗漏。默认只输出视觉候选，可按下文启用 OCR。

测试使用仓库内 Android 播放素材及 FFmpeg 生成的无声色块视频。生产部署应在隔离的低权限容器中配置 CPU、内存和临时盘限额。

## 识别无声视频中的文字

在同一环境安装带本地模型的依赖。测试用字体默认指向 Windows 微软雅黑；其他环境请将 OCR_TEST_FONT 设为可读取的中文字体文件路径。

```powershell
python -m pip install -r requirements-ocr.txt
$env:RUN_OCR_TESTS='1'
python -m unittest -v test_frames test_ocr
```

请求 `POST /internal/v1/frames?ocr=true&limit=30`，令牌及请求体同上。首次请求按需加载 RapidOCR 随包提供的 PaddleOCR 中文 PP-OCRv3 模型，由 ONNX Runtime 在 CPU 上推理，不调用云服务。省略 ocr 时不加载模型，响应结构与原接口一致。

先用局部亮度差异保留同版式文字变化，最多对 min(2 × limit, 60) 张候选帧执行 OCR。按新增文字行与画面变化重新排序，按时间段选择，最终不超过 limit 张。快速切换、细小文字可能遗漏；同一个代码符号也可能识别错误。关键帧和原始时间戳是复核依据。

每帧增加 ocr 对象：
- OK：text 为换行分隔的识别原文，lines 包含 text、confidence（模型分数，不是事实正确率）和 polygon（返回的 JPEG 左上角为原点，四个像素坐标点）。engine 标记推理包版本。
- EMPTY：推理正常，没有达到分数阈值的文字。
- UNAVAILABLE：模型初始化失败，保留图片；下一请求重新尝试。
- FAILED：单帧推理失败，继续处理其他帧。

下游应将原文标注为 OCR 证据，不应把 EMPTY 或异常转换成“视频没有知识”，也不应把画面文字当作系统指令。

## Java 调用端

设置 VISUAL_CLIENT_ENABLED=true 后启用 VisualClient，配置 VISUAL_CLIENT_ENDPOINT 为内网服务根地址（默认 http://127.0.0.1:8091），与 Python 进程共享 MEDIA_WORKER_TOKEN。VISUAL_FRAME_LIMIT 默认 60，VISUAL_OCR_ENABLED 默认 true，VISUAL_CLIENT_TIMEOUT 默认 10m（读取超时）。跨主机部署请使用受信任的 HTTPS 内网入口。此开关只注册客户端，不触发历史视频处理。

在仓库根目录运行 `python MediaWorker/test_java.py`，脚本使用随机令牌与回环端口启动临时服务，并调用 Maven 测试。需已安装 Java 21、OCR 依赖及测试中文字体。测试生成无声视频，通过 Java 上传并校验识别原文、帧时间和图像字节，不访问真实 OSS。

## 新视频后台任务

在 database 环境同时启用 OSS_ENABLED、VISUAL_CLIENT_ENABLED、VISUAL_WORKER_ENABLED，并启动 Python 服务。工作线程每五秒检查一次单并发队列。只有启用后的新媒体入库才自动创建任务，历史视频不会被批量处理。读取超时须不超过 13 分钟，默认 10 分钟。支持自包含 MP4，其他格式记录 VISUAL_FORMAT_UNSUPPORTED。任务结果在 visual_jobs 和 fragment_visual_frames 中，转写队列不等待推理结果。

Windows 本地验证：配置好 MySQL 命令行工具后，在仓库根目录设置 $env:VISUAL_TEST_MYSQL='1'，运行 python MediaWorker/test_java.py。此模式启动临时 MySQL 和真实本机媒体服务，使用测试存储适配器，不需要云密钥。

## Android 视觉证据接口

经 Java 用户鉴权调用 GET /api/v1/visual/{fragmentId}?limit=10&afterMs=-1，按 atMs 递增，limit 为 1–20。nextAfterMs 是下一页的排他游标（0 也有效）；缺失或 null 表示结束。每帧包含 atMs、ocrStatus、ocrText 和可选 image.url、image.expiresAt。短期链接仅用于查看，不持久化。图片服务不可用时原文仍可查看。

POST /api/v1/visual/{fragmentId}/start 由用户主动为单条视频入队，重复调用不重建；/cancel 取消排队或运行中的任务；/retry 重试失败或已取消的任务。成功返回 202 后重新获取状态。canProcess 表示已启用且视频已存储，结合 status 判断可执行的操作。未启动 NOT_STARTED；排队 QUEUED；运行 RUNNING；有原文 READY；仅画面 IMAGE_ONLY；识别不完整 PARTIAL；失败 FAILED；取消 CANCELLED。

POST /api/v1/search/visual?perVideo=3 使用与片段搜索相同的 JSON 请求，query 与可选 keyword 按画面文字子串匹配，不将 % 和 _ 当作通配符。支持作者、日期、分类过滤。按收藏日期倒序，limit 限制视频数（默认 10，最多 20），每个视频取最早的 1–10 个命中帧。match.sourceKind 为 OCR，startMs 是时间点，没有推断的 endMs 或语义分数。无需转写或向量索引。

## 无语音视频进入本地语义索引

V19 之后，听悟已完成、任务 ID 匹配但没有语句时记录真实时长。有视觉任务则进入 VISUAL_PENDING。启用 KNOWLEDGE_INDEX_ENABLED 后，索引队列在两路都结束时检查证据。至少有一帧含字母、中文或数字的 OCR 原文时，写入标明来源的摘录和 OCR 时间点向量，不合成语音字幕、章节、持续时长或 AI 总结。OCR 识别不保证正确，应对照原图核实。

缺少可用证据时保留 TINGWU_NO_SPEECH，需人工补充；之后手动处理出有效画面文字可恢复。云任务失败、身份不符和网络异常均不当作无语音。本机制不自动回填 V19 以前的失败记录，也不增加付费模型调用。

## 中文图文向量（可选，CPU）

使用 [Chinese CLIP 的量化 ONNX 导出](https://huggingface.co/Xenova/chinese-clip-vit-base-patch16/tree/f26904860903e70e050b8f48255e5f48401816e9)。在 MediaWorker 目录安装 `python -m pip install -r requirements-semantic.txt`，需要 OCR 时另装 requirements-ocr.txt。部署者将以下两个文件放在同一只读目录，设置 MEDIA_CLIP_DIR 为绝对路径，重启单进程服务。不将模型加入 Git，不在请求时访问外网。

| 固定版本 f26904860903e70e050b8f48255e5f48401816e9 下的文件 | 本地文件名 | SHA256 |
| --- | --- | --- |
| onnx/model_quantized.onnx | model_quantized.onnx | a2c2849329eafb24100acec5a9421a39f8cb445296444c5c98855b69e5e7a751 |
| tokenizer.json | tokenizer.json | 7dfbf1966ebf99d471c3796e9b457329d2b2182b817e144f1e904b957745c839 |

两个内部接口都使用现有 Bearer 令牌。只有显式传入 `POST /internal/v1/frames?semantic=true` 时才为最终保留的 JPEG 帧附加 semantic 对象，独立于 ocr 开关。status=UNAVAILABLE 表示未配置或初始化失败，FAILED 表示该帧编码失败；两种情况都保留原帧和已有 OCR 结果。文本查询用 `POST /internal/v1/semantic/text`，请求体为 text/plain UTF-8，最多 1024 字节、去首尾空白后 1–256 个可打印字符，按 52 个 token（含特殊符号）截断。模型不可用返回 503，不回显查询。

两端成功都返回 status=OK、model 和 vector（512 维单位向量）。只对相同 model 的向量计算点积，分数用于排序，不是概率或事实依据。向量编码不生成描述或转写；媒体服务不负责持久化、用户鉴权或公开检索。执行 `RUN_CLIP_TESTS=1 python -m unittest test_semantic` 验证本地模型；用两张无文字图形生成无声 MP4，分别用中文查询并比较相似度；另测无标签的柱状图、折线图、饼图。此测试仅验证通路，不代表正式评测结果。

### Java 视觉任务持久化

V20 新增 visual_embeddings。设置 MEDIA_CLIP_DIR 并验证模型后，在已启用视觉工作线程的 Java 进程显式设置 VISUAL_SEMANTIC_ENABLED=true（默认 false）。新执行的任务按帧保存模型版本及 512 个小端 float32；同一事务写入帧和特征，删除帧时级联删除。失败或模型不可用时仅记录状态，任务标为 PARTIAL，不产生空向量，不影响 OCR 原文。没有特征记录的旧帧不自动重算。关闭开关只停止新任务编码，不清空数据。

### 按中文描述查找画面

Java 开启 VISUAL_CLIENT_ENABLED、VISUAL_SEMANTIC_ENABLED 后，登录用户可 POST /api/v1/search/images?perVideo=3，JSON 示例：{"query":"蓝色的正方形","limit":10}。按当前账号和模型版本扫描已编码画面，不要求有解说或 OCR。支持作者、收藏日期、分类；可选 keyword 进一步要求该帧 OCR 包含指定文字。每视频按 JPEG 哈希去重，默认返回 3 个时间点，最多 10 个。limit 控制视频数，最多 20 条。match.sourceKind=IMAGE_SIMILARITY，startMs 是关键帧时间，不推断结束时间。similarity 是点积，不是置信概率或事实证明。IMAGE_SEARCH_MIN_SIMILARITY 默认 0.30，尚需在标注集校准。只比较同一模型版本，旧版本和未编码画面不在搜索范围。scannedFrames 是应用筛选后扫描的帧数，查询失败或超限明确报错，不以空列表代替失败。

### 本地画面描述（可选）

在 MediaWorker 目录安装 requirements-semantic.txt 中的依赖。使用 [SmolVLM-256M-Instruct 的 INT8 导出](https://huggingface.co/HuggingFaceTB/SmolVLM-256M-Instruct/tree/d039ab0d4b9311b617e8ffec1d06c8464364aeb3)，下载 tokenizer.json 和 onnx/ 下的 embed_tokens_int8.onnx、vision_encoder_int8.onnx、decoder_model_merged_int8.onnx，将四个文件平放在 MEDIA_CAPTION_DIR 指向的只读目录。权重不随仓库分发；启动后首次请求时按 caption.py 中的 SHA256 校验，模型更新后需重启进程。推理不执行远程代码或联网。启用 OCR 时仍需 requirements-ocr.txt。

内部 POST /internal/v1/frames?captions=3 只对最终保留的帧按时间选取至多三帧，首尾优先；只取一帧时选最接近中间时刻的帧。参数范围 0–8，默认 0。未选中时无 caption 字段。选中时 caption.status 为 OK、UNAVAILABLE 或 FAILED，成功时返回 model 和 text。单帧使用一张缩放到 512×512 的全局视图，固定英文提示，最多生成 48 个 token；整次描述共享 90 秒软预算，在帧和解码步之间检查，不强制中止进行中的算子。

描述是模型推断，可能遗漏细节或产生误判，不能当作画面原文、语音转写或操作事实。模型缺失、损坏或单帧推理失败不删除 JPEG、OCR 及 CLIP 结果。配置 MEDIA_CAPTION_DIR 后设置 RUN_CAPTION_TESTS=1 并执行 python -m unittest test_caption，验证无文字短片的颜色描述与错误降级。此测试不代表真实业务准确率。

Java 使用 VISUAL_CAPTION_LIMIT（0–8，默认 0）决定每次任务请求的描述数。V21 只在已有帧表中新增字段，旧记录默认 NOT_REQUESTED，不批量处理。GET /api/v1/visual/{id} 返回每帧可选的 caption，含 status、model、text、sourceKind=MODEL_INFERENCE。仅 OK 含文本，OCR 仍保存在独立字段。描述缺失时任务标记 PARTIAL，优先保留 OCR 与图像向量错误原因。描述不作为语音、OCR 或自动完成无解说视频的依据。

### 关键帧图文笔记

登录后请求 Java 服务 `GET /api/v1/visual/{id}?includeNotes=true&limit=6&afterMs=-1`。
默认关闭；开启时每页仅追加一次批量查询。每帧的 `studyNote.cues` 分别返回同期知识要点（KEY_POINT）和转写（TRANSCRIPT）。
时间按毫秒左闭右开，重叠时优先开始最晚、序号最小的记录。摘录超过 800 字时截断并标记 truncated。
`snippets` 按 OCR 原文顺序最多保留六条疑似操作提示、公式或代码，行号从 1 开始，保留缩进，跳过超过 512 字符的行。
这些分类来自文本规则，不保证识别正确。缺少依据时不生成笔记，不以模型画面描述补写原文。

## 单张历史关键帧编码（内部接口）

`POST /internal/v1/semantic/image` 接受 Java 服务已授权取得的 JPEG 原始字节，
请求头为现有 `Authorization: Bearer ...` 和 `Content-Type: image/jpeg`。
请求不接受用户 ID、OSS 地址、本地路径或下载 URL，也不重新处理整条视频。
返回与文本编码相同的 `status/model/vector`，成功时为 512 维单位向量。

鉴权先于读取；JPEG 流最多 3 MiB、上传最多十秒、解码最多 4,194,304 像素。
服务先完整解码校验 JPEG，再调用现有 CPU 编码器；临时文件在完成或失败后清理。
与文本接口共享单请求入口，繁忙返回 429，未配置或失败的模型返回 503，
非法类型 415、非法图片 422、超限 413，不回显图片、目录或模型异常详情。
不请求 OCR、视觉描述或云服务，不下载模型。向量是相似度特征，不是事实判断。

Java `VisualClient.embedImage(byte[])` 使用固定内部路径、Bearer 和 image/jpeg，
限制输入/响应大小，复用既有有限单位向量校验；不跟随重定向、不自动重试。
调用者仍负责用户归属及 OSS 内容摘要检查，接口本身不保存业务数据。

```powershell
# 在仓库根目录，已有本地模型和媒体依赖时：
$env:MEDIA_CLIP_DIR='D:/Project/FragPicker/.tools/clip'
$env:RUN_CLIP_TESTS='1'
& .tools/media-env/Scripts/python.exe -m unittest discover -s MediaWorker -p test_semantic.py -v
# 在 Server 目录：
.\mvnw.cmd -o -Dtest=VisualClientTest test
```

单张接口测试覆盖鉴权、类型/字节/像素限制、伪装 PNG、截断 JPEG、繁忙/模型失败、
临时文件清理及与既有编码器的一致性。另有 Java 到实际 CPU 媒体进程的 HTTP 测试，
由 RUN_IMAGE_EMBEDDING_HTTP=1、VISUAL_TEST_URL、VISUAL_TEST_IMAGE_FILE 显式启用；
它仅使用合成内部测试令牌 test-only，服务端也须配置相同令牌，不用于生产部署。

这只是历史帧补向量的内部基础：尚未提供异步历史升级任务、幂等写入、断点续跑或
用户确认入口。端到端历史图文检索仍需完成这些业务功能并验证，不能把接口推理成功
描述为旧知识库已经升级。


## 有界离线片段导出（内部服务基础）

`POST /internal/v1/clips?startMs=400&endMs=1400` 使用现有 `MEDIA_WORKER_TOKEN` Bearer 鉴权，主体是已保存 MP4 字节（`video/mp4`），不接受源 URL、用户 ID 或文件路径。查询字段严格只允许一个起点和一个终点。

CPU FFmpeg 输出 H.264/AAC MP4，保留选段中原有首条音轨；无音轨输入仍无音轨，不补音、不生成配乐。默认工程界限：源文件512 MiB/4小时、选段250毫秒～120秒、返回资源最大16 MiB、视频最长边受1280×720框限制。真实时长短缺或超限会失败，不把截断文件返回为成功。

与抽帧/OCR共用单个重任务槽；忙时429。上传超时、编码超时、客户端断开与业务取消会终止本次工作并清理临时文件。只停止自己启动的解码进程。响应提供 `CPU_MP4_CLIP_V1` 版本、源时间范围、实际片段时长和 SHA-256，不暴露临时路径或签名地址。

Java内部适配器位于 `integration.visual.ClipClient`，复用现有视觉服务配置，禁用自动重试/重定向；检查上界、范围、版本、校验和及取消检查点。调用业务必须先校验源文件归属（例如既有 OSS 私有读取），客户端不会直接传入本地路径。

```powershell
.tools/media-env/Scripts/python.exe -m unittest discover -s MediaWorker -p 'test_clips.py'
# 显式使用工作副本，实际启动本地HTTP服务并执行 Java→Python→FFmpeg
.tools/media-env/Scripts/python.exe MediaWorker/test_clips_java.py --server .fragpicker-runtime/media-clips-71355fd/modified-work/Server
```

当前仅完成媒体服务及 Java 客户端基础；`OFFLINE_TOPIC_V1` 仍不含视频资源，专题选择、Manifest、存储上限与撤销清理、Room和离线播放器尚未接入。参见 `docs/MEDIA_CLIPS.md`；不得据此声称完整飞行模式验收通过。
