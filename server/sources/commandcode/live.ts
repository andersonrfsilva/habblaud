import type { CommandCodeEvent } from '../../../shared/commandcode-events';

export interface CommandCodeLive {
  /** `needsStart`: a fonte não tem a lista de modelos da sessão e pede o `session_start` de novo. */
  applyModEvent(event: CommandCodeEvent): { ok: boolean; needsStart?: true };
}
