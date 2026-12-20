import { describe, expect, it } from 'vitest';
import { parseOmpEvent } from './omp-events';

const base = { sessionId: 's1', at: 1 };

describe('parseOmpEvent: models', () => {
  it('aceita models em session_start, descarta itens grandes ou não-texto e limita a 1000', () => {
    const models = ['a/b', 'x'.repeat(201), 5, ...Array.from({ length: 1_100 }, (_, i) => `p/m${i}`)];
    const ev = parseOmpEvent({ ...base, event: 'session_start', models });
    expect(ev?.models?.[0]).toBe('a/b');
    expect(ev?.models?.includes('x'.repeat(201))).toBe(false);
    // o corte de 1000 vem antes do filtro: 3 itens iniciais + 997 válidos, 2 deles inválidos
    expect(ev!.models!.length).toBe(998);
  });

  it('aceita models no heartbeat e ignora nos outros eventos', () => {
    expect(parseOmpEvent({ ...base, event: 'heartbeat', models: ['a/b'] })?.models).toEqual(['a/b']);
    expect(parseOmpEvent({ ...base, event: 'agent_start', models: ['a/b'] })?.models).toBeUndefined();
  });

  it('aceita prices dos ids de models e recusa preço inválido, id fora da lista ou sem models', () => {
    const prices = { 'a/b': { input: 0.15, output: 0.6 } };
    expect(parseOmpEvent({ ...base, event: 'heartbeat', models: ['a/b', 'c/d'], prices })?.prices).toEqual(prices);
    expect(parseOmpEvent({ ...base, event: 'heartbeat', models: ['a/b'], prices: { 'a/b': { input: -1, output: 1 } } })).toBeUndefined();
    expect(parseOmpEvent({ ...base, event: 'heartbeat', models: ['a/b'], prices: { 'x/y': { input: 1, output: 1 } } })).toBeUndefined();
    expect(parseOmpEvent({ ...base, event: 'agent_start', prices })).toBeUndefined();
  });
});

describe('parseOmpEvent: context', () => {
  it('aceita tokens e janela inteiros (janela > 0); fora disso, sem context', () => {
    expect(parseOmpEvent({ ...base, event: 'heartbeat', context: { tokens: 10, window: 100 } })?.context).toEqual({ tokens: 10, window: 100 });
    for (const context of [{ tokens: -1, window: 100 }, { tokens: 1, window: 0 }, { tokens: 1.5, window: 100 }, { tokens: '1', window: 100 }, null]) {
      expect(parseOmpEvent({ ...base, event: 'heartbeat', context })?.context, JSON.stringify(context)).toBeUndefined();
    }
  });

  it('aceita partes inteiras com soma exata; partes inválidas não descartam os totais', () => {
    const context = { tokens: 10, window: 100 };
    const parts = { system: 4, user: 2, assistant: 1, thinking: 0, tools: 3 };
    const event = { ...base, event: 'heartbeat' };
    expect(parseOmpEvent({ ...event, context: { ...context, parts } })?.context).toEqual({ ...context, parts });
    for (const invalid of [
      { ...parts, system: 5 },
      { ...parts, thinking: undefined },
      { ...parts, system: 5, thinking: -1 },
      { ...parts, system: 3.5, thinking: 0.5 },
      { ...parts, system: Number.MAX_SAFE_INTEGER + 1 },
    ]) {
      expect(parseOmpEvent({ ...event, context: { ...context, parts: invalid } })?.context).toEqual(context);
    }
  });
});

describe('parseOmpEvent: sub_context', () => {
  const event = { ...base, event: 'sub_context', sessionFile: '/s/Sub.jsonl', context: { tokens: 0, window: 200_000 } };

  it('aceita o id do principal, o arquivo do subagente e o contexto', () => {
    expect(parseOmpEvent(event)).toEqual(event);
  });

  it('rejeita caminho ou contexto ausente ou fora dos limites', () => {
    expect(parseOmpEvent({ ...event, sessionFile: undefined })).toBeUndefined();
    expect(parseOmpEvent({ ...event, sessionFile: 'x'.repeat(4_097) })).toBeUndefined();
    expect(parseOmpEvent({ ...event, context: undefined })).toBeUndefined();
    expect(parseOmpEvent({ ...event, context: { tokens: Number.MAX_SAFE_INTEGER + 1, window: 200_000 } })).toBeUndefined();
  });
});

describe('parseOmpEvent: prediction', () => {
  const event = { ...base, event: 'prediction' };

  it('aceita até 4 sugestões de uma linha; lista vazia limpa', () => {
    expect(parseOmpEvent({ ...event, predictions: [' roda os testes ', 'faz o commit'] })?.predictions).toEqual(['roda os testes', 'faz o commit']);
    expect(parseOmpEvent({ ...event, predictions: [] })?.predictions).toEqual([]);
  });

  it('rejeita lista ausente, longa demais ou com item inválido', () => {
    for (const predictions of [undefined, 'x', ['a', 'b', 'c', 'd', 'e'], ['a\nb'], [''], [42], ['x'.repeat(501)]]) {
      expect(parseOmpEvent({ ...event, predictions }), JSON.stringify(predictions)).toBeUndefined();
    }
  });
});

describe('projectBinding', () => {
  it('aceita estados válidos e recusa raiz relativa, grande ou estado desconhecido', () => {
    const event = { ...base, event: 'heartbeat' };
    for (const binding of [{ state: 'pending' }, { state: 'ambiguous' }, { state: 'bound', root: '/project' }]) {
      expect(parseOmpEvent({ ...event, projectBinding: binding })?.projectBinding).toEqual(binding);
    }
    for (const binding of [{ state: 'bound', root: 'relative' }, { state: 'bound', root: '/' + 'x'.repeat(4096) }, { state: 'other' }]) {
      expect(parseOmpEvent({ ...event, projectBinding: binding })).toBeUndefined();
    }
    expect(parseOmpEvent(event)?.projectBinding).toBeUndefined();
  });
  it('workProject só com caminho absoluto', () => {
    const event = { ...base, event: 'heartbeat' };
    expect(parseOmpEvent({ ...event, workProject: '/p/x' })?.workProject).toBe('/p/x');
    expect(parseOmpEvent({ ...event, workProject: 'x' })?.workProject).toBeUndefined();
  });
});

describe('parseOmpEvent: skills', () => {
  const event = { ...base, event: 'skills_catalog', sessionId: '01a20000-0000-7000-8000-000000000001' };

  it('preserva referências e descarta dados alheios ao catálogo (inclusive caminhos)', () => {
    expect(parseOmpEvent({ ...event, skills: [{ name: 'equipe/revisão:2', description: 'Verifica', path: '/segredo', text: 'prompt' }] })?.skills)
      .toEqual([{ name: 'equipe/revisão:2', description: 'Verifica' }]);
    expect(parseOmpEvent({ ...event, skills: [] })?.skills).toEqual([]);
    expect(parseOmpEvent({ ...event, skills: null })?.skills).toBeNull();
    expect(parseOmpEvent({ ...event, event: 'heartbeat', skills: [{ name: 'valid' }] })?.skills).toBeUndefined();
  });

  it('rejeita identidade e catálogos fora do contrato', () => {
    expect(parseOmpEvent({ ...event, sessionId: 'inválida', skills: [] })).toBeUndefined();
    for (const skills of [
      undefined, [{ name: 'x/y/z' }], [{ name: 'x/%2e' }], [{ name: '..' }], [{ name: 'x'.repeat(161) }],
      [{ name: 'x', description: 'texto\ninjetado' }], [{ name: 'x', description: 'x'.repeat(257) }],
      [{ name: 'x' }, { name: 'x' }], Array.from({ length: 257 }, (_, i) => ({ name: `x-${i}` })),
    ]) expect(parseOmpEvent({ ...event, skills })).toBeUndefined();
  });
});
