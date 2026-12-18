import { describe, expect, it } from 'vitest';
import type { OmpProviderUsage } from '../../../shared/types';
import { UsageHistory } from './usage-history';

const H = 3_600_000;
const RESET = 200 * H;
const read = (at: number, utilization: number, resetsAt = RESET): OmpProviderUsage[] =>
  [{ provider: 'openai-codex', fetchedAt: at, limits: [{ label: '7 days', windowMs: 168 * H, utilization, resetsAt }] }];

describe('UsageHistory', () => {
  it('anota o uso de 24 h antes só quando o histórico cobre esse instante', () => {
    const h = new UsageHistory(null);
    const first = read(40 * H, 10);
    h.annotate('a', first);
    expect(first[0]!.limits[0]!.baselineAt).toBeUndefined();
    h.annotate('a', read(50 * H, 30));
    h.annotate('a', read(60 * H, 30));
    const later = read(70 * H, 35);
    h.annotate('a', later);
    // 24 h antes (46 h) o uso ainda era o de 40 h.
    expect(later[0]!.limits[0]).toMatchObject({ baselineAt: 46 * H, baselineUtilization: 10 });
    const next = read(80 * H, 40);
    h.annotate('a', next);
    expect(next[0]!.limits[0]).toMatchObject({ baselineAt: 56 * H, baselineUtilization: 30 });
  });

  it('janela nova recomeça o histórico', () => {
    const h = new UsageHistory(null);
    h.annotate('a', read(40 * H, 90));
    const renewed = read(70 * H, 5, RESET + 168 * H);
    h.annotate('a', renewed);
    expect(renewed[0]!.limits[0]!.baselineAt).toBeUndefined();
  });
});
