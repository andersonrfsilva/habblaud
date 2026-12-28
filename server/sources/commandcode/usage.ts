// Uso do plano do Command Code (janelas de 5 h e 7 d), pela mesma API que o `/usage` do `cmd` consulta. Única parte do
// Habblaud que lê <pasta>/auth.json: a chave só vai no cabeçalho para COMMANDCODE_USAGE_URL, nunca a logs ou clientes.
import type { AccountUsage, UsageWindow } from '../../../shared/types';

// shortcut: só conta pessoal; conta de organização precisa de `?orgId=` (vem de /alpha/whoami).
export const COMMANDCODE_USAGE_URL = 'https://api.commandcode.ai/alpha/billing/credits';

/** Chave do login no conteúdo de auth.json; '' quando não há. */
export function commandCodeKey(raw: string): string {
  const key = (JSON.parse(raw) as { apiKey?: unknown } | null)?.apiKey;
  return typeof key === 'string' ? key : '';
}

function parseWindow(raw: unknown): UsageWindow | undefined {
  const { used, cap, resetAt } = (raw ?? {}) as { used?: unknown; cap?: unknown; resetAt?: unknown };
  if (typeof used !== 'number' || typeof cap !== 'number' || !(cap > 0)) return undefined;
  const w: UsageWindow = { utilization: Math.min(100, Math.max(0, Math.round((used / cap) * 1000) / 10)) };
  if (typeof resetAt === 'number') w.resetsAt = resetAt;
  return w;
}

/** Undefined = resposta fora do contrato; plano sem limites vira uso sem janelas. */
export function parseCommandCodeUsage(raw: string, now: number): AccountUsage | undefined {
  let limits: { fiveHour?: unknown; weekly?: unknown } | null | undefined;
  try { limits = JSON.parse(raw)?.windowLimits; } catch { return undefined; }
  if (!limits || typeof limits !== 'object') return undefined;
  const usage: AccountUsage = { source: 'commandcode', fetchedAt: now };
  const fiveHour = parseWindow(limits.fiveHour);
  const sevenDay = parseWindow(limits.weekly);
  if (fiveHour) usage.fiveHour = fiveHour;
  if (sevenDay) usage.sevenDay = sevenDay;
  return usage;
}
