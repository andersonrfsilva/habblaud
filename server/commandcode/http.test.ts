import { parseCommandCodeEvent } from '../../shared/commandcode-events';
import http from 'node:http';
import type { AddressInfo } from 'node:net';
import { expect, it, vi } from 'vitest';
import { AccountsService } from '../accounts/service';
import { createApiHandler } from '../http/app';
import { createRequestGuard } from '../http/guard';
import { Hub } from '../http/sse';
import type { TerminalStreams } from '../http/terminal';
import { NameStore } from '../model/names';
import { Office } from '../model/office';
import { tempDir } from '../test/fixtures';
import { request } from '../test/permission-server';

it('aceita só POST local com um evento válido e o repassa à fonte', async () => {
  const tmp = tempDir();
  const office = new Office({ names: new NameStore(null), version: 't', startedAt: 0, accounts: () => [], sources: () => [], accountName: () => undefined });
  const hub = new Hub(office, { throttleMs: 10 });
  const accounts = new AccountsService({ dirs: [], home: tmp.dir, env: {}, onChange: () => {} });
  const event = { event: 'session_start', sessionId: '7e254e8f-d04e-2405-4252-ec5722147de3', cwd: '/tmp/x', at: 1 };
  const applyModEvent = vi.fn(() => ({ ok: true }));
  const terminals = { publishLiveText: vi.fn(() => true), hasLiveReader: vi.fn(() => true), clearLiveText: vi.fn() };
  const remote = http.createServer();
  const api = createApiHandler({ office, hub, accounts, sources: () => [], version: 't', inDocker: false, terminal: true,
    commandcodeLive: { applyModEvent }, terminals: terminals as unknown as TerminalStreams, remote: { is: (req) => req.socket.localPort === (remote.address() as AddressInfo).port, allows: () => true } });
  const guard = createRequestGuard({ allowedHosts: new Set(['habblaud.lan']) });
  const handle: http.RequestListener = (req, res) => {
    if (guard(req, res)) return;
    if (!api(req, res, new URL(req.url ?? '/', 'http://x'))) res.writeHead(404).end();
  };
  const local = http.createServer(handle);
  remote.on('request', handle);
  try {
    for (const server of [local, remote]) await new Promise<void>((ok) => server.listen(0, '127.0.0.1', ok));
    const base = `http://127.0.0.1:${(local.address() as AddressInfo).port}`;
    const remoteBase = `http://127.0.0.1:${(remote.address() as AddressInfo).port}`;
    const path = '/api/commandcode/events';
    const post = { method: 'POST', body: event };
    expect((await request(remoteBase, path, post)).status).toBe(403);
    expect((await request(base, path, { ...post, headers: { Host: 'habblaud.lan' } })).status).toBe(403);
    expect((await request(base, path)).status).toBe(405);
    for (const body of [{}, { event }, { ...event, event: 'Stop' }, { ...event, sessionId: 'x' }, { ...event, extra: 1 }, { ...event, event: 'tool_running' },
      { ...event, tool: { id: 'c', name: 'shell_command', input: { command: 'x'.repeat(2_001) } } }, { ...event, event: 'heartbeat', models: ['a/b'] }]) {
      expect((await request(base, path, { method: 'POST', body })).status).toBe(400);
    }
    expect(await request(base, path, post)).toMatchObject({ status: 200, json: { ok: true } });
    expect(applyModEvent.mock.calls).toEqual([[event]]);
    terminals.clearLiveText.mockClear();
    const partial = { event: 'live_text', sessionId: event.sessionId, streamId: '1:1', text: 'oi', at: 1 };
    expect(await request(base, path, { method: 'POST', body: partial })).toMatchObject({ status: 200, json: { ok: true, live: true } });
    expect(terminals.publishLiveText).toHaveBeenCalledWith({ sessionId: event.sessionId, streamId: '1:1', text: 'oi' }, 'commandcode');
    await request(base, path, { method: 'POST', body: { event: 'run_end', sessionId: event.sessionId, at: 2 } });
    expect(terminals.clearLiveText).toHaveBeenCalledWith(event.sessionId, 'commandcode');
    expect(applyModEvent).toHaveBeenCalledTimes(2);
    expect(await request(base, '/api/health')).toMatchObject({ json: { commandcodeEvents: true } });
  } finally {
    hub.stop();
    await Promise.all([local, remote].map((server) => new Promise<void>((ok) => {
      server.closeAllConnections();
      server.close(() => ok());
    })));
    tmp.cleanup();
  }
});

it('GET /api/skills atende o Command Code e responde 409 para sessão trocada', async () => {
  const tmp = tempDir();
  const office = new Office({ names: new NameStore(null), version: 't', startedAt: 0, accounts: () => [], sources: () => [], accountName: () => undefined });
  const hub = new Hub(office, { throttleMs: 10 });
  const accounts = new AccountsService({ dirs: [], home: tmp.dir, env: {}, onChange: () => {} });
  const sid = '7e254e8f-d04e-2405-4252-ec5722147de3';
  const other = '246c50f0-243f-7f9c-bf63-435f12a9f063';
  const id = `commandcode:${sid}`;
  office.addMain({ id, provider: 'commandcode', account: 'a', sessionId: sid, cwd: '/tmp/x', role: 'r', startedAt: 0, status: 'idle' });
  const skills = vi.fn((): { name: string }[] | undefined => [{ name: 'revisar' }]);
  const api = createApiHandler({ office, hub, accounts, sources: () => [], version: 't', inDocker: false, terminal: true,
    messages: () => {},
    commandcodeLive: { applyModEvent: () => ({ ok: true }), skillsOf: skills, commandsOf: () => [{ name: 'init' }] } });
  const server = http.createServer((req, res) => {
    if (!api(req, res, new URL(req.url ?? '/', 'http://x'))) res.writeHead(404).end();
  });
  try {
    await new Promise<void>((ok) => server.listen(0, '127.0.0.1', ok));
    const base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
    const get = (session: string) => request(base, `/api/skills?agent=${id}&expectedSessionId=${session}`);
    const found = await get(sid);
    expect(found).toMatchObject({ status: 200 });
    expect(found.json).toEqual({ sessionId: sid, skills: [{ name: 'revisar' }], commands: [{ name: 'init' }] });
    const catalog = { event: 'skills_catalog', sessionId: sid, at: 1, skills: [], commands: [{ name: 'pr-comments', description: 'x' }] };
    expect(parseCommandCodeEvent(catalog)?.commands).toEqual(catalog.commands);
    expect(parseCommandCodeEvent({ ...catalog, commands: [{ name: '/x' }] })).toBeUndefined();
    expect(parseCommandCodeEvent({ ...catalog, event: 'heartbeat', skills: undefined })).toBeUndefined();
    expect(await get(other)).toMatchObject({ status: 409, json: { code: 'session_changed' } });
    skills.mockReturnValue(undefined);
    expect(await get(sid)).toMatchObject({ status: 404, json: { code: 'skills_unavailable' } });
  } finally {
    hub.stop();
    server.closeAllConnections();
    await new Promise<void>((ok) => server.close(() => ok()));
    tmp.cleanup();
  }
});
