import { spawn } from 'node:child_process';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { expect, it } from 'vitest';
import { tempDir } from './fixtures';

const HOOK = fileURLToPath(new URL('../../mod/habblaud-commandcode/hook.mjs', import.meta.url));
const EVENT = JSON.parse(readFileSync(new URL('../sources/commandcode/fixtures/hooks/PostToolUse.json', import.meta.url), 'utf8'));

function runHook(home: string, port: number, stdin: string, cast?: string) {
  return new Promise<{ code: number | null; stdout: string; stderr: string; ms: number }>((ok, fail) => {
    const start = performance.now();
    const child = spawn(process.execPath, [HOOK], { env: { HOME: home, HABBLAUD_PORT: String(port), HABBLAUD_CAST: cast } });
    let stdout = '';
    let stderr = '';
    child.stdout.setEncoding('utf8').on('data', (s) => { stdout += s; });
    child.stderr.setEncoding('utf8').on('data', (s) => { stderr += s; });
    child.stdin.on('error', fail);
    child.on('error', fail);
    const kill = setTimeout(() => child.kill('SIGKILL'), 3_000);
    child.on('close', (code) => {
      clearTimeout(kill);
      ok({ code, stdout, stderr, ms: performance.now() - start });
    });
    child.stdin.end(stdin);
  });
}

it('envia o evento com textos cortados, sem stdout nem stderr', async () => {
  const tmp = tempDir();
  const received: unknown[] = [];
  const server = createServer(async (req, res) => {
    req.setEncoding('utf8');
    let text = '';
    for await (const chunk of req) text += chunk;
    received.push([req.method, req.url, JSON.parse(text)]);
    res.end('{"ok":true}');
  });
  try {
    await new Promise<void>((ok) => server.listen(0, '127.0.0.1', ok));
    const { port } = server.address() as AddressInfo;
    mkdirSync(join(tmp.dir, '.habblaud'));
    writeFileSync(join(tmp.dir, '.habblaud', 'commandcode-hook.json'), JSON.stringify({ port }));
    const input = { ...EVENT, cast: 'forged', tool_input: { command: 'a'.repeat(20_000) }, tool_response: 'é'.repeat(600_000) };
    const fallbackPort = port === 1 ? 2 : 1;
    const body = JSON.stringify(input);
    expect(await runHook(tmp.dir, fallbackPort, body, 'novo-1a2b3c4d')).toMatchObject({ code: 0, stdout: '', stderr: '' });
    expect(await runHook(tmp.dir, fallbackPort, body, 'bad/id')).toMatchObject({ code: 0, stdout: '', stderr: '' });
    const { cast: _, ...trimmed } = { ...input, tool_input: { command: input.tool_input.command.slice(0, 8_000) }, tool_response: input.tool_response.slice(0, 8_000) };
    expect(received).toEqual([
      ['POST', '/api/commandcode/events', { event: { ...trimmed, cast: 'novo-1a2b3c4d' } }],
      ['POST', '/api/commandcode/events', { event: trimmed }],
    ]);
  } finally {
    server.closeAllConnections();
    await new Promise<void>((ok) => server.close(() => ok()));
    tmp.cleanup();
  }
});

it('sai silenciosamente antes de 3 s com conexão recusada, servidor travado ou stdin inválido', async () => {
  const tmp = tempDir();
  const server = createServer(() => { /* Não responde ao hook. */ });
  try {
    await new Promise<void>((ok) => server.listen(0, '127.0.0.1', ok));
    const { port } = server.address() as AddressInfo;
    const stalled = await runHook(tmp.dir, port, JSON.stringify(EVENT));
    expect(stalled).toMatchObject({ code: 0, stdout: '', stderr: '' });
    expect(stalled.ms).toBeLessThan(3_000);
    server.closeAllConnections();
    await new Promise<void>((ok) => server.close(() => ok()));
    for (const stdin of [JSON.stringify(EVENT), 'inválido']) {
      const result = await runHook(tmp.dir, port, stdin);
      expect(result).toMatchObject({ code: 0, stdout: '', stderr: '' });
      expect(result.ms).toBeLessThan(3_000);
    }
  } finally {
    server.closeAllConnections();
    await new Promise<void>((ok) => server.close(() => ok()));
    tmp.cleanup();
  }
});
