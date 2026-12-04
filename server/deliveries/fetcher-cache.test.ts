import { describe, expect, it } from 'vitest';
import { FileFetcher } from './fetcher';

describe('FileFetcher: contabilidade do cache', () => {
  it('leituras repetidas pelo caminho do host não expulsam outra entrega que ainda cabe', async () => {
    const data = Buffer.alloc(16 * 1024 * 1024);
    const other = Buffer.from('outra entrega');
    const reads: string[] = [];
    const f = new FileFetcher({
      mapHostPath: (path) => path === '/host/imagem.png' ? '/local/imagem.png' : path,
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