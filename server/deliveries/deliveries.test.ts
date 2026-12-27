import { writeFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { join, normalize } from 'node:path';
import { describe, expect, it } from 'vitest';
import { createCommandCodeTerminalParser } from '../sources/commandcode/terminal';
import { createTerminalParser } from '../sources/terminal';
import { tempDir } from '../test/fixtures';
import { DeliveryIndex, headlineOf, linkedFiles, parseTurns, summaryOf } from './deliveries';

const ts = (s: number) => new Date(Date.UTC(2026, 9, 12, 12, 0, s)).toISOString();
const user = (id: string, s: number, text: string) => ({ type: 'user', uuid: id, timestamp: ts(s), message: { role: 'user', content: text } });
const tool = (id: string, s: number, name: string, input: object) => ({
  type: 'assistant',
  uuid: id,
  timestamp: ts(s),
  message: { id: `m-${id}`, role: 'assistant', stop_reason: 'tool_use', content: [{ type: 'tool_use', id: `t-${id}`, name, input }] },
});
const shot = (id: string, s: number, data: string) => ({
  type: 'user',
  uuid: id,
  timestamp: ts(s),
  message: { role: 'user', content: [{ type: 'tool_result', tool_use_id: 't-x', content: [{ type: 'image', source: { type: 'base64', media_type: 'image/png', data } }] }] },
});
const say = (id: string, s: number, text: string, stop = 'end_turn') => ({
  type: 'assistant',
  uuid: id,
  timestamp: ts(s),
  message: { id: `m-${id}`, role: 'assistant', stop_reason: stop, content: [{ type: 'text', text }] },
});

const REPLY = `**O relatório está pronto** e foi enviado. Veja [o PDF](/Users/ana/proj/relatorio.pdf) e ./telas/antes.png.

| a | b |
|---|---|

Em poucas palavras: o relatório de vendas agora mostra o último dia certo, e o PDF está na pasta do projeto para a BA conferir.`;

function transcript(): string[] {
  return [
    user('u1', 0, 'Corrija o relatório de vendas'),
    tool('a1', 1, 'Edit', { file_path: '/Users/ana/proj/src/x.ts', old_string: 'a', new_string: 'b' }),
    say('a2', 2, 'Ainda trabalhando, já volto.', 'tool_use'),
    shot('r1', 3, 'AAAA'),
    shot('r2', 4, 'BBBB'),
    shot('r3', 5, 'CCCC'),
    tool('a3', 6, 'SendUserFile', { files: ['/Users/ana/proj/print.png', '/Users/ana/.ssh/id_rsa'], caption: 'A tela nova' }),
    say('a4', 7, REPLY),
    user('u2', 8, 'Obrigado'),
    say('a5', 9, 'De nada!'),
    user('u3', 10, 'Agora rode os testes'),
    tool('a6', 11, 'Bash', { command: 'npm test' }),
    say('a7', 12, 'Rodando os testes… ainda falta a parte de integração, já volto.', 'tool_use'),
  ].map((l) => JSON.stringify(l));
}

describe('entregas: texto', () => {
  it('manchete = primeira frase sem markdown; resumo = último parágrafo corrido', () => {
    expect(headlineOf(REPLY)).toBe('O relatório está pronto e foi enviado.');
    expect(summaryOf(REPLY, headlineOf(REPLY))).toMatch(/^Em poucas palavras: o relatório de vendas agora mostra/);
    expect(summaryOf('Uma frase só, sem resumo nenhum aqui dentro.', 'x')).toBeUndefined();
    expect(headlineOf('# Título\n\n' + 'palavra '.repeat(60))).toMatch(/…$/);
  });

  it('manchete e resumo não trazem as marcas ::: do omp', () => {
    const text = `:::warning Teste antes de orientar\nVêm da leitura.\n:::\n\n${'Resumo em linguagem simples. '.repeat(4)}\n:::`;
    expect(headlineOf(text)).toBe('Teste antes de orientar');
    expect(summaryOf(text, headlineOf(text))).toBe('Resumo em linguagem simples. '.repeat(4).trim());
  });

  it('links para arquivos de ver: absolutos, relativos ao projeto; nada protegido', () => {
    expect(linkedFiles(REPLY, '/Users/ana/proj', () => true)).toEqual([normalize('/Users/ana/proj/relatorio.pdf')]);
    expect(linkedFiles('veja [a](telas/a.png) e [b](https://x.com/b.png) e /Users/ana/.ssh/k.png', '/Users/ana/proj', () => true)).toEqual([normalize('/Users/ana/proj/telas/a.png')]);
    expect(linkedFiles('[c](relativo.png)')).toEqual([]);
    // Relativo só vale se o arquivo existe no projeto; destino entre <> aceita espaços e %20 também.
    const proj = tempDir().dir;
    writeFileSync(join(proj, 'meu print.png'), 'x');
    writeFileSync(join(proj, 'outro.pdf'), 'x');
    expect(linkedFiles('[a](<meu print.png>) [b](outro%20x.pdf) [c](outro.pdf) [d](nao-existe.png)', proj)).toEqual([join(proj, 'meu print.png'), join(proj, 'outro.pdf')]);
    // Todo tipo que a entrega serve (não só imagem, PDF e vídeo) e caminhos a partir da pasta pessoal.
    expect(linkedFiles('Relatório em `~/docs/vendas.xlsx`, notas em [plano](plans/001-x.md) e /srv/a/log.txt.', '/Users/ana/proj', () => true)).toEqual([
      normalize('/Users/ana/proj/plans/001-x.md'),
      join(homedir(), 'docs/vendas.xlsx'),
      normalize('/srv/a/log.txt'),
    ]);
    expect(linkedFiles('fonte em /srv/a/main.rs e ~/.ssh/k.txt')).toEqual([]);
    if (process.platform === 'win32') {
      expect(linkedFiles('veja [a](C:\\p\\a.png), [b](file:///C:/p/b.png) e C:\\p\\c.pdf', undefined, () => true)).toEqual(['C:\\p\\a.png', 'C:\\p\\b.png', 'C:\\p\\c.pdf']);
    } else {
      expect(linkedFiles('log em C:\\Windows\\Temp\\lo.log', '/Users/ana/proj')).toEqual([]);
    }
  });
});

describe('entregas: pedidos do transcript', () => {
  it('só o texto que encerrou a vez vale; anexos, capturas (as 2 últimas) e contagem', () => {
    const { turns, last } = parseTurns(transcript(), createTerminalParser());
    expect(turns.map((t) => t.start.text)).toEqual(['Corrija o relatório de vendas', 'Obrigado']);
    const t = turns[0];
    expect([t.tools, t.edited.size, t.ended, t.text.startsWith('**O relatório')]).toEqual([2, 1, true, true]);
    expect(t.files.map((f) => f.path)).toEqual(['/Users/ana/proj/print.png', '/Users/ana/.ssh/id_rsa']);
    expect(t.captures.map((c) => c.data)).toEqual(['BBBB', 'CCCC']);
    expect(last?.start.text).toBe('Agora rode os testes');
    expect(last?.ended).toBe(false);
  });

  it('DeliveryIndex: monta as entregas, ids opacos e nada de arquivo protegido', async () => {
    const dir = tempDir().dir;
    const path = join(dir, 's.jsonl');
    writeFileSync(path, transcript().join('\n') + '\n');
    let busy = true;
    const idx = new DeliveryIndex({
      sessions: async () => [{ account: '.claude', sessionId: 's1', projectDir: 'p', project: '/Users/ana/proj', lastAt: 1, size: 1, open: true, agentId: 'ag' }],
      resolve: () => ({ path, createParser: createTerminalParser }),
      isBusy: () => busy,
      agentName: () => 'Estela',
      exists: () => true,
    });
    const list = await idx.list();
    expect(list).toHaveLength(1);
    const d = list[0];
    expect(d).toMatchObject({ agentName: 'Estela', request: 'Corrija o relatório de vendas', headline: 'O relatório está pronto e foi enviado.', tools: 2, edited: 1 });
    expect(d.attachments.map((a) => [a.name, a.kind, a.caption ?? '', !!a.capture])).toEqual([
      ['print.png', 'image', 'A tela nova', false],
      ['relatorio.pdf', 'pdf', '', false],
      ['tela-1.png', 'image', 'Tela capturada pelo agente', true],
      ['tela-2.png', 'image', 'Tela capturada pelo agente', true],
    ]);
    expect(JSON.stringify(list)).not.toContain('/Users/ana/proj/print.png');
    expect(JSON.stringify(list)).not.toContain('.ssh');
    expect(idx.attachment(d.attachments[0].id)).toMatchObject({ kind: 'file', path: '/Users/ana/proj/print.png', type: 'image/png' });
    expect(idx.attachment(d.attachments[2].id)).toMatchObject({ kind: 'capture', type: 'image/png' });
    expect(idx.attachment('nao-existe')).toBeUndefined();
    // "De nada!" sem ferramentas não é entrega; o último pedido conta só quando o agente para.
    busy = false;
    expect((await idx.list()).map((x) => x.request)).toEqual(['Corrija o relatório de vendas']);
  });
});

describe('entregas: por sessão, blocos e anexos', () => {
  const account = '.claude';
  const turn = (tag: string, at: number, reply: string, extra: object[] = []) => [
    user(`u-${tag}`, at, `pedido ${tag}`),
    tool(`t-${tag}`, at + 1, 'Bash', { command: 'ls' }),
    ...extra,
    ...(reply ? [say(`r-${tag}`, at + 2, reply)] : []),
  ];
  const write = (lines: object[]) => {
    const path = join(tempDir().dir, 's.jsonl');
    writeFileSync(path, lines.map((l) => JSON.stringify(l)).join('\n') + '\n');
    return path;
  };
  const index = (paths: Record<string, string>, ordered: string[], onWindow?: (wide: boolean) => void, maxCaptureBytes?: number) =>
    new DeliveryIndex({
      maxCaptureBytes,
      exists: () => true,
      sessions: async (w) => {
        onWindow?.(!!w);
        // A listagem padrão devolve só as primeiras; a janela larga, todas.
        return (w ? ordered : ordered.slice(0, 30)).map((sessionId, i) => ({ account, sessionId, projectDir: 'p', lastAt: 1000 - i, size: 1, open: false }));
      },
      resolve: (_a, sid) => (paths[sid] ? { path: paths[sid], createParser: createTerminalParser } : undefined),
      isBusy: () => false,
    });
  const reply = (n: string) => `Terminei o trabalho ${n} e conferi o resultado todo.`;

  it('a sessão pedida vem mesmo fora das 30 mais recentes e do corte global; metadados mínimos se nem a lista larga a tem', async () => {
    const paths: Record<string, string> = {};
    const ordered: string[] = [];
    for (let i = 0; i < 40; i++) {
      const sid = `s${i}`;
      ordered.push(sid);
      paths[sid] = write(turn(sid, 100 + i * 10, reply(sid)));
    }
    paths.escondida = write(turn('esc', 5, reply('esc')));
    const wide: boolean[] = [];
    const idx = index(paths, ordered, (w) => wide.push(w));
    const global = await idx.list();
    expect(global.some((d) => d.sessionId === 's35')).toBe(false);
    const own = await idx.list({ account, sessionId: 's35' });
    expect(own.map((d) => [d.sessionId, d.request])).toEqual([['s35', 'pedido s35']]);
    expect(wide).toContain(true);
    expect((await idx.list({ account, sessionId: 'escondida' })).map((d) => d.request)).toEqual(['pedido esc']);
    expect(await idx.list({ account, sessionId: 'desconhecida' })).toEqual([]);
  });

  it('ids de anexo continuam valendo depois de outras listagens, globais ou de outra sessão', async () => {
    const send = tool('sf', 3, 'SendUserFile', { files: ['/Users/ana/proj/a.png'] });
    const paths = { a: write(turn('a', 0, reply('a'), [send])), b: write(turn('b', 50, reply('b'))) };
    const idx = index(paths, ['a', 'b']);
    const first = (await idx.list())[1];
    const id = first.attachments[0].id;
    await idx.list({ account, sessionId: 'b' });
    await idx.list();
    expect(idx.attachment(id)).toMatchObject({ kind: 'file', path: '/Users/ana/proj/a.png' });
    expect((await idx.list({ account, sessionId: 'a' }))[0].attachments[0].id).toBe(id);
  });

  it('resposta em vários blocos de texto: manchete, resumo e links vêm de todos; legenda mais recente vence', async () => {
    const lines = [
      user('u', 0, 'faça'),
      tool('t', 1, 'Bash', { command: 'x' }),
      tool('s1', 2, 'SendUserFile', { files: ['/Users/ana/proj/a.png'], caption: 'primeira' }),
      tool('s2', 3, 'SendUserFile', { files: ['/Users/ana/proj/a.png'], caption: 'corrigida' }),
      tool('s3', 3, 'SendUserFile', { files: ['/Users/ana/proj/a.png'] }),
      say('b1', 4, 'Tudo pronto e conferido. Veja [o PDF](/Users/ana/proj/r.pdf) com os números.', 'tool_use'),
      say('b2', 5, 'Em poucas palavras: o relatório mostra o último dia certo e o PDF está na pasta do projeto para conferir.'),
    ];
    const [d] = await index({ x: write(lines) }, ['x']).list({ account, sessionId: 'x' });
    expect(d.headline).toBe('Tudo pronto e conferido.');
    expect(d.summary).toMatch(/^Em poucas palavras/);
    expect(d.attachments.map((a) => [a.name, a.caption ?? ''])).toEqual([['a.png', 'corrigida'], ['r.pdf', '']]);
  });

  it('resposta curta com anexo é entrega; sem anexo não; pedido com erro/interrupção do omp não é', async () => {
    const send = tool('sf', 3, 'SendUserFile', { files: ['/Users/ana/proj/a.png'] });
    const idx = index({ curta: write(turn('c', 0, 'Pronto.', [send])), seca: write(turn('d', 0, 'Pronto.')) }, ['curta', 'seca']);
    expect((await idx.list({ account, sessionId: 'curta' })).map((d) => d.text)).toEqual(['Pronto.']);
    expect(await idx.list({ account, sessionId: 'seca' })).toEqual([]);
    const parser = (aborted: boolean) => ({
      push: (line: string) => {
        const j = JSON.parse(line) as { k: string };
        const at = 1;
        if (j.k === 'u') return [{ kind: 'user', id: 'u', at, text: 'faça' }];
        if (j.k === 't') return [{ kind: 'tool', id: 't', at, tool: 'bash', title: 'x' }];
        if (j.k === 'a') return [{ kind: 'assistant', id: 'a', at, text: 'Terminei a parte um e parei por aqui mesmo.' }];
        return [{ kind: 'system', id: 'm:' + (aborted ? 'int' : 'err'), at, text: 'x', level: 'warn' }];
      },
    });
    const run = (ks: string[], aborted: boolean) => parseTurns(ks.map((k) => JSON.stringify({ k })), parser(aborted) as never).last!;
    expect(run(['u', 't', 'a', 'e'], true).failed).toBe(true);
    expect(run(['u', 't', 'a', 'e'], false).failed).toBe(true);
    expect(run(['u', 't', 'e', 'a'], false).failed).toBe(false);
  });

  it('omite o PDF de Downloads fora do servidor e oferece a cópia acessível', () => {
    const copy = join(homedir(), 'projetos', 'zaplaud-imagens', 'relatorio-123.pdf');
    const text = 'Arquivo: `~/Downloads/relatorio.pdf`. [Abrir PDF](<' + copy + '>)';
    expect(linkedFiles(text, undefined, p => p === copy)).toEqual([copy]);
    expect(linkedFiles(`[PDF](${join(tempDir().dir, 'ausente.pdf')})`)).toEqual([]);
  });

  it('exists injetado decide os links relativos (Docker: não mapeável aceita)', async () => {
    const lines = turn('x', 0, 'Pronto, veja [a](telas/a.png) e [b](telas/b.png) com calma.');
    const mk = (exists: (p: string) => boolean) =>
      new DeliveryIndex({
        sessions: async () => [{ account, sessionId: 'x', projectDir: 'p', project: '/host/proj', lastAt: 1, size: 1, open: false }],
        resolve: () => ({ path: write(lines), createParser: createTerminalParser }),
        isBusy: () => false,
        exists,
      });
    expect((await mk(() => true).list())[0].attachments.map((a) => a.name)).toEqual(['a.png', 'b.png']);
    expect((await mk((p) => p.endsWith('a.png')).list())[0].attachments.map((a) => a.name)).toEqual(['a.png']);
  });

  it('o LRU de capturas guarda as entregas mais novas; as cortadas nem entram', async () => {
    const big = Buffer.alloc(300 * 1024).toString('base64');
    const paths: Record<string, string> = {};
    const ordered: string[] = [];
    for (let i = 0; i < 4; i++) {
      const sid = `c${i}`;
      ordered.push(sid);
      paths[sid] = write([...turn(sid, 100 + i * 10, reply(sid), [shot(`sh${i}`, 100 + i * 10 + 1, big)])]);
    }
    const idx = index(paths, ordered, undefined, 700 * 1024);
    const list = await idx.list();
    const newest = list[0].attachments.find((a) => a.capture)!.id;
    const oldest = list[list.length - 1].attachments.find((a) => a.capture)!.id;
    expect(idx.attachment(newest)).toBeDefined();
    expect(idx.attachment(oldest)).toBeUndefined();
  });

  it('Command Code: turno que falhou ou foi interrompido depois de texto e ferramenta não vira entrega', () => {
    const row = (id: string, fields: object) => JSON.stringify({ id, parentId: null, timestamp: '2026-01-01T00:00:00Z', ...fields });
    const before = [
      row('abc00001', { type: 'message', message: { role: 'user', content: [{ type: 'text', text: 'faça' }] } }),
      row('abc00002', { type: 'message', message: { role: 'assistant', content: [
        { type: 'text', text: 'Terminei a parte um e parei por aqui mesmo.' },
        { type: 'tool_use', id: 't1', name: 'shell_command', input: { command: 'ls' } },
      ] } }),
    ];
    for (const end of [
      row('abc00003', { type: 'message', message: { role: 'user', content: [{ type: 'text', text: 'Error: 400 falhou' }] } }),
      row('abc00003', { type: 'custom', customType: 'habblaud-notice', data: { kind: 'interrupted' } }),
    ]) {
      expect(parseTurns([...before, end], createCommandCodeTerminalParser()).last).toMatchObject({ failed: true, text: '' });
    }
  });

  it('Command Code: o plano gravado na conversa não entra na resposta nem vira entrega', () => {
    const row = (id: string, fields: object) => JSON.stringify({ id, parentId: null, timestamp: '2026-01-01T00:00:00Z', ...fields });
    const message = (id: string, role: string, content: object[]) => row(id, { type: 'message', message: { role, content } });
    const plan = row('abc00003', { type: 'custom', customType: 'habblaud-notice', data: { kind: 'plan', text: '# Plano\n\nPasso um, com bastante texto.' } });
    const before = [
      message('abc00001', 'user', [{ type: 'text', text: 'planeje' }]),
      message('abc00002', 'assistant', [{ type: 'tool_use', id: 't1', name: 'exit_plan_mode', input: {} }]),
      plan,
    ];
    const done = message('abc00005', 'assistant', [{ type: 'text', text: 'Implementei o que o plano pedia.' }]);
    const result = message('abc00004', 'user', [{ type: 'tool_result', tool_use_id: 't1', content: 'ok' }]);
    const tool = message('abc00004', 'assistant', [{ type: 'tool_use', id: 't2', name: 'shell_command', input: { command: 'ls' } }]);
    for (const middle of [result, tool]) {
      expect(parseTurns([...before, middle, done], createCommandCodeTerminalParser()).last).toMatchObject({ text: 'Implementei o que o plano pedia.' });
    }
    expect(parseTurns(before, createCommandCodeTerminalParser()).last).toMatchObject({ text: '' });
    const stopped = row('abc00006', { type: 'custom', customType: 'habblaud-notice', data: { kind: 'interrupted' } });
    expect(parseTurns([...before, stopped], createCommandCodeTerminalParser()).last).toMatchObject({ failed: true, text: '' });
  });

  it('resposta curta sem arquivo não depende de capturas; erro do omp descarta o texto parcial', () => {
    const p = {
      push: (line: string) => {
        const j = JSON.parse(line) as { k: string; id?: string };
        if (j.k === 'u') return [{ kind: 'user', id: 'u', at: 1, text: 'faça' }];
        if (j.k === 't') return [{ kind: 'tool', id: 't', at: 1, tool: 'bash', title: 'x' }];
        if (j.k === 'a') return [{ kind: 'assistant', id: `${j.id}:t0`, at: 1, text: `texto ${j.id}` }];
        return [{ kind: 'system', id: 'm1:err', at: 1, text: 'x', level: 'error' }];
      },
    };
    const lines = [{ k: 'u' }, { k: 't' }, { k: 'a', id: 'm1' }, { k: 'e' }, { k: 'a', id: 'm2' }].map((x) => JSON.stringify(x));
    const t = parseTurns(lines, p as never).last!;
    expect([t.text, t.failed]).toEqual(['texto m2', false]);
  });
});
