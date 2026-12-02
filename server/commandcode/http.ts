import type { IncomingMessage, ServerResponse } from 'node:http';
import { tr } from '../../shared/i18n';
import { HttpError, readJson, sendJson } from '../http/app';
import { errMsg, log } from '../log';
import type { CommandCodeLive } from '../sources/commandcode/live';
import { recordOf } from '../sources/commandcode/parser';

export async function handleCommandCodeEvent(req: IncomingMessage, res: ServerResponse, live?: CommandCodeLive): Promise<void> {
  const event = recordOf(recordOf(await readJson(req))?.event);
  if (!event || typeof event.hook_event_name !== 'string') {
    throw new HttpError(400, tr('esperado um evento de hook do Command Code com hook_event_name'));
  }
  let ok = false;
  try {
    ok = live?.applyHookEvent(event) === true;
  } catch (err) {
    log.warnOnce(`commandcode-event:${errMsg(err)}`, tr('Eventos do Command Code: falha ao aplicar um evento ({0}).', [errMsg(err)]));
  }
  sendJson(res, 200, { ok });
}
