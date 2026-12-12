> 当前四页一级入口与验收边界见 [生活 App 第二阶段](life-app-stage2.md)。

# 自主活动机会的原生事件接入

沿用现有 Palm D1、Events outbox 和 ChatGPT 原生订阅。Pocket Worker 的受信D1绑定向 autonomy_wake_requests 写最小预约ID/revision/设备/时间；不含书籍正文、理由或聊天。server迁移002与Pocket native-migrations/0001相同，必须先备份既有D1再应用。

已有 outbox 线程读取请求、按原订阅过滤签名投递 peeper.event.queued，event_type=autonomous_activity。既有 /health 只通知线程检查，支持免费Render被到期Worker检查唤起，不接受活动参数，不新增公开写接口或常驻服务。队列/outbox去重沿用原机制，重启可恢复。

Doorbell.begin 对 autonomy 不领取普通租约，单独返回 activity_opportunities。Doorbell.send 的更新及消息插入均拒绝 autonomy；预约事件不能创造通知资格。20%抽签、每日保底、真实手机事件、冷却、消息排队与通知权限不变。新任务提示词只作为单独交付，不在此仓库创建/更新任何ChatGPT自动化。

Pocket领取预约使用自身一次性CAS/租约，并结算原生队列，不通过通知send路径。过期/取消/重复回调都不授权重复活动。回调HTTP200不等于ChatGPT实际执行；真实端到端需官端刷新新增工具并人工应用交付提示词后核验。

LifeActivity复用已有小口袋接口，增加文字书架、真实进度、笔记/已读范围、预约阶段与联系意愿。书籍在读状态与已领取预约均明确不等于正在运行。旧Worker没有新字段时保持原阅读器兼容。

隔离测试使用生产Store/Events/Doorbell及持久SQLite，验证签名outbox入队、重启去重、测试订阅过滤、取消与过期、通知隔离。没有向真实手机发测试通知，也没有将隔离回调接收器称为ChatGPT唤醒。对应Pocket交付 docs/phase3-acceptance.md 包含真实Gutenberg正文读书/重启续读记录与手机浏览器视口截图；实体手机APK显示仍需安装验收。
