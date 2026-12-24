# 统一搜索融合后的 CPU 重排序

## 接口与默认行为

`POST /api/v1/search/unified?mode=LOCAL_RERANK&perVideo=3`，请求体沿用
`SearchRequest`。`mode` 缺省为 `RRF`，旧调用继续使用原有四通道融合。
本地服务默认关闭；开启方法和固定模型见 [LOCAL_RERANKER.md](LOCAL_RERANKER.md)。
没有新增数据库迁移或云调用。

```json
{"query":"如何在异常后关闭文件","limit":10,"platform":"BILIBILI"}
```

四通道召回语义/全文片段、个人笔记、画面文字、图片相似帧；每通道同时间点只投
一次 RRF 票，但保留所有来源证据。各候选池最多20条视频、每视频10个结果，
最终才应用用户的 `limit`（视频数）和 `perVideo`。默认 RRF 分组与并列规则不变。

## 文本槽位与视觉锚点

`TEXT_SLOTS_VISUAL_ANCHORED` 对融合后全局顺序中前16个有真实文字的点
执行 query/document cross-encoder 评分（数量沿用配置）。原文、用户笔记、OCR
按来源顺序去重并以空行拼接，最长4096个 UTF-16 单元，不截断代理对。
标题、查询词、图片相似标签不作为资料正文。

纯图片点没有 OCR 时不送文本模型，候选槽位不动；有 OCR 的图片只提交
`ocr_status=OK` 且非空的文字，不提交“相似画面”标签。未入预算的尾部不动。
模型仅在已评分的文本槽位间换位，同分保持原顺序。这不是图像 cross-encoder，
不直接混排 CLIP 余弦、RRF 与模型分数。最后按视频聚合会让同视频的点相邻，
视觉锚点指聚合前槽位，不承诺最终行号固定。

`score` 保持原 RRF 分数，已评分点额外返回 `rerankScore`；客户端不能再次按
`score` 排序。首要 `match` 原时间范围、其余 `evidence` 与稳定笔记片段 ID 不变。

## 状态与来源核对

响应增加 `ranking {state,model,candidates,reason}` 与 `policy`。状态包括
`NOT_REQUESTED`、`DISABLED`、`EMPTY`、`NO_TEXT_EVIDENCE`、`APPLIED`、`FALLBACK`。
仅 `APPLIED` 附模型名及上述策略，其余返回 `RRF`。模型超时、繁忙、响应错误
回退到完整原排序；`unavailable` 继续表示不可用召回通道，不伪装全通道成功。

评分前后按当前用户和原筛选条件重新读取：原文锚点及至多前后相邻一句的合法语境；
稳定笔记 ID、视频 ID、正文和区间；有效 OCR 帧和文字；图片帧 SHA、向量 SHA、
模型版本、OCR 状态与文字。不输出私有 OSS 地址。

来源缺失或不一致返回 `503 SEARCH_INDEX_CHANGED`，即使模型失败也不绕过核对。
统一编排使用 MySQL REPEATABLE_READ 只读事务，核对的是本次请求快照，
不是并发删除提交瞬间撤回已发文字的保证。后续请求重新核对。
单并发忙时429；客户端预算及无重试策略复用原实现。各通道有自身预算，
此模块不声明统一检索总 P95 达标。

## 验证与未完成部分

`UnifiedRerankTest` 覆盖兼容、关闭、空库、四来源、OCR 与占位文字隔离、视觉锚点、
候选预算、失败回退、来源失效、向量变化及并发释放。
`UnifiedRerankIntegrationTest` 使用真实 Spring HTTP/MySQL 与预热 CPU 重排模型，
验证融合、归属、平台/专题/删除、时间引用及失败 OCR；BGE 和 CLIP 使用固定向量，
不把这些夹具测试当作真实多模态效果评测。

```powershell
# --server 指向隔离源码副本，避免覆盖正在使用的运行 JAR
& .tools/media-env/Scripts/python.exe Server/scripts/Test-Rerank.py --directory .tools/reranker --server .fragpicker-runtime/ai-unified-31b6742/modified-work/Server --mysql-bin 'C:/Program Files/MySQL/MySQL Server 8.0/bin'
```

此文对应后端模块。Android 综合搜索现提供独立显式入口，见
[ANDROID_UNIFIED_RERANK.md](ANDROID_UNIFIED_RERANK.md)，其设备组件测试使用受控响应。
单视频综合模式真实设备联调记录见 [UNIFIED_RERANK_LIVE.md](UNIFIED_RERANK_LIVE.md)。
AI 工具后端接入和隔离 CPU/MySQL 协议验证见 [AI_UNIFIED_RETRIEVAL.md](AI_UNIFIED_RETRIEVAL.md)。
新版真实云模型/Android 对话链路、多样本真实视频、独立人工评测/消融、
资源/并发 P95、正式 HTTPS 部署仍待验收。
完整比赛计划未完成，CPU 重排条目继续标记为部分实现。
