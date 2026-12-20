# 有据可查的结构化概念提取

## 启用

本地关键词、术语和书名抽取继续默认运行。新的模型概念提取默认关闭，显式配置：

```dotenv
CONCEPTS_EXTRACT_WITH_ENRICHMENT=true
```

还需要原有的知识增强和聊天模型配置可用；此开关不会自行开启聊天模型、生成后台升级任务或重跑历史数据。关闭时保持原五字段摘要协议，不请求概念。开启时在同一次摘要请求中附加概念输出，不增加模型调用次数，但输出 token 可能增加。

## 输出契约

```json
{"name":"差商法","kind":"METHOD","quote":"牛顿演示差商法。"}
```

类型：CONCEPT、TERM、PERSON、WORK、EXAMPLE、METHOD、STEP。每条视频最多24项，名称2～128字符，引用最长500个Unicode字符。兼容旧的五字段模型响应，缺少concepts时按空列表处理。

模型仅能从实际提供的最多8条、每条最多500个Unicode字符的原文样本中引用。原文采样覆盖TRANSCRIPT与已完成的OCR；每种来源沿时间排序后的记录序列均匀选点，包含首尾，而非只取开头。两种来源均充足时各4条，某种来源不足4条时将剩余名额交给另一种。画面仅接受READY/PARTIAL任务中ocr_status=OK且含有效文字的帧，不采用失败、排队或未完成的分析结果。

sourceSamples每条携带sourceKind、sourceOrdinal、startMs、endMs、text；OCR时间为点时间（startMs=endMs）。提示词中的来源类型及时间只是元数据，不作为可引用正文。旧的Java字符串采样入口保留兼容。

模型输出经过结构、类型、重复名称、名称在引用中出现及引用属于样本的检查。提交时重新核对实际发送样本的用户归属、来源位置、时间和文字；不是重新分配名额后再验证。这样迟到OCR改变采样配额时，已发送的合法语音引用仍然有效，不需要额外调用模型。原文被修改、来源归属错误或引用伪造时拒绝提交，不保存部分增强结果。

## 入库与来源

V28增量迁移为fragment_knowledge增加可空JSON字段concept_candidates，不改写旧视频，也不自动触发付费处理。候选与摘要在同一事务内保存，既有租约、幂等和账号校验不变。

索引完成时只把确实包含引用的TRANSCRIPT/OCR片段连接到概念。来源origin为MODEL，证据仍是原始转写或OCR，而不是模型生成内容。摘要、个人备注、其他视频和同名但不含引用的画面不充当该模型候选的证据。模型候选缺失或损坏时继续使用已有本地抽取。

同段共现仍只生成RELATED_TO，不推断PREREQUISITE、SUPPORTS或CONTRASTS。已有人工修正的名称、别名和类型不会被重新抽取覆盖。删除最后一条资料时沿用既有引用清理机制。

## 验证与运行回退

```powershell
$env:MAVEN_ARGS='-o -Dtest=KnowledgeEnricherTest,EnrichmentConfigurationTest,EnrichmentIntegrationTest,SearchIntegrationTest,DatabaseMigrationTest'
& ./Server/scripts/Test-MySql.ps1
```

该命令使用隔离MySQL；模型响应为测试夹具，搜索套件包含真实本地CPU BGE/HTTP验证，不代表云模型提取质量已验收。

运行回退只需关闭CONCEPTS_EXTRACT_WITH_ENRICHMENT并重启；保留V28字段与已有数据，不执行删列降级。源码回滚副本验证与测试结果记录在本次模块的VERIFICATION.txt。已保存的有据概念仍然可读；关闭开关不会删除资料。

普通语音视频的索引也纳入已完成OCR，保留语音增强摘要；无声视频的本地OCR摘要仍避免重复进入索引。只拥有画面文字的资料在显式执行增强且开启概念提取时，也能生成可回溯至OCR点时间的类型化概念。

采样不代表逐句、逐帧完整理解：每次仍有8条/4000字符上限。尚未完成OCR时不阻塞语音增强；不自动对历史资料或迟完成的视觉任务发起新的付费增强。视觉晚于索引完成时，仍需后续显式升级/重建流程纳入该索引。这里不宣称已经完成全视频概念覆盖、真实OCR模型质量评测、前置关系生成或语义合并建议。
