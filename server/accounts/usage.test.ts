import { expect, it } from 'vitest';
import { rollover } from './usage';

it('preserva a lista de janelas após o reset', () => {
  const windows = [{ windowMinutes: 300, usedPercent: 42, resetsAt: 2000 }];
  const result = rollover({ source: 'codex', fetchedAt: 1000, fiveHour: { utilization: 42, resetsAt: 2000 }, windows }, 3000);
  expect(result.fiveHour).toBeUndefined();
  expect(result.windows).toEqual(windows);
});
