# Plano 175: um mod do Habblaud dentro do Command Code entrega mensagens, aplica controles e responde permissões, como a extensão do omp

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. Ao terminar, atualize a
> linha deste plano em `plans/README.md`, a menos que um revisor tenha dito que cuida do índice.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat ba12db79..HEAD -- server/messages/ server/permissions/ server/sources/commandcode/ server/commandcode/ server/http/app.ts mod/ scripts/commandcode-install.ts client/src/ui/provider.ts shared/types.ts shared/omp-events.ts`
> Base esperada: o branch `advisor/174-commandcode-zaplaud` (`ba12db79`), que já tem os planos 170–174. Qualquer
> mudança nesses caminhos: compare com os trechos de "Estado atual"; se não baterem, é PARADA.

## Status

- **Prioridade**: P1 · **Esforço**: L · **Risco**: MED (código do Habblaud roda dentro do processo do `cmd`; erro no
  mod não pode derrubar a sessão)
- **Depende de**: 170–174 (DONE, não mesclados; trabalhe empilhado sobre `advisor/174-commandcode-zaplaud`)
- **Categoria**: direction (recurso novo)
- **Planejado em**: commit `ba12db79`, 2026-12-02

## Por que isto importa

O dono quer o Command Code (CLI `cmd`, plano Go) tão funcional no Habblaud e no Zaplaud quanto o omp. Hoje
(planos 171–174) o escritório só **vê** as sessões e **abre** agentes novos. Mandar mensagens digitando no `tmux` foi
descartado no plano 170: um pedido de aprovação abriu entre a conferência da tela e o `send-keys`, e o `Enter` da
mensagem aprovou um comando de shell. O Command Code tem uma API de extensões ("mods") equivalente à do omp: um
arquivo TypeScript carregado dentro do CLI, com `sendUserMessage`, troca de modelo, resposta a pedidos de permissão e
eventos do agente. Um mod do Habblaud faz pelo Command Code o que `mod/habblaud-omp/habblaud.ts` faz pelo omp, sem
tocar no terminal.

## O que já foi provado (2026-12-02, `command-code` 1.93.6, modelo grátis, protótipo descartável)

Documentação oficial embarcada no pacote (leia antes de começar):
`~/.local/lib/node_modules/command-code/dist/bundled/mod-builder/` (`SKILL.md`, `reference/api.md`,
`reference/hooks-and-events.md`, `reference/ui.md`, `reference/packaging.md`, `examples/*.ts`). Se o pacote não
estiver lá: `npm pack command-code@1.93.6` em `/tmp` e leia `package/dist/bundled/mod-builder/`.

Provado com um mod de teste carregado por `command-code --mod <arquivo>` num `tmux`:

| Item | Resultado |
|---|---|
| Carga | `export default function (cmd) {…}`; o mod roda no Node do `cmd`, TypeScript sem build (jiti). Mods do usuário em `~/.commandcode/mods/*.ts` carregam em toda sessão, sem pergunta de confiança; mods de projeto exigem confiança na pasta |
| **Recarga automática** | O `cmd` vigia a pasta do mod e **recarrega o mod a cada arquivo gravado nela**. Um mod que grava na própria pasta entra em laço de recarga (visto: uma recarga por segundo). Cada recarga refaz a fábrica e dispara `onSessionStart({source:'reload'})`. O mod do Habblaud **nunca** grava na pasta dele |
| Id da sessão | `cmd.hooks({onSessionStart: ({source, sessionId}) => …})` traz `sessionId` (não documentado, presente). `source`: `startup`, `reload`; `/clear` dispara `onSessionEnd` e depois `onSessionStart` com o **id novo**. `/exit` dispara `onSessionEnd` e `session_shutdown`. `cmd.on('run_start', p)` traz `p.sessionId` |
| Mensagem com o agente parado | `cmd.sendUserMessage(texto)` inicia um turno na hora; o terminal mostra a mensagem como digitada; no `.jsonl` entra com `meta.source:"user"` |
| Mensagem com o agente ocupado | `cmd.sendUserMessage(texto, {deliverAs:'follow-up'})` espera o turno acabar e entra como próximo pedido (`meta.source:"followup"`). `'steer'` (padrão) entra depois do lote de ferramentas atual |
| **Mensagem com pedido de aprovação aberto no terminal** | Nada acontece com o diálogo; a mensagem espera na fila e entra depois. Este é o caso que o `tmux` errava |
| Permissão | `hooks.onPermissionRequest` pode ser `async` e esperar a resposta: enquanto espera, o terminal **não** mostra o diálogo (mostra o turno andando); `'allow'` executa, `undefined` devolve a decisão ao terminal (o diálogo aparece), `'deny'` recusa |
| Troca de modelo | `cmd.setModel('recursive/flint-v1.0:free')` vale na hora; o `.jsonl` ganha `{"type":"model_change","model":…}` |
| Parar | **Não existe `abort` na API.** `hooks.shouldStopAfterTurn` → `true` encerra no fim da rodada atual (no teste, 23 s depois do pedido, porque a rodada estava esperando o modelo). É "parar depois da etapa atual", não um Esc |
| Estado | `cmd.isIdle()` (falso de `run_start` a `run_end`), `cmd.getModel()`, `cmd.getEffort()`, `cmd.getContextUsage()` (`{tokens, contextWindow, percent}`, `null` até a 1ª chamada), `cmd.getSessionName()` |
| Timers | `cmd.clock.every(ms, fn)`; não seguram o processo e somem na recarga |

Não testado (verifique no passo indicado e trate como PARADA se falhar): `cmd.setEffort`, `cmd.sessions.compact()`,
`cmd.prompt.submit('/clear')` (abrir conversa nova), `fetch` de dentro do mod para `127.0.0.1`, `import` de
`../../shared/*.ts` de dentro do mod, `cmd.exec({command:'command-code', args:['--list-models']})`.

## Estado atual

- `mod/habblaud-omp/habblaud.ts` (1820 linhas) — o molde. Leia o cabeçalho (linhas 1–50): eventos com batimento de
  10 s para `/api/omp/events`, laço `POST /api/mod/inbox` → entrega → `POST /api/mod/inbox/ack`, permissões em modo de
  decisão, `ask`, modelos liberados, bate-papo paralelo, elenco. Funções a espelhar: `deliver`/`deliverOne`
  (~1283–1305), `applyControl` (~1316–1336), `sendAck` (~1343–1352), `inboxRound` (~1355+), a fila de eventos e o
  `request` com prazo de 2 s.
- `server/messages/registry.ts` (no branch 174):
  - `inbox()` (~505–515) só acha agentes `provider === undefined | 'claude' | 'omp'`:
    ```ts
    .find((a) => a.kind === 'main' && (a.provider === undefined || a.provider === 'claude' || a.provider === 'omp') &&
      a.sessionId === session && (!account || a.account === account) && present(a));
    ```
    (o plano 171 tirou o `commandcode` dali de propósito: sem mod, ninguém podia responder por ele.)
  - `canMessage` (~329–336): para provedores sem caso próprio, vale a presença vista pelo inbox (`this.seen`, prazo
    `presenceMs`).
  - `send` (~350–367): `deliverAs` só para `omp`/`zeroclaw`; `entry.msg.deliverAs = deliverAs ?? 'followUp'` para eles.
  - `control()` (~415–450): só `omp` (e `zeroclaw` parcial) trocam modelo/raciocínio/comando/parar/retomar;
    `parseControl` (~212–240) valida `model`, `thinking` (`OMP_THINKING_LEVELS`), `command` (`OMP_COMMANDS`), `stop`,
    `resume` (`OMP_SESSION_ID`).
- `server/permissions/registry.ts` — `:181` `provider === 'codex' || provider === 'omp'` e `:297`, `:413`, `:622`
  tratam o pedido do omp (rota `POST /api/permissions`, decisão em `POST /api/permissions/:id/decision`).
- `server/sources/commandcode/source.ts` (planos 171–173) — lê os arquivos e aplica os eventos dos hooks de shell
  (`applyHookEvent`, rota `POST /api/commandcode/events` em `server/commandcode/http.ts`, trava local em
  `server/http/app.ts`). Presença por `mtime` + hooks, com volta a ocioso depois de 2 min sem hook.
- `mod/habblaud-commandcode/hook.mjs` + `scripts/commandcode-install.ts` (plano 172) — hooks de shell em
  `~/.commandcode/settings.json`. **Este plano os substitui pelo mod.**
- `client/src/ui/provider.ts:13-31` — `runtimeAllowsMessages`, `runtimeAllowsControl`, `runtimeAllowsDeliveryModes`,
  `runtimeAllowsOmpTools`, `runtimeAllowsContext`: hoje todas falsas para `commandcode`.
- `scripts/codex-bridge.ts` (plano 173) abre o `cmd` no `tmux` com `CMD_ZDR=1`.

Convenções (de `AGENTS.md`/`CONTRIBUTING.md`): texto visível em `tr()` com `shared/locales/{en,es,fr}.ts`
(`npm run i18n:check -- --strict`); `CHANGELOG.md` em "Não lançado"; servidor sem dependências novas; textos que vão ao
modelo ou ao terminal do `cmd` em português fixo (o mod roda fora do Habblaud, sem `tr()`), como faz o mod do omp.

## Comandos

| Propósito | Comando | Esperado |
|---|---|---|
| Tipos | `npm run typecheck` | sai 0 |
| Testes do recurso | `npm test -- commandcode server/messages server/permissions client/src/ui/provider` | passam |
| Tudo | `npm test` | passa |
| Traduções | `npm run i18n:check -- --strict` | sai 0 |
| Mod isolado (teste real, só no passo 9) | `command-code -m stealth/glyph-cluster:free --mod <worktree>/mod/habblaud-commandcode/habblaud.ts` num `tmux`, numa pasta descartável | ver passo 9 |

## Escopo

**Pode mudar/criar**: `mod/habblaud-commandcode/` (novo `habblaud.ts`; apagar `hook.mjs`), `mod/README.md`,
`shared/commandcode-events.ts` (novo, no molde de `shared/omp-events.ts`), `server/commandcode/http.ts`,
`server/sources/commandcode/source.ts` e `live.ts`, `server/messages/registry.ts`, `server/permissions/registry.ts`,
`server/http/app.ts`, `server/index.ts`, `scripts/commandcode-install.ts`, `package.json` (só os scripts
`commandcode:*`), `client/src/ui/provider.ts` e a gaveta/compositor que ler essas funções, os testes de cada um,
`shared/locales/*`, `CHANGELOG.md`, `server/README.md`.

**Fora do escopo**: `android/`, `zaplaud-rs/` (plano 176); `shared/world/`, `server/world/`; o mod do omp; o
bate-papo paralelo (aside) e a ferramenta de perguntas (`ask`) do omp — anote como pendência; `--yolo` em qualquer
lugar; gravar em `~/.commandcode/settings.json` hooks de shell.

## Git

`git worktree add /tmp/habblaud-175 -b advisor/175-commandcode-mod advisor/174-commandcode-zaplaud`, `npm ci`.
Commits `feat(commandcode): …` por passo. Sem push.

## Passos

### Passo 1: provar o que falta, antes de escrever o mod

Numa pasta descartável (`/tmp/cc-175`, `git init`, um arquivo inventado), com um mod de teste em **outra** pasta
(`/tmp/cc-175-mod/teste.ts`; lembre da recarga automática), rode `command-code -m stealth/glyph-cluster:free --mod
/tmp/cc-175-mod/teste.ts` num `tmux` e confirme, registrando num arquivo fora da pasta do mod:
1. `import` relativo de um `.ts` fora da pasta do mod (ex.: `/tmp/cc-175-lib/x.ts`) funciona — é o que permite o mod
   importar `../../shared/*.ts` do Habblaud;
2. `fetch('http://127.0.0.1:<porta>/…')` de dentro do mod funciona (suba um `node -e` que só responde 200);
3. `cmd.setEffort('low')` muda `cmd.getEffort()`;
4. `cmd.sessions.compact()` compacta (o `.jsonl` ganha `type:"compaction"`);
5. `cmd.prompt.submit('/clear')` abre conversa nova (`onSessionStart` com id novo) — se não abrir, anote: o comando
   "nova conversa" fica fora;
6. `cmd.exec({command:'command-code', args:['--list-models']})` devolve a lista (linhas `id   descrição` sob títulos
   de grupo; o modelo grátis traz `:free` no id).
Use só modelos grátis. Apague as pastas e as sessões de teste (`~/.commandcode/projects/tmp-cc-175*`) ao terminar.

**Verificar**: anote no relato o resultado de cada item. Itens 1 ou 2 falharam: PARADA. Itens 3–6 falharam: retire o
recurso correspondente dos passos seguintes e anote.

### Passo 2: o protocolo

Crie `shared/commandcode-events.ts` no molde de `shared/omp-events.ts`: `CommandCodeEvent` com `event`
(`session_start`, `session_end`, `run_start`, `run_end`, `tool_running`, `tool_done`, `permission_requested`,
`permission_resolved`, `heartbeat`), `sessionId` (UUID), `sessionFile?`, `cwd?`, `cast?`, `model?`, `effort?`,
`context?` (`ContextUsage`), `tool?` (`{id, name, input}` com textos cortados), `models?` (lista do passo 1 item 6,
só no `session_start`), `at`. Constantes: `COMMANDCODE_HEARTBEAT_MS = 10_000`, `COMMANDCODE_SESSION_ID` (o regex que
o plano 173 já usa — reexporte, não duplique).

**Verificar**: `npm run typecheck` → sai 0.

### Passo 3: a rota de eventos aceita o mod

Em `server/commandcode/http.ts`, `POST /api/commandcode/events` passa a aceitar **só** `CommandCodeEvent` (valide cada
campo; desconhecido ⇒ 400). A fonte (`source.ts`) troca `applyHookEvent` por `applyModEvent`:
- presença: `session_start`/`heartbeat` marcam viva; sem evento por 30 s ⇒ encerrada (o mesmo prazo do omp);
  `session_end` ⇒ sai na hora; sem mod nenhum, continua a presença por arquivo do plano 171;
- `run_start` ⇒ trabalhando; `run_end` ⇒ ocioso (acaba com a volta a ocioso de 2 min do plano 172, que existia porque os
  hooks de shell não avisavam recusa nem interrupção; o `run_end` avisa);
- ferramentas, modelo, raciocínio, uso de contexto, elenco (`cast`), lista de modelos.
Mantenha a trava local da rota. Apague o que era só dos hooks de shell.

**Verificar**: `npm test -- server/commandcode server/sources/commandcode` → passa, com casos: evento inválido ⇒ 400;
`session_start` faz entrar; `run_start`/`run_end`; `heartbeat` ausente por 30 s ⇒ sai; `session_end` ⇒ sai;
`/clear` (fim + início com id novo) ⇒ o agente troca de sessão sem duplicar.

### Passo 4: mensagens

Em `server/messages/registry.ts`:
- `inbox()` aceita `provider === 'commandcode'` (desfaz a exclusão do 171; atualize o teste que travava a exclusão);
- `send`: `deliverAs` aceito para `commandcode` com `steer` e `followUp` (recuse `aside` com texto claro); padrão
  `followUp`, como o omp;
- `unavailableReason` do Command Code: `tr('a sessão do Command Code não está com o mod do Habblaud conectado (npm run commandcode:install)')`.

**Verificar**: `npm test -- server/messages` → passa, com casos: inbox de sessão commandcode entrega e marca presença;
`aside` para commandcode ⇒ 400; sem inbox recente ⇒ não recebe, com o texto acima.

### Passo 5: controles

Em `server/messages/registry.ts` (`control`/`parseControl`), aceite para `commandcode`: `stop`, `model` (validado
contra a lista de modelos que o mod mandou; sem lista ⇒ recuse), `thinking` (os níveis que `cmd.setEffort` aceita,
registrados no passo 1; se forem diferentes dos do omp, crie a lista própria em `shared/commandcode-events.ts`),
`command` só `new` (se o passo 1 item 5 passou) e `compact` (se o item 4 passou). `resume` fica fora (recuse com
texto claro). Tudo segue pela mesma fila do inbox (o mod aplica e confirma).

**Verificar**: `npm test -- server/messages` → passa, com um caso por controle aceito e um por recusado.

### Passo 6: permissões

Em `server/permissions/registry.ts`, aceite `provider: 'commandcode'` onde hoje aceita `omp` (registro, decisão,
retirada `{behavior:'terminal'}`, busca do agente principal pela sessão). O texto das ferramentas segue os nomes do
Command Code (`write_file`, `read_file`, `shell_command`, `edit_file`…; mapeie com a mesma função que o parser do 171
usa para atividades).

**Verificar**: `npm test -- server/permissions` → passa, com casos: pedido commandcode registrado e decidido;
retirado pelo terminal; sessão desconhecida ⇒ recusado.

### Passo 7: o mod

Crie `mod/habblaud-commandcode/habblaud.ts` (Node puro + `fetch`, sem dependências; pode importar `../../shared/*.ts`
se o passo 1 provou). Comportamento, espelhando o mod do omp:
1. **Nunca grava na própria pasta** e nunca derruba o `cmd`: todo erro é engolido (com `HABBLAUD_HOOK_DEBUG=1`,
   escreve no stderr). Porta: `HABBLAUD_PORT` › `~/.habblaud/commandcode-mod.json {"port"}` › 4747. Só `127.0.0.1`.
   Prazo de 2 s por pedido; eventos numa fila, um de cada vez, sem acumular com o Habblaud fora do ar.
2. Eventos: `onSessionStart` (guarde o `sessionId`; ignore `source:'reload'` para não duplicar, mas mande um
   `heartbeat` na hora), `onSessionEnd`, `run_start`/`run_end`, `tool_running`/`tool_completed`/`tool_errored`, e
   `heartbeat` a cada 10 s com `isIdle`, modelo, raciocínio e uso de contexto. `cast` = `HABBLAUD_CAST` do ambiente.
   Lista de modelos (passo 1 item 6) só no início, cacheada.
3. Inbox: a cada 2 s parado, 5 s ocupado, 30 s com o Habblaud fora do ar ou 403: `POST /api/mod/inbox {session}`;
   entrega na ordem; mensagem com o agente parado ⇒ `cmd.sendUserMessage(texto)`; ocupado ⇒
   `cmd.sendUserMessage(texto, {deliverAs: m.deliverAs === 'steer' ? 'steer' : 'follow-up'})`; item de outra sessão
   ⇒ falha `'a conversa mudou antes da entrega'`; `POST /api/mod/inbox/ack` com a mesma repetição do omp.
4. Controles: `stop` ⇒ liga uma marca que faz `shouldStopAfterTurn` devolver `true` **e** `beforeToolCall` devolver
   `{block: true, terminate: true, additionalContext: 'Interrompido pelo usuário no Habblaud.'}` até o `run_end`
   (assim as ferramentas que faltam não rodam); agente parado ⇒ falha `'o agente já está parado'`. `model` ⇒
   `cmd.setModel`; `thinking` ⇒ `cmd.setEffort`; `new` ⇒ `cmd.prompt.submit('/clear')`; `compact` ⇒
   `cmd.sessions.compact()`.
5. Permissões, só com `HABBLAUD_COMMANDCODE_PERMISSOES=1` no ambiente do `cmd` (como o omp): em
   `onPermissionRequest`, se `isSafetyPrompt` ⇒ `undefined` (o `cmd` ignora `allow` nesses casos; a pessoa decide no
   terminal). Senão registra `POST /api/permissions` (`provider: 'commandcode'`) e espera a decisão até
   `HABBLAUD_COMMANDCODE_PERMISSAO_MS` (padrão 120 000). Sem resposta, Habblaud fora do ar ou "responder no terminal"
   ⇒ retira o pedido (`{behavior:'terminal'}`) e devolve `undefined`: o diálogo aparece no terminal. Recusa ⇒ `'deny'`.
   Não use `cmd.ui.confirm` em paralelo (não testado).

**Verificar**: `npm test -- server/test/commandcode-mod` → passa, com testes novos em
`server/test/commandcode-mod.test.ts` que carregam o mod com um `cmd` falso (objeto com `on`, `hooks`,
`sendUserMessage`, `isIdle`, `clock`, `setModel`, `setEffort`, `getModel`…) e um servidor HTTP de teste: entrega
parado/ocupado; sessão trocada; Habblaud fora do ar não lança; `stop` liga `shouldStopAfterTurn` e bloqueia a
próxima ferramenta; permissão aceita, recusada, sem resposta (devolve `undefined`), `isSafetyPrompt`.

### Passo 8: instalador e limpeza dos hooks de shell

`scripts/commandcode-install.ts` passa a: gravar `~/.commandcode/mods/habblaud.ts` com uma linha que reexporta
`<repo>/mod/habblaud-commandcode/habblaud.ts` (como `scripts/omp-install.ts` faz; leia-o), gravar a porta em
`~/.habblaud/commandcode-mod.json`, e **remover** os grupos de hooks de shell do Habblaud de
`~/.commandcode/settings.json` se existirem (com backup). `uninstall` apaga o arquivo do mod e só ele. `status` diz se
o arquivo existe e aponta para este repo. Apague `mod/habblaud-commandcode/hook.mjs` e os testes dele.

**Verificar**: `npm test -- server/test/commandcode-install` → passa (HOME temporário): instala, não duplica,
remove hooks de shell antigos preservando os de terceiros, `uninstall` só tira o arquivo do Habblaud.

### Passo 9: página e prova real

`client/src/ui/provider.ts`: `runtimeAllowsMessages`, `runtimeAllowsControl` e `runtimeAllowsDeliveryModes` aceitam
`commandcode` (sem `aside`); `runtimeAllowsContext` aceita; `runtimeAllowsOmpTools` não. Ajuste a gaveta para mostrar
só os controles aceitos no passo 5 e o "parar" com o texto `tr('Parar depois da etapa atual')`.

Prova real, numa pasta descartável e só com modelo grátis: suba o servidor da worktree numa porta livre
(`HABBLAUD_PORT=<porta> npm start` ou o script de desenvolvimento do `package.json`), abra o `cmd` com
`HABBLAUD_PORT=<porta> command-code -m stealth/glyph-cluster:free --mod <worktree>/mod/habblaud-commandcode/habblaud.ts`
num `tmux`, e pela API (`curl` com as rotas de `/api/messages` e `/api/messages/control`, a autenticação local que os
testes de `server/http` usam):
1. mensagem com o agente parado ⇒ resposta no `.jsonl`;
2. mensagem com um pedido de aprovação aberto no terminal ⇒ o diálogo continua, a mensagem entra depois;
3. troca de modelo entre os dois grátis ⇒ `model_change` no `.jsonl`;
4. `stop` durante uma tarefa com várias ferramentas ⇒ `run_end` sem rodar as ferramentas seguintes;
5. com `HABBLAUD_COMMANDCODE_PERMISSOES=1`: permissão aprovada pela API ⇒ a ferramenta roda sem diálogo no terminal.
Encerre tudo e apague as pastas e sessões de teste.

**Verificar**: o relato traz, para cada item, o comando usado e a evidência (linha do `.jsonl` ou tela capturada).

### Passo 10: documentação e fechamento

`CHANGELOG.md` (Não lançado): o Command Code recebe mensagens, troca de modelo e raciocínio, para depois da etapa
atual e pede permissões pelo escritório, com `npm run commandcode:install`. `server/README.md` e `mod/README.md`: o
mod, as variáveis, a recarga automática, o "parar depois da etapa atual" e o que ficou fora (aside, `ask`, retomar).

**Verificar**: `npm run typecheck && npm run i18n:check -- --strict && npm test` → tudo sai 0.

## Critérios de pronto

- [ ] `npm run typecheck`, `npm run i18n:check -- --strict` e `npm test` saem 0
- [ ] `test -f mod/habblaud-commandcode/hook.mjs` → falso; `grep -rn "hook.mjs" scripts server mod` → nada do Command Code
- [ ] `grep -n "writeFile\|appendFile" mod/habblaud-commandcode/habblaud.ts` → nada que escreva na pasta do mod
- [ ] `grep -rn "yolo" mod/habblaud-commandcode scripts/commandcode-install.ts` → nada
- [ ] Prova real do passo 9 com os 5 itens no relato
- [ ] Nenhuma mudança em `android/`, `zaplaud-rs/`, `shared/world/`, `server/world/`, `mod/habblaud-omp/`
- [ ] Linha do 175 em `plans/README.md`

## Condições de PARADA

- Passo 1 itens 1 ou 2 falham (o mod não alcança o servidor ou não importa os módulos compartilhados) — relate antes
  de duplicar código.
- `sendUserMessage` com pedido de aprovação aberto mexe no diálogo (contradiz o que foi provado).
- O mod precisaria ler `~/.commandcode/auth.json` ou credenciais.
- O `cmd` instalado é de versão diferente de 1.93.x e a API de mods mudou (compare `reference/api.md`).
- Uma verificação falha duas vezes depois de uma tentativa razoável.

## Notas de manutenção

- A API de mods é marcada **experimental** pela Command Code. Fixe a versão testada no `server/README.md` e refaça o
  passo 9 a cada atualização grande do `cmd`.
- Parar é "depois da etapa atual" até a API ganhar um `abort`; se ganhar, troque e apague as marcas de
  `shouldStopAfterTurn`/`beforeToolCall`.
- Pendências: bate-papo paralelo (dá para fazer com `cmd.model.complete`, sem streaming), cartão de perguntas, retomar
  outra sessão, modelos liberados por variável.
