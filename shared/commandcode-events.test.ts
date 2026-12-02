import { describe, expect, it } from 'vitest';
import { matchCommandCodePrices, parseCommandCodeEvent } from './commandcode-events';

const SID = '0f8e4c2a-1b3d-4e5f-8a9b-0c1d2e3f4a5b';
const p = (inputCost: unknown, outputCost: unknown) => ({ inputCost, outputCost, cacheReadCost: 0 });

describe('matchCommandCodePrices', () => {
  const catalog = {
    data: [
      { id: 'claude-sonnet-5-5', pricing: p(3, 15) },
      { id: 'zai-org/GLM-5.3', pricing: p(0.6, 2.2) },
      { id: 'other/kimi-k3', pricing: p(1, 4) },
      { id: 'broken', pricing: p('1', 2) },
    ],
  };

  it('casa o id inteiro, sem diferença de caixa, ou o último segmento; sem preço fica de fora', () => {
    expect(matchCommandCodePrices(['claude-sonnet-5-5', 'ZAI-ORG/glm-5.3', 'moonshot/kimi-k3', 'claude-haiku-4-5', 'broken'], catalog)).toEqual({
      'claude-sonnet-5-5': { input: 3, output: 15 },
      'ZAI-ORG/glm-5.3': { input: 0.6, output: 2.2 },
      'moonshot/kimi-k3': { input: 1, output: 4 },
    });
  });

  it('aceita a lista pura e ignora catálogo fora do formato', () => {
    expect(matchCommandCodePrices(['a'], [{ id: 'a', pricing: p(0, 0) }])).toEqual({ a: { input: 0, output: 0 } });
    for (const bad of [undefined, null, 'x', { data: 'x' }, [null, 5, { id: 'a' }]]) expect(matchCommandCodePrices(['a'], bad)).toEqual({});
  });
});

describe('parseCommandCodeEvent: prices', () => {
  const base = { event: 'session_start', sessionId: SID, at: 1, models: ['a/b', 'c'] };

  it('aceita prices dos ids de models no session_start', () => {
    expect(parseCommandCodeEvent({ ...base, prices: { c: { input: 0, output: 1.5 } } })?.prices).toEqual({ c: { input: 0, output: 1.5 } });
  });

  it('recusa preço inválido, id fora de models, sem models ou fora do session_start', () => {
    expect(parseCommandCodeEvent({ ...base, prices: { c: { input: Infinity, output: 1 } } })).toBeUndefined();
    expect(parseCommandCodeEvent({ ...base, prices: { c: { input: 1 } } })).toBeUndefined();
    expect(parseCommandCodeEvent({ ...base, prices: { x: { input: 1, output: 1 } } })).toBeUndefined();
    expect(parseCommandCodeEvent({ ...base, prices: [] })).toBeUndefined();
    expect(parseCommandCodeEvent({ event: 'session_start', sessionId: SID, at: 1, prices: {} })).toBeUndefined();
    expect(parseCommandCodeEvent({ event: 'heartbeat', sessionId: SID, at: 1, prices: {} })).toBeUndefined();
  });
});
