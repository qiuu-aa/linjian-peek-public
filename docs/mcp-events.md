# 掌心窗原生 MCP Events（真实静默闭环已通过）

实现依据：[OpenAI MCP Events](https://developers.openai.com/plugins/build/mcp-events)，核对日期 2026-12-03。

## 实际状态

2026-12-03 已通过现有 Render 后端、掌心窗 Events OAuth 插件、ChatGPT 正式订阅、后台 Work 和原 Chat 门铃的真实静默闭环。正式配置为 `MCP_EVENTS_TEST_ONLY=false`、订阅 `include_tests=false`；后端 Slack 转发关闭，旧 Work「手机状态门铃」停用，保留原 Chat 及原有每小时兜底。原有 48 项 Python 测试和当前 5 项 Node 测试通过。

实际链路：掌心窗后端 → 原 D1 队列与 outbox → 签名 MCP Events → 云端 Work → 一次 run_now → 原 Chat 门铃。最终是否联系、时间和内容仍由原 Chat 决定。没有新增轮询任务，没有修改先生的小口袋或陪伴判断。

| 真实验收（北京时间） | 结果 |
| --- | --- |
| 02:51:07，通过原插件写入测试事件 | event_id=`67371f58-3f38-4522-9ff2-d16715f68fe4`，明确绕过 Slack |
| 原生回调 | HTTP 200，投递成功，attempts=1 |
| 后台 Work | 02:51:13 开始，02:51:46 完成，仅调用一次 run_now，返回异步运行已接受 |
| 原 Chat 任务 | 02:52:04 开始，02:52:21 完成，有独立 Chat 运行记录 |
| 原队列 | status=silent，outcome=`native MCP test; silent`，notification_attempted_at=NULL |
| 重复上传相同 correlation_id | 返回相同 event_id；1 条队列记录、1 条 outbox、总投递次数仍为 1 |
| 持久化和订阅更新 | 服务部署重启后 D1 历史与订阅保留；切换为 include_tests=false 后仅 1 条有效订阅 |

验收事件通过真实后端和插件注入，未借助 Slack；手机端自然产生的下一条正式候选和首次自动续订尚待持续运行观察。未发送验收手机通知。
Work 只需唤醒已有任务，不解析 Slack、不写入队列、不计算有效期。Dot 也符合协议，但本实现没有发现需要换用 Dot 的优势，继续优先 Work。

## 后端和 MCP 配置

Render 的 Python server 需要以下环境变量。令牌只填在部署平台的秘密配置中，不发聊天、不提交 Git。

| 变量 | 值 / 用途 |
| --- | --- |
| `MCP_EVENTS_ENABLED` | `true`，默认未开启 |
| `MCP_EVENTS_TEST_ONLY` | 初次保持 `true`，只让测试事件进入新链路；验收后改为 `false` |
| `MCP_EVENTS_D1_GATEWAY_URL` | 仅绑定现有门铃 D1 的存储 Worker 的 `/query` 地址 |
| `MCP_EVENTS_D1_GATEWAY_TOKEN` | 独立随机存储令牌，只存部署平台秘密配置 |
| `MCP_EVENTS_CALLBACK_HOSTS` | 可选，接收真实订阅后可限定为回调的精确主机名，逗号分隔 |
| `SLACK_EVENTS_ENABLED` | 初次保持 `true`；成功切换后才改为 `false`。原 Slack 凭据保留以便恢复 |

Node MCP 服务新增 `MCP_EVENTS_ENABLED=true`、`MCP_EVENTS_PUBLIC_ORIGIN`（原 MCP 公网 origin）和独立的 `MCP_EVENTS_SUBSCRIPTION_TOKEN`（OAuth 签名密钥）。继续复用原 `LINJIAN_URL`、`LINJIAN_TOKEN` 和 `/mcp` 地址。

刷新可匿名读取公开事件目录，创建/取消订阅仍需 OAuth。新增 connect_phone_events 工具声明 events:subscribe scope，并在未连接时返回标准 mcp/www_authenticate 元数据，由 ChatGPT 显示授权入口。插件的正式连接使用 OAuth 2.1：发现文档、DCR、授权码 + S256 PKCE、短期访问令牌与刷新均已实现；授权页用现有掌心窗连接口令确认。授权码在 D1 原子消费，重启后仍不可复用；scope 限于 events:subscribe，不改变原工具的认证。刷新工具已成功暴露 connect_phone_events 和 ChatGPT 原生 subscribe_to_events 工具。刷新仅更新目录，不改变 App 已登记的认证配置；原连接若显示“支持的授权方式：无”，需在 MCP 管理中改为 OAuth，不能编辑时另建同一 URL 的 OAuth 连接，保留原连接和旧任务。仅更新插件 ZIP 也不能修改已有 App 的远程连接配置。独立静态事件令牌仅供部署自检使用，不以此代替正式 OAuth 接入。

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
- 有效期为发生后十五分钟与 `expires_at_ms` 中更早者；过期不入队。新旧生产者通过 `UNIQUE(event_id)` 合并，不覆盖旧状态。回调重试采用持久租约与指数退避，最多八次；410/413 不重试，410 停止该订阅。
- 等待下一条事件、到期或已知重试时刻使用后端线程事件等待，没有新增 ChatGPT 高频轮询任务。

现有 Slack 转发的 45 秒防抖及 120 秒最小间隔仍只作用于 Slack；原生路径消费手机端已经筛选和聚合后的候选，直接入队以减少延迟。

## 原 Chat 的最小传输适配

在上线前用 `mcp-events-chat-transport.json` 中三个精确替换修改原 Chat 任务提示词。除此之外应逐字保留现有内容和每小时调度，尤其不改主动联系判断、晨间规则、静默条件、通知动作和小口袋记录。

完整事件先从队列行的 `payload_json` 读取，核对原事件 ID；没有该字段的历史行继续读 Slack。发送资格继续使用原 `channel_id + message_ts + lease_token` 和 `notification_attempted_at`。字段名称不要求立即重命名，避免扩大迁移范围。

Work 事件任务指令：

> 持续订阅掌心窗 peeper.event.queued，设备为现有默认设备。收到事件后，仅调用一次 Automations.run_now 唤醒原有「Chat Slack 门铃」任务（保留其现有任务 ID）。不要重新入队、解析 Slack、计算有效期、发送通知、生成陪伴消息或调用小口袋。事件由后端保存、去重和校验。正常执行静默；实际唤醒失败简短告警，不循环调用。保留原 Chat 每小时兜底。测试订阅包含测试事件；正式订阅关闭 include_tests。

订阅必须由 ChatGPT 正式创建，取得真实 callback URL 和 signing secret。不得自行编造回调或把只支持 Slack/GitHub 等内置类型的 Automations.create 冒充自定义 MCP Events 订阅。

## 线上验收顺序

1. 先保持 `MCP_EVENTS_TEST_ONLY=true`、`SLACK_EVENTS_ENABLED=true` 部署两个服务，确认原有工具与 Slack 工作正常。
2. 原插件重新扫描并完成 OAuth 授权，确认事件出现在工具旁；由 Work 建立正式订阅，`arguments={"device_id":"android-phone","include_tests":true}`。
3. 使用现有 `add_activity_event` 产生一条 `source=phone`、`type=user_message`、`action=mcp_events_test`、`metadata_json={"is_test":true}` 的事件。ID 由服务端生成。这类验收事件在原生启用时明确跳过 Slack 转发。
4. 查 D1：先出现唯一队列行（`is_test=1`、`source_transport=mcp`）和 outbox，再得到真实回调 2xx。2xx 仅证明接收，需要继续确认 Work 实际运行和原 Chat 的 run_now 结果。
5. 原 Chat 按既有规则把测试事件标为 silent；不得发送掌心窗通知或主动联系。再次投递同一事件 ID，确认无第二行、不再次消费。签名、续期、取消、服务重启、过滤与过期在真实环境复测。
6. 成功后应用上述三个传输替换，将正式订阅 `include_tests=false`，再设 server 的 `MCP_EVENTS_TEST_ONLY=false`；观察真实候选的队列消费。
7. 确认真实事件闭环后才设 `SLACK_EVENTS_ENABLED=false`、暂停旧 Work「手机状态门铃」。保留原 Chat 门铃及其每小时兜底。不要删除旧队列历史和幂等记录。

Render 管理连接和 My Workspace 已获用户确认。首次订阅曾因 5 个启用任务上限失败，平台随后撤销对应订阅；腾出名额后通过正式工具建立订阅，再更新同一个任务为正式过滤条件，没有重复新建任务。早先交互式 run_now 返回 inline_run，不算独立 Chat 验收；本次实际 webhook 后台运行返回异步接受，并有原 Chat 任务的独立完成记录，二者已区分。

## 已切换与回滚

- 原 Chat 任务 ID 和每小时调度保留，仅应用三个精确的传输替换；静默、晨间、发送资格、通知和小口袋规则保留。
- 原生 Work 只做一次 run_now；后端处理入队、去重、有效期、过滤、持久重试。
- 后端 `SLACK_EVENTS_ENABLED=false`，旧 Work「手机状态门铃」暂停。Slack 凭据、原插件、旧队列历史和幂等记录保留，不删除。
- 回滚时先恢复后端 Slack 转发与旧 Work，再关闭原生 Work；需要时恢复本文件所述 Chat 传输替换前文本。保持原 Chat 每小时兜底。

## 本地验证

```sh
python -m unittest discover -s server/tests -v
python -m unittest discover -s server -p 'test_linjian_server.py' -v
cd mcp
npm install
node --test events.test.js event-oauth.test.js
```

覆盖原有 Slack 行为、筛选、D1 兼容的 SQLite 事务、重复入队、发送资格并发争抢、订阅规范化、签名/挑战失败、轮换、重试、重启恢复、过滤、到期、取消、SSRF 防护，以及真实 Node Streamable HTTP 的事件发现、认证和旧工具保留。网络回调接收器和 D1 存储在本地测试中为受控替身；不将这些结果当作真实 ChatGPT 端到端通过。

## 授权页跳转修复（2026-12-03）

旧授权页的 form-action 仅允许本站，Chromium 会阻止 POST 后跳转至 ChatGPT。现已显式允许已验证的 ChatGPT 回调；POST 成功后返回本站“授权完成”页面，再自动返回 ChatGPT，并提供明确链接，兼容已打开的旧表单。保留连接口令身份核验、CSRF、PKCE 和资源限定；不会开放匿名订阅。新增 HTTP 测试覆盖正确口令完整授权、错误口令及跨会话拒绝、成功页面与回调参数。该 HTTP 自检不替代用户浏览器或真实后台事件闭环。
