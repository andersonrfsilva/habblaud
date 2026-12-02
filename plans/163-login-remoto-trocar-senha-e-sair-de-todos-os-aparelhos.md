# Plano 163: login remoto: trocar a senha e "Sair de todos os aparelhos" pela página

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. O revisor cuida de
> `plans/README.md`.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat c8fd8c83..HEAD -- server/http/remote.ts server/http/remote.test.ts server/remote/password.ts server/remote/remote.test.ts scripts/remote-setup.ts server/index.ts server/log.ts client/src/net/access.ts client/src/net/access.test.ts client/src/ui/settings.ts shared/locales docs/zaplaud-paridade.md README.md README.pt-BR.md README.es.md README.fr.md CHANGELOG.md`
> **Mudança esperada**: a dos planos 161 e 162 (já mesclados).
> - **161**: em `server/http/remote.ts`, `LoginThrottle.remember`, a isenção do teto global, `MAX_KNOWN`/`KNOWN_SAVE_MS`,
>   o terceiro parâmetro `knownFile` com `loadKnown`/`saveKnown` (arquivo `remote-known.json`) e
>   `throttle.remember(...)` no ramo autenticado. Em `server/index.ts`:
>   `throttle: new LoginThrottle(Date.now, undefined, join(config.dataDir, 'remote-known.json'))` no `createRemoteGate`.
>   Em `shared/locales/{en,es,fr}.ts`: as duas mensagens de `log.warn` da lista de endereços conhecidos. Em
>   `server/http/remote.test.ts`: 7 testes.
> - **162**: `AuditEntry`/`auditNote`/`audited`/`sessionTag`, a dependência `audit` de `createRemoteGate` e as chamadas
>   `audit(...)` no login, no logout e no ramo autenticado; `server/log.ts` com `log.audit`; uma linha em
>   `server/permissions/http.ts`; 5 testes em `server/http/remote.test.ts`.
> - **Os dois**: os quatro READMEs (frase do teto global e o bullet "Registro") e o `CHANGELOG.md`.
>
> Qualquer outra diferença: compare com "Estado atual"; se não bater, é PARADA. Se 161 ou 162 não estiverem em
> `producao`, é PARADA.

## Status

- **Prioridade**: P1 · **Esforço**: M · **Risco**: MED (mexe na chave das sessões e em qual senha vale)
- **Depende de**: 161, 162 (mesclados) · **Categoria**: security
- **Planejado em**: commit `c8fd8c83`, 2026-11-26 (auditoria de lançamento comercial Habblaud/Zaplaud)

## Por que importa

Hoje o cliente de um servidor hospedado não consegue trocar a própria senha (só o operador, pelo `omp-tenant senha`)
nem derrubar um cookie roubado: "Sair" encerra só o cookie de quem clicou, e qualquer outra cópia vale até 30 dias.
Depois deste plano, **Configurações › Acesso pelo celular** da página tem "Trocar a senha" (pede a atual, passa pelo
mesmo freio do login) e "Sair de todos os aparelhos". As duas matam **todos** os cookies existentes, inclusive
depois de reiniciar o servidor. A senha trocada vale até o operador redefinir a senha; a redefinição do operador
continua funcionando sem nenhuma mudança no `omp-tenant`.

## Estado atual

- `server/http/remote.ts` (números de `c8fd8c83`; os planos 161/162 acrescentaram linhas, procure pelos símbolos):
  - Configuração só do ambiente, `parseRemoteConfig`, `:82-89`:
    ```ts
    const user = env.HABBLAUD_REMOTE_USER?.trim() ?? '';
    const hashText = env.HABBLAUD_REMOTE_PASSWORD_HASH?.trim() ?? '';
    ...
    const passwordHash = parsePasswordHash(hashText);
    ```
    e devolve `{ user, passwordHash, passwordHashText: hashText, ... }` (`:99-111`). `RemoteConfig` (`:45-59`) não
    tem campos `readonly`.
  - Segredo das sessões, `loadSecret(file)` (`:124-139`): lê `<dataDir>/remote-secret` (64 hex) ou cria; sem disco
    gravável devolve um segredo só da memória.
  - Sessões, `RemoteSessions` (`:147-261`): a chave é derivada no construtor, `:162`:
    ```ts
    this.key = createHmac('sha256', secret).update(`${cfg.user}\0${cfg.passwordHashText}`, 'utf8').digest();
    ```
    (`private readonly key: Buffer` em `:148`). Token `v1.<exp>.<hmac>` (`issue()`, `:170-174`), 30 dias
    (`SESSION_MS`, `:63`). `revoked` (`:150`) guarda assinaturas encerradas por "Sair" e é gravado em
    `remote-revoked.json` (`saveRevoked`, `:250-260`: `tmp` + `renameSync`, modo 0600 — **o padrão de gravação a
    copiar**). `watchers` (`:151`) avisa as conexões abertas (`server/http/app.ts:316-321` fecha o stream quando o
    token acaba). `notBefore` (`:153`) só é posto em `:245` quando a lista de encerrados está ilegível e **vive só
    na memória**.
  - O comentário do topo, `:20-21`, já diz: "chave = segredo aleatório em <dataDir>/remote-secret misturado com
    usuário e hash da senha: trocar a senha derruba todas as sessões."
  - Filtro `createRemoteGate` (`:600-717`): `token`/`authed` em `:608-609`; login em `:611-658` (freio:
    `throttle.retryAfter(source)`, `readBody`, `throttle.begin(source)`, `verify(...)`, `throttle.end(source, ok)`);
    logout em `:660-668`; 401 de API sem login em `:709-710` com o texto
    `tr('faça login: abra o Habblaud por esta porta no navegador e entre com usuário e senha')`.
    `RemoteGateDeps` em `:582-594`: `config: Pick<RemoteConfig, 'user' | 'passwordHash'>`, `sessions`, `secure`,
    `caFile?`, `throttle?`, `trustProxy?`, `verify?` e, do plano 162, `audit?`.
- `server/index.ts:459-461`: `new RemoteSessions(loadSecret(join(config.dataDir, 'remote-secret')), config.remote, Date.now, join(config.dataDir, 'remote-revoked.json'))`;
  `:585-591`: `createRemoteGate({ config: remote, sessions: remoteSessions, secure: !!remote.tls, trustProxy: remote.trustProxy, caFile: remote.tls?.caFile })`.
  O plano 161 acrescentou `throttle: new LoginThrottle(Date.now, undefined, join(config.dataDir, 'remote-known.json'))`
  a esse objeto. Mantenha essa linha.
  `config.dataDir` = `HABBLAUD_DATA_DIR` ou `/data` (Docker) ou `~/.habblaud` (`server/config.ts:327`).
- `server/remote/password.ts`: `hashPassword(password, logN = 15)`, `parsePasswordHash`, `verifyPassword`.
- `scripts/remote-setup.ts`: política de senha, `:25` `export const MIN_PASSWORD = 10;` e `:88-94`:
  ```ts
  export function passwordProblem(password: string, user: string): string | undefined {
    if (password.length < MIN_PASSWORD) return tr('use pelo menos {0} caracteres', [MIN_PASSWORD]);
    if (password.trim() !== password) return tr('sem espaços no começo ou no fim');
    if (password.toLowerCase() === user.toLowerCase()) return tr('a senha não pode ser o usuário');
    return undefined;
  }
  ```
  Grava sempre um hash **novo** (sal aleatório) em `HABBLAUD_REMOTE_PASSWORD_HASH` do `.env` (`remoteEnv`, `:97-114`).
  `server/remote/remote.test.ts:10` importa `passwordProblem` de `../../scripts/remote-setup` (testes em `:78-81`).
- Servidores hospedados (outro repositório, só leitura): `omp-tenant senha <nome>` chama `set_password`
  (`/home/anderson/Desenvolvimento/agentes/omp-tenant/bin/omp-tenant:678-683`), que grava
  `/habblaud/<nome>/remote.env` com `HABBLAUD_REMOTE_USER` e um `HABBLAUD_REMOTE_PASSWORD_HASH` novo (sal de
  `secrets.token_bytes(16)`, `:108-113`) e reinicia o serviço (`password()`, `:1586-1593`). O quadlet carrega com
  `EnvironmentFile={t}/remote.env` e define `HABBLAUD_DATA_DIR={t}/habblaud-dados` (`:348-349`), pasta gravável do
  tenant onde já ficam `remote-secret` e `remote-revoked.json`.
- Página: `client/src/net/access.ts:66-82` `remoteLogout(fetchImpl, go)` (POST JSON `{}` em `/api/remote/logout`, depois
  `go('/login')`); teste em `client/src/net/access.test.ts:45-57`. `client/src/ui/settings.ts:219-235` monta o grupo
  "Acesso pelo celular" (`this.remoteGroup`, visível só com `access().remote`, `:366`) com o botão "Sair";
  `logout()` em `:329-339`. Campos de senha com estilo pronto: classes `ui-world__field`, `ui-world__label`,
  `ui-world__input` (`client/src/ui/styles.css:10254-10278`), usadas em `client/src/ui/world/settings-world.ts:110-137`.
  Confirmação com `confirm(tr(...))` como em `client/src/ui/cast-screen.ts:179`.
- Zaplaud (nenhuma mudança aqui; confirmado no código que cookie morto já leva ao "Entrar de novo"):
  - Kotlin: `HabblaudApi.receive()` → 401 chama `unauthorized()`, que limpa o cookie
    (`android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/HabblaudApi.kt:68-74`); as telas chamam
    `onUnauthorized` no `ApiException` 401, que põe a origem em `needsLogin` (`ZaplaudApp.kt:211`), e
    `ReadingScreen.kt:519` mostra o botão `Res.string.relogin` ("Entrar de novo", `composeResources/values/strings.xml:43`).
  - Rust: 401 limpa o pote de cookies e devolve `Error::Unauthorized`
    (`zaplaud-rs/crates/zaplaud-core/src/api.rs:310-323`); `zaplaud-ui/src/app.rs:600-603` e `:855` põem
    `needs_login = true`; o stream trata 401 como fim (`zaplaud-core/src/api/reconnect.rs:19`).
  - Fechar o stream (o que a troca de chave faz) leva o cliente a reconectar, receber 401 e cair nesse fluxo.

Regras do repositório (de `AGENTS.md`): texto visível passa por `tr('texto em PT')` com tradução em
`shared/locales/` (`npm run i18n:check -- --strict`); mudança visível ganha linha em "Não lançado" no
`CHANGELOG.md`; mudança de comportamento num cliente Zaplaud (Kotlin `android/`, Rust `zaplaud-rs/`) entra no outro
na mesma entrega ou vira pendência em `docs/zaplaud-paridade.md` (aqui: pendência registrada no passo 7); textos do
Zaplaud ficam no `strings.xml` do Kotlin e o Rust gera os dele a partir dele (aqui nenhum texto do Zaplaud muda);
verificação só com compilação e testes de host (nada de emulador, simulador, Xvfb ou aparelho sem autorização do
dono); o servidor nunca registra conteúdo de conversa (nem senha).

## Decisões

1. **Matar todos os cookies = trocar a chave das sessões, não `notBefore`.** `notBefore` vive só na memória: depois
   de reiniciar, um cookie roubado voltaria a valer. A chave já depende do segredo e do hash da senha (`:162`), e os
   dois ficam em disco; trocar um deles mata todo token emitido antes, para sempre. `RemoteSessions.rekey(...)` troca
   a chave, esvazia `revoked` (assinaturas antigas não valem mais nada) e avisa todos os `watchers` (fecha os streams
   abertos). `notBefore` fica como está.
   - **Trocar a senha**: a chave passa a usar o hash novo; quem trocou recebe um cookie novo na resposta e continua
     dentro; os outros aparelhos (e o Zaplaud) caem no login.
   - **Sair de todos os aparelhos**: grava um `remote-secret` novo (`rotateSecret`) e troca a chave; todos saem,
     inclusive quem clicou (resposta apaga o cookie; a página vai para `/login`).
2. **Regra de precedência da senha (a única):** ao subir, vale a senha trocada pela página **se, e só se**,
   `<dataDir>/remote-password.json` existe, é JSON `{ "base": string, "hash": string }`, `hash` passa em
   `parsePasswordHash`, e `base` é igual a `sha256hex(HABBLAUD_REMOTE_PASSWORD_HASH)` do ambiente atual (texto já
   com `trim`, como `parseRemoteConfig` lê). Em qualquer outro caso vale o hash do ambiente. Arquivo com `base`
   diferente é **apagado** ao subir (e o servidor registra uma linha de aviso); arquivo ilegível fica, com aviso, e
   vale o ambiente.
   - Por que funciona com o operador sem mudar nada: `npm run remote:setup` e `omp-tenant senha` sempre gravam um
     hash com sal novo, portanto um `HABBLAUD_REMOTE_PASSWORD_HASH` diferente; ao reiniciar, o `base` não bate, o
     arquivo some e vale a senha do operador. Reiniciar sem mudar o ambiente mantém a senha do cliente.
   - O usuário (`HABBLAUD_REMOTE_USER`) nunca muda por aqui.
3. **Rotas** (só para sessão válida; sem sessão: 401 com o mesmo texto de `:710`; método diferente de POST: 405):
   - `POST /api/remote/password`, corpo `{ "current": string, "password": string }`. Ordem: freio da origem
     (`retryAfter` → 429 com `Retry-After`), lê o corpo, `passwordProblem(password, user)` → 400 `{error}` sem gastar
     o freio, `throttle.begin` (→ 429), `verify(current)` errado → **403** `{error: 'Senha atual incorreta.'}` (não
     401: 401 significa "sessão perdida" para os clientes), certo → `hashPassword`, grava o arquivo (falha → 500,
     nada muda), troca `deps.config.passwordHash`, `rekey`, emite cookie novo → 200 `{ok: true}` + `Set-Cookie`.
     `throttle.end(source, ok)` com `ok = true` quando a senha atual estava certa.
   - `POST /api/remote/logout-all`, corpo `{}`: `rotateSecret` (falha → 500, nada muda), `rekey`, 200 `{ok: true}` +
     cookie apagado (`cookieHeader('', 0, secure)`).
   - Ambas geram linha de auditoria (plano 162): `acao: 'senha'` com `resultado` `ok | recusado | bloqueado | invalido | erro`,
     e `acao: 'sair-de-todos'` com `ok | erro`, sempre com `origem` e `sessao`.
4. **Política de senha**: a mesma do `remote-setup` (mínimo de 10, sem espaço nas pontas, diferente do usuário).
   `MIN_PASSWORD` e `passwordProblem` mudam de `scripts/remote-setup.ts` para `server/remote/password.ts` (o servidor
   não importa de `scripts/`); o script e o teste passam a importar de lá.
5. **Zaplaud não ganha tela nova.** Pendência registrada em `docs/zaplaud-paridade.md`.
6. **As origens conhecidas do plano 161 ficam.** Nem a troca de senha nem "Sair de todos os aparelhos" mexem em
   `LoginThrottle` (`known` nem `remote-known.json`). Motivo, do código: a isenção do 161 só tira a origem do **teto
   global** em `retryAfter`; não é sessão nem credencial. O login por uma origem conhecida continua passando por
   `verify` (senha) e pelo freio da própria origem (`begin`/`end`, 5 falhas livres e depois espera crescente). Uma
   origem que usou um cookie roubado, portanto, não entra sem a senha nova. Apagar a lista teria o efeito contrário ao
   desejado: o dono, que acabou de trocar a senha por suspeita de roubo, voltaria ao teto global justamente durante um
   ataque.

## Comandos

| Para quê | Comando | Esperado |
|---|---|---|
| Tipos | `npm run typecheck` | sai com 0 |
| Testes focados | `npx vitest run server/http/remote.test.ts server/remote/remote.test.ts client/src/net/access.test.ts` | todos passam |
| Suíte | `npm test` | sai com 0; base em `c8fd8c83`: 206 arquivos, 2972 passaram, 7 pulados (+12 de 161/162, +9 deste) |
| Traduções | `npm run i18n:check -- --strict` | sai com 0 |

Nenhum comando do Android ou do Rust é necessário: nada em `android/` nem em `zaplaud-rs/` muda.

## Escopo

**Dentro:** `server/http/remote.ts`, `server/http/remote.test.ts`, `server/remote/password.ts`,
`server/remote/remote.test.ts` (só o import), `scripts/remote-setup.ts` (só a mudança de lugar),
`server/index.ts`, `client/src/net/access.ts`, `client/src/net/access.test.ts`, `client/src/ui/settings.ts`,
`shared/locales/en.ts`, `shared/locales/es.ts`, `shared/locales/fr.ts`, `docs/zaplaud-paridade.md`, `README.md`,
`README.pt-BR.md`, `README.es.md`, `README.fr.md`, `CHANGELOG.md`.

**Fora:** `android/`, `zaplaud-rs/` (sem UI nova); a tela de login (`loginPage`); `notBefore` e `remote-revoked.json`
(formato não muda); `server/test/android-fixture.ts` (as dependências novas do filtro são opcionais); o
repositório `omp-tenant` (ver nota no fim); troca de usuário; recuperação de senha esquecida.

## Fluxo git

- No clone `/home/anderson/Desenvolvimento/agentes/habblaud`:
  `git worktree add /tmp/habblaud-163 -b advisor/163-trocar-senha-sair-de-todos producao` (com 161 e 162 em
  `producao`) e trabalhe só lá. Nunca em `~/apps/habblaud` (produção). Rode `npm ci` na worktree.
- Commits por passo ou no fim, conventional commits em português, por exemplo:
  `feat(server): trocar a senha e sair de todos os aparelhos pela página`.
- Sem push, sem merge, sem deploy.

## Passos

### Passo 1: política de senha no servidor

Mova `MIN_PASSWORD` e `passwordProblem` (com o comentário `/** Por que a senha não serve (undefined = serve). */`)
de `scripts/remote-setup.ts:25,88-94` para o fim de `server/remote/password.ts` (importe `tr` de
`../../shared/i18n`). Em `scripts/remote-setup.ts`, importe os dois de `../server/remote/password` (já importa
`hashPassword` de lá, `:18`). Em `server/remote/remote.test.ts:10`, importe `passwordProblem` de `./password`.
Sem reexportar do script.

**Verificação**: `rg -n "passwordProblem|MIN_PASSWORD" scripts server --glob '!*.test.ts'` → definição só em
`server/remote/password.ts`, uso em `scripts/remote-setup.ts`; `npx vitest run server/remote/remote.test.ts` →
passa; `npm run typecheck` → 0; `npm run i18n:check -- --strict` → 0 (as chaves não mudam).

### Passo 2: testes do servidor (falham hoje)

Em `server/http/remote.test.ts`. Use **cópias** da configuração (`const config = { ...CFG }`): as rotas mudam
`config.passwordHash` e o `CFG` é compartilhado pelos outros testes. Use `tempDir()` (`../test/fixtures`) para o
`dataDir`.

1. `describe('RemoteSessions')`: `'rekey derruba todos os tokens e avisa as conexões abertas'`: emita dois tokens,
   `watch` um deles com `vi.fn()`, `sessions.rekey({ passwordHashText: 'outro' })` → os dois `verify` dão `false`,
   o `end` foi chamado uma vez, um token novo (`issue()`) vale; o mesmo com `rekey({ secret: Buffer.alloc(32, 9) })`.
   Modelo: os testes de `:81-183`.
2. `describe('senha trocada pela página')`:
   - `'regra de precedência'`: com `file = join(tmp.dir, 'remote-password.json')`:
     sem arquivo → `applyPasswordOverride(cfg, file)` devolve o hash do ambiente e não muda `cfg`;
     `writePasswordOverride(file, HASH_TEXT, NOVO)` (com `NOVO = await hashPassword('senha nova boa', 10)`) →
     `applyPasswordOverride` põe `NOVO` em `cfg.passwordHashText` e o `cfg.passwordHash` correspondente, e devolve
     `HASH_TEXT`; com `HAS_POSIX_MODES`, modo do arquivo 0600;
     ambiente redefinido (`OPERADOR = await hashPassword('senha do operador', 10)`, `cfg` novo com ele) →
     `applyPasswordOverride` não muda `cfg` e `existsSync(file)` = `false`;
     arquivo com lixo (`writeFileSync(file, '{')`) → não muda `cfg` e o arquivo continua lá.
   - `'troca pela rota: atual certa, freio, cookie novo, os outros caem, vale depois de reiniciar e perde para o operador'`:
     filtro standalone como em `:884-901`, com
     `createRemoteGate({ config, sessions, secure: false, throttle: new LoginThrottle(() => 0), passwordOverride: { file, envHashText: HASH_TEXT }, secretFile })`
     e um servidor que responde 204 quando o filtro devolve `false`. Passos e expectativas:
     dois logins (`CREDS`) → cookies A e B;
     `POST /api/remote/password` sem cookie → 401; `GET` com A → 405;
     com A e `{ current: PASSWORD, password: 'curta' }` → 400 com `error` casando `/10/`;
     com A e `{ current: 'errada', password: 'senha nova boa' }` → 403;
     com A e `{ current: PASSWORD, password: 'senha nova boa' }` → 200 e `Set-Cookie` com `habblaud_remote=` (cookie C);
     `GET /api/x` com A → 401, com B → 401, com C → 204;
     login com `CREDS` → 401; com `{ user: 'ana', password: 'senha nova boa' }` → 200;
     "reinício": `const boot = parseRemoteConfig(env, false, TLS_FILES).config!` (com `env` tendo `HASH_TEXT`),
     `applyPasswordOverride(boot, file)`, `new RemoteSessions(SECRET, boot).verify(<valor de C>)` → `true`,
     `await verifyPassword('senha nova boa', boot.passwordHash)` → `true`;
     "operador": `cfg` de `parseRemoteConfig` com `OPERADOR`, `applyPasswordOverride` → `verifyPassword('senha do operador', cfg.passwordHash)` → `true`,
     `verifyPassword('senha nova boa', cfg.passwordHash)` → `false`.
   - `'troca de senha passa pelo freio da origem'`: 5 × `current` errada → 403; a 6ª → 429 com `Retry-After` ≥ 1.
3. `describe('sair de todos os aparelhos')`:
   `'derruba todos, inclusive quem pediu, e sobrevive ao reinício'`: `secretFile` em `tempDir`,
   `sessions = new RemoteSessions(loadSecret(secretFile), config)`; cookies A e B; `POST /api/remote/logout-all`
   sem cookie → 401; com A → 200 com `Set-Cookie` casando `/Max-Age=0/`; A e B → 401; conteúdo de `secretFile`
   mudou; `new RemoteSessions(loadSecret(secretFile), config).verify(A)` → `false`; login novo → 200 e vale.
4. `'auditoria da troca e do sair de todos'`: com `audit` coletando (plano 162), as linhas `acao: 'senha'`
   (`recusado`, `ok`) e `acao: 'sair-de-todos'` (`ok`) aparecem com `origem` e `sessao`, e
   `JSON.stringify(lines)` não contém nenhuma das senhas.
5. `'sair de todos e trocar a senha não esquecem as origens conhecidas, mas a senha continua exigida'` (decisão 6).
   Use o arnês `start([], { trustProxy: ['127.0.0.1'], throttle })` com `throttle = new LoginThrottle(() => 0)`, mais as
   dependências `passwordOverride`/`secretFile` deste plano repassadas pelo arnês, como `audit` no 162. Passos: login com
   `CREDS` por `X-Forwarded-For: 198.51.100.7` (cookie A); `POST /api/remote/logout-all` com A → 200; encha o teto
   (`for (let i = 0; i < 60; i++) { throttle.begin(\`o${i}\`); throttle.end(\`o${i}\`, false); }`). Por `198.51.100.7`:
   login com senha errada → 401 (não 429: passa o teto, mas a senha é conferida); login com `CREDS` → 200. Por
   `203.0.113.5` (origem desconhecida): login com `CREDS` → 429.

**Verificação**: `npx vitest run server/http/remote.test.ts` → os novos falham (funções/rotas ausentes), os antigos
passam.

### Passo 3: sessões, segredo e arquivo da senha

Em `server/http/remote.ts`:

- `RemoteSessions`: troque `private readonly key` por `private key`, guarde `secret`, `user` e `passwordHashText`
  em campos privados, mova a derivação de `:162` para `private deriveKey(): Buffer` e acrescente:
  ```ts
  /** Senha nova ou "Sair de todos os aparelhos": chave nova; todo token emitido antes deixa de valer e as conexões abertas fecham. */
  rekey(change: { secret?: Buffer; passwordHashText?: string }): void {
    if (change.secret) this.secret = change.secret;
    if (change.passwordHashText !== undefined) this.passwordHashText = change.passwordHashText;
    this.key = this.deriveKey();
    this.revoked.clear();
    this.saveRevoked();
    for (const listeners of [...this.watchers.values()]) for (const end of [...listeners]) end();
  }
  ```
- Perto de `loadSecret`:
  ```ts
  /** Segredo novo em `file` ("Sair de todos os aparelhos"); só vale depois de gravado: erro de disco sobe para quem chamou. */
  export function rotateSecret(file: string): Buffer
  ```
  (32 bytes aleatórios em hex, `mkdirSync` recursivo, `tmp` + `renameSync`, modo 0600, como `saveRevoked`.)
- A regra de precedência (decisão 2), com comentário de cabeçalho que a enuncia:
  ```ts
  /** sha256 do hash do ambiente: a senha trocada pela página só vale enquanto o ambiente for este. */
  const overrideBase = (envHashText: string) => createHash('sha256').update(envHashText, 'utf8').digest('hex');
  export function writePasswordOverride(file: string, envHashText: string, hashText: string): void // tmp + rename, 0600, lança no erro
  export function readPasswordOverride(file: string, envHashText: string): string | undefined
  /** Aplica a senha trocada pela página e devolve o hash do ambiente (a referência para uma troca nova). */
  export function applyPasswordOverride(cfg: Pick<RemoteConfig, 'passwordHash' | 'passwordHashText'>, file: string): string
  ```
  `readPasswordOverride`: ENOENT → `undefined` sem log; JSON ilegível ou `hash` inválido → `log.warn(tr('Acesso remoto: a senha trocada pela página está ilegível ({0}); vale a do ambiente.', [motivo]))` e `undefined`;
  `base` diferente → `rmSync(file, { force: true })` (num `try`) e
  `log.warn(tr('Acesso remoto: a senha foi redefinida pelo operador; a senha trocada pela página foi descartada.'))` e `undefined`;
  senão devolve `hash`. Nunca registre o conteúdo do arquivo.
- Atualize o comentário do topo (`:8-21`) com a regra em duas linhas e as duas rotas.

**Verificação**: `npx vitest run server/http/remote.test.ts` → passam o teste do `rekey` e o "regra de
precedência"; `npm run typecheck` → 0.

### Passo 4: as duas rotas no filtro

Em `createRemoteGate`:

- `RemoteGateDeps` ganha:
  ```ts
  /** Senha trocada pela página: arquivo e o hash do ambiente a que ela se refere (ausente = POST /api/remote/password responde 404). */
  passwordOverride?: { file: string; envHashText: string };
  /** Arquivo do segredo das sessões (ausente = POST /api/remote/logout-all responde 404). */
  secretFile?: string;
  ```
- Tire o `tooMany` de dentro do bloco do login para a closure do filtro, recebendo `(res, source, acao)` e chamando a
  auditoria com essa `acao` (o login passa `'login'`), para as duas rotas usarem o mesmo.
- Depois do bloco do logout, um bloco para `path === '/api/remote/password' || path === '/api/remote/logout-all'`
  seguindo a decisão 3 à risca: `req.resume()` em toda resposta que não lê o corpo; 405 com `Allow: POST`; 401 sem
  `authed`; 404 sem a dependência (`tr('rota desconhecida')`, texto que já existe); troca de senha no mesmo molde
  do login (`retryAfter` antes do corpo, `begun`/`ok`, `.catch` → 400 `tr('requisição inválida')`, `.finally` →
  `throttle.end`); `hashPassword(next)` (padrão `logN` 15) dentro do intervalo `begin`/`end`; o 500 com
  `tr('Não deu para gravar a senha nova; nada mudou.')` e `log.warn` com `errMsg(err)` (de `../log`); só depois de
  gravar: `deps.config.passwordHash = parsePasswordHash(hashText)!`, `deps.sessions.rekey({ passwordHashText: hashText })`,
  `deps.sessions.issue()` e o `Set-Cookie`. Sair de todos: `rotateSecret(deps.secretFile)` num `try` (500 com
  `tr('Não deu para encerrar as sessões: o servidor não conseguiu gravar.')`), depois `rekey({ secret })`.
  O `secure` do cookie é `deps.secure || viaHttps(req, trusted)`, como no login.
- Auditoria (decisão 3), sem senha no registro.
- **Emenda do revisor (2026-11-26): a senha pode mudar enquanto o scrypt roda.** O `await verify(...)` do login e o
  da troca conferem contra o hash de quando começaram. Hoje, um login iniciado com a senha antiga que termina depois
  de uma troca recebe cookie válido com a chave nova, e duas trocas simultâneas conferem as duas contra a senha
  antiga e a segunda sobrescreve a primeira. Correção, só em `server/http/remote.ts`:
  - `RemoteSessions` ganha um contador `credentialRev` (getter público, começa em 0) que `rekey` incrementa
    **somente** quando recebe `passwordHashText` (o "Sair de todos" não muda a senha e não incrementa).
  - Login: guarde `const rev = deps.sessions.credentialRev` antes do `await verify(...)`; depois do `await`, se
    `rev !== deps.sessions.credentialRev`, trate como senha recusada (mesma linha de auditoria `recusado`, mesmo 401,
    `ok` continua `false`), sem emitir cookie.
  - Troca de senha: guarde o `rev` antes do `await verify(...)` e confira de novo **depois do `await hashPassword(next)`**
    e antes de `writePasswordOverride`; se mudou, responda 409 com `tr('A senha mudou durante o pedido; entre de novo.')`,
    auditoria `senha` / `recusado`, sem gravar nem emitir cookie.
  - Testes determinísticos em `server/http/remote.test.ts`, usando a dependência `verify` injetável para segurar a
    conferência com uma promessa controlada (sem `sleep`): (a) login preso no `verify`, a senha é trocada por outra
    requisição, o `verify` é liberado com `true` → o login responde 401 e não devolve `Set-Cookie`; (b) duas trocas
    presas no `verify`, liberadas uma depois da outra → a primeira responde 200, a segunda 409, e o arquivo
    `remote-password.json` guarda o hash da primeira.
  - A mensagem nova entra nos três `shared/locales`.

**Verificação**: `npx vitest run server/http/remote.test.ts` → todos passam; `npm run typecheck` → 0.

### Passo 5: ligar no servidor

Em `server/index.ts`, antes de `const remoteSessions` (`:459`):
```ts
const remotePasswordFile = join(config.dataDir, 'remote-password.json');
const remoteEnvHashText = config.remote ? applyPasswordOverride(config.remote, remotePasswordFile) : '';
```
(o `new RemoteSessions(..., config.remote, ...)` seguinte passa a usar o hash que vale). No `createRemoteGate` de
`:585-591`, acrescente `passwordOverride: { file: remotePasswordFile, envHashText: remoteEnvHashText }` e
`secretFile: join(config.dataDir, 'remote-secret')`. Importe `applyPasswordOverride` de `./http/remote`.

**Verificação**: `npm run typecheck` → 0; `rg -n "applyPasswordOverride|remote-password.json|secretFile" server/index.ts` → as três.

### Passo 6: página

- `client/src/net/access.ts`, junto de `remoteLogout`, no mesmo estilo (fetch injetável, `credentials: 'same-origin'`, `cache: 'no-store'`, JSON):
  ```ts
  /** Troca a senha do login remoto (exige a atual). null = trocou (o cookie novo já veio na resposta); senão, o texto do erro. */
  export async function remoteChangePassword(current: string, password: string, fetchImpl: typeof fetch = fetch): Promise<string | null>
  /** "Sair de todos os aparelhos": encerra todas as sessões, inclusive esta, e volta à tela de entrada. false = sem resposta ou recusado. */
  export async function remoteLogoutAll(fetchImpl: typeof fetch = fetch, go: (url: string) => void = (u) => location.assign(u)): Promise<boolean>
  ```
  `remoteChangePassword`: `res.ok` → `null`; senão o `error` do corpo JSON ou `tr('Não deu para trocar a senha.')`;
  rede → `tr('Sem conexão com o Habblaud.')` (texto que já existe).
- `client/src/net/access.test.ts`, no padrão do teste "Sair" (`:45-57`): (a) troca: POST JSON
  `{ current, password }` em `/api/remote/password`, 200 → `null`; 403 com `{"error":"Senha atual incorreta."}` →
  esse texto; rede caída → o texto de sem conexão. (b) sair de todos: POST em `/api/remote/logout-all`, 200 → `go('/login')`
  e `true`; 500 → `false` sem `go`.
- `client/src/ui/settings.ts`, dentro de `this.remoteGroup` (`:220-235`), depois da linha "Sair deste aparelho", duas
  linhas no mesmo formato (`ui-set` › `ui-set__text` com `ui-set__label` + `ui-set__hint`):
  - "Trocar a senha" (dica: "Pede a senha atual. Os outros aparelhos, inclusive o Zaplaud, precisam entrar de novo.")
    com um `<form>` contendo dois campos (`ui-world__field` / `ui-world__label` com `for` / `ui-world__input`,
    `type="password"`, `autocomplete` `current-password` e `new-password`, `maxlength` 256, ids únicos), um botão
    `ui-btn` `type="submit"` "Trocar senha" e um `span.ui-set__hint` com `role="status"`. No `submit`:
    `preventDefault`, desabilita o botão, chama `remoteChangePassword`; `null` → limpa os campos e mostra "Senha
    trocada. Os outros aparelhos precisam entrar de novo."; texto → mostra o texto e põe o foco no campo da senha
    atual; reabilita o botão.
  - "Sair de todos os aparelhos" (dica: "Encerra o login em todos os aparelhos, inclusive este e o Zaplaud. Para
    voltar, entre com usuário e senha.") com botão `ui-btn` "Sair de todos": `confirm(tr('Sair de todos os aparelhos? Todos, inclusive este, vão precisar entrar de novo.'))`;
    depois o mesmo caminho de `logout()` (`:329-339`: limpa `favorites`/`pins`, `location.assign`) usando
    `remoteLogoutAll`; falha → `this.ctx.announce(tr('Não foi possível sair: sem resposta do servidor.'))` (texto existente).
  - Todo texto novo por `tr('...')`.

**Verificação**: `npx vitest run client/src/net/access.test.ts` → passa com os novos; `npm run typecheck` → 0.

### Passo 7: traduções e documentos

- `npm run i18n:check -- --strict` lista as chaves novas sem tradução; acrescente cada uma em `shared/locales/en.ts`,
  `es.ts` e `fr.ts` (chave = texto PT exato; mantenha `{0}`).
- `docs/zaplaud-paridade.md`, tabela de `## Recursos` (`:19-20`), uma linha nova:
  `| Trocar a senha e sair de todos os aparelhos | não | não | Só na página (Configurações › Acesso pelo celular). Pendente: trocar a senha pelo Zaplaud. Sessão derrubada já cai em «Entrar de novo» nos dois (401 limpa o cookie). |`
- Quatro READMEs, bullet da sessão (`README.pt-BR.md:622-623` e equivalentes): troque "trocar a senha (rodar o setup
  de novo) derruba todas" por "trocar a senha (pela página, em Configurações › Acesso pelo celular, ou rodando o
  setup de novo) derruba todas, **Sair de todos os aparelhos** também" e acrescente: "A senha trocada pela página
  fica em `remote-password.json` na pasta de dados e vale até o setup gravar outra." Mesmo sentido nas outras línguas.
- `CHANGELOG.md`, `## [Não lançado]` › `### Adicionado`:
  `- **Acesso pelo celular:** em Configurações › Acesso pelo celular dá para trocar a senha (pede a atual) e sair de todos os aparelhos; as duas derrubam todas as sessões abertas, inclusive no Zaplaud, que pede para entrar de novo. A senha trocada vale até o operador redefini-la.`

**Verificação**: `npm run i18n:check -- --strict` → 0; `npm run typecheck` → 0; `npm test` → 0.

## Plano de testes

- `server/http/remote.test.ts` (7 novos, passo 2): `rekey`; regra de precedência (sem arquivo, valendo, operador
  redefiniu → arquivo apagado, arquivo ilegível); rota de troca ponta a ponta com reinício e redefinição do operador;
  freio da troca; sair de todos com reinício; auditoria; origens conhecidas do 161 mantidas depois de sair de todos
  (a troca de senha não toca no `LoginThrottle`, mesmo caminho). Modelos: testes de `RemoteSessions` (`:81-183`),
  filtro standalone (`:884-909`), freio na porta (`:911-947`).
- `client/src/net/access.test.ts` (2 novos), modelo `:45-57`.
- `server/remote/remote.test.ts`: os testes de `passwordProblem` (`:78-81`) seguem iguais, só o import muda.
- Comando: `npx vitest run server/http/remote.test.ts server/remote/remote.test.ts client/src/net/access.test.ts`,
  depois `npm test`.

## Critérios de conclusão

- [ ] `npm run typecheck`, `npm test` e `npm run i18n:check -- --strict` saem com 0; 9 testes novos passando
- [ ] O teste "regra de precedência" cobre: sem arquivo, valendo, `base` de outro ambiente (arquivo apagado), lixo
- [ ] O teste da rota cobre: senha nova vale depois de "reiniciar" e perde para o hash novo do operador
- [ ] `rg -n "notBefore" server/http/remote.ts` mostra as mesmas 4 ocorrências de antes (nada novo depende dele)
- [ ] `rg -n "export function passwordProblem" -g '*.ts' .` → só `server/remote/password.ts`
- [ ] `git diff --stat producao -- android zaplaud-rs` → vazio
- [ ] Linha nova em `docs/zaplaud-paridade.md` e em "Não lançado › Adicionado" no `CHANGELOG.md`
- [ ] `git status` só mostra os arquivos de "Escopo"

## Condições de PARADA

- 161 ou 162 não mesclados, ou `RemoteSessions`/`createRemoteGate` diferentes dos trechos acima além do que eles mudaram.
- Algum lugar além de `RemoteSessions` derivar a chave das sessões ou ler `HABBLAUD_REMOTE_PASSWORD_HASH`
  (`rg -n "PASSWORD_HASH|passwordHashText" server --glob '!*.test.ts'` mostrar algo fora de `server/http/remote.ts` e `server/test/android-fixture.ts`).
- Fazer a sessão derrubada levar o Kotlin ou o Rust a outro estado que não "Entrar de novo" (por exemplo, um teste de
  host do cliente que trate stream fechado sem 401 como erro permanente): relate; não mexa nos clientes.
- `server/test/android-fixture.ts` ou outro chamador de `createRemoteGate`/`RemoteSessions` parar de compilar.
- Precisar de mudança no `omp-tenant` para a redefinição do operador funcionar (a regra foi desenhada para não precisar).

## Notas de manutenção

- **Regra, para quem mexer depois**: vale `remote-password.json` só enquanto o `base` dele for o sha256 do
  `HABBLAUD_REMOTE_PASSWORD_HASH` do ambiente; qualquer gravação nova do operador (sempre com sal novo) descarta a
  senha do cliente no próximo início. Uma ferramenta que regravasse **o mesmo** texto de hash manteria a senha do
  cliente (correto: não houve redefinição).
- A troca de chave fecha todos os streams abertos, inclusive os de quem trocou a senha; a página reconecta com o
  cookie novo.
- Pendência de paridade: trocar a senha pelo Zaplaud (Kotlin e Rust) fica registrada em `docs/zaplaud-paridade.md`.
- Depois do merge, o operador publica o servidor nos tenants.
- **Outro repositório (`omp-tenant`), fora deste plano, para o operador avaliar**: nenhuma mudança é necessária;
  `omp-tenant senha <nome>` continua sendo a redefinição (grava `remote.env` com hash novo e reinicia; o Habblaud
  descarta `habblaud-dados/remote-password.json` ao subir). Opcional: no `README.md` do `omp-tenant` (`:401`, que
  cita `remote-secret` e o hash no ambiente), acrescentar que a senha trocada pelo cliente fica em
  `habblaud-dados/remote-password.json`. O porte para Rust do proxy de cota e do painel (plano 046 de lá) não lê
  `remote.env` nem a pasta de dados do Habblaud, então não precisa espelhar nada.
