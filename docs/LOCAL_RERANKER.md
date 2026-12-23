# CPU 本地重排序服务

## 当前交付边界

内部媒体服务新增 `POST /internal/v1/rerank`，采用独立的查询—证据交叉编码器，
不是把 RRF、余弦相似度或关键词加权重新命名。**本模块尚未接入 Java 混合搜索**，
现有搜索结果与 API 不变；后续需完成受限候选池、Java 超时/降级、归属重验和开关对照。
三组人工编写样例不替代 100 视频/200 问题的独立评测或 P95 测试。

## 固定模型与安装

- 模型：[Xenova/bge-reranker-base ONNX 转换](https://huggingface.co/Xenova/bge-reranker-base/tree/cbd4c47f870c4bb77534e06b8853de9c6e958b82)。
- 上游：[BAAI/bge-reranker-base](https://huggingface.co/BAAI/bge-reranker-base)，模型卡声明 MIT 许可。
- 固定修订：`cbd4c47f870c4bb77534e06b8853de9c6e958b82`。
- INT8 权重 279301077 字节；tokenizer 17098079 字节，均校验固定 SHA-256。
- 安装复用 `MediaWorker/requirements-semantic.txt` 依赖；不会在请求过程中下载模型。

```powershell
# 在项目根目录运行；只会下载这两个固定文件，不调用云端 AI。
& .tools/media-env/Scripts/python.exe MediaWorker/scripts/Install-Reranker.py --directory .tools/reranker
$env:MEDIA_RERANK_DIR = (Resolve-Path .tools/reranker).Path
# MEDIA_WORKER_TOKEN 使用现有内部配置，不写入命令历史或源码。
& .tools/media-env/Scripts/python.exe -m uvicorn main:app --app-dir MediaWorker --host 127.0.0.1 --port 8091
```

`MEDIA_RERANK_DIR` 未设置时默认关闭（503），没有隐式云端回退。
内部接口应只监听回环或隔离网络，不对 Android 直接开放。账号归属必须由 Java 检索端核定，
本服务不读取数据库，也不接受用户 ID、文件路径或远程 URL。

## 协议与资源边界

鉴权沿用 `Authorization: Bearer <内部令牌>`，类型 `application/json`：

```json
{"query":"如何避免缓存击穿？","documents":["使用互斥锁重建热点缓存。","调整照片曝光。"]}
```

返回 `status=OK`、固定 `model`、`items=[{"index":0,"score":...}, ...]`。
`index` 对应请求数组原始位置，保持重复文本和次序，调用方自行稳定排序。
分数为 logit 的 sigmoid，只表达相对排序，不是知识结论真实度或引用支持概率。

- 查询 1～256 字符，非空可打印；1～16 条证据，每条至多 4096 字符。
- 总请求体上限 256 KiB；流式读取，上传 10 秒期限。
- 查询与证据成对编码，最多 512 tokens，仅裁剪证据端；不修改持久化原文或来源时间。
- CPUExecutionProvider，2 个 intra-op 线程、1 个 inter-op 线程；逐对推理控制内存。
- 与文本/图像查询共用单并发查询槽；繁忙返回 429，不建立无界队列。
- 推理共用 10 秒预算；原生 ORT RunOptions 终止超时推理。
- 首次校验和会话构建计入预算，但构建本身不可中断；槽位直至构建结束才释放。
  因而首次调用不能保证 10 秒内响应，应在部署验收阶段显式预热。
- 不返回半批分数；模型未配置、加载失败、非有限结果或超时返回 503。
- 不持久化用户查询和证据、不将原生异常/本机路径包含在错误响应中。

权重/分词器内容异常时拒绝加载；修改环境变量切换目录会替换单实例缓存。
不能据此声称该模型已满足全库精度、长文本覆盖、所有主题或多人并发目标。

## 验证与复现

```powershell
& .tools/media-env/Scripts/python.exe -m unittest discover -s MediaWorker -p 'test_rerank.py'
& .tools/media-env/Scripts/python.exe MediaWorker/scripts/Test-Reranker.py --directory .tools/reranker --report .fragpicker-runtime/reranker-real.json
```

真实验收显式加载本地模型，用带内部鉴权的 HTTP TestClient 调用六次，检查中文排序、
实际 tokenizer 裁剪、失效期限、原生推理中断及中断后恢复。没有网络、数据库或付费调用。
报告记录实际 Python/NumPy/ORT/tokenizers 版本、文件摘要、冷加载及每次耗时；
本机现有环境的包版本不等于全新环境按依赖锁安装的复现证明。

单元测试使用夹具验证协议、鉴权、边界、繁忙、错误脱敏及资源释放。
既有媒体测试中的外部模型跳过项应单独披露，不以通过本模块掩盖。

回滚只还原本次源码与文档，不修改既有视频/数据库/模型资产。
撤销 `MEDIA_RERANK_DIR` 即可关闭能力；后端尚未接入，已有检索行为保持原样。
