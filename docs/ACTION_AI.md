# 模型语义行动提取（V50）

## 与本地规则的区别

`/actions/suggestions` 继续提供免费 CPU 字面规则；本模块 `/actions/ai` 使用现有 OpenAI 兼容 ChatModel 真正调用配置的文本模型，允许把原理、案例转为实践草案，不要求原句有祈使动词。默认关闭，不改变一键投喂，不自动扫描历史库，不自动执行原文命令。

配置：

```dotenv
ACTION_AI_ENABLED=false
ACTION_AI_POLL_DELAY=10s
```

显式开启需要既有 `AI_CHAT_ENABLED`、兼容接口与环境变量密钥；后台工作器校验现有模型配置。每条请求仍需用户明确确认当前片段、练习方向和报价指纹；开启开关不等同每个用户已经同意付费。模型可指向已有兼容服务，本模块没有独立显卡依赖。

## 两次确认的 API 闭环

所有接口归属当前登录账号、成功响应 `Cache-Control: no-store`，不接受模型指定用户身份。

| 方法与路径（前缀 `/api/v1/actions/ai`） | 用途 |
| --- | --- |
| GET `/capabilities` | 配置开关、协议版本、确认与审核要求 |
| POST `/preview` | `{segmentId, goal}`；只读来源与费用预算，不排队、不计费 |
| POST `/jobs` | `Idempotency-Key` UUID；`{segmentId, goal, inputFingerprint, pricingFingerprint, confirmed:true}`；第一次明确确认，异步排队 |
| GET `/jobs?after=0&limit=20` | 本人任务键集分页，不暴露原文、练习方向、模型原始输出或租约 |
| GET `/jobs/{id}` | 当前状态；成功且来源仍有效时才返回已验证结构的 `drafts` |
| POST `/jobs/{id}/cancel` | `{expectedRevision}`；版本化取消，不保证已开始的调用免费 |
| POST `/jobs/{id}/actions` | `{requestKey, jobRevision, candidateIndex, editedTitle, editedDescription, dueDate, confirmed:true}`；第二次逐项审核确认，创建 OPEN 实践任务 |

练习方向可空、最多1000字，规范化后加入输入指纹；用户看到预览后确认同一内容。日期只能由用户自行选择，不接受模型推算截止时间。所有 ID、版本、索引及布尔值使用严格 JSON 类型。生成成功不等于任务已保存，读取／轮询／后台完成均不创建任务。

预览取当前拥有的已保存片段、最多三条转写与三条 OCR，各500字。返回 `invalidExcluded` 与明确的有界范围，不将被排除窗口或截断资料伪装成完整理解。输入指纹包含片段修订、原文快照与原始来源哈希（通过基础来源指纹）、版本和练习方向。原始用户/视频笔记、私有 OSS 密钥和临时签名链接不会送给模型。

## 模型协议与可信程度

复用的完整系统提示位于 `ActionModelDrafts.request`，输入仅有 `goal` 和有界 `sources`，不给模型工具、写接口或账号 ID。协议输出仅包含 `actions` 数组，0～5项；每项为：

```json
{
  "title": "在测试工作簿中练习求和",
  "steps": "先核对示例适用条件，在自己创建的测试文件中输入数据并核对输出。",
  "conditions": ["使用测试文件"],
  "sourceIndex": 0,
  "quote": "对应 source.text 的完整逐字窗口"
}
```

这是结构说明，实际引用必须来自预览，不使用示例文字充当用户依据。服务端要求 quote 与对应完整窗口严格相等，不允许删掉否定或条件后只摘半句；时间沿用来源句子／帧，不生成词级时间。拒绝重复 JSON 字段、额外字段、浮点或字符串索引、超长响应、无效 Unicode、重复任务和 Markdown 包裹。

标题最多200字、步骤1000字、条件最多5条且每条150字，完整响应最多32768字符。空数组如实返回 `NO_ACTION_SUGGESTION`，不会凑数。`evidenceValidation=FULL_WINDOW_LITERAL_MATCH_ONLY`、`semanticSupport=NOT_ASSESSED`、`reviewRequired=true`：结构与原文匹配不是语义蕴含、适用性或事实正确性的证明，模型仍可能提出错误建议，需要用户核对。

默认保存时将条件与步骤一起带入任务说明并注明待核对；用户可明确编辑标题、说明和截止日期。任务来源 `USER_REVIEWED_MODEL` 区分于手动和本地规则，三个候选元数据描述创建来源，不证明后续改写仍符合原文；`action_model_origins` 保留真实任务/账号/片段/生成任务的复合外键关联。

## 费用与异步恢复

- 使用既有全局个人预算，新增独立 purpose `ACTION_GENERATE`，与聊天、日总结、出题等共享每日调用/费用上限。预算修改会唤醒未开始的等待任务。
- 报价包含模型、价格、币种与输出预算；改变报价或来源后拒绝旧确认。报价未知不冒充免费；费用上限需配置有效计价。达到额度时为 `BUDGET_WAIT`，不会禁止读取已有资料。
- 账号锁、租约、费用预留和 `NOT_STARTED → STARTED` 栅栏在独立事务中共同提交后才有网络调用。生成期间不持有长业务事务。
- `STARTED` 调用中断／过期且结果未知时进入 `UNKNOWN`，保留可能发生费用的事实，不自动重试付费网络调用。
- 模型响应先独立持久化 `RESPONSE_SAVED`，再验证并发布；本地结算或发布失败可恢复已保存响应，不重新调用模型。无效响应也可能已产生实际费用，不当作免费重试。
- 取消、来源修改、删除或停用账号可阻止迟响应发布；已实际返回的用量仍结算。未知 token 保留 UNKNOWN 预留；迟到用量只能按独立 purpose 结算，输出超预算会暂停后续付费调用，需用户明确核对预算。
- 单用户最多三个待处理任务，CPU 后台按现有工作器单次领取处理；新建任务、候选审核与完成实践是不同操作。

第二次审核还会核对成功任务版本、当前来源与解析结果；生成任务 UUID、采纳 UUID 均精确幂等。冲突不静默重写，已软删除任务不会被旧采纳请求复活。生成与采纳不写学习事件，只有用户另行填写结果并确认完成才产生 USER_REPORTED 事件。

## 删除、兼容与当前界面

V50 增量保留旧手动／本地任务与实践事件，不回填历史任务。软删除任务清空私密文本、候选字段及模型来源映射；原生成任务保留，用户可继续核对该分析记录。删除原片段／视频／账号会级联清理分析快照、响应、任务和映射。账单数字按既有规则保留或随账号删除，不保存已删来源正文。

Android 现有任务页可以正确读取、编辑、完成及删除模型来源任务，并明确展示模型创建来源；用量页识别新费用类型。Android 已接入模型任务提交／报价确认／结果审核专页，详见 [ANDROID_ACTION_AI.md](ANDROID_ACTION_AI.md)。现有本地规则与手动入口保持不变。

## 验证

```powershell
$env:MAVEN_ARGS='-o -Dtest=ActionModelDraftsTest,ActionAiSettingsTest,ActionAiQueueIntegrationTest,ActionAiMeterIntegrationTest,ActionAiApiIntegrationTest,ActionAiMigrationTest'
& ./Server/scripts/Test-MySql.ps1
```

真实隔离 MySQL、实际 SDK 到本机 HTTP 模型协议夹具、真实登录/API、并发和故障注入，分别验证状态与费用。固定响应不是外部云模型实测或语义质量评测。

只有用户明确愿意产生一次真实模型费用并提供现有环境变量配置后，才运行以下专用门禁；默认跳过，不将跳过算作通过：

```powershell
$env:ACTION_AI_LIVE_CONFIRMED='true'
$env:MAVEN_ARGS='-o -Dtest=ActionAiLiveIntegrationTest'
& ./Server/scripts/Test-MySql.ps1
```

Android 链路通过显式本机协议夹具验收；真实供应商联调、独立人工标注的行动提取质量及正式部署仍需独立验收。源码回滚不执行生产数据库降级，恢复沿用既有备份流程。
