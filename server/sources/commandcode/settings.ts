// Opções do Command Code escolhidas em Configurações, persistidas em <dataDir>/commandcode.json. Hoje só `zdr`: retenção
// zero (CMD_ZDR=1) nas sessões que o Habblaud abre pelo auxiliar do host (scripts/codex-bridge.ts). Desligada por padrão:
// os modelos grátis do Command Code não aceitam retenção zero.
import { mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { dirname } from 'node:path';
import { errMsg, log } from '../../log';
import { tr } from '../../../shared/i18n';

export class CommandCodeSettings {
  zdr = false;

  /** `file` null = só em memória (testes). */
  constructor(private readonly file: string | null) {}

  load(): void {
    if (!this.file) return;
    try {
      const j = JSON.parse(readFileSync(this.file, 'utf8')) as { zdr?: unknown };
      this.zdr = j.zdr === true;
    } catch (err) {
      if ((err as NodeJS.ErrnoException).code !== 'ENOENT') log.warn(tr('commandcode.json ilegível ({0}); retenção zero desligada.', [errMsg(err)]));
    }
  }

  setZdr(on: boolean): void {
    this.zdr = on;
    if (!this.file) return;
    try {
      mkdirSync(dirname(this.file), { recursive: true });
      writeFileSync(`${this.file}.tmp`, JSON.stringify({ version: 1, zdr: on }, null, 2));
      renameSync(`${this.file}.tmp`, this.file);
    } catch (err) {
      log.warn(tr('Não consegui gravar {0}: {1}', [this.file, errMsg(err)]));
    }
  }
}
