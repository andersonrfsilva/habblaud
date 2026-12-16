// Histórico do terminal (rotas /api/sessions/*):
//   GET /api/sessions/recent                       -> RecentSessionsResponse (sessões dos últimos 7 dias)
//   GET /api/sessions/search?q=…[&step=N]          -> SessionSearchResponse (frase nos prompts e respostas)
//   GET /api/sessions/:conta/:sessionId/terminal   -> SSE com o mesmo protocolo do terminal do agente
//   GET /api/sessions/:conta/:sessionId/summary    -> SessionSummary com o resumo do transcript
// Mesma trava do terminal (ServerConfig.terminal + Host local), porque expõem títulos e conversas. A conta
// precisa ser uma das conhecidas, o id precisa ter formato de UUID e o transcript precisa ficar dentro da
// pasta da conta (cada ferramenta valida o seu: sources/history.ts para o Claude Code): nada de path traversal.
// Quem lista e resolve é o HistorySet (sources/source.ts), que junta o histórico de todas as ferramentas.
import type { IncomingMessage, ServerResponse } from 'node:http';
import type { RecentSession, RecentSessionsResponse, SessionSearchResponse } from '../../shared/types';
import { errMsg, log } from '../log';
import { HISTORY_STEPS, historyWindow } from '../sources/history';
import { readSessionSummary } from '../sources/session-summary';
import { SEARCH_QUERY_MAX, SEARCH_QUERY_MIN, SearchQueueFullError, SessionSearch } from '../sources/search';
import type { SessionLookup } from '../sources/source';
import { sendJson } from './app';
import { isLoopbackHost } from './guard';
import type { TerminalStreams } from './terminal';
import { tr } from '../../shared/i18n';

export interface SessionRoutesDeps {
  /** Ausente = recurso desligado (sem bind local). */
  history?: SessionLookup;
  /** Ausente = terminal desligado. */
  terminals?: TerminalStreams;
  /** Porta remota (http/remote.ts): a decisão já tomada pela API; ausente = trava do Host local, como antes. */
  trusted?: boolean;
}

const RECENT_ROUTE = '/api/sessions/recent';
const SEARCH_ROUTE = '/api/sessions/search';
/** Um índice de busca por histórico (o servidor tem um só; os testes criam outros). */
const searches = new WeakMap<SessionLookup, SessionSearch>();
/** Segmentos sem '/'; um %2F só aparece depois de decodificar. */
const SESSION_ROUTE = /^\/api\/sessions\/([^/]+)\/([^/]+)\/(terminal|summary)$/;

/** Por que a trava recusa a requisição (undefined = liberada): os mesmos textos do terminal do agente. */
export function sessionsLockError(enabled: boolean, host: string | undefined, trusted?: boolean): string | undefined {
  if (!enabled) return tr('terminal desligado: ele só funciona com o Habblaud acessível apenas pelo próprio computador');
  if (trusted === false) return tr('não liberado no acesso remoto (veja HABBLAUD_REMOTE_ALLOW)');
  if (trusted === undefined && !isLoopbackHost(host)) return tr('o terminal só abre pelo próprio computador (http://localhost ou http://127.0.0.1)');
  return undefined;
}

function decode(segment: string): string | undefined {
  try {
    return decodeURIComponent(segment);
  } catch {
    return undefined;
  }
}

/** Atende /api/sessions/* (a rota já foi reconhecida pelo prefixo em http/app.ts). */
export function handleSessionsRoute(req: IncomingMessage, res: ServerResponse, path: string, deps: SessionRoutesDeps): void {
  const method = req.method ?? 'GET';
  const sessionMatch = SESSION_ROUTE.exec(path);
  const recent = path === RECENT_ROUTE;
  const search = path === SEARCH_ROUTE;
  if (!recent && !search && !sessionMatch) return sendJson(res, 404, { error: tr('rota desconhecida') });
  if (method !== 'GET' && !(recent && method === 'HEAD')) {
    res.setHeader('Allow', recent ? 'GET, HEAD' : 'GET');
    return sendJson(res, 405, { error: tr('método não permitido') });
  }
  const { history, terminals } = deps;
  const locked = sessionsLockError(!!history && !!terminals, req.headers.host, deps.trusted);
  if (locked || !history || !terminals) return sendJson(res, 403, { error: locked });

  if (search) {
    const params = new URL(req.url ?? '/', 'http://x').searchParams;
    const query = (params.get('q') ?? '').trim();
    if (query.length < SEARCH_QUERY_MIN || query.length > SEARCH_QUERY_MAX) {
      return sendJson(res, 400, { error: tr('a busca precisa ter de {0} a {1} caracteres', [String(SEARCH_QUERY_MIN), String(SEARCH_QUERY_MAX)]) });
    }
    const window = historyWindow(Number(params.get('step') ?? 1));
    let index = searches.get(history);
    if (!index) searches.set(history, (index = new SessionSearch(history, (s) => !isTestSession(s))));
    const abort = new AbortController();
    const disconnect = () => abort.abort();
    // O close da requisição também ocorre normalmente ao fim do GET. A resposta detecta desconexões depois disso.
    const requestClose = () => { if (!req.complete) disconnect(); };
    req.once('close', requestClose);
    res.once('close', disconnect);
    if (res.destroyed) disconnect();
    index
      .search(query, { limit: window.limit, maxAgeMs: window.maxAgeMs }, abort.signal)
      .then((hits) => {
        if (abort.signal.aborted) return;
        const body: SessionSearchResponse = { hits, step: window.step };
        sendJson(res, 200, body);
      })
      .catch((err) => {
        if (abort.signal.aborted) return;
        if (err instanceof SearchQueueFullError) {
          return sendJson(res, 429, { error: tr('muitas buscas em andamento; tente novamente') });
        }
        log.warnOnce(`history-search:${errMsg(err)}`, tr('Histórico de sessões: falha na busca ({0}).', [errMsg(err)]));
        if (!res.headersSent) sendJson(res, 500, { error: tr('não foi possível buscar nas sessões') });
      })
      .finally(() => {
        req.off('close', requestClose);
        res.off('close', disconnect);
      });
    return;
  }
  if (recent) {
    // «Carregar mais» nos Recentes: ?step=2..4 amplia a janela (dias) e o máximo de sessões; sem step, o padrão.
    const window = historyWindow(Number(new URL(req.url ?? '/', 'http://x').searchParams.get('step') ?? 1));
    history
      .list({ limit: window.limit, maxAgeMs: window.maxAgeMs })
      .then((sessions) => {
        const body: RecentSessionsResponse = {
          sessions: sessions.filter((s) => !isTestSession(s)),
          days: window.days,
          limit: window.limit,
          step: window.step,
          maxStep: HISTORY_STEPS.length,
        };
        sendJson(res, 200, body);
      })
      .catch((err) => {
        log.warnOnce(`history-list:${errMsg(err)}`, tr('Histórico de sessões: falha ao listar ({0}).', [errMsg(err)]));
        if (!res.headersSent) sendJson(res, 500, { error: tr('não foi possível listar as sessões') });
      });
    return;
  }

  const account = decode(sessionMatch![1]);
  const sessionId = decode(sessionMatch![2]);
  if (account === undefined || sessionId === undefined) return sendJson(res, 400, { error: tr('endereço inválido') });
  const found = history.resolve(account, sessionId);
  if ('error' in found) return sendJson(res, found.status, { error: found.error });
  if (sessionMatch![3] === 'summary') {
    readSessionSummary(found)
      .then((summary) => sendJson(res, 200, summary))
      .catch((err) => {
        log.warnOnce(`history-summary:${errMsg(err)}`, tr('Histórico de sessões: transcript ilegível ({0}).', [errMsg(err)]));
        if (!res.headersSent) sendJson(res, 500, { error: tr('não foi possível ler o transcript') });
      });
    return;
  }
  terminals.attachSession(req, res, `session:${account}:${sessionId}`, found.path, found.createParser);
}

/**
 * Sessão de teste, fora do Histórico: fechada e sem nenhuma instrução sua (nem título, nem primeiro pedido para usar
 * no lugar). A pasta não conta: trabalho de verdade também roda em `/tmp`. Sessão aberta aparece sempre.
 */
export function isTestSession(s: RecentSession): boolean {
  return !s.open && !s.title;
}
