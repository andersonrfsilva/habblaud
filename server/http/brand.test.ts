import http from 'node:http';
import type { AddressInfo } from 'node:net';
import { mkdirSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { tempDir } from '../test/fixtures';
import { hashPassword, parsePasswordHash } from '../remote/password';
import { createBrandHandler } from './brand';
import { createStaticHandler } from './static';
import { createRemoteGate, RemoteSessions } from './remote';

const png = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10, 1]);
const sign = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10, 2]);

describe('custom brand', () => {
  let tmp: ReturnType<typeof tempDir>;
  let dir: string;
  let server: http.Server;
  let base: string;

  beforeEach(async () => {
    tmp = tempDir();
    dir = join(tmp.dir, 'brand');
    const dist = join(tmp.dir, 'dist');
    mkdirSync(join(dist, 'assets/brand'), { recursive: true });
    writeFileSync(join(dist, 'index.html'), 'index');
    writeFileSync(join(dist, 'assets/brand/logo-mark.png'), 'bundled');
    writeFileSync(join(dist, 'assets/brand/signage.png'), 'bundled sign');
    const brand = createBrandHandler(tmp.dir);
    const fallback = createStaticHandler(dist);
    server = http.createServer((req, res) => {
      const pathname = new URL(req.url ?? '/', 'http://localhost').pathname;
      if (!brand(req, res, pathname)) fallback(req, res, pathname);
    });
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  });

  afterEach(async () => {
    server.closeAllConnections();
    await new Promise<void>((resolve) => server.close(() => resolve()));
    tmp.cleanup();
  });

  it('falls back to bundled files and replaces every mapped mark', async () => {
    expect(await (await fetch(`${base}/assets/brand/logo-mark.png`)).text()).toBe('bundled');
    mkdirSync(dir);
    writeFileSync(join(dir, 'logo.png'), png);
    for (const name of ['logo-mark.png', 'logo-mark@4x.png', 'logo-detailed.png', 'favicon-16.png', 'favicon-32.png', 'apple-touch-icon.png', 'icon-192.png', 'icon-512.png', 'signage.png', 'signage@4x.png']) {
      const response = await fetch(`${base}/assets/brand/${name}`);
      expect(response.headers.get('content-type')).toBe('image/png');
      expect(Buffer.from(await response.arrayBuffer())).toEqual(png);
    }
    writeFileSync(join(dir, 'signage.png'), sign);
    expect(Buffer.from(await (await fetch(`${base}/assets/brand/signage.png`)).arrayBuffer())).toEqual(sign);
    writeFileSync(join(dir, 'signage.png'), 'invalid');
    expect(Buffer.from(await (await fetch(`${base}/assets/brand/signage.png`)).arrayBuffer())).toEqual(png);
  });

  it('rejects invalid, oversized and symlinked files and directories', async () => {
    mkdirSync(dir);
    const logo = join(dir, 'logo.png');
    const response = () => fetch(`${base}/assets/brand/logo-mark.png`);
    writeFileSync(logo, 'invalid');
    expect(await (await response()).text()).toBe('bundled');
    writeFileSync(logo, Buffer.concat([png, Buffer.alloc(5 * 1024 * 1024)]));
    expect(await (await response()).text()).toBe('bundled');
    const outside = join(tmp.dir, 'outside.png');
    writeFileSync(outside, png);
    rmSync(logo);
    symlinkSync(outside, logo);
    expect(await (await response()).text()).toBe('bundled');
    rmSync(dir, { recursive: true });
    const outsideDir = join(tmp.dir, 'outside');
    mkdirSync(outsideDir);
    writeFileSync(join(outsideDir, 'logo.png'), png);
    symlinkSync(outsideDir, dir);
    expect(await (await response()).text()).toBe('bundled');
  });

  it('only serves mapped paths and supports HEAD and cache revalidation', async () => {
    mkdirSync(dir);
    writeFileSync(join(dir, 'logo.png'), png);
    for (const path of ['logo.png', 'constructor', '..%2Flogo.png']) {
      expect((await fetch(`${base}/assets/brand/${path}`)).status).toBe(404);
    }
    const url = `${base}/assets/brand/logo-mark.png`;
    const head = await fetch(url, { method: 'HEAD' });
    expect(head.headers.get('content-length')).toBe(String(png.length));
    expect(await head.text()).toBe('');
    expect((await fetch(url, { headers: { 'If-None-Match': head.headers.get('etag')! } })).status).toBe(304);
    expect((await fetch(url, { method: 'POST' })).status).toBe(405);
  });
  it('serves login icons through the remote gate before and after an override', async () => {
    const hash = await hashPassword('correct horse battery', 10);
    const config = { user: 'ana', passwordHash: parsePasswordHash(hash)!, passwordHashText: hash };
    const gate = createRemoteGate({ config, sessions: new RemoteSessions(Buffer.alloc(32, 7), config), secure: false });
    const brand = createBrandHandler(tmp.dir);
    const fallback = createStaticHandler(join(tmp.dir, 'dist'));
    writeFileSync(join(tmp.dir, 'dist/assets/brand/apple-touch-icon.png'), 'bundled icon');
    const remote = http.createServer((req, res) => {
      const url = new URL(req.url ?? '/', 'http://localhost');
      if (!gate(req, res, url) && !brand(req, res, url.pathname)) fallback(req, res, url.pathname);
    });
    await new Promise<void>((resolve) => remote.listen(0, '127.0.0.1', resolve));
    try {
      const origin = `http://127.0.0.1:${(remote.address() as AddressInfo).port}`;
      expect((await (await fetch(`${origin}/login`)).text()).includes('/assets/brand/apple-touch-icon.png')).toBe(true);
      expect(await (await fetch(`${origin}/assets/brand/apple-touch-icon.png`)).text()).toBe('bundled icon');
      mkdirSync(dir);
      writeFileSync(join(dir, 'logo.png'), png);
      expect(Buffer.from(await (await fetch(`${origin}/assets/brand/apple-touch-icon.png`)).arrayBuffer())).toEqual(png);
    } finally {
      remote.closeAllConnections();
      await new Promise<void>((resolve) => remote.close(() => resolve()));
    }
  });

});
