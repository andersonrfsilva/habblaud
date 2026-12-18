// Histórico curto do uso dos limites do omp, persistido em <dataDir>/usage-history.json, para o Zaplaud projetar a cota
// pelo ritmo das últimas 24 h em vez da média desde o início da janela. Guarda só os pontos em que o percentual mudou
// (o valor vale até o ponto seguinte) e anota em cada limite o uso de 24 h antes da leitura (baselineAt/Utilization).
import { mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { dirname } from 'node:path';
import type { OmpProviderUsage } from '../../../shared/types';
import { errMsg, log } from '../../log';
import { tr } from '../../../shared/i18n';

const DAY_MS = 86_400_000;
/** O mesmo reinício pode variar alguns segundos entre leituras (Codex calcula a partir de "reinicia em N s"). */
const SAME_WINDOW_MS = 3_600_000;

interface Track {
  resetsAt: number;
  /** Primeira leitura desta janela: antes dela o histórico não sabe o uso. */
  from: number;
  /** [quando, percentual], só as mudanças, em ordem. */
  points: [number, number][];
}

export class UsageHistory {
  private tracks = new Map<string, Track>();

  /** `file` null = só em memória (testes). */
  constructor(private readonly file: string | null) {}

  load(): void {
    if (!this.file) return;
    try {
      const j = JSON.parse(readFileSync(this.file, 'utf8')) as { tracks?: Record<string, Track> };
      for (const [key, t] of Object.entries(j.tracks ?? {})) {
        if (typeof t?.resetsAt === 'number' && typeof t.from === 'number' && Array.isArray(t.points) && t.points.length) this.tracks.set(key, t);
      }
    } catch (err) {
      if ((err as NodeJS.ErrnoException).code !== 'ENOENT') log.warn(tr('usage-history.json ilegível ({0}); começando do zero.', [errMsg(err)]));
    }
  }

  /** Registra a leitura e anota em cada limite (no lugar) o uso de 24 h antes, quando o histórico cobre esse instante. */
  annotate(accountId: string, providers: OmpProviderUsage[]): void {
    let changed = false;
    for (const p of providers) {
      const at = p.fetchedAt;
      for (const limit of p.limits) {
        const used = limit.utilization;
        const resetsAt = limit.resetsAt;
        if (used === undefined || resetsAt === undefined) continue;
        const key = `${accountId}\n${p.provider}\n${limit.label}`;
        let t = this.tracks.get(key);
        if (!t || Math.abs(t.resetsAt - resetsAt) >= SAME_WINDOW_MS || at < t.points[t.points.length - 1]![0]) {
          t = { resetsAt, from: at, points: [[at, used]] };
          this.tracks.set(key, t);
          changed = true;
        } else if (t.points[t.points.length - 1]![1] !== used) {
          t.points.push([at, used]);
          changed = true;
        }
        t.resetsAt = resetsAt;
        const target = at - DAY_MS;
        if (t.from > target) continue;
        // Último ponto até o alvo: o uso naquele instante. Os anteriores não servem mais.
        let i = 0;
        while (i + 1 < t.points.length && t.points[i + 1]![0] <= target) i++;
        if (i > 0) {
          t.points.splice(0, i);
          changed = true;
        }
        limit.baselineAt = target;
        limit.baselineUtilization = t.points[0]![1];
      }
    }
    // Janelas que já reiniciaram não voltam.
    const now = Math.max(0, ...providers.map((p) => p.fetchedAt));
    for (const [key, t] of this.tracks) if (t.resetsAt < now) changed = this.tracks.delete(key) || changed;
    if (changed) this.flush();
  }

  private flush(): void {
    if (!this.file) return;
    try {
      mkdirSync(dirname(this.file), { recursive: true });
      const tmp = `${this.file}.${process.pid}.tmp`;
      writeFileSync(tmp, JSON.stringify({ version: 1, tracks: Object.fromEntries(this.tracks) }));
      renameSync(tmp, this.file);
    } catch (err) {
      log.warnOnce('usage-history-write', tr('Não consegui gravar {0}: {1}', [this.file, errMsg(err)]));
    }
  }
}
