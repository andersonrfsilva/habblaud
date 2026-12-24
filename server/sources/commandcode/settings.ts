// Opções do Command Code escolhidas em Configurações, persistidas em <dataDir>/commandcode.json. `zdr`: retenção
// zero (CMD_ZDR=1) nas sessões que o Habblaud abre pelo auxiliar do host (scripts/codex-bridge.ts). Desligada por padrão:
// os modelos grátis do Command Code não aceitam retenção zero.
import { mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { dirname } from 'node:path';
import { errMsg, log } from '../../log';
import { tr } from '../../../shared/i18n';

export class CommandCodeSettings {
  zdr = false;
  /** Último catálogo informado pelo mod: vale antes de haver sessão aberta. */
  models: string[] = [];
  nonZdrModels: string[] = [];

  /** `file` null = só em memória (testes). */
  constructor(private readonly file: string | null) {}

  load(): void {
    if (!this.file) return;
    try {
      const j = JSON.parse(readFileSync(this.file, 'utf8')) as { zdr?: unknown; models?: unknown; nonZdrModels?: unknown };
      this.zdr = j.zdr === true;
      this.models = modelIds(j.models);
      this.nonZdrModels = modelIds(j.nonZdrModels);
    } catch (err) {
      if ((err as NodeJS.ErrnoException).code !== 'ENOENT') log.warn(tr('commandcode.json ilegível ({0}); retenção zero desligada.', [errMsg(err)]));
    }
  }

  setZdr(on: boolean): void {
    this.zdr = on;
    this.save();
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

  private save(): void {
    if (!this.file) return;
    try {
      mkdirSync(dirname(this.file), { recursive: true });
      writeFileSync(`${this.file}.tmp`, JSON.stringify({ version: 1, zdr: this.zdr, ...(this.models.length ? { models: this.models, nonZdrModels: this.nonZdrModels } : {}) }, null, 2));
      renameSync(`${this.file}.tmp`, this.file);
    } catch (err) {
      log.warn(tr('Não consegui gravar {0}: {1}', [this.file, errMsg(err)]));
    }
  }
}

function modelIds(raw: unknown): string[] {
  return Array.isArray(raw) ? raw.filter((id): id is string => typeof id === 'string' && !!id && id.length <= 200).slice(0, 1000) : [];
}
