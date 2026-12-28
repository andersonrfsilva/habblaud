// Uso do plano do Command Code (janelas de 5 h e 7 d e saldo do mês), pela mesma API do `/usage` do `cmd`. Única parte do
// Habblaud que lê <pasta>/auth.json: a chave só vai no cabeçalho para COMMANDCODE_USAGE_URL, nunca a logs ou clientes.
import type { AccountUsage, UsageWindow } from '../../../shared/types';
import { intlLocale, tr } from '../../../shared/i18n';
import { toEpochMs } from '../../accounts/usage';

// shortcut: só conta pessoal; conta de organização precisa de `?orgId=` (vem de /alpha/whoami).
export const COMMANDCODE_USAGE_URL = 'https://api.commandcode.ai/alpha/billing/credits';
/** Assinatura: só ela traz o fim do período, quando os créditos do mês renovam. */
export const COMMANDCODE_SUBSCRIPTION_URL = 'https://api.commandcode.ai/alpha/billing/subscriptions';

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

/** Dia da renovação (dd/mm no fuso do servidor); undefined sem assinatura ativa ou com período já vencido. */
function renewalDay(raw: string | undefined, now: number): string | undefined {
  if (!raw) return undefined;
  let sub: { status?: unknown; currentPeriodEnd?: unknown } | null | undefined;
  try { sub = JSON.parse(raw)?.data; } catch { return undefined; }
  const end = toEpochMs(sub?.currentPeriodEnd);
  if (sub?.status !== 'active' || end === undefined || end <= now) return undefined;
  return new Date(end).toLocaleDateString(intlLocale(), { day: '2-digit', month: '2-digit' });
}

/** Undefined = resposta fora do contrato; plano sem limites vira uso sem janelas. */
export function parseCommandCodeUsage(raw: string, now: number, subscription?: string): AccountUsage | undefined {
  let data: { credits?: { monthlyCredits?: unknown } | null; windowLimits?: { fiveHour?: unknown; weekly?: unknown } | null } | null;
  try { data = JSON.parse(raw); } catch { return undefined; }
  const limits = data?.windowLimits;
  if (!limits || typeof limits !== 'object') return undefined;
  const usage: AccountUsage = { source: 'commandcode', fetchedAt: now };
  const fiveHour = parseWindow(limits.fiveHour);
  const sevenDay = parseWindow(limits.weekly);
  if (fiveHour) usage.fiveHour = fiveHour;
  if (sevenDay) usage.sevenDay = sevenDay;
  const balance = data?.credits?.monthlyCredits;
  if (typeof balance === 'number') {
    const usd = Math.max(0, balance).toLocaleString(intlLocale(), { minimumFractionDigits: 2, maximumFractionDigits: 2 });
    const day = renewalDay(subscription, now);
    usage.note = day
      ? tr('Créditos do mês: US$ {0} restantes, renovam em {1}', [usd, day])
      : tr('Créditos do mês: US$ {0} restantes', [usd]);
  }
  return usage;
}
