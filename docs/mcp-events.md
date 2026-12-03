# 掌心窗原生 MCP Events

实现依据：[OpenAI MCP Events](https://developers.openai.com/plugins/build/mcp-events)，核对日期 2026-12-03。

## 实际状态

掌心窗后端把合格手机事件写入现有 D1 队列和 outbox，发送签名 MCP Events 回调。Work 对每条事件只请求唤醒原 Chat 一次。Chat 负责判断实时联系、撰写正文、调用后端排队通知并同文输出。原 Chat 每小时 41 分的兜底继续运行。

正式订阅使用 `include_tests=false`。旧「手机状态门铃」已暂停，Render 后端已移除 Slack 转发。D1 历史队列、去重记录和保留的协议名 `peeper.event.queued` 仍供原生链路使用。迁移验收记录见 [自由主动交流与 Chat 执行](proactive-chat.md)。

## 后端和 MCP 配置

Render 的 Python server 需要以下环境变量。令牌只填在部署平台的秘密配置中，不发聊天、不提交 Git。

| 变量 | 值 / 用途 |
| --- | --- |
| `MCP_EVENTS_ENABLED` | `true`，默认未开启 |
| `MCP_EVENTS_D1_GATEWAY_URL` | 仅绑定现有门铃 D1 的存储 Worker 的 `/query` 地址 |
| `MCP_EVENTS_D1_GATEWAY_TOKEN` | 独立随机存储令牌，只存部署平台秘密配置 |
| `MCP_EVENTS_CALLBACK_HOSTS` | 可选，接收真实订阅后可限定为回调的精确主机名，逗号分隔 |

Node MCP 服务新增 `MCP_EVENTS_ENABLED=true`、`MCP_EVENTS_PUBLIC_ORIGIN`（原 MCP 公网 origin）和独立的 `MCP_EVENTS_SUBSCRIPTION_TOKEN`（OAuth 签名密钥）。继续复用原 `LINJIAN_URL`、`LINJIAN_TOKEN` 和 `/mcp` 地址。

公开事件目录可匿名读取。订阅需通过现有「掌心窗Events」的 OAuth 2.1 连接，包含发现、动态客户端注册、S256 PKCE 授权码、短期访问令牌和刷新。授权页核验现有掌心窗口令，D1 保证授权码仅能消费一次。`connect_phone_events` 声明 `events:subscribe`，原有手机工具沿用自己的认证。

生产使用 D1 保存订阅、签名密钥、事件与重试状态，避免 Render 免费实例部署后丢失。也支持显式 `MCP_EVENTS_SQLITE_PATH=/持久卷/events.sqlite`，供本地或已有持久卷使用；不会默认选择 Render 临时目录。无需新增付费磁盘。存储 Worker 使用 D1 binding，仅允许生成清单中的参数化 SQL；Render 不接触 Cloudflare 账户 API Token。直接 D1 REST 模式仍作为可选自部署配置保留。

首次开启会新增两张 `peeper_event_*` 表和一张 OAuth 授权码防重放表，给原队列增加 `source_transport`、`device_id`、`payload_json` 三列和 `event_id` 唯一索引。原有队列状态、租约、发送资格和历史都保留。迁移前应检查 `event_id` 是否已有重复；如有，先人工核对，迁移不会擅自删除旧行。本次线上只读检查结果为 0 个重复 ID。

## 协议实现

- Streamable HTTP `initialize.capabilities.events={}`，同一 `/mcp` 处理 `events/list`、`events/subscribe`、`events/unsubscribe`。旧 SSE 和小金库专用端点不新增事件能力。
- 事件名 `peeper.event.queued`；按设备、事件类型及是否包含测试过滤。设备限定为本部署已有的默认设备。
- 身份由后端现有令牌派生。订阅 ID 由身份、回调、事件名与规范化参数派生；重复订阅更新原行。
- 接收 `whsec_` 密钥，校验 base64 解码长度 24–64 字节。验证成功后才存储和激活。签名遵循 Standard Webhooks，重试保持事件 ID 和原始 body 字节，刷新签名时间。密钥轮换有五分钟双签名窗口。
- 回调只允许 HTTPS/443；验证和正式投递每次重新解析 DNS、拒绝非公网地址、连接固定的已验证地址并保留 TLS 主机校验。不跟随重定向。
- 默认授予一天有效期，最长七天，最短一分钟；对无过期请求也授予有限期限，由 ChatGPT 续订。无历史 replay，`cursor=null`；离线时事件仍在原门铃队列，沿用原任务每小时兜底。
- 后端复用现有 `admit_event` 和手机候选筛选，不发送工具调用产生的 companion 事件。回调中只有事件和队列标识；完整允许字段放 D1，屏幕正文、通知正文及输入内容不随事件发送。
- 有效期为发生后十五分钟与 `expires_at_ms` 中更早者；过期不入队。`UNIQUE(event_id)` 保护历史状态并去重。回调重试采用持久租约与指数退避，最多八次；410/413 不重试，410 停止该订阅。
- 等待下一条事件、到期或已知重试时刻使用后端线程事件等待，没有新增 ChatGPT 高频轮询任务。

## 执行与验证

Chat 使用「掌心窗Events」的 `send_phone_command` 调用 `chat_doorbell_*`。手机候选详情来自 `payload_json`，发送资格、租约和去重在后端校验。程序选中的自由留言与手机候选共用队列。无资格或测试事件静默结算，正常静默用平台无更新结束。

部署验证可先检查 MCP 连接状态、事件发现、持续订阅和原 Chat 每小时调度，再观察自然候选的入队、回调、Chat 消费状态和手机回执。测试事件的过滤与静默在本地 HTTP 流程覆盖。

## 本地验证

```sh
python -m unittest discover -s server/tests -v
cd mcp
npm install
node --test events.test.js event-oauth.test.js
```

覆盖候选筛选、D1 兼容的 SQLite 事务、重复入队、发送资格并发争抢、订阅规范化、签名/挑战失败、轮换、重试、重启恢复、过滤、到期、取消、SSRF 防护，以及真实 Node Streamable HTTP 的事件发现、认证和旧工具保留。网络回调接收器和 D1 存储在本地测试中为受控替身；不将这些结果当作真实 ChatGPT 端到端通过。

## 授权页跳转修复（2026-12-03）

旧授权页的 form-action 仅允许本站，Chromium 会阻止 POST 后跳转至 ChatGPT。现已显式允许已验证的 ChatGPT 回调；POST 成功后返回本站“授权完成”页面，再自动返回 ChatGPT，并提供明确链接，兼容已打开的旧表单。保留连接口令身份核验、CSRF、PKCE 和资源限定；不会开放匿名订阅。新增 HTTP 测试覆盖正确口令完整授权、错误口令及跨会话拒绝、成功页面与回调参数。该 HTTP 自检不替代用户浏览器或真实后台事件闭环。
