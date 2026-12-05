import { describe, expect, it } from 'vitest';
import { questionAnswerHint } from './drawer';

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
