# 可恢复的周期报告：统计任务与北京时间调度

## 功能与边界

在 [成长事实层](GROWTH_FACTS.md) 上增加持久化的周／月／年报告任务。当前格式为 `PERIODIC_REPORT_FACTS_V1`，模式 `FACTS_ONLY_NO_MODEL`：后台只计算真实保留记录的统计，不调用聊天模型、不产生学习事件、不推送通知。AI 对数字的受约束解释和 Android 报告页面随后独立接入，不把当前统计任务称作已完成全部比赛报告功能。

## API

所有接口沿用当前登录身份，成功响应 `Cache-Control: no-store`，不接受模型指定的用户ID。

| 接口 | 行为 |
|---|---|
| `GET /api/v1/reports/capabilities` | 处理开关、统计模式、版本、确认要求及每账号最多12条活动任务 |
| `GET /api/v1/reports/lookup?period=MONTH&date=2024-01-01` | 只读查询自然周期及最新版本，尚未创建时 `expectedRevision=0` |
| `POST /api/v1/reports` | 明确确认后排队创建／重建，202；不在HTTP线程生成报告 |
| `GET /api/v1/reports?period=MONTH&before=...&limit=20` | 本人报告元数据倒序分页，不批量返回大快照 |
| `GET /api/v1/reports/{id}` | 状态、版本、尝试次数、生成时间、当前证据状态；只在验证通过时返回本人实时事实 |
| `POST /api/v1/reports/{id}/cancel` | 以期望版本及独立请求UUID确认取消活动任务 |

创建／重建正文：

```json
{"requestKey":"6ebf1848-cf10-435b-a6ec-f03a9ed14bc5","period":"MONTH","date":"2024-01-01","expectedRevision":0,"confirmed":true}
```

日期必须显式提供，避免同一UUID在跨日／跨周重试时隐式更换周期。自然周从周一开始。已有报告必须使用 `lookup` 返回的当前版本；重建使用新的请求UUID。相同UUID和相同规范化周期／期望版本重放只返回原回执，不重新排队；改变周期、版本或操作类型返回冲突。回执包含 `receiptRevision`，报告当前版本可能在后台已继续变化，不把旧回执当成新一轮执行。

取消正文：

```json
{"requestKey":"3712a839-7726-469c-a5e6-9f19807b9e29","expectedRevision":2,"confirmed":true}
```

取消后清除任务快照和租约，自动发现／检查不会重新启用该窗口。用户明确以新UUID和最新版本重建后才恢复。只有排队或运行中的任务可取消；完成后出现版本冲突时应读取当前状态，不自动改写请求。

## 持久执行与恢复

V52 增加 `periodic_reports`、`periodic_report_requests`、`periodic_report_accounts`、`periodic_report_schedule`，通过用户外键清理账号数据，不回填任何学习行为。

任务状态为 `PENDING / RUNNING / SUCCEEDED / FAILED / CANCELLED`。默认CPU任务单批1条；领取任务先锁定归属账号与任务行，再生成租约UUID和新版本。完成必须同时匹配账号、任务版本、租约及未过期时间。旧进程晚响应、取消后响应和重建前响应都不能覆盖新任务。

未提交结果的过期租约可重新领取，最多3次；达到上限明确失败，用户可确认重建。普通生成错误不伪装成成功。任务入队与请求回执处于同一事务；快照提交失败不会遗留“已生成”状态。没有外部模型调用，恢复不会产生重复模型费用。

## 自动生成与补齐

后台按配置间隔扫描，而不是依赖某一分钟恰好存活的内存定时器：

- 每个账号按北京时间，从第一条当前保留收藏所在周期开始，持久记录周／月／年下一待发现的起始日期。
- 每次账号扫描最多推进每种周期1个已结束窗口；尚未结束的窗口不自动创建。
- 重启、停机或错过周一／月初／年初后继续推进持久游标，不跳过中间周期。手动创建的同周期报告不会重复创建。
- 无收藏账号不自动生成空报告；用户仍可明确手动生成空周期报告。
- 每账号最多12条活动任务；达到上限时不推进未入队的游标，待队列腾出容量继续。
- 账号扫描记录、窗口唯一键及账号锁协调多进程。默认每5分钟再检查已完成报告；具体延迟还取决于队列规模，不声称固定秒数内全部完成。

这里只重算免费统计，不自动启用新增付费能力，也不修改历史视频、复习评分或实践状态。

## 迟到、删除与缓存内容

每次读取成功报告，都在只读可重复读事务中重新计算当前事实并验证快照。`SUCCEEDED` 仅指某次生成任务已完成，不等于快照仍然新鲜。

- `CURRENT`：指纹及聚合快照与当前保留记录一致，返回重新授权读取的事实。
- `STALE`：迟到复习、删除、活动变化、排名变化或当前周期结束导致依据变化，旧事实立即隐藏；后台检查后重新排队。
- `INVALID_SNAPSHOT / INVALID_WINDOW`：损坏或不匹配的内容不返回。有效窗口的快照可以后台重建，非法窗口可通过明确重建修复。
- `NOT_READY`：排队、运行、失败或取消时不输出伪造报告。

数据库只保存聚合数值、日期和固定解释文本；视频排行ID不明文缓存，仅以摘要参与一致性绑定。返回的排行重新从当前账号读取，不读取缓存中的来源标识。报告不缓存问题、答案、转写、笔记、实践结果正文或OSS地址。账号删除级联清理快照、回执和调度游标。

统计口径仍以事实层为准：复习时间可由离线客户端声明，实践完成为用户自报；次数不是观看时长或客观掌握度。没有历史任务分母的完成率等指标仍明确未知。

## 配置与验证

```dotenv
REPORT_WORKER_ENABLED=true
REPORT_POLL_DELAY=30s
REPORT_LEASE_DURATION=2m
REPORT_CHECK_DELAY=5m
REPORT_ACCOUNT_SCAN_DELAY=5m
REPORT_BATCH_SIZE=1
```

默认开启的是本地免费统计工作器，无聊天／云端依赖。关闭后任务继续保存在数据库，能力接口明确显示 `workerEnabled=false`；重新开启并重启后继续处理。Java启动绑定校验时长和批量范围；Windows启动检查接受这些配置并校验开关，不连接数据库或云服务。

```powershell
$env:MAVEN_ARGS='-o -Dtest=PeriodicReportCoreTest,PeriodicReportIntegrationTest,PeriodicReportWorkerIntegrationTest,DatabaseMigrationTest'
& ./Server/scripts/Test-MySql.ps1
& ./Server/scripts/Test-StartupConfiguration.ps1
```

测试使用一次性真实MySQL、实际服务／HTTP认证及可控时钟。除租约、幂等、版本、并发、取消、故障、删除、迟到、跨周期和调度游标外，还由Spring实际 `@Scheduled` 触发一次闭合周报告，无手动调用执行器。固定教学资料不替代真实参与者实验；本模块没有真实云模型联调或已完成Android报告页面的声明。

源码回滚保留原文件和哈希，不自动删除生产报告表或降级迁移历史；实际部署应沿用现有数据库备份、环境配置与恢复流程。
