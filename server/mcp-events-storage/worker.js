// Generated query allowlist is deliberately narrower than a general D1 SQL API.
import allowedQueries from "./queries.json";

const ALLOWED = new Set(allowedQueries);
const MAX_BYTES = 2 * 1024 * 1024;
const encoder = new TextEncoder();

async function authorized(provided, expected) {
  if (!expected) return false;
  const key = await crypto.subtle.importKey("raw", encoder.encode(expected), { name: "HMAC", hash: "SHA-256" }, false, ["sign", "verify"]);
  const signature = await crypto.subtle.sign("HMAC", key, encoder.encode(provided));
  return crypto.subtle.verify("HMAC", key, signature, encoder.encode(expected));
}

export default {
  async fetch(request, env) {
    if (request.method !== "POST" || new URL(request.url).pathname !== "/query") return new Response("Not found", { status: 404 });
    if (!await authorized((request.headers.get("Authorization") || "").replace(/^Bearer\s+/i, ""), env.STORAGE_TOKEN)) {
      return new Response("Unauthorized", { status: 401 });
    }
    const reader = request.body?.getReader();
    if (!reader) return new Response("Empty body", { status: 400 });
    const chunks = [];
    let total = 0;
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > MAX_BYTES) { await reader.cancel(); return new Response("Too large", { status: 413 }); }
      chunks.push(value);
    }
    const bytes = new Uint8Array(total);
    let position = 0;
    for (const chunk of chunks) { bytes.set(chunk, position); position += chunk.length; }
    let body;
    try { body = JSON.parse(new TextDecoder().decode(bytes)); } catch { return new Response("Invalid JSON", { status: 400 }); }
    if (!Array.isArray(body.batch) || !body.batch.length || body.batch.length > 64) return new Response("Invalid batch", { status: 400 });
    for (const statement of body.batch) {
      if (typeof statement.sql !== "string" || !ALLOWED.has(statement.sql.trim().replace(/\s+/g, " ")) || !Array.isArray(statement.params)
          || statement.params.some(value => value !== null && !["string", "number"].includes(typeof value))) {
        return new Response("Query not permitted", { status: 403 });
      }
    }
    try {
      const result = await env.DB.batch(body.batch.map(({ sql, params }) => env.DB.prepare(sql).bind(...params)));
      return Response.json({ success: true, result });
    } catch {
      console.error(JSON.stringify({ event: "mcp_storage_batch_failed", count: body.batch.length }));
      return Response.json({ success: false }, { status: 503 });
    }
  },
};
