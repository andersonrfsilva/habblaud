import { appendFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { afterAll, describe, expect, it } from 'vitest';
import type { RecentSession } from '../../shared/types';
import { tempDir } from '../test/fixtures';
import { SearchQueueFullError, SessionSearch } from './search';
import type { SessionLookup } from './source';
import { createTerminalParser } from './terminal';

const ts = (s: number) => new Date(Date.UTC(2026, 9, 12, 12, 0, s)).toISOString();
const user = (id: string, s: number, text: string) => JSON.stringify({ type: 'user', uuid: id, timestamp: ts(s), message: { role: 'user', content: text } });
const say = (id: string, s: number, text: string) =>
  JSON.stringify({ type: 'assistant', uuid: id, timestamp: ts(s), message: { id: `m-${id}`, role: 'assistant', stop_reason: 'end_turn', content: [{ type: 'text', text }] } });
const tool = (id: string, s: number, command: string) =>
  JSON.stringify({ type: 'assistant', uuid: id, timestamp: ts(s), message: { id: `m-${id}`, role: 'assistant', stop_reason: 'tool_use', content: [{ type: 'tool_use', id: `t-${id}`, name: 'Bash', input: { command } }] } });
const lines = (...l: string[]) => l.map((x) => `${x}\n`).join('');

const WINDOW = { limit: 150, maxAgeMs: 7 * 24 * 3600_000 };

describe('busca nos prompts e respostas', () => {
  const tmp = tempDir();
  afterAll(tmp.cleanup);

  function lookup(files: Record<string, string>): SessionLookup {
    const sessions: RecentSession[] = Object.keys(files).map((id, i) => ({ account: 'acc', sessionId: id, projectDir: '/p', lastAt: 1000 - i, size: 0, open: false, title: id }));
    return {
      list: async () => sessions,
      resolve: (_account, sessionId) => (sessionId in files ? { path: files[sessionId], createParser: createTerminalParser } : { status: 404, error: 'x' }),
    };
  }

  it('acha a frase em prompt ou resposta, sem acentos nem maiúsculas, e ignora ferramentas', async () => {
    const a = join(tmp.dir, 'a.jsonl');
    const b = join(tmp.dir, 'b.jsonl');
    writeFileSync(a, lines(user('u1', 0, 'Gere o relatório de VENDAS do mês'), tool('t1', 1, 'echo cobrança'), say('s1', 2, 'Pronto:\nrelatorio de vendas em /tmp/r.pdf')));
    writeFileSync(b, lines(user('u2', 0, 'Ajuste a cobrança'), say('s2', 1, 'Feito.')));
    const search = new SessionSearch(lookup({ a, b }));

    const hits = await search.search('Relatorio  de vendas', WINDOW);
    expect(hits.map((h) => [h.sessionId, h.role, h.count])).toEqual([['a', 'assistant', 2]]);
    expect(hits[0].snippet).toBe('Pronto: relatorio de vendas em /tmp/r.pdf');

    // "cobrança" está num comando (ferramenta) de a e num prompt de b: só b conta.
    expect((await search.search('COBRANCA', WINDOW)).map((h) => [h.sessionId, h.role, h.snippet])).toEqual([['b', 'user', 'Ajuste a cobrança']]);
  });

  it('limita a fila a quatro buscas e libera a vaga de uma busca cancelada', async () => {
    let release!: () => void;
    const gate = new Promise<void>((resolve) => { release = resolve; });
    let listings = 0;
    const search = new SessionSearch({
      ...lookup({}),
      list: async () => {
        listings++;
        await gate;
        return [];
      },
    });
    const abort = new AbortController();
    const active = search.search('pedido', WINDOW);
    const cancelled = search.search('pedido', WINDOW, abort.signal);
    const pending = Array.from({ length: 3 }, () => search.search('pedido', WINDOW));
    try {
      await expect(search.search('pedido', WINDOW)).rejects.toBeInstanceOf(SearchQueueFullError);
      abort.abort();
      await expect(cancelled).rejects.toMatchObject({ name: 'AbortError' });
      pending.push(search.search('pedido', WINDOW));
    } finally {
      release();
      await Promise.all([active, ...pending]);
    }
    expect(listings).toBe(5);
  });

  it('para antes de abrir a próxima sessão e permite uma nova busca completa', async () => {
    const a = join(tmp.dir, 'interrompida-a.jsonl');
    const b = join(tmp.dir, 'interrompida-b.jsonl');
    writeFileSync(a, lines(user('u1', 0, 'primeiro pedido')));
    writeFileSync(b, lines(user('u2', 1, 'segundo pedido')));
    const abort = new AbortController();
    const history = lookup({ a, b });
    const original = history.resolve;
    const opened: string[] = [];
    history.resolve = (account, id) => {
      opened.push(id);
      if (opened.length === 1) abort.abort();
      return original(account, id);
    };
    const search = new SessionSearch(history);
    await expect(search.search('pedido', WINDOW, abort.signal)).rejects.toMatchObject({ name: 'AbortError' });
    expect(opened).toEqual(['a']);
    expect((await search.search('pedido', WINDOW)).map((hit) => hit.sessionId)).toEqual(['a', 'b']);
  });

  it('relê só o que o transcript ganhou e recomeça quando o arquivo é trocado', async () => {
    const a = join(tmp.dir, 'c.jsonl');
    writeFileSync(a, lines(user('u1', 0, 'primeiro pedido')));
    const search = new SessionSearch(lookup({ a }));
    expect(await search.search('segundo', WINDOW)).toEqual([]);

    appendFileSync(a, lines(user('u2', 1, 'segundo pedido')));
    expect((await search.search('pedido', WINDOW))[0]).toMatchObject({ count: 2, snippet: 'segundo pedido' });

    writeFileSync(a, lines(user('u9', 0, 'outro arquivo inteiro')));
    expect(await search.search('pedido', WINDOW)).toEqual([]);
    expect(await search.search('outro arquivo', WINDOW)).toHaveLength(1);
  });
});
