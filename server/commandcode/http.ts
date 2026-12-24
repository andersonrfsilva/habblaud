// Eventos do mod do Habblaud no Command Code (mod/habblaud-commandcode/habblaud.ts): início e fim da sessão, turnos,
// ferramentas, pedidos de permissão e o batimento chegam aqui e vão para a fonte do Command Code (CommandCodeLive).
// Só valem vindos do próprio computador: a trava (Host local e, fora do Docker, conexão pelo loopback) é conferida em
// http/app.ts.
//
//   POST /api/commandcode/events   (mod)   <CommandCodeEvent, ver shared/commandcode-events.ts>: 200 {ok, needsStart?}; fora do formato: 400
import type { IncomingMessage, ServerResponse } from 'node:http';
import { parseCommandCodeEvent } from '../../shared/commandcode-events';
import { tr } from '../../shared/i18n';
import { HttpError, readJson, sendJson } from '../http/app';
import { errMsg, log } from '../log';
import type { TerminalStreams } from '../http/terminal';
import type { CommandCodeLive } from '../sources/commandcode/live';

export async function handleCommandCodeEvent(req: IncomingMessage, res: ServerResponse, live?: CommandCodeLive, terminals?: TerminalStreams): Promise<void> {
  const event = parseCommandCodeEvent(await readJson(req));
  if (!event) throw new HttpError(400, tr('esperado um evento do mod do Command Code ({event, sessionId, at, ...})'));
  const { sessionId, streamId, text } = event;
  if (event.event === 'live_probe' || event.event === 'live_text') {
    // Parciais não passam pela fonte nem pelo escritório.
    const ok = event.event === 'live_probe' || !!(live && streamId && text && terminals?.publishLiveText({ sessionId, streamId, text }, 'commandcode'));
    sendJson(res, 200, { ok, live: !!(live && terminals?.hasLiveReader(sessionId, 'commandcode')) });
    return;
  }
  if (event.event === 'run_end' || event.event === 'session_end') terminals?.clearLiveText(sessionId, 'commandcode');
  let result: ReturnType<CommandCodeLive['applyModEvent']> = { ok: false };
  try {
    result = live?.applyModEvent(event) ?? result;
  } catch (err) {
    log.warnOnce(`commandcode-event:${errMsg(err)}`, tr('Eventos do Command Code: falha ao aplicar um evento ({0}).', [errMsg(err)]));
  }
  sendJson(res, 200, result);
}
