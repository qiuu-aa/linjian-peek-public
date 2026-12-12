// Run with Node 24. Exercise both public transports against one ephemeral SQLite database.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { DatabaseSync } from 'node:sqlite';
import { readFileSync } from 'node:fs';
import worker from './worker.js';

test('window whisper round trips between phone and MCP without unauthorized overwrites', async t => {
  const db = new DatabaseSync(':memory:');
  t.after(() => db.close());
  db.exec(readFileSync(new URL('./schema.sql', import.meta.url), 'utf8'));
  const env = {
    LINJIAN_TOKEN: 'isolated',
    DB: {
      prepare(sql) {
        const statement = db.prepare(sql);
        let args = [];
        return {
          bind(...values) { args = values; return this; },
          first: () => statement.get(...args),
          all: () => ({ results: statement.all(...args) }),
          run: () => statement.run(...args),
        };
      },
    },
  };
  const request = (path, body, token = env.LINJIAN_TOKEN) => worker.fetch(new Request('https://test.invalid' + path, {
    method: body ? 'POST' : 'GET',
    headers: { 'X-Auth-Token': token, 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  }), env);
  const call = (name, args = {}) => ({
    jsonrpc: '2.0', id: 1, method: 'tools/call', params: { name, arguments: args },
  });
  async function tool(name, args) {
    const response = await (await request('/mcp', call(name, args))).json();
    assert.ok(!response.result.isError);
    return JSON.parse(response.result.content[0].text).whisper;
  }

  const phone = { author: 'user', content: 'from phone', expected_version: (await tool('get_window_whisper')).version };
  const saved = await (await request('/api/companion/whisper', phone)).json();
  assert.equal(saved.whisper.content, phone.content);
  assert.ok(Date.parse(saved.whisper.updated_at));
  assert.deepEqual(await tool('get_window_whisper'), saved.whisper);
  const reply = await tool('set_window_whisper', { content: 'reply', author: 'companion', expected_version: saved.whisper.version });
  assert.ok(reply.version > saved.whisper.version);
  assert.equal(reply.author, 'companion');
  assert.equal(reply.content, 'reply');
  assert.equal((await request('/api/companion/whisper', phone, 'wrong')).status, 403);
  assert.equal((await request('/mcp', call('set_window_whisper', phone), 'wrong')).status, 401);
  const stale = { ...phone, expected_version: saved.whisper.version };
  assert.equal((await request('/api/companion/whisper', stale)).status, 409);
  const conflict = await (await request('/mcp', call('set_window_whisper', stale))).json();
  assert.equal(conflict.result.isError, true);
  const refreshed = await (await request('/api/companion/state?limit=1')).json();
  assert.deepEqual(refreshed.whisper, reply);
});
