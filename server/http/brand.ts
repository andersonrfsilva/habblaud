import { createHash } from 'node:crypto';
import { closeSync, constants, fstatSync, openSync, readSync, realpathSync, statSync } from 'node:fs';
import type { IncomingMessage, ServerResponse } from 'node:http';
import { join } from 'node:path';
import { REVALIDATE } from './static';

const LOGO = ['logo.png'];
const SIGNAGE = ['signage.png', 'logo.png'];
const BRAND_FILES: Readonly<Record<string, readonly string[]>> = Object.freeze({
  'logo-mark.png': LOGO,
  'logo-mark@4x.png': LOGO,
  'logo-detailed.png': LOGO,
  'favicon-16.png': LOGO,
  'favicon-32.png': LOGO,
  'apple-touch-icon.png': LOGO,
  'icon-192.png': LOGO,
  'icon-512.png': LOGO,
  'signage.png': SIGNAGE,
  'signage@4x.png': SIGNAGE,
});
const PREFIX = '/assets/brand/';
const PNG = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]);
const MAX_SIZE = 5 * 1024 * 1024;

function readBrand(dataDir: string, name: string): Buffer | undefined {
  let fd: number | undefined;
  try {
    const dir = join(realpathSync(dataDir), 'brand');
    const file = join(dir, name);
    if (realpathSync(dir) !== dir || realpathSync(file) !== file) return;
    fd = openSync(file, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
    const st = fstatSync(fd);
    const current = statSync(file);
    if (!st.isFile() || st.dev !== current.dev || st.ino !== current.ino ||
        realpathSync(dir) !== dir || realpathSync(file) !== file || st.size < PNG.length || st.size > MAX_SIZE) return;
    const data = Buffer.allocUnsafe(st.size);
    let offset = 0;
    while (offset < data.length) {
      const read = readSync(fd, data, offset, data.length - offset, offset);
      if (!read) return;
      offset += read;
    }
    return data.subarray(0, PNG.length).equals(PNG) ? data : undefined;
  } catch {
    return undefined;
  } finally {
    if (fd !== undefined) closeSync(fd);
  }
}

export function createBrandHandler(dataDir: string): (req: IncomingMessage, res: ServerResponse, pathname: string) => boolean {
  return (req, res, pathname) => {
    if ((req.method !== 'GET' && req.method !== 'HEAD') || !pathname.startsWith(PREFIX)) return false;
    const key = pathname.slice(PREFIX.length);
    if (!Object.hasOwn(BRAND_FILES, key)) return false;
    for (const name of BRAND_FILES[key]) {
      const data = readBrand(dataDir, name);
      if (!data) continue;
      const etag = `"${createHash('sha256').update(data).digest('hex')}"`;
      const headers = {
        'Cache-Control': REVALIDATE,
        ETag: etag,
        'X-Content-Type-Options': 'nosniff',
        'X-Frame-Options': 'DENY',
        'Referrer-Policy': 'no-referrer',
      };
      const matches = req.headers['if-none-match']?.split(',').some((tag) => tag.trim() === '*' || tag.trim().replace(/^W\//, '') === etag);
      if (matches) {
        res.writeHead(304, headers);
        res.end();
      } else {
        res.writeHead(200, { ...headers, 'Content-Type': 'image/png', 'Content-Length': data.length });
        res.end(req.method === 'HEAD' ? undefined : data);
      }
      return true;
    }
    return false;
  };
}
