import { describe, expect, it } from 'vitest';
import { modelPriceSuffix } from './model-prices';

describe('modelPriceSuffix', () => {
  it('formata US$ por 1M com até 3 casas, sem zeros à direita; os dois zero = grátis; sem preço = vazio', () => {
    expect(modelPriceSuffix({ input: 0.15, output: 0.6 }, 'grátis')).toBe(' · $0.15 / $0.6');
    expect(modelPriceSuffix({ input: 2, output: 10 }, 'grátis')).toBe(' · $2 / $10');
    expect(modelPriceSuffix({ input: 0.0376, output: 1.23456 }, 'grátis')).toBe(' · $0.038 / $1.235');
    expect(modelPriceSuffix({ input: 0, output: 0.5 }, 'grátis')).toBe(' · $0 / $0.5');
    expect(modelPriceSuffix({ input: 0, output: 0 }, 'grátis')).toBe(' · grátis');
    expect(modelPriceSuffix(undefined, 'grátis')).toBe('');
  });
});
