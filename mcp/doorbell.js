import { z } from "zod";

const lease_token = z.string().regex(/^[0-9a-f]{32}$/).describe("本轮 begin 返回的原始租约，不能换轮或猜测。");
const event_id = z.string().trim().min(1).max(512).describe("从本轮 events 读取的 event_id。");
const operations = [
  ["begin", "领取门铃轮次", "领取待处理事件和租约，可能产生小时候选。round_completed=true 表示空轮已自动结清，否则须逐条处理后用原租约完成轮次。不会发送通知。", {}],
  ["receipt", "核验门铃结算", "只读查询。传原 lease_token 精确核验一轮，未传则列出最近十轮。时间为 Unix 秒。只有该轮 business_success=true 表示完成，空轮自动结清时 completion_attempts 为零。无记录不能推断成功或失败。", {lease_token: lease_token.optional()}],
  ["silent", "静默结算门铃事件", "仅将租约内的一条事件结为静默。测试事件必须静默。", {
    event_id, lease_token, reason: z.string().trim().min(1).max(250).describe("简短静默原因，不含私人正文。"),
  }],
  ["complete", "完成门铃轮次", "核对本轮全部事件并结算，已自动结清的空轮无需重复调用。只更新服务端记录，不发送通知。仅 business_success=true 表示成功。", { lease_token }],
  ["send", "排队一条门铃通知", "向已绑定手机排队一条真实通知。仅限已领取的非测试事件，受后端冷却和去重限制。只有 notification_queued=true 表示新排队，不代表已读。", {
    event_id, lease_token,
    message: z.string().trim().min(1).max(4000).describe("手机上实际显示的通知正文。"),
    reason_type: z.enum(["free_chat","morning","timely","other"]).describe("普通聊天和分享 free_chat，早安 morning，时效事件 timely，催睡 other。"),
  }],
  ["recorded", "确认门铃联系已记账", "仅在小口袋 record_proactive_contact 成功后标记对应事件已记账。不会重发或替代记账。", { event_id }],
  ["fault", "登记门铃轮次故障", "本轮失败时登记一次。已有租约必须传入，只有领取失败才可省略。仅 alert_user=true 时需要告警。", { lease_token: lease_token.optional() }],
  ["activity", "申请活动分享资格", "仅在确实想分享时，以已领取的正式放风 run_id 申请一次分享租约。不会领取放风或直接发送。", {
    run_id: z.string().trim().min(1).max(120).describe("来自小口袋的正式活动 ID。"),
  }],
];

export function installDoorbell(server, { authorized, challenge, call }) {
  for (const [operation, title, description, inputSchema] of operations) {
    const name = 'chat_doorbell_' + operation;
    server.registerTool(name, {
      title, description: description + " 需连接掌心窗 Events，使用现有授权。",
      inputSchema,
      annotations: {
        readOnlyHint: operation === "receipt", destructiveHint: operation === "send",
        openWorldHint: operation === "send",
        idempotentHint: !["begin", "fault", "activity"].includes(operation),
      },
      _meta: { securitySchemes: [{ type: "oauth2", scopes: ["events:subscribe"] }] },
    }, async args => {
      if (!authorized) return {
        isError: true, content: [{type:"text", text:"请先授权掌心窗 Events。"}],
        ...(challenge ? { _meta: { "mcp/www_authenticate": [challenge] } } : {}),
      };
      return call(name, args);
    });
  }
}
