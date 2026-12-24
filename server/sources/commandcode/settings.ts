// Opções do Command Code escolhidas em Configurações, persistidas em <dataDir>/commandcode.json. `zdr`: retenção
// zero (CMD_ZDR=1) nas sessões que o Habblaud abre pelo auxiliar do host (scripts/codex-bridge.ts). Desligada por padrão:
// os modelos grátis do Command Code não aceitam retenção zero.
import { mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { dirname } from 'node:path';
import { COMMANDCODE_SUGGEST_DAILY_MAX, type CommandCodeSuggestBlock, type CommandCodeSuggestionsBlocked } from '../../../shared/commandcode-events';
import { errMsg, log } from '../../log';
import { tr } from '../../../shared/i18n';

export class CommandCodeSettings {
  zdr = false;
  /** Último catálogo informado pelo mod: vale antes de haver sessão aberta. */
  models: string[] = [];
  nonZdrModels: string[] = [];

  /** Sugestões da próxima mensagem. Ligadas por padrão; arquivo ilegível as desliga (chamada paga). */
  suggestions = true;
  /** Dia (do servidor) e quantas chamadas ele já liberou: vai para o arquivo, para o reinício não zerar o teto. */
  private day = '';
  private count = 0;
  private blocked: CommandCodeSuggestBlock | undefined;

  /** `file` null = só em memória (testes). */
  constructor(private readonly file: string | null, private readonly now: () => number = Date.now) {}

  load(): void {
    if (!this.file) return;
    try {
      const j = JSON.parse(readFileSync(this.file, 'utf8')) as { zdr?: unknown; models?: unknown; nonZdrModels?: unknown; suggestions?: unknown; day?: unknown; suggestionCount?: unknown };
      this.zdr = j.zdr === true;
      this.suggestions = j.suggestions === undefined || j.suggestions === true;
      this.day = typeof j.day === 'string' ? j.day : '';
      const count = j.suggestionCount;
      // Contador estragado: vale o teto, até o dia virar.
      this.count = typeof count === 'number' && Number.isSafeInteger(count) && count >= 0 ? count : COMMANDCODE_SUGGEST_DAILY_MAX;
      this.models = modelIds(j.models);
      this.nonZdrModels = modelIds(j.nonZdrModels);
    } catch (err) {
      if ((err as NodeJS.ErrnoException).code !== 'ENOENT') this.suggestions = false;
      if ((err as NodeJS.ErrnoException).code !== 'ENOENT') log.warn(tr('commandcode.json ilegível ({0}); retenção zero desligada.', [errMsg(err)]));
    }
  }

  setZdr(on: boolean): void {
    this.zdr = on;
    this.save();
  }

  setSuggestions(on: boolean): void {
    this.suggestions = on;
    this.save();
  }

  get suggestionsBlocked(): CommandCodeSuggestionsBlocked | undefined {
    if (!this.suggestions) return undefined;
    return this.day === this.today() && this.count >= COMMANDCODE_SUGGEST_DAILY_MAX ? 'limit' : this.blocked;
  }

  /** Libera uma chamada e a conta; sem conseguir gravar a conta, não libera. */
  takeSuggestion(): boolean {
    if (!this.suggestions) return false;
    const today = this.today();
    if (this.day !== today) {
      this.day = today;
      this.count = 0;
    }
    if (this.count >= COMMANDCODE_SUGGEST_DAILY_MAX) return false;
    this.count++;
    return this.save();
  }

  suggestionResult(blocked?: CommandCodeSuggestBlock): void {
    this.blocked = blocked;
  }

  private today(): string {
    const d = new Date(this.now());
    return `${d.getFullYear()}-${d.getMonth() + 1}-${d.getDate()}`;
  }

  setCatalog(catalog: { models: string[]; nonZdrModels: string[] }): void {
    const models = modelIds(catalog.models);
    const nonZdrModels = modelIds(catalog.nonZdrModels);
    // O mod repete o catálogo: só grava quando muda.
    if (JSON.stringify([models, nonZdrModels]) === JSON.stringify([this.models, this.nonZdrModels])) return;
    this.models = models;
    this.nonZdrModels = nonZdrModels;
    this.save();
  }

  private save(): boolean {
    if (!this.file) return true;
    try {
      mkdirSync(dirname(this.file), { recursive: true });
      writeFileSync(`${this.file}.tmp`, JSON.stringify({ version: 1, zdr: this.zdr, ...(this.models.length ? { models: this.models, nonZdrModels: this.nonZdrModels } : {}), ...(this.suggestions ? {} : { suggestions: false }), ...(this.day ? { day: this.day, suggestionCount: this.count } : {}) }, null, 2));
      renameSync(`${this.file}.tmp`, this.file);
      return true;
    } catch (err) {
      log.warn(tr('Não consegui gravar {0}: {1}', [this.file, errMsg(err)]));
      return false;
    }
  }
}

function modelIds(raw: unknown): string[] {
  return Array.isArray(raw) ? raw.filter((id): id is string => typeof id === 'string' && !!id && id.length <= 200).slice(0, 1000) : [];
}
