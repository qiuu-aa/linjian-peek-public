import test from "node:test";
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { createEventOAuth } from "./event-oauth.js";
import express from "express";
import { once } from "node:events";

function fixture() {
  const used = new Set();
  return createEventOAuth({ origin: "https://palm.example", key: "test-only-random-key-32-bytes-long",
    verifyPassword: value => value === "test-only-password",
    consumeCode: async id => { if (used.has(id)) return false; used.add(id); return true; } });
}

test("OAuth enforces PKCE, exact resource, one-time codes, and refresh scope", async () => {
  const oauth = fixture();
  const redirect = "https://chatgpt.com/connector_platform_oauth_redirect";
  const registered = oauth.register({ redirect_uris: [redirect], token_endpoint_auth_method: "none" });
  const verifier = "a".repeat(64);
  const grant = oauth.authorization({ client_id: registered.client_id, redirect_uri: redirect, response_type: "code",
    resource: "https://palm.example/mcp", code_challenge_method: "S256",
    code_challenge: createHash("sha256").update(verifier).digest("base64url"), state: "original-state" });
  const code = oauth.sign("code", { ...grant, id: "one-time-code" }, 120);
  const request = { grant_type: "authorization_code", client_id: registered.client_id, redirect_uri: redirect,
    resource: "https://palm.example/mcp", code_verifier: verifier, code };
  await assert.rejects(oauth.exchange({ ...request, code_verifier: "b".repeat(64) }));
  await assert.rejects(oauth.exchange({ ...request, resource: "https://other.example/mcp" }));
  const tokens = await oauth.exchange(request);
  assert.equal(oauth.authorized(tokens.access_token), true);
  assert.equal(oauth.authorized(tokens.refresh_token), false);
  assert.equal(oauth.authorized(tokens.access_token + "changed"), false);
  await assert.rejects(oauth.exchange(request));
  const refreshed = await oauth.exchange({ grant_type: "refresh_token", client_id: registered.client_id,
    resource: "https://palm.example/mcp", refresh_token: tokens.refresh_token });
  assert.equal(refreshed.scope, "events:subscribe");
  assert.equal(oauth.authorized(refreshed.access_token), true);
});

test("OAuth rejects open redirects, unsigned clients, expired grants, and non-PKCE requests", () => {
  const oauth = fixture();
  for (const redirect of ["https://evil.example/callback", "http://chatgpt.com/connector_platform_oauth_redirect",
    "https://chatgpt.com.evil.example/connector_platform_oauth_redirect", "https://chatgpt.com/unrelated",
    "https://chatgpt.com/connector_platform_oauth_redirect?other=1"]) {
    assert.throws(() => oauth.register({ redirect_uris: [redirect] }));
  }
  assert.throws(() => oauth.authorization({ client_id: "unregistered", redirect_uri: "https://chatgpt.com/connector_platform_oauth_redirect" }));
  assert.throws(() => oauth.read(oauth.sign("code", {}, -1), "code"));
  const client = oauth.register({ redirect_uris: ["https://chatgpt.com/connector/oauth/known-callback"] });
  assert.throws(() => oauth.authorization({ client_id: client.client_id, redirect_uri: "https://chatgpt.com/connector/oauth/known-callback",
    response_type: "code", resource: "https://palm.example/mcp", code_challenge_method: "plain", code_challenge: "a".repeat(43) }));
});

test("OAuth browser form authorizes only valid same-session credentials and permits the ChatGPT callback", async t => {
  const oauth = fixture();
  const app = express();
  app.use(express.json());
  oauth.mount(app);
  const server = app.listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(() => server.close());
  const url = `http://127.0.0.1:${server.address().port}`;
  const redirect = "https://chatgpt.com/connector_platform_oauth_redirect";
  const client = oauth.register({ redirect_uris: [redirect] });
  const verifier = "a".repeat(64);
  const query = new URLSearchParams({ client_id: client.client_id, redirect_uri: redirect, response_type: "code",
    resource: "https://palm.example/mcp", code_challenge_method: "S256",
    code_challenge: createHash("sha256").update(verifier).digest("base64url"), state: "browser-state" });
  const page = await fetch(`${url}/oauth/authorize?${query}`);
  assert.equal(page.status, 200);
  assert.match(page.headers.get("Content-Security-Policy"), /form-action 'self' https:\/\/chatgpt\.com;/);
  const cookie = page.headers.get("Set-Cookie").split(";")[0];
  const html = await page.text();
  const context = /name="context" value="([^"]+)"/.exec(html)[1];
  async function submit(password, session = cookie) {
    return fetch(url + "/oauth/authorize", { method: "POST", redirect: "manual",
      headers: { Cookie: session }, body: new URLSearchParams({ context, password }) });
  }
  for (const rejected of [await submit("wrong"), await submit("test-only-password", "")]) {
    assert.equal(rejected.status, 400);
    assert.equal(rejected.headers.get("Location"), null);
  }
  const accepted = await submit("test-only-password");
  assert.equal(accepted.status, 200);
  assert.equal(accepted.headers.get("Referrer-Policy"), "no-referrer");
  const successHtml = await accepted.text();
  assert.match(successHtml, /http-equiv="refresh"/);
  const callback = new URL(/<a href="([^"]+)"/.exec(successHtml)[1].replaceAll("&amp;", "&"));
  assert.equal(callback.origin, "https://chatgpt.com");
  assert.equal(callback.searchParams.get("state"), "browser-state");
  const tokens = await oauth.exchange({ grant_type: "authorization_code", client_id: client.client_id,
    redirect_uri: redirect, resource: "https://palm.example/mcp", code_verifier: verifier, code: callback.searchParams.get("code") });
  assert.equal(oauth.authorized(tokens.access_token), true);
});
