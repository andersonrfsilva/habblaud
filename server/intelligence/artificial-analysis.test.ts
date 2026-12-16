import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { expect, it } from 'vitest';
import { tempDir } from '../test/fixtures';
import { aaSlug, ModelIntelligence } from './artificial-analysis';

it('aaSlug tira provedor e variante, normaliza pontos e caixa', () => {
  expect(aaSlug('anthropic/claude-sonnet-5-5')).toBe('claude-sonnet-5-5');
  expect(aaSlug('deepseek/deepseek-v4.1-flash')).toBe('deepseek-v4-1-flash');
  expect(aaSlug('openrouter/google/Gemini-4-Neon:free')).toBe('gemini-4-neon');
  expect(aaSlug('gpt-6.2-astra')).toBe('gpt-6-2-astra');
});

it('busca todas as páginas, guarda só índices válidos, casa ids pelo slug e sobrevive a um reinício', async () => {
  const tmp = tempDir();
  try {
    const file = join(tmp.dir, 'artificial-analysis.json');
    const pages = [
      { data: [{ slug: 'claude-sonnet-5-5', evaluations: { artificial_analysis_intelligence_index: 55.4 } },
        { slug: 'velho', evaluations: { artificial_analysis_intelligence_index: null } }], pagination: { has_more: true } },
      { data: [{ slug: 'gpt-6-2-astra', evaluations: { artificial_analysis_intelligence_index: 62 } },
        { slug: 'estranho', evaluations: { artificial_analysis_intelligence_index: 140 } }], pagination: { has_more: false } },
    ];
    const urls: string[] = [];
    const keys: string[] = [];
    const fetchFn = (async (url: string, init: RequestInit) => {
      urls.push(url);
      keys.push((init.headers as Record<string, string>)['x-api-key']);
      expect(init.redirect).toBe('error');
      return new Response(JSON.stringify(pages[urls.length - 1]));
    }) as unknown as typeof fetch;
    let changes = 0;
    const intel = new ModelIntelligence({ apiKey: 'k', file, fetch: fetchFn, onChange: () => changes++ });
    await intel.refresh();
    intel.stop();
    expect(urls).toEqual([
      'https://artificialanalysis.ai/api/v2/language/models/free?page=1',
      'https://artificialanalysis.ai/api/v2/language/models/free?page=2',
    ]);
    expect(keys).toEqual(['k', 'k']);
    expect(changes).toBe(1);
    expect(intel.lookup(['anthropic/claude-sonnet-5-5', 'gpt-6.2-astra', 'velho', 'estranho', 'outro'])).toEqual({
      'anthropic/claude-sonnet-5-5': 55,
      'gpt-6.2-astra': 62,
    });
    expect(intel.lookup(['outro'])).toBeUndefined();
    expect(JSON.parse(readFileSync(file, 'utf8')).scores).toEqual({ 'claude-sonnet-5-5': 55, 'gpt-6-2-astra': 62 });

    const again = new ModelIntelligence({ apiKey: 'k', file, fetch: (() => { throw new Error('não deve consultar'); }) as unknown as typeof fetch });
    again.load();
    expect(again.lookup(['claude-sonnet-5-5'])).toEqual({ 'claude-sonnet-5-5': 55 });
  } finally {
    tmp.cleanup();
  }
});

it('a paginação incompleta não substitui o cache válido', async () => {
  const tmp = tempDir();
  const file = join(tmp.dir, 'artificial-analysis.json');
  let hasMore = false;
  const fetchFn = (async () => Response.json({
    data: [{ slug: 'a', evaluations: { artificial_analysis_intelligence_index: hasMore ? 99 : 10 } }],
    pagination: { has_more: hasMore },
  })) as typeof fetch;
  const intel = new ModelIntelligence({ apiKey: 'k', file, fetch: fetchFn });
  try {
    await intel.refresh();
    const saved = readFileSync(file, 'utf8');
    hasMore = true;
    await intel.refresh();
    expect(intel.lookup(['a'])).toEqual({ a: 10 });
    expect(readFileSync(file, 'utf8')).toBe(saved);
  } finally {
    intel.stop();
    tmp.cleanup();
  }
});

it('falha da API mantém os índices anteriores; sem chave não carrega nem consulta', async () => {
  const tmp = tempDir();
  try {
    const file = join(tmp.dir, 'artificial-analysis.json');
    let fail = false;
    const fetchFn = (async () =>
      fail ? new Response('{}', { status: 429 }) : new Response(JSON.stringify({ data: [{ slug: 'a', evaluations: { artificial_analysis_intelligence_index: 10 } }] }))) as unknown as typeof fetch;
    const intel = new ModelIntelligence({ apiKey: 'k', file, fetch: fetchFn });
    await intel.refresh();
    fail = true;
    await intel.refresh();
    intel.stop();
    expect(intel.lookup(['x/a'])).toEqual({ 'x/a': 10 });

    const off = new ModelIntelligence({ file });
    off.load();
    off.start();
    expect(off.lookup(['x/a'])).toBeUndefined();
  } finally {
    tmp.cleanup();
  }
});
