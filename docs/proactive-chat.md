# 自由主动交流与 Chat 执行修复

复用原 Chat 门铃及其每小时调度，不新建自动化，不改变手机事件过滤或 MCP Events 的生产链路。

后端 `CHAT_DOORBELL_ENABLED=true` 时运行小时定时器，在现有每小时兜底的 41 分计划自由留言。每个北京时间小时用 secrets.randbelow(1000000) 抽签，结果小于 200000 即选中；D1 的 peeper_free_draws 主键保证并发、重启和重复调用不重抽。begin 调用也会补齐延迟执行的当前计划。每日单独生成一条 daily_minimum 资格，不依赖手机事件或普通联系冷却。自由留言资格与普通事件共用原 doorbell_events，source_transport=free，原 Chat 必须实际撰写并发送；普通事件依旧自主判断。

Chat 通过已有 send_phone_command 工具的 chat_doorbell_* action 调用后端，参数放在 text JSON 中。这些操作不转发给手机，后端直接做 D1 清理、领取、发送资格、幂等和状态更新；不再要求 Chat 临时发现 Cloudflare 工具并生成 SQL。Node 对这些操作使用 35 秒超时，普通手机命令保留原超时。

操作：begin 返回最多五条原队列记录与租约；send 接受 event_id、lease_token、message，原子校验租约尚未到期并领取发送资格后只排队一次通知，并返回必须在 Chat 输出的同文消息；silent 只允许普通事件或测试事件；activity 使用小口袋 run_id 建立幂等的即时分享资格；recorded 在小口袋实际记录成功后标记联系记录完成；status 读取最近发送和抽签记录；fault 连续三次故障只告警一次，整轮成功后 complete 才重置，领取成功不能掩盖连续发送故障。后端存储故障另有进程内连续计数，避免存储故障自身使告警计数失效。

消息日志在 peeper_chat_messages 中保留正文、command_id、原因、手机状态及联系记录标记。queued 只表示排队；手机 /api/device/report 的实际回执才标为 delivered 或 failed。不能把队列状态或任务 completed 当作手机已展示、Chat 已发布的证据。Render 临时命令队列仍沿用原机制，发送资格进入 sending 后结果不明不自动重发，以防重复通知。

现有 APK 的提醒固定使用有声高优先级通知频道，没有无声参数。后端如实返回 quiet_supported=false；本次不要求重装 APK，也不声称实现了无声通知。

每日保底落实为后台持久资格和失败后继续待处理，不以提示词授权代替程序判定；实际每天成功联系还依赖任务运行、模型写出正文、手机连接及通知权限。已进入发送但回执不明的消息不盲目重发。实际手机展示、Chat 输出、小口袋联系记录需分别验收。
