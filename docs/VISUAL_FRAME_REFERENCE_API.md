# 来源区间与已有关键帧关联

## 只读接口

```http
GET /api/v1/visual/{fragmentId}/reference?startMs=13260&endMs=22000
Authorization: Bearer <当前用户访问令牌>
```

`startMs` 必填且非负；可选 `endMs` 必须严格大于开始时间。所有时间均为整数毫秒，区间为 `[startMs,endMs)`；没有结束时间表示单个时间点。参数错误返回 400，未登录 401，资料不存在、已删除或不属于当前用户均返回 404。归属只来自当前登录身份，不接受 `userId` 覆盖。

返回 `Cache-Control: no-store`。主要字段：

| 字段 | 含义 |
|---|---|
| `fragmentId`、`startMs`、`endMs` | 原样确认请求的视频与来源区间 |
| `purpose` | 固定 `CONTEXT_ONLY`：只是上下文插图，不证明转写结论在画面中成立 |
| `relation` | `EXACT`、`IN_INTERVAL`、`NEARBY` 或 `UNAVAILABLE` |
| `distanceMs` | 到来源区间最近的有效毫秒位置的距离；区间内为 0；无帧为 null |
| `maxDistanceMs` | 当前允许的区间外最大距离 10000 毫秒 |
| `frame.atMs` | 真正选中关键帧的时间，不得用来源时间替换 |
| `frame.image` | 现有私有 OSS 短期签名地址及到期时间；签名不可用时为 null |

### 选择规则

1. 精确开始时间已有帧：`EXACT`。
2. 否则，来源区间内存在帧：选区间内最早帧，`IN_INTERVAL`，优先于更接近但在区间外的帧。
3. 否则，比较开始前最后一帧和区间后第一帧，选最近的一张，距离相等选较早帧。仅距离不超过 10 秒才返回 `NEARBY`。
4. 无帧或距离过大：`UNAVAILABLE`，`frame` 和 `distanceMs` 均为 null，不回退视频封面。

结束位置不属于半开区间，因此恰好在 `endMs` 的帧是 `NEARBY`、距离为 1 毫秒，而非区间内帧。计算不使用可能溢出的绝对值运算，支持有效 `long` 边界。

10 秒是当前工程默认阈值，不是用户确认的产品指标；客户端不得自行放宽。区间内帧不受区间外阈值限制。客户端应明确展示实际帧时间及“附近/区间内画面”，不能将附近插图改称“精确视觉证据”。签名缺失、过期或图片加载失败应显示失败状态并允许重新读取，不生成假画面。

## 性能及副作用

归属检查后，最多执行两次带用户、视频、时间条件的有序帧查询，每次 `LIMIT 1`，可使用现有 `ix_visual_library(user_id,fragment_id,at_ms)`。不对全库执行 `ABS(at_ms-startMs)` 排序，不新增索引或数据库迁移。

该接口仅读取已有数据并签名已有资源；不补抽帧、不启动视觉/转写/向量任务、不调用模型，也不把 OCR 或模型描述追加成转写依据。视觉 worker 关闭时仍能读取此前保存的帧。

## 验证范围

- `VisualFrameLocatorTest`：精确帧、区间内优先、半开边界、确定性并列、最近前后帧、10秒边界、空数据、超远帧、长整数边界、非法参数不查库。
- `VisualFrameReferenceControllerTest`：归属、无副作用、上下文用途、签名缺失及失败、无资源时不签名。
- `FragmentMediaIntegrationTest` 的三个 `contextualFrameReference*` 用例：隔离真实 MySQL、实际 HTTP 路由与登录、跨账号/跨视频/删除隔离、400/401/404、签名适配器模拟、任务数量不变及大整数。模拟 OSS 不等于真实外部服务验证。

本机真实实例检查和回滚记录放在被 Git 忽略的 `.fragpicker-runtime/frame-reference-e56f0e9/VERIFICATION.txt`。该目录不是公开仓库的可携带验收证据。

Android 的转写、知识要点和个人笔记来源卡已接入此接口，校验请求回显、用途、关系、真实时间和距离；显示实际帧时间与上下文提示，播放仍保持原来源时间。详见 [客户端预览](ANDROID_EVIDENCE_FRAME_PREVIEW.md)。现有 OCR/相似画面预览仍沿用原有精确读取，不会因本接口自动放宽为附近帧。完整参赛进度继续以 [需求清单](COMPETITION_PROGRESS.md) 为准。
