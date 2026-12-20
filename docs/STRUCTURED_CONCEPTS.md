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

模型仅能从实际提供的前8条、每条最多500字符的转写样本中引用。模型输出经过结构、类型、重复名称、名称在引用中出现及引用属于样本的检查；写入时再核对当前视频、当前用户的原文。伪造或无关引用按现有重试机制处理，不保存部分增强结果。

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

当前仅处理已有增强流程提供的转写样本；长视频全覆盖、无声视觉内容的模型概念提取、前置关系生成和语义合并建议仍需后续模块实现与评测。
