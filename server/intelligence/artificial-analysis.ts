// Índice de inteligência dos modelos: o Artificial Analysis Intelligence Index, do plano grátis da API deles
// (GET https://artificialanalysis.ai/api/v2/language/models/free, paginado, chave em `x-api-key`). Só liga com a
// chave em ARTIFICIAL_ANALYSIS_API_KEY: sem ela, nada sai do computador. Uma consulta completa (4 páginas hoje) a cada
// 24 h, 1 h depois de uma falha; o limite grátis é 100 pedidos por dia. O resultado fica em
// <dataDir>/artificial-analysis.json, para um reinício não repetir a consulta. A API exige crédito visível: os
// clientes citam "Artificial Analysis" na dica do seletor de modelos.
import { mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { dirname } from 'node:path';
import { tr } from '../../shared/i18n';
import { errMsg, log } from '../log';

export const FETCH_EVERY_MS = 24 * 3_600_000;
export const RETRY_MS = 3_600_000;
const FIRST_DELAY_MS = 5_000;
const TIMEOUT_MS = 20_000;
/** Teto de páginas por consulta (200 modelos cada): uma resposta que nunca termina não gasta o limite do dia. */
const MAX_PAGES = 10;
const URL = 'https://artificialanalysis.ai/api/v2/language/models/free';

interface Cached {
  fetchedAt: number;
  /** slug do Artificial Analysis -> índice (0 a 100). */
  scores: Record<string, number>;
}

/**
 * Slug do Artificial Analysis para um id de modelo do omp ou do Command Code: sem o provedor (`anthropic/`), sem
 * o sufixo de variante (`:free`), minúsculo, e tudo que não é letra ou dígito vira hífen ("deepseek-v4.1-flash" ->
 * "deepseek-v4-1-flash"). Só casa o nome exato: o slug sem sufixo de esforço é o do esforço máximo.
 */
export function aaSlug(model: string): string {
  return model.slice(model.lastIndexOf('/') + 1).split(':')[0].toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '');
}

export interface ModelIntelligenceOptions {
  /** ARTIFICIAL_ANALYSIS_API_KEY; ausente = desligado. */
  apiKey?: string;
  /** Onde guardar o último resultado; null = só em memória (testes). */
  file: string | null;
  fetch?: typeof fetch;
  now?: () => number;
  /** Os índices mudaram (o servidor recalcula os agentes). */
  onChange?: () => void;
}

export class ModelIntelligence {
  private cache: Cached | null = null;
  private timer: NodeJS.Timeout | undefined;
  private readonly fetchFn: typeof fetch;
  private readonly now: () => number;

  constructor(private readonly opts: ModelIntelligenceOptions) {
    this.fetchFn = opts.fetch ?? fetch;
    this.now = opts.now ?? Date.now;
  }

  /** Índice de cada modelo de `models` que o Artificial Analysis avaliou; nenhum = undefined. */
  lookup(models: readonly string[] | undefined): Record<string, number> | undefined {
    const scores = this.cache?.scores;
    if (!scores || !models) return undefined;
    let out: Record<string, number> | undefined;
    for (const model of models) {
      const score = scores[aaSlug(model)];
      if (score !== undefined) (out ??= {})[model] = score;
    }
    return out;
  }

  load(): void {
    if (!this.opts.file || !this.opts.apiKey) return;
    try {
      const j = JSON.parse(readFileSync(this.opts.file, 'utf8')) as Partial<Cached>;
      if (typeof j.fetchedAt !== 'number' || !Number.isFinite(j.fetchedAt) || !j.scores || typeof j.scores !== 'object') return;
      this.cache = { fetchedAt: j.fetchedAt, scores: validScores(Object.entries(j.scores)) };
    } catch (err) {
      if ((err as NodeJS.ErrnoException).code !== 'ENOENT') log.warn(tr('{0} ilegível ({1}); consultando de novo.', [this.opts.file, errMsg(err)]));
    }
  }

  start(): void {
    if (!this.opts.apiKey) return;
    const due = this.cache ? this.cache.fetchedAt + FETCH_EVERY_MS - this.now() : 0;
    this.schedule(Math.max(FIRST_DELAY_MS, due));
  }

  stop(): void {
    clearTimeout(this.timer);
    this.timer = undefined;
  }

  /** Uma consulta completa agora (exposta para os testes). */
  async refresh(): Promise<void> {
    try {
      const entries: [string, unknown][] = [];
      for (let page = 1; page <= MAX_PAGES; page++) {
        const res = await this.fetchFn(`${URL}?page=${page}`, {
          headers: { 'x-api-key': this.opts.apiKey!, Accept: 'application/json' },
          redirect: 'error',
          signal: AbortSignal.timeout(TIMEOUT_MS),
        });
        if (!res.ok) throw new Error(tr('o Artificial Analysis respondeu {0}', [res.status]));
        const body = (await res.json()) as { data?: unknown; pagination?: { has_more?: unknown } };
        if (!Array.isArray(body.data)) throw new Error(tr('resposta do Artificial Analysis sem lista de modelos'));
        for (const m of body.data as { slug?: unknown; evaluations?: { artificial_analysis_intelligence_index?: unknown } }[]) {
          if (typeof m?.slug === 'string') entries.push([m.slug, m.evaluations?.artificial_analysis_intelligence_index]);
        }
        if (body.pagination?.has_more !== true) break;
        if (page === MAX_PAGES) throw new Error(tr('paginação incompleta do Artificial Analysis'));
      }
      const before = JSON.stringify(this.cache?.scores ?? null);
      this.cache = { fetchedAt: this.now(), scores: validScores(entries) };
      this.save();
      log.clearOnce('artificial-analysis');
      this.schedule(FETCH_EVERY_MS);
      if (JSON.stringify(this.cache.scores) !== before) this.opts.onChange?.();
    } catch (err) {
      log.warnOnce('artificial-analysis', tr('Consulta do índice de inteligência falhou: {0}.', [errMsg(err)]));
      this.schedule(RETRY_MS);
    }
  }

  private save(): void {
    const file = this.opts.file;
    if (!file || !this.cache) return;
    try {
      mkdirSync(dirname(file), { recursive: true });
      const tmp = `${file}.tmp`;
      writeFileSync(tmp, `${JSON.stringify(this.cache)}\n`);
      renameSync(tmp, file);
    } catch (err) {
      log.warnOnce('artificial-analysis:save', tr('Não deu para gravar {0}: {1}.', [file, errMsg(err)]));
    }
  }

  private schedule(ms: number): void {
    this.stop();
    this.timer = setTimeout(() => void this.refresh(), Math.min(ms, 2 ** 31 - 1));
    this.timer.unref?.();
  }
}

/** Só índices finitos de 0 a 100, arredondados; slugs com até 200 caracteres. */
function validScores(entries: [string, unknown][]): Record<string, number> {
  const out: Record<string, number> = {};
  for (const [slug, v] of entries) {
    if (slug.length <= 200 && typeof v === 'number' && Number.isFinite(v) && v >= 0 && v <= 100) out[slug] = Math.round(v);
  }
  return out;
}
