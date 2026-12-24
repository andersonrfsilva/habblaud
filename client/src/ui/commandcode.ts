// Contrato HTTP do Command Code no elenco: retomar, abrir, "Nova conversa" e ZDR. Sem DOM (testado em commandcode.test.ts).
import type { AgentInfo, CastJobInfo, CastMember, ReserveInfo } from '../../../shared/types';
import { tr } from '../../../shared/i18n';

const SETTINGS_URL = '/api/cast/commandcode';
const NEW_URL = '/api/cast/new';

export interface CommandCodeSettings {
  zdr: boolean;
  models: string[];
  nonZdrModels: string[];
}

export function parseCommandCodeSettings(raw: unknown): CommandCodeSettings | undefined {
  const value = raw as Partial<Record<keyof CommandCodeSettings, unknown>> | null | undefined;
  if (typeof value?.zdr !== 'boolean') return undefined;
  const ids = (list: unknown): string[] => (Array.isArray(list) ? list.filter((id): id is string => typeof id === 'string' && !!id) : []);
  return { zdr: value.zdr, models: ids(value.models), nonZdrModels: ids(value.nonZdrModels) };
}

/** undefined = fonte desligada (404), sem permissão ou sem servidor. */
export async function loadCommandCodeSettings(): Promise<CommandCodeSettings | undefined> {
  try {
    const response = await fetch(SETTINGS_URL);
    return response.ok ? parseCommandCodeSettings(await response.json()) : undefined;
  } catch {
    return undefined;
  }
}

async function post(url: string, body: object): Promise<{ data: unknown } | { error: string }> {
  try {
    const response = await fetch(url, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
    const data = (await response.json().catch(() => ({}))) as { error?: unknown };
    if (response.ok) return { data };
    return { error: typeof data.error === 'string' ? data.error : tr('Não foi possível falar com o servidor.') };
  } catch {
    return { error: tr('Não foi possível falar com o servidor.') };
  }
}

export async function saveCommandCodeZdr(zdr: boolean): Promise<{ zdr: boolean } | { error: string }> {
  const result = await post(SETTINGS_URL, { zdr });
  if ('error' in result) return result;
  const saved = parseCommandCodeSettings(result.data);
  return saved ? { zdr: saved.zdr } : { error: tr('Não foi possível falar com o servidor.') };
}

export type CommandCodeOpen =
  | { session: string; room: string; cast?: string }
  | { prompt?: string; model?: string; cast?: string }
  | { replace: string; model?: string };

export async function openCommandCode(request: CommandCodeOpen): Promise<{ job: CastJobInfo | undefined } | { error: string }> {
  // Campo vazio não vai no corpo: o servidor recusa string vazia.
  const filled = Object.fromEntries(Object.entries(request).filter(([, value]) => !!value));
  const result = await post(NEW_URL, { runtime: 'commandcode', ...filled });
  return 'error' in result ? result : { job: (result.data as { job?: CastJobInfo }).job };
}

/** Personagens principais sem sessão, chamada ou reserva ocupada. */
export function freeMainCast(members: readonly CastMember[], agents: readonly AgentInfo[], reserve: readonly ReserveInfo[] = [], jobs: readonly CastJobInfo[] = []): CastMember[] {
  return members.filter(
    (m) =>
      m.kind === 'main' &&
      !agents.some((a) => a.cast === m.id && a.status !== 'offline' && a.status !== 'done') &&
      !reserve.some((r) => r.cast === m.id && r.state !== 'idle') &&
      !jobs.some((j) => j.cast === m.id && (j.status === 'queued' || j.status === 'sent' || j.status === 'waiting')),
  );
}

export function commandCodeModelLabel(model: string, nonZdrModels: readonly string[]): string {
  return nonZdrModels.includes(model) ? tr('{0} · sem ZDR', [model]) : model;
}
