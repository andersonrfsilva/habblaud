import { describe, expect, it } from 'vitest';
import { answerWhere, questionAnswerHint, thinkingLabel } from './drawer';

describe('dica de perguntas na gaveta', () => {
  it('orienta ao terminal quando há perguntas ocultas', () => {
    expect(questionAnswerHint(2, 3, false, false, true)).toBe('Esta pergunta só se responde no terminal: são 5 perguntas e o escritório mostra 2.');
    expect(questionAnswerHint(2, 3, false, false, false)).toContain('terminal');
  });

  it('não mostra a dica de perguntas ocultas sem perguntas visíveis, no demo ou com permissão aberta', () => {
    expect(questionAnswerHint(0, 3, false, false, false)).toBeNull();
    expect(questionAnswerHint(2, 3, true, false, false)).toBeNull();
    expect(questionAnswerHint(2, 3, false, true, false)).toBeNull();
  });

  it('mostra a dica do plugin quando todas as perguntas estão visíveis', () => {
    expect(questionAnswerHint(2, 0, false, false, true)).toContain('plugin habblaud-permissoes');
    expect(questionAnswerHint(2, 0, false, false, false)).toBeNull();
  });
});

describe('aviso e raciocínio na gaveta', () => {
  it('nomeia o Command Code no aviso', () => {
    expect(answerWhere('commandcode', 'Conta 1')).toBe('ao Command Code');
    expect(answerWhere('omp', 'Conta 1')).toBe('ao omp');
  });

  it('mostra o padrão do modelo só no Command Code sem nível', () => {
    expect(thinkingLabel('commandcode', undefined)).toBe('Padrão do modelo');
    expect(thinkingLabel('commandcode', 'high')).toBe('high');
    expect(thinkingLabel('omp', undefined)).toBe('');
    expect(thinkingLabel('omp', 'low')).toBe('low');
  });
});
