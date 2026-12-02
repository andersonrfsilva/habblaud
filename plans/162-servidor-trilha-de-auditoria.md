# Plano 162: servidor: trilha de auditoria do acesso remoto (login, saída e cada ação pela porta do celular)

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. O revisor cuida de
> `plans/README.md`.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat c8fd8c83..HEAD -- server/http/remote.ts server/http/remote.test.ts server/index.ts server/log.ts server/permissions/http.ts shared/locales README.md README.pt-BR.md README.es.md README.fr.md CHANGELOG.md`
> **Mudança esperada**: a do plano 161 (já mesclado). Em `server/http/remote.ts`: `LoginThrottle.remember`, a
> isenção do teto global, `MAX_KNOWN`/`KNOWN_SAVE_MS`, o terceiro parâmetro `knownFile` com `loadKnown`/`saveKnown`
> (arquivo `remote-known.json`) e `throttle.remember(clientSource(...))` no ramo autenticado de `createRemoteGate`.
> Em `server/http/remote.test.ts`: 7 testes. Em `server/index.ts`: `throttle: new LoginThrottle(Date.now, undefined, join(config.dataDir, 'remote-known.json'))`
> no `createRemoteGate`. Em `shared/locales/{en,es,fr}.ts`: as duas mensagens de `log.warn` da lista de endereços
> conhecidos. Também a frase do teto global nos quatro READMEs e o `CHANGELOG.md`. Qualquer outra diferença nesses
> arquivos: compare com "Estado atual"; se não bater, é PARADA. Se o plano 161 **não** estiver mesclado, é PARADA
> (este plano usa a linha de `clientSource` que ele pôs no ramo autenticado). Este plano não mexe em
> `server/index.ts` nem em `shared/locales`; eles estão no comando só para conferir o 161.

## Status

- **Prioridade**: P2 · **Esforço**: S · **Risco**: LOW (só acrescenta linhas de log; nenhuma resposta muda)
- **Depende de**: 161 (mesclado) · **Categoria**: security (rastreabilidade)
- **Planejado em**: commit `c8fd8c83`, 2026-11-26 (auditoria de lançamento comercial Habblaud/Zaplaud)

## Por que importa

Hoje o servidor não registra nada do acesso remoto: login certo, errado ou bloqueado, saída, quem aprovou um pedido
de permissão, quem abriu ou dispensou um agente, quem baixou um arquivo ou mandou um anexo. Num servidor hospedado
(cliente pagante, porta remota atrás do Traefik), um incidente ("alguém aprovou isso pelo meu celular?", "estão
chutando a minha senha?") não tem resposta. Depois deste plano, cada um desses eventos vira **uma** linha
`auditoria {json}` na saída padrão do servidor (o mesmo destino de todo o log dele: o journal do serviço ou o
`docker logs`), com hora, origem, sessão abreviada, ação e resultado; nunca conteúdo de conversa, de arquivo,
senha, nome de usuário digitado ou cookie.

## Estado atual

- `server/log.ts` (44 linhas): log curto só no console, prefixo `[habblaud] `, regra no topo: "Logs curtos e sem
  conteúdo de conversas (nunca registre prompts, respostas ou segredos)." Objeto exportado, `server/log.ts:32-44`:
  ```ts
  export const log = {
    info: (msg: string) => write('info', msg),
    warn: (msg: string) => write('warn', msg),
    error: (msg: string) => write('error', msg),
    /** Registra só a primeira ocorrência de `key` (evita inundar o log no polling). */
    warnOnce: (key: string, msg: string) => {
  ```
  `write()` (`:12-18`) devolve sem escrever quando `setQuiet(true)` (os testes chamam).
  Não há arquivo de log nem rotação no código: o destino é stdout/stderr (no servidor hospedado, o container roda
  sob systemd via quadlet; no pessoal, `docker compose`). **Não crie arquivo de log.**
- `server/http/remote.ts`: o filtro `createRemoteGate(deps)` é o **único** ponto por onde passa toda requisição da
  porta remota antes da API (`server/index.ts:585-603` chama `guard`, depois `gate`, depois `api`). Por isso a
  trilha fica toda nele (mais uma nota opcional da rota de permissões), sem espalhar chamadas pelas rotas.
  - Login, `server/http/remote.ts:611-658` (números de `c8fd8c83`; o plano 161 não mexe aqui): `source` em `:616`;
    429 antes do corpo em `:622-626` (`tooMany()`), 429 em `:633` (`if (!throttle.begin(source)) return tooMany();`),
    401 em `:646`, 200 em `:647-649` (`const { token, maxAgeS } = deps.sessions.issue();`), 400 em `:651-653`.
  - Logout, `:660-668` (`deps.sessions.revoke(token)`).
  - Ramo autenticado, `:697-701` em `c8fd8c83`; depois do plano 161 tem também a linha
    `throttle.remember(clientSource(req.socket.remoteAddress, req.headers['x-forwarded-for'], trusted));`.
  - `RemoteGateDeps` (`:582-594`) já tem dependência injetável para teste: `verify?: (password, hash) => Promise<boolean>`.
    Siga esse padrão para o registro.
  - `remoteTokens = new WeakMap<IncomingMessage, string>()` (`:450`) é o padrão para guardar algo por requisição.
- Rotas que interessam (todas em `server/http/app.ts`, chegam pela porta remota depois do filtro):
  decisão de permissão `POST /api/permissions/:id/decision` (`server/permissions/http.ts:99-102`, `decide()` em
  `:59-78`; `parseDecision` devolve `behavior` = `allow | deny | terminal | answer`); elenco
  `POST /api/cast/:slug/start`, `POST /api/cast/new`, `POST /api/agents/:id/dismiss` (`app.ts:566-599`); anexos
  `POST /api/messages/attachments` e `POST /api/spawn/attachments`; mensagens `POST /api/messages`; downloads
  `GET /api/files/raw?path=...` (`server/http/files.ts:28-60`; o caminho vai **na query**) e
  `GET /api/deliveries/file/:id` (`app.ts:782-791`; `id` é um hash opaco de 20 hex, `server/deliveries/deliveries.ts:244`).
  `POST /api/summaries` e `POST /api/mermaid` só desenham texto (não mudam nada) e ficam de fora.
- `server/http/remote.test.ts`: arnês `start(allow, opts)` (`:361-466`) monta a porta remota com
  `createRemoteGate({ config: CFG, sessions, secure: false, trustProxy, throttle })` (`:428-434`); o teste
  standalone de `describe('cookie Secure e download da CA')` (`:884-909`) mostra como montar só o filtro com um
  servidor mínimo.

Regras do repositório (de `AGENTS.md`): texto visível passa por `tr('texto em PT')` com tradução em
`shared/locales/` (`npm run i18n:check -- --strict`); mudança visível ganha linha em "Não lançado" no
`CHANGELOG.md`; mudança de comportamento num cliente Zaplaud (Kotlin `android/`, Rust `zaplaud-rs/`) entra no outro
na mesma entrega ou vira pendência em `docs/zaplaud-paridade.md` (aqui nenhum cliente muda); verificação só com
compilação e testes de host (nada de emulador, simulador, Xvfb ou aparelho sem autorização do dono); **o servidor
nunca registra conteúdo de conversa**.

## Decisões

1. **Formato**: uma linha por evento, `[habblaud] auditoria <json>`, com o JSON numa linha só:
   `{"t":"<ISO 8601 UTC>","origem":"<clientSource>","acao":"...","resultado":...,"sessao"?:"<12 hex>","detalhe"?:"..."}`.
   A palavra `auditoria` e as chaves **não** passam por `tr()` (são para `grep`/`jq`, não para leitura).
   - `origem`: exatamente o que o freio usa (`clientSource`: IPv4 inteiro, /64 do IPv6, ou o cliente real atrás do
     proxy confiável).
   - `sessao`: `createHash('sha256').update(token).digest('hex').slice(0, 12)`: liga o login às ações daquele
     aparelho sem expor o cookie.
   - `acao`: `login`, `logout`, ou `<MÉTODO> <pathname>` (sem a query; `pathname` cortado em 200 caracteres).
   - `resultado`: no login, `ok | recusado | bloqueado | invalido`; no logout, `ok`; nas ações, o status HTTP (número)
     ou `interrompido` quando a conexão fechou antes de terminar a resposta.
   - `detalhe`: só o `behavior` da decisão de permissão (`allow`, `deny`, `terminal`, `answer`).
   - **Nunca**: corpo da requisição, query, nome de usuário digitado, senha, cookie, nome de arquivo, texto.
2. **O que entra**: login (todos os desfechos, incluindo os dois 429), logout, e, para requisição **autenticada**:
   todo método que não seja `GET`/`HEAD`/`OPTIONS`, menos `POST /api/summaries` e `POST /api/mermaid`; e os `GET` de
   download `/api/files/raw` e `/api/deliveries/file/...`. 401 de quem não está logado não entra (é ruído de
   cookie vencido). A porta local (loopback, sem login) não entra: é a própria máquina (hooks, plugins).
3. **Onde**: `log.audit(entry)` novo em `server/log.ts` (escreve com `write('info', ...)`; respeita `setQuiet`), e o
   filtro recebe `audit?: (entry: AuditEntry) => void` em `RemoteGateDeps` (padrão `log.audit`), para os testes
   coletarem as linhas.

## Comandos

| Para quê | Comando | Esperado |
|---|---|---|
| Tipos | `npm run typecheck` | sai com 0 |
| Testes do arquivo | `npx vitest run server/http/remote.test.ts server/permissions/http.test.ts` | todos passam |
| Suíte | `npm test` | sai com 0; linha de base em `c8fd8c83`: 206 arquivos, 2972 passaram, 7 pulados (+7 do 161, +5 deste) |
| Traduções | `npm run i18n:check -- --strict` | sai com 0 |

## Escopo

**Dentro:** `server/log.ts`, `server/http/remote.ts`, `server/http/remote.test.ts`, `server/permissions/http.ts`
(uma linha), `README.md`, `README.pt-BR.md`, `README.es.md`, `README.fr.md`, `CHANGELOG.md`.

**Fora:** `server/http/app.ts` e as outras rotas (nada de chamada de auditoria espalhada); arquivo de log, rotação,
`logrotate`; a porta local; `android/`, `zaplaud-rs/`, `client/`; o repositório `omp-tenant`.

## Fluxo git

- No clone `/home/anderson/Desenvolvimento/agentes/habblaud`:
  `git worktree add /tmp/habblaud-162 -b advisor/162-trilha-de-auditoria producao` (com o 161 já em `producao`) e
  trabalhe só lá. Nunca em `~/apps/habblaud` (produção). Rode `npm ci` na worktree.
- Um commit no fim, por exemplo: `feat(server): trilha de auditoria do acesso remoto`.
- Sem push, sem merge, sem deploy.

## Passos

### Passo 1: testes que falham hoje

Em `server/http/remote.test.ts`:

- Acrescente `audit?: (e: AuditEntry) => void` às opções de `start()` (`:361`) e repasse em `createRemoteGate({...,
  audit: opts.audit })`. Importe `type AuditEntry` de `./remote` e `auditNote` (passo 3).
- Novo `describe('trilha de auditoria', ...)` com:
  1. `'login: ok, recusado e bloqueado, com a origem do freio e sem senha nem usuário'`: `const lines: AuditEntry[] = []`,
     `start([], { trustProxy: ['127.0.0.1'], throttle: new LoginThrottle(() => 0), audit: (e) => lines.push(e) })`;
     5 logins errados (`{ user: 'ana', password: 'errada' }`) e um 6º (429) por `X-Forwarded-For: 203.0.113.9`,
     um certo por `198.51.100.7`; espere `lines.map((l) => [l.acao, l.resultado, l.origem])` igual a 5 ×
     `['login', 'recusado', '203.0.113.9']`, 1 × `['login', 'bloqueado', '203.0.113.9']`, 1 ×
     `['login', 'ok', '198.51.100.7']`; o último tem `sessao` casando `/^[0-9a-f]{12}$/`;
     `JSON.stringify(lines)` não contém `'errada'`, `PASSWORD`, `'"ana"'` nem o valor do cookie.
  2. `'ação autenticada entra; leitura e quem não está logado não'`: `start(['permissions'], { audit: (e) => lines.push(e) })`
     (sem `permissions` o stub da rota nem é chamado e a resposta é 403); login (`login()` de `:498`), depois com o cookie:
     `POST /api/permissions/abc/decision` (corpo `{}`; o stub do arnês responde 200), `GET /api/access`,
     `GET /api/files/raw?path=%2Fsegredo.txt`, `POST /api/summaries` (corpo `{ text: 'x' }`); e sem cookie
     `POST /api/permissions/abc/decision`. Espere, além da linha do login, exatamente
     `{ acao: 'POST /api/permissions/abc/decision', resultado: 200 }` e `{ acao: 'GET /api/files/raw', resultado: <o status que vier> }`,
     ambas com a mesma `sessao` da linha do login; nenhuma linha com `segredo` nem com `/api/summaries` nem `/api/access`.
     (Espere o fim da resposta antes de conferir: a linha sai no `close` da resposta; um `await new Promise((r) => setImmediate(r))` depois da última requisição basta.)
  3. `'logout entra'`: login, `POST /api/remote/logout` com o cookie → linha `{ acao: 'logout', resultado: 'ok' }` com `sessao`.
  4. `'detalhe da decisão vem de auditNote'`: filtro standalone como em `:884-901`
     (`createRemoteGate({ config: CFG, sessions: new RemoteSessions(SECRET, CFG), secure: false, audit })`) e um
     servidor cuja "API" chama `auditNote(req, 'allow')` e responde 200 quando o filtro devolve `false`; login, depois
     `POST /api/permissions/x/decision` com o cookie → a linha tem `detalhe: 'allow'`.
  5. `'log.audit escreve uma linha JSON com o prefixo auditoria'`, no mesmo `describe` (importe `log` de `../log`
     junto de `setQuiet`): `setQuiet(false)`,
     `const spy = vi.spyOn(console, 'log').mockImplementation(() => {})`, `log.audit({ origem: '1.2.3.4', acao: 'login', resultado: 'ok' })`,
     espere uma chamada com string que casa `/^\[habblaud\] auditoria \{.*"t":"\d{4}-.*"origem":"1\.2\.3\.4".*\}$/`;
     `spy.mockRestore()` e `setQuiet(true)` num `finally`.

**Verificação**: `npx vitest run server/http/remote.test.ts` → falha (o arquivo nem carrega sem `AuditEntry`,
`auditNote` e `log.audit`: vale como a falha esperada). Siga para o passo 2.

### Passo 2: `log.audit`

Em `server/log.ts`, no objeto `log`:
```ts
  /** Trilha de auditoria (porta remota): uma linha JSON por evento, sem conversa, arquivo, senha, usuário digitado nem cookie. */
  audit: (entry: Record<string, string | number | undefined>) => write('info', `auditoria ${JSON.stringify({ t: new Date().toISOString(), ...entry })}`),
```
(`JSON.stringify` já descarta chaves `undefined`.)

**Verificação**: `npm run typecheck` → sai com 0.

### Passo 3: a trilha no filtro

Em `server/http/remote.ts`:

- Tipo exportado e nota por requisição, perto de `remoteTokens` (`:450`):
  ```ts
  export interface AuditEntry {
    origem: string;
    acao: string;
    resultado: string | number;
    sessao?: string;
    detalhe?: string;
  }
  const auditNotes = new WeakMap<IncomingMessage, string>();
  /** Detalhe curto e fechado (ex.: allow/deny) para a linha de auditoria desta requisição; nunca texto do usuário. */
  export function auditNote(req: IncomingMessage, detail: string): void {
    auditNotes.set(req, detail);
  }
  const sessionTag = (token: string) => createHash('sha256').update(token, 'utf8').digest('hex').slice(0, 12);
  /** Requisição autenticada que entra na trilha: toda mudança (menos as que só desenham texto) e os downloads. */
  function audited(method: string, path: string): boolean {
    if (method === 'GET' || method === 'HEAD') return path === '/api/files/raw' || path.startsWith('/api/deliveries/file/');
    return method !== 'OPTIONS' && path !== '/api/summaries' && path !== '/api/mermaid';
  }
  ```
- `RemoteGateDeps` ganha `/** Linha da trilha de auditoria (injetável nos testes; padrão: log.audit). */ audit?: (entry: AuditEntry) => void;`
  e `createRemoteGate` faz `const audit = deps.audit ?? log.audit;` junto de `verify`.
- Login: chame `audit({ origem: source, acao: 'login', resultado })` em cada desfecho: dentro de `tooMany()`
  (`'bloqueado'`, cobre os dois 429), no 401 (`'recusado'`), no 200 (`'ok'`, com `sessao: sessionTag(token)` do token
  recém-emitido) e no `.catch` do 400 (`'invalido'`, só quando `!res.headersSent`). Não use `body.user` nem `password`.
- Logout: no ramo POST, antes de `revoke`, `audit({ origem: clientSource(...), acao: 'logout', resultado: 'ok', sessao: token ? sessionTag(token) : undefined })`.
- Ramo autenticado: reaproveite a origem que o plano 161 calcula (guarde em `const source = clientSource(...)` e
  passe a `throttle.remember(source)`), e antes do `return false`:
  ```ts
      if (audited(method, path)) {
        const sessao = sessionTag(token);
        res.once('close', () =>
          audit({ origem: source, sessao, acao: `${method} ${path.slice(0, 200)}`, resultado: res.writableFinished ? res.statusCode : 'interrompido', detalhe: auditNotes.get(req) }),
        );
      }
  ```
  (`path` é `url.pathname`: a query, onde `/api/files/raw` leva o caminho, nunca entra.)
- Atualize o comentário do topo do arquivo (`:20-21`, bloco "Sessão:") com uma frase: "Trilha: login, saída e cada
  ação autenticada (não as leituras) viram uma linha `auditoria` no log (log.audit)."

**Verificação**: `npx vitest run server/http/remote.test.ts` → testes 1 a 4 passam; `npm run typecheck` → 0.

### Passo 4: o detalhe da decisão de permissão

Em `server/permissions/http.ts`, `decide()` (`:59-63`), logo depois do `if (!d) { throw ... }`:
```ts
    auditNote(req, d.behavior);
```
com `import { auditNote } from '../http/remote';`. (Na porta local a nota fica num `WeakMap` e some com a requisição;
ninguém a lê.)

**Verificação**: `npx vitest run server/http/remote.test.ts server/permissions/http.test.ts` → todos passam;
`npm run typecheck` → 0.

### Passo 5: documentação

- Nos quatro READMEs, depois do bullet da sessão (`README.pt-BR.md:622-623`, `README.md:338-339`,
  `README.es.md:326-328`, `README.fr.md:331-333`), um bullet novo. Português:
  "- **Registro:** cada login (certo, errado ou bloqueado), cada saída e cada ação feita pela porta do celular (aprovar
  pedido, mandar mensagem ou anexo, abrir ou dispensar agente, baixar arquivo; leituras não) viram uma linha
  `auditoria {…}` no log do servidor, com hora, endereço, sessão abreviada, ação e resultado. Nunca entram mensagens,
  arquivos, senha, usuário digitado nem cookie. Para ver: `docker compose logs habblaud | grep auditoria` (ou o
  journal do serviço)." Inglês, espanhol e francês com o mesmo sentido (o serviço do Compose chama `habblaud`,
  `docker-compose.yml:16`).
- `CHANGELOG.md`, `## [Não lançado]` › `### Adicionado` (já existe, linha 22 em `c8fd8c83`):
  `- **Acesso pelo celular:** trilha de auditoria no log do servidor: login (certo, errado ou bloqueado), saída e cada ação feita pela porta do celular viram uma linha \`auditoria\` com hora, endereço, ação e resultado, sem conteúdo de conversa, arquivo, senha ou cookie.`

**Verificação**: `rg -n "auditoria" README*.md CHANGELOG.md` → 4 READMEs e o CHANGELOG; `npm run i18n:check -- --strict`
→ 0; `npm test` → 0.

## Plano de testes

- 5 novos (passo 1), no padrão dos testes de porta em `server/http/remote.test.ts` (`start()` `:361`, `request()`
  `:469`, `login()` `:498`) e do filtro standalone em `:884-909`.
- Casos: os quatro desfechos do login com a origem certa atrás de proxy confiável; ação autenticada com `sessao`
  igual à do login; leitura (`GET /api/access`), render (`POST /api/summaries`) e não autenticado fora da trilha;
  query nunca registrada; detalhe da decisão; formato da linha de `log.audit`.
- Comando: `npx vitest run server/http/remote.test.ts server/permissions/http.test.ts`, depois `npm test`.

## Critérios de conclusão

- [ ] `npm run typecheck`, `npm test` e `npm run i18n:check -- --strict` saem com 0; 5 testes novos passando
- [ ] `rg -n "log\.audit|audit\(" server --glob '!*.test.ts'` só mostra `server/log.ts` e `server/http/remote.ts`
- [ ] `rg -n "auditNote\(" server --glob '!*.test.ts'` → a definição em `remote.ts` e a chamada em `permissions/http.ts`
- [ ] `rg -n "writeFileSync|appendFileSync|createWriteStream" server/log.ts` → nada (sem arquivo de log)
- [ ] `git status` só mostra os arquivos de "Escopo"
- [ ] linha em "Não lançado › Adicionado" no `CHANGELOG.md`

## Condições de PARADA

- O plano 161 não está em `producao` ou o ramo autenticado de `createRemoteGate` não tem a linha `throttle.remember(...)`.
- Alguma rota de ação autenticada pela porta remota não passar por `createRemoteGate` (por exemplo, um WebSocket ou
  um `upgrade` que pule o filtro): relate em vez de pôr chamada na rota.
- Precisar registrar qualquer coisa do corpo da requisição além do `behavior` da permissão.
- `res.once('close')` não disparar nos testes para respostas de stream/download (verifique antes de trocar para `finish`).

## Notas de manutenção

- Retenção: a linha tem endereço IP (dado pessoal); ela vive o quanto o journal ou o Docker guardam o log do
  serviço. Se um contrato pedir retenção definida, configure no host (journald/Docker), não no Habblaud.
- Rota nova que muda estado e chega pela porta remota entra sozinha na trilha (o filtro olha o método). Rota nova de
  download por `GET` precisa entrar em `audited()`.
- O plano 163 (trocar senha, sair de todos os aparelhos) acrescenta as linhas `senha` e `sair-de-todos` usando este
  `audit`.
- Servidores hospedados: o operador lê com `journalctl` do serviço do tenant [INFERÊNCIA: o quadlet do
  `omp-tenant` deixa o Podman no driver de log padrão (journald); confirme no host antes de documentar o comando no
  `omp-tenant`]. Nada muda no `omp-tenant` para este plano funcionar.
