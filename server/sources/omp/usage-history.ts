// Histórico curto do uso dos limites do omp, persistido em <dataDir>/usage-history.json, para o Zaplaud projetar a cota
// pelo ritmo das últimas 24 h em vez da média desde o início da janela. Guarda trechos de leituras seguidas com o mesmo
// percentual e anota em cada limite o uso de 24 h antes da leitura (baselineAt/Utilization), só quando há leitura
// perto desse instante: o omp usage só roda com sessão aberta, e num hiato o aumento pode ter vindo antes ou depois.
import { mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { dirname } from 'node:path';
import type { OmpProviderUsage } from '../../../shared/types';
import { errMsg, log } from '../../log';
import { tr } from '../../../shared/i18n';

const DAY_MS = 86_400_000;
/** O mesmo reinício pode variar alguns segundos entre leituras (Codex calcula a partir de "reinicia em N s"). */
const SAME_WINDOW_MS = 3_600_000;
/** Leituras mais afastadas que isto (3 ciclos de USAGE_EVERY_MS) não dizem quando o uso mudou entre elas. */
const MAX_GAP_MS = 15 * 60_000;

/** [primeira leitura, última leitura, percentual]: leituras seguidas, sem hiato, com o mesmo valor. */
type Run = [number, number, number];

interface Track {
  resetsAt: number;
  runs: Run[];
}

export class UsageHistory {
  private tracks = new Map<string, Track>();

  /** `file` null = só em memória (testes). */
  constructor(private readonly file: string | null) {}

  load(): void {
    if (!this.file) return;
    try {
      const j = JSON.parse(readFileSync(this.file, 'utf8')) as { version?: number; tracks?: Record<string, Track> };
      if (j.version !== 2) return;
      for (const [key, t] of Object.entries(j.tracks ?? {})) {
        if (typeof t?.resetsAt === 'number' && Array.isArray(t.runs) && t.runs.length) this.tracks.set(key, t);
      }
    } catch (err) {
      if ((err as NodeJS.ErrnoException).code !== 'ENOENT') log.warn(tr('usage-history.json ilegível ({0}); começando do zero.', [errMsg(err)]));
    }
  }

  /** Registra a leitura e anota em cada limite (no lugar) o uso de 24 h antes, quando o histórico sabe esse valor. */
  annotate(accountId: string, providers: OmpProviderUsage[]): void {
    for (const p of providers) {
      const at = p.fetchedAt;
      for (const limit of p.limits) {
        const used = limit.utilization;
        const resetsAt = limit.resetsAt;
        if (used === undefined || resetsAt === undefined) continue;
        const key = `${accountId}\n${p.provider}\n${limit.label}`;
        let t = this.tracks.get(key);
        const last = t?.runs[t.runs.length - 1];
        if (!t || !last || Math.abs(t.resetsAt - resetsAt) >= SAME_WINDOW_MS || at < last[1]) {
          t = { resetsAt, runs: [[at, at, used]] };
          this.tracks.set(key, t);
        } else if (last[2] === used && at - last[1] <= MAX_GAP_MS) last[1] = at;
        else t.runs.push([at, at, used]);
        t.resetsAt = resetsAt;
        const target = at - DAY_MS;
        // Último trecho que começou até o alvo; os anteriores não servem mais.
        let i = -1;
        while (i + 1 < t.runs.length && t.runs[i + 1]![0] <= target) i++;
        if (i < 0) continue;
        if (i > 0) t.runs.splice(0, i);
        const [, to, value] = t.runs[0]!;
        const next = t.runs[1];
        // Valor conhecido no alvo: dentro do trecho, ou num intervalo curto até a leitura seguinte.
        if (target > to && (!next || next[0] - to > MAX_GAP_MS)) continue;
        limit.baselineAt = target;
        limit.baselineUtilization = value;
      }
    }
    // Janelas que já reiniciaram não voltam.
    const now = Math.max(0, ...providers.map((p) => p.fetchedAt));
    for (const [key, t] of this.tracks) if (t.resetsAt < now) this.tracks.delete(key);
    this.flush();
  }

  private flush(): void {
    if (!this.file) return;
    try {
      mkdirSync(dirname(this.file), { recursive: true });
      const tmp = `${this.file}.${process.pid}.tmp`;
      writeFileSync(tmp, JSON.stringify({ version: 2, tracks: Object.fromEntries(this.tracks) }));
      renameSync(tmp, this.file);
    } catch (err) {
      log.warnOnce('usage-history-write', tr('Não consegui gravar {0}: {1}', [this.file, errMsg(err)]));
    }
  }
}
