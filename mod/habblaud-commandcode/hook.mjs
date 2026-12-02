#!/usr/bin/env node
// Observa a sessão sem responder ao CLI. Só envia eventos ao Habblaud via loopback.
import { constants, readFileSync } from 'node:fs';
import { request } from 'node:http';
import { homedir } from 'node:os';
import { join } from 'node:path';

const EVENTS = new Set(['SessionStart', 'PreToolUse', 'PostToolUse', 'Stop']);
const debug = process.env.HABBLAUD_HOOK_DEBUG === '1';

function readPort() {
  let port;
  try {
    const path = join(process.env.HOME || homedir(), '.habblaud', 'commandcode-hook.json');
    port = JSON.parse(readFileSync(path, { encoding: 'utf8', flag: constants.O_RDONLY | constants.O_NONBLOCK }))?.port;
  } catch { /* Configuração opcional. */ }
  for (const candidate of [port, Number(process.env.HABBLAUD_PORT)]) {
    if (Number.isInteger(candidate) && candidate > 0 && candidate < 65_536) return candidate;
  }
  return 4747;
}

function trim(value, max, depth = 0) {
  if (typeof value === 'string') return value.slice(0, max);
  if (!value || typeof value !== 'object') return value;
  if (depth === 8) return undefined;
  if (Array.isArray(value)) return value.slice(0, 200).map((item) => trim(item, max, depth + 1));
  return Object.fromEntries(Object.keys(value).slice(0, 200).map((key) => [key, trim(value[key], max, depth + 1)]));
}

const controller = new AbortController();
const deadline = setTimeout(() => {
  process.stdin.destroy();
  controller.abort();
}, 2_000);
try {
  const chunks = [];
  let bytes = 0;
  for await (const chunk of process.stdin) {
    bytes += chunk.length;
    if (bytes > 8 * 1024 * 1024) throw new Error('stdin too large');
    chunks.push(chunk);
  }
  const input = JSON.parse(Buffer.concat(chunks, bytes).toString('utf8'));
  if (EVENTS.has(input?.hook_event_name)) {
    const { tool_input, tool_response, ...fields } = input;
    const cast = /^[a-z0-9-]{1,40}$/.test(process.env.HABBLAUD_CAST ?? '') ? process.env.HABBLAUD_CAST : undefined;
    let body;
    for (const max of [8_000, 1_000, 200, 0]) {
      const event = { ...fields, cast, tool_input: max ? trim(tool_input, max) : undefined, tool_response: max ? trim(tool_response, max) : undefined };
      body = JSON.stringify({ event });
      if (Buffer.byteLength(body) <= 200_000) break;
      body = undefined;
    }
    if (!body) throw new Error('event too large');
    const status = await new Promise((resolve, reject) => {
      const req = request(`http://127.0.0.1:${readPort()}/api/commandcode/events`, {
        agent: false, method: 'POST', signal: controller.signal, headers: { 'Content-Type': 'application/json' },
      }, (res) => {
        resolve(res.statusCode);
        res.destroy();
      });
      req.once('error', reject);
      req.end(body);
    });
    if (debug) process.stderr.write(`[habblaud-commandcode] ${input.hook_event_name}: HTTP ${status}\n`);
  }
} catch (err) {
  if (debug) process.stderr.write(`[habblaud-commandcode] ${err.name}\n`);
} finally {
  clearTimeout(deadline);
}
