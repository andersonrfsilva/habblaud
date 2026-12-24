// Histórico de sessões (popover aberto pelo botão da barra superior): as sessões dos últimos 7 dias de todas as
// contas (GET /api/sessions/recent), agrupadas por dia, com busca por título, projeto ou conta. Clicar abre a
// conversa no terminal (modo "sessão encerrada"); uma sessão ainda aberta abre o terminal ao vivo
// do agente. Só existe com o terminal ligado (acesso local). O agrupamento, a busca e a validação da resposta são
// puros e testados em ui/history.test.ts; a montagem usa só textContent. Sessões do Codex vêm com o selo "Codex" e a
// busca acha "codex". Sessão encerrada do omp tem "Retomar em…" (escolhe um agente omp livre); aberto pelo /resume
// da faixa do omp (pickFor), o histórico mostra só as sessões que dá para retomar naquele agente.
import { access } from '../net/access';
import type { AgentInfo, CastMember, RecentSession } from '../../../shared/types';
import type { UiComponent, UiContext } from './context';
import { copyText, h, iconButton, setAttr, setHidden, setText, setTitle } from './dom';
import { openCommandCode } from './commandcode';
import { COMMANDCODE_SESSION_ID } from '../../../shared/commandcode-events';
import { favorites, pins, pinnedFirst, sessionKey, splitFavorites } from './favorites';
import { calendarDayDiff, formatClock, formatDateTime, normalizeSearch, plural, shortPath } from './format';
import { ICONS } from './icons';
import { PROVIDER_NAME, providerOf, parseCastModelCatalog, type CastModelCatalog } from './provider';
import { parseRecentSessions } from './recent-sessions';
import { resumeCommand } from './resume';
import { sessionProjectName, TERMINAL_UNAVAILABLE_HINT, type TerminalControl } from './terminal';
import { createAccountChip, updateAccountChip } from './widgets';
import { createAvatar } from './avatar';
import { intlLocale, isNeutralBrand, tr } from '../../../shared/i18n';

export const HISTORY_URL = '/api/sessions/recent';
/** Fechou (clique fora) há tão pouco que o mesmo clique no botão não deve reabrir. */
const REOPEN_GUARD_MS = 250;

const weekdayDateFmt = new Intl.DateTimeFormat(intlLocale(), { weekday: 'short', day: '2-digit', month: 'short' });

// ---------------------------------------------------------------- modelo (puro)

/**
 * Busca no histórico: título, projeto (nome ou caminho), nome/letra da conta e a ferramenta ("codex"), sem diferenciar
 * maiúsculas nem acentos.
 */
export function filterSessions(list: readonly RecentSession[], query: string, accountLabel: (id: string) => string = (id) => id): RecentSession[] {
  const terms = normalizeSearch(query).split(/\s+/).filter(Boolean);
  if (!terms.length) return list.slice();
  return list.filter((s) => {
    const hay = normalizeSearch([s.title ?? '', s.projectBinding?.state === 'bound' ? s.projectBinding.root : s.project ?? '', s.projectDir, accountLabel(s.account), providerOf(s) === 'claude' ? '' : PROVIDER_NAME[providerOf(s)]].join(' '));
    return terms.every((t) => hay.includes(t));
  });
}

/** Rótulo do dia: "Hoje", "Ontem" ou "seg., 05 de out.". */
export function dayLabel(at: number, now: number): string {
  const diff = calendarDayDiff(at, now);
  if (diff === 0) return tr('Hoje');
  if (diff === -1) return tr('Ontem');
  const label = weekdayDateFmt.format(at);
  return label.charAt(0).toUpperCase() + label.slice(1);
}

export interface SessionDay {
  /** Início do dia (hora local), estável para a lista. */
  key: number;
  label: string;
  sessions: RecentSession[];
}

/** Agrupa por dia da última atividade (hora local), do dia mais recente para o mais antigo. */
export function groupSessionsByDay(list: readonly RecentSession[], now: number): SessionDay[] {
  const days = new Map<number, SessionDay>();
  for (const s of [...list].sort((a, b) => b.lastAt - a.lastAt)) {
    const d = new Date(s.lastAt);
    d.setHours(0, 0, 0, 0);
    const key = d.getTime();
    let day = days.get(key);
    if (!day) {
      day = { key, label: dayLabel(s.lastAt, now), sessions: [] };
      days.set(key, day);
    }
    day.sessions.push(s);
  }
  return [...days.values()].sort((a, b) => b.key - a.key);
}

/** Tamanho do transcript para a dica: "820 KB", "3,4 MB". */
export function formatSize(bytes: number): string {
  if (bytes < 1024 * 1024) return `${Math.max(1, Math.round(bytes / 1024))} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1).replace('.', ',')} MB`;
}

/** Dá para retomar a sessão num agente omp: é do omp, está encerrada (aberta já roda em outro) e não é a atual dele. */
export function canResume(s: RecentSession, currentSessionId?: string): boolean {
  return s.provider === 'omp' && !s.open && s.sessionId !== currentSessionId;
}

/** Agentes que recebem o /resume: principais do omp, com a extensão conectada e livres (o omp só roda comandos assim). */
export function resumeTargets(agents: readonly AgentInfo[]): AgentInfo[] {
  return agents.filter((a) => a.provider === 'omp' && a.kind === 'main' && a.canMessage === true && (a.status === 'idle' || a.status === 'shell'));
}

/** O elenco só retoma conversas do seu runtime, com identidade e pasta válidas. */
export function canResumeViaCast(s: RecentSession, catalog: CastModelCatalog | undefined, accountProvider: string | undefined): boolean {
  return (s.provider === 'commandcode' || (!!catalog && s.provider === catalog.provider)) && accountProvider === s.provider && !s.open
    && !!s.project?.startsWith('/') && (s.provider === 'commandcode' ? COMMANDCODE_SESSION_ID : /^[0-9a-f][0-9a-f-]{7,199}$/i).test(s.sessionId);
}

export function castResumeTargets(s: RecentSession, members: readonly CastMember[], agents: readonly AgentInfo[]): CastMember[] {
  return members.filter((m) => m.kind === 'main'
    && (s.provider === 'commandcode' || !m.account || m.account === s.account)
    && !agents.some((a) => a.cast === m.id && a.status !== 'offline' && a.status !== 'done'));
}

/** Uma sessão já aberta nunca cria outra chamada, mesmo se a lista mudou depois de desenhar o menu. */
export async function resumeHistoryCast(
  s: RecentSession,
  cast: string | undefined,
  store: Pick<UiContext['store'], 'startCast'>,
  terminal: Pick<TerminalControl, 'openSession'>,
): Promise<string | undefined> {
  if (s.open) { terminal.openSession(s); return; }
  if (s.provider === 'commandcode') {
    const result = await openCommandCode({ session: s.sessionId, room: s.project!, cast });
    return 'error' in result ? result.error : undefined;
  }
  if (cast) return store.startCast(cast, 'resume', '', { room: s.project!, session: s.sessionId, account: s.account });
  try {
    const response = await fetch('/api/cast/new', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ room: s.project, session: s.sessionId, account: s.account }),
    });
    if (response.ok) return;
    const data = await response.json().catch(() => ({})) as { error?: unknown };
    return typeof data.error === 'string' ? data.error : tr('Não foi possível carregar o histórico.');
  } catch { return tr('Não foi possível falar com o servidor.'); }
}

// ---------------------------------------------------------------- popover

type LoadState = 'idle' | 'loading' | 'ready' | 'error';

export class HistoryPopover implements UiComponent {
  readonly el: HTMLElement;
  /** Botão da barra superior (index.ts o coloca no grupo dos painéis). */
  readonly button: HTMLButtonElement;
  private input: HTMLInputElement;
  private listEl: HTMLElement;
  private stateEl: HTMLElement;
  private stateText: HTMLElement;
  private retryBtn: HTMLButtonElement;
  private footEl: HTMLElement;
  private sessions: RecentSession[] = [];
  private state: LoadState = 'idle';
  private error = '';
  private query = '';
  private request = 0;
  private closedAt = -Infinity;
  /** Aberto pelo /resume de um agente omp: escolher a sessão a retomar nele (null = histórico normal). */
  private picking: string | null = null;
  private hintEl: HTMLElement;
  /** O que está desenhado na lista (evita refazer o DOM a cada quadro). */
  private drawn = '';
  private catalog: CastModelCatalog | undefined;
  private members: CastMember[] = [];

  constructor(
    private ctx: UiContext,
    private terminal: Pick<TerminalControl, 'openSession' | 'resumeIn'>,
  ) {
    // Estrela marcada aqui, na gaveta ou em outra aba: refaz a lista se estiver aberta.
    favorites.subscribe(() => {
      if (this.isOpen) this.renderList();
    });
    pins.subscribe(() => {
      if (this.isOpen) this.renderList();
    });
    this.button = iconButton(ICONS.clock, tr('Histórico de sessões'), () => this.toggle(), 'ui-hist-btn');
    setAttr(this.button, 'aria-haspopup', 'dialog');
    setAttr(this.button, 'aria-expanded', 'false');

    const searchIcon = h('span', { class: 'ui-search__icon', attrs: { 'aria-hidden': 'true' } });
    searchIcon.innerHTML = ICONS.search;
    this.input = h('input', {
      class: 'ui-search__input',
      type: 'search',
      attrs: { placeholder: tr('Buscar por título, projeto ou conta'), 'aria-label': tr('Buscar sessões por título, projeto ou conta'), autocomplete: 'off', spellcheck: 'false' },
    });
    this.input.addEventListener('input', () => {
      this.query = this.input.value;
      this.renderList();
    });
    this.input.addEventListener('keydown', (e) => {
      if (e.key === 'ArrowDown') {
        e.preventDefault();
        this.items()[0]?.focus();
      } else if (e.key === 'Enter') {
        e.preventDefault();
        this.items()[0]?.click();
      } else if (e.key === 'Escape' && this.input.value) {
        // Primeiro Esc limpa a busca; o seguinte fecha o popover (light dismiss do navegador).
        e.preventDefault();
        e.stopPropagation();
        this.input.value = '';
        this.query = '';
        this.renderList();
      }
    });

    this.stateText = h('span');
    this.retryBtn = h('button', { class: 'ui-link-btn', type: 'button', text: tr('Tentar de novo'), hidden: true, on: { click: () => void this.load() } });
    this.stateEl = h('p', { class: 'ui-hist__state', role: 'status' }, this.stateText, this.retryBtn);
    this.listEl = h('div', { class: 'ui-hist__list', attrs: { 'aria-label': tr('Sessões recentes') } });
    this.listEl.addEventListener('keydown', (e) => this.onListKey(e));
    this.footEl = h('p', { class: 'ui-hist__foot' });

    const close = iconButton(ICONS.close, tr('Fechar histórico'), () => this.hide(), 'ui-icon-btn--sm');
    this.hintEl = h('p', { class: 'ui-hist__hint' });
    this.el = h(
      'div',
      { class: 'ui-popover ui-hist', role: 'dialog', tabIndex: -1, attrs: { 'aria-label': tr('Histórico de sessões'), id: 'ui-history', popover: 'auto' } },
      h('div', { class: 'ui-popover__head' }, h('h2', { text: tr('Histórico de sessões') }), close),
      this.hintEl,
      h('label', { class: 'ui-search ui-hist__search' }, searchIcon, this.input),
      this.stateEl,
      this.listEl,
      this.footEl,
    );
    this.el.addEventListener('toggle', () => {
      setAttr(this.button, 'aria-expanded', String(this.isOpen));
      this.button.classList.toggle('is-on', this.isOpen);
      if (!this.isOpen) {
        this.closedAt = performance.now();
        this.picking = null;
      }
      this.ctx.root.classList.toggle('has-popover', this.isOpen);
    });
  }

  get isOpen(): boolean {
    try {
      return this.el.matches(':popover-open');
    } catch {
      return this.el.classList.contains('is-open');
    }
  }

  /** Recurso disponível (terminal ligado: acesso local e servidor real). */
  private get available(): boolean {
    return !!this.ctx.store.snapshot?.meta.terminal && access().terminal && !this.ctx.store.mock;
  }

  toggle(): void {
    if (this.isOpen) return this.hide();
    if (!this.available) {
      this.ctx.announce(`${TERMINAL_UNAVAILABLE_HINT}.`);
      return;
    }
    // O clique que fechou o popover (fora dele, no próprio botão) não o reabre.
    if (performance.now() - this.closedAt < REOPEN_GUARD_MS) return;
    const r = this.button.getBoundingClientRect();
    this.el.style.top = `${Math.round(r.bottom + 8)}px`;
    this.el.style.right = `${Math.max(8, Math.round(innerWidth - r.right - 4))}px`;
    if (typeof this.el.showPopover === 'function') this.el.showPopover();
    else this.el.classList.add('is-open');
    setAttr(this.button, 'aria-expanded', 'true');
    this.button.classList.add('is-on');
    this.ctx.root.classList.add('has-popover');
    this.renderList();
    this.input.focus();
    this.input.select();
    void this.load();
  }

  hide(): void {
    if (typeof this.el.hidePopover === 'function' && this.isOpen) this.el.hidePopover();
    this.el.classList.remove('is-open');
    setAttr(this.button, 'aria-expanded', 'false');
    this.button.classList.remove('is-on');
    this.ctx.root.classList.remove('has-popover');
  }

  /** /resume da faixa do omp: abre o histórico só com as sessões que dá para retomar no agente `agentId`. */
  pickFor(agentId: string): void {
    this.picking = agentId;
    if (this.isOpen) this.renderList();
    else this.toggle();
  }

  render(): void {
    const available = this.available;
    // aria-disabled (e não disabled): o botão continua focável e a dica do porquê aparece no hover.
    setAttr(this.button, 'aria-disabled', available ? null : 'true');
    this.button.classList.toggle('is-disabled', !available);
    setTitle(this.button, available ? tr('Histórico de sessões (últimos 7 dias)') : TERMINAL_UNAVAILABLE_HINT);
    setAttr(this.button, 'aria-label', available ? tr('Histórico de sessões') : tr('Histórico de sessões: {0}', [TERMINAL_UNAVAILABLE_HINT]));
    if (!this.isOpen) return;
    if (!available) return this.hide();
    this.renderList();
  }

  /** Busca a lista no servidor a cada abertura (a anterior continua na tela enquanto isso). */
  private async load(): Promise<void> {
    const id = ++this.request;
    this.catalog = undefined;
    this.members = [];
    this.error = '';
    this.state = this.sessions.length ? 'ready' : 'loading';
    this.renderList();
    try {
      const [res, catalogResponse, cast] = await Promise.all([
        fetch(HISTORY_URL, { headers: { Accept: 'application/json' } }),
        fetch('/api/cast/models').catch(() => undefined),
        this.ctx.store.castList(),
      ]);
      if (!res.ok) {
        this.error = res.status === 403 ? `${TERMINAL_UNAVAILABLE_HINT}.` : tr('Não foi possível carregar o histórico.');
        throw new Error(String(res.status));
      }
      const sessions = parseRecentSessions(await res.json());
      if (id !== this.request) return;
      this.sessions = sessions;
      this.catalog = catalogResponse?.ok ? parseCastModelCatalog(await catalogResponse.json().catch(() => undefined)) : undefined;
      this.members = 'members' in cast ? cast.members : [];
      this.state = 'ready';
    } catch {
      if (id !== this.request) return;
      if (!this.error) this.error = tr('Não foi possível falar com o servidor.');
      this.state = 'error';
    }
    this.renderList();
  }

  private renderList(): void {
    const now = this.ctx.now();
    const pick = this.picking ? this.ctx.agent(this.picking) : undefined;
    const pinKeys = new Set(pins.all().map(sessionKey));
    const withPins = splitFavorites(pins.all(), this.sessions);
    const sessions = [...withPins.favorites, ...withPins.rest];
    const split = splitFavorites(favorites.all(), sessions);
    if (this.state === 'ready' && JSON.stringify(split.updated) !== JSON.stringify(favorites.all())) favorites.replace(split.updated);
    if (this.state === 'ready' && JSON.stringify(withPins.updated) !== JSON.stringify(pins.all())) pins.replace(withPins.updated);
    const usable = (list: RecentSession[]) => (pick ? list.filter((s) => pick.provider === 'omp' && canResume(s, pick.sessionId)) : list);
    const favPool = usable(split.favorites);
    const pool = usable(split.rest);
    setText(this.hintEl, pick ? tr('Escolha a conversa do omp para retomar em {0}. A atual dele continua no histórico.', [pick.name]) : tr('Últimos 7 dias, de todas as contas. Clique para ler a conversa no terminal.'));
    const accountLabel = (id: string) => this.accountLabel(id);
    const filteredFavs = filterSessions(favPool, this.query, accountLabel);
    const filteredRest = filterSessions(pool, this.query, accountLabel);
    const shownPins = pinnedFirst([...filteredFavs, ...filteredRest].filter((s) => pinKeys.has(sessionKey(s))), pinKeys);
    const shownFavs = filteredFavs.filter((s) => !pinKeys.has(sessionKey(s)));
    const shownRest = filteredRest.filter((s) => !pinKeys.has(sessionKey(s)));
    const total = favPool.length + pool.length;
    const shownCount = shownPins.length + shownFavs.length + shownRest.length;
    const days = groupSessionsByDay(shownRest, now);
    const q = this.query.trim();
    const loading = this.state === 'loading' || this.state === 'idle';
    let stateText = '';
    if (this.state === 'error') stateText = this.error || tr('Não foi possível carregar o histórico.');
    else if (loading) stateText = tr('Carregando as sessões…');
    else if (!total) stateText = pick ? tr('Nenhuma conversa do omp encerrada para retomar.') : tr('Nenhuma sessão nos últimos 7 dias.');
    else if (!shownCount) stateText = tr('Nenhuma sessão encontrada para “{0}”.', [q]);
    setText(this.stateText, stateText);
    setHidden(this.stateEl, !stateText);
    setHidden(this.retryBtn, this.state !== 'error');
    setText(this.footEl, total ? (q ? `${shownCount} de ${plural(total, tr('sessão'), tr('sessões'))}` : plural(total, tr('sessão'), tr('sessões'))) : '');
    setHidden(this.footEl, !total);

    // Refaz o DOM só quando o conteúdo muda (a lista é pequena: no máximo ~150 sessões).
    const sig = JSON.stringify([pick?.id, this.catalog, this.members, this.ctx.store.snapshot?.agents, favorites.all().map(sessionKey), [...pinKeys], days.map((d) => [d.key, d.label]), [...shownPins, ...shownFavs, ...shownRest].map((s) => [sessionKey(s), s.title, s.lastAt, s.open, s.agentId && !!this.ctx.agent(s.agentId), resumeCommand(s, this.ctx.account(s.account)) ?? ''])]);
    if (sig === this.drawn) return;
    const focusedKey = (document.activeElement as HTMLElement | null)?.dataset?.session;
    this.drawn = sig;
    const frag = document.createDocumentFragment();
    if (shownPins.length) {
      const group = h('section', { class: 'ui-hist__day', attrs: { 'aria-label': tr('Fixadas') } }, h('h3', { class: 'ui-hist__day-label', text: tr('Fixadas') }));
      for (const s of shownPins) group.append(this.row(s, now, pick?.id, true));
      frag.append(group);
    }
    if (shownFavs.length) {
      const group = h('section', { class: 'ui-hist__day ui-hist__favs', attrs: { 'aria-label': tr('Favoritas') } }, h('h3', { class: 'ui-hist__day-label', text: tr('Favoritas') }));
      for (const s of shownFavs) group.append(this.row(s, now, pick?.id, true));
      frag.append(group);
    }
    for (const day of days) {
      const group = h('section', { class: 'ui-hist__day', attrs: { 'aria-label': day.label } }, h('h3', { class: 'ui-hist__day-label', text: day.label }));
      for (const s of day.sessions) group.append(this.row(s, now, pick?.id));
      frag.append(group);
    }
    this.listEl.replaceChildren(frag);
    if (focusedKey) this.items().find((b) => b.dataset.session === focusedKey)?.focus();
  }

  /** A linha da sessão: o item e, em sessão do omp encerrada no histórico normal, o "Retomar em…". */
  private row(s: RecentSession, now: number, pick: string | undefined, fav = false): HTMLElement {
    const btn = this.item(s, now, pick, fav);
    const key = sessionKey(s);
    const favorite = favorites.has(key);
    const star = iconButton(favorite ? ICONS.starFilled : ICONS.star, favorite ? tr('Tirar dos favoritos') : tr('Favoritar sessão'), (ev) => {
      ev.stopPropagation();
      if (!favorites.toggle(s)) this.ctx.announce(tr('Não foi possível salvar as marcações da sessão.'));
      this.listEl.querySelector<HTMLElement>(`.ui-hist__fav[data-fav="${CSS.escape(key)}"]`)?.focus();
    }, `ui-hist__fav${favorite ? ' is-on' : ''}`);
    star.dataset.fav = key;
    setAttr(star, 'aria-pressed', String(favorite));
    const pinned = pins.has(key);
    const pin = iconButton(ICONS.pin, pinned ? tr('Desafixar sessão') : tr('Fixar sessão'), (ev) => {
      ev.stopPropagation();
      if (!pins.toggle(s)) this.ctx.announce(tr('Não foi possível salvar as marcações da sessão.'));
      this.listEl.querySelector<HTMLElement>(`.ui-hist__fav[data-pin="${CSS.escape(key)}"]`)?.focus();
    }, `ui-hist__fav${pinned ? ' is-on' : ''}`);
    pin.dataset.pin = key;
    setAttr(pin, 'aria-pressed', String(pinned));
    const row = h('div', { class: 'ui-hist__row' }, btn);
    if (!pick && (canResume(s) || this.canCastResume(s))) {
      const resume = h('button', { class: 'ui-link-btn ui-hist__resume', type: 'button', text: tr('Retomar em…'), title: s.provider === 'omp' ? tr('Retomar esta conversa num agente do omp livre (a conversa atual dele continua no histórico)') : tr('Retomar em qual agente') });
      row.append(resume);
      resume.addEventListener('click', () => this.toggleResumeMenu(row, s));
    }
    const command = !pick && resumeCommand(s, this.ctx.account(s.account));
    if (command) row.append(this.copyButton(row, command));
    row.append(pin, star);
    return row;
  }

  private copyButton(row: HTMLElement, command: string): HTMLButtonElement {
    const label = tr('Copiar comando para retomar');
    let timer: number | undefined;
    const b = iconButton(ICONS.copy, label, async () => {
      const ok = await copyText(command);
      window.clearTimeout(timer);
      b.classList.toggle('is-done', ok);
      b.innerHTML = ok ? ICONS.check : ICONS.copy;
      const status = ok ? tr('Copiado!') : tr('Não foi possível copiar');
      setTitle(b, status);
      setAttr(b, 'aria-label', status);
      if (ok) this.ctx.announce(status);
      else this.showFallback(row, command);
      timer = window.setTimeout(() => {
        b.classList.remove('is-done');
        b.innerHTML = ICONS.copy;
        setTitle(b, label);
        setAttr(b, 'aria-label', label);
      }, 1400);
    }, 'ui-icon-btn--sm ui-hist__copy');
    return b;
  }

  private showFallback(row: HTMLElement, command: string): void {
    let field = row.querySelector<HTMLInputElement>('.ui-hist__fallback');
    if (!field) {
      field = h('input', { class: 'ui-hist__fallback', type: 'text', attrs: { 'aria-label': tr('Comando para retomar a sessão') } });
      field.readOnly = true;
      row.append(field);
    }
    field.value = command;
    field.focus();
    field.select();
  }

  private toggleResumeMenu(row: HTMLElement, s: RecentSession): void {
    const open = row.querySelector('.ui-hist__menu');
    if (open) return open.remove();
    if (s.open) { this.hide(); this.terminal.openSession(s); return; }
    const agents = this.ctx.store.snapshot?.agents ?? [];
    const targets = s.provider === 'omp' ? resumeTargets(agents) : [];
    // Personagens do elenco na reserva: o auxiliar abre o omp com eles já retomando esta conversa, na pasta dela.
    const reserve = this.canCastResume(s) ? castResumeTargets(s, this.members, agents)
      .filter((m) => !(this.ctx.store.snapshot?.reserve ?? []).some((r) => r.cast === m.id && r.state !== 'idle')) : [];
    const agentBtn = (a: AgentInfo) => h('button', { class: 'ui-btn ui-btn--sm', type: 'button', text: a.name, on: { click: () => { this.hide(); this.terminal.resumeIn(a.id, s); } } });
    let sent = false;
    const resumeCast = async (cast?: string) => {
      if (sent || !this.canCastResume(s) || this.ctx.store.mock || this.ctx.store.replaying) return;
      sent = true;
      this.hide();
      const live = this.ctx.store.snapshot?.agents.find((a) => a.provider === s.provider && a.account === s.account && a.sessionId === s.sessionId && a.kind === 'main' && a.status !== 'offline' && a.status !== 'done');
      const current = live ? { ...s, open: true, agentId: live.id } : this.sessions.find((item) => sessionKey(item) === sessionKey(s)) ?? s;
      const error = await resumeHistoryCast(current, cast, this.ctx.store, this.terminal);
      this.ctx.announce(error ?? tr('chamando…'));
    };
    const castBtn = (m: CastMember) => h('button', {
      class: 'ui-btn ui-btn--sm ui-hist__cast',
      type: 'button',
      title: tr('Chamar {0} do elenco já nesta conversa', [m.name]),
      on: { click: () => void resumeCast(m.id) },
    }, createAvatar({ seed: m.seed, look: m.look, kind: 'main', parts: m.parts }, 'xs'), h('span', { text: m.name }));
    const menu = h('div', { class: 'ui-hist__menu', role: 'group', attrs: { 'aria-label': tr('Retomar em qual agente') } }, ...targets.map(agentBtn));
    if (this.canCastResume(s)) menu.append(h('button', { class: 'ui-btn ui-btn--sm', type: 'button', text: tr('Novo'), on: { click: () => void resumeCast() } }));
    if (reserve.length) menu.append(h('span', { class: 'ui-hist__menu-label', text: tr('Elenco:') }), ...reserve.map(castBtn));
    if (!targets.length && !reserve.length && !this.canCastResume(s)) menu.append(h('span', { class: 'ui-hist__menu-empty', text: tr('Nenhum agente do omp livre agora.') }));
    row.append(menu);
  }

  private canCastResume(s: RecentSession): boolean {
    return !this.ctx.store.mock && !this.ctx.store.replaying
      && canResumeViaCast(s, this.catalog, this.ctx.account(s.account)?.provider);
  }

  private item(s: RecentSession, now: number, pick?: string, fav = false): HTMLButtonElement {
    const account = this.ctx.account(s.account);
    const chip = createAccountChip('sm');
    updateAccountChip(chip, account, s.account, s.provider);
    const title = s.title?.trim() || tr('Sessão sem título');
    const project = sessionProjectName(s);
    const live = s.open && !!s.agentId && !!this.ctx.agent(s.agentId);
    const tool = providerOf(s) === 'claude' || isNeutralBrand() ? '' : PROVIDER_NAME[providerOf(s)];
    const meta = h(
      'span',
      { class: 'ui-hist__meta' },
      tool ? h('span', { class: 'ui-prov ui-prov--xs', text: tool }) : null,
      h('span', { class: 'ui-hist__project', text: project }),
      h('span', { class: 'ui-hist__time', text: fav && calendarDayDiff(s.lastAt, now) !== 0 ? `${dayLabel(s.lastAt, now)}, ${formatClock(s.lastAt, false)}` : formatClock(s.lastAt, false) }),
    );
    if (live) meta.append(h('span', { class: 'ui-hist__live', text: tr('aberta') }));
    const btn = h('button', { class: `ui-hist__item${live ? ' is-live' : ''}`, type: 'button' }, chip, h('span', { class: 'ui-hist__text' }, h('span', { class: 'ui-hist__title', text: title }), meta));
    btn.dataset.session = sessionKey(s);
    const when = s.firstAt !== undefined && calendarDayDiff(s.firstAt, s.lastAt) !== 0 ? `${formatDateTime(s.firstAt)} → ${formatDateTime(s.lastAt)}` : s.firstAt !== undefined ? `${formatDateTime(s.firstAt)} → ${formatClock(s.lastAt, false)}` : formatDateTime(s.lastAt);
    setTitle(
      btn,
      [title, shortPath(s.projectBinding?.state === 'bound' ? s.projectBinding.root : s.project ?? s.projectDir), `${account?.name ?? s.account}${tool ? ` (${tool})` : ''} · ${when} · ${formatSize(s.size)}`, live ? tr('Ainda aberta: abre o terminal ao vivo do agente') : tr('Encerrada: abre a conversa no terminal')].join('\n'),
    );
    setAttr(btn, 'aria-label', `${title}, ${project}, ${account?.name ?? s.account}${tool ? `, ${tool}` : ''}, ${live ? tr('aberta') : tr('última atividade {0} às {1}', [dayLabel(s.lastAt, now).toLowerCase(), formatClock(s.lastAt, false)])}`);
    btn.addEventListener('click', () => {
      this.hide();
      if (pick) this.terminal.resumeIn(pick, s);
      else this.terminal.openSession(s, this.button);
    });
    return btn;
  }

  private items(): HTMLButtonElement[] {
    return [...this.listEl.querySelectorAll<HTMLButtonElement>('.ui-hist__item')];
  }

  /** Setas, Home e End entre as sessões; seta para cima no primeiro volta à busca. */
  private onListKey(e: KeyboardEvent): void {
    if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(e.key)) return;
    const items = this.items();
    const i = items.indexOf(document.activeElement as HTMLButtonElement);
    if (i < 0) return;
    e.preventDefault();
    if (e.key === 'ArrowUp' && i === 0) return this.input.focus();
    const next = e.key === 'Home' ? 0 : e.key === 'End' ? items.length - 1 : Math.max(0, Math.min(items.length - 1, i + (e.key === 'ArrowDown' ? 1 : -1)));
    items[next]?.focus();
  }

  private accountLabel(id: string): string {
    const a = this.ctx.account(id);
    return a ? `${a.name} ${a.short}` : id;
  }
}
