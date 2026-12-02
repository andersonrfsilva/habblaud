// Preço dos modelos (US$ por 1M tokens) que os mods do omp e do Command Code mandam com a lista de modelos e que os
// seletores mostram. Sem dependências: roda também dentro dos mods.

export interface ModelPrice {
  input: number;
  output: number;
}

export type ModelPrices = Record<string, ModelPrice>;

function isPrice(v: unknown): v is number {
  return typeof v === 'number' && Number.isFinite(v) && v >= 0;
}

/** Valida `prices` de um evento: só ids de `models`, só números finitos >= 0; qualquer coisa fora = undefined. */
export function parseModelPrices(raw: unknown, models: readonly string[]): ModelPrices | undefined {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return undefined;
  const entries = Object.entries(raw as Record<string, unknown>);
  if (entries.length > models.length) return undefined;
  const out: ModelPrices = {};
  for (const [id, p] of entries) {
    const r = p && typeof p === 'object' ? (p as Record<string, unknown>) : undefined;
    if (!models.includes(id) || !r || !isPrice(r.input) || !isPrice(r.output)) return undefined;
    out[id] = { input: r.input, output: r.output };
  }
  return out;
}

/** `{input, output}` de um custo com números finitos >= 0; senão undefined. */
export function modelPrice(cost: unknown): ModelPrice | undefined {
  const r = cost && typeof cost === 'object' ? (cost as Record<string, unknown>) : undefined;
  return r && isPrice(r.input) && isPrice(r.output) ? { input: r.input, output: r.output } : undefined;
}

const usd = (n: number): string => `$${Number(n.toFixed(3))}`;

/** Índice de inteligência (Artificial Analysis) por modelo: só números finitos 0–100, arredondados; o resto some. */
export function parseModelIntelligence(raw: unknown): Record<string, number> {
  const out: Record<string, number> = {};
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return out;
  for (const [id, v] of Object.entries(raw as Record<string, unknown>)) {
    if (typeof v === 'number' && Number.isFinite(v) && v >= 0 && v <= 100) out[id] = Math.round(v);
  }
  return out;
}

/** Sufixo do seletor: ` · $0.15 / $0.6`; os dois zero = ` · <free>`; sem preço = ''; com índice, + ` · IA <n>`. */
export function modelPriceSuffix(price: ModelPrice | undefined, free: string, intelligence?: number): string {
  const ia = intelligence === undefined ? '' : ` · IA ${intelligence}`;
  if (!price) return ia;
  if (price.input === 0 && price.output === 0) return ` · ${free}${ia}`;
  return ` · ${usd(price.input)} / ${usd(price.output)}${ia}`;
}

/**
 * Ordem "Preço" dos seletores: entrada + saída crescente, depois entrada, depois id; sem preço vão para o fim, na
 * ordem original. `keep` (o modelo atual) entra se faltar na lista.
 */
export function sortModelsByPrice(models: readonly string[], prices: ModelPrices, keep?: string): string[] {
  const ids = [...new Set(keep ? [...models, keep] : models)];
  const priced = ids.filter((id) => prices[id]);
  priced.sort((a, b) => prices[a].input + prices[a].output - (prices[b].input + prices[b].output) || prices[a].input - prices[b].input || (a < b ? -1 : a > b ? 1 : 0));
  return [...priced, ...ids.filter((id) => !prices[id])];
}
