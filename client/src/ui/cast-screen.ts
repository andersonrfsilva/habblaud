// Gestão do elenco: membros existem independentemente das sessões presentes.
import { CAST_IDLE_MINUTES, type AgentInfo, type CastJobInfo, type CastMember, type Provider } from '../../../shared/types';
import { tr } from '../../../shared/i18n';
import { appearanceFromSeed } from '../art';
import { AppearanceFields } from './appearance-fields';
import { castGroups, changedParts, validateCast } from './character-model';
import type { UiContext } from './context';
import { h, iconButton } from './dom';
import { ICONS } from './icons';
import { createAvatar } from './avatar';
import { commandCodeModelLabel, freeMainCast, loadCommandCodeSettings, openCommandCode } from './commandcode';
import { shortPath } from './spawn';
import { filterModelGroups, modelGroups } from './format';
import { castDefaultModel, castModelOptions, parseCastModelCatalog, PROVIDER_NAME, providerOf, validCastModel, type CastModelCatalog } from './provider';
import { NamedCastSettings } from './cast-named';

const HOST_OFF = (): string => tr('auxiliar do host desligado (npm run codex:bridge)');
const active = (jobs: readonly CastJobInfo[], cast: string): CastJobInfo | undefined =>
  jobs.find((job) => job.cast === cast && (job.status === 'queued' || job.status === 'sent' || job.status === 'waiting'));

export function dismissConfirmText(provider: Provider, name: string): string {
  if (provider === 'zeroclaw') return tr('Dispensar') + ` ${name}?`;
  return tr('Dispensar {0}? A sessão do {1} fecha; a conversa fica guardada para Continuar.', [name, PROVIDER_NAME[provider]]);
}

/** Aviso enquanto o host abre a sessão: vale o CLI usado de fato, não o do catálogo. */
export function openingText(catalog: CastModelCatalog['provider'] | undefined, runtime: CastJobInfo['runtime']): string {
  if (runtime === 'commandcode') return tr('Abrindo o Command Code no host…');
  return catalog === 'omp' ? tr('Abrindo o omp no host…') : tr('chamando…');
}

/** CLI em que "Continuar" volta: o da última sala do personagem. */
export function resumeRuntime(member: Pick<CastMember, 'last' | 'lastRuntime'>): CastJobInfo['runtime'] {
  const room = Object.keys(member.last ?? {}).at(-1);
  return room ? member.lastRuntime?.[room] : undefined;
}

export class CastScreen {
  readonly el: HTMLDialogElement;
  private readonly content: HTMLElement;
  private members: CastMember[] = [];
  private readonly recentTypes = new Set<string>();
  /** Modelos do omp vistos nas sessões (a extensão manda a lista no início e no batimento); ficam para a ficha. */
  private readonly knownModels = new Set<string>();
  private catalog: CastModelCatalog | undefined;

  constructor(private readonly ctx: UiContext) {
    this.content = h('div', { class: 'ui-dialog__body ui-cast__content' });
    const close = iconButton(ICONS.close, tr('Fechar (Esc)'), () => this.el.close(), 'ui-icon-btn--sm');
    this.el = h('dialog', { class: 'ui-dialog ui-cast', attrs: { 'aria-labelledby': 'ui-cast-title' } }, h('div', { class: 'ui-dialog__head' }, h('h2', { text: tr('Elenco'), attrs: { id: 'ui-cast-title' } }), close), this.content);
    ctx.root.addEventListener('habblaud:cast-create', (event) => void this.open((event as CustomEvent<AgentInfo>).detail));
    ctx.store.on('snapshot', (snapshot) => {
      for (const agent of snapshot.agents) {
        if (agent.provider === 'omp') for (const m of agent.models ?? []) this.knownModels.add(m);
        if (!agent.agentType) continue;
        this.recentTypes.delete(agent.agentType);
        this.recentTypes.add(agent.agentType);
        if (this.recentTypes.size > 20) this.recentTypes.delete(this.recentTypes.values().next().value!);
      }
    });
  }

  private async loadCatalog(): Promise<void> {
    this.catalog = undefined;
    try {
      const response = await fetch('/api/cast/models');
      if (response.ok) this.catalog = parseCastModelCatalog(await response.json());
    } catch { /* Sem catálogo, nenhum controle exclusivo de runtime é oferecido. */ }
  }

  async open(agent?: AgentInfo): Promise<void> {
    if (!this.el.open) this.el.showModal();
    this.content.replaceChildren(h('p', { text: tr('Carregando…') }));
    const [result] = await Promise.all([this.ctx.store.castList(), this.loadCatalog()]);
    if ('error' in result) { this.content.replaceChildren(h('p', { role: 'alert', text: result.error })); return; }
    this.members = result.members;
    if (!this.catalog) { this.content.replaceChildren(h('p', { role: 'alert', text: tr('Erro ao carregar o elenco.') })); return; }
    if (agent) this.edit(undefined, agent);
    else this.showList();
  }

  private showList(): void {
    const add = h('button', { class: 'ui-btn ui-btn--primary', type: 'button', text: tr('Criar personagem'), on: { click: () => this.edit() } });
    const newAgent = this.ctx.store.snapshot?.accounts.some((item) => item.provider === 'commandcode')
      ? h('button', { class: 'ui-btn', type: 'button', text: `${tr('Novo agente')} · ${PROVIDER_NAME.commandcode}`, on: { click: () => void this.newCommandCode() } })
      : null;
    const list = h('div', { class: 'ui-cast__list' });
    const calls: Array<{ member: CastMember; button: HTMLButtonElement | null; status: HTMLElement }> = [];
    const reason = h('p', { class: 'ui-rename__hint', role: 'status' });
    // Agrupado por tipo: principais, advisors e subagentes (um título antes do primeiro de cada grupo).
    const groups = castGroups(this.members);
    const heading: Record<CastMember['kind'], string> = { main: tr('Principais'), advisor: tr('Advisors'), sub: tr('Subagentes') };
    for (const member of groups.flatMap((g) => g.members)) {
      const group = groups.find((g) => g.members[0] === member);
      if (group) list.append(h('h3', { class: 'ui-cast__group', text: `${heading[group.kind]} · ${group.members.length}` }));
      const edit = h('button', { class: 'ui-btn ui-btn--sm', type: 'button', text: tr('Editar'), on: { click: () => this.edit(member) } });
      // Na reserva: Chamar. Trabalhando numa sessão que o Habblaud abriu: Dispensar (a mesma ação da gaveta).
      const call = member.kind === 'main' ? h('button', { class: 'ui-btn ui-btn--sm ui-btn--primary', type: 'button', text: tr('Chamar'), on: { click: () => {
        const agentId = call?.dataset.dismiss;
        if (!agentId) return void this.call(member.id);
        const provider = providerOf(this.ctx.agent(agentId));
        if (!confirm(dismissConfirmText(this.catalog?.provider === 'zeroclaw' ? 'zeroclaw' : provider, member.name))) return;
        call!.disabled = true;
        void this.ctx.store.dismissCast(agentId).then((error) => { if (error) reason.textContent = error; });
      } } }) : null;
      const status = h('small', { text: tr('Na reserva') });
      if (call) call.disabled = true;
      calls.push({ member, button: call, status });
      const del = h('button', { class: 'ui-btn ui-btn--sm', type: 'button', text: tr('Apagar'), on: { click: () => void this.remove(member) } });
      list.append(h('div', { class: 'ui-cast__row' }, createAvatar({ ...member, kind: member.kind === 'sub' ? 'sub' : 'main' }, 'sm'),
        h('div', { class: 'ui-cast__who' }, h('strong', { text: member.name }), member.kind === 'sub' && member.match?.length ? h('small', { text: member.match.join(', ') }) : null, status),
        h('div', { class: 'ui-cast__row-actions' }, call, edit, del)));
    }
    this.content.replaceChildren(h('div', { class: 'ui-cast__actions' }, add, newAgent), reason, list);
    const watch = async () => {
      if (!this.el.open || !this.content.contains(list)) return;
      const jobs = await this.ctx.store.castJobs();
      if (!this.el.open || !this.content.contains(list)) return;
      reason.textContent = jobs.available ? '' : this.catalog?.provider === 'omp' ? HOST_OFF() : tr('Sem conexão com o Habblaud.');
      for (const { member, button, status } of calls) {
        const busy = !!active(jobs.jobs, member.id);
        const agent = this.ctx.store.snapshot?.agents.find((a) => a.cast === member.id && a.status !== 'offline');
        if (button) {
          // Só a sessão aberta pelo Habblaud pode ser dispensada; a aberta no terminal só mostra que está trabalhando.
          const dismissable = !!agent?.castOpened;
          if (dismissable) button.dataset.dismiss = agent.id;
          else delete button.dataset.dismiss;
          button.disabled = busy || (agent ? !dismissable : !jobs.available);
          button.textContent = busy ? tr('chamando…') : dismissable ? tr('Dispensar') : agent ? tr('Trabalhando') : tr('Chamar');
          button.classList.toggle('ui-btn--primary', !agent);
        }
        status.textContent = busy ? tr('chamando…') : agent ? tr('Trabalhando em {0}', [shortPath(agent.roomId)]) : tr('Na reserva');
      }
      setTimeout(() => void watch(), 2000);
    };
    void watch();
  }

  private async newCommandCode(): Promise<void> {
    this.content.replaceChildren(h('p', { text: tr('Carregando…') }));
    const loading = this.content.firstChild;
    const [settings, { jobs }] = await Promise.all([loadCommandCodeSettings(), this.ctx.store.castJobs()]);
    if (!this.el.open || this.content.firstChild !== loading) return;
    const snapshot = this.ctx.store.snapshot;
    const character = h('select', { class: 'ui-rename__input', attrs: { id: 'ui-cast-new-character' } }, h('option', { text: tr('Novo'), attrs: { value: '' } }));
    for (const m of freeMainCast(this.members, snapshot?.agents ?? [], snapshot?.reserve ?? [], jobs)) character.append(h('option', { text: m.name, attrs: { value: m.id } }));
    const model = h('select', { class: 'ui-rename__input', attrs: { id: 'ui-cast-new-model' } }, h('option', { text: tr('Padrão do Command Code'), attrs: { value: '' } }));
    for (const id of settings?.models ?? []) model.append(h('option', { text: commandCodeModelLabel(id, settings!.nonZdrModels), attrs: { value: id } }));
    const choice = (label: string, control: HTMLSelectElement) => [h('label', { class: 'ui-set__label', attrs: { for: control.id } }, label), control];
    const prompt = h('textarea', { class: 'ui-rename__input ui-spawn__prompt', attrs: { id: 'ui-cast-new-prompt', maxlength: '8000', 'aria-describedby': 'ui-cast-new-status', placeholder: tr('O que ele deve fazer ao chegar (opcional)') } });
    const status = h('p', { class: 'ui-rename__hint', role: 'status', attrs: { id: 'ui-cast-new-status' } });
    const start = h('button', { class: 'ui-btn ui-btn--primary', type: 'button', text: tr('Chamar'), on: { click: () => void submit() } });
    const back = h('button', { class: 'ui-btn', type: 'button', text: tr('Voltar'), on: { click: () => this.showList() } });
    const visible = () => this.el.open && this.content.contains(start);
    const watch = async (id: string) => {
      if (!visible()) return;
      const { jobs } = await this.ctx.store.castJobs();
      if (!visible()) return;
      const job = jobs.find((entry) => entry.id === id);
      if (job?.status === 'done') { this.el.close(); return; }
      if (!job || job.status === 'failed') {
        status.textContent = job?.error ?? tr('Não foi possível falar com o servidor.');
        start.disabled = false;
        return;
      }
      setTimeout(() => void watch(id), 2000);
    };
    const submit = async () => {
      start.disabled = true;
      status.textContent = tr('Abrindo o Command Code no host…');
      const result = await openCommandCode({ prompt: prompt.value, model: model.value, cast: character.value });
      if ('job' in result && result.job) { void watch(result.job.id); return; }
      status.textContent = 'error' in result ? result.error : tr('Não foi possível falar com o servidor.');
      start.disabled = false;
    };
    this.content.replaceChildren(h('div', { class: 'ui-cast__call' },
      h('h3', { class: 'ui-cast__title', text: `${tr('Novo agente')} · ${PROVIDER_NAME.commandcode}` }),
      ...choice(tr('Personagem'), character),
      ...(settings?.models.length ? choice(tr('Modelo'), model) : []),
      h('label', { class: 'ui-set__label', attrs: { for: 'ui-cast-new-prompt' }, text: tr('Pedido') }), prompt,
      status, h('div', { class: 'ui-cast__actions' }, back, start)));
    prompt.focus();
  }

  async call(id: string): Promise<void> {
    if (!this.el.open) this.el.showModal();
    this.content.replaceChildren(h('p', { text: tr('Carregando…') }));
    const [list, jobs] = await Promise.all([this.ctx.store.castList(), this.ctx.store.castJobs(), this.loadCatalog()]);
    if ('error' in list) { this.content.replaceChildren(h('p', { role: 'alert', text: list.error })); return; }
    if (!this.catalog) { this.content.replaceChildren(h('p', { role: 'alert', text: tr('Erro ao carregar o elenco.') })); return; }
    const member = list.members.find((m) => m.id === id && m.kind === 'main');
    if (!member) return;
    // Nova: sempre na pasta pessoal. Continuar: a conversa mais recente do personagem, na pasta dela.
    const canResume = Object.keys(member.last ?? {}).length > 0;
    let mode: 'new' | 'resume' = canResume ? 'resume' : 'new';
    let sent = false;
    const segResume = h('button', { class: 'ui-seg__opt', type: 'button', role: 'radio', text: tr('Continuar'), on: { click: () => { mode = 'resume'; sync(); } } });
    const segNew = h('button', { class: 'ui-seg__opt', type: 'button', role: 'radio', text: tr('Nova'), on: { click: () => { mode = 'new'; sync(); } } });
    const prompt = h('textarea', { class: 'ui-rename__input ui-spawn__prompt', attrs: { id: 'ui-cast-prompt', maxlength: '8000', placeholder: tr('O que ele deve fazer ao chegar (opcional)') } });
    const status = h('p', { class: 'ui-rename__hint', role: 'status' });
    const start = h('button', { class: 'ui-btn ui-btn--primary', type: 'button', text: tr('Chamar'), on: { click: () => void (async () => {
      start.disabled = true;
      const failure = await this.ctx.store.startCast(id, mode, prompt.value);
      if (failure) { status.textContent = failure; start.disabled = false; return; }
      sent = true;
      start.textContent = tr('chamando…');
      status.textContent = openingText(this.catalog?.provider, mode === 'resume' ? resumeRuntime(member) : undefined);
    })() } });
    const back = h('button', { class: 'ui-btn', type: 'button', text: tr('Voltar'), on: { click: () => void this.open() } });
    let available = jobs.available;
    let calling = !!active(jobs.jobs, id);
    const sync = () => {
      segResume.disabled = !canResume;
      segResume.title = canResume ? '' : tr('Sem sessão anterior');
      segResume.setAttribute('aria-checked', String(mode === 'resume'));
      segNew.setAttribute('aria-checked', String(mode === 'new'));
      start.disabled = !available || calling;
    };
    sync();
    if (!available) status.textContent = this.catalog.provider === 'omp' ? HOST_OFF() : tr('Sem conexão com o Habblaud.');
    else if (!calling) status.textContent = jobs.jobs.filter((job) => job.cast === id && job.status === 'failed').at(-1)?.error ?? '';
    this.content.replaceChildren(h('div', { class: 'ui-cast__call' },
      h('div', { class: 'ui-cast__identity' }, createAvatar({ ...member, kind: 'main' }, 'sm'), h('h3', { class: 'ui-cast__title', text: tr('Chamar {0}', [member.name]) })),
      h('p', { class: 'ui-set__label', text: tr('Sessão') }),
      h('div', { class: 'ui-seg', role: 'radiogroup', attrs: { 'aria-label': tr('Sessão') } }, segResume, segNew),
      h('label', { class: 'ui-set__label', attrs: { for: 'ui-cast-prompt' }, text: tr('Pedido') }), prompt,
      status,
      h('div', { class: 'ui-cast__actions' }, back, start)));
    const watch = async () => {
      if (!this.el.open || !this.content.contains(start)) return;
      const latest = await this.ctx.store.castJobs();
      if (!this.el.open || !this.content.contains(start)) return;
      available = latest.available;
      calling = !!active(latest.jobs, id);
      const failed = latest.jobs.filter((job) => job.cast === id && job.status === 'failed').at(-1);
      // Chegou: o personagem já está andando para a sala, a janela sai da frente.
      if (sent && !calling && latest.jobs.some((job) => job.cast === id && job.op === 'start' && job.status === 'done')) { this.el.close(); return; }
      start.textContent = calling ? tr('chamando…') : tr('Chamar');
      status.textContent = !available ? (this.catalog?.provider === 'omp' ? HOST_OFF() : tr('Sem conexão com o Habblaud.')) : calling ? openingText(this.catalog?.provider, active(latest.jobs, id)?.runtime) : failed?.error ?? '';
      sync();
      setTimeout(() => void watch(), 2000);
    };
    setTimeout(() => void watch(), 2000);
  }

  private async remove(member: CastMember): Promise<void> {
    if (!confirm(tr('Apagar {0} do elenco?', [member.name]))) return;
    const error = await this.ctx.store.deleteCast(member.id);
    if (error) { this.content.append(h('p', { role: 'alert', text: error })); return; }
    await this.open();
  }

  private edit(member?: CastMember, agent?: AgentInfo): void {
    if (!this.catalog) return;
    const zeroclaw = this.catalog.provider === 'zeroclaw';
    let seed = member?.seed ?? agent?.seed ?? crypto.getRandomValues(new Uint32Array(1))[0];
    let look: 'f' | 'm' = member?.look ?? agent?.look ?? 'f';
    let base = appearanceFromSeed(seed, { look });
    const fields = new AppearanceFields();
    fields.set({ ...base, ...(member?.parts ?? agent?.parts) });
    const field = (label: string, control: HTMLElement) => h('label', { class: 'ui-cast__field' }, h('span', { class: 'ui-set__label', text: label }), control);
    const name = h('input', { class: 'ui-rename__input', type: 'text', attrs: { maxlength: '24', required: '' } });
    name.value = member?.name ?? agent?.name ?? '';
    const kind = h('select', { class: 'ui-rename__input' });
    for (const [value, label] of zeroclaw ? [['main', tr('Principal')]] : [['main', tr('Principal')], ['advisor', tr('Advisor')], ['sub', tr('Subagente')]]) kind.append(h('option', { text: label, attrs: { value } }));
    kind.value = member?.kind ?? 'main';
    const binding = h('select', { class: 'ui-rename__input' });
    binding.append(h('option', { text: tr('Sem agente fixo'), attrs: { value: '' } }));
    const named = zeroclaw ? this.catalog.named ?? [] : [];
    for (const item of named) {
      const owner = this.members.find((other) => other.id !== member?.id && other.agent === item.alias);
      const option = h('option', { text: owner
        ? tr('{0} — em uso por {1}', [item.alias, owner.name])
        : `${item.alias} · ${item.model}`, attrs: { value: item.alias } });
      option.disabled = !!owner;
      binding.append(option);
    }
    binding.value = member?.agent ?? '';
    const match = h('input', { class: 'ui-rename__input', type: 'text' });
    match.value = member?.match?.join(', ') ?? '';
    const choices = h('fieldset', {}, h('legend', { text: tr('Escolha um ou mais tipos') }));
    const types = new Set(['scout', 'task', 'reviewer', 'security-reviewer', 'seance', 'sonic', 'explore', ...this.recentTypes, ...(member?.match ?? [])]);
    const checks: HTMLInputElement[] = [];
    const selectedTypes = () => match.value.split(',').map((value) => value.trim()).filter(Boolean);
    const syncChecks = () => {
      const selected = selectedTypes();
      for (const check of checks) check.checked = selected.includes(check.value);
    };
    for (const type of types) {
      const check = h('input', { type: 'checkbox', attrs: { value: type } });
      checks.push(check);
      check.addEventListener('change', () => {
        const selected = selectedTypes().filter((value) => value !== type);
        if (check.checked) selected.push(type);
        match.value = selected.join(', ');
      });
      choices.append(h('label', { style: 'display: block' }, check, ` ${type}`));
    }
    match.addEventListener('input', syncChecks);
    syncChecks();
    // Com a lista de modelos do omp: seletor agrupado como o da gaveta; sem ela (nenhuma sessão com a extensão), texto.
    const current = member?.model ?? '';
    const known = [...this.knownModels];
    let model: HTMLInputElement | HTMLSelectElement;
    let modelControl: HTMLElement;
    if (zeroclaw) {
      model = h('select', { class: 'ui-rename__input', attrs: { required: '' } });
      model.append(h('option', { text: tr('Escolha o modelo'), attrs: { value: '', disabled: '' } }));
      for (const option of castModelOptions(this.catalog)) model.append(h('option', { text: option.label, attrs: { value: option.value } }));
      modelControl = model;
    } else if (known.length) {
      const sel = h('select', { class: 'ui-rename__input', attrs: { 'aria-label': tr('Modelo') } });
      const allGroups = modelGroups(known, current);
      const total = allGroups.reduce((n, g) => n + g.options.length, 0);
      const fill = (query: string, chosen = sel.value) => {
        sel.replaceChildren(h('option', { text: tr('Padrão do omp'), attrs: { value: '' } }));
        for (const g of filterModelGroups(allGroups, query, chosen)) {
          const group = h('optgroup', { attrs: { label: g.label } });
          group.append(...g.options.map((o) => h('option', { text: o.label, attrs: { value: o.value } })));
          sel.append(group);
        }
        sel.value = chosen;
      };
      fill('', current);
      model = sel;
      if (total > 15) {
        const search = h('input', {
          class: 'ui-rename__input',
          type: 'search',
          attrs: { placeholder: tr('Filtrar…'), 'aria-label': tr('Filtrar…'), autocomplete: 'off', spellcheck: 'false' },
        });
        search.addEventListener('input', () => fill(search.value));
        modelControl = h('div', { class: 'ui-cast__model-pick' }, search, sel);
      } else {
        modelControl = sel;
      }
    } else {
      model = h('input', { class: 'ui-rename__input', type: 'text', attrs: { maxlength: '200', placeholder: tr('provedor/modelo (vazio = padrão do omp)') } });
      modelControl = model;
    }
    model.value = zeroclaw ? (current ? (validCastModel(this.catalog, current) ? current : '') : castDefaultModel(this.catalog) ?? '') : current;
    const instructions = h('textarea', { class: 'ui-rename__input ui-spawn__prompt', attrs: { maxlength: '8000' } });
    instructions.value = member?.instructions ?? '';
    const idle = h('input', { class: 'ui-rename__input', type: 'number', attrs: { min: '0', max: '1440', step: '1' } });
    idle.value = String(member?.idleMinutes ?? CAST_IDLE_MINUTES);
    const account = h('select', { class: 'ui-rename__input' });
    account.append(h('option', { text: tr('Padrão'), attrs: { value: '' } }));
    for (const item of this.ctx.store.snapshot?.accounts ?? []) if (item.provider === 'omp') account.append(h('option', { text: item.name, attrs: { value: item.id } }));
    account.value = member?.account ?? '';
    const error = h('p', { role: 'alert', class: 'ui-char__error' });
    const roll = h('button', { class: 'ui-btn', type: 'button', text: tr('Sortear'), on: { click: () => {
      seed = crypto.getRandomValues(new Uint32Array(1))[0];
      base = appearanceFromSeed(seed, { look }); fields.set({ ...base });
    } } });
    const lookSelect = h('select', { class: 'ui-rename__input' });
    lookSelect.append(h('option', { text: tr('Feminino'), attrs: { value: 'f' } }), h('option', { text: tr('Masculino'), attrs: { value: 'm' } }));
    lookSelect.value = look;
    lookSelect.addEventListener('change', () => { look = lookSelect.value === 'm' ? 'm' : 'f'; base = appearanceFromSeed(seed, { look }); fields.set({ ...base }); });
    let persistedBinding: string | undefined;
    const save = h('button', { class: 'ui-btn ui-btn--primary', type: 'button', text: tr('Salvar'), on: { click: () => void (async () => {
      if (persistedBinding) {
        save.disabled = cancel.disabled = true;
        try {
          const result = await this.ctx.store.castList();
          if ('error' in result) { error.textContent = result.error; return; }
          this.members = result.members;
          const saved = this.members.find((item) => item.agent === persistedBinding);
          if (saved) this.edit(saved);
          else error.textContent = tr('Erro ao carregar o elenco.');
        } catch {
          error.textContent = tr('Erro ao carregar o elenco.');
        } finally {
          save.disabled = cancel.disabled = false;
        }
        return;
      }
      const types = selectedTypes();
      const problem = validateCast(name.value, types);
      if (problem || !fields.value) { error.textContent = problem ?? tr('Aparência inválida.'); return; }
      const bound = zeroclaw && binding.value;
      if (bound && (!named.some((item) => item.alias === bound)
        || this.members.some((other) => other.id !== member?.id && other.agent === bound))) {
        error.textContent = tr('Este agente fixo não está disponível.'); return;
      }
      if (zeroclaw && !bound && !validCastModel(this.catalog, model.value)) { error.textContent = tr('Escolha o modelo'); return; }
      const body: Omit<CastMember, 'id'> = { name: name.value.trim(), look, seed, kind: kind.value as CastMember['kind'], parts: changedParts(base, fields.value), ...(kind.value === 'sub' ? { match: types } : {}), ...(kind.value === 'main' ? { ...(bound ? { agent: bound } : { ...(model.value ? { model: model.value } : {}), ...(instructions.value ? { instructions: instructions.value } : {}) }), idleMinutes: Number(idle.value), ...(!zeroclaw && account.value ? { account: account.value } : {}) } : {}) };
      save.disabled = binding.disabled = cancel.disabled = true;
      try {
        const failure = await this.ctx.store.saveCast(member ? { ...body, id: member.id } : body, member ? undefined : agent?.id);
        if (failure) { error.textContent = failure; return; }
        if (bound) {
          persistedBinding = bound;
          save.textContent = tr('Tentar novamente');
          for (const control of this.content.querySelectorAll<HTMLInputElement | HTMLSelectElement | HTMLTextAreaElement | HTMLButtonElement>('input, select, textarea, button')) control.disabled = true;
          const result = await this.ctx.store.castList();
          if ('error' in result) { error.textContent = result.error; return; }
          this.members = result.members;
          const saved = this.members.find((item) => item.agent === bound);
          if (!saved) { error.textContent = tr('Erro ao carregar o elenco.'); return; }
          this.edit(saved);
        } else await this.open();
      } catch {
        error.textContent = tr('Não foi possível salvar as configurações do agente.');
      } finally {
        save.disabled = cancel.disabled = false;
        binding.disabled = !!persistedBinding;
      }
    })() } });
    const cancel = h('button', { class: 'ui-btn', type: 'button', text: tr('Cancelar'), on: { click: () => persistedBinding ? void this.open() : this.showList() } });
    const group = (title: string, ...children: HTMLElement[]) => h('section', { class: 'ui-set-group' }, h('h3', { text: title }), ...children);
    const modelField = field(tr('Modelo'), modelControl);
    const instructionsField = field(tr('Instruções'), instructions);
    const settings = new NamedCastSettings(member?.id, member?.agent, (busy) => {
      save.disabled = binding.disabled = cancel.disabled = busy;
    });
    const execution = group(tr('Execução'), ...(named.length ? [field(tr('Agente fixo'), binding)] : []), modelField, instructionsField,
      field(tr('Ociosidade em minutos (0 = nunca)'), idle), ...(!zeroclaw ? [field(tr('Conta'), account)] : []),
      ...(named.length ? [settings.el] : []));
    const syncBinding = () => {
      const bound = zeroclaw && !!binding.value;
      modelField.hidden = instructionsField.hidden = bound;
      model.disabled = instructions.disabled = bound;
      settings.setBinding(binding.value);
    };
    binding.addEventListener('change', syncBinding);
    syncBinding();
    const sub = group(tr('Subagente'), choices, field(tr('Tipos de subagente (separados por vírgula; vazio = qualquer)'), match));
    const syncKind = () => {
      execution.hidden = kind.value !== 'main';
      sub.hidden = kind.value !== 'sub';
    };
    kind.addEventListener('change', syncKind);
    syncKind();
    this.content.replaceChildren(h('div', { class: 'ui-cast__form' },
      group(tr('Identidade'), field(tr('Nome'), name), field(tr('Tipo'), kind),
        field(tr('Aparência'), lookSelect), fields.preview, roll, fields.groups),
      execution, sub, error, h('div', { class: 'ui-cast__actions' }, cancel, save)));
  }
}
