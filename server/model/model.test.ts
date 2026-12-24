import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import type { Activity } from '../../shared/types';
import { nameKey } from '../../shared/appearance';
import { hash32 } from '../../shared/hash';
import { NAME_POOL } from '../../shared/names';
import { setQuiet } from '../log';
import { tempDir } from '../test/fixtures';
import { NameStore } from './names';
import { CastStore } from './cast';
import { DONE_GRACE_MS, Office, OFFLINE_GRACE_MS, REPLIES_LIMIT, SNAPSHOT_RECENT, type OfficeDeps } from './office';
import { normalizeCwd, roomDisplayNames, SlotAllocator } from './rooms';

setQuiet(true);
it('replaces a completed subagent synthetic completion with an error completion', () => {
  const { office, advance, now } = makeOffice();
  office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/a', role: 'x', startedAt: now(), status: 'working', provider: 'codex' });
  office.addSub({ id: 's1:x', parentId: 'acc:1', sessionId: 's1', role: 'Explore', background: false, startedAt: now() });
  office.completeSub('s1:x');
  const id = office.get('s1:x')!.activity!.id;
  office.commit();
  advance(10);
  office.addActivity('s1:x', act('response', now(), 'respond'), true);
  office.addActivity('s1:x', { ...act('real', now(), 'done'), error: true }, true);
  expect(office.get('s1:x')!.activity).toMatchObject({ id, error: true });
  expect(office.detail('s1:x')!.history.filter((a) => a.kind === 'done')).toHaveLength(1);
  expect(office.commit().feed.find((f) => f.id === id)?.activity).toMatchObject({ id, error: true });
});


describe('SlotAllocator', () => {
  it('menor slot livre, estável enquanto a sala existe', () => {
    const s = new SlotAllocator(30_000);
    s.sync(['a', 'b', 'c'], 0);
    expect(['a', 'b', 'c'].map((id) => s.slotOf(id))).toEqual([0, 1, 2]);
    s.sync(['c', 'a', 'b'], 1);
    expect(s.slotOf('c')).toBe(2);
  });

  it('slot liberado só volta a ser usado depois do cooldown', () => {
    const s = new SlotAllocator(30_000);
    s.sync(['a', 'b'], 0);
    s.sync(['b'], 1_000);
    s.sync(['b', 'c'], 2_000);
    expect(s.slotOf('c')).toBe(2);
    s.sync(['b', 'c', 'd'], 31_000);
    expect(s.slotOf('d')).toBe(0);
  });
});

describe('salas', () => {
  it('normaliza o cwd', () => {
    expect(normalizeCwd('/a//b/')).toBe('/a/b');
    expect(normalizeCwd('/')).toBe('/');
  });

  it('desambigua basenames repetidos com o diretório pai', () => {
    const names = roomDisplayNames(
      new Map([
        ['1', '/p/empresa/applications/app'],
        ['2', '/p/outro/app'],
        ['3', '/p/habblaud'],
      ]),
    );
    expect([...names.values()]).toEqual(['applications/app', 'outro/app', 'habblaud']);
  });
});

describe('NameStore', () => {
  it('nomes únicos entre os presentes e persistidos entre reinícios', () => {
    const tmp = tempDir();
    try {
      const file = join(tmp.dir, 'dados', 'names.json');
      const a = new NameStore(file);
      const used = new Set<string>();
      const first = a.assign('sess-1', used);
      used.add(first.name);
      const second = a.assign('sess-2', used);
      expect(second.name).not.toBe(first.name);
      expect(NAME_POOL.some((p) => p.name === first.name && p.look === first.look)).toBe(true);
      a.flush();
      expect(JSON.parse(readFileSync(file, 'utf8')).names['sess-1'].name).toBe(first.name);

      const b = new NameStore(file);
      b.load();
      expect(b.assign('sess-1', new Set()).name).toBe(first.name);
      // Se o nome persistido colidir com alguém presente, escolhe outro.
      expect(b.assign('sess-1', new Set([first.name])).name).not.toBe(first.name);
    } finally {
      tmp.cleanup();
    }
  });
});

describe('NameStore: cutover do elenco', () => {
  it('deixa de gravar rooms depois da migração', () => {
    const tmp = tempDir();
    try {
      const file = join(tmp.dir, 'names.json');
      writeFileSync(file, JSON.stringify({ version: 1, names: {}, rooms: { '/a': { name: 'Ana', look: 'f', seed: 1, at: Date.now() } } }));
      const names = new NameStore(file);
      names.load();
      names.flush();
      expect(JSON.parse(readFileSync(file, 'utf8')).rooms).toBeUndefined();
    } finally {
      tmp.cleanup();
    }
  });
});

function makeOffice(names = new NameStore(null), cast = new CastStore(null), extra: Partial<OfficeDeps> = {}) {
  let clock = 1_000_000;
  const office = new Office({
    names,
    cast,
    version: 't',
    startedAt: clock,
    accounts: (s) => [{ id: 'acc', short: 'C', name: 'Conta C', color: '#f08a3c', configDir: '/x', sessions: s.get('acc') ?? 0, usageStatus: 'disabled' }],
    sources: () => [],
    accountName: () => 'Conta C',
    now: () => clock,
    ...extra,
  });
  return { office, names, advance: (ms: number) => (clock += ms), now: () => clock };
}

const act = (id: string, at: number, kind: Activity['kind'] = 'read'): Activity => ({ id, at, kind, icon: '📖', text: 'Lendo x' });

describe('Office', () => {
  it('usa títulos somente quando ligado, preservando ids e priorizando apelidos', () => {
    for (const enabled of [false, true]) {
      let alias: string | undefined;
      const { office, now } = makeOffice(undefined, undefined, { roomTitles: enabled, roomAlias: () => alias });
      office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/loja/', role: 'x', startedAt: now(), status: 'working' });
      const title = (value?: string) => office.applyTranscript('acc:1', { title: value, tasks: [], stats: office.get('acc:1')!.stats });
      expect(office.roomName('/p/loja')).toBe('loja');
      title('  Carrinho   de compras  ');
      expect(office.roomName('/p/loja')).toBe(enabled ? 'Carrinho de compras' : 'loja');
      expect(office.commit().snapshot.rooms[0]).toMatchObject({ id: '/p/loja', path: '/p/loja' });
      expect(office.get('acc:1')!.roomId).toBe('/p/loja');
      alias = 'Minha loja';
      office.refreshRoomNames();
      expect(office.roomName('/p/loja')).toBe('Minha loja');
      alias = undefined;
      office.refreshRoomNames();
      expect(office.roomName('/p/loja')).toBe(enabled ? 'Carrinho de compras' : 'loja');
      office.switchSession('acc:1', 's2');
      expect(office.roomName('/p/loja')).toBe('loja');
    }
  });

  it('atualiza títulos ao mover e remover agentes, e limita títulos longos', () => {
    const { office, now, advance } = makeOffice(undefined, undefined, { roomTitles: true });
    for (const [id, cwd] of [['a', '/p/a'], ['b', '/p/b']]) {
      office.addMain({ id, account: 'acc', sessionId: id, cwd, role: 'x', startedAt: now(), status: 'working' });
      office.applyTranscript(id, { title: id === 'a' ? 'x'.repeat(50) : 'Outro', tasks: [], stats: office.get(id)!.stats });
    }
    expect(office.roomName('/p/a')).toBe(`${'x'.repeat(39)}…`);
    office.moveMain('a', '/p/b');
    expect(office.roomName('/p/b')).toBe(`${'x'.repeat(39)}…`);
    office.closeMain('a');
    advance(OFFLINE_GRACE_MS);
    office.tick();
    expect(office.roomName('/p/b')).toBe('Outro');
  });

  function brokenOffice() {
    const flag = { broken: true };
    const clock = 1_000_000;
    const office = new Office({
      names: new NameStore(null),
      version: 't',
      startedAt: clock,
      accounts: (s) => [{ id: 'acc', short: 'C', name: 'Conta C', color: '#f08a3c', configDir: '/x', sessions: s.get('acc') ?? 0, usageStatus: 'disabled' }],
      sources: () => [],
      accountName: () => 'Conta C',
      now: () => clock,
      permissions: () => {
        if (flag.broken) throw new Error('falhou');
        return new Map();
      },
    });
    return { office, flag, now: () => clock };
  }

  it('commit() que falha preserva tudo e o seguinte recupera', () => {
    const { office, flag, now } = brokenOffice();
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/loja/', role: 'Agente principal', startedAt: now(), status: 'working' });
    office.addActivity('acc:1', act('a1', now()), true);
    expect(() => office.commit()).toThrow('falhou');
    flag.broken = false;
    const r = office.commit();
    expect(r.changed).toBe(true);
    expect(r.feed.map((f) => f.id)).toContain('a1');
    expect(r.notices.some((n) => n.text.includes('Nova sala'))).toBe(true);
    expect(r.snapshot.rev).toBe(1);
    const again = office.commit();
    expect(again.changed).toBe(false);
    expect(again.snapshot).toBe(r.snapshot);
  });

  it('dois commits com falha seguidos não acumulam revisão', () => {
    const { office, flag, now } = brokenOffice();
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/loja/', role: 'Agente principal', startedAt: now(), status: 'working' });
    expect(() => office.commit()).toThrow();
    expect(() => office.commit()).toThrow();
    flag.broken = false;
    expect(office.commit().snapshot.rev).toBe(1);
  });

  it('avisos com dedupe de 10 s e feed em lote', () => {
    const { office, advance, now } = makeOffice();
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/loja/', role: 'Agente principal', startedAt: now(), status: 'working' });
    const name = office.get('acc:1')!.name;
    office.addActivity('acc:1', act('a1', now()), true);
    let r = office.commit();
    expect(r.changed).toBe(true);
    expect(r.notices.map((n) => n.text)).toEqual(['🏗️ Nova sala: loja', `👋 ${name} chegou em loja (Conta C)`]);
    expect(r.feed.map((f) => f.id)).toEqual(['a1']);
    expect(r.snapshot.accounts[0].sessions).toBe(1);
    office.setStatus('acc:1', 'waiting', 'aprovar uma permissão');
    office.setStatus('acc:1', 'working');
    office.setStatus('acc:1', 'waiting', 'aprovar uma permissão');
    r = office.commit();
    // Dentro dos 10 s a borda repetida sai marcada como `repeat` (a web ignora; o Zaplaud usa).
    expect(r.notices.filter((n) => n.level === 'alert').map((n) => !!n.repeat)).toEqual([false, true]);
    advance(11_000);
    office.setStatus('acc:1', 'working');
    office.setStatus('acc:1', 'waiting', 'aprovar uma permissão');
    expect(office.commit().notices.filter((n) => n.level === 'alert' && !n.repeat)).toHaveLength(1);
    advance(5_000);
    office.setStatus('acc:1', 'working');
    advance(42_000);
    office.addActivity('acc:1', { id: 'r1', at: now(), kind: 'respond', finalReply: true, icon: '💬', text: 'Escrevendo a resposta', detail: '## Feito\n\n**Pronto.** O deploy terminou sem erros e o `site` já responde.\n\n- detalhe' }, true);
    office.setStatus('acc:1', 'idle');
    const done = office.commit().notices.find((n) => n.kind === 'done');
    // O turno conta desde o primeiro "working"; esperar por você faz parte dele.
    expect(done).toMatchObject({ agentId: 'acc:1', kind: 'done', durationMs: 58_000, excerpt: 'Pronto. O deploy terminou sem erros e o site já responde.' });
    expect(done?.interrupted).toBeUndefined();
    office.noticePermission('acc:1', 'rm -rf build', 'permission', 'p1');
    expect(office.commit().notices).toEqual([expect.objectContaining({ kind: 'wait', wait: 'permission', reason: 'rm -rf build', requestId: 'p1' })]);
  });

  it('omp parado antes do transcript: só avisa a resposta confirmada, nunca o comentário intermediário', () => {
    const { office, now, advance } = makeOffice();
    const id = 'omp:1';
    office.addMain({ id, provider: 'omp', account: 'acc', sessionId: 's1', cwd: '/p', role: 'principal', startedAt: now(), status: 'working' });
    office.addActivity(id, { id: 'c', at: now(), kind: 'respond', icon: '', text: '', detail: 'Vou conferir.' }, true);
    advance(1000);
    office.setStatus(id, 'idle');
    expect(office.commit().notices.filter(n => n.kind === 'done')).toEqual([]);
    office.addActivity(id, { id: 'f', at: now(), kind: 'done', icon: '', text: '', detail: 'O valor é 42.' }, true);
    expect(office.commit().notices.filter(n => n.kind === 'done').map(n => n.excerpt)).toEqual(['O valor é 42.']);
  });

  it('pedido de permissão não some atrás do "precisa de você" e pedidos distintos avisam os dois', () => {
    const { office, advance, now } = makeOffice();
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/loja/', role: 'Agente principal', startedAt: now(), status: 'working' });
    office.commit();
    advance(1_000);
    office.setStatus('acc:1', 'waiting', 'responder no terminal');
    office.noticePermission('acc:1', 'npm publish', 'permission', 'p1');
    office.noticePermission('acc:1', 'git push', 'permission', 'p2');
    office.noticePermission('acc:1', 'git push', 'permission', 'p2');
    expect(office.commit().notices.map((n) => n.wait)).toEqual(['terminal', 'permission', 'permission']);
    // Depois do pedido tipado, o "precisa de você" genérico do mesmo agente fica calado.
    office.setStatus('acc:1', 'working');
    office.setStatus('acc:1', 'waiting', 'responder no terminal');
    expect(office.commit().notices).toEqual([]);
  });

  it('feed traz a conta do agente; snapshot leva só as últimas atividades (histórico completo no detalhe)', () => {
    const { office, advance, now } = makeOffice();
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/a', role: 'x', startedAt: now(), status: 'working' });
    for (let i = 0; i < 20; i++) {
      advance(1_000);
      office.addActivity('acc:1', act(`a${i}`, now()), true);
    }
    const r = office.commit();
    expect(r.feed.every((f) => f.account === 'acc')).toBe(true);
    const snap = r.snapshot.agents[0];
    expect(snap.recent.map((a) => a.id)).toEqual(Array.from({ length: SNAPSHOT_RECENT }, (_, i) => `a${20 - SNAPSHOT_RECENT + i}`));
    expect(snap.activity?.id).toBe('a19');
    expect(office.detail('acc:1')!.history).toHaveLength(20);
    // Atividades antigas (começo do transcript) entram só no histórico, em ordem e sem duplicar.
    office.mergeHistory('acc:1', [act('velha-1', 10), act('velha-2', 20), act('a0', now())]);
    const h = office.detail('acc:1')!.history;
    expect(h.slice(0, 3).map((a) => a.id)).toEqual(['velha-1', 'velha-2', 'a0']);
    expect(h).toHaveLength(22);
    expect(office.commit().feed).toEqual([]);
  });

  it('replies: hora das respostas em texto do principal, sem repetir a releitura e no máximo REPLIES_LIMIT', () => {
    const { office, advance, now } = makeOffice();
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/a', role: 'x', startedAt: now(), status: 'working' });
    office.addActivity('acc:1', act('r1', now(), 'respond'), true);
    office.addActivity('acc:1', act('t1', now()), true);
    advance(1_000);
    office.addActivity('acc:1', act('r2', now(), 'respond'), true);
    office.addActivity('acc:1', act('r2', now(), 'respond'), true);
    expect(office.commit().snapshot.agents[0].replies).toEqual([now() - 1_000, now()]);
    for (let i = 0; i < REPLIES_LIMIT + 5; i++) { advance(1); office.addActivity('acc:1', act(`m${i}`, now(), 'respond'), true); }
    const replies = office.commit().snapshot.agents[0].replies!;
    expect(replies).toHaveLength(REPLIES_LIMIT);
    expect(replies.at(-1)).toBe(now());
  });

  it('releitura do transcript com mais de 30 atividades não duplica o histórico, não mexe na atividade atual e não refaz o feed', () => {
    const { office, advance, now } = makeOffice();
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/a', role: 'x', startedAt: now(), status: 'working' });
    const acts: Activity[] = [];
    for (let i = 0; i < 100; i++) {
      advance(1_000);
      acts.push(act(`a${i}`, now()));
      office.addActivity('acc:1', acts[i], true);
    }
    office.commit();
    const before = office.detail('acc:1')!.history.map((a) => a.id);
    expect(before).toHaveLength(100);
    for (const a of acts) office.addActivity('acc:1', a, false, { feed: false });
    expect(office.detail('acc:1')!.history.map((a) => a.id)).toEqual(before);
    const r = office.commit();
    expect(r.feed).toEqual([]);
    expect(r.snapshot.agents[0].activity?.id).toBe('a99');
    // O dedupe não pode engolir atividade nova.
    advance(1_000);
    office.addActivity('acc:1', act('a100', now()), true);
    const h = office.detail('acc:1')!.history.map((a) => a.id);
    expect(h).toHaveLength(101);
    expect(h[100]).toBe('a100');
  });

  it('releitura de um transcript maior que o histórico (250 atividades) mantém as 200 mais novas, em ordem e sem cópias', () => {
    const { office, advance, now } = makeOffice();
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/a', role: 'x', startedAt: now(), status: 'working' });
    const acts: Activity[] = [];
    for (let i = 0; i < 250; i++) {
      advance(1_000);
      acts.push(act(`b${i}`, now()));
      office.addActivity('acc:1', acts[i], true);
    }
    for (const a of acts) office.addActivity('acc:1', a, false, { feed: false });
    expect(office.detail('acc:1')!.history.map((a) => a.id)).toEqual(Array.from({ length: 200 }, (_, i) => `b${50 + i}`));
  });

  it('boot com o agente esperando você: balão "Precisa de você" sem aviso nem feed', () => {
    const { office, now } = makeOffice();
    office.beginBoot();
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/a', role: 'x', startedAt: now(), status: 'waiting', waitingFor: 'responder uma pergunta' });
    office.addActivity('acc:1', { ...act('w1', now()), kind: 'delegate', text: 'Orquestrando um workflow' }, true);
    office.endBoot();
    const r = office.commit();
    expect(r.snapshot.agents[0].activity).toMatchObject({ kind: 'wait', text: 'Precisa de você: responder uma pergunta' });
    expect(r.notices).toEqual([]);
    // O feed do boot vai para quem conectar (recentFeed), sem a espera sintetizada.
    expect(office.recentFeed(10).map((f) => f.id)).toEqual(['w1']);
    // Respondeu: volta a mostrar o que fazia.
    office.setStatus('acc:1', 'working');
    expect(office.get('acc:1')!.activity?.id).toBe('w1');
  });

  it('boot contado: várias fontes bootando, o escritório só fica pronto quando a última termina', () => {
    const { office, advance, now } = makeOffice();
    expect(office.isBooting()).toBe(false);
    office.beginBoot(); // fonte A (ex.: Claude Code)
    office.beginBoot(); // fonte B (ex.: Codex, assíncrona)
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/a', role: 'x', startedAt: now(), status: 'working' });
    office.addActivity('acc:1', act('a-late', now() - 1_000), true);
    office.endBoot(); // A terminou, B ainda não
    expect(office.isBooting()).toBe(true);
    // Ainda bootando: nada de avisos nem de feed ao vivo; o que chega entra no feed do boot.
    office.addMain({ id: '.codex:t1', provider: 'codex', account: '.codex', sessionId: 't1', cwd: '/p/a', role: 'x', startedAt: now(), status: 'waiting', waitingFor: 'aprovar um comando' });
    office.addActivity('.codex:t1', act('b-early', now() - 5_000), true);
    let r = office.commit();
    expect(r.notices).toEqual([]);
    expect(r.feed).toEqual([]);
    expect(office.recentFeed(10)).toEqual([]);
    office.endBoot(); // B terminou: pronto
    expect(office.isBooting()).toBe(false);
    // O feed das duas fontes sai em ordem cronológica; quem espera ganha o balão (sem aviso).
    expect(office.recentFeed(10).map((f) => f.id)).toEqual(['b-early', 'a-late']);
    r = office.commit();
    expect(r.notices).toEqual([]);
    expect(r.snapshot.agents.find((a) => a.id === '.codex:t1')?.activity).toMatchObject({ kind: 'wait' });
    expect(r.snapshot.agents.find((a) => a.id === '.codex:t1')?.provider).toBe('codex');
    expect(r.snapshot.agents.find((a) => a.id === 'acc:1')).not.toHaveProperty('provider');
    // endBoot a mais é ignorado (não deixa o contador negativo).
    office.endBoot();
    office.beginBoot();
    expect(office.isBooting()).toBe(true);
    office.endBoot();
    expect(office.isBooting()).toBe(false);
    // Depois do boot, avisos voltam.
    advance(1_000);
    office.setStatus('acc:1', 'waiting', 'aprovar uma permissão');
    expect(office.commit().notices.length).toBeGreaterThan(0);
  });

  it('subagente herda a ferramenta do principal', () => {
    const { office, now } = makeOffice();
    office.addMain({ id: '.codex:t1', provider: 'codex', account: '.codex', sessionId: 't1', cwd: '/p/a', role: 'x', startedAt: now(), status: 'working' });
    expect(office.addSub({ id: '.codex:t2', parentId: '.codex:t1', sessionId: 't2', role: 'worker', background: false, startedAt: now() })).toBe(true);
    expect(office.get('.codex:t2')).toMatchObject({ provider: 'codex', account: '.codex', parentId: '.codex:t1' });
    // 'claude' explícito fica ausente (ausente = 'claude').
    office.addMain({ id: 'acc:9', provider: 'claude', account: 'acc', sessionId: 's9', cwd: '/p/a', role: 'x', startedAt: now(), status: 'working' });
    expect(office.get('acc:9')).not.toHaveProperty('provider');
  });

  it('rev só muda quando algo mudou', () => {
    const { office } = makeOffice();
    const r1 = office.commit();
    const r2 = office.commit();
    expect(r2.changed).toBe(false);
    expect(r2.snapshot.rev).toBe(r1.snapshot.rev);
  });

  it('"Concluiu" do transcript substitui o sintetizado pela mudança de status', () => {
    const { office, advance, now } = makeOffice();
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/a', role: 'x', startedAt: now(), status: 'working' });
    office.addActivity('acc:1', act('a1', now()), true);
    advance(30_000);
    office.setStatus('acc:1', 'idle');
    const synth = office.get('acc:1')!.activity!;
    expect(synth).toMatchObject({ kind: 'done', durationMs: 30_000 });
    office.addActivity('acc:1', { ...act('real', now(), 'done'), text: 'Concluiu em 29s', durationMs: 29_000 }, true);
    const a = office.get('acc:1')!;
    expect(a.activity).toMatchObject({ id: synth.id, text: 'Concluiu em 29s' });
    expect(a.recent.filter((x) => x.kind === 'done')).toHaveLength(1);
  });

  it('ocupado com o balão ainda em "Concluiu" antigo: mostra que acompanha os subagentes (fora do feed)', () => {
    const { office, advance, now } = makeOffice();
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/a', role: 'x', startedAt: now(), status: 'working' });
    office.addActivity('acc:1', { ...act('fim', now(), 'done'), text: 'Concluiu em 3s' }, true);
    office.commit();
    office.fillWorkingActivity('acc:1');
    expect(office.get('acc:1')!.activity!.id).toBe('fim');
    advance(20_000);
    office.addSub({ id: 's1:x', parentId: 'acc:1', sessionId: 's1', role: 'Workflow', background: false, startedAt: now() });
    office.fillWorkingActivity('acc:1');
    expect(office.get('acc:1')!.activity).toMatchObject({ kind: 'delegate', text: 'Acompanhando os subagentes' });
    expect(office.commit().feed).toEqual([]);
  });

  it('comando em primeiro plano pendente: o preenchimento "Pensando…" não cobre a espera pelo comando', () => {
    const { office, advance, now } = makeOffice();
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/a', role: 'x', startedAt: now(), status: 'working' });
    office.addActivity('acc:1', { ...act('fim', now(), 'done'), text: 'Concluiu em 3s' }, true);
    office.setShells('acc:1', [{ id: 'fg', label: 'Instalar as dependências', startedAt: now(), background: false, kind: 'shell' }]);
    advance(20_000);
    office.fillWorkingActivity('acc:1');
    expect(office.get('acc:1')!.activity!.id).toBe('fim');
    office.setShells('acc:1', []);
    expect(office.get('acc:1')!.shells).toBeUndefined();
    office.fillWorkingActivity('acc:1');
    expect(office.get('acc:1')!.activity!.text).toBe('Pensando…');
  });

  it('status shell: balão "Esperando o shell" no lugar do "Concluiu", aviso no máximo a cada 10 min; ShellDone com aviso', () => {
    const { office, advance, now } = makeOffice();
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/loja', role: 'x', startedAt: now(), status: 'working' });
    const name = office.get('acc:1')!.name;
    office.commit();
    const job = { id: 'b1', label: 'Build de produção', command: 'npm run build', startedAt: now(), background: true, kind: 'shell' as const };
    office.setShells('acc:1', [job, { ...job, id: 'b2', label: 'Migração', startedAt: now() + 5 }]);
    advance(1_000);
    office.setStatus('acc:1', 'shell');
    office.fillShellActivity('acc:1');
    expect(office.get('acc:1')!.activity).toMatchObject({ text: 'Esperando 2 shells: Build de produção', detail: 'npm run build', tool: 'ShellWait' });
    // O "Concluiu" do transcript chega depois: o balão continua na espera.
    advance(500);
    office.addActivity('acc:1', { ...act('fim', now(), 'done'), text: 'Concluiu em 3s' }, true);
    office.fillShellActivity('acc:1');
    expect(office.get('acc:1')!.activity!.tool).toBe('ShellWait');
    let r = office.commit();
    expect(r.notices.map((n) => n.text)).toEqual([`⏳ ${name} está esperando o shell em loja: Build de produção`]);
    expect(r.feed.map((f) => f.activity.text)).toEqual(['Esperando 2 shells: Build de produção', 'Concluiu em 3s']);
    expect(r.notices.some((n) => n.text.includes('concluiu'))).toBe(false);
    // Volta a trabalhar e a esperar dentro de 10 min: sem aviso repetido.
    office.setStatus('acc:1', 'working');
    advance(60_000);
    office.setStatus('acc:1', 'shell');
    expect(office.commit().notices).toEqual([]);
    // Fim de um dos shells.
    office.shellDone('acc:1', job, 'ok', now() + 1_000);
    r = office.commit();
    expect(r.snapshot.agents[0].activity).toMatchObject({ tool: 'ShellDone', text: 'Shell terminou: Build de produção (1min 3s)' });
    expect(r.notices.map((n) => [n.level, n.text])).toEqual([['success', `✅ ${name}: shell terminou em loja — Build de produção`]]);
    // Releitura não duplica; outro shell no mesmo segundo ainda avisa.
    office.shellDone('acc:1', job, 'ok', now() + 1_000);
    office.shellDone('acc:1', { ...job, id: 'b2', label: 'Migração' }, 'failed', now() + 1_000);
    r = office.commit();
    expect(r.notices.map((n) => [n.level, n.text])).toEqual([['warn', `❌ ${name}: shell falhou em loja — Migração`]]);
    expect(office.detail('acc:1')!.history.filter((a) => a.tool === 'ShellDone')).toHaveLength(2);
  });

  it('subagente: concluir ou fechar a sessão limpa os shells', () => {
    const { office, now } = makeOffice();
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/a', role: 'x', startedAt: now(), status: 'working' });
    office.addSub({ id: 's1:x', parentId: 'acc:1', sessionId: 's1', role: 'Explore', background: false, startedAt: now() });
    const job = { id: 'fg', label: 'x', startedAt: now(), background: false, kind: 'shell' as const };
    office.setShells('acc:1', [job]);
    office.setShells('s1:x', [job]);
    office.completeSub('s1:x');
    expect(office.get('s1:x')!.shells).toBeUndefined();
    office.setShells('s1:x', [job]);
    expect(office.get('s1:x')!.shells).toBeUndefined();
    office.closeMain('acc:1');
    expect(office.get('acc:1')!.shells).toBeUndefined();
  });

  it('applyTranscript publica e remove o contexto do próprio subagente', () => {
    const { office, now } = makeOffice();
    office.addMain({ id: 'acc:1', provider: 'omp', account: 'acc', sessionId: 's1', cwd: '/p/a', role: 'x', startedAt: now(), status: 'working' });
    office.addSub({ id: 's1:x', parentId: 'acc:1', sessionId: 's1', role: 'Worker', background: false, startedAt: now() });
    const snapshot = () => office.commit().snapshot.agents.find((a) => a.id === 's1:x');
    const summary = { tasks: [], stats: office.get('s1:x')!.stats };
    const context = { tokens: 120_000, window: 200_000 };
    office.applyTranscript('s1:x', { ...summary, context });
    expect(snapshot()).toMatchObject({ kind: 'sub', context });
    expect(office.get('acc:1')?.context).toBeUndefined();
    office.applyTranscript('s1:x', summary);
    expect(snapshot()?.context).toBeUndefined();
  });

  it('subagente concluído fica 25 s; principal offline fica 20 s e leva a sala junto', () => {
    const { office, advance, now } = makeOffice();
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/a', role: 'x', startedAt: now(), status: 'working' });
    office.addSub({ id: 's1:x', parentId: 'acc:1', sessionId: 's1', role: 'Explore', title: 'Mapear', background: false, startedAt: now() });
    office.addSub({ id: 's1:y', parentId: 'acc:1', sessionId: 's1', role: 'Plan', background: true, startedAt: now() });
    office.completeSub('s1:x');
    expect(office.commit().notices.at(-1)?.text).toMatch(/entregou “Mapear” para/);
    advance(DONE_GRACE_MS + 1);
    office.tick();
    expect(office.has('s1:x')).toBe(false);
    office.closeMain('acc:1');
    expect(office.get('s1:y')!.status).toBe('done');
    advance(OFFLINE_GRACE_MS + 1);
    office.tick();
    const snap = office.commit().snapshot;
    expect(snap.agents).toEqual([]);
    expect(snap.rooms).toEqual([]);
  });

  it('demo misturado: salas no mesmo alocador, contas próprias e liga/desliga', () => {
    const { office, now } = makeOffice();
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/real', role: 'x', startedAt: now(), status: 'idle' });
    office.setDemo(true);
    const snap = office.commit().snapshot;
    expect(snap.meta.demo).toBe(true);
    const slots = snap.rooms.map((r) => r.slot);
    expect(new Set(slots).size).toBe(slots.length);
    expect(snap.rooms.find((r) => r.id === '/p/real')!.slot).toBe(0);
    expect(snap.agents.some((a) => a.id.startsWith('demo:'))).toBe(true);
    expect(snap.accounts.map((a) => a.short)).toEqual(['C', 'X', 'Y', 'Z', 'W']);
    const demoAgent = snap.agents.find((a) => a.id.startsWith('demo:'))!;
    expect(office.detail(demoAgent.id)?.agent.id).toBe(demoAgent.id);
    office.setDemo(false);
    const off = office.commit().snapshot;
    expect(off.meta.demo).toBe(false);
    expect(off.agents.map((a) => a.id)).toEqual(['acc:1']);
  });

  it('meta.terminal: só com o terminal ligado', () => {
    expect(makeOffice().office.commit().snapshot.meta.terminal).toBe(false);
    const deps = { names: new NameStore(null), version: 't', startedAt: 0, accounts: () => [], sources: () => [], accountName: () => undefined };
    expect(new Office({ ...deps, terminal: true }).commit().snapshot.meta.terminal).toBe(true);
    expect(new Office({ ...deps, terminal: false }).commit().snapshot.meta.terminal).toBe(false);
  });

  it('canMessage: só principais presentes que o registro de mensagens vê conectados; meta.messages com o recurso ligado', () => {
    const reach = new Set<string>();
    const deps = { names: new NameStore(null), version: 't', startedAt: 0, accounts: () => [], sources: () => [], accountName: () => undefined };
    const office = new Office({ ...deps, messages: () => reach });
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/a', role: 'Agente principal', startedAt: 0, status: 'idle' });
    office.addMain({ id: 'acc:2', account: 'acc', sessionId: 's2', cwd: '/p/a', role: 'Agente principal', startedAt: 0, status: 'working' });
    office.addSub({ id: 's1:sub', parentId: 'acc:1', sessionId: 's1', role: 'Explore', background: false, startedAt: 0 });
    reach.add('acc:1').add('s1:sub');
    office.markDirty();
    const snap = office.commit().snapshot;
    expect(snap.meta.messages).toBe(true);
    expect(snap.agents.filter((a) => a.canMessage).map((a) => a.id)).toEqual(['acc:1']);
    // Quem encerrou a sessão não recebe, mesmo que o registro ainda não tenha notado.
    office.closeMain('acc:1');
    expect(office.commit().snapshot.agents.filter((a) => a.canMessage)).toEqual([]);
    // Sem o registro (recurso desligado): meta.messages falso e os principais do demo também não recebem.
    const off = new Office(deps);
    off.setDemo(true);
    const offSnap = off.commit().snapshot;
    expect(offSnap.meta.messages).toBe(false);
    expect(offSnap.agents.some((a) => a.canMessage)).toBe(false);
    const on = new Office({ ...deps, messages: () => new Set() });
    on.setDemo(true);
    expect(on.commit().snapshot.agents.filter((a) => a.canMessage).every((a) => a.kind === 'main' && a.id.startsWith('demo:'))).toBe(true);
    expect(on.commit().snapshot.agents.some((a) => a.canMessage)).toBe(true);
  });
});

describe('Office: elenco', () => {
  const main = (id: string, sessionId: string, cwd: string, now: number) =>
    ({ id, account: 'acc', sessionId, cwd, role: 'Agente principal', startedAt: now, status: 'working' }) as const;
  const ana = { id: 'ana', name: 'Ana', look: 'f', seed: 42, kind: 'main' } as const;

  it('reserva nome, sorteia e avisa quando o membro está ocupado, em qualquer sala', () => {
    const { office, now } = makeOffice();
    expect(office.cast.put({ ...ana })).toBe(true);
    office.addMain({ ...main('a', 's1', '/p/api', now()), cast: 'ana' });
    office.addMain({ ...main('b', 's2', '/p/web', now()), cast: 'ana' });
    expect(office.get('a')).toMatchObject({ cast: 'ana', name: 'Ana' });
    expect(office.get('b')?.name).not.toBe('Ana');
    expect(office.commit().notices.map((n) => n.text).some((n) => n.includes('está ocupado'))).toBe(true);
  });

  it('"Novo" (novo-…): nome sorteado, sem visual de membro, mas o id fica para dispensar; id desconhecido comum não', () => {
    const { office, now } = makeOffice();
    office.addMain({ ...main('a', 's1', '/p/api', now()), cast: 'novo-1a2b3c4d' });
    office.addMain({ ...main('b', 's2', '/p/api', now()), cast: 'sumiu' });
    expect(office.get('a')).toMatchObject({ cast: 'novo-1a2b3c4d' });
    expect(office.get('a')?.name).toBeTruthy();
    expect(office.get('a')?.parts).toBeUndefined();
    expect(office.get('b')?.cast).toBeUndefined();
    office.requestCast('b', 'novo-99999999');
    expect(office.get('b')?.cast).toBe('novo-99999999');
    office.requestCast('b', 'novo-88888888');
    expect(office.get('b')?.cast).toBe('novo-88888888');
    // Trocar de pasta ou de sessão não pode apagar o id: sem ele o Dispensar some.
    office.moveMain('a', '/tmp');
    office.switchSession('a', 's3');
    expect(office.get('a')?.cast).toBe('novo-1a2b3c4d');
  });

  it('last guarda a sessão mais recente por último, mesmo quando a sala já existia', () => {
    const { office, now } = makeOffice();
    office.cast.put({ ...ana, last: { '/p/api': 'old-api', '/p/web': 'old-web' } });
    office.addMain({ ...main('a', 's1', '/p/api', now()), cast: 'ana' });
    expect(Object.entries(office.cast.get('ana')!.last!)).toEqual([['/p/web', 'old-web'], ['/p/api', 's1']]);
  });

  it('last guarda o CLI da conversa por sala e o apaga quando a sala volta para outro', () => {
    const { office, now } = makeOffice();
    office.cast.put({ ...ana });
    office.addMain({ ...main('commandcode:s1', 's1', '/p/api', now()), provider: 'commandcode', cast: 'ana' });
    expect(office.cast.get('ana')!.lastRuntime).toEqual({ '/p/api': 'commandcode' });
    office.closeMain('commandcode:s1');
    office.addMain({ ...main('b', 's2', '/p/api', now()), cast: 'ana' });
    expect(office.cast.get('ana')).toMatchObject({ last: { '/p/api': 's2' } });
    expect(office.cast.get('ana')!.lastRuntime).toBeUndefined();
  });

  it('une a sala do Claude à do Codex e mantém a aparência da sessão vinculada após reiniciar', () => {
    const cast = new CastStore(null);
    cast.put({ ...ana, seed: 77, parts: { hairStyle: 'bob' } });
    const before = makeOffice(new NameStore(null), cast);
    before.office.addMain({ ...main('a', 's1', '\\\\?\\c:\\repo', before.now()), cast: 'ana' });
    before.office.addMain({ ...main('b', 's2', 'file:///C:/repo', before.now()), provider: 'codex' });
    expect(before.office.get('a')?.roomId).toBe('C:\\repo');
    expect(before.office.get('b')?.roomId).toBe('C:\\repo');

    const after = makeOffice(new NameStore(null), cast);
    after.office.addMain(main('a', 's1', 'C:\\outra', after.now()));
    expect(after.office.get('a')).toMatchObject({ cast: 'ana', name: ana.name, seed: 77, parts: { hairStyle: 'bob' } });
  });

  it('cria a partir do agente: o nome dele não conflita e ele já veste o personagem', () => {
    const { office, now } = makeOffice();
    office.addMain(main('a', 's1', '/p/api', now()));
    office.addMain(main('b', 's2', '/p/api', now()));
    const nome = office.get('a')!.name;
    const membro = { id: 'x', name: nome, look: 'f', seed: 1, kind: 'main' } as const;
    // Sem `from`, o agente que usa o nome bloqueia; com `from` de outro agente também.
    expect(office.putCast({ ...membro })).toBe('conflict');
    expect(office.putCast({ ...membro }, 'b')).toBe('conflict');
    expect(office.putCast({ ...membro }, 'a')).toBe('ok');
    expect(office.get('a')).toMatchObject({ cast: 'x', name: nome });
    expect(office.cast.binding('s1')).toBe('x');
  });

  it('sessão sem personagem pedido nem vínculo sorteia, mesmo havendo membro livre', () => {
    const { office, now } = makeOffice();
    office.cast.put({ ...ana });
    office.addMain(main('a', 's1', '/p/api', now()));
    expect(office.get('a')?.cast).toBeUndefined();
  });

  it('mantém o vínculo no clear e ao mudar de sala', () => {
    const { office, now } = makeOffice();
    office.cast.put({ ...ana });
    office.addMain({ ...main('a', 's1', '/p/api', now()), cast: 'ana' });
    office.switchSession('a', 's2');
    expect(office.cast.binding('s2')).toBe('ana');
    office.moveMain('a', '/p/web');
    expect(office.get('a')?.cast).toBe('ana');
  });

  it('reaplica o vínculo após reiniciar o escritório', () => {
    const tmp = tempDir();
    try {
      const file = join(tmp.dir, 'cast.json');
      const cast = new CastStore(file);
      const first = makeOffice(new NameStore(null), cast);
      cast.put({ ...ana });
      first.office.addMain({ ...main('a', 's1', '/p/api', first.now()), cast: 'ana' });
      first.office.switchSession('a', 's2');
      cast.flush();
      const reopened = new CastStore(file);
      reopened.load();
      const second = makeOffice(new NameStore(null), reopened);
      second.office.addMain(main('b', 's2', '/p/api', second.now()));
      expect(second.office.get('b')).toMatchObject({ cast: 'ana', name: 'Ana' });
      reopened.flush();
    } finally { tmp.cleanup(); }
  });

  it('associa advisor e um reviewer livre por vez', () => {
    const { office, now } = makeOffice();
    office.cast.put({ id: 'advisor', name: 'Iara', look: 'f', seed: 3, kind: 'advisor' });
    office.cast.put({ id: 'reviewer', name: 'Revisor', look: 'm', seed: 4, kind: 'sub', match: ['reviewer'] });
    office.addMain(main('a', 's1', '/p/api', now()));
    office.addSub({ id: 'advisor-1', parentId: 'a', sessionId: 's1', role: '__advisor', background: false, startedAt: now() });
    for (const id of ['r1', 'r2']) office.addSub({ id, parentId: 'a', sessionId: 's1', role: id, agentType: 'reviewer', background: false, startedAt: now() });
    expect(office.get('advisor-1')?.cast).toBe('advisor');
    expect(office.get('r1')?.cast).toBe('reviewer');
    expect(office.get('r2')?.cast).toBeUndefined();
    expect(office.get('r2')?.name).not.toBe('Revisor');
  });

  it('subagente sem tipos serve a qualquer subagente, depois dos que listam o tipo', () => {
    const { office, now } = makeOffice();
    office.cast.put({ id: 'linus', name: 'Linus', look: 'm', seed: 5, kind: 'sub', match: [] });
    office.cast.put({ id: 'reviewer', name: 'Revisor', look: 'm', seed: 4, kind: 'sub', match: ['reviewer'] });
    office.addMain(main('a', 's1', '/p/api', now()));
    office.addSub({ id: 'r1', parentId: 'a', sessionId: 's1', role: 'r1', agentType: 'reviewer', background: false, startedAt: now() });
    office.addSub({ id: 't1', parentId: 'a', sessionId: 's1', role: 't1', agentType: 'task', background: false, startedAt: now() });
    office.addSub({ id: 'x1', parentId: 'a', sessionId: 's1', role: 'x1', background: false, startedAt: now() });
    expect(office.get('r1')?.cast).toBe('reviewer');
    expect(office.get('t1')?.cast).toBe('linus');
    // Os dois personagens ocupados: o terceiro sorteia; o advisor nunca usa um personagem de subagente.
    expect(office.get('x1')?.cast).toBeUndefined();
    office.addSub({ id: 'adv', parentId: 'a', sessionId: 's1', role: '__advisor', background: false, startedAt: now() });
    expect(office.get('adv')?.cast).toBeUndefined();
  });
});

describe('aparência por sessão e nomes de subagentes', () => {
  it('preserva visual ao retomar em outro processo e ao trocar sessão', () => {
    const names = new NameStore(null);
    const first = makeOffice(names);
    first.office.addMain({ id: 'one', account: 'acc', sessionId: 's1', cwd: '/p', role: 'x', startedAt: first.now(), status: 'working' });
    const before = first.office.get('one')!;
    const second = makeOffice(names);
    second.office.addMain({ id: 'two', account: 'acc', sessionId: 's1', cwd: '/p', role: 'x', startedAt: second.now(), status: 'working' });
    expect(second.office.get('two')).toMatchObject({ name: before.name, seed: before.seed });
    second.office.switchSession('two', 's2');
    const third = makeOffice(names);
    third.office.addMain({ id: 'three', account: 'acc', sessionId: 's2', cwd: '/p', role: 'x', startedAt: third.now(), status: 'working' });
    expect(third.office.get('three')).toMatchObject({ name: before.name, seed: before.seed });
  });

  it('persiste a aparência e mantém compatibilidade com nomes antigos', () => {
    const tmp = tempDir();
    try {
      const file = join(tmp.dir, 'names.json');
      const names = new NameStore(file);
      names.remember('s1', { name: 'Ana', look: 'f' }, { seed: 42, parts: { hairStyle: 'bob' } });
      names.remember('s2', { name: 'Bia', look: 'f' });
      names.flush();
      const loaded = new NameStore(file);
      loaded.load();
      expect(loaded.appearance('s1')).toEqual({ seed: 42, parts: { hairStyle: 'bob' } });
      expect(loaded.appearance('s2')).toBeUndefined();
    } finally { tmp.cleanup(); }
  });

  it('envia nomes de avatar persistido ou sorteado para subagentes OMP, preservando o tipo para o elenco', () => {
    const names = new NameStore(null);
    names.remember('saved', { name: 'Zuleica', look: 'f' });
    const { office, now } = makeOffice(names);
    office.addMain({ id: 'main', provider: 'omp', account: 'acc', sessionId: 's', cwd: '/p', role: 'x', startedAt: now(), status: 'working' });
    office.addSub({ id: 'saved', parentId: 'main', sessionId: 's1', role: 'Busca', agentType: 'scout', background: false, startedAt: now() });
    office.addSub({ id: 'new', parentId: 'main', sessionId: 's2', role: 'Trabalho', agentType: 'task', background: false, startedAt: now() });
    const agents = office.commit().snapshot.agents;
    expect(agents.find((a) => a.id === 'saved')).toMatchObject({ name: 'Zuleica', look: 'f', agentType: 'scout' });
    const drawn = agents.find((a) => a.id === 'new')!;
    expect(drawn.agentType).toBe('task');
    expect(NAME_POOL.some((p) => p.name === drawn.name)).toBe(true);
    expect(names.get('new')).toMatchObject({ name: drawn.name, look: drawn.look });
    office.cast.put({ id: 'scout', name: 'Lia', look: 'f', seed: 5, kind: 'sub', match: ['scout'] });
    office.addSub({ id: 'cast', parentId: 'main', sessionId: 's3', role: 'Busca', agentType: 'scout', background: false, startedAt: now() });
    expect(office.commit().snapshot.agents.find((a) => a.id === 'cast')).toMatchObject({ name: 'Lia', cast: 'scout', agentType: 'scout' });
  });

  it('usa tipo válido com sufixo e ignora tipo interno', () => {
    const { office, now } = makeOffice();
    office.addMain({ id: 'main', account: 'acc', sessionId: 's', cwd: '/p', role: 'x', startedAt: now(), status: 'working' });
    for (const id of ['a', 'b']) office.addSub({ id, parentId: 'main', sessionId: 's', role: 'x', agentType: 'code-reviewer', background: false, startedAt: now() });
    expect(office.get('a')?.name).toBe('Code Reviewer');
    expect(office.get('b')?.name).toBe('Code Reviewer 2');
    office.addSub({ id: 'c', parentId: 'main', sessionId: 's', role: 'Workflow', agentType: 'workflow-subagent', background: false, startedAt: now() });
    expect(NAME_POOL.some((p) => p.name === office.get('c')?.name)).toBe(true);
  });
});
