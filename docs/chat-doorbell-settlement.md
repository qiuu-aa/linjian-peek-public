# Chat 门铃：逐轮结算与诊断

## 问题与修复边界

只读核实本次报告的三阶段候选：第一条silent，后两条expired/stale且无notification_attempted_at。旧complete不检查事件就返回ok并清零数据库和进程故障计数，MCP还把业务拒绝当作成功工具结果。历史数据没有接口尝试日志，不能据此断定当时是模型未调用还是接口拒绝；更不能把Chat平台的completed当业务结算证据。

新complete检查本轮完整领取清单，而不是当前仍持有该租约的事件子集。过期清理、事件被新轮次重新领取均不能让旧清单消失。剩余未结算、过期/失去租约、排队结果不确定都返回ok=false、business_success=false、faults_reset=false和事件诊断。同一轮complete/fault重试只计一次故障；成功收尾的重复调用不清掉后来故障；并发收尾用独立completion_key保证只有第一次能够重置计数。只有真正成功且无其他未完成轮次，才重置进程计数。

正常发送依然是原原子租约CAS→原通知排队→实际排队确认。sending/uncertain不能靠重复请求变成成功，也不重排通知。silent现在同时检查事件期限和租约期限，不能将过期事件事后改成静默；成功静默可幂等重试。发送或静默的自主决定仍由Chat作出，后端没有写死催睡，也没有读取自主阅读Quiet Hours或Pocket普通闲聊冷却。原生事件、小时兜底、20%抽签保留，取消普通聊天每日保底，门铃实际发送间隔见 proactive-chat.md；autonomy仍无通知资格。

## 接口与旧提示词兼容

begin新增lease_until、completion_requires_settlement和complete_args，并持久化round/claim；每轮仍至多领取原来的5条。

建议任务按以下协议收尾（仅交付文字，不修改已运行任务或时间表）：

1. 保存chat_doorbell_begin返回的lease_token及全部events。先对每条调用send或silent；判断正文和是否联系仍按当前任务及实际情境自主决定。
2. 收尾使用action=chat_doorbell_complete，text=JSON.stringify(begin.complete_args)。必须检查ok=true及business_success=true；Chat文字和平台completed都不代替接口结算。
3. 收尾返回unsettled_events时检查诊断；仍在有效租约内可补做真实发送/静默，再以相同lease_token收尾。过期或失去租约则不补发。notification_queue_uncertain/sending不重发。
4. 失败按原alert_user规则处理。同轮显式fault也带lease_token；complete已返回consecutive_failures时不重复计数。不为诊断发送测试通知。

旧complete {}仅在该设备恰好有一个open轮次时兼容推断；并发多个轮次或无法定位时返回round_lease_required，不猜最新轮次、不清零。建议显式租约避免歧义。原activity正式分享资格不改。

## 诊断与隐私

现有chat_doorbell_status增加round_settlement_supported、最近rounds和claims。新表只存租约/事件ID、时间、接口种类、次数、结果代码和收尾状态，不新增消息正文、手机屏幕内容或隐藏推理。

- completion_attempts=0：没有持久化的收尾检查记录。
- decision_attempts=0、no_decision_recorded：没有持久化send/silent调用记录。存储中断可能妨碍审计写入，因此不能绝对宣称“模型没有调用”。应结合MCP工具轨迹及HTTP返回request_received。
- decision_rejected_or_failed配last_action/last_result：如lease_mismatch、lease_expired、event_expired或notification_queue_uncertain，证明后端已记录收到调用及拒绝/失败原因。
- MCP对业务ok=false或HTTP异常标记isError=true，并保留原诊断。后端HTTP错误附operation/request_received/error_code，不能只看HTTP200。

## 数据与部署

既有Palm D1新增server/migrations/003_chat_rounds.sql两表和索引。先备份并恢复校验，再应用迁移；更新既有peeper-doorbell-storage的SQL白名单，保留旧查询供滚动兼容，最后合并并让原Render Python及Node MCP自动部署。所有数据仍在同一个既有D1，没有付费服务或额外唤醒任务。Pocket Worker、阅读/预约、After Hours源码不变。

真实分级熬夜提醒留待后续自然事件：检查各条真实候选的send/silent/complete实际结果及round/claim诊断。不要重放已过期的两条，也不要为了验收向用户发送催睡通知。

## 本轮验证记录

本地61项Python测试、6项真实MCP/HTTP及OAuth/Events测试通过，SQL白名单--check和Node语法检查通过。测试包含正常发送/静默、漏处理、空队列、错误及过期租约、真实事件过期不补发、排队确认丢失、排队后持久化失败、并发发送/收尾、重复故障、重启恢复、HTTP存储失败与业务失败不能清零。发送测试只使用隔离命令接收器。

迁移前备份：`/workspace/private-backups/doorbell-settlement-before-003.sql`，546384字节，SHA256 `ac696ad0e529511c828a1b2f2ca8d80719821aebf4907385e7485f03d5229347`。完整SQLite恢复通过，含583条门铃事件；备份权限0600，未提交Git。


## 上线结果

[PR #16](https://github.com/qiuu-aa/linjian-peek-public/pull/16) 已合并，运行源码合并提交68d99ee。PR的Android Debug/Release CI均通过，Debug流程也实际执行61项Python和6项MCP回归。003迁移应用成功，存储Worker版本dfd54aa7-5214-4a98-abd4-e575e09125d8、部署5d5352db-db5b-4045-bf57-31764d6a2b5a已100%生效，原D1和STORAGE_TOKEN绑定保留。原Python及Node MCP自动部署已用实际接口核验。

线上通过现有已认证MCP读取round_settlement_supported=true；只对不存在的诊断租约请求complete，收到ok=false/business_success=false/faults_reset=false/request_received=true，MCP isError=true，故障记录保持原值，未创建round/claim或发送通知。历史三条事件仍为silent/expired/expired，两条过期事件没有notification_attempted_at。没有领取、处理或重放真实候选。该探针验证的是业务拒绝和工具错误传播，不是自然催睡验收。

现有Chat门铃任务prompt/schedule/is_enabled与修复前一致；Pocket与After Hours仓库、所有唤醒日程和通知权限未改动。完整机器记录见 [deployment.json](records/doorbell-settlement/deployment.json)。真实熬夜提醒仍待后续自然事件。
