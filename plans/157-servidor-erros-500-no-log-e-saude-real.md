# Plano 157: servidor: todo erro 500 deixa rastro no log, e o `/api/health` diz o que está degradado

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. O revisor cuida de
> `plans/README.md`.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat c8fd8c83..HEAD -- server/log.ts server/http/app.ts server/messages/http.ts server/permissions/http.ts server/asides/http.ts server/http/pty.ts server/world/http.ts server/index.ts server/http/http.test.ts server/messages/http.test.ts shared/locales README.md README.pt-BR.md README.es.md README.fr.md`
> Se algum mudou desde `c8fd8c83`, compare os trechos de "Estado atual" com o código vivo; se não baterem, é PARADA.

## Status

- **Prioridade**: P2 · **Esforço**: S · **Risco**: LOW (só log e um campo novo no `/api/health`; nenhuma resposta muda de código)
- **Depende de**: nenhum · **Categoria**: bug (observabilidade)
- **Planejado em**: commit `c8fd8c83`, 2026-11-26 (auditoria de lançamento comercial)

## Por que importa

Quando uma rota assíncrona da API falha com um erro inesperado, o servidor responde `500 {"error":"erro interno"}`
e **não registra nada**: o operador de um tenant vê o cliente reclamar e não tem rota, motivo nem stack para começar.
Só os erros síncronos do `server.on('request')` são registrados. São seis cópias da mesma função `fail`, todas mudas.

Além disso, o `/api/health` responde sempre `ok: true`; o `sources[].ok` já está no corpo, mas quem monitora (o
healthcheck do contêiner do tenant faz `curl -fsS --max-time 4 http://127.0.0.1:4747/api/health`, em
`omp-tenant/bin/omp-tenant:362`) precisa garimpar a lista. O código HTTP e o `ok` **devem continuar** sendo "o
processo responde" (liveness): torná-los falsos por uma fonte fora do ar faria o Podman reiniciar o contêiner à toa.
O plano só acrescenta um resumo legível: `degraded: string[]`.

## Estado atual

- `server/log.ts` — logs do servidor. Regra na linha 1, que este plano tem de respeitar:
  ```ts
  // Logs curtos e sem conteúdo de conversas (nunca registre prompts, respostas ou segredos).
  ```
  Exporta `errMsg(err)` (o `code` ou os 160 primeiros caracteres da mensagem) e `log.warnOnce(key, msg)` ("Registra
  só a primeira ocorrência de `key` (evita inundar o log no polling)").
- `server/http/app.ts:405-409` — o `fail` das rotas gerais (não importa `log` hoje):
  ```ts
  const fail = (res: ServerResponse, err: unknown) => {
    if (res.headersSent) return void res.destroy();
    if (err instanceof HttpError || err instanceof AttachmentError) sendJson(res, err.status, { error: err.message });
    else sendJson(res, 500, { error: tr('erro interno') });
  };
  ```
  `HttpError` está em `server/http/app.ts:184`; `sendJson` também é exportado de lá.
- Mesma estrutura, mesmo `else` mudo de 500:
  - `server/messages/http.ts:28-33` (`function fail`, trata também `InvalidRequest` → 400);
  - `server/permissions/http.ts:21-26` (`function fail`, `HttpError` e `InvalidRequest`);
  - `server/asides/http.ts:26-31` (`function fail`, `HttpError` e `InvalidRequest`);
  - `server/http/pty.ts:47-51` (`const fail` dentro de `createPtyRoutes`, `HttpError` e `PtyError`);
  - `server/world/http.ts:347-351`:
    ```ts
    const fail = (res: ServerResponse, err: unknown) => {
      if (res.headersSent) return void res.destroy();
      if (err instanceof BodyError) sendError(res, err.status, err.code, err.message);
      else sendError(res, 500, 'internal', tr('erro interno'));
    };
    ```
- O único lugar que registra um 500 hoje: `server/index.ts:564-569` (e a cópia da porta remota em `:599-604`):
  ```ts
  } catch (err) {
    log.warn(tr('Erro ao responder {0} {1}: {2}', [req.method, url.pathname, errMsg(err)]));
    if (!res.headersSent) sendJson(res, 500, { error: tr('erro interno') });
    else res.destroy();
  }
  ```
  Esse é o exemplar de formato: método + `pathname` (sem a query) + `errMsg`. Este plano **não** muda essas duas.
- Stack sem conteúdo: `server/index.ts:755` já separa só os quadros da stack no `uncaughtException`:
  ```ts
  // Só os quadros da stack (sem a mensagem completa), para o log não carregar conteúdo de conversa.
  const frames = String((err as Error)?.stack ?? '').split('\n').filter((l) => l.trimStart().startsWith('at ')).slice(0, 6).join(' | ');
  ```
- **Risco de vazamento a evitar**: no Node 22+ a mensagem de `SyntaxError` do `JSON.parse` traz um pedaço do texto
  analisado (`Unexpected token 's', "{"a":segredo}" is not valid JSON`, conferido com `node -e`). O corpo do pedido
  já vira `HttpError(400)` em `readJson` (`server/http/app.ts:255`), mas outras rotas leem JSON de terceiros (resumos,
  arquivos) que pode ter conteúdo de conversa. Para `SyntaxError`, registre só o nome, nunca a mensagem.
- `/api/health`, `server/http/app.ts:459-487`: `sendJson(res, 200, { ok: true, version, …, sources: deps.sources(), accounts: … })`.
  `SourceInfo` (`shared/types.ts:338-348`): `label`, `provider?` (ausente = `'claude'`), `path`, `sessions`, `ok`,
  `error?`. Fontes que viram `ok: false`: pasta `sessions/` ausente/ilegível (`server/sources/registry.ts:142`,
  `watcher.ts:276`), conta do Codex/omp com erro (`codex/source.ts:258`, `omp/source.ts:232`), ZeroClaw fora do ar
  (`server/sources/zeroclaw/source.ts:86`, `ok: this.reachable && !this.error`). Não existe hoje registro de "último
  erro de gravação em disco"; **não crie um** neste plano.
- Quem lê o `/api/health` (campo novo é ignorado por todos; conferido):
  - página: `client/src/main.ts:26-28` lê só `semMarca`;
  - Kotlin: `SettingsScreen.kt:63-64` lê só `summaryHttp` com `wireJson` (`ApiModels.kt:16`, `ignoreUnknownKeys = true`);
  - Rust: `zaplaud-rs/crates/zaplaud-core/src/api/routes.rs:196-197` lê só `summaryHttp` de um `Value`;
  - scripts: `scripts/docker-up.ts:668-671` (`ok`), `scripts/mod-install.ts:604-616` (`permissions`, `messages`).
  Nenhum cliente Zaplaud muda: não há entrada em `docs/zaplaud-paridade.md`.
- Testes de padrão: `server/http/http.test.ts:377-383` (`GET /api/agents/:id e /api/health`, com `start(extra)` em
  `:30-79` que aceita `sources` em `extra`); `server/messages/http.test.ts:44-110` (`serveMessages()`, helper `post`);
  captura de log com `setQuiet(false)` + `vi.spyOn(console, 'warn')` em `server/sources/watcher.test.ts:189-191`.
- **Aviso do `AGENTS.md` sobre `server/world/`**: o código ali decide o que vai ao Habblaud World; enviar dados que não
  refletem o escritório real viola os Termos de Uso. Esta mudança **só** acrescenta um log local no `fail` de
  `server/world/http.ts`; não muda nada do que é enviado, nem o corpo da resposta. O token do World nunca vai a log
  (`shared/world/README.md`).

## Regras do repositório (valem para este plano)

- Texto visível e de log passa por `tr('texto em PT')`, com tradução em `shared/locales/en.ts`, `es.ts`, `fr.ts`;
  confira com `npm run i18n:check -- --strict`.
- Toda mudança visível ganha uma linha em "Não lançado" no `CHANGELOG.md`.
- Mudança de comportamento num cliente Zaplaud entra no outro na mesma entrega ou vira pendência em
  `docs/zaplaud-paridade.md` (aqui nenhum cliente muda).
- O servidor nunca registra conteúdo de conversa.
- Verificação só por compilação e testes de host; nada de emulador, simulador, Xvfb ou aparelho.

## Comandos

| Para quê | Comando | Esperado |
|---|---|---|
| Tipos | `npm run typecheck` | sai com 0 |
| Testes do HTTP | `npx vitest run server/http/http.test.ts server/messages/http.test.ts` | todos passam |
| Todos os testes | `npm test` | sai com 0 (base hoje: 206 arquivos, 2972 passam, 7 pulados; +novos) |
| Traduções | `npm run i18n:check -- --strict` | sai com 0 |

## Escopo

**Dentro:** `server/log.ts`; `server/http/app.ts` (helper, `fail`, `/api/health`); os `fail` de
`server/messages/http.ts`, `server/permissions/http.ts`, `server/asides/http.ts`, `server/http/pty.ts`,
`server/world/http.ts`; `server/index.ts` só a linha 755 (passa a usar o helper de stack de `log.ts`);
`server/http/http.test.ts`, `server/messages/http.test.ts`; `shared/locales/{en,es,fr}.ts`; a linha do
`/api/health` na tabela de rotas dos quatro READMEs (`README.md:1051`, `README.pt-BR.md:1339`, `README.es.md:1050`,
`README.fr.md:1064`); `CHANGELOG.md`.

**Fora:** o código HTTP e o `ok` do `/api/health` (continuam 200/`true`); os catch síncronos de `server/index.ts:564-569`
e `:599-604`; o `HealthCmd` do omp-tenant (outro repositório); clientes Zaplaud e página; registrar corpo, query,
cabeçalhos ou cookies de pedido; registro de erro de disco novo; tudo em `server/world/` além do `fail`.

## Fluxo git

- `git worktree add /tmp/habblaud-157 -b advisor/157-erros-500-no-log producao` a partir do clone de desenvolvimento
  (`/home/anderson/Desenvolvimento/agentes/habblaud`). Nunca trabalhe em `~/apps/habblaud` (produção).
- Commits convencionais em português, por exemplo:
  `fix(servidor): erro 500 inesperado fica no log com rota e stack, sem conteúdo`.
- Sem push, merge nem deploy (publicar nos tenants é do operador).

## Passos

### Passo 1: helper de stack em `log.ts`

Em `server/log.ts`, ao lado de `errMsg`, crie:

```ts
/** Motivo curto e até 6 quadros da stack, seguro para log: de SyntaxError só o nome (o V8 põe ali um pedaço do JSON lido). */
export function errStack(err: unknown): string {
  const msg = err instanceof SyntaxError ? 'SyntaxError' : errMsg(err);
  const frames = String((err as Error)?.stack ?? '').split('\n').filter((l) => l.trimStart().startsWith('at ')).slice(0, 6).join(' | ');
  return `${msg} ${frames}`.trim();
}
```

Em `server/index.ts:755-756`, troque a montagem local (`const frames = …` e o `${errMsg(err)} ${frames}`) por
`errStack(err)`, mantendo a mesma chamada `log.error(tr('Erro não tratado; encerrando para o reinício limpo: {0}', [...]))`
e importando `errStack` de `./log`. Mova o comentário "Só os quadros da stack…" para o JSDoc do helper (já coberto acima).

**Verificação**: `npm run typecheck` sai com 0; `grep -n "const frames" server/index.ts` não devolve nada.

### Passo 2: `logInternalError` em `server/http/app.ts`

Logo abaixo de `class HttpError` (`server/http/app.ts:184`), exporte:

```ts
/** Erro inesperado que virou 500: registra método, caminho (sem a query) e o motivo com a stack, uma vez por rota e motivo. Nunca o corpo do pedido. */
export function logInternalError(res: ServerResponse, err: unknown): void {
  const method = res.req?.method ?? '?';
  const path = (res.req?.url ?? '').split('?')[0];
  log.warnOnce(`http500:${method} ${path}:${errMsg(err)}`, tr('Erro interno ao responder {0} {1}: {2}', [method, path, errStack(err)]));
}
```

Importe `errMsg`, `errStack`, `log` de `'../log'`. `warnOnce` é proposital: os clientes consultam rotas a cada 2-3 s e
um erro persistente inundaria o log. Acrescente a chave `"Erro interno ao responder {0} {1}: {2}"` em
`shared/locales/en.ts`, `es.ts` e `fr.ts`, perto de `"Erro ao responder {0} {1}: {2}"` (en `:1856`, es `:1856`,
fr `:1756`), no mesmo estilo daquela tradução.

**Verificação**: `npm run typecheck` e `npm run i18n:check -- --strict` saem com 0.

### Passo 3: as seis cópias de `fail` passam a registrar

Em cada `fail`, no ramo do 500 (só ele; o ramo `headersSent` e os erros conhecidos não mudam), chame
`logInternalError(res, err)` antes de responder. Forma alvo, em `server/http/app.ts:405-409`:

```ts
else {
  logInternalError(res, err);
  sendJson(res, 500, { error: tr('erro interno') });
}
```

Faça o mesmo em `server/messages/http.ts:28-33`, `server/permissions/http.ts:21-26`, `server/asides/http.ts:26-31`,
`server/http/pty.ts:47-51` (todas já importam de `../http/app` ou `./app`; acrescente `logInternalError` ao import) e
em `server/world/http.ts:347-351` (importe `logInternalError` de `'../http/app'`; o corpo `sendError(res, 500,
'internal', tr('erro interno'))` fica igual). Não junte as seis num `fail` único: cada uma trata classes de erro
diferentes e o formato do World é outro.

**Verificação**: `grep -rn "erro interno" server --include=*.ts | grep -v test` lista as 8 linhas de hoje (6 `fail` +
2 em `index.ts`); `grep -rn "logInternalError(res, err)" server --include=*.ts | wc -l` devolve `6`;
`npm run typecheck` sai com 0.

### Passo 4: `degraded` no `/api/health`

Em `server/http/app.ts:459-487`, leia `deps.sources()` uma vez e acrescente o campo, sem mexer em `ok`:

```ts
const sources = deps.sources();
sendJson(res, 200, {
  ok: true,
  // ok/200 = o processo responde (o healthcheck do contêiner reinicia com falha). O que está fora do ar vem aqui.
  degraded: sources.filter((s) => !s.ok).map((s) => `${s.provider ?? 'claude'}:${s.label}`),
  …
  sources,
  …
});
```

Atualize a linha do `GET /api/health` nos quatro READMEs com o campo `degraded` (fontes com problema, em
`provedor:conta`; `ok` continua só dizendo que o servidor responde), cada um no seu idioma.

**Verificação**: `npm run typecheck` sai com 0; `grep -c "degraded" README.md README.pt-BR.md README.es.md README.fr.md`
devolve 1 em cada.

### Passo 5: testes

Veja "Plano de testes". Escreva os testes, confirme que o de log falha sem o passo 3 (desfaça só a chamada em
`messages/http.ts` para conferir e refaça) e que passam com ele.

**Verificação**: `npx vitest run server/http/http.test.ts server/messages/http.test.ts` → todos passam, incluindo os 3 novos.

### Passo 6: CHANGELOG e suíte completa

Em `CHANGELOG.md`, seção `## [Não lançado]` → `### Corrigido` (`:216`), acrescente:
"- **Servidor:** um erro inesperado numa rota (resposta 500) fica no log com o método, o caminho e a stack, sem o
conteúdo do pedido; o `/api/health` ganhou `degraded`, a lista das fontes com problema (o `ok` continua dizendo só que
o servidor responde)."

**Verificação**: `npm run typecheck`, `npm test` e `npm run i18n:check -- --strict` saem com 0.

## Plano de testes

- `server/messages/http.test.ts`, novo `it` no `describe('rotas')` (padrão: os testes ao redor, com `serveMessages()`
  e `post`; captura de log como `server/sources/watcher.test.ts:189-191`):
  1. `srv = await serveMessages()`; `vi.spyOn(srv.registry!, 'send').mockImplementation(() => { throw new Error('falha de teste') })`;
     `const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})`; `setQuiet(false)`; em `try/finally`
     (voltando `setQuiet(true)` e `warn.mockRestore()`): `post(srv, '/api/messages', { agentId: MAIN, text: 'segredo-da-conversa' })`
     → status 500, corpo `{ error: 'erro interno' }`; exatamente uma linha de `warn` contém `POST /api/messages` e
     `falha de teste` e nenhuma contém `segredo-da-conversa`; um segundo POST igual não gera linha nova (`warnOnce`).
  2. Igual, mas o `send` lança `JSON.parse('{"a":segredo-da-conversa}')` (um `SyntaxError` real): a linha contém
     `SyntaxError` e não contém `segredo-da-conversa`.
- `server/http/http.test.ts`, novo `it` perto de `:377` (padrão: `start(extra)` em `:30-79`, fechando com
  `env.close()` e `env.cleanup()`): `start({ sources: () => [{ label: '.claude', path: '/x', sessions: 0, ok: true }, { label: 'zc', provider: 'zeroclaw', path: '', sessions: 0, ok: false, error: 'fora' }] })`;
  `GET /api/health` → status 200, `ok: true`, `degraded: ['zeroclaw:zc']`; com todas `ok: true`, `degraded: []`.
- O teste existente `GET /api/agents/:id e /api/health` continua passando sem mudança (`toMatchObject`).

## Critérios de conclusão

- [ ] `grep -rn "logInternalError(res, err)" server --include=*.ts | wc -l` = `6`
- [ ] `grep -n "degraded" server/http/app.ts` encontra o campo; `ok: true` continua na rota
- [ ] 3 testes novos passam; `npm test` sai com 0
- [ ] `npm run typecheck` e `npm run i18n:check -- --strict` saem com 0
- [ ] `CHANGELOG.md` tem a linha em "Não lançado"; os quatro READMEs citam `degraded`
- [ ] `git status` só mostra arquivos da lista "Dentro"

## Condições de PARADA

- `res.req` não estiver tipado em `ServerResponse` (o `@types/node` do repositório é `^22.20.5`, que o tem); não
  troque a assinatura das seis `fail` para receber `req` sem relatar.
- Algum erro que chega a um `fail` puder carregar, na `message`, o token do World, uma senha (rota
  `/api/world/register` recebe senha) ou texto de conversa por um caminho além do `SyntaxError` (por exemplo uma
  classe de erro que monta a mensagem com o corpo): pare e relate a rota antes de registrar.
- O teste com `segredo-da-conversa` mostrar o texto no log.
- Mudar o `ok` ou o código HTTP do `/api/health` parecer necessário para algum teste.
- Qualquer mudança em `server/world/` além do import e da chamada no `fail`.

## Notas de manutenção

- Classe de erro nova que deva virar 4xx precisa entrar no `fail` da rota; senão vira 500 e passa a ser registrada.
- `warnOnce` não volta a registrar a mesma rota e motivo até o processo reiniciar; o caminho inclui ids, então ids
  diferentes geram linhas diferentes. Se o log crescer demais em produção, troque a chave por um caminho sem ids.
- `degraded` é só leitura para monitores; o painel do omp-tenant pode passar a exibi-lo (outro repositório, não
  planejado aqui). Gravar em disco sem um registro de erro não entra em `degraded`; adiado até existir esse registro.
- O ramo `headersSent` (resposta já começada) continua sem log; se aparecerem respostas cortadas sem explicação,
  registre ali também.
