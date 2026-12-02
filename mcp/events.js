import { timingSafeEqual } from "node:crypto";
import { z } from "zod";
import { McpError } from "@modelcontextprotocol/sdk/types.js";

export function eventAuthorized(headers, token) {
  const bearer = String(headers.authorization || "").replace(/^Bearer\s+/i, "");
  const supplied = Buffer.from(bearer || String(headers["x-auth-token"] || ""));
  const expected = Buffer.from(token || "");
  return expected.length > 0 && supplied.length === expected.length && timingSafeEqual(supplied, expected);
}

export function installEvents(server, { enabled, authorized, fetchBackend }) {
  if (!enabled) return;
  // The SDK permits custom capabilities and methods; tools keep their existing transport.
  server.server.registerCapabilities({ events: {} });
  for (const method of ["events/list", "events/subscribe", "events/unsubscribe"]) {
    server.server.setRequestHandler(z.object({ method: z.literal(method), params: z.unknown().optional() }), async (request) => {
      if (!authorized) throw new McpError(-32001, "Event subscriptions require the configured palm-window token");
      const response = await fetchBackend("/api/mcp-events/rpc", {
        method: "POST", timeout_ms: 35000,
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ jsonrpc: "2.0", id: 1, method, params: request.params || {} }),
      });
      const rpc = await response.json();
      if (rpc.error) throw new McpError(rpc.error.code, rpc.error.message, rpc.error.data);
      if (!rpc.result || typeof rpc.result !== "object") throw new McpError(-32603, "Invalid event backend response");
      return rpc.result;
    });
  }
}
