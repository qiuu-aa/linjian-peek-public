import { createHash, createHmac, randomBytes, timingSafeEqual } from "node:crypto";
import express from "express";

const scope = "events:subscribe";
const b64 = value => Buffer.from(value).toString("base64url");
const now = () => Math.floor(Date.now() / 1000);
const equal = (a, b) => {
  const aa = createHash("sha256").update(String(a)).digest();
  const bb = createHash("sha256").update(String(b)).digest();
  return timingSafeEqual(aa, bb);
};
const escapeHtml = value => String(value).replace(/[&<>"']/g, char => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[char]);

export function createEventOAuth({ origin, key, verifyPassword, consumeCode }) {
  const resource = origin + "/mcp";
  function sign(purpose, data, seconds) {
    const body = b64(JSON.stringify({ ...data, purpose, exp: now() + seconds }));
    return body + "." + createHmac("sha256", key).update(body).digest("base64url");
  }
  function read(token, purpose) {
    if (typeof token !== "string" || token.length > 16384) throw new Error("Invalid token");
    const parts = token.split(".");
    if (parts.length !== 2 || !equal(parts[1], createHmac("sha256", key).update(parts[0]).digest("base64url"))) throw new Error("Invalid token");
    const data = JSON.parse(Buffer.from(parts[0], "base64url").toString());
    if (data.purpose !== purpose || !Number.isFinite(data.exp) || data.exp <= now()) throw new Error("Expired token");
    return data;
  }
  function validRedirect(value) {
    try {
      const url = new URL(value);
      return url.origin === "https://chatgpt.com" && !url.hash && !url.search
        && /^\/(connector_platform_oauth_redirect|connector\/oauth\/[A-Za-z0-9_-]+)$/.test(url.pathname);
    } catch { return false; }
  }
  function client(clientId, redirect) {
    const data = read(clientId, "client");
    if (!Array.isArray(data.redirect_uris) || (redirect && !data.redirect_uris.includes(redirect))) throw new Error("Invalid client");
    return data;
  }
  function register(data) {
    if (!Array.isArray(data.redirect_uris) || !data.redirect_uris.length || data.redirect_uris.length > 4
      || data.redirect_uris.some(url => typeof url !== "string" || !validRedirect(url))
      || (data.token_endpoint_auth_method && data.token_endpoint_auth_method !== "none")) throw new Error("Invalid client metadata");
    return { client_id: sign("client", { redirect_uris: [...new Set(data.redirect_uris)], nonce: randomBytes(16).toString("hex") }, 365 * 86400),
      client_id_issued_at: now(), redirect_uris: data.redirect_uris, grant_types: ["authorization_code", "refresh_token"],
      response_types: ["code"], token_endpoint_auth_method: "none" };
  }
  function authorization(data) {
    client(data.client_id, data.redirect_uri);
    if (data.response_type !== "code" || data.resource !== resource || data.code_challenge_method !== "S256"
      || !/^[A-Za-z0-9_-]{43}$/.test(data.code_challenge || "") || (data.scope && data.scope !== scope)) throw new Error("Invalid authorization request");
    return { client_id: data.client_id, redirect_uri: data.redirect_uri, resource, code_challenge: data.code_challenge,
      state: String(data.state || ""), scope };
  }
  async function exchange(data) {
    let grant;
    if (data.grant_type === "authorization_code") {
      grant = read(data.code, "code");
      client(data.client_id, data.redirect_uri);
      if (data.client_id !== grant.client_id || data.redirect_uri !== grant.redirect_uri || data.resource !== resource
        || !/^[A-Za-z0-9._~-]{43,128}$/.test(data.code_verifier || "")
        || !equal(createHash("sha256").update(data.code_verifier).digest("base64url"), grant.code_challenge)) throw new Error("Invalid grant");
      if (!await consumeCode(grant.id, grant.exp)) throw new Error("Authorization code already used");
    } else if (data.grant_type === "refresh_token") {
      grant = read(data.refresh_token, "refresh");
      client(data.client_id);
      if (data.client_id !== grant.client_id || data.resource !== resource) throw new Error("Invalid grant");
    } else throw new Error("Unsupported grant");
    return { access_token: sign("access", { client_id: grant.client_id, resource, scope }, 3600),
      token_type: "Bearer", expires_in: 3600, scope,
      refresh_token: sign("refresh", { client_id: grant.client_id, resource, scope }, 30 * 86400) };
  }
  function authorized(token) {
    try { const value = read(token, "access"); return value.resource === resource && value.scope === scope; } catch { return false; }
  }
  function mount(app) {
    const challenge = `Bearer resource_metadata="${origin}/.well-known/oauth-protected-resource", scope="${scope}"`;
    const metadata = { resource, authorization_servers: [origin], scopes_supported: [scope] };
    app.get(["/.well-known/oauth-protected-resource", "/.well-known/oauth-protected-resource/mcp"], (_req, res) => res.json(metadata));
    app.get("/.well-known/oauth-authorization-server", (_req, res) => res.json({ issuer: origin,
      authorization_response_iss_parameter_supported: true,
      authorization_endpoint: origin + "/oauth/authorize", token_endpoint: origin + "/oauth/token",
      registration_endpoint: origin + "/oauth/register", token_endpoint_auth_methods_supported: ["none"],
      response_types_supported: ["code"], grant_types_supported: ["authorization_code", "refresh_token"],
      code_challenge_methods_supported: ["S256"], scopes_supported: [scope] }));
    app.post("/oauth/register", (req, res) => {
      try { res.status(201).json(register(req.body)); } catch { res.status(400).json({ error: "invalid_client_metadata" }); }
    });
    app.get("/oauth/authorize", (req, res) => {
      try {
        const grant = authorization(req.query);
        const nonce = randomBytes(24).toString("hex");
        const form = sign("form", { grant, nonce }, 600);
        res.setHeader("Cache-Control", "no-store");
        // Chromium applies form-action to the 303 callback as well as the POST.
        // All registered redirects are validated ChatGPT callbacks above.
        res.setHeader("Content-Security-Policy", "default-src 'none'; form-action 'self' https://chatgpt.com; frame-ancestors 'none'");
        res.setHeader("Set-Cookie", `peeper_oauth_csrf=${nonce}; Path=/oauth/authorize; HttpOnly; Secure; SameSite=Lax; Max-Age=600`);
        res.type("html").send(`<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>授权掌心窗事件</title><h1>授权掌心窗事件订阅</h1><p>允许 ChatGPT 接收已筛选的手机事件，唤醒原有 Chat 门铃。</p><form method="post" action="/oauth/authorize"><input type="hidden" name="context" value="${form}"><label>掌心窗连接口令 <input type="password" name="password" autocomplete="current-password" required></label><button type="submit">授权事件订阅</button></form></html>`);
      } catch { res.status(400).type("text").send("无效的授权请求"); }
    });
    app.post("/oauth/authorize", express.urlencoded({ extended: false, limit: "20kb" }), (req, res) => {
      try {
        const context = read(req.body.context, "form");
        const cookie = /(?:^|;\s*)peeper_oauth_csrf=([^;]+)/.exec(req.headers.cookie || "")?.[1] || "";
        if (!equal(cookie, context.nonce) || !verifyPassword(req.body.password)) throw new Error("Invalid authorization");
        const code = sign("code", { ...context.grant, id: randomBytes(32).toString("hex") }, 120);
        const redirect = new URL(context.grant.redirect_uri);
        redirect.searchParams.set("code", code); redirect.searchParams.set("iss", origin);
        if (context.grant.state) redirect.searchParams.set("state", context.grant.state);
        res.setHeader("Cache-Control", "no-store");
        res.setHeader("Referrer-Policy", "no-referrer");
        res.setHeader("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'");
        // A same-origin success document also works for already-open forms with
        // the old form-action policy. Provide a visible link if navigation pauses.
        const callback = escapeHtml(redirect.href);
        res.type("html").send(`<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta http-equiv="refresh" content="0;url=${callback}"><title>授权完成</title><h1>授权完成</h1><p>正在返回 ChatGPT。</p><p><a href="${callback}">返回 ChatGPT</a></p></html>`);
      } catch { res.status(400).type("text").send("授权未完成，请核对连接口令并重新连接。"); }
    });
    app.post("/oauth/token", express.urlencoded({ extended: false, limit: "20kb" }), async (req, res) => {
      res.setHeader("Cache-Control", "no-store");
      try { res.json(await exchange(req.body)); } catch { res.status(400).json({ error: "invalid_grant" }); }
    });
    return challenge;
  }
  return { mount, register, authorization, exchange, authorized, sign, read };
}
