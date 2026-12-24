# CPU 本地重排序服务

## 当前交付边界

内部媒体服务新增 `POST /internal/v1/rerank`，采用独立的查询—证据交叉编码器，
不是把 RRF、余弦相似度或关键词加权重新命名。Java 片段混合检索新增显式
`HYBRID_RERANK` 模式；既有 `BASELINE`、`HYBRID` 和全局多通道 `/search/unified`
保持原排序。Android 已提供显式片段重排入口（见 [客户端说明](ANDROID_SEARCH_RERANK.md)）；
全局融合和 AI 工具尚未切换到新模式。已有单条真实视频完成回环客户端到模型和
实际解码播放的正向验收（见 [真实链路验收](RERANK_LIVE_ACCEPTANCE.md)）；这不等于正式 HTTPS 部署或独立质量实验。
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
撤销 `MEDIA_RERANK_DIR` 即可关闭模型服务；Java 会标记降级并保留原排序。

## Java 混合片段检索接入

显式启用后端配置（令牌沿用内部媒体服务配置，禁止写入源码）：

```dotenv
SEARCH_RERANK_ENABLED=true
SEARCH_RERANK_ENDPOINT=http://127.0.0.1:8091
SEARCH_RERANK_TIMEOUT=1500ms
SEARCH_RERANK_CANDIDATES=16
```

默认 `SEARCH_RERANK_ENABLED=false`。端点仅接受回环、RFC1918 IPv4 或部署内部
`media-worker` 主机名；启动时解析并核定为回环或站点本地地址，交互请求复用该地址。
主机名的解析由部署管理员维护；地址改变需重启客户端，不据此声称存在网络沙箱。
端点不接受用户信息、查询参数、片段或路径；没有公开云重排序回退。

在已有登录态下向 `POST /api/v1/search/segments?mode=HYBRID_RERANK&perVideo=3`
提交原有搜索 JSON，例如 `{"query":"如何关闭文件？","limit":10}`。
相同条件改用 `mode=HYBRID` 即为不重排的直接对照。
配置启用本身不会改变旧请求，也不启动批量任务。

新增响应字段 `ranking` 不改变既有 `items`、来源时间和原文：

| state | 含义 |
| --- | --- |
| NOT_REQUESTED | 请求使用既有基线或混合模式，未请求重排序 |
| DISABLED | 请求新模式，但后端未启用客户端 |
| EMPTY | 没有可重排的候选 |
| APPLIED | 固定模型返回完整有效分数且资料重验通过 |
| FALLBACK | 忙碌、超时、服务不可用或响应无效，保留原排序及分数 |

`ranking.model` 仅在 APPLIED 时填写；`candidates` 为实际候选数，`reason` 为固定错误码。
客户端不把 FALLBACK 展示为模型推理成功。`semanticScore` 仍为 BGE 相似度；
重排后的 `score` 是排序值，不代表答案真实度。

### 排序与一致性

1. MySQL 用户、平台、专题、意图和日期等过滤先于 Lucene/RRF 召回。
2. 选取 RRF 分数最高的至多 16 个片段；相同分数按视频 ID、块序号确定次序。
3. 发往内部模型前，以原用户和全部过滤条件重读精确来源原文、时间、来源类型及序号。
4. 仅发送查询和已重验的证据文本，不发送用户 ID、令牌以外的账号信息、图片 URL 或向量。
5. 模型输出必须匹配固定模型身份、完整唯一索引和有限的 [0,1] 数值；拒绝重定向、
   自动重试、重复 JSON 字段、额外字段、尾随数据、超过 8 KiB 的响应。
6. 模型调用成功或失败后都再次重验候选来源与索引清单；变化则返回
   `SEARCH_INDEX_CHANGED`，不以降级为由返回已失效的证据。
7. 重排前缀按 `.5 + .5 * modelScore` 排序；未重排尾部按 `.49 * oldScore` 保留。
   因此这是**受限前缀重排**，不会把未评分尾部伪装成已评分，也不会删除尾部。
8. 原有同视频分组、相邻语境合并、重复区间排除及播放器时间字段保持不变。

一致性范围为当前请求的 MySQL REPEATABLE_READ 快照；这不等于在并发删除事务提交的
同一瞬间撤回已经发送至内部服务的文字。后续新请求会重新核对归属和索引代际。

Java 使用单并发客户端，默认墙钟预算 1500ms、可配置 100ms～5s；另为检索总预算
预留 200ms。定时中止实际 HTTP 请求，限制连接/读取时间，不建立后台重试任务。
Python 内部模型预算仍为 10 秒，Java 提前取消 HTTP 并不证明 Python 原生推理同步取消；
Python 查询槽与自身期限继续限制该工作，忙碌时返回 429。

### Java 与真实模型验收

```powershell
# 将 --server 指向隔离的源码副本，避免改动现有运行 JAR。
& .tools/media-env/Scripts/python.exe Server/scripts/Test-Rerank.py --directory .tools/reranker --server Server --mysql-bin 'C:/Program Files/MySQL/MySQL Server 8.0/bin'
```

该入口显式预热本地模型，绑定已持有的回环 socket，启动真实 uvicorn 服务，
调用隔离 MySQL/Spring HTTP 测试，最后关闭服务。新重排集成测试使用真实 CPU 模型、
真实 MySQL 和 HTTP，但 BGE 向量使用固定夹具，以隔离重排编排与归属行为；
不将它描述为真实视频全流程或独立 AI 效果评测。

Java 单元测试还覆盖慢速滴流的墙钟超时、单并发释放、无重试/重定向、响应畸形、
固定候选数、重验失败、超时降级与旧分数不变。正式规模下资源/P95、五组消融及
正式 HTTPS 模型部署、多样本质量与客户端异常链路仍需单独完成。

### 统一融合后的重排序

另增 `/api/v1/search/unified?mode=LOCAL_RERANK`，默认仍为 `RRF`。
采用文本槽位重排与纯视觉锚点策略，`score` 不变、`rerankScore` 单列；
不是上述片段接口的前缀分数映射。详见 [UNIFIED_RERANK.md](UNIFIED_RERANK.md)。
