import type { CommandCodeEvent } from '../../../shared/commandcode-events';

export interface CommandCodeLive {
  applyModEvent(event: CommandCodeEvent): boolean;
}
