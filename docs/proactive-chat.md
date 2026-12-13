# 自由主动交流与 Chat 执行修复

复用原 Chat 门铃及其每小时调度，不新建自动化，不改变手机事件过滤或 MCP Events 的生产链路。

后端 `CHAT_DOORBELL_ENABLED=true` 时运行小时定时器，在现有每小时兜底的 41 分计划自由留言。每个北京时间小时用 secrets.randbelow(1000000) 抽签，结果小于 200000 即选中；D1 的 peeper_free_draws 主键保证并发、重启和重复调用不重抽。begin 调用也会补齐延迟执行的当前计划。抽中仅产生候选，可以选择静默，整天没有普通消息也是正常结果。旧的 daily_minimum 待处理事件只结算为静默。

Chat 通过已有 send_phone_command 工具的 chat_doorbell_* action 调用后端，参数放在 text JSON 中。这些操作不转发给手机，后端直接做 D1 清理、领取、发送资格、幂等和状态更新；不再要求 Chat 临时发现 Cloudflare 工具并生成 SQL。Node 对这些操作使用 35 秒超时，普通手机命令保留原超时。

操作：begin 返回最多五条原队列记录与租约；send 接受 event_id、lease_token、message，原子校验租约尚未到期并领取发送资格后只排队一次通知，并返回必须在 Chat 输出的同文消息；silent 支持普通事件、抽中候选、活动分享和测试事件；activity 使用小口袋 run_id 建立幂等的即时分享资格；recorded 在小口袋实际记录成功后标记联系记录完成；status 读取最近发送和抽签记录；fault 连续三次故障只告警一次，整轮成功后 complete 才重置，领取成功不能掩盖连续发送故障。后端存储故障另有进程内连续计数，避免存储故障自身使告警计数失效。

消息日志在 peeper_chat_messages 中保留正文、command_id、原因、手机状态及联系记录标记。queued 只表示排队；手机 /api/device/report 的实际回执才标为 delivered 或 failed。不能把队列状态或任务 completed 当作手机已展示、Chat 已发布的证据。Render 临时命令队列仍沿用原机制，发送资格进入 sending 后结果不明不自动重发，以防重复通知。

现有 APK 的提醒固定使用有声高优先级通知频道，没有无声参数。后端如实返回 quiet_supported=false；本次不要求重装 APK，也不声称实现了无声通知。

普通闲聊、随机敲敲和主动分享在 chat_doorbell_send 中统一执行 150 分钟间隔。reason_type 默认按来源保守判定，普通消息传 free_chat，真实晨间问候传 morning，催睡传 other，明确及时回应的特定手机事件传 timely。门铃对事件类型和租约校验后，在同一 D1 批次内静默或占用发送资格。sending、queued、delivered 和结果未知的 uncertain 均防止重复打扰。确定失败不占用新事件间隔，同一事件不重发。跨午夜不重置。冷却静默返回 settled=true、notification_queued=false，不记新联系。早安和催睡不消耗普通联系间隔。正式放风的每日资格不变。

## 2026-12-03 真实环境验收（北京时间）

- 后端程序持久抽签：09时 roll=591765，未选中；10时 roll=84436，选中。抽签上界1000000、阈值200000，重复领取沿用同一结果。
- 每日保底和10时抽签各实际发送一次。D1 两条消息均为 delivered，手机回执均为 heads_up_notification_sent，contact_recorded 均为1；小口袋实际返回两条独立正式联系记录。未把排队结果当作展示成功。
- 对10时抽签重复发送，返回 duplicate=true、notification_queued=false。重复写入同一小口袋幂等键，返回同一联系记录 ID，没有新增联系。
- 同轮普通手机事件正常结算为 silent；自由留言没有因普通事件静默而取消。未新增手机事件过滤或冷却限制。
- 本地后端49项队列/事件测试、8项既有服务测试通过，包括并发只发送一次、过期租约不能发送、重新领取拒绝旧租约、故障连续合并与完成后恢复。
- 原 Chat 每小时任务已恢复启用，原有41分调度未改；原生事件持续订阅和每日自由探索仍启用，没有新增自动化。

### 早期验收的边界

本次 run_now 明确返回 inline_run（Ready to run in this conversation），上述真实通知和联系记录由当前 Work 内联执行完成。它们验证了生产后端、手机和小口袋；不能作为独立原 Chat 被唤醒、在其原会话发布同文消息的证据。当前工具没有要求 run_now 在独立原 Chat 后台执行的参数，本轮没有通过另建任务或改动既有小时调度绕过这一点。

原 Chat 10:37的一次运行被记录为 completed，但输出为空且 requires_user_action=true，之后任务处于暂停。接口未提供具体操作要求、暂停操作者或完整工具轨迹，不能据此锁定具体工具或操作。

## 后续独立原 Chat 验收

- 11:05:42–11:06:13：现有原 Chat 任务独立运行，自行生成正文，完成掌心窗发送、小口袋正式联系记录，并在原 Chat 发布同文消息。D1 验收记录 `free:acceptance:independent-chat:2026-12-03` 为 sent，消息实际回执 delivered，contact_recorded=1；小口袋返回正式联系记录。原 Chat 的运行结果正文逐字等于消息表正文，requires_user_action=false。Work 本轮没有调用 send 或代写正文。
- 这是明确标记的用户请求验收资格，不冒充手机活动、小时抽签或小口袋每日探索结果；不改变20%概率、每日保底、手机过滤或普通事件自主判断。
- 11:08的真实原生事件转发仅调用一次 run_now，得到异步已请求回复，无 inline_run。不能仅由此宣称执行完成；随后独立原 Chat 将对应真实手机事件结算 silent。
- 11:10:00–11:10:19：独立原 Chat 静默运行完成，latest_result=null、chat_ref=null；对应事件为 silent，没有新增手机通知或技术报告。提示词已删除作为最终正文的 JSON 控制标记，改用运行平台的原生无更新结束方式。
- 为独立验收临时提前了现有任务的两次执行，随后已恢复原每小时41分13秒调度和 condition_watch。没有新建自动化。

任务引用现已统一为用户新建的「掌心窗Events」，临时公开浏览、探索新话题、读取候选和随机主动联系无需领取正式每日放风资格。用户手动修改的每日放风提示词保持原文。

### 暂停、授权与会话隔离

已在原 Chat 历史找到首次发送的授权线索：用户记录了自由留言工具弹出授权并选择“始终允许”，该轮随后直接输出静默控制标记，发送未完成。后台同时记录 requires_user_action=true，队列仍在 processing、没有通知发送记录。首次暂停与这次工具授权及中断运行未继续执行有关。没有将本次成功归因于修改旧 peeper 的权限；任务现已明确使用新插件掌心窗Events，当前新插件继承“允许低风险操作”，独立验收无需新授权即完成发送。

原生转发任务采用 existing_chat，事件运行仍会插入开发执行上下文。已加强单事件执行边界，明确不接续、总结或结束开发工单；但提示词约束不等于运行隔离。现有 update_subscription 和 Automations.update 接口均未暴露 conversation_id/thread_mode 的迁移字段。已登录网页并检查现有任务的 Advanced 设置：Runs in 显示 Same chat for every run，为只读文本，没有选择或迁移入口。网页虽然为门铃显示了单独的消息会话，仍未阻止实际开发执行被事件切换。本轮没有宣称隔离已完成，也没有通过新建重复订阅绕过用户边界。原生订阅仍启用，过滤 include_tests=false 不变。

此前提示词明确要求将静默控制 JSON 作为最终输出，原 Chat 历史确认它被当作正文显示。已移除这一要求，独立原 Chat 静默验收未发布正文。11:08的原生转发运行也未发布新正文（latest_result=null）；该次仍打断开发的问题属于执行上下文隔离问题，不能把静默成功视为隔离完成。
