import { describe, expect, it } from 'vitest';
import { modelPriceSuffix, parseModelIntelligence, sortModelsByPrice } from './model-prices';

describe('modelPriceSuffix', () => {
  it('formata US$ por 1M com até 3 casas, sem zeros à direita; os dois zero = grátis; sem preço = vazio', () => {
    expect(modelPriceSuffix({ input: 0.15, output: 0.6 }, 'grátis')).toBe(' · $0.15 / $0.6');
    expect(modelPriceSuffix({ input: 2, output: 10 }, 'grátis')).toBe(' · $2 / $10');
    expect(modelPriceSuffix({ input: 0.0376, output: 1.23456 }, 'grátis')).toBe(' · $0.038 / $1.235');
    expect(modelPriceSuffix({ input: 0, output: 0.5 }, 'grátis')).toBe(' · $0 / $0.5');
    expect(modelPriceSuffix({ input: 0, output: 0 }, 'grátis')).toBe(' · grátis');
    expect(modelPriceSuffix(undefined, 'grátis')).toBe('');
    expect(modelPriceSuffix({ input: 2, output: 10 }, 'grátis', 55)).toBe(' · $2 / $10 · IA 55');
    expect(modelPriceSuffix({ input: 0, output: 0 }, 'grátis', 40)).toBe(' · grátis · IA 40');
    expect(modelPriceSuffix(undefined, 'grátis', 55)).toBe(' · IA 55');
  });

  it('parseModelIntelligence mantém só números finitos 0–100, arredondados', () => {
    expect(parseModelIntelligence({ a: 55, b: 54.6, c: 0, d: 100, e: 101, f: -1, g: '50', h: NaN, i: Infinity, j: null })).toEqual({ a: 55, b: 55, c: 0, d: 100 });
    expect(parseModelIntelligence(undefined)).toEqual({});
    expect(parseModelIntelligence([1, 2])).toEqual({});
  });
});

describe('sortModelsByPrice', () => {
  const prices = {
    'a/caro': { input: 3, output: 15 },
    'a/barato': { input: 0.1, output: 0.4 },
    'b/barato-saida': { input: 0.1, output: 0.2 },
    'c/z': { input: 1, output: 1 },
    'c/y': { input: 1, output: 1 },
    'x/gratis': { input: 0, output: 0 },
    // Entrada mais barata que a de a/barato, mas soma 2.05: vai depois de c/y e c/z (soma 2).
    'e/saida-cara': { input: 0.05, output: 2 },
  };

  it('ordena pela soma entrada + saída, depois entrada, depois id; grátis primeiro; sem preço no fim na ordem original', () => {
    const models = ['s/sem2', 'a/caro', 'c/z', 's/sem1', 'a/barato', 'e/saida-cara', 'x/gratis', 'b/barato-saida', 'c/y'];
    expect(sortModelsByPrice(models, prices)).toEqual(['x/gratis', 'b/barato-saida', 'a/barato', 'c/y', 'c/z', 'e/saida-cara', 'a/caro', 's/sem2', 's/sem1']);
  });

  it('mantém o modelo atual mesmo fora da lista', () => {
    expect(sortModelsByPrice(['a/caro'], prices, 'a/barato')).toEqual(['a/barato', 'a/caro']);
    expect(sortModelsByPrice(['a/caro'], prices, 'q/atual')).toEqual(['a/caro', 'q/atual']);
    expect(sortModelsByPrice(['a/caro', 'q/atual'], prices, 'q/atual')).toEqual(['a/caro', 'q/atual']);
  });
});
