import { describe, expect, it } from 'vitest';
import type { OmpProviderUsage } from '../../../shared/types';
import { UsageHistory } from './usage-history';

const H = 3_600_000;
const M = 60_000;
const RESET = 200 * H;
const read = (at: number, utilization: number, resetsAt = RESET): OmpProviderUsage[] =>
  [{ provider: 'openai-codex', fetchedAt: at, limits: [{ label: '7 days', windowMs: 168 * H, utilization, resetsAt }] }];
const limit = (r: OmpProviderUsage[]) => r[0]!.limits[0]!;

/** Leituras a cada 5 min de `from` a `to`, com o uso dado por `used(at)`. */
function poll(h: UsageHistory, from: number, to: number, used: (at: number) => number): void {
  for (let at = from; at <= to; at += 5 * M) h.annotate('a', read(at, used(at)));
}

describe('UsageHistory', () => {
  it('anota o uso de 24 h antes quando há leituras contínuas nesse instante', () => {
    const h = new UsageHistory(null);
    poll(h, 40 * H, 70 * H, (at) => (at < 50 * H ? 10 : 30));
    const now = read(70 * H + 5 * M, 35);
    h.annotate('a', now);
    expect(limit(now)).toMatchObject({ baselineAt: 46 * H + 5 * M, baselineUtilization: 10 });
    const later = read(74 * H + 5 * M, 36);
    poll(h, 70 * H + 10 * M, 74 * H, () => 35);
    h.annotate('a', later);
    expect(limit(later)).toMatchObject({ baselineAt: 50 * H + 5 * M, baselineUtilization: 30 });
  });

  it('sem leitura perto do corte (hiato sem sessão aberta), não anota base', () => {
    const h = new UsageHistory(null);
    h.annotate('a', read(40 * H, 10));
    // Retomada 30 h depois: o aumento de 10% a 35% pode ter vindo antes ou depois das 46 h.
    const resumed = read(70 * H, 35);
    h.annotate('a', resumed);
    expect(limit(resumed).baselineAt).toBeUndefined();
    // Depois da retomada, só volta a haver base quando o corte cai em leituras contínuas.
    poll(h, 70 * H + 5 * M, 94 * H, () => 40);
    const covered = read(94 * H + 5 * M, 41);
    h.annotate('a', covered);
    expect(limit(covered)).toMatchObject({ baselineAt: 70 * H + 5 * M, baselineUtilization: 40 });
  });

  it('janela nova recomeça o histórico', () => {
    const h = new UsageHistory(null);
    poll(h, 40 * H, 70 * H, () => 90);
    const renewed = read(70 * H + 5 * M, 5, RESET + 168 * H);
    h.annotate('a', renewed);
    expect(limit(renewed).baselineAt).toBeUndefined();
  });
});
