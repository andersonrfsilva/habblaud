import { expect, it } from 'vitest';
import { usageMeters } from './usage';

it('mostra só a janela semanal do Codex e oculta o percentual renovado', () => {
  const usage = { source: 'codex' as const, fetchedAt: 1000, windows: [{ windowMinutes: 10080, usedPercent: 40, resetsAt: 2000 }] };
  const meters = usageMeters({ usage }, 3000);
  expect(meters).toHaveLength(1);
  expect(meters[0].label).toBe('Semana');
  expect(meters[0].view).toMatchObject({ pct: null, renewed: true });
});
