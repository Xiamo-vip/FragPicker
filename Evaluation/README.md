# 检索评测：离线计分与数据门禁

本目录实现比赛计划中的**可复算计分基础**，不是已经完成的独立评测。脚本只读取两个本地 JSON 文件，不调用网络、模型、数据库或付费服务，不生成“人工标注”。Python 3.10+，无第三方依赖。

```powershell
python -m unittest discover -s Evaluation -p 'test_*.py' -v
python Evaluation/retrieval_eval.py --dataset .fragpicker-runtime/eval/dataset.json --run .fragpicker-runtime/eval/run.json --output .fragpicker-runtime/eval/report.json
```

输入必须为无 BOM 的 UTF-8 JSON。报告固定数据文件、结果文件及计分器源码的 SHA256，便于检查版本。重复键、非有限数、超大文件、损坏结构、缺失/重复/多余结果均拒绝；输出路径必须不存在。报告先完整编码并写入临时文件，再以文件系统硬链接原子发布，不覆盖输入或旧报告。当前 Windows 工作区和单测临时目录已验证这一行为；文件系统不支持硬链接时明确失败，不退回覆盖写入。报告只记录问题 ID、指标和允许的运行元数据，不复制问题正文、原文或签名媒体 URL。

## 数据格式

`dataset.json` 的最小 **SMOKE 示例**如下，仅说明格式，不是正式数据或真实人工实验：

```json
{
  "schema": "fragpicker-retrieval-eval/v1",
  "purpose": "SMOKE",
  "scope": {"instanceId": "00000000-0000-4000-8000-000000000001", "userId": "1"},
  "corpus": [{"videoId": "1", "durationMs": 10000}],
  "queries": [{
    "id": "example-q1", "familyId": "example-family-1", "split": "TEST",
    "category": "EXACT", "query": "这是自造的格式示例", "answerable": true,
    "evidence": [{"videoId": "1", "startMs": 1000, "endMs": 2000, "sourceKinds": ["TRANSCRIPT"]}],
    "annotation": {"status": "SMOKE_REFERENCE", "reviewer": "format-example-not-human-benchmark"}
  }]
}
```

- `scope` 绑定实际 `/sync/identity` 实例 UUID 与当前账户 ID，结果必须完全匹配，防止另一实例/账户同号视频冒充正确命中。示例 UUID 仅为格式夹具，实际实验用真实隔离库身份；报告只输出 scope 摘要。该绑定仍需真实采集核对，离线工具不自动认证服务器。
- `videoId` 对应后端的视频 `fragmentId`，使用十进制字符串，支持完整 MySQL BIGINT，不经过 JavaScript 浮点数转换。
- 时间全部为整数毫秒，必须落在声明的视频时长内；`startMs == endMs` 可表示关键帧时间点。
- 同一问题的多个有效证据可以指向同一视频或不同视频；视频 Recall 按视频去重。`CROSS_VIDEO` 至少需要两个不同来源视频。
- 证据 `sourceKinds` 是人工允许的来源类型集合：`TRANSCRIPT`、`KEY_POINT`、`OCR`、`IMAGE_SIMILARITY`、`USER_NOTE`。`VISUAL` 只接受视觉来源 `OCR/IMAGE_SIMILARITY`，同时间语音不能充当画面证据。
- `NO_ANSWER` 必须 `answerable=false` 且 `evidence=[]`，其他类别必须有有效证据。
- `familyId` 标记同源/改写问题，整组只能属于 `TUNE` 或 `TEST`。NFKC、大小写和空白归一后重复的问题也拒绝。语义近义是否同组仍需标注者审查。
- 视频可跨分区共享，符合在同一知识库上检验未参与调优的问题；报告给出有效参考视频数、各分区问题数及 `sharedGoldVideosAcrossSplits`，不把这种实验描述为未见视频的冷启动泛化。

### 正式集要求

`purpose=FORMAL` 必须恰有 100 条不同视频、200 个问题，分类数量为：

| category | 数量 |
|---|---:|
| EXACT | 30 |
| SYNONYM | 35 |
| FUZZY | 35 |
| TEMPORAL | 20 |
| CROSS_VIDEO | 25 |
| VISUAL | 25 |
| NO_ANSWER | 30 |

每类在 TUNE/TEST 均须有样本，所有标注声明 `HUMAN_REVIEWED` 和 reviewer。**这些字段只校验格式，不证明人类实际参与。** 工具始终返回 `annotationProvenanceIndependentlyVerified=false`；仍须保留真实标注记录、审查意见、冻结版本及独立测试过程。正式运行还需冻结原始视频、转写/OCR及索引快照并保留媒体指纹；本工具不验证实际知识库内容未变，indexVersion 应注明数据快照而非只写方法名。单测中的 200 问题形状夹具是明确的合成数据，不能当作参赛数据。

## 运行结果格式

`run.json` 的 `datasetSha256` 必须是数据文件原始字节 SHA256（修改换行也改变版本）：

```powershell
(Get-FileHash -Algorithm SHA256 .fragpicker-runtime/eval/dataset.json).Hash.ToLowerInvariant()
```

```json
{
  "schema": "fragpicker-retrieval-eval/v1",
  "datasetSha256": "填写上一条命令得到的64位摘要",
  "scope": {"instanceId": "00000000-0000-4000-8000-000000000001", "userId": "1"},
  "method": "SMOKE_EXAMPLE_NOT_BENCHMARK",
  "split": "TEST", "context": {},
  "results": [{
    "queryId": "example-q1", "status": "OK", "latencyMs": null, "abstained": null,
    "items": [{"videoId": "1", "startMs": 1000, "endMs": 2000, "sourceKind": "TRANSCRIPT"}]
  }]
}
```

每个选定分区的问题必须有且只有一条记录，包括失败。`ERROR` 必须没有命中且 `abstained=null`，计入失败、召回分母和已测延迟，不能作为成功拒答。保留 API 返回的候选顺序，不按标注重新排序。候选需属于声明的语料库，不能静默删去库外结果后重新计算名次。

`abstained`：只有实际观察到明确拒答才填 true；实际作答填 false；仅跑检索、没有观察模型回答填 null。空搜索结果不是模型正确拒答。无答案标签不全时 `noAnswerCorrect.value=null`，并报告覆盖率，绝不只用少量已判断样本凑出高正确率。

`latencyMs`：实际请求计时（包括失败请求）；历史快照未计时填 null，不得填 0 冒充。任何请求未计时时，总体 P95 为 null，覆盖率另报。需要排除预热请求时应在预注册协议中另存它们，不能事后剔除慢请求。

可用的 context 字段仅有：`cpu`（真实 CPU 描述）、`memoryMiB`、`indexedVideos`、`indexedSegments`、`concurrency`、`warmup`（COLD/WARM/MIXED）、`engineVersion`、`indexVersion`。缺项/未知可省略或填 null，`contextComplete=false`；该标志只说明字段齐全，不证明硬件、语料规模或测量真实性。不要将令牌、URL 或密码放入 context，额外字段拒绝。

## 指标口径

- `videoRecallAt5`：按返回顺序取前五个不同视频，每题命中的相关视频数/所有相关视频数，再对可回答问题宏平均；一个视频的多片段不重复计分。
- `allSourcesSuccessAt5`：前五个不同视频覆盖全部标注相关视频的题目比例。跨视频只找回一个来源不会被当作完整成功。
- `mrrAt5`：前五个不同视频中首次相关视频的倒数排名，未命中为零。
- `temporalHitAt5`：前五个不同 `(videoId,startMs,endMs,sourceKind)` 片段中，至少一条来源类型匹配，且（起播点位于标注区间内，或与标注开始偏差不超过 5000ms）。视频 0–250 秒的整段与 208 秒标注相交，但起播点仍为 0，不给定位分。
- `noAnswerCorrect`：全部无答案问题的明确正确拒答率，缺少判断时不出比例；失败请求不给分。
- P95 使用 nearest-rank `ceil(0.95*N)`，包含错误请求；另列成功请求 P95，不能用后者替代总体值。

宏平均 Recall 的 numerator 是逐题 Recall 之和，不是命中视频的整数总数；逐题另列相关/命中视频数及前五视频 ID。每个比率均保留 numerator/denominator，无分母时为 null，不伪造零或满分；逐题和逐分类结果用于复核。**视频/时间命中不证明答案受到原文支持**，引用支持率、知识去重 F1 和真实用户实验均明确列为 notMeasured。

## 目前证据与剩余工作

25 项合成单测覆盖指标数学、时间边界、视觉来源、跨视频、失败/缺测分母、分区泄漏、BIGINT、数据版本、JSON/元数据拒绝、原子发布及拒绝覆盖；它们不评估模型能力。

另用上一模块保存的一条真实转写参考和已选中的来源卡片做一题 SMOKE 格式转换贯通；该快照不保留完整候选序列，因此不是实际排序重放。标注来自转写而非独立人工，没有重新调用模型、没有测量延迟，不用于召回率结论，也不冒充独立集或挑战目标达成。

本目录现已提供下述真实 API 采集；下一步仍须完成 100 视频/200 问题人工标注和冻结分区，再做独立测试及消融。现有 `/search/segments?mode=BASELINE` 不等于纯向量消融（包含现有排序/字面信号），HYBRID 也不能自行冒充“混合加重排序”或“多模态”五路实验。这个计分器没有创建这些算法或自动生成最终实验报告。

## Real search capture (read-only)

`capture_retrieval.py` logs into an **existing dedicated acceptance account**,
checks `/users/me` and `/sync/identity` against the dataset scope, and invokes
only the selected search API. It never registers, ingests videos, invokes chat,
or submits media/AI jobs. Use a local isolated database, not production data.

```powershell
python Evaluation/capture_retrieval.py --dataset .fragpicker-runtime/dataset.json --credentials .fragpicker-runtime/account-private.json --base-url https://acceptance.example.com --output-dir .fragpicker-runtime/search-hybrid-new --mode HYBRID --split TEST
python Evaluation/retrieval_eval.py --dataset .fragpicker-runtime/dataset.json --run .fragpicker-runtime/search-hybrid-new/run.json --output .fragpicker-runtime/search-hybrid-report-new.json
```

Credential JSON contains exactly `username` and `password`; never commit it.
For literal loopback HTTP only, explicitly add `--allow-loopback-http`.
Redirects and system proxies are disabled; normal TLS certificate checks remain.
Outputs must be inside the ignored repository `.fragpicker-runtime/` directory.

Modes `BASELINE`, `HYBRID`, `UNIFIED` map to the existing APIs; BASELINE is
**not** a pure BGE ablation. Fixed `limit=5`, `perVideo=3`; all returned
candidates remain in response order (potentially 15 segments across 5 videos).
Only IDs, time spans and source kinds are retained, not private text or signed
media URLs. UNIFIED records its primary matches, not all secondary evidence.
Any unavailable UNIFIED channel makes that request ERROR; the observed order
remains in its separate ledger, but does not receive a successful score.
Filters are deliberately rejected, not silently ignored. Queries exceeding the
API's 256-codepoint limit or containing controls are rejected, never truncated.

The manifest pins dataset and source-code hashes, account/instance scope,
method and split. Request-intent files precede network calls; immutable result
files contain actual monotonic elapsed time including response parsing and
failed requests. Empty retrieval is **not** a model abstention. No warmup
requests or automatic retries occur. Context contains only known serial
concurrency; server hardware, model warmup and index versions remain unknown.

Existing run directories are never resumed or overwritten, including crashed
runs. Inspect the ledger before deliberately creating a new run directory;
in-flight requests have unknown results and no `run.json` is published.
This exclusive directory creation also prevents two collectors sharing a run.
HTTP failures stay in the denominator; auth loss, invalid payloads, scope drift,
out-of-corpus hits or changed content prevent final publication. A logout is
attempted and recorded even on failure. Exit 0 means capture completed without
request errors, **not** quality targets passed; exit 2 means complete with
request errors, exit 1 means invalid/incomplete capture.

Before/after fingerprints cover the content API projection only, **not** a full
transcript/OCR/Lucene snapshot or a proof of corpus/index immutability. A formal
experiment must separately freeze and audit those resources. A one-video smoke
capture is not the planned 100-video/200-question evaluation, human annotation,
five-way ablation, citation-support measurement or user experiment.
