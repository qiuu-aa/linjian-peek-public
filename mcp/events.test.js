import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { eventAuthorized } from "./events.js";

const token = "test-only-token-never-a-live-credential";
const delay = ms => new Promise(resolve => setTimeout(resolve, ms));

test("event authentication uses the existing server token", () => {
  assert.equal(eventAuthorized({ authorization: `Bearer ${token}` }, token), true);
  assert.equal(eventAuthorized({ "x-auth-token": token }, token), true);
  assert.equal(eventAuthorized({}, token), false);
  assert.equal(eventAuthorized({ authorization: "Bearer wrong" }, token), false);
  assert.equal(eventAuthorized({}, ""), false);
});

test("real Streamable HTTP exposes events, preserves tools, and enforces authentication", async t => {
  const requests = [];
  const backend = http.createServer(async (req, res) => {
    let body = "";
    for await (const part of req) body += part;
    assert.equal(req.headers["x-auth-token"], token);
    const rpc = JSON.parse(body);
    requests.push(rpc);
    res.setHeader("Content-Type", "application/json");
    res.end(JSON.stringify({ jsonrpc: "2.0", id: rpc.id,
      ...(rpc.method === "events/subscribe"
        ? { error: { code: -32015, message: "Callback verification failed", data: { reason: "challenge_failed" } } }
        : { result: { events: [{ name: "peeper.event.queued", delivery: ["webhook"] }] } }) }));
  });
  backend.listen(0, "127.0.0.1");
  await once(backend, "listening");
  t.after(() => backend.close());
  // Reserve a test port without hard-coding any production endpoint.
  const probe = http.createServer();
  probe.listen(0, "127.0.0.1");
  await once(probe, "listening");
  const port = probe.address().port;
  await new Promise(resolve => probe.close(resolve));
  const child = spawn(process.execPath, ["server.js"], { cwd: import.meta.dirname, env: {
    ...process.env, PORT: String(port), MCP_EVENTS_ENABLED: "true", LINJIAN_TOKEN: token,
    MCP_EVENTS_PUBLIC_ORIGIN: "https://palm-window-test.example",
    LINJIAN_URL: `http://127.0.0.1:${backend.address().port}`,
  }, stdio: "ignore" });
  t.after(async () => { child.kill(); await once(child, "exit"); });
  const url = `http://127.0.0.1:${port}`;
  let ready = false;
  for (let attempt = 0; attempt < 100; attempt++) {
    try { ready = (await fetch(url + "/health")).ok; } catch {}
    if (ready) break;
    await delay(50);
  }
  assert.equal(ready, true);
  async function rpc(method, params = {}, authenticated = true) {
    const response = await fetch(url + "/mcp", { method: "POST", headers: {
      "Content-Type": "application/json", Accept: "application/json, text/event-stream",
      ...(authenticated ? { Authorization: `Bearer ${token}` } : {}),
    }, body: JSON.stringify({ jsonrpc: "2.0", id: 10, method, params }) });
    const body = await response.text();
    return body.startsWith("{") ? JSON.parse(body) : JSON.parse(body.split("\n").find(line => line.startsWith("data: ")).slice(6));
  }
  const initialized = await rpc("initialize", { protocolVersion: "2025-03-26", capabilities: {}, clientInfo: { name: "native-events-test", version: "1" } });
  assert.deepEqual(initialized.result.capabilities.events, {});
  assert.ok(initialized.result.capabilities.tools);
  const listed = await rpc("events/list");
  assert.equal(listed.result.events[0].name, "peeper.event.queued");
  const publicCatalog = await rpc("events/list", {}, false);
  assert.equal(publicCatalog.result.events[0].name, "peeper.event.queued");
  const unauthorized = await rpc("events/subscribe", {}, false);
  assert.equal(unauthorized.error.code, -32001);
  const needsLink = await rpc("tools/call", { name: "connect_phone_events", arguments: {} }, false);
  assert.equal(needsLink.result.isError, true);
  assert.ok(needsLink.result._meta["mcp/www_authenticate"][0].includes("oauth-protected-resource"));
  assert.ok(needsLink.result._meta["mcp/www_authenticate"][0].includes('error="insufficient_scope"'));
  assert.ok(needsLink.result._meta["mcp/www_authenticate"][0].includes('error_description='));
  const linked = await rpc("tools/call", { name: "connect_phone_events", arguments: {} });
  assert.equal(JSON.parse(linked.result.content[0].text).authorized, true);
  const rejected = await rpc("events/subscribe", { name: "peeper.event.queued" });
  assert.equal(rejected.error.code, -32015);
  assert.equal(rejected.error.data.reason, "challenge_failed");
  const tools = await rpc("tools/list");
  assert.ok(tools.result.tools.some(tool => tool.name === "get_activity_events"));
  assert.ok(tools.result.tools.some(tool => tool.name === "send_notification"));
  const connectTool = tools.result.tools.find(tool => tool.name === "connect_phone_events");
  assert.deepEqual(connectTool._meta.securitySchemes, [{ type: "oauth2", scopes: ["events:subscribe"] }]);
  assert.equal(requests.length, 3);
});
