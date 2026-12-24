// Rotas das mensagens pelo escritório. A trava (recurso ligado + Host local) já foi conferida em http/app.ts; o
// guard (http/guard.ts) já exigiu JSON e Origin local nos POST (contra CSRF).
//
//   POST /api/messages          (página)  {agentId, text, attachments?, deliverAs?, expectedSessionId?, clientRequestId?}: 201 OutboxMessage (queued) | 400 | 404 | 409 | 429
//                                         deliverAs: aside | followUp | steer no OMP; followUp | steer no ZeroClaw; omitido = followUp
//   POST /api/messages/control  (página)  {agentId, model?, thinking?, command?, stop?, resume?, expectedSessionId?}: mesmas respostas
//                                         OMP aceita os controles existentes; ZeroClaw aceita só stop:true ou command:'new', isolados
//   POST /api/messages/completions (página) {agentId, expectedSessionId, slash}: consulta efêmera, sem entrar na fila
//   GET  /api/messages/:id      (página)  situação sem texto/anexos: 200 OutboxMessage | 404
//                                         ZeroClaw delivered = buffer local aceito, sem ack de aplicação, conclusão ou replay automático
//   POST /api/mod/inbox         (plugin)  {session, account?}: 200 {messages: InboxMessage[]} (e marca a presença)
//   POST /api/mod/inbox/ack     (plugin)  {session, results: [{id, ok, error?}]}: 200 {ok: true}
//   POST /api/codex/bridge/poll (auxiliar do Codex no host, npm run codex:bridge)
//                                         {}: 200 {messages: [{id, account, codexHome, thread, text}]} (marca a presença)
//   POST /api/codex/bridge/ack  (auxiliar) {results: [{id, ok, error?}]}: 200 {ok: true}
import type { IncomingMessage, ServerResponse } from 'node:http';
import { randomUUID } from 'node:crypto';
import { ompSlashName, OMP_SESSION_ID } from '../../shared/omp-events';
import { HttpError, readJson, sendJson } from '../http/app';
import { InvalidRequest, MAX_OPEN, parseControl, type MessageRegistry } from './registry';
import { tr } from '../../shared/i18n';
import { AttachmentError } from '../spawn/attachments';

const ITEM = /^\/api\/messages\/([^/]+)$/;

function methodNotAllowed(res: ServerResponse, allow: string): void {
  res.setHeader('Allow', allow);
  sendJson(res, 405, { error: tr('método não permitido') });
}

function fail(res: ServerResponse, err: unknown): void {
  if (res.headersSent) return void res.destroy();
  if (err instanceof HttpError || err instanceof AttachmentError) sendJson(res, err.status, { error: err.message });
  else if (err instanceof InvalidRequest) sendJson(res, 400, { error: err.message, ...(err.attachmentsExpired ? { attachmentsExpired: true } : {}) });
  else sendJson(res, 500, { error: tr('erro interno') });
}

type CompletionItem = { label: string; description?: string; text: string };
type Suggestions = { items: CompletionItem[]; hint?: string };

function displayText(value: unknown): value is string {
  return typeof value === 'string' && value.length <= 512 && !!value.trim() && !/[\p{Cc}\p{Cs}\p{Zl}\p{Zp}]/u.test(value);
}

function suggestions(raw: Record<string, unknown>, slash: string): Suggestions {
  const items: CompletionItem[] = [];
  const hint = displayText(raw.hint) ? raw.hint : undefined;
  const command = ompSlashName(slash);
  let bytes = Buffer.byteLength(JSON.stringify({ items, hint }));
  if (Array.isArray(raw.items)) {
    for (const item of raw.items) {
      if (!displayText(item?.label) || (item.description !== undefined && !displayText(item.description)) ||
          ompSlashName(item.text) !== command) continue;
      const clean = { label: item.label, description: item.description, text: item.text };
      bytes += Buffer.byteLength(JSON.stringify(clean)) + 1;
      if (bytes > 180 * 1024) break;
      items.push(clean);
      if (items.length === 100) break;
    }
  }
  return { items, hint };
}

export function createMessageRoutes(registry: MessageRegistry) {
  const reply = (res: ServerResponse, r: ReturnType<MessageRegistry['send']>) => {
    if ('message' in r) return sendJson(res, 201, r.message);
    switch (r.error) {
      case 'not-found':
        return sendJson(res, 404, { error: tr('agente desconhecido: ele já saiu do escritório?') });
      case 'unavailable':
        return sendJson(res, 409, { error: r.reason, ...(r.code ? { code: r.code } : {}) });
      case 'too-many':
        return sendJson(res, 429, { error: tr('já há {0} mensagens esperando a entrega para este agente: espere a sessão buscar', [MAX_OPEN]) });
    }
  };

  const send = async (req: IncomingMessage, res: ServerResponse) => reply(res, registry.send(await readJson(req)));
  const upload = async (req: IncomingMessage, res: ServerResponse) => {
    const result = await registry.uploadAttachment(req);
    sendJson(res, 201, result);
  };

  // Uma consulta por sessão: digitar de novo invalida inclusive a resposta já em trânsito.
  const pending = new Map<string, {
    id: string; agentId: string; slash: string; sent: boolean;
    valid: () => boolean; finish: (result?: Suggestions) => void;
  }>();

  const complete = async (req: IncomingMessage, res: ServerResponse, commandsOf: Parameters<MessageRegistry['control']>[1]) => {
    const { agentId, expectedSessionId: sessionId, slash } = parseControl(await readJson(req));
    if (!sessionId || !OMP_SESSION_ID.test(sessionId) || !slash?.includes(' ')) throw new InvalidRequest(tr('comando inválido'));
    const command = ompSlashName(slash);
    const valid = () => registry.canComplete(agentId, sessionId) && !!commandsOf?.(agentId)?.some(c => c.name === command);
    if (res.destroyed) return;
    if (!valid()) return sendJson(res, 409, { error: tr('comando inválido') });
    // Command Code: o servidor já tem as listas, responde na hora.
    if (agentId.startsWith('commandcode:')) return sendJson(res, 200, { sessionId, ...suggestions({ items: registry.commandCodeCompletions(agentId, slash!) }, slash!) });
    pending.get(sessionId)?.finish();
    if (pending.size >= 64) return sendJson(res, 200, { sessionId, items: [] });
    const id = randomUUID();
    const expire = () => finish();
    const timer = setTimeout(expire, 8000);
    const finish = (result: Suggestions = { items: [] }) => {
      clearTimeout(timer);
      res.off('close', expire);
      pending.delete(sessionId);
      if (res.destroyed) return;
      if (!valid()) return sendJson(res, 409, { error: tr('a conversa do agente mudou') });
      sendJson(res, 200, { sessionId, ...result });
    };
    res.once('close', expire);
    pending.set(sessionId, { id, agentId, slash, sent: false, valid, finish });
  };

  const inbox = async (req: IncomingMessage, res: ServerResponse) => {
    let completion: { id: string; slash: string } | undefined;
    const messages = registry.inbox(await readJson(req), (agentId, session) => {
      const query = pending.get(session);
      if (!query || query.sent || query.agentId !== agentId) return;
      if (!query.valid()) return query.finish();
      query.sent = true;
      completion = { id: query.id, slash: query.slash };
    });
    sendJson(res, 200, { messages, completion });
  };

  const ack = async (req: IncomingMessage, res: ServerResponse) => {
    const raw = await readJson(req) as { session: string; completion?: Record<string, unknown> };
    registry.ack(raw);
    const query = pending.get(raw.session);
    if (query?.sent && raw.completion?.id === query.id) query.finish(suggestions(raw.completion, query.slash));
    sendJson(res, 200, { ok: true });
  };

  const codexPoll = async (req: IncomingMessage, res: ServerResponse) => {
    sendJson(res, 200, { messages: registry.codexPoll(await readJson(req)) });
  };

  const codexAck = async (req: IncomingMessage, res: ServerResponse) => {
    registry.codexAck(await readJson(req));
    sendJson(res, 200, { ok: true });
  };

  const post = (req: IncomingMessage, res: ServerResponse, handler: (req: IncomingMessage, res: ServerResponse) => Promise<void>) => {
    if ((req.method ?? 'GET') !== 'POST') return methodNotAllowed(res, 'POST');
    handler(req, res).catch((err) => fail(res, err));
  };

  return (req: IncomingMessage, res: ServerResponse, path: string, commandsOf?: Parameters<MessageRegistry['control']>[1]) => {
    if (path === '/api/messages') return post(req, res, send);
    if (path === '/api/messages/attachments') return post(req, res, upload);
    if (path === '/api/messages/completions') return post(req, res, () => complete(req, res, commandsOf));
    if (path === '/api/messages/control') return post(req, res, async () => reply(res, registry.control(await readJson(req), commandsOf)));
    if (path === '/api/mod/inbox') return post(req, res, inbox);
    if (path === '/api/mod/inbox/ack') return post(req, res, ack);
    if (path === '/api/codex/bridge/poll') return post(req, res, codexPoll);
    if (path === '/api/codex/bridge/ack') return post(req, res, codexAck);
    const m = ITEM.exec(path);
    if (!m) return sendJson(res, 404, { error: tr('rota desconhecida') });
    const method = req.method ?? 'GET';
    if (method !== 'GET' && method !== 'HEAD') return methodNotAllowed(res, 'GET');
    let id: string;
    try {
      id = decodeURIComponent(m[1]);
    } catch {
      return sendJson(res, 400, { error: tr('id inválido') });
    }
    const msg = registry.get(id);
    if (msg) sendJson(res, 200, msg);
    else sendJson(res, 404, { error: tr('mensagem desconhecida: ela já foi resolvida há mais de 10 min ou o Habblaud reiniciou') });
  };
}
