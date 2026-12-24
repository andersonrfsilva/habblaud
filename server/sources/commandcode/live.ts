import type { CommandCodeEvent } from '../../../shared/commandcode-events';
import type { OmpSkill } from '../../../shared/omp-events';

export interface CommandCodeLive {
  /** `needsStart`: a fonte não tem a lista de modelos da sessão e pede o `session_start` de novo. `suggest`: o mod pode sugerir a próxima mensagem. */
  applyModEvent(event: CommandCodeEvent): { ok: boolean; needsStart?: true; suggest?: true };
  skillsOf?(agentId: string): readonly OmpSkill[] | undefined;
  commandsOf?(agentId: string): readonly OmpSkill[] | undefined;
}
