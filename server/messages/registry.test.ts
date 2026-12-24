// Registro das mensagens pelo escritório: presença das sessões (canMessage no snapshot), validação, limites, entrega
// ao plugin, confirmação, prazos, agente que sai, limpeza das resolvidas e a entrega fictícia do demo.
// Tudo com dados sintéticos e relógio injetado.
import { describe, expect, it } from 'vitest';
import type { AgentInfo } from '../../shared/types';
import { setQuiet } from '../log';
import { NameStore } from '../model/names';
import { Office } from '../model/office';
import {
  ERR_COMMANDCODE_CONTROL,
  ERR_COMMANDCODE_MODEL,
  ERR_COMMANDCODE_UNAVAILABLE,
  ERR_GONE,
  ERR_NOT_CONFIRMED,
  ERR_NOT_FETCHED,
  ERR_REFUSED,
  ERR_SESSION_CHANGED,
  IDEMPOTENCY_MAX_ENTRIES,
  IDEMPOTENCY_TTL_MS,
  INBOX_BATCH,
  KEEP_MS,
  MAX_OPEN,
  MessageRegistry,
  type MessageRegistryOptions,
  PRESENCE_MS,
  QUEUED_TIMEOUT_MS,
  SENT_TIMEOUT_MS,
  type SendResult,
} from './registry';
import { AsideStore } from '../asides/store';
import { AttachmentStore } from '../spawn/attachments';
import { attachmentStore, uploadAttachment } from '../test/attachment-fixture';
import { tempDir } from '../test/fixtures';

setQuiet(true);

const MAIN = 'acc:1';
const SESSION = 'sess-1';
const OTHER = 'acc:2';
const SUB = `${SESSION}:a1b2c3`;

function setup(extra: Partial<MessageRegistryOptions> = {}) {
  let now = 1_000_000;
  const clock = { now: () => now, advance: (ms: number) => (now += ms) };
  let registry: MessageRegistry | undefined;
  const office = new Office({
    names: new NameStore(null),
    version: 't',
    startedAt: 0,
    accounts: () => [],
    sources: () => [],
    accountName: () => undefined,
    messages: () => registry?.reachable() ?? new Set(),
    now: clock.now,
  });
  office.addMain({ id: MAIN, account: 'acc', sessionId: SESSION, cwd: '/p/loja', role: 'Agente principal', startedAt: 0, status: 'idle' });
  office.addMain({ id: OTHER, account: 'acc', sessionId: 'sess-2', cwd: '/p/api', role: 'Agente principal', startedAt: 0, status: 'idle' });
  registry = new MessageRegistry({
    office,
    demoAgent: (id) => office.demoAgent(id),
    demoDeliver: (id, text) => office.deliverDemoMessage(id, text),
    now: clock.now,
    ...extra,
  });
  return { office, registry, clock };
}

const snapAgent = (office: Office, id: string): AgentInfo | undefined => office.commit().snapshot.agents.find((a) => a.id === id);

function sent(r: SendResult): string {
  if (!('message' in r)) throw new Error(`recusada: ${JSON.stringify(r)}`);
  return r.message.id;
}

describe('MessageRegistry: presença', () => {
  it('a sessão que pergunta pela caixa de entrada passa a receber mensagens (canMessage) e o snapshot muda só na transição', () => {
    const { office, registry, clock } = setup();
    expect(snapAgent(office, MAIN)?.canMessage).toBeUndefined();
    expect(office.commit().changed).toBe(false);

    expect(registry.inbox({ session: SESSION, account: 'acc' })).toEqual([]);
    expect(registry.canMessage(MAIN)).toBe(true);
    expect(registry.reachable()).toEqual(new Set([MAIN]));
    const c1 = office.commit();
    expect(c1.changed).toBe(true);
    expect(c1.snapshot.agents.find((a) => a.id === MAIN)?.canMessage).toBe(true);
    expect(c1.snapshot.agents.find((a) => a.id === OTHER)?.canMessage).toBeUndefined();
    expect(c1.snapshot.meta.messages).toBe(true);

    // A rodada seguinte (2 s depois) não mexe no snapshot.
    clock.advance(2_000);
    registry.inbox({ session: SESSION });
    registry.tick();
    expect(office.commit().changed).toBe(false);

    // Sem rodada por PRESENCE_MS: volta a não receber.
    clock.advance(PRESENCE_MS);
    expect(registry.canMessage(MAIN)).toBe(false);
    registry.tick();
    const c2 = office.commit();
    expect(c2.changed).toBe(true);
    expect(c2.snapshot.agents.find((a) => a.id === MAIN)?.canMessage).toBeUndefined();
  });

  it('PRESENCE_MS é 30 s e ack() renova a presença de agente presente sem ressuscitar quem saiu', () => {
    expect(PRESENCE_MS).toBe(30_000);
    const { office, registry, clock } = setup();
    registry.inbox({ session: SESSION });
    const id = sent(registry.send({ agentId: MAIN, text: 'oi' }));
    registry.inbox({ session: SESSION });

    clock.advance(20_000);
    registry.ack({ session: SESSION, results: [{ id, ok: true }] });
    clock.advance(15_000);
    expect(registry.canMessage(MAIN)).toBe(true);
    registry.tick();
    expect(registry.canMessage(MAIN)).toBe(true);

    // Após PRESENCE_MS sem inbox/ack, expira.
    clock.advance(PRESENCE_MS);
    expect(registry.canMessage(MAIN)).toBe(false);

    // Agente que saiu não ressuscita via ack().
    registry.inbox({ session: 'sess-2' });
    const otherId = sent(registry.send({ agentId: OTHER, text: 'tchau' }));
    registry.inbox({ session: 'sess-2' });
    office.closeMain(OTHER);
    registry.ack({ session: 'sess-2', results: [{ id: otherId, ok: true }] });
    expect(registry.canMessage(OTHER)).toBe(false);
  });

  it('sessão desconhecida, de outra conta, de quem saiu ou corpo inválido: nenhuma presença', () => {
    const { office, registry } = setup();
    expect(registry.inbox({ session: 'nao-existe' })).toEqual([]);
    expect(registry.inbox({ session: SESSION, account: 'outra-conta' })).toEqual([]);
    expect(registry.canMessage(MAIN)).toBe(false);
    office.closeMain(OTHER);
    expect(registry.inbox({ session: 'sess-2' })).toEqual([]);
    expect(registry.canMessage(OTHER)).toBe(false);
    for (const bad of [null, {}, { session: '' }, { session: 42 }, []]) expect(() => registry.inbox(bad)).toThrow(/session/);
  });

  it('subagente nunca recebe (mesma sessão do principal: a presença vai para o principal)', () => {
    const { office, registry } = setup();
    office.addSub({ id: SUB, parentId: MAIN, sessionId: SESSION, role: 'Explore', background: false, startedAt: 0 });
    registry.inbox({ session: SESSION });
    const snap = office.commit().snapshot;
    expect(snap.agents.find((a) => a.id === MAIN)?.canMessage).toBe(true);
    expect(snap.agents.find((a) => a.id === SUB)?.canMessage).toBeUndefined();
    expect(registry.send({ agentId: SUB, text: 'oi' })).toEqual({ error: 'unavailable', reason: expect.stringMatching(/subagentes/) });
  });
});

describe('MessageRegistry: mandar', () => {
  it('valida o corpo: agentId e texto, vazio e acima de 20.000 caracteres', () => {
    const { registry } = setup();
    registry.inbox({ session: SESSION });
    for (const bad of [null, {}, { agentId: MAIN }, { text: 'oi' }, { agentId: MAIN, text: 3 }]) expect(() => registry.send(bad)).toThrow(/agentId/);
    expect(() => registry.send({ agentId: MAIN, text: '  \n ' })).toThrow(/vazia/);
    expect(() => registry.send({ agentId: MAIN, text: 'x'.repeat(20_001) })).toThrow(/20\.000/);
    expect('message' in registry.send({ agentId: MAIN, text: 'x'.repeat(20_000) })).toBe(true);
  });

  it('agente desconhecido (not-found), sem o plugin conectado ou que saiu (unavailable, com o motivo)', () => {
    const { office, registry } = setup();
    expect(registry.send({ agentId: 'nao-existe', text: 'oi' })).toEqual({ error: 'not-found' });
    expect(registry.send({ agentId: MAIN, text: 'oi' })).toEqual({ error: 'unavailable', reason: expect.stringMatching(/habblaud-mensagens/) });
    registry.inbox({ session: SESSION });
    office.closeMain(MAIN);
    expect(registry.send({ agentId: MAIN, text: 'oi' })).toEqual({ error: 'unavailable', reason: expect.stringMatching(/saiu/) });
  });

  it(`no máximo ${MAX_OPEN} mensagens não resolvidas por agente (too-many); resolvidas não contam`, () => {
    const { registry } = setup();
    registry.inbox({ session: SESSION });
    registry.inbox({ session: 'sess-2' });
    const ids = Array.from({ length: MAX_OPEN }, (_, i) => sent(registry.send({ agentId: MAIN, text: `m${i}` })));
    expect(registry.send({ agentId: MAIN, text: 'demais' })).toEqual({ error: 'too-many' });
    // Outro agente tem a própria fila.
    expect('message' in registry.send({ agentId: OTHER, text: 'oi' })).toBe(true);
    const batch = registry.inbox({ session: SESSION });
    registry.ack({ session: SESSION, results: [{ id: batch[0].id, ok: true }] });
    expect(registry.get(ids[0])?.status).toBe('delivered');
    expect('message' in registry.send({ agentId: MAIN, text: 'agora cabe' })).toBe(true);
  });

  it('a resposta (201/GET) é só a situação: o texto nunca sai para a página', () => {
    const { registry, clock } = setup();
    registry.inbox({ session: SESSION });
    const r = registry.send({ agentId: MAIN, text: 'segredo do usuário' });
    expect(r).toEqual({ message: { id: expect.stringMatching(/^m-/), agentId: MAIN, status: 'queued', createdAt: clock.now(), updatedAt: clock.now() } });
    const id = sent(r);
    expect(JSON.stringify(registry.get(id))).not.toContain('segredo');
  });
});

describe('MessageRegistry: entrega pelo plugin', () => {
  it('a rodada entrega as mensagens do próprio agente na ordem (até 5) com o texto como foi digitado e marca sent', () => {
    const { registry, clock } = setup();
    registry.inbox({ session: SESSION });
    registry.inbox({ session: 'sess-2' });
    const text = '  Use a chave sk-ant-api03-abcdefghijklmnopqrstuvwxyz0123456789 no .env\n\ne rode `npm test`  ';
    const first = sent(registry.send({ agentId: MAIN, text }));
    const others = [1, 2, 3, 4].map((i) => sent(registry.send({ agentId: MAIN, text: `m${i}` })));
    sent(registry.send({ agentId: OTHER, text: 'para o outro' }));
    clock.advance(500);

    const batch = registry.inbox({ session: SESSION });
    expect(batch.length).toBe(INBOX_BATCH);
    expect(batch[0]).toEqual({ id: first, text });
    expect(batch.slice(1).map((m) => m.id)).toEqual(others);
    expect(registry.get(first)).toMatchObject({ status: 'sent', updatedAt: clock.now() });
    // Já buscadas não voltam; as do outro agente só saem para a sessão dele.
    expect(registry.inbox({ session: SESSION })).toEqual([]);
    expect(registry.inbox({ session: 'sess-2' }).map((m) => m.text)).toEqual(['para o outro']);
  });

  it('confirmação: ok → delivered com a atividade (mascarada e cortada) no feed; falha → failed com o motivo', () => {
    const { office, registry, clock } = setup();
    registry.inbox({ session: SESSION });
    const secret = 'sk-ant-api03-abcdefghijklmnopqrstuvwxyz0123456789';
    const a = sent(registry.send({ agentId: MAIN, text: `Use ${secret} ${'e mais um pouco '.repeat(40)}` }));
    const b = sent(registry.send({ agentId: MAIN, text: 'outra' }));
    const c = sent(registry.send({ agentId: MAIN, text: 'terceira' }));
    registry.inbox({ session: SESSION });
    office.commit();
    clock.advance(1_000);
    registry.ack({ session: SESSION, results: [{ id: a, ok: true }, { id: b, ok: false, error: 'a sessão recusou (drop)' }, { id: c, ok: false }] });
    expect(registry.get(a)).toEqual({ id: a, agentId: MAIN, status: 'delivered', createdAt: clock.now() - 1_000, updatedAt: clock.now() });
    expect(registry.get(b)).toMatchObject({ status: 'failed', error: 'a sessão recusou (drop)' });
    expect(registry.get(c)).toMatchObject({ status: 'failed', error: ERR_REFUSED });

    const commit = office.commit();
    const feed = commit.feed.map((f) => f.activity);
    expect(feed).toHaveLength(1);
    expect(feed[0]).toMatchObject({ kind: 'communicate', icon: '✉️', text: 'Mensagem pelo Habblaud', at: clock.now() });
    expect(feed[0].detail).not.toContain(secret);
    expect(feed[0].detail!.length).toBeLessThanOrEqual(300);
    expect(feed[0].detail).toMatch(/^Use /);
  });

  it('confirmação de outra sessão, de id desconhecido ou de mensagem não buscada é ignorada; corpo inválido lança', () => {
    const { registry } = setup();
    registry.inbox({ session: SESSION });
    const queued = sent(registry.send({ agentId: MAIN, text: 'na fila' }));
    registry.ack({ session: SESSION, results: [{ id: queued, ok: true }, { id: 'nao-existe', ok: true }, { foo: 1 }, null] });
    expect(registry.get(queued)?.status).toBe('queued');
    const [m] = registry.inbox({ session: SESSION });
    registry.ack({ session: 'sess-2', results: [{ id: m.id, ok: true }] });
    expect(registry.get(m.id)?.status).toBe('sent');
    for (const bad of [null, {}, { session: SESSION }, { session: SESSION, results: 'x' }]) expect(() => registry.ack(bad)).toThrow(/results/);
  });
});

describe('MessageRegistry: prazos e limpeza', () => {
  it('na fila sem ser buscada: falha em 60 s; buscada sem confirmação: falha em 30 s', () => {
    const { registry, clock } = setup();
    registry.inbox({ session: SESSION });
    const a = sent(registry.send({ agentId: MAIN, text: 'a' }));
    clock.advance(QUEUED_TIMEOUT_MS - 1);
    // A sessão continua presente (pergunta pela caixa), mas sem buscar esta: só o prazo conta.
    registry.inbox({ session: 'sess-2' });
    registry.tick();
    expect(registry.get(a)?.status).toBe('queued');
    clock.advance(1);
    registry.tick();
    expect(registry.get(a)).toMatchObject({ status: 'failed', error: ERR_NOT_FETCHED });

    registry.inbox({ session: SESSION });
    const b = sent(registry.send({ agentId: MAIN, text: 'b' }));
    registry.inbox({ session: SESSION });
    clock.advance(SENT_TIMEOUT_MS - 1);
    registry.tick();
    expect(registry.get(b)?.status).toBe('sent');
    clock.advance(1);
    registry.tick();
    expect(registry.get(b)).toMatchObject({ status: 'failed', error: ERR_NOT_CONFIRMED });
  });

  it('confirmação atrasada (depois do prazo) ainda corrige a situação: o plugin é quem sabe se entrou', () => {
    const { office, registry, clock } = setup();
    registry.inbox({ session: SESSION });
    const id = sent(registry.send({ agentId: MAIN, text: 'entrou tarde' }));
    registry.inbox({ session: SESSION });
    clock.advance(SENT_TIMEOUT_MS);
    registry.tick();
    expect(registry.get(id)?.status).toBe('failed');
    office.commit();
    registry.ack({ session: SESSION, results: [{ id, ok: true }] });
    expect(registry.get(id)).toMatchObject({ status: 'delivered' });
    expect(registry.get(id)?.error).toBeUndefined();
    expect(office.commit().feed.map((f) => f.activity.detail)).toEqual(['entrou tarde']);
    // Resolvida de vez: outra confirmação não muda nada.
    registry.ack({ session: SESSION, results: [{ id, ok: false, error: 'x' }] });
    expect(registry.get(id)?.status).toBe('delivered');
  });

  it('agente que sai: as mensagens não resolvidas falham e a presença some', () => {
    const { office, registry } = setup();
    registry.inbox({ session: SESSION });
    const a = sent(registry.send({ agentId: MAIN, text: 'a' }));
    const b = sent(registry.send({ agentId: MAIN, text: 'b' }));
    registry.inbox({ session: SESSION });
    const c = sent(registry.send({ agentId: MAIN, text: 'c' }));
    office.closeMain(MAIN);
    registry.tick();
    for (const id of [a, b, c]) expect(registry.get(id)).toMatchObject({ status: 'failed', error: ERR_GONE });
    expect(registry.reachable().size).toBe(0);
  });

  it('/clear ou /resume antes da busca: a mensagem não vai para a sessão nova e falha', () => {
    const { office, registry } = setup();
    registry.inbox({ session: SESSION });
    const id = sent(registry.send({ agentId: MAIN, text: 'para a conversa antiga' }));
    office.switchSession(MAIN, 'sess-nova');
    expect(registry.inbox({ session: 'sess-nova' })).toEqual([]);
    registry.tick();
    expect(registry.get(id)).toMatchObject({ status: 'failed', error: ERR_SESSION_CHANGED });
    // A mandada depois da troca vai para a sessão nova.
    const next = sent(registry.send({ agentId: MAIN, text: 'para a nova' }));
    expect(registry.inbox({ session: 'sess-nova' }).map((m) => m.id)).toEqual([next]);
  });

  it('resolvidas ficam 10 min para a consulta e depois somem', () => {
    const { registry, clock } = setup();
    registry.inbox({ session: SESSION });
    const id = sent(registry.send({ agentId: MAIN, text: 'a' }));
    registry.ack({ session: SESSION, results: [{ id: registry.inbox({ session: SESSION })[0].id, ok: true }] });
    clock.advance(KEEP_MS - 1);
    registry.tick();
    expect(registry.get(id)?.status).toBe('delivered');
    clock.advance(1);
    registry.tick();
    expect(registry.get(id)).toBeUndefined();
    expect(registry.size).toBe(0);
  });
});

describe('MessageRegistry: demo', () => {
  it('agente do demo: entrega fictícia em ~1 s com a atividade no agente; nunca sai pela caixa de entrada', () => {
    const { office, registry, clock } = setup();
    office.setDemo(true);
    const demo = office.commit().snapshot.agents.find((a) => a.id.startsWith('demo:') && a.kind === 'main' && a.status !== 'offline')!;
    expect(demo.canMessage).toBe(true);
    const id = sent(registry.send({ agentId: demo.id, text: 'oi, demo' }));
    // Nem a sessão fictícia nem uma real recebem a mensagem do demo.
    expect(registry.inbox({ session: demo.sessionId })).toEqual([]);
    expect(registry.inbox({ session: SESSION })).toEqual([]);
    clock.advance(999);
    registry.tick();
    expect(registry.get(id)?.status).toBe('queued');
    clock.advance(1);
    registry.tick();
    expect(registry.get(id)?.status).toBe('delivered');
    const after = office.commit().snapshot.agents.find((a) => a.id === demo.id)!;
    expect(after.recent.at(-1)).toMatchObject({ kind: 'communicate', text: 'Mensagem pelo Habblaud', detail: 'oi, demo' });
  });

  it('demo desligado no meio do caminho: a mensagem falha (o agente saiu)', () => {
    const { office, registry } = setup();
    office.setDemo(true);
    const demo = office.commit().snapshot.agents.find((a) => a.id.startsWith('demo:') && a.kind === 'main' && a.status !== 'offline')!;
    const id = sent(registry.send({ agentId: demo.id, text: 'oi' }));
    office.setDemo(false);
    registry.tick();
    expect(registry.get(id)).toMatchObject({ status: 'failed', error: ERR_GONE });
  });
});

describe('MessageRegistry: agentes do omp', () => {
  const OMP_SESSION = '0199b0c0-1234-7abc-8def-0123456789ab';
  const OMP_A = `.omp:${OMP_SESSION}`;
  const OMP_B = '.omp:0199b0c0-5678-7abc-8def-0123456789ab';

  function setupOmp(extra: Partial<MessageRegistryOptions> = {}) {
    const ctx = setup(extra);
    ctx.office.addMain({ id: OMP_A, provider: 'omp', account: '.omp', sessionId: OMP_SESSION, cwd: '/p/loja', role: 'Agente principal', startedAt: 0, status: 'idle' });
    ctx.office.addMain({ id: OMP_B, provider: 'omp', account: '.omp', sessionId: '0199b0c0-5678-7abc-8def-0123456789ab', cwd: '/p/loja', role: 'Agente principal', startedAt: 0, status: 'idle' });
    return ctx;
  }

  it('protege a sessão esperada antes de consumir anexos ou enfileirar controles', async () => {
    const attachments = attachmentStore();
    const { registry } = setupOmp({ attachments, writeAttachments: async () => ({ paths: ['/tmp/nota.txt'] }) });
    registry.inbox({ session: OMP_SESSION });
    for (const expectedSessionId of ['', ' ', null, {}, 'x'.repeat(301)]) {
      expect(() => registry.send({ agentId: OMP_A, text: 'oi', expectedSessionId })).toThrow(/expectedSessionId/);
      expect(() => registry.control({ agentId: OMP_A, stop: true, expectedSessionId })).toThrow(/expectedSessionId/);
    }
    const attachment = (await uploadAttachment(attachments)).id;
    expect(registry.send({ agentId: OMP_A, text: '', attachments: [attachment], expectedSessionId: 'outra' })).toEqual({ error: 'unavailable', reason: ERR_SESSION_CHANGED, code: 'session_changed' });
    expect(registry.control({ agentId: OMP_A, stop: true, expectedSessionId: 'outra' })).toEqual({ error: 'unavailable', reason: ERR_SESSION_CHANGED, code: 'session_changed' });
    expect(registry.inbox({ session: OMP_SESSION })).toEqual([]);
    expect(attachments.take([attachment], 5, 'messages')).toHaveLength(1);
    const id = sent(registry.control({ agentId: OMP_A, stop: true, expectedSessionId: OMP_SESSION }));
    expect(registry.inbox({ session: OMP_SESSION })).toEqual([{ id, text: '', control: { stop: true } }]);
    expect('message' in registry.send({ agentId: OMP_A, text: 'oi', expectedSessionId: OMP_SESSION })).toBe(true);
  });
  it('recusa envio e stop se a sessão mudar depois da leitura do cliente', async () => {
    const attachments = attachmentStore();
    const { registry, office } = setupOmp({ attachments, writeAttachments: async () => ({ paths: ['/tmp/nota.txt'] }) });
    registry.inbox({ session: OMP_SESSION });
    const attachment = (await uploadAttachment(attachments)).id;
    const nextSession = '0199b0c0-9999-7abc-8def-0123456789ab';
    office.switchSession(OMP_A, nextSession);
    registry.inbox({ session: nextSession });
    expect(registry.send({ agentId: OMP_A, text: '', attachments: [attachment], expectedSessionId: OMP_SESSION })).toMatchObject({ code: 'session_changed' });
    expect(registry.control({ agentId: OMP_A, stop: true, expectedSessionId: OMP_SESSION })).toMatchObject({ code: 'session_changed' });
    expect(registry.inbox({ session: nextSession })).toEqual([]);
    expect(attachments.take([attachment], 5, 'messages')).toHaveLength(1);
  });


  it('valida e transporta modos OMP, preservando followUp quando omitido e isolamento de sessão', () => {
    const { registry } = setupOmp();
    registry.inbox({ session: OMP_SESSION });
    for (const deliverAs of [null, [], {}, '', 'invalid', 1, false]) {
      expect(() => registry.send({ agentId: OMP_A, text: 'oi', deliverAs })).toThrow(/deliverAs/);
    }
    const modes = ['aside', 'followUp', 'steer', undefined] as const;
    const ids = modes.map((deliverAs) => {
      const result = registry.send({ agentId: OMP_A, text: 'oi', ...(deliverAs ? { deliverAs } : {}) });
      const id = sent(result);
      expect(registry.get(id)?.deliverAs).toBe(deliverAs ?? 'followUp');
      return id;
    });
    expect(registry.inbox({ session: '0199b0c0-5678-7abc-8def-0123456789ab' })).toEqual([]);
    expect(registry.inbox({ session: OMP_SESSION })).toEqual(ids.map((id, i) => ({ id, text: 'oi', deliverAs: modes[i] ?? 'followUp' })));
  });

  it('recusa modo explícito para Claude e Codex antes de consumir anexos', async () => {
    const attachments = attachmentStore();
    const { registry, office } = setupOmp({ attachments, writeAttachments: async () => ({ paths: ['/tmp/nota.txt'] }) });
    office.addMain({ id: 'codex', provider: 'codex', account: '.codex', sessionId: 'thread', cwd: '/p', role: 'main', startedAt: 0, status: 'idle' });
    const id = (await uploadAttachment(attachments)).id;
    for (const agentId of [MAIN, 'codex']) {
      expect(() => registry.send({ agentId, text: '', attachments: [id], deliverAs: 'aside' })).toThrow(/deliverAs/);
    }
    expect(attachments.take([id], 5, 'messages')).toHaveLength(1);
  });

  it('sem a extensão conectada: unavailable com o motivo do omp (omp:install)', () => {
    const { registry } = setupOmp();
    expect(registry.send({ agentId: OMP_A, text: 'oi' })).toEqual({ error: 'unavailable', reason: expect.stringMatching(/npm run omp:install/) });
    expect(registry.canMessage(OMP_A)).toBe(false);
  });

  it('a pergunta da sessão certa acende a caixa e recebe a própria mensagem; o outro omp, o Claude e o Codex não', () => {
    const { office, registry } = setupOmp();
    expect(registry.inbox({ session: OMP_SESSION })).toEqual([]);
    expect(registry.canMessage(OMP_A)).toBe(true);
    expect(registry.canMessage(OMP_B)).toBe(false);
    expect(snapAgent(office, OMP_A)?.canMessage).toBe(true);
    expect(snapAgent(office, OMP_B)?.canMessage).toBeFalsy();

    registry.inbox({ session: '0199b0c0-5678-7abc-8def-0123456789ab' });
    const idA = sent(registry.send({ agentId: OMP_A, text: 'rode os testes' }));
    const idB = sent(registry.send({ agentId: OMP_B, text: 'outra coisa' }));
    // O Claude e o Codex não recebem a mensagem do omp (outra sessão).
    expect(registry.inbox({ session: SESSION })).toEqual([]);
    expect(registry.inbox({ session: 'thread-codex' })).toEqual([]);
    const got = registry.inbox({ session: OMP_SESSION });
    expect(got).toEqual([{ id: idA, text: 'rode os testes', deliverAs: 'followUp' }]);
    expect(registry.get(idA)?.status).toBe('sent');
    expect(registry.get(idB)?.status).toBe('queued');

    registry.ack({ session: OMP_SESSION, results: [{ id: idA, ok: true }] });
    expect(registry.get(idA)?.status).toBe('delivered');
    // A de B continua esperando B; outra sessão não a confirma.
    registry.ack({ session: OMP_SESSION, results: [{ id: idB, ok: true }] });
    expect(registry.get(idB)?.status).toBe('queued');
  });

  it('control: só omp, valida o corpo e entra na caixa com control e texto vazio, sem atividade no feed', () => {
    const { office, registry } = setupOmp();
    registry.inbox({ session: SESSION });
    registry.inbox({ session: OMP_SESSION });
    for (const body of [{ agentId: OMP_A }, { agentId: OMP_A, thinking: 'altíssimo' }, { agentId: OMP_A, model: '  ' }, { agentId: OMP_A, model: 5 }, { agentId: OMP_A, command: 'rm' }, { agentId: OMP_A, command: 'toString' }, {}]) {
      expect(() => registry.control(body), JSON.stringify(body)).toThrow();
    }
    expect(registry.control({ agentId: 'nao-existe', thinking: 'low' })).toEqual({ error: 'not-found' });
    expect(registry.control({ agentId: MAIN, thinking: 'low' })).toMatchObject({ error: 'unavailable' });
    const id = sent(registry.control({ agentId: OMP_A, model: 'anthropic/a', thinking: 'high' }));
    expect(registry.inbox({ session: OMP_SESSION })).toEqual([{ id, text: '', control: { model: 'anthropic/a', thinking: 'high' } }]);
    registry.ack({ session: OMP_SESSION, results: [{ id, ok: true }] });
    expect(registry.get(id)?.status).toBe('delivered');
    expect(snapAgent(office, OMP_A)?.recent ?? []).toEqual([]);
  });

  it('só enfileira uma linha do catálogo autorizado para a sessão indicada', () => {
    const { registry } = setupOmp();
    registry.inbox({ session: OMP_SESSION });
    const body = { agentId: OMP_A, expectedSessionId: OMP_SESSION, slash: '/compact manter  detalhes' };
    const catalog = (id: string) => id === OMP_A ? [{ name: 'compact' }] : undefined;
    for (const patch of [{ expectedSessionId: undefined }, { command: 'new' }, { stop: true }, { attachments: [] },
      { slash: '/compact\n/new' }, { slash: '/compact\u001b' }, { slash: '/compact ' + 'x'.repeat(20000) }]) {
      expect(() => registry.control({ ...body, ...patch }, catalog)).toThrow();
    }
    expect(registry.control(body)).toMatchObject({ error: 'unavailable' });
    expect(registry.control({ ...body, slash: '/compactar' }, catalog)).toMatchObject({ error: 'unavailable' });
    expect(registry.control({ ...body, expectedSessionId: 'outra' }, catalog)).toMatchObject({ code: 'session_changed' });
    const id = sent(registry.control(body, catalog));
    expect(registry.inbox({ session: OMP_SESSION })).toEqual([{ id, text: '', control: { slash: body.slash } }]);
  });

  it('control com comando (/new, /shake) entra na caixa como control.command', () => {
    const { registry } = setupOmp();
    registry.inbox({ session: OMP_SESSION });
    const id = sent(registry.control({ agentId: OMP_A, command: 'shake' }));
    expect(registry.inbox({ session: OMP_SESSION })).toEqual([{ id, text: '', control: { command: 'shake' } }]);
  });

  it('STOP entra na caixa como control.stop, sozinho', () => {
    const { registry } = setupOmp();
    registry.inbox({ session: OMP_SESSION });
    for (const body of [{ agentId: OMP_A, stop: false }, { agentId: OMP_A, stop: 'sim' }, { agentId: OMP_A, stop: true, command: 'new' }, { agentId: OMP_A, stop: true, model: 'anthropic/a' }]) {
      expect(() => registry.control(body), JSON.stringify(body)).toThrow();
    }
    const id = sent(registry.control({ agentId: OMP_A, stop: true }));
    expect(registry.inbox({ session: OMP_SESSION })).toEqual([{ id, text: '', control: { stop: true } }]);
  });

  it('/resume entra na caixa como control.resume (id do omp em minúsculas), sozinho', () => {
    const { registry } = setupOmp();
    registry.inbox({ session: OMP_SESSION });
    const sid = '01A16FEE-0081-72FB-92BB-4F93EB8F50DA';
    for (const body of [{ agentId: OMP_A, resume: '../etc' }, { agentId: OMP_A, resume: 5 }, { agentId: OMP_A, resume: sid, command: 'new' }, { agentId: OMP_A, resume: sid, stop: true }]) {
      expect(() => registry.control(body), JSON.stringify(body)).toThrow();
    }
    const id = sent(registry.control({ agentId: OMP_A, resume: sid }));
    expect(registry.inbox({ session: OMP_SESSION })).toEqual([{ id, text: '', control: { resume: sid.toLowerCase() } }]);
  });

  describe('aside e onSettled', () => {
    const req = { topicId: 't-1', turnId: 'q-1', index: 0, question: 'o que faz agora?', history: [] };

    it('aside a um omp conectado sai em inbox() com aside e text vazio, sem atividade no feed', () => {
      const { office, registry } = setupOmp();
      registry.inbox({ session: OMP_SESSION });
      expect(registry.aside('nao-existe', req)).toEqual({ error: 'not-found' });
      const id = sent(registry.aside(OMP_A, req));
      expect(registry.inbox({ session: OMP_SESSION })).toEqual([{ id, text: '', aside: req }]);
      registry.ack({ session: OMP_SESSION, results: [{ id, ok: true }] });
      expect(registry.get(id)?.status).toBe('delivered');
      expect(snapAgent(office, OMP_A)?.recent ?? []).toEqual([]);
    });

    it('um agente do Claude dá unavailable; omp sem a extensão conectada também', () => {
      const { registry } = setupOmp();
      registry.inbox({ session: SESSION });
      expect(registry.aside(MAIN, req)).toMatchObject({ error: 'unavailable', reason: expect.stringMatching(/omp/) });
      expect(registry.aside(OMP_A, req)).toMatchObject({ error: 'unavailable', reason: expect.stringMatching(/omp:install/) });
    });

    it('ack ok chama onSettled(id, delivered, undefined)', () => {
      const calls: unknown[][] = [];
      const { registry } = setupOmp({ onSettled: (...a) => calls.push(a) });
      registry.inbox({ session: OMP_SESSION });
      const id = sent(registry.aside(OMP_A, req));
      registry.inbox({ session: OMP_SESSION });
      registry.ack({ session: OMP_SESSION, results: [{ id, ok: true }] });
      expect(calls).toEqual([[id, 'delivered', undefined]]);
    });

    it('o prazo queued vencido chama onSettled(id, failed, ERR_NOT_FETCHED)', () => {
      const calls: unknown[][] = [];
      const { registry, clock } = setupOmp({ onSettled: (...a) => calls.push(a) });
      registry.inbox({ session: OMP_SESSION });
      const id = sent(registry.aside(OMP_A, req));
      clock.advance(QUEUED_TIMEOUT_MS);
      registry.inbox({ session: SESSION });
      registry.tick();
      expect(calls).toEqual([[id, 'failed', ERR_NOT_FETCHED]]);
    });

    it('um onSettled que lança não impede a mensagem de virar failed', () => {
      const { registry, clock } = setupOmp({
        onSettled: () => {
          throw new Error('boom');
        },
      });
      registry.inbox({ session: OMP_SESSION });
      const id = sent(registry.aside(OMP_A, req));
      clock.advance(QUEUED_TIMEOUT_MS);
      registry.inbox({ session: SESSION });
      expect(() => registry.tick()).not.toThrow();
      expect(registry.get(id)).toMatchObject({ status: 'failed', error: ERR_NOT_FETCHED });
    });

    it('discard retira a pergunta paralela queued: inbox() não a entrega mais, a vaga volta e get() não a conhece', () => {
      const { registry } = setupOmp();
      registry.inbox({ session: OMP_SESSION });
      const id = sent(registry.aside(OMP_A, req));
      expect(registry.discard(id)).toBe(true);
      expect(registry.inbox({ session: OMP_SESSION })).toEqual([]);
      expect(registry.get(id)).toBeUndefined();
      const ids = Array.from({ length: MAX_OPEN }, () => sent(registry.aside(OMP_A, req)));
      expect(registry.aside(OMP_A, req)).toEqual({ error: 'too-many' });
      expect(registry.discard(ids[0]!)).toBe(true);
      expect(registry.aside(OMP_A, req)).toHaveProperty('message');
    });

    it('discard não mexe em pergunta já buscada, em mensagem comum nem em id desconhecido', () => {
      const { registry } = setupOmp();
      registry.inbox({ session: OMP_SESSION });
      const id = sent(registry.aside(OMP_A, req));
      expect(registry.inbox({ session: OMP_SESSION })).toHaveLength(1);
      expect(registry.discard(id)).toBe(false);
      expect(registry.get(id)?.status).toBe('sent');
      const msg = sent(registry.send({ agentId: OMP_A, text: 'oi' }));
      expect(registry.discard(msg)).toBe(false);
      expect(registry.inbox({ session: OMP_SESSION })).toEqual([{ id: msg, text: 'oi', deliverAs: 'followUp' }]);
      expect(registry.discard('m-nao')).toBe(false);
    });

    it('cancelar pela AsideStore uma pergunta queued: a extensão nunca a recebe', () => {
      let store: AsideStore | undefined;
      const { office, registry } = setupOmp({ onSettled: (...a) => store?.settled(...a) });
      store = new AsideStore({ dir: null, office, queue: (id, r) => registry.aside(id, r), discard: (id) => registry.discard(id) });
      registry.inbox({ session: OMP_SESSION });
      const first = store.ask({ agentId: OMP_A, question: 'a' });
      if (!('topic' in first)) throw new Error(`recusada: ${JSON.stringify(first)}`);
      expect(store.cancel(first.topic.id, { agentId: OMP_A })).toEqual({ ok: true });
      expect(registry.inbox({ session: OMP_SESSION })).toEqual([]);
      expect(store.ask({ agentId: OMP_A, question: 'b', topicId: first.topic.id })).toHaveProperty('topic');
      const out = registry.inbox({ session: OMP_SESSION });
      expect(out).toHaveLength(1);
      expect(out[0]?.aside?.question).toBe('b');
    });
  });

  it('mensagem do Claude não sai para a sessão do omp (e vice-versa)', () => {
    const { registry } = setupOmp();
    registry.inbox({ session: SESSION });
    registry.inbox({ session: OMP_SESSION });
    sent(registry.send({ agentId: MAIN, text: 'para o claude' }));
    expect(registry.inbox({ session: OMP_SESSION })).toEqual([]);
    sent(registry.send({ agentId: OMP_A, text: 'para o omp' }));
    expect(registry.inbox({ session: SESSION }).map((m) => m.text)).toEqual(['para o claude']);
  });
});

describe('MessageRegistry: agentes do Command Code', () => {
  const CC_SESSION = '7e254e8f-d04e-2405-4252-ec5722147de3';
  const CC = `commandcode:${CC_SESSION}`;

  function setupCc(models?: string[]) {
    const ctx = setup();
    ctx.office.addMain({ id: CC, provider: 'commandcode', account: '.commandcode', sessionId: CC_SESSION, cwd: '/p/cmd', role: 'Agente principal', startedAt: 0, status: 'idle' });
    if (models) ctx.office.applyTranscript(CC, { tasks: [], stats: { toolCalls: 0, tokensIn: 0, tokensOut: 0, subagents: 0 }, models });
    return ctx;
  }

  it('sem o mod: não recebe, com o motivo do commandcode:install; a rodada do mod marca a presença e entrega', () => {
    const { office, registry } = setupCc();
    expect(registry.canMessage(CC)).toBe(false);
    expect(registry.send({ agentId: CC, text: 'oi' })).toEqual({ error: 'unavailable', reason: ERR_COMMANDCODE_UNAVAILABLE });
    expect(registry.inbox({ session: CC_SESSION })).toEqual([]);
    expect(registry.canMessage(CC)).toBe(true);
    expect(snapAgent(office, CC)?.canMessage).toBe(true);
    const a = sent(registry.send({ agentId: CC, text: 'primeira' }));
    const b = sent(registry.send({ agentId: CC, text: 'segunda', deliverAs: 'steer' }));
    expect(registry.inbox({ session: CC_SESSION })).toEqual([{ id: a, text: 'primeira', deliverAs: 'followUp' }, { id: b, text: 'segunda', deliverAs: 'steer', interrupt: true }]);
    registry.ack({ session: CC_SESSION, results: [{ id: a, ok: true }, { id: b, ok: true }] });
    expect(registry.get(a)?.status).toBe('delivered');
  });

  it('compactando (`hold`): só controles saem; o texto espera sem vencer e sai depois', () => {
    const { registry, clock } = setupCc();
    registry.inbox({ session: CC_SESSION });
    const compact = sent(registry.control({ agentId: CC, command: 'compact' }));
    const text = sent(registry.send({ agentId: CC, text: 'depois' }));
    expect(registry.inbox({ session: CC_SESSION }).map((m) => m.id)).toEqual([compact]);
    for (let i = 0; i < 40; i++) {
      clock.advance(2_000);
      expect(registry.inbox({ session: CC_SESSION, hold: true })).toEqual([]);
      registry.tick();
    }
    expect(registry.canMessage(CC)).toBe(true);
    expect(registry.get(text)?.status).toBe('queued');
    expect(registry.inbox({ session: CC_SESSION }).map((m) => m.id)).toEqual([text]);
  });

  it('os três modos: `aside` e `steer` saem como `steer`, só `steer` para o turno; o registro guarda o pedido', () => {
    const { office, registry } = setupCc();
    registry.inbox({ session: CC_SESSION });
    expect(snapAgent(office, CC)?.asideDelivery).toBe(true);
    const request = (deliverAs: string, id: string) => registry.send({ agentId: CC, text: deliverAs, deliverAs, clientRequestId: id });
    const [aside, steer, follow] = [sent(request('aside', '1')), sent(request('steer', '2')), sent(request('followUp', '3'))];
    expect(sent(request('steer', '2'))).toBe(steer);
    expect(registry.get(aside)?.deliverAs).toBe('aside');
    expect(registry.inbox({ session: CC_SESSION })).toEqual([
      { id: aside, text: 'aside', deliverAs: 'steer' },
      { id: steer, text: 'steer', deliverAs: 'steer', interrupt: true },
      { id: follow, text: 'followUp', deliverAs: 'followUp' },
    ]);
  });

  it('slash: controles próprios para compact, model e effort; o resto segue como comando, só parado', () => {
    const { registry, office } = setupCc(['a/b']);
    registry.inbox({ session: CC_SESSION });
    const commands = () => [{ name: 'compact' }, { name: 'model' }, { name: 'effort' }, { name: 'init' }];
    const run = (slash: string) => registry.control({ agentId: CC, expectedSessionId: CC_SESSION, slash }, commands);
    const ids = ['/compact', '/model a/b', '/effort high', '/init', '/compact já'].map((slash) => sent(run(slash)));
    expect(registry.inbox({ session: CC_SESSION }).map((m) => [m.id, m.control])).toEqual([
      [ids[0], { command: 'compact' }], [ids[1], { model: 'a/b' }], [ids[2], { thinking: 'high' }], [ids[3], { slash: '/init' }], [ids[4], { slash: '/compact já' }],
    ]);
    registry.ack({ session: CC_SESSION, results: ids.map((id) => ({ id, ok: true })) });
    for (const slash of ['/model', '/effort', '/effort minimal', '/share']) expect(run(slash)).toMatchObject({ error: 'unavailable', reason: expect.any(String) });
    expect(run('/model x/y')).toEqual({ error: 'unavailable', reason: ERR_COMMANDCODE_MODEL });
    office.setStatus(CC, 'working');
    expect(run('/init')).toMatchObject({ error: 'unavailable' });
  });

  it('completar: modelos com preço e níveis, filtrados pelo digitado', () => {
    const { registry, office } = setupCc(['a/b', 'c/d']);
    office.applyTranscript(CC, { tasks: [], stats: { toolCalls: 0, tokensIn: 0, tokensOut: 0, subagents: 0 }, models: ['a/b', 'c/d'], modelPrices: { 'a/b': { input: 3, output: 15 } } });
    expect(registry.commandCodeCompletions(CC, '/model ')).toEqual([
      { label: 'a/b', text: '/model a/b', description: expect.stringContaining('15') },
      { label: 'c/d', text: '/model c/d' },
    ]);
    expect(registry.commandCodeCompletions(CC, '/model C/')).toHaveLength(1);
    expect(registry.commandCodeCompletions(CC, '/effort hi').map((i) => i.label)).toEqual(['high', 'xhigh']);
    expect(registry.commandCodeCompletions(CC, '/init ')).toEqual([]);
  });

  it('controles aceitos: stop, model da lista, thinking do Command Code e compact', () => {
    const { registry } = setupCc(['stealth/glyph-cluster:free', 'recursive/flint-v1.0:free']);
    registry.inbox({ session: CC_SESSION });
    const stop = sent(registry.control({ agentId: CC, stop: true }));
    const model = sent(registry.control({ agentId: CC, model: 'recursive/flint-v1.0:free' }));
    const thinking = sent(registry.control({ agentId: CC, thinking: 'max' }));
    const compact = sent(registry.control({ agentId: CC, command: 'compact' }));
    expect(registry.inbox({ session: CC_SESSION })).toEqual([
      { id: stop, text: '', control: { stop: true } },
      { id: model, text: '', control: { model: 'recursive/flint-v1.0:free' } },
      { id: thinking, text: '', control: { thinking: 'max' } },
      { id: compact, text: '', control: { command: 'compact' } },
    ]);
  });

  it('controles recusados: modelo fora da lista ou sem lista, raciocínio do omp, shake, new e resume', () => {
    const bare = setupCc();
    bare.registry.inbox({ session: CC_SESSION });
    expect(bare.registry.control({ agentId: CC, model: 'stealth/glyph-cluster:free' })).toEqual({ error: 'unavailable', reason: ERR_COMMANDCODE_MODEL });
    const { registry } = setupCc(['stealth/glyph-cluster:free']);
    registry.inbox({ session: CC_SESSION });
    expect(registry.control({ agentId: CC, model: 'anthropic/a' })).toEqual({ error: 'unavailable', reason: ERR_COMMANDCODE_MODEL });
    expect(() => registry.control({ agentId: CC, thinking: 'minimal' })).toThrow();
    expect(() => registry.control({ agentId: CC, command: 'shake' })).toThrow();
    expect(registry.control({ agentId: CC, command: 'new' })).toEqual({ error: 'unavailable', reason: ERR_COMMANDCODE_CONTROL });
    expect(registry.control({ agentId: CC, resume: CC_SESSION })).toEqual({ error: 'unavailable', reason: ERR_COMMANDCODE_CONTROL });
    expect(registry.inbox({ session: CC_SESSION })).toEqual([]);
  });
});

describe('MessageRegistry: anexos', () => {
  const uploaded = async (store: AttachmentStore) => (await uploadAttachment(store)).id;

  it('recusa de agente/limite não consome uploads; IDs inválidos são atômicos', async () => {
    const attachments = attachmentStore();
    const { registry } = setup({ attachments, writeAttachments: async () => ({ paths: ['/tmp/nota.txt'] }) });
    const id = await uploaded(attachments);
    expect(registry.send({ agentId: MAIN, text: '', attachments: [id] })).toHaveProperty('error');
    registry.inbox({ session: SESSION });
    expect(() => registry.send({ agentId: MAIN, text: '', attachments: [id, id] })).toThrow(/inválidos/);
    expect(() => registry.send({ agentId: MAIN, text: '', attachments: [id, 'missing'] })).toThrow(/expirou/);
    for (let i = 0; i < MAX_OPEN; i++) registry.send({ agentId: MAIN, text: 'ocupado' });
    expect(registry.send({ agentId: MAIN, text: '', attachments: [id] })).toEqual({ error: 'too-many' });
    expect(attachments.take([id], 5, 'messages')).toHaveLength(1);
  });

  it('preparação bloqueia inbox e mantém ordem; só entrega após gravar', async () => {
    const attachments = attachmentStore();
    const { promise, resolve: complete } = Promise.withResolvers<{ paths: string[] }>();
    const { registry } = setup({ attachments, writeAttachments: () => promise });
    registry.inbox({ session: SESSION });
    const id = sent(registry.send({ agentId: MAIN, text: '', attachments: [await uploaded(attachments)] }));
    const next = sent(registry.send({ agentId: MAIN, text: 'depois' }));
    expect(registry.get(id)?.status).toBe('queued');
    expect(registry.inbox({ session: SESSION })).toEqual([]);
    complete({ paths: ['/home/test/.habblaud/attachments/uuid/nota.txt'] });
    await Promise.resolve();
    const inbox = registry.inbox({ session: SESSION });
    expect(inbox.map((m) => m.id)).toEqual([id, next]);
    expect(inbox[0].text).toContain('/home/test/.habblaud/attachments/uuid/nota.txt');
  });

  it('STOP e aside passam durante preparação sem reordenar textos comuns', async () => {
    const attachments = attachmentStore();
    const { promise, resolve: complete } = Promise.withResolvers<{ paths: string[] }>();
    const { registry, office } = setup({ attachments, writeAttachments: () => promise });
    office.addMain({ id: 'omp', provider: 'omp', account: '.omp', sessionId: 'omp-session', cwd: '/p', role: 'main', startedAt: 0, status: 'idle' });
    registry.inbox({ session: 'omp-session' });
    const attachment = sent(registry.send({ agentId: 'omp', text: '', attachments: [await uploaded(attachments)], deliverAs: 'steer' }));
    const later = sent(registry.send({ agentId: 'omp', text: 'depois do anexo' }));
    const stop = sent(registry.control({ agentId: 'omp', stop: true }));
    const request = { topicId: 'topic', turnId: 'turn', index: 0, question: 'estado?', history: [] };
    const aside = sent(registry.aside('omp', request));
    expect(registry.inbox({ session: 'omp-session' })).toEqual([
      { id: stop, text: '', control: { stop: true } },
      { id: aside, text: '', aside: request },
    ]);
    expect(registry.get(attachment)?.status).toBe('queued');
    expect(registry.get(later)?.status).toBe('queued');
    complete({ paths: ['/tmp/nota.txt'] });
    await Promise.resolve();
    const inbox = registry.inbox({ session: 'omp-session' });
    expect(inbox.map((message) => message.id)).toEqual([attachment, later]);
    expect(inbox[0].text).toContain('/tmp/nota.txt');
    expect(inbox[0].deliverAs).toBe('steer');
    expect(inbox[1].deliverAs).toBe('followUp');
    expect(inbox[1].text).toBe('depois do anexo');
  });

  it.each(['changed', 'gone', 'timeout', 'disk'] as const)('%s durante gravação falha sem entregar e libera held', async (cause) => {
    const attachments = new AttachmentStore({ dir: tempDir().dir, maxBytes: 8 });
    const { promise, resolve: complete } = Promise.withResolvers<{ paths: string[] } | { error: string; status: number }>();
    const { registry, office, clock } = setup({ attachments, writeAttachments: () => promise });
    registry.inbox({ session: SESSION });
    const id = sent(registry.send({ agentId: MAIN, text: '', attachments: [await uploaded(attachments)] }));
    await expect(uploadAttachment(attachments)).rejects.toHaveProperty('status', 429);
    if (cause === 'changed') office.switchSession(MAIN, 'sess-nova');
    if (cause === 'gone') office.closeMain(MAIN);
    if (cause === 'timeout') {
      clock.advance(QUEUED_TIMEOUT_MS);
      registry.tick();
      await expect(uploadAttachment(attachments)).rejects.toHaveProperty('status', 429);
    }
    complete(cause === 'disk' ? { error: 'disk full', status: 500 } : { paths: ['/tmp/nota.txt'] });
    await Promise.resolve();
    expect(registry.get(id)?.status).toBe('failed');
    expect(registry.inbox({ session: SESSION })).toEqual([]);
    expect(registry.inbox({ session: 'sess-nova' })).toEqual([]);
    registry.ack({ session: SESSION, results: [{ id, ok: true }] });
    expect(registry.get(id)?.status).toBe('failed');
    expect(await uploadAttachment(attachments)).toHaveProperty('id');
  });

  it('preparação não vaza pelo Codex Node nem bridge', async () => {
    for (const node of [false, true]) {
      const attachments = attachmentStore();
      const runs: string[] = [];
      const { promise, resolve: complete } = Promise.withResolvers<{ paths: string[] }>();
      const { registry, office } = setup({
        attachments,
        writeAttachments: () => promise,
        codex: { homeOf: () => '/home/test/.codex', ...(node ? { run: async (r) => { runs.push(r.text); return { ok: true as const }; } } : {}) },
      });
      office.addMain({ id: 'codex', provider: 'codex', account: '.codex', sessionId: 'thread', cwd: '/p', role: 'main', startedAt: 0, status: 'idle' });
      registry.codexPoll({});
      registry.send({ agentId: 'codex', text: '', attachments: [await uploaded(attachments)] });
      registry.send({ agentId: 'codex', text: 'depois' });
      expect(registry.codexPoll({})).toEqual([]);
      expect(runs).toEqual([]);
      complete({ paths: ['/tmp/nota.txt'] });
      await Promise.resolve();
      if (node) expect(runs[0]).toContain('/tmp/nota.txt');
      else expect(registry.codexPoll({})[0].text).toContain('/tmp/nota.txt');
    }
  });
});

describe('MessageRegistry: idempotência (clientRequestId)', () => {
  it('reenvio com mesmo clientRequestId retorna a mesma OutboxMessage sem duplicar nem contar contra MAX_OPEN', () => {
    const { registry, clock } = setup();
    registry.inbox({ session: SESSION });
    const first = registry.send({ agentId: MAIN, text: 'primeira', clientRequestId: 'req_1-abc' });
    if (!('message' in first)) throw new Error('esperava sucesso');
    for (let i = 1; i < MAX_OPEN; i++) {
      expect('message' in registry.send({ agentId: MAIN, text: `extra-${i}` })).toBe(true);
    }
    clock.advance(1_000);
    // Mesmo com a fila em MAX_OPEN, o reenvio idempotente retorna a mesma mensagem.
    const retry = registry.send({ agentId: MAIN, text: 'primeira', clientRequestId: 'req_1-abc' });
    expect(retry).toEqual(first);
    // Nova chave com a fila cheia ainda dá too-many.
    expect(registry.send({ agentId: MAIN, text: 'nova', clientRequestId: 'req-other' })).toEqual({ error: 'too-many' });
    const batch = registry.inbox({ session: SESSION });
    expect(batch).toHaveLength(MAX_OPEN);
    expect(batch[0]!.id).toBe(first.message.id);
    // Mesmo depois de enviada/confirmada, o reenvio dentro do TTL retorna a mensagem original sem re-enfileirar.
    registry.ack({ session: SESSION, results: [{ id: first.message.id, ok: true }] });
    expect(registry.send({ agentId: MAIN, text: 'primeira', clientRequestId: 'req_1-abc' })).toEqual(first);
    expect(registry.inbox({ session: SESSION })).toEqual([]);
  });

  it('isola clientRequestId por agente e sessão e não grava erros', () => {
    const { office, registry } = setup();
    // Sem plugin conectado (unavailable / 409): não grava.
    expect(registry.send({ agentId: MAIN, text: 'antes', clientRequestId: 'req-fail' })).toMatchObject({ error: 'unavailable' });
    expect(registry.send({ agentId: 'nao-existe', text: 'antes', clientRequestId: 'req-404' })).toEqual({ error: 'not-found' });
    registry.inbox({ session: SESSION });
    registry.inbox({ session: 'sess-2' });
    const okAfterFail = registry.send({ agentId: MAIN, text: 'agora vai', clientRequestId: 'req-fail' });
    expect('message' in okAfterFail).toBe(true);

    // Mesmo clientRequestId para outro agente gera outra mensagem e não vaza a do primeiro.
    const a = registry.send({ agentId: MAIN, text: 'para A', clientRequestId: 'shared-key' });
    const b = registry.send({ agentId: OTHER, text: 'para B', clientRequestId: 'shared-key' });
    if (!('message' in a) || !('message' in b)) throw new Error('esperava sucesso');
    expect(b.message.id).not.toBe(a.message.id);
    expect(b.message.agentId).toBe(OTHER);
    expect(registry.send({ agentId: MAIN, text: 'para A', clientRequestId: 'shared-key' })).toEqual(a);

    // Após troca de sessão (/clear), a chave da sessão antiga não retorna a mensagem antiga.
    office.switchSession(MAIN, 'sess-nova');
    registry.inbox({ session: 'sess-nova' });
    const afterClear = registry.send({ agentId: MAIN, text: 'nova sessão', clientRequestId: 'shared-key' });
    if (!('message' in afterClear)) throw new Error('esperava sucesso');
    expect(afterClear.message.id).not.toBe(a.message.id);
  });

  it('descarta chaves expiradas após TTL e remove as mais antigas acima de 500 entradas', () => {
    const { registry, clock } = setup();
    registry.inbox({ session: SESSION });
    const first = registry.send({ agentId: MAIN, text: 'ttl', clientRequestId: 'req-ttl' });
    if (!('message' in first)) throw new Error('esperava sucesso');
    // Consome e confirma a mensagem para não falhar por QUEUED_TIMEOUT_MS ao avançar o relógio.
    const initialBatch = registry.inbox({ session: SESSION });
    registry.ack({ session: SESSION, results: [{ id: initialBatch[0]!.id, ok: true }] });
    clock.advance(IDEMPOTENCY_TTL_MS - 1);
    expect(registry.send({ agentId: MAIN, text: 'ttl', clientRequestId: 'req-ttl' })).toEqual(first);
    clock.advance(1);
    registry.tick();
    // Renova presença (PRESENCE_MS já expirou ao avançar 10 min) para testar criação de nova mensagem.
    registry.inbox({ session: SESSION });
    const renewed = registry.send({ agentId: MAIN, text: 'ttl-novo', clientRequestId: 'req-ttl' });
    if (!('message' in renewed)) throw new Error('esperava sucesso');
    expect(renewed.message.id).not.toBe(first.message.id);
    const renewedBatch = registry.inbox({ session: SESSION });
    registry.ack({ session: SESSION, results: [{ id: renewedBatch[0]!.id, ok: true }] });

    // Limite de 500 entradas: envia 501 mensagens distintas e confirma que a 1ª saiu do cache.
    const ids: string[] = [];
    for (let i = 0; i <= IDEMPOTENCY_MAX_ENTRIES; i++) {
      const r = registry.send({ agentId: MAIN, text: `m-${i}`, clientRequestId: `k-${i}` });
      if (!('message' in r)) throw new Error(`falhou em ${i}: ${JSON.stringify(r)}`);
      ids.push(r.message.id);
      const polled = registry.inbox({ session: SESSION });
      registry.ack({ session: SESSION, results: polled.map((m) => ({ id: m.id, ok: true })) });
    }
    const newestRetry = registry.send({ agentId: MAIN, text: 'retry-last', clientRequestId: `k-${IDEMPOTENCY_MAX_ENTRIES}` });
    if (!('message' in newestRetry)) throw new Error('esperava sucesso');
    expect(newestRetry.message.id).toBe(ids[IDEMPOTENCY_MAX_ENTRIES]);

    const evictedRetry = registry.send({ agentId: MAIN, text: 'retry-first', clientRequestId: 'k-0' });
    if (!('message' in evictedRetry)) throw new Error('esperava sucesso');
    expect(evictedRetry.message.id).not.toBe(ids[0]);
  });

  it('rejeita clientRequestId inválido com InvalidRequest', () => {
    const { registry } = setup();
    registry.inbox({ session: SESSION });
    for (const bad of ['', ' ', 'com espaço', 'a/b', 'a.b', 'x'.repeat(65), 123, null, {}]) {
      expect(() => registry.send({ agentId: MAIN, text: 'oi', clientRequestId: bad })).toThrow(/clientRequestId/);
    }
  });
});
