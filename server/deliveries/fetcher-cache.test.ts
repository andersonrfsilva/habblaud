import { mkdirSync, utimesSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { tempDir } from '../test/fixtures';
import { FileFetcher, HOST_CACHE_TTL_MS } from './fetcher';

describe('FileFetcher: contabilidade do cache', () => {
  it('leituras repetidas pelo caminho do host não expulsam outra entrega que ainda cabe', async () => {
    const data = Buffer.alloc(16 * 1024 * 1024);
    const other = Buffer.from('outra entrega');
    const reads: string[] = [];
    const f = new FileFetcher({
      mapHostPath: (path) => path === '/host/imagem.png' ? '/local/imagem.png' : path,
      stat: () => ({ mtimeMs: 1, size: 1 }),
      check: (path) => ({ path, size: path.endsWith('.png') ? data.length : other.length }),
      read: (path) => {
        reads.push(path);
        return path.endsWith('.png') ? data : other;
      },
    });
    await f.get('/local/entrega.txt');
    // O alias passa pela leitura local de novo e substitui a mesma entrada no cache.
    for (let i = 0; i < 6; i++) await f.get('/host/imagem.png');
    const before = reads.length;
    const result = await f.get('/local/entrega.txt');
    expect(result).toEqual({ data: other });
    expect(reads).toHaveLength(before);
  });
});
describe('FileFetcher: cache e versão do arquivo', () => {
  it('arquivo trocado no disco (tamanho ou mtime) não volta com os bytes antigos', async () => {
    const dir = join(tempDir().dir, 'p');
    mkdirSync(dir);
    const file = join(dir, 'doc.txt');
    writeFileSync(file, 'antigo');
    const f = new FileFetcher({ direct: true });
    expect(await f.get(file)).toEqual({ data: Buffer.from('antigo') });
    writeFileSync(file, 'novo!!');
    utimesSync(file, new Date(), new Date(Date.now() + 5000));
    expect(await f.get(file)).toEqual({ data: Buffer.from('novo!!') });
    writeFileSync(file, 'maior que antes');
    expect(await f.get(file)).toEqual({ data: Buffer.from('maior que antes') });
  });

  it('leitura pelo auxiliar do host vale só por um prazo curto', async () => {
    let now = 0;
    const f = new FileFetcher({ now: () => now });
    f.poll();
    const first = f.get('/tmp/h.png');
    const [req] = f.poll();
    f.ack({ results: [{ id: req.id, ok: true, data: Buffer.from('v1').toString('base64') }] });
    await first;
    now += HOST_CACHE_TTL_MS - 1;
    expect(await f.get('/tmp/h.png')).toEqual({ data: Buffer.from('v1') });
    now += 2;
    f.poll();
    const second = f.get('/tmp/h.png');
    const [req2] = f.poll();
    f.ack({ results: [{ id: req2.id, ok: true, data: Buffer.from('v2').toString('base64') }] });
    expect(await second).toEqual({ data: Buffer.from('v2') });
  });
});
