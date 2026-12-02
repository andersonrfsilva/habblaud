# Plano 161: login remoto: o teto global de senhas erradas não tranca quem já entrou por aquele endereço (cobertura parcial)

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. O revisor cuida de
> `plans/README.md`.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat c8fd8c83..HEAD -- server/http/remote.ts server/http/remote.test.ts server/index.ts README.md README.pt-BR.md README.es.md README.fr.md CHANGELOG.md`
> Se algum mudou desde `c8fd8c83`, compare os trechos de "Estado atual" com o código vivo; se não baterem, é PARADA.
> (Os planos 162 e 163 mexem nos mesmos arquivos, mas vêm **depois** deste; se já houver mudança deles aqui, é
> PARADA: a ordem foi trocada.)

## Status

- **Prioridade**: P1 · **Esforço**: S · **Risco**: LOW (só o freio do login; nada de cliente muda)
- **Cobertura**: **parcial**. Resolve o login por um endereço que já entrou nos últimos 30 dias, inclusive depois de
  reiniciar. **Não** resolve o login por um endereço que o servidor nunca viu (ver "Limite" abaixo).
- **Depende de**: nenhum · **Categoria**: security (negação de serviço sem credencial)
- **Planejado em**: commit `c8fd8c83`, 2026-11-26 (auditoria de lançamento comercial Habblaud/Zaplaud)

## Por que importa

A porta remota (a do celular e do Zaplaud; nos servidores hospedados, a única porta que o cliente alcança) tem um
teto global: 60 senhas erradas em 5 minutos, somando todas as origens, seguram **todo** login até a janela virar,
inclusive o de quem digita a senha certa. Um punhado de endereços mandando senha errada tranca o dono do servidor
de novo a cada janela, para sempre, sem saber nenhuma credencial. Depois deste plano o teto continua valendo para
quem nunca entrou, mas uma origem que já entrou (login certo ou sessão válida) nos últimos 30 dias passa por ele,
sujeita só ao próprio freio por origem. A lista dessas origens fica em disco e sobrevive a reinício. O Zaplaud
(Kotlin e Rust) e a página não mudam.

**Limite (o que continua igual a hoje).** Durante um ataque que mantém o teto global cheio, um login certo vindo de
uma origem que o servidor não conhece ainda recebe 429 até a janela virar (até 5 min, e de novo a cada janela enquanto
o ataque durar). Os dois casos que sobram são:
1. **Origem nova**: primeiro login do cliente, aparelho novo, outra rede (wi-fi de terceiros).
2. **Troca de IP**: rede móvel que mudou o IPv4 (CGNAT) ou o /64 do IPv6 depois do último uso da sessão; o cookie
   venceu, foi encerrado ou o aparelho saiu, e o login seguinte vem de um endereço ainda não visto.

O terceiro caso, **primeiro login depois de reiniciar** o servidor (deploy, `omp-tenant senha`, queda), deixa de
existir com este plano, porque as origens conhecidas ficam em disco. Os casos 1 e 2 são justamente os que mais pesam
num servidor hospedado: o cliente pagante que entra pelo celular em rede móvel. Resolvê-los exige mudar os clientes
(ver "Por que a correção completa precisa dos clientes" em Decisão).

## Estado atual

- `server/http/remote.ts`: login da porta remota, sessões e o freio `LoginThrottle`.
  - Constantes, `server/http/remote.ts:340-349`:
    ```ts
    const FREE_FAILURES = 5;
    const MAX_WAIT_S = 300;
    /** Origem sem falha nova há tanto tempo é esquecida. */
    const SOURCE_STALE_MS = 30 * 60_000;
    const MAX_SOURCES = 1024;
    /** Teto global: tentativas erradas de todas as origens somadas, por janela fixa. */
    const GLOBAL_WINDOW_MS = 5 * 60_000;
    const GLOBAL_MAX_FAILURES = 60;
    /** Conferências de senha (scrypt) ao mesmo tempo, no total. */
    const MAX_PARALLEL = 4;
    ```
  - Comentário da classe, `:358-364` (cita o teto global: "Por cima, um teto global (60 erros por 5 min, somados)
    segura chute distribuído..."), e o problema, `retryAfter`, `:381-388`:
    ```ts
      retryAfter(source: string): number {
        const t = this.now();
        const s = this.live(source, t);
        const globalWait = this.windowCount >= GLOBAL_MAX_FAILURES && t < this.windowEnd ? this.windowEnd - t : 0;
        const wait = Math.max(s?.blockedUntil ? s.blockedUntil - t : 0, globalWait);
        return Math.max(s?.busy || this.active >= MAX_PARALLEL ? 1 : 0, Math.ceil(wait / 1000));
      }
    ```
    `globalWait` entra para **qualquer** `source`. `begin()` (`:391-408`) recusa quando `retryAfter > 0`.
  - `end()`, `:410-418`: acerto apaga a origem e devolve a falha ao teto:
    ```ts
      end(source: string, ok: boolean): void {
        this.active = Math.max(0, this.active - 1);
        const s = this.sources.get(source);
        if (s) s.busy = false;
        if (!ok) return;
        this.sources.delete(source);
        this.windowCount = Math.max(0, this.windowCount - 1);
      }
    ```
  - Origem do freio: `clientSource(peer, xff, trusted)` (`:316-329`): o IPv4 inteiro ou o /64 do IPv6; atrás de
    proxy confiável (o Traefik dos servidores hospedados, `HABBLAUD_REMOTE_TRUST_PROXY`), o primeiro endereço não
    confiável do `X-Forwarded-For`.
  - Filtro da porta, `createRemoteGate` (`:600-717`). Ramo autenticado, `:697-701`:
    ```ts
        if (authed) {
          remoteRequests.add(req);
          remoteTokens.set(req, token);
          return false;
        }
    ```
    O login calcula a origem em `:616` (`const source = clientSource(req.socket.remoteAddress, req.headers['x-forwarded-for'], trusted);`).
    `trusted` e `throttle` são constantes da closure (`:601-603`).
  - `SESSION_MS` = 30 dias (`:63`).
- `server/http/remote.test.ts`: testes. `describe('LoginThrottle', ...)` em `:185-290` (padrão a seguir; o teste
  "teto global: 60 erros de origens diferentes seguram todo mundo até a janela virar" em `:261-272` continua
  valendo para origem desconhecida). Testes da porta com proxy confiável em `describe('freio por origem na porta
  remota (HTTP)', ...)` `:911-947`, com o arnês `start(allow, { trustProxy, throttle })` (`:361`) e `request()`
  (`:469`).
- Clientes: o Kotlin guarda só o cookie `habblaud_remote`
  (`android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/SessionCookieStore.kt:70`) e o Rust limpa o
  pote de cookies no 401 (`zaplaud-rs/crates/zaplaud-core/src/api.rs:310-323`): por isso **nenhuma** solução que
  dependa de um cookie novo, de prova de trabalho (`server/world/altcha.ts`) ou de qualquer outra mudança no cliente
  serve aqui. A escolhida é toda no servidor.
- Documentação que descreve o teto: `README.md:339`, `README.pt-BR.md:623`, `README.es.md:327-328`,
  `README.fr.md:332-333` (bullet "Session"/"Sessão"/"Sesión"/"Session").

Regras do repositório (de `AGENTS.md`): texto visível passa por `tr('texto em PT')` com tradução em
`shared/locales/` (`npm run i18n:check -- --strict`); mudança visível ganha linha em "Não lançado" no
`CHANGELOG.md`; mudança de comportamento num cliente Zaplaud (Kotlin `android/`, Rust `zaplaud-rs/`) entra no outro
na mesma entrega ou vira pendência em `docs/zaplaud-paridade.md` (aqui nenhum cliente muda); verificação só com
compilação e testes de host (nada de emulador, simulador, Xvfb ou aparelho sem autorização do dono); o servidor nunca
registra conteúdo de conversa.

## Decisão

**Origem conhecida passa pelo teto global.** `LoginThrottle` guarda as origens que entraram: login certo
(`end(source, true)`) ou requisição com sessão válida na porta remota (ramo `authed` do filtro). Uma origem
conhecida há no máximo `SESSION_MS` (30 dias) não espera pelo teto global; continua sujeita ao próprio freio
(5 falhas livres, depois 1 s, 2 s... até 5 min), à vaga de uma conferência por origem e ao limite de 4 conferências
simultâneas. Origens desconhecidas seguem exatamente como hoje. O mapa tem teto (`MAX_KNOWN = 256`, sai a menos
recente). Um atacante não entra nesse mapa sem uma sessão válida.

**As origens conhecidas ficam em disco** (`<dataDir>/remote-known.json`), no mesmo padrão que `RemoteSessions` já usa
para `remote-revoked.json`: leitura no construtor (`loadRevoked`, `server/http/remote.ts:234-248`) e gravação
atômica `tmp` + `renameSync` com modo 0600 (`saveRevoked`, `:250-260`). São umas 25 linhas copiando esse padrão,
mais uma linha em `server/index.ts` para passar o caminho. Por isso a persistência entra e não fica como `shortcut:`.
- **O que é gravado**: `{ "<origem>": <epoch ms do último uso> }`, no máximo 256 entradas, sem nenhuma mais velha que
  30 dias. `<origem>` é a mesma chave que o freio já guarda em memória: o IPv4 inteiro, o prefixo /64 do IPv6, ou,
  atrás do proxy confiável, o endereço real do cliente (`clientSource`, `:316-329`). É dado pessoal (endereço IP), mas
  já fica guardado do mesmo jeito: a trilha do plano 162 o grava no log, e `remote-secret`/`remote-revoked.json`
  vivem na mesma pasta 0700 do tenant. Não há usuário, senha, cookie nem token.
- **Gravação rara**: `remember` roda a cada requisição autenticada. O arquivo só é regravado quando a origem é nova ou
  quando o último uso gravado dela tem mais de 24 h (`KNOWN_SAVE_MS`). No máximo uma gravação por origem por dia.
- **Falha fechada**: arquivo ausente, ilegível ou com entradas inválidas faz o servidor começar sem origens
  conhecidas, e o teto vale para todos, como hoje. Erro ao gravar gera um `log.warn` e a lista segue só em memória.

**Por que o teto global fica.** Ele limita o chute distribuído: com 5 falhas livres por origem, sem o teto cada
endereço novo de um botnet ganharia 5 tentativas, e o total cresceria com o número de endereços. Com o teto, são no
máximo 60 por 5 min no servidor inteiro. Ele também limita o custo de CPU e memória do scrypt por tentativa:
`server/remote/password.ts:16,34-35` usa `logN = 15`, `r = 8` e `p = 1`, o que dá cerca de 32 MB e algumas dezenas de
ms por conferência (comentário em `:15`). Com no máximo 4 conferências simultâneas (`MAX_PARALLEL`), um servidor
hospedado pequeno não aguentaria tentativas ilimitadas.

**Por que a correção completa precisa dos clientes.** Para deixar entrar uma origem nunca vista com o teto cheio sem
abrir o teto, o servidor precisa de uma prova que o atacante não tenha de graça. Há duas opções:
- **Prova de trabalho** sob o teto, com o `server/world/altcha.ts` que já existe: o servidor responde 429 com um
  desafio e o cliente resolve e reenvia. A página resolveria em JS, mas o Kotlin e o Rust teriam de implementar o
  desafio no login.
- **Cookie de aparelho** de longa duração, emitido no login certo e que não some no "Sair": o Kotlin guarda só o
  cookie `habblaud_remote` (`SessionCookieStore.kt:70`) e o Rust limpa o pote de cookies no 401 (`api.rs:310-323`).
  Os dois teriam de passar a guardar e mandar o cookie novo.

Qualquer das duas é um plano próprio que muda os dois clientes Zaplaud na mesma entrega (regra de paridade). Este
plano não faz nenhuma delas.

Rejeitada também: isentar origens sem falha, porque um botnet ganharia uma tentativa por endereço e o teto deixaria
de valer.

## Comandos

| Para quê | Comando | Esperado |
|---|---|---|
| Tipos | `npm run typecheck` | sai com 0 |
| Testes do arquivo | `npx vitest run server/http/remote.test.ts` | todos passam |
| Suíte | `npm test` | sai com 0; linha de base em `c8fd8c83`: 206 arquivos, 2972 passaram, 7 pulados (agora +7) |
| Traduções | `npm run i18n:check -- --strict` | sai com 0 |

## Escopo

**Dentro:** `server/http/remote.ts`, `server/http/remote.test.ts`, `server/index.ts` (uma linha), `README.md`,
`README.pt-BR.md`, `README.es.md`, `README.fr.md`, `CHANGELOG.md`, `shared/locales/en.ts`, `shared/locales/es.ts`,
`shared/locales/fr.ts` (só as duas mensagens novas de `log.warn`).

**Fora:** `server/world/altcha.ts`; qualquer arquivo em `android/`, `zaplaud-rs/` e `client/`; as constantes
existentes (`GLOBAL_MAX_FAILURES`, `GLOBAL_WINDOW_MS`, `FREE_FAILURES`, `MAX_PARALLEL`, `MAX_SOURCES`) não mudam de
valor; o formato das respostas 401/429 do login não muda (os clientes leem `Retry-After`).

## Fluxo git

- No clone de desenvolvimento `/home/anderson/Desenvolvimento/agentes/habblaud`:
  `git worktree add /tmp/habblaud-161 -b advisor/161-login-remoto-freio-global producao` e trabalhe só em
  `/tmp/habblaud-161`. Nunca em `~/apps/habblaud` (produção).
- Rode `npm ci` na worktree antes dos comandos (ela nasce sem `node_modules`).
- Um commit no fim, estilo do repositório (conventional commits em português), por exemplo:
  `fix(server): senha errada de outros endereços não tranca o login de quem já entrou`.
- Sem push, sem merge, sem deploy (publicar nos tenants é do operador).

## Passos

### Passo 1: testes que falham hoje

Em `server/http/remote.test.ts`, dentro de `describe('LoginThrottle', ...)` (depois do teste "teto global: a 60ª
tentativa que acerta devolve a contagem"), acrescente, no mesmo estilo (relógio falso `let now`, helper `fail`):

1. `'teto global: origem que já entrou passa; desconhecida espera'`: `t.begin('dono'); t.end('dono', true);` depois
   60 × `fail(t, \`o${i}\`)`; espere `t.retryAfter('dono')` = 0, `t.begin('dono')` = true (e `t.end('dono', true)`),
   e `t.retryAfter('estranha')` > 0.
2. `'teto global: origem marcada pela sessão (remember) passa'`: `t.remember('celular')`, 60 falhas de outras,
   `t.retryAfter('celular')` = 0.
3. `'origem conhecida continua com o próprio freio'`: `t.remember('dono')`, 5 × `fail(t, 'dono')`, espere
   `t.retryAfter('dono')` ≥ 1.
4. `'origem conhecida vence depois de 30 dias'`: `t.remember('dono')`, `now += SESSION_MS + 1`, 60 falhas de outras,
   `t.retryAfter('dono')` > 0.

E em `describe('freio por origem na porta remota (HTTP)', ...)` um teste de ponta a ponta:

5. `'teto global cheio: quem usou a sessão por um endereço entra por ele; endereço novo espera'`:
   `const throttle = new LoginThrottle(() => 0); const s = await start([], { trustProxy: ['127.0.0.1'], throttle });`
   faça login com `CREDS` e `X-Forwarded-For: 198.51.100.7` (200; pegue o cookie como `login()` faz em `:498-505`, mas
   com o cabeçalho), use o cookie num `GET /api/access` com `X-Forwarded-For: 192.0.2.44` (200), encha o teto direto
   no objeto (`for (let i = 0; i < 60; i++) { throttle.begin(\`o${i}\`); throttle.end(\`o${i}\`, false); }`), e
   espere: login com `CREDS` por `192.0.2.44` → 200; por `198.51.100.7` → 200; por `203.0.113.200` → 429.
6. `'LIMITE CONHECIDO, não é regressão: origem nunca vista com o teto cheio recebe 429 (origem nova e troca de IP)'`:
   no mesmo arnês, login com `CREDS` por `198.51.100.7` → 200 (o celular já entrou); encha o teto como no teste 5;
   então: login **certo** com `CREDS` por `203.0.113.77` (origem nova) → 429 com `Retry-After` ≥ 1; login certo por
   `198.51.100.8` (o mesmo celular com outro IPv4, troca de IP) → 429. Um comentário no teste aponta para a seção
   "Limite" do plano 161 e diz que só uma mudança nos clientes (prova de trabalho ou cookie de aparelho) muda esse
   resultado.

E em `describe('LoginThrottle', ...)`:

7. `'origens conhecidas sobrevivem a reinício; gravação rara e falha fechada'`: `tmp = tempDir()`,
   `file = join(tmp.dir, 'data', 'remote-known.json')`, `let now = 1_800_000_000_000`;
   `const a = new LoginThrottle(() => now, undefined, file); a.remember('dono');` → o arquivo existe (com
   `HAS_POSIX_MODES`, modo 0600); `const b = new LoginThrottle(() => now, undefined, file)`, 60 falhas de outras
   origens em `b` → `b.retryAfter('dono')` = 0 e `b.retryAfter('estranha')` > 0 (o caso "depois de reiniciar");
   `const before = readFileSync(file, 'utf8'); now += 60 * 60_000; b.remember('dono');` → arquivo igual a `before`
   (menos de 24 h); `writeFileSync(file, '{')` → `new LoginThrottle(() => now, undefined, file)` não lança e, com o
   teto cheio, `retryAfter('dono')` > 0; entrada com mais de 30 dias no arquivo não é carregada.
   `tmp.cleanup()` no fim. Modelo: o teste de `RemoteSessions` em `:97-112`.

**Verificação**: `npx vitest run server/http/remote.test.ts` → os testes 1 a 5 e 7 falham (`remember` e o terceiro
parâmetro não existem); o 6 passa já hoje, e isso é esperado: ele documenta o limite. Os antigos passam.

### Passo 2: origens conhecidas no `LoginThrottle`

Em `server/http/remote.ts`:

- Junto das constantes (`:340-349`):
  ```ts
  /** Origens que já entraram, isentas do teto global (não do próprio freio) por até SESSION_MS desde o último uso. */
  const MAX_KNOWN = 256;
  ```
- Na classe, um campo `private readonly known = new Map<string, number>(); // origem -> último uso; ordem = da menos para a mais recente`
  e um terceiro parâmetro opcional no construtor,
  `/** Onde as origens conhecidas sobrevivem a reinícios (ausente = só em memória). */ private readonly knownFile?: string`,
  com `this.loadKnown()` no corpo. Constante nova `const KNOWN_SAVE_MS = 24 * 60 * 60_000;` com o comentário
  `/** Regravar o mapa inteiro no máximo uma vez por dia (remember roda a cada requisição); origem nova grava na hora. */`
  e um campo `private lastSave = 0;`.
- `private loadKnown()`: copie `loadRevoked` (`:234-248`). Primeiro `this.lastSave = this.now()` (o arquivo acabou de
  ser lido). Leia JSON objeto; aceite só chave que casa
  `/^[0-9a-z.:/]{1,64}$/i` com valor número e `now - valor <= SESSION_MS`; insira em ordem crescente de valor;
  mantenha no máximo `MAX_KNOWN`. ENOENT → nada. Qualquer outro erro → `log.warn(tr('Acesso remoto: a lista de endereços conhecidos está ilegível ({0}); o teto de senhas erradas vale para todos até cada um entrar de novo.', [(err as Error).message]))`
  e mapa vazio. Nunca mexa em `notBefore` nem no freio por origem.
- `private saveKnown()`: põe `this.lastSave = this.now()` e copia `saveRevoked` (`:250-260`): `mkdirSync` recursivo, `tmp` + `renameSync`, modo 0600,
  gravando `Object.fromEntries(this.known)` sem as entradas com mais de `SESSION_MS`; erro →
  `log.warn(tr('Acesso remoto: não deu para gravar a lista de endereços conhecidos ({0}); vale até o próximo reinício.', [(err as Error).message]))`.
- Método público:
  ```ts
  /** Origem que entrou (senha certa ou sessão válida): o teto global não a segura por SESSION_MS. */
  remember(source: string): void {
    const t = this.now();
    const isNew = !this.known.has(source);
    this.known.delete(source);
    this.known.set(source, t);
    if (this.known.size > MAX_KNOWN) this.known.delete(this.known.keys().next().value!);
    if (this.knownFile && (isNew || t - this.lastSave > KNOWN_SAVE_MS)) this.saveKnown();
  }
  ```
  (Origem nova grava na hora; o último uso das já gravadas é regravado no máximo uma vez por dia, para todas de uma
  vez. A validade é de 30 dias, então um dia de atraso no arquivo não faz ninguém perder a isenção.)
- Em `retryAfter`, o `globalWait` só vale para origem desconhecida:
  ```ts
  const known = this.known.get(source);
  const exempt = known !== undefined && t - known <= SESSION_MS;
  const globalWait = !exempt && this.windowCount >= GLOBAL_MAX_FAILURES && t < this.windowEnd ? this.windowEnd - t : 0;
  ```
  (Não precisa apagar a entrada vencida aqui: o teto `MAX_KNOWN` e o `remember` cuidam do tamanho.)
- Em `end()`, depois de `if (!ok) return;`, chame `this.remember(source);`.
- Atualize o comentário da classe (`:358-364`): o teto global segura só origens que não entraram nos últimos 30 dias.

**Verificação**: `npx vitest run server/http/remote.test.ts` → os testes 1 a 4 e 7 passam; o 5 ainda falha (por
`192.0.2.44`); o 6 passa.

### Passo 3: a sessão válida marca a origem

Em `createRemoteGate`, ramo autenticado (`:697-701`), antes do `return false`:
```ts
      throttle.remember(clientSource(req.socket.remoteAddress, req.headers['x-forwarded-for'], trusted));
```
Não marque nada para `PUBLIC_STATIC` (sem login) nem para `/login` e `/remote/ca.crt`.

**Verificação**: `npx vitest run server/http/remote.test.ts` → todos passam, incluindo os 7 novos;
`npm run typecheck` → sai com 0.

### Passo 3b: ligar o arquivo no servidor

Em `server/index.ts`, no `createRemoteGate({...})` de `:585-591`, acrescente
`throttle: new LoginThrottle(Date.now, undefined, join(config.dataDir, 'remote-known.json')),` e importe
`LoginThrottle` de `./http/remote` (junto dos outros imports de lá). `join` e `config.dataDir` já são usados em
`:460`.

**Verificação**: `rg -n "remote-known.json" server/index.ts` → uma linha; `npm run typecheck` → sai com 0.

### Passo 4: documentação

- Nos quatro READMEs, no bullet da sessão, troque a frase do teto global. Português (`README.pt-BR.md:623`):
  "e cerca de 60 senhas erradas em 5 min somando todos os endereços pausam, até a janela acabar, o login dos
  endereços que não entraram nos últimos 30 dias (quem já entrou por aquele endereço continua entrando; um endereço
  novo, como o de uma rede móvel que trocou de IP, espera a janela)." Inglês, espanhol e francês com o mesmo sentido,
  no tom do texto vizinho.
- `CHANGELOG.md`, seção `## [Não lançado]`, subseção `### Corrigido` (já existe, linha 216 em `c8fd8c83`):
  `- **Acesso pelo celular:** senhas erradas vindas de muitos endereços não trancam mais o login de quem já entrou pelo mesmo endereço nos últimos 30 dias, mesmo depois de reiniciar o servidor; cada endereço continua com o próprio freio. Um endereço nunca visto ainda espera a janela de 5 min durante um ataque.`
- `npm run i18n:check -- --strict` vai listar as duas mensagens novas de `log.warn`; traduza-as em
  `shared/locales/en.ts`, `es.ts` e `fr.ts` (acrescente esses três arquivos ao commit; são parte do Escopo deste passo).

**Verificação**: `rg -n "pausam todo login|pause every login|pausan todo inicio|suspendent toute connexion" README*.md` →
nenhuma linha; `npm run i18n:check -- --strict` → sai com 0.

## Plano de testes

- Novos em `server/http/remote.test.ts` (7, descritos no passo 1), no padrão dos testes de `describe('LoginThrottle')`
  (`:185-290`), do teste de persistência de `RemoteSessions` (`:97-112`) e do teste de proxy confiável em `:916-927`.
- O teste 6 **documenta o limite**: login certo de origem nunca vista (nova ou com IP trocado) com o teto cheio
  recebe 429. Ele passa antes e depois deste plano, e não deve ser "consertado" sem um plano que mude os clientes.
- Os existentes continuam valendo sem mudança, em especial "teto global: 60 erros de origens diferentes seguram todo
  mundo até a janela virar" (`:261-272`): origem desconhecida ainda espera.
- Comando: `npx vitest run server/http/remote.test.ts`, depois `npm test` → 2972 + 7 passando (base de `c8fd8c83`).

## Critérios de conclusão

- [ ] `npm run typecheck` sai com 0
- [ ] `npm test` sai com 0, com os 7 testes novos passando (o 6, do limite, inclusive)
- [ ] `npm run i18n:check -- --strict` sai com 0
- [ ] `rg -n "remember\(" server/http/remote.ts` mostra a definição, a chamada em `end()` e a do ramo autenticado
- [ ] `rg -n "GLOBAL_MAX_FAILURES = 60|GLOBAL_WINDOW_MS = 5 \* 60_000" server/http/remote.ts` → as duas linhas, sem mudança de valor
- [ ] `rg -n "remote-known.json" server` → só `server/index.ts` (e o teste)
- [ ] `git status` na worktree só mostra os arquivos de "Escopo" mais `shared/locales/{en,es,fr}.ts`
- [ ] `CHANGELOG.md` tem a linha em "Não lançado › Corrigido"

## Condições de PARADA

- `retryAfter`, `end` ou o ramo autenticado de `createRemoteGate` diferentes dos trechos acima.
- O teste existente "teto global: 60 erros de origens diferentes seguram todo mundo..." precisar mudar para passar
  (sinal de que a isenção vazou para origem desconhecida).
- A solução parecer exigir mudança no Kotlin, no Rust ou na página (cookie novo, cabeçalho novo, prova de trabalho).
- Algum teste de `server/http/remote.test.ts` ou de `server/test/android-fixture.ts` depender de o teto segurar uma
  origem que já entrou.
- Arquivo de origens conhecidas ilegível derrubar a subida do servidor ou isentar alguém (tem de falhar fechado).
- O teste 6 falhar depois da mudança: a isenção vazou para origem desconhecida.

## Notas de manutenção

- **Limite em aberto (cobertura parcial)**: durante um ataque que mantém o teto global cheio, o login certo de uma
  **origem nova** (primeiro acesso, aparelho novo, outra rede) ou de uma **origem com IP trocado** (rede móvel/CGNAT,
  /64 novo) ainda recebe 429 por até 5 min a cada janela. O teste 6 fixa esse comportamento. O caso **depois de
  reiniciar** está coberto pela persistência em `remote-known.json`. A correção completa é um plano futuro que mude
  os **dois** clientes Zaplaud e a página: prova de trabalho sob o teto com `server/world/altcha.ts`, ou cookie de
  aparelho de longa duração (o Kotlin hoje guarda só `habblaud_remote` e o Rust limpa os cookies no 401). O teto
  global em si fica: ele limita o chute distribuído e o custo do scrypt (`logN 15, r 8, p 1`, ~32 MB por conferência,
  `server/remote/password.ts:15-16,34-35`).
- Origem compartilhada (CGNAT de operadora, rede de escritório): um atacante atrás do mesmo IPv4 do dono herda a
  isenção do teto, mas segue com o freio daquela origem (que é o mesmo do dono, como já era antes deste plano).
- `remote-known.json` guarda endereços IP (dado pessoal) por até 30 dias desde o último uso. Apagar o arquivo com o
  servidor parado só faz todos passarem pelo teto de novo até entrarem.
- O plano 163 (trocar senha, sair de todos) passa pelo mesmo freio. Uma origem que usou um cookie roubado continua
  conhecida depois do "Sair de todos os aparelhos": ela segue isenta só do teto global, não do próprio freio. Se isso
  incomodar, o 163 pode esvaziar `known` (e o arquivo) junto do `rekey`.
- Depois do merge, o operador publica o servidor nos tenants; nada muda no Zaplaud.
