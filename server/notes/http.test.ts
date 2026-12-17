import { once } from 'node:events';
import { readFileSync, statSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';
import { join } from 'node:path';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AccountsService } from '../accounts/service';
import { createApiHandler, sendJson } from '../http/app';
import { createRequestGuard } from '../http/guard';
import { COOKIE, createRemoteGate, isRemoteRequest, RemoteSessions } from '../http/remote';
import { Hub } from '../http/sse';
import { NameStore } from '../model/names';
import { Office } from '../model/office';
import { hashPassword, parsePasswordHash } from '../remote/password';
import { HAS_POSIX_MODES, tempDir } from '../test/fixtures';

const passwordHashText = await hashPassword('senha de teste', 10);
const config = { user: 'teste', passwordHash: parsePasswordHash(passwordHashText)!, passwordHashText };
const cleanup: Array<() => void | Promise<void>> = [];
afterEach(async () => {
  while (cleanup.length) await cleanup.pop()!();
});

function notesFile() {
  const tmp = tempDir();
  cleanup.push(tmp.cleanup);
  return join(tmp.dir, 'notes.json');
}

async function serve(file: string, allow = true, remote = true) {
  const accounts = new AccountsService({ dirs: [], home: file, env: {}, onChange: () => {} });
  const office = new Office({ names: new NameStore(null), version: 't', startedAt: 0, accounts: () => [], sources: () => [], accountName: () => undefined });
  const sessions = new RemoteSessions(Buffer.alloc(32, 7), config);
  const gate = createRemoteGate({ config, sessions, secure: false });
  const guard = createRequestGuard();
  const hub = new Hub(office);
  const api = createApiHandler({ office, hub, accounts, sources: () => [], version: 't', inDocker: false,
    notesFile: file, messages: (_req, res) => sendJson(res, 404, {}),
    remote: { is: isRemoteRequest, allows: feature => allow && feature === 'messages' }, remoteSessions: sessions });
  const server = createServer((req, res) => {
    const url = new URL(req.url!, 'http://localhost');
    if (!guard(req, res) && !(remote && gate(req, res, url))) api(req, res, url);
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  cleanup.push(async () => {
    server.close();
    await once(server, 'close');
  });
  const cookie = `${COOKIE}=${sessions.issue().token}`;
  return Object.assign((method = 'GET', id?: string, body?: unknown, authed = true) => fetch(
    `http://127.0.0.1:${(server.address() as AddressInfo).port}/api/notes${id ? `/${id}` : ''}`,
    { method, headers: { Connection: 'close', 'Content-Type': 'application/json', ...(authed ? { Cookie: cookie } : {}) },
      body: body === undefined ? undefined : JSON.stringify(body) },
  ), { hub });
}

describe('anotações', () => {
  it('avisa o stream só quando uma gravação muda as anotações', async () => {
    const request = await serve(notesFile());
    const sent = vi.spyOn(request.hub, 'sendNotes');
    await request();
    expect((await request('POST', undefined, { text: '', source: 'typed' })).status).toBe(400);
    expect((await request('DELETE', 'ausente')).status).toBe(404);
    expect(sent).not.toHaveBeenCalled();
    const note = await (await request('POST', undefined, { text: 'a', source: 'typed' })).json();
    await request('PUT', note.id, { text: 'b' });
    await request('DELETE', note.id);
    expect(sent).toHaveBeenCalledTimes(3);
  });

  it('usa a permissão remota de mensagens, nunca a porta local', async () => {
    const file = notesFile();
    const blocked = await serve(file, false);
    expect((await blocked()).status).toBe(403);
    expect((await blocked('POST', undefined, { text: 'privada', source: 'typed' })).status).toBe(403);
    const local = await serve(file, true, false);
    expect((await local()).status).toBe(403);
    const allowed = await serve(file);
    expect((await allowed('GET', undefined, undefined, false)).status).toBe(401);
    expect(await (await allowed()).json()).toEqual({ notes: [] });
  });

  it('preserva origem, ordem e identidade após reabrir o arquivo com acesso privado', async () => {
    const file = notesFile();
    const request = await serve(file);
    const first = await request('POST', undefined, { text: 'digitada', source: 'typed' });
    expect(first.status).toBe(201);
    const typed = await first.json();
    const spoken = await (await request('POST', undefined, { text: 'ditada', source: 'spoken' })).json();
    expect(typed.id).not.toBe(spoken.id);
    expect(spoken.createdAt).toBe(spoken.updatedAt);
    const update = await request('PUT', typed.id, { text: 'editada' });
    expect(update.status).toBe(200);
    const edited = await update.json();
    expect(edited).toEqual({ ...typed, text: 'editada', updatedAt: expect.any(Number) });
    expect(edited.updatedAt).toBeGreaterThan(typed.updatedAt);
    if (HAS_POSIX_MODES) expect(statSync(file).mode & 0o777).toBe(0o600);
    const restarted = await serve(file);
    expect(await (await restarted()).json()).toEqual({ notes: [spoken, edited] });
    expect(await (await restarted('DELETE', spoken.id, {})).json()).toEqual({ ok: true });
    expect((await restarted('DELETE', spoken.id, {})).status).toBe(404);
    expect(JSON.parse(readFileSync(file, 'utf8'))).toEqual([edited]);
  });

  it('limita corpo, texto, origem e total sem sobrescrever os dados', async () => {
    const file = notesFile();
    const seed = JSON.stringify(Array.from({ length: 500 }, (_, i) => ({ id: String(i), text: 'guardada', source: 'typed', createdAt: i, updatedAt: i })));
    writeFileSync(file, seed, { mode: 0o600 });
    const request = await serve(file);
    expect((await request('POST', undefined, { text: 'a'.repeat(125_000), source: 'typed' })).status).toBe(413);
    expect((await request('POST', undefined, { text: 'a'.repeat(20_001), source: 'typed' })).status).toBe(400);
    expect((await request('POST', undefined, { text: 'nova', source: 'other' })).status).toBe(400);
    expect((await request('PUT', '0', { text: 'nova', source: 'spoken' })).status).toBe(400);
    expect((await request('POST', undefined, { text: 'nova', source: 'typed' })).status).toBe(409);
    expect((await request('PUT', 'ausente', { text: 'nova' })).status).toBe(404);
    expect(readFileSync(file, 'utf8')).toBe(seed);
    const boundary = '\u0001'.repeat(20_000);
    const updated = await request('PUT', '0', { text: boundary });
    expect(updated.status).toBe(200);
    expect((await updated.json()).text).toBe(boundary);
  });
});
