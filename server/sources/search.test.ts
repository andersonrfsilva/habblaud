import { appendFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { afterAll, describe, expect, it } from 'vitest';
import type { RecentSession } from '../../shared/types';
import { tempDir } from '../test/fixtures';
import { SessionSearch } from './search';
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
