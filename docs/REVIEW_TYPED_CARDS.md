# 六种题型：逐题审核保存与复习

## 数据迁移与兼容

V42 只增量创建 `review_card_content` 附表，以 `(card_id,user_id)` 复合外键绑定原卡片。旧手工问答卡不回填、不改 creation_payload、版本或学习历史；附表为空时仍返回 `QUESTION_ANSWER / USER / content=null`。原创建、读取、分页、编辑、删除及 FSRS 评分接口保留。

附表记录六种 kind 和有界 JSON 内容：选项、正确项、代码、服务端原始依据（类型、序号、时间、500 字内摘录）、逐字引文、生成任务 ID、原草稿序号和协议版本。不保存临时 OSS 签名地址，不接受模型指定的账号或媒体地址。经审核卡标记 `origin=AI_REVIEWED`；`semanticSupport=NOT_ASSESSED` 不变，审核不等于语义自动证明。

## 显式审核接口

`POST /api/v1/reviews/drafts/jobs/{id}/cards`，需要本人登录。

```json
{
  "requestId": "2e203d79-aa32-4e29-8d60-7c52ff795292",
  "jobRevision": 5,
  "draftIndex": 0,
  "confirmed": true,
  "editedDraft": null
}
```

- requestId 由客户端生成并持久保留用于原请求重试；不是每次发送时重新生成。
- jobRevision 使用最新任务详情返回的 revision；draftIndex 是 0～4 的原草稿序号。
- confirmed 必须为 JSON true。editedDraft=null 表示审核后原样保存。
- 修改后保存时，editedDraft 为与出题协议相同的八字段对象：kind、question、answer、options、correctIndex、code、sourceIndex、quote。服务端重新解析所有约束；不能换到原草稿之外的来源下标。
- 首次 201，完全相同的原请求重试 200。返回原 `Created` 格式 `{detail,reused}`，响应 no-store。

服务端先锁本人账号，再核对 UUID 和已保存请求，随后锁本人生成任务。新保存要求 SUCCEEDED、RESPONSE_SAVED、任务版本一致、当前来源指纹一致、原响应协议有效；选择单条草稿，重新验证用户修改内容，再原子写入卡片、附表与当前证据快照。

读取和审核不调用模型、不再收费、不自动生成评分。任务能力关闭后，已成功且来源仍有效的草稿仍可审核保存。不同账号 404；来源或版本变化 409；不合法题目 400。

原请求重试优先查卡片创建内容：卡片随后编辑或来源变化时，返回当前卡片而不覆盖编辑；不同原请求内容复用同 UUID 返回 409。删除卡片会清除题目、创建内容、证据、附表、评分和调度，保留既有墓碑规则；迟到审核请求不复活已删除卡片。源片段/视频/账号删除时附表级联清理。

## 题型与编辑

| 题型 | 保存及读取约束 |
|---|---|
| QUESTION_ANSWER | 保留问题、答案及原文引文 |
| MULTIPLE_CHOICE | 2～6 个不同选项，正确下标与答案原文一致 |
| TRUE_FALSE | 答案只能为 TRUE / FALSE |
| CLOZE | 问题恰有一个 `{{blank}}`，答案存在于引文 |
| IMAGE_QUESTION | 必须来自 OCR，保留真实画面点和 Long 序号 |
| CODE_UNDERSTANDING | 代码逐字包含于来源引文 |

原 PUT 卡片接口可编辑问题/答案并保留题型和证据。选择题答案必须匹配已有选项，服务端据此更新正确下标；其他题型仍验证对应规则。保存后新建学习周期、保留旧版本评分历史。审核前可修改八字段（含选项和代码）；保存后的完整选项/代码编辑器仍待后续交互接入；[Android 草稿审核页](REVIEW_GENERATION_ANDROID.md) 已可在首次保存前修改这些字段。

## Android 复习兼容

StudyCard 严格读取六题型与 AI_REVIEWED 标记，不将未知类型静默当作问答。选择题显示选项；代码使用等宽字体；判断题揭示后显示中文答案；填空保留空位；看图题保留长时间点并提示回看原画面。评分仍需先揭示答案，四档 FSRS 反馈规则不变。卡片列表、编辑、删除和来源跳转继续可用。

[Android 出题确认/审核页面](REVIEW_GENERATION_ANDROID.md) 已接通；看图题当前通过原视频回看入口查看画面，卡片内联关键帧预览仍待接入，不能将时间提示冒充图片显示。

## 验证与回退

真实隔离 MySQL 测试覆盖六题型保存/读取/评分、并发幂等、审核后编辑、旧请求重放、来源失效、跨账号、HTTP 整数校验、附表写失败原子回滚、删除清理和 V41→V42 保留旧卡片。出题响应在本测试中为明确的成功任务协议夹具，不冒充真实模型出题质量。

Android 设备测试覆盖六题型解析、无效元数据与大下标溢出、选择题揭示前后、代码与长 OCR 时间提示；构建和 lint 另行执行。该测试不是实际 OSS 图片/视频播放或真实云服务验收。

源码回滚只在独立副本验证。生产回退仍需保留已执行的迁移与备份，不通过删掉 V42 或清空数据库降级。
