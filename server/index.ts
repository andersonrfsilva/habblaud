// Servidor do Habblaud: observa as sessões abertas do Claude Code (todas as contas),
// mantém o modelo do escritório e transmite via SSE. Sem dependências de runtime.
//   npm run dev    -> tsx server/index.ts --dev (Vite em middleware mode, HMR no mesmo servidor)
//   npm run demo   -> idem, com --demo (simulador ligado, como HABBLAUD_DEMO=1)
//   npm start      -> node dist/server/index.js (serve dist/client)
import { existsSync } from 'node:fs';
import http from 'node:http';
import { join } from 'node:path';
import { codexDirsRefused, isDefaultDir } from './accounts/detect';
import { AccountsService } from './accounts/service';
import { QuotaCollector } from './accounts/quota';
import { isTruthy, loadConfig, messagesOffReason, terminalOffReason, worldSocketUrl } from './config';
import { createApiHandler, sendJson } from './http/app';
import { createBrandHandler } from './http/brand';
import { createRequestGuard, isLoopbackHost } from './http/guard';
import { createRemoteGate, isRemoteRequest, loadSecret, RemoteSessions, startRemoteListener, type RemoteListener } from './http/remote';
import { Hub } from './http/sse';
import { createStaticHandler } from './http/static';
import { TerminalStreams } from './http/terminal';
import { createTimelineHandler } from './http/timeline';
import { TIMELINE_DIR, TimelineRecorder } from './history/timeline';
import { DayStatsService } from './history/daystats';
import { describeStateMigration, legacyEnvWarning, migrateLegacyStateDir } from './legacy';
import { errMsg, log } from './log';
import { NameStore } from './model/names';
import { CastStore } from './model/cast';
import { CastLauncher } from './cast/launcher';
import { ZeroClawCast } from './cast/zeroclaw';
import { NamedAgentSettings } from './cast/named';
import { Office } from './model/office';
import { RoomAliases } from './model/room-aliases';
import { OmpSettings } from './sources/omp/settings';
import { createPtyRoutes } from './http/pty';
import { claudeBinFrom, isExecutableFile, loadPty, PtyManager, type ScreenFactory, type SpawnPty } from './pty/manager';
import { loadHeadlessScreen } from './pty/screen';
import { openMainAgent, SessionHistory } from './sources/history';
import { HistorySet, SourceSet } from './sources/source';
import { createPermissionRoutes } from './permissions/http';
import { PermissionRegistry } from './permissions/registry';
import { codexAccountOf } from './codex/http';
import { HOOK_KEY_FILE, loadHookKey } from './codex/key';
import { createCodexQueueRunner, findCodexBin } from './messages/codex';
import { createAsideRoutes, handleAsideProgress } from './asides/http';
import { AsideStore } from './asides/store';
import { createMessageRoutes } from './messages/http';
import { MessageRegistry } from './messages/registry';
import { ZeroClawDelivery } from './messages/zeroclaw';
import type { CodexLive } from './sources/codex/live';
import { ClaudeWatcher } from './sources/watcher';
import { discoverCodexDirs } from './sources/codex/accounts';
import { CodexHistory } from './sources/codex/history';
import { OmpHistory } from './sources/omp/history';
import { CommandCodeHistory } from './sources/commandcode/history';
import { CodexSource } from './sources/codex/source';
import { OmpSource } from './sources/omp/source';
import { UsageHistory } from './sources/omp/usage-history';
import { CommandCodeSource } from './sources/commandcode/source';
import { COMMANDCODE_SUBSCRIPTION_URL, COMMANDCODE_USAGE_URL, commandCodeKey, parseCommandCodeUsage } from './sources/commandcode/usage';
import { CommandCodeSettings } from './sources/commandcode/settings';
import type { OmpLive } from './sources/omp/live';
import { ZeroClawConnector } from './sources/zeroclaw/connector';
import { ZeroClawMirror } from './sources/zeroclaw/mirror';
import { ZeroClawSource } from './sources/zeroclaw/source';
import { ZeroClawHistory } from './sources/zeroclaw/history';
import { ompBinFrom } from './sources/omp/bin';
import { configureLocalLinks } from './sources/links';
import { Summarizer } from './summaries/summarizer';
import { SessionMarksStore } from './marks/store';
import { createBuildReader, readBuildInfo } from './build';
import { UpdateChecker } from './updates/checker';
import { ModelIntelligence } from './intelligence/artificial-analysis';
import { getLocale, tr } from '../shared/i18n';
import type { WorldLocale } from '../shared/world/protocol';
import type { AgentInfo } from '../shared/types';
import { createCliRunner, createOpener, SpawnService } from './spawn/spawn';
import { runnableClaudeBin } from './claude-bin';
import { AttachmentStore } from './spawn/attachments';
import { accessRooms, recentFolders } from './spawn/folders';
import { DictationService } from './dictation/dictation';
import { createWhisperTranscriber, findWhisper } from './dictation/whisper';
import { DeliveryIndex } from './deliveries/deliveries';
import { FileFetcher } from './deliveries/fetcher';
import { WorldClient } from './world/client';
import { createWorldRoutes } from './world/http';
import { WorldService } from './world/service';
import { WorldSettingsStore } from './world/settings';
import { OwnerSocial } from './world/social';
import { BuildingTokens } from './world/tokens';
import { BuildingUplink } from './world/uplink';
import { WorldViewer } from './world/viewer';

const config = loadConfig();
const startedAt = Date.now();

// Nome antigo (CodeTown, até a 0.3.2): leva ~/.codetown para ~/.habblaud antes de ler qualquer estado e avisa
// das variáveis CODETOWN_* que não valem mais. No Docker, quem migra é o docker:up.
if (!config.inDocker) {
  const r = migrateLegacyStateDir(config.home);
  const msg = describeStateMigration(r);
  if (msg) (r.error ? log.warn : log.info)(msg);
}
const legacyEnv = legacyEnvWarning(Object.keys(process.env));
if (legacyEnv) log.warn(legacyEnv);

const names = new NameStore(join(config.dataDir, 'names.json'));
names.load();
const sessionMarks = new SessionMarksStore(join(config.dataDir, 'session-marks.json'));
sessionMarks.load();
const cast = new CastStore(join(config.dataDir, 'cast.json'), { namedAliases: config.zeroclawCatalog?.named?.map((entry) => entry.alias) });
cast.load();
// Nomes de sala escolhidos pelo usuário (botão direito > Renomear).
const roomAliases = new RoomAliases(join(config.dataDir, 'rooms.json'));
roomAliases.load();
// Opções do omp escolhidas em Configurações (sala por projeto).
const ompSettings = new OmpSettings(join(config.dataDir, 'omp.json'));
ompSettings.load();
const commandcodeSettings = new CommandCodeSettings(join(config.dataDir, 'commandcode.json'));
commandcodeSettings.load();

// Office, contas e fontes de agentes se referenciam (avisos de mudança / fontes): ligação tardia.
const late: { office?: Office; agents?: SourceSet; permissions?: PermissionRegistry; messages?: MessageRegistry; ptys?: PtyManager; ptyOff?: string; castLauncher?: CastLauncher } = {};
// Versão nova: consulta a release mais recente no GitHub a cada 6 h (HABBLAUD_UPDATE_CHECK=0 desliga).
const updates = new UpdateChecker({
  current: config.version,
  repo: config.repo,
  enabled: config.updateCheck,
  file: join(config.dataDir, 'updates.json'),
  onChange: () => late.office?.markDirty(),
});
updates.load();
// Índice de inteligência dos modelos (Artificial Analysis): só com ARTIFICIAL_ANALYSIS_API_KEY; uma consulta por dia.
const intelligence = new ModelIntelligence({
  apiKey: config.artificialAnalysisKey,
  file: join(config.dataDir, 'artificial-analysis.json'),
  onChange: () => late.office?.setModelIntelligence((models) => intelligence.lookup(models)),
});
intelligence.load();
// Habblaud World (server/world/): a conta e o personagem neste computador. Ligado por padrão (server.habblaud.com, ou
// HABBLAUD_WORLD_URL); nada sai do computador antes de a pessoa criar a conta e entrar. HABBLAUD_WORLD=0 esconde tudo
// (rotas 404 e nada na interface); uma HABBLAUD_WORLD_URL recusada deixa o recurso desligado.
const worldStore = new WorldSettingsStore(join(config.dataDir, 'world.json'));
if (config.world.enabled && config.world.url) worldStore.load();
// O social leve do dono (world/social.ts): likes do dia, "enquanto você estava fora", batidas na porta e bloqueados.
const worldSocial = config.world.enabled ? new OwnerSocial({ session: () => worldStore.get()?.deviceId, onChange: () => late.office?.markDirty() }) : undefined;
const world = config.world.enabled
  ? new WorldService({
      config: config.world,
      terminal: config.terminal,
      store: worldStore,
      client: config.world.url ? new WorldClient({ baseUrl: config.world.url, version: config.version }) : undefined,
      onChange: () => late.office?.markDirty(),
      social: worldSocial,
    })
  : undefined;
const accounts = new AccountsService({
  dirs: config.claudeDirs,
  home: config.home,
  env: process.env,
  usageDir: config.usageDir,
  tenantQuota: !!config.quota,
  onChange: () => late.office?.markDirty(),
});
const quota = config.quota ? new QuotaCollector({ ...config.quota, onResult: (usage) => accounts.setTenantQuota(usage) }) : undefined;
const office = new Office({
  names,
  cast,
  castLauncher: () => late.castLauncher,
  roomAlias: (path) => roomAliases.get(path),
  roomTitles: config.roomTitles,
  version: config.version,
  // No modo dev o Vite serve o cliente direto do código-fonte: não há build para comparar.
  build: config.dev ? undefined : createBuildReader(config.rootDir),
  startedAt,
  accounts: (sessions) => accounts.list(sessions),
  sources: () => late.agents?.sources() ?? [],
  accountName: (id) => accounts.find(id)?.detected.name,
  terminal: config.terminal,
  permissions: () => late.permissions?.snapshot() ?? new Map(),
  messages: config.messages ? () => late.messages?.reachable() ?? new Set() : undefined,
  ptys: () => (late.ptys ? { status: late.ptys.status(), list: late.ptys.list() } : { status: { enabled: false, reason: late.ptyOff ?? tr('desligado') }, list: [] }),
  updates: () => updates.status(),
  world: () => world?.meta() ?? { enabled: false, configured: false, state: 'off' },
  ompRoomByProject: config.ompDirs.length ? () => ompSettings.roomByProject : undefined,
});
const castLauncher: CastLauncher | undefined = config.terminal ? new CastLauncher({
  dataDir: config.dataDir,
  member: (id) => cast.get(id),
  agents: () => office.list(),
  account: (id) => {
    const entries = accounts.entriesOf('omp');
    return (id ? entries.find((entry) => entry.id === id) : entries[0])?.detected.configDir;
  },
  changed: () => office.markDirty(),
  idle: (agent) => office.castIdle(agent),
  commandcode: config.commandcodeDirs.length > 0,
  commandcodeZdr: () => commandcodeSettings.zdr,
  commandcodeNonZdr: () => commandcodeSettings.nonZdrModels,
  terminalOf: (id) => commandcode?.terminalOf(id),
  commandcodeModelOf: (session) => commandcode?.lastModelOf(session),
  replaced: (id) => office.closeMain(id),
  zeroclaw: config.zeroclawCatalog ? new ZeroClawCast({
    catalog: config.zeroclawCatalog,
    home: config.castFolder ?? config.home,
    connector: () => zeroclawConnector,
    delivery: () => zeroclawDelivery,
    messages: () => late.messages,
    account: () => zeroclaw?.accountId,
    ready: () => !!zeroclaw?.sources().some((source) => source.ok),
    afterOpen: async () => { await zeroclaw?.flush(); },
  }) : undefined,
  ...(config.castMax ? { max: config.castMax } : {}),
  ...(config.castFolder ? { folder: config.castFolder } : {}),
}) : undefined;
late.castLauncher = castLauncher;
// Resumo das respostas (Android): HTTP configurado ou Tiny do omp; manda texto ao modelo, então só com as mensagens.
const summaries = config.messages ? new Summarizer({
  http: config.summaryHttp,
  bin: () => ompBinFrom(process.env, config.home),
  agentDir: () => accounts.entriesOf('omp')[0]?.detected.configDir,
}) : undefined;
// As contas do omp aparecem depois que as fontes sobem: abre o omp dos resumos alguns segundos depois.
if (summaries) setTimeout(() => summaries.warm(), 10_000).unref();
// Fontes de agentes, uma por ferramenta (sources/source.ts): a do Claude Code e, depois dela, a do Codex (quando há
// pastas do Codex; HABBLAUD_CODEX=0 desliga), com o histórico dela no HistorySet abaixo e as contas registradas por
// ela mesma (accounts.setProviderAccounts). `codex` também recebe os eventos dos hooks do Codex (CodexLive).
const claude = new ClaudeWatcher({ accounts, office, inDocker: config.inDocker });
const agents = new SourceSet([claude]);
const codexDirs = config.codex ? discoverCodexDirs(process.env, config.home) : [];
const codex = codexDirs.length ? new CodexSource({ accounts, office, dirs: codexDirs, env: process.env, home: config.home }) : undefined;
if (codex) agents.add(codex);
// Eventos dos hooks do Codex (POST /api/codex/events, mod/habblaud-codex/hook.mjs): vão para a fonte do Codex ao vivo
// (CodexLive); sem ela (nenhuma pasta do Codex ou HABBLAUD_CODEX=0) a rota responde {ok: false}.
const codexLive: CodexLive | undefined = codex;
const codexHookKeyPath = config.inDocker ? process.env.HABBLAUD_CODEX_HOOK_KEY?.trim() : join(config.home, '.habblaud', HOOK_KEY_FILE);
const codexHookKey = codex && codexHookKeyPath ? loadHookKey(codexHookKeyPath, config.inDocker ? undefined : 0o600) : undefined;
if (codex && !codexHookKey) {
  log.warn(config.inDocker
    ? 'Codex: chave do hook indisponível. Rode npm run docker:up para montar a chave.'
    : 'Codex: chave do hook indisponível. As decisões ficam no terminal.');
}
// A do omp (quando há agent dir com sessions/; HABBLAUD_OMP=0 desliga) entra do mesmo jeito; `omp` também recebe os eventos
// da extensão do Habblaud no omp (POST /api/omp/events, OmpLive); sem ela a rota responde {ok: false}.
const usageHistory = new UsageHistory(join(config.dataDir, 'usage-history.json'));
usageHistory.load();
const omp = config.ompDirs.length
  ? new OmpSource({ accounts, office, dirs: config.ompDirs, env: process.env, home: config.home, usage: config.ompUsage, roomByProject: () => ompSettings.roomByProject, usageHistory })
  : undefined;
if (omp) agents.add(omp);
const ompLive: OmpLive | undefined = omp;
// Opt-in: no connector, timers or data directories exist without the loopback gateway URL.
const zeroclawMirror = config.zeroclawUrl ? new ZeroClawMirror({ dataDir: config.dataDir, diagnostic: (message) => log.warn(message) }) : undefined;
let zeroclaw: ZeroClawSource | undefined;
const zeroclawConnector = config.zeroclawUrl && zeroclawMirror ? new ZeroClawConnector({
  url: config.zeroclawUrl, dataDir: config.dataDir,
  metadataOf: (id) => zeroclawMirror.metadataOf(id),
  beforeOpen: (input) => zeroclaw!.prepare(input),
}) : undefined;
if (zeroclawConnector && zeroclawMirror) {
  zeroclaw = new ZeroClawSource({ accounts, office, connector: zeroclawConnector, mirror: zeroclawMirror });
  agents.add(zeroclaw);
}
const commandcode = config.commandcodeDirs.length ? new CommandCodeSource({ accounts, office, dirs: config.commandcodeDirs, onCatalog: (c) => commandcodeSettings.setCatalog(c), suggestions: commandcodeSettings }) : undefined;
if (commandcode) agents.add(commandcode);
const commandcodeUsage = config.commandcodeUsage
  ? accounts.entriesOf('commandcode').map((e) => new QuotaCollector({
      url: COMMANDCODE_USAGE_URL, detailUrl: COMMANDCODE_SUBSCRIPTION_URL, tokenFile: join(e.dir, 'auth.json'), name: 'Command Code',
      readToken: commandCodeKey, parse: parseCommandCodeUsage, onResult: (usage) => accounts.setUsage(e.id, usage),
    }))
  : [];
late.office = office;
if (config.artificialAnalysisKey) office.setModelIntelligence((models) => intelligence.lookup(models));
late.agents = agents;
// Página que pode responder pelo escritório: Host local na porta local; na remota, só com permissions liberado.
const hub = new Hub(office, {
  canAnswer: (req) => (isRemoteRequest(req) ? !!config.remote?.allow.has('permissions') : isLoopbackHost(req.headers.host)),
  marks: () => sessionMarks.list(),
});
// "Meu dia": amostra o escritório a cada segundo e persiste em <dataDir>/stats/ (ver history/daystats.ts).
const stats = new DayStatsService({ dir: join(config.dataDir, 'stats'), snapshot: () => hub.current() });
stats.load();
// O prédio no Habblaud World (world/uplink.ts): só com o servidor do mundo aceito. Conecta sozinho com a conta aprovada, o
// personagem criado, a trava do terminal e sem pausa; o pacote sai só da projeção (shared/world/projection.ts).
const worldTokens = new BuildingTokens({ stats });
const worldUplink =
  world && config.world.url
    ? new BuildingUplink({
        url: worldSocketUrl(config.world.url),
        version: config.version,
        build: () => {
          const b = readBuildInfo(config.rootDir);
          return { commit: b.commit, dirty: b.dirty };
        },
        locale: () => getLocale() as WorldLocale,
        store: worldStore,
        canAct: () => config.terminal,
        agents: () => office.list(),
        subscribe: (cb) => office.onChange(cb),
        booting: () => office.isBooting(),
        tokens: () => worldTokens.read(),
        lastFile: join(config.dataDir, 'world-last-uplink.json'),
        onGoodbye: (reason) => world.goodbye(reason),
        onLeft: () => world.leftElsewhere(),
        onChange: () => office.markDirty(),
      })
    : undefined;
if (world && worldUplink) world.attachUplink(worldUplink);
// A cena Mundo (world/viewer.ts): a cidade pela mesma conexão do prédio, só com a cena aberta no navegador.
const worldViewer = worldUplink ? new WorldViewer() : undefined;
if (worldUplink && worldViewer) {
  worldViewer.attach(worldUplink);
  worldUplink.attachCity(worldViewer);
}
if (worldUplink && worldSocial) {
  worldSocial.attach(worldUplink);
  worldUplink.attachOwner(worldSocial);
}
// Terminal: só existe com bind local (ver terminalOffReason em config.ts).
// Cada agente com o parser da ferramenta dele (o do Claude Code por padrão).
const terminals = config.terminal
  ? new TerminalStreams({ office, transcriptPathOf: (id) => agents.transcriptPathOf(id), parserFor: (id) => agents.parserFor(id) })
  : undefined;
// Histórico do terminal (sessões recentes, abertas ou encerradas, de todas as ferramentas): mesma trava.
const history = config.terminal
  ? new HistorySet([new SessionHistory({ accounts: () => accounts.entries(), openAgentOf: (acc, sid) => openMainAgent(office.list(), acc, sid) })])
  : undefined;
if (history && codex) history.add(new CodexHistory({ accounts: () => accounts.entriesOf('codex'), openAgentOf: (acc, sid) => openMainAgent(office.list(), acc, sid) }));
if (history && omp) history.add(new OmpHistory({ accounts: () => accounts.entriesOf('omp'), openAgentOf: (acc, sid) => openMainAgent(office.list(), acc, sid) }));
if (history && zeroclaw && zeroclawConnector && zeroclawMirror) history.add(new ZeroClawHistory({
  connector: zeroclawConnector, mirror: zeroclawMirror, account: () => zeroclaw!.accountId,
  openAgentOf: (acc, sid) => openMainAgent(office.list(), acc, sid),
  diagnostic: (message) => log.warn(message),
}));
if (history && commandcode) history.add(new CommandCodeHistory({ accounts: () => accounts.entriesOf('commandcode'), openAgentOf: (acc, sid) => openMainAgent(office.list(), acc, sid) }));
// Último estado do agente de cada sessão: entregas de quem já saiu do escritório (sem agentId) mantêm nome e avatar.
// shortcut: só em memória, some ao reiniciar o servidor; persistir se isso incomodar.
const seenAgents = new Map<string, AgentInfo>();
office.onChange(() => {
  for (const a of office.list()) if (a.kind === 'main') seenAgents.set(`${a.account}:${a.sessionId}`, a);
});
// Entregas: o fim de cada pedido, lido dos transcripts do histórico (mesma trava do terminal). Os arquivos entregues
// são lidos aqui (Node, ou pasta de conta montada no Docker) ou pelo auxiliar do host.
function mapHostPath(p: string): string | undefined {
  for (const e of accounts.entries()) {
    const host = e.detected.configDir.replace(/\/+$/, '');
    if (host && p.startsWith(`${host}/`)) return `${e.dir.replace(/\/+$/, '')}${p.slice(host.length)}`;
  }
  return undefined;
}
const deliveries = history
  ? new DeliveryIndex({
      sessions: (window) => history.list(window),
      resolve: (account, sessionId) => {
        const r = history.resolve(account, sessionId);
        return 'path' in r ? r : undefined;
      },
      isBusy: (id) => {
        const st = office.list().find((a) => a.id === id)?.status;
        return st === 'working' || st === 'waiting' || st === 'shell';
      },
      agentName: (id) => office.list().find((a) => a.id === id)?.name,
      // Docker: a pasta do projeto é do host; sem como conferir aqui, o link vale e o auxiliar decide ao abrir.
      exists: config.inDocker ? (p) => { const m = mapHostPath(p); return m ? existsSync(m) : true; } : undefined,
      lastSeen: (account, sessionId) => {
        const a = seenAgents.get(`${account}:${sessionId}`);
        return a && { name: a.name, appearance: { seed: a.seed, look: a.look, kind: a.kind, ...(a.parts ? { parts: a.parts } : {}) } };
      },
    })
  : undefined;
const deliveryFiles = deliveries || config.messages
  ? new FileFetcher({
      direct: !config.inDocker,
      mapHostPath,
    })
  : undefined;
// Linha do tempo do timelapse: grava cada snapshot novo (com throttle) em <dataDir>/timeline.
const timelineDir = join(config.dataDir, TIMELINE_DIR);
const timeline = config.timeline ? new TimelineRecorder({ dir: timelineDir }) : undefined;
if (timeline) hub.onSnapshot(({ reserve: _reserve, ...snap }) => timeline.ingest(snap));
// Responder pelo escritório (hook PermissionRequest): age sobre as sessões, então segue a mesma trava.
const permissions = config.terminal
  ? new PermissionRegistry({
      office,
      viewers: () => hub.localSize,
      answerLater: () => !!config.remote?.allow.has('permissions'),
      // Só o Claude Code: a busca da resposta dada no terminal lê o formato do transcript dele.
      transcriptPathOf: (id) => claude.transcriptPathOf(id),
      // Pedidos do hook do Codex: a conta pela pasta CODEX_HOME que ele manda.
      codexAccount: (account, codexHome) => codexAccountOf(accounts.entriesOf('codex'), account, codexHome),
      demoDecide: (id, d) => office.decideDemoPermission(id, d),
      demoDetail: (id) => office.demoPermission(id),
    })
  : undefined;
late.permissions = permissions;
// Mensagens pelo escritório (plugin habblaud-mensagens): entram na sessão como se você as tivesse digitado, então
// seguem a mesma trava (e HABBLAUD_MENSAGENS=0 desliga só elas). Ao Codex vão por `codex queue` (messages/codex.ts):
// fora do Docker o próprio servidor roda o comando (HABBLAUD_CODEX_BIN ou `codex` do PATH); no Docker, o auxiliar do
// host (npm run codex:bridge).
const codexBin = config.messages && !config.inDocker ? findCodexBin(process.env) : undefined;
// Terminal interativo e Novo agente: os dois rodam o Claude Code neste computador, então pedem a mesma liberação,
// HABBLAUD_PTY=1 (aceita os mesmos valores do HABBLAUD_TERMINAL).
const ptyFlag = process.env.HABBLAUD_PTY?.trim();
const ptyOptIn = isTruthy(ptyFlag);
// Novo agente pelo escritório (sessão do Claude Code em segundo plano, ou a tela do app do Claude preenchida): a
// liberação acima mais a trava das mensagens. No Docker, quem roda é o auxiliar do host (npm run codex:bridge).
const spawnOn = config.messages && ptyOptIn;
const attachments = config.messages ? new AttachmentStore({ dir: config.inDocker ? join(config.dataDir, 'attachments-pending') : undefined }) : undefined;
const spawnBin = config.inDocker ? undefined : runnableClaudeBin(process.env);
const spawn = spawnOn
  ? new SpawnService(config.inDocker ? { attachments } : { opener: createOpener(), cli: spawnBin ? createCliRunner(spawnBin) : undefined, attachments })
  : undefined;
// Ditado: no Docker quem transcreve é o auxiliar do host; no Node, o servidor, se achar o Whisper local.
const whisper = config.messages && !config.inDocker ? findWhisper() : undefined;
const dictation = config.messages
  ? new DictationService(whisper && !('missing' in whisper) ? { transcriber: createWhisperTranscriber(whisper) } : {})
  : undefined;
const zeroclawDelivery: ZeroClawDelivery | undefined = config.messages && zeroclawConnector ? new ZeroClawDelivery({
  connector: zeroclawConnector,
  isClosing: (sessionId) => castLauncher?.isClosing(sessionId) ?? false,
  onCancelSession: (sessionId, reason) => late.messages?.cancelZeroClawSession(sessionId, reason),
  onReplacementFailed: (agentId) => office.closeMain(agentId),
}) : undefined;
const messages = config.messages
  ? new MessageRegistry({
      office,
      demoAgent: (id) => office.demoAgent(id),
      demoDeliver: (id, text) => office.deliverDemoMessage(id, text),
      codex: {
        run: codexBin ? createCodexQueueRunner(codexBin) : undefined,
        homeOf: (account) => accounts.entriesOf('codex').find((e) => e.id === account)?.detected.configDir,
      },
      zeroclaw: zeroclawDelivery,
      attachments,
      writeAttachments: (files) => deliveryFiles!.writeAttachments(files),
      onSettled: (id, status, error) => asides?.settled(id, status, error),
    })
  : undefined;
// Bate-papo paralelo: as conversas ficam em <dataDir>/asides/ (uma por sessão do omp). Só com as mensagens ligadas.
const asides = messages
  ? new AsideStore({ dir: join(config.dataDir, 'asides'), office, queue: (id, req) => messages.aside(id, req), discard: (id) => messages.discard(id) })
  : undefined;
late.messages = messages;
// Attach before sources start so restored intentions and intentional closes keep their cast reservation.
castLauncher?.tick();

// Terminal interativo (abrir/assumir sessões e encerrar agentes): opt-in com HABBLAUD_PTY=1, só com bind local, fora
// do Docker, com node-pty e o executável do claude no PATH.
const claudeBinSetting = process.env.HABBLAUD_CLAUDE_BIN?.trim();
const claudeBin = claudeBinFrom();
let spawnPty: SpawnPty | null = null;
let ptyScreen: ScreenFactory | undefined;
let ptyOff: string | undefined;
if (!ptyOptIn) ptyOff = ptyFlag ? tr('desligado por HABBLAUD_PTY={0}', [ptyFlag]) : tr('desligado (ligue com HABBLAUD_PTY=1)');
else if (config.inDocker) ptyOff = tr('indisponível no Docker (rode com npm start)');
else if (!config.terminal) ptyOff = tr('mesma trava do terminal ({0})', [terminalOffReason(process.env, config.host, config.inDocker)]);
else if (!claudeBin) ptyOff = claudeBinSetting ? tr('HABBLAUD_CLAUDE_BIN não encontrado no PATH ({0})', [claudeBinSetting]) : tr('executável "claude" não encontrado no PATH (defina HABBLAUD_CLAUDE_BIN)');
else if (!isExecutableFile(claudeBin)) ptyOff = tr('o executável do Claude Code não roda: {0} (confira o HABBLAUD_CLAUDE_BIN)', [claudeBin]);
else {
  const loaded = await loadPty();
  spawnPty = loaded.spawn;
  ptyOff = loaded.reason;
  if (spawnPty) {
    const screen = await loadHeadlessScreen();
    ptyScreen = screen.create ?? undefined;
    if (screen.reason) log.warn(tr('Terminal interativo sem a tela completa ({0}): ao reconectar, modos como a colagem entre colchetes podem se perder.', [screen.reason]));
  }
}
const ptys = spawnPty
  ? new PtyManager({
      spawn: spawnPty,
      claudeBin: claudeBin ?? 'claude',
      accounts: () => accounts.entries().map((a) => ({ id: a.id, dir: a.dir, isDefault: isDefaultDir(a.dir, config.home) })),
      agent: (id) => {
        const a = office.get(id);
        return a && { id: a.id, kind: a.kind, account: a.account, sessionId: a.sessionId, cwd: office.roomPath(a.roomId) };
      },
      onChange: () => office.markDirty(),
      createScreen: ptyScreen,
    })
  : undefined;
late.ptys = ptys;
late.ptyOff = ptyOff;

if (config.demo) office.setDemo(true);
// As fontes síncronas (a do Claude Code) terminam o boot aqui, antes de o hub começar a transmitir.
void agents.start();
accounts.start();
quota?.start();
for (const c of commandcodeUsage) c.start();
if (quota) log.info('Consulta de cota ligada.');
hub.start();
if (timeline) {
  timeline.start();
  timeline.ingest(hub.current());
}
permissions?.start();
messages?.start();
asides?.start();
stats.start();
updates.start();
intelligence.start();
worldUplink?.start();
const ticker = setInterval(() => {
  try {
    office.tick();
    castLauncher?.tick();
  } catch (err) {
    log.warnOnce(`tick:${errMsg(err)}`, tr('Falha no relógio do escritório: {0}', [errMsg(err)]));
  }
}, 250);

const remoteSessions = config.remote
  ? new RemoteSessions(loadSecret(join(config.dataDir, 'remote-secret')), config.remote, Date.now, join(config.dataDir, 'remote-revoked.json'))
  : undefined;


// Arquivos das pastas de trabalho: as salas reais e ~/projetos. No Docker os caminhos das salas são do host e não
// existem aqui; desligado.
const browseRoots =
  config.terminal && !config.inDocker
    ? () => [
        ...accessRooms(hub.current().rooms, hub.current().agents),
        { path: join(config.home, 'projetos'), label: 'projetos' },
      ]
    : undefined;
// Links relativos do agente para arquivos do projeto viram caminhos que /api/files serve (mesmas raízes).
configureLocalLinks(browseRoots);

const api = createApiHandler({
  browse: browseRoots ? { roots: browseRoots } : undefined,
  renameRoom: (id, name) => {
    const path = office.roomPath(id);
    if (!path) return undefined;
    roomAliases.set(path, name);
    office.refreshRoomNames();
    return office.roomName(id);
  },
  setOmpRoomByProject: config.ompDirs.length
    ? (on) => {
        ompSettings.setRoomByProject(on);
        office.markDirty();
        return ompSettings.roomByProject;
      }
    : undefined,
  office,
  hub,
  accounts,
  sources: () => agents.sources(),
  version: config.version,
  inDocker: config.inDocker,
  terminal: config.terminal,
  terminals,
  sessions: history,
  timeline: createTimelineHandler({ dir: timelineDir, recording: !!timeline }),
  permissions: permissions ? createPermissionRoutes(permissions) : undefined,
  messages: messages ? createMessageRoutes(messages) : undefined,
  notesFile: join(config.dataDir, 'notes.json'),
  asides: asides ? { page: createAsideRoutes(asides), progress: (req, res) => handleAsideProgress(req, res, asides) } : undefined,
  pty: ptys ? createPtyRoutes(ptys) : undefined,
  spawn,
  castLauncher,
  commandcodeZdr: config.commandcodeDirs.length
    ? { get: () => commandcodeSettings.zdr, set: (on) => { commandcodeSettings.setZdr(on); return commandcodeSettings.zdr; }, catalog: () => ({ models: commandcodeSettings.models, nonZdrModels: commandcodeSettings.nonZdrModels }),
        suggestions: {
          get: () => ({ suggestions: commandcodeSettings.suggestions, suggestionsModel: commandcodeSettings.suggestionsModel, suggestionsModels: commandcodeSettings.suggestionsModels, ...(commandcodeSettings.suggestionsBlocked ? { suggestionsBlocked: commandcodeSettings.suggestionsBlocked } : {}) }),
          set: (on) => {
            commandcodeSettings.setSuggestions(on);
            if (!on) commandcode?.clearPredictions();
          },
          choose: (model) => {
            const result = commandcodeSettings.chooseSuggestModel(model);
            if (result === 'ok') commandcode?.clearPredictions();
            return result;
          },
        } }
    : undefined,
  castNamed: zeroclawConnector ? new NamedAgentSettings(config.dataDir, zeroclawConnector) : undefined,
  attachments,
  dictation,
  deliveries,
  files: deliveryFiles,
  spawnFolders: async () => {
    const snap = hub.current();
    const last = new Map<string, number>();
    for (const a of snap.agents) last.set(a.roomId, Math.max(last.get(a.roomId) ?? 0, a.lastEventAt ?? 0));
    const rooms = accessRooms(snap.rooms, snap.agents).map((r) => ({ path: r.path, lastAt: last.get(r.roomId) ?? 0 }));
    return recentFolders(history ? await history.list().catch(() => []) : [], rooms);
  },
  codexLive,
  codexHookKey,
  commandcodeLive: commandcode,
  ompLive,
  stats,
  updates,
  remote: config.remote ? { is: isRemoteRequest, allows: (f) => config.remote!.allow.has(f) } : undefined,
  remoteSessions,
  world: world ? createWorldRoutes(world, worldViewer, worldSocial) : undefined,
  summaries,
  marks: sessionMarks,
});

const server = http.createServer();
server.keepAliveTimeout = 65_000;
server.headersTimeout = 70_000;
let closeVite: (() => Promise<void>) | undefined;

function parseUrl(req: http.IncomingMessage): URL {
  try {
    return new URL(req.url ?? '/', 'http://localhost');
  } catch {
    return new URL('/', 'http://localhost');
  }
}

/** Quem atende o que não é /api: o Vite (dev) ou os arquivos de dist/client (produção). */
let fallback: (req: http.IncomingMessage, res: http.ServerResponse, url: URL) => void;
if (config.dev) {
  // Import dinâmico: o bundle de produção nunca carrega o Vite.
  const { createServer } = await import('vite');
  const vite = await createServer({
    configFile: join(config.rootDir, 'vite.config.ts'),
    server: { middlewareMode: true, ws: { server } },
    appType: 'spa',
  });
  closeVite = () => vite.close();
  fallback = (req, res) => vite.middlewares(req, res);
} else {
  const serveStatic = createStaticHandler(join(config.rootDir, 'dist', 'client'));
  fallback = (req, res, url) => serveStatic(req, res, url.pathname);
}
const brand = createBrandHandler(config.dataDir);


// Host/Origin/Content-Type: barra DNS rebinding e CSRF antes de qualquer rota (inclusive o Vite).
const guard = createRequestGuard({ allowedHosts: config.allowedHosts, looseLoopbackOrigin: config.dev });

server.on('request', (req, res) => {
  const url = parseUrl(req);
  try {
    if (guard(req, res)) return;
    if (!api(req, res, url) && !brand(req, res, url.pathname)) fallback(req, res, url);
  } catch (err) {
    log.warn(tr('Erro ao responder {0} {1}: {2}', [req.method, url.pathname, errMsg(err)]));
    if (!res.headersSent) sendJson(res, 500, { error: tr('erro interno') });
    else res.destroy();
  }
});

server.on('error', (err: NodeJS.ErrnoException) => {
  if (err.code === 'EADDRINUSE') log.error(tr('A porta {0} já está em uso (defina HABBLAUD_PORT para usar outra).', [config.port]));
  else log.error(tr('Erro no servidor HTTP: {0}', [errMsg(err)]));
  process.exit(1);
});

/**
 * Porta remota (celular na rede local): o mesmo app, mas toda requisição passa pelo login (http/remote.ts) antes da
 * API. A porta principal segue só local; quem separa as duas é a porta em que a conexão chegou.
 */
let remoteListener: RemoteListener | undefined;
if (config.remote && remoteSessions) {
  const remote = config.remote;
  const gate = createRemoteGate({
    config: remote,
    sessions: remoteSessions,
    secure: !!remote.tls,
    trustProxy: remote.trustProxy,
    caFile: remote.tls?.caFile,
  });
  remoteListener = startRemoteListener(
    remote,
    (req, res) => {
      const url = parseUrl(req);
      try {
        if (guard(req, res)) return;
        if (gate(req, res, url)) return;
        if (!api(req, res, url) && !brand(req, res, url.pathname)) fallback(req, res, url);
      } catch (err) {
        log.warn(tr('Erro ao responder (remoto) {0} {1}: {2}', [req.method, url.pathname, errMsg(err)]));
        if (!res.headersSent) sendJson(res, 500, { error: tr('erro interno') });
        else res.destroy();
      }
    },
    log,
    config.allowedHosts,
  );
  remoteListener.server.once('listening', () => {
    const allow = [...remote.allow].join(', ') || tr('só ver');
    const where = config.inDocker ? tr('publicada pelo HABBLAUD_REMOTE_BIND') : remote.host;
    const scheme = remote.tls ? 'HTTPS' : tr('HTTP SEM criptografia (HABBLAUD_REMOTE_INSECURE_HTTP)');
    log.info(tr('   Acesso remoto: ligado na porta {0} ({1}), {2}, com login; libera: {3}.', [remote.port, where, scheme, allow]));
    if (remote.trustProxy.size) log.info(tr('   Acesso remoto: confia em {0} como proxy (X-Forwarded-For e X-Forwarded-Proto).', [[...remote.trustProxy].join(', ')]));
    for (const bad of remote.trustProxyInvalid) log.warn(tr('   Acesso remoto: HABBLAUD_REMOTE_TRUST_PROXY ignorou "{0}" (não é um endereço IP).', [bad]));
    if (remote.allow.has('spawn') && !spawn) log.warn(tr('   Acesso remoto: "spawn" liberado, mas o Novo agente está desligado (ligue com HABBLAUD_PTY=1).'));
  });
} else if (config.remoteWarning) {
  log.warn(`   ${config.remoteWarning}.`);
}

server.listen(config.port, config.host, () => {
  const host = config.host === '0.0.0.0' || config.host === '::' ? 'localhost' : config.host;
  log.info(tr('🏢 Habblaud {0}{1}{2} em http://{3}:{4}', [config.version, config.dev ? ' (dev)' : '', config.inDocker ? ' (docker)' : '', host, config.port]));
  const list = accounts.entries();
  if (!list.length) log.warn(tr('Nenhuma pasta do Claude Code encontrada (defina HABBLAUD_CLAUDE_DIRS).'));
  for (const dir of codexDirsRefused(process.env, config.home)) {
    log.warn(tr('{0} é uma pasta do Codex, não do Claude Code: fica fora das contas do Claude Code.', [dir]));
  }
  for (const a of list) {
    const src = agents.sources().find((s) => s.label === a.id);
    const usage = accounts.usageView(a.id).status;
    log.info(tr('   Conta {0} ({1}): {2} sessão(ões) aberta(s) · uso: {3} · {4}', [a.detected.short, a.id, src?.sessions ?? 0, usage, a.dir]));
  }
  if (codex) {
    const codexAccounts = codex.accountEntries();
    const open = codex.sources().reduce((n, s) => n + s.sessions, 0);
    log.info(tr('   Codex: {0} conta(s), {1} sessão(ões) aberta(s).', [codexAccounts.length, open]));
    for (const a of codexAccounts) {
      log.info(tr('   Conta {0} do Codex ({1}): uso: {2} · {3}', [a.detected.short, a.id, accounts.usageView(a.id).status, a.detected.configDir]));
    }
  } else {
    log.info(tr('   Codex: {0}.', [config.codex ? tr('nenhuma pasta do Codex encontrada (defina HABBLAUD_CODEX_DIRS)') : tr('desligado (HABBLAUD_CODEX=0)')]));
  }
  if (omp) {
    const open = omp.sources().reduce((n, s) => n + s.sessions, 0);
    const usage = config.ompUsage
      ? tr('ligado (omp usage a cada 5 min)')
      : config.inDocker
        ? tr('desligado no Docker')
        : tr('desligado (HABBLAUD_OMP_USAGE=0)');
    log.info(tr('   omp: {0} conta(s), {1} sessão(ões) aberta(s); uso do plano: {2}.', [omp.accountEntries().length, open, usage]));
  } else {
    log.info(tr('   omp: {0}.', [config.omp ? tr('nenhuma pasta do omp com sessions/ encontrada (defina HABBLAUD_OMP_DIRS)') : tr('desligado (HABBLAUD_OMP=0)')]));
  }
  if (commandcode) {
    const sources = commandcode.sources();
    const open = sources.reduce((n, s) => n + s.sessions, 0);
    log.info(tr('   Command Code: {0} conta(s), {1} sessão(ões) aberta(s).', [sources.length, open]));
  } else {
    log.info(tr('   Command Code: {0}.', [config.commandcode ? tr('nenhuma pasta do Command Code com projects/ encontrada (defina HABBLAUD_COMMANDCODE_DIRS)') : tr('desligado (HABBLAUD_COMMANDCODE=0)')]));
  }
  if (office.isDemo()) log.info(tr('   Modo demonstração ligado (agentes simulados misturados aos reais).'));
  if (config.terminal) log.info(tr('   Terminal: ligado (acesso só local).'));
  else log.info(tr('   Terminal: desligado ({0}).', [terminalOffReason(process.env, config.host, config.inDocker)]));
  log.info(ptys ? tr('   Terminal interativo: ligado ({0}).', [claudeBin]) : tr('   Terminal interativo: {0}.', [ptyOff ?? tr('desligado')]));
  log.info(
    !spawn
      ? tr('   Novo agente: desligado ({0}).', [!ptyOptIn ? tr('ligue com HABBLAUD_PTY=1') : tr('mesma trava das mensagens')])
      : config.inDocker
        ? tr('   Novo agente: ligado, pelo auxiliar do host (deixe npm run codex:bridge rodando no computador).')
        : spawnBin
          ? tr('   Novo agente: ligado ({0} --bg; pasta ainda não confiável abre no app do Claude).', [spawnBin])
          : tr('   Novo agente: ligado, só pelo app do Claude (claude não encontrado no PATH).'),
  );
  log.info(timeline ? tr('   Linha do tempo (timelapse): gravando em {0}.', [timelineDir]) : tr('   Linha do tempo (timelapse): gravação desligada (HABBLAUD_TIMELINE).'));
  log.info(tr('   Responder pelo escritório: {0}.', [config.terminal ? tr('ligado (precisa do mod: npm run mod:install; ou do hook antigo: npm run hooks:install)') : tr('desligado (mesma trava do terminal)')]));
  log.info(
    config.messages
      ? tr('   Mensagens pelo escritório: ligadas (precisa do plugin habblaud-mensagens: npm run mod:install).')
      : tr('   Mensagens pelo escritório: desligadas ({0}).', [messagesOffReason(process.env, config.host, config.inDocker)]),
  );
  if (config.messages) {
    log.info(
      codexBin
        ? tr('   Mensagens ao Codex: pelo codex queue ({0}).', [codexBin])
        : config.inDocker
          ? tr('   Mensagens ao Codex: pelo auxiliar do host (deixe npm run codex:bridge rodando no Mac).')
          : tr('   Mensagens ao Codex: sem o binário do Codex (codex no PATH ou HABBLAUD_CODEX_BIN); o auxiliar npm run codex:bridge também serve.'),
    );
  }
  if (config.world.warning) log.warn(`   ${config.world.warning}.`);
  log.info(
    !world
      ? tr('   Habblaud World: escondido (HABBLAUD_WORLD=0).')
      : !config.world.url
        ? tr('   Habblaud World: desligado (HABBLAUD_WORLD_URL recusada).')
        : tr('   Habblaud World: {0}, conta neste computador: {1}{2}.', [
            config.world.defaultUrl ? tr('{0} (padrão)', [config.world.url]) : config.world.url,
            world.state(),
            config.terminal ? '' : tr(' (só leitura: a trava do terminal está desligada)'),
          ]),
  );
  log.info(
    updates.enabled
      ? tr('   Versão nova: verificando as releases de github.com/{0} a cada 6 h.', [config.repo])
      : tr('   Versão nova: verificação desligada ({0}).', [config.repo ? 'HABBLAUD_UPDATE_CHECK' : tr('package.json sem repositório no GitHub')]),
  );
});

let shuttingDown = false;
function shutdown(signal: string): void {
  if (shuttingDown) return;
  shuttingDown = true;
  log.info(tr('Encerrando ({0})…', [signal]));
  const steps: Array<() => void> = [
    () => clearInterval(ticker),
    () => stats.stop(),
    () => agents.stop(),
    () => quota?.stop(),
    () => commandcodeUsage.forEach((c) => c.stop()),
    () => accounts.stop(),
    () => hub.stop(),
    () => terminals?.stop(),
    () => timeline?.stop(),
    () => permissions?.stop(),
    () => messages?.stop(),
    () => zeroclawDelivery?.stop(),
    () => asides?.stop(),
    () => ptys?.stopAll(),
    () => updates.stop(),
    () => intelligence.stop(),
    () => worldViewer?.stop(),
    () => worldUplink?.stop(),
    () => world?.stop(),
    () => names.flush(),
    () => cast.flush(),
    () => void closeVite?.(),
    () => remoteListener?.close(),
  ];
  for (const step of steps) {
    try {
      step();
    } catch (err) {
      // Um serviço que falha ao parar não pode impedir o process.exit nem os que vêm depois (names.flush grava os nomes).
      log.warn(tr('Falha ao encerrar um serviço: {0}', [errMsg(err)]));
    }
  }
  server.close(() => process.exit(0));
  setTimeout(() => process.exit(0), 1_500).unref();
}
process.on('SIGINT', () => shutdown('SIGINT'));
process.on('SIGTERM', () => shutdown('SIGTERM'));
// Ctrl+Break no console do Windows (no macOS e no Linux o Node só ignora o registro).
process.on('SIGBREAK', () => shutdown('SIGBREAK'));

// Rede de segurança. Exceção não capturada: o estado pode estar pela metade, então registra e sai (o contêiner
// reinicia); antes, tenta salvar os nomes. Promessa rejeitada: não deixa estado pela metade, então só registra.
let crashing = false;
process.on('uncaughtException', (err) => {
  if (crashing) return;
  crashing = true;
  // Só os quadros da stack (sem a mensagem completa), para o log não carregar conteúdo de conversa.
  const frames = String((err as Error)?.stack ?? '').split('\n').filter((l) => l.trimStart().startsWith('at ')).slice(0, 6).join(' | ');
  log.error(tr('Erro não tratado; encerrando para o reinício limpo: {0}', [`${errMsg(err)} ${frames}`.trim()]));
  try {
    names.flush();
  } catch {
    // saindo de qualquer jeito
  }
  try {
    cast.flush();
  } catch {
    // saindo de qualquer jeito
  }
  process.exit(1);
});
process.on('unhandledRejection', (reason) => {
  log.warnOnce(`unhandled:${errMsg(reason)}`, tr('Promessa rejeitada sem tratamento: {0}', [errMsg(reason)]));
});
