# Plano 225: Command Code: os mesmos modos de envio e comandos `/` do omp

> **Executor**: siga passo a passo, rode cada verificação e pare nas condições de PARADA. Mexa só nos arquivos do escopo.
> Um checkout e um branch (`main`), sem worktree, stash, push, tag ou deploy. Outros executores trabalham ao mesmo tempo em
> outros arquivos: não reverta nem "conserte" o que não é seu. Commit só das suas linhas com o objeto `commit` do eval
> (`d = await commit.draft("self", repo="agentes/habblaud")`, `await d.commit("fix(commandcode): ...")`), nunca `git add`. O revisor
> cuida de `plans/README.md`, `CHANGELOG.md`, versão do app e da suíte inteira.
>
> **Desvio (rode primeiro)**: `git diff --stat 00fd7f8c..HEAD -- mod/habblaud-commandcode/ shared/commandcode-events.ts shared/types.ts server/messages/ server/http/app.ts server/commandcode/ server/sources/commandcode/source.ts server/sources/commandcode/live.ts server/model/office.ts client/src/ui/settings.ts client/src/ui/composer.ts client/src/ui/composer-model.ts client/src/ui/provider.ts server/test/commandcode-mod.test.ts server/README.md mod/README.md`. Mudança que contradiga "Estado atual" = PARADA.

## Status
- **Prioridade**: P1 · **Esforço**: M · **Risco**: MED
- **Depende de**: —
- **Categoria**: bug · **Planejado em**: `00fd7f8c`, 2026-12-24

## Por que importa
A caixa de texto do Command Code se comporta diferente da do omp: "Acrescentar agora" vira "Enfileirar" e a mensagem espera o turno inteiro; "Mudar direção" não
interrompe; `/` não oferece comandos.

## Estado atual
Provado em 2026-12-24 no `cmd` 1.96.2 real:
- `sendUserMessage(t, {deliverAs: 'steer'})` com ferramenta rodando: entra depois da ferramenta atual e o turno segue. É o `aside` do omp.
- `Esc` no pane, espera do `run_end` (~10 ms depois do `interrupted`) e `sendUserMessage(t)` já ocioso: novo turno começa com o texto. É o `steer` do omp.
- `sendUserMessage('/effort low')`, `/context` e `/model <id>`: o modelo chama a ferramenta `run_command`, e o comando roda no fim do turno (custa um turno curto). `/<skill>` roda nativo.
- `run_command` sem argumento de valor abre um seletor no terminal (`/model`, `/effort`); com valor, aplica direto.

No repositório: `server/messages/registry.ts` — `send` recusa `aside` (`ERR_COMMANDCODE_ASIDE`, ~l.397), `parseControl` recusa `slash` em `commandcode` (~l.238), `control` só aceita `slash` do omp
(~l.494), `canComplete` só omp (~l.375), `inbox` monta o item (~l.612). `server/messages/http.ts` `complete` (~l.89) espera a resposta da extensão. `server/http/app.ts` `/api/skills` (~l.1065) e as rotas de
completar e controle usam `ompLive.commandsOf`. Mod: `deliver`, `applyControl`, `switchModel`, `interruptNow`, `sendSkills` em `mod/habblaud-commandcode/habblaud.ts`; `skills.ts` lê as skills.
Web: `client/src/ui/settings.ts:187-205,354-361` só mostra o modo de envio com catálogo omp e diz que "Acrescentar agora" vale como "Enfileirar"; `client/src/ui/composer.ts:~212` esconde a dica genérica só para o omp;
`client/src/ui/provider.ts` `normalizeDeliverAs` troca `aside` por `followUp`.

## Contratos entre os planos 225 e 226 (fixos)
- **Modos de envio** (`POST /api/messages`, `deliverAs`) iguais aos do omp também em `commandcode`: `aside` = entra na próxima etapa sem parar o turno;
  `steer` = interrompe o que está rodando e vira o próximo pedido; `followUp` = espera o turno acabar.
- `AgentInfo.asideDelivery?: true` em todo `commandcode` principal: este servidor aceita `aside`. Ausente (servidor antigo) = o cliente manda `followUp` no lugar.
- **Comandos**: `GET /api/skills` devolve `commands: {name, description?}[]` também para `commandcode` (mesma trava de terminal do omp). Executar:
  `POST /api/messages/control {agentId, expectedSessionId, slash: "/nome args"}`. Completar argumento: `POST /api/messages/completions`, mesma forma do omp.
  Ausente = servidor ou mod antigo: só skills.

Convenções: TypeScript estrito, sem dependências novas; textos visíveis ao usuário por `tr('texto em PT')`, com tradução em
`shared/locales/{en,es,fr}.ts` (acrescente só as suas chaves; outros também editam esses arquivos). Textos do mod (`mod/`) são
em português fixo, sem `tr`. Comentário só do porquê. Nunca leia `~/.commandcode/auth.json`. Testes com vitest ao lado do código.
O servidor recusa (400) campo desconhecido em evento do mod: todo campo novo entra em `EVENT_FIELDS` e na validação.

## Comandos
| Propósito | Comando | Esperado |
|---|---|---|
| Testes | `npm test -- <arquivos>` | passam |
| Tipos | `npm run typecheck` | sai 0 (erro em arquivo de outro executor: relate, não corrija) |
| Traduções | `npm run i18n:check -- --strict` | sai 0 |

## Escopo
**Pode mudar** (e os testes vizinhos): `mod/habblaud-commandcode/`, `shared/commandcode-events.ts`, `shared/types.ts`, `server/messages/`, `server/http/app.ts`, `server/commandcode/`, `server/sources/commandcode/source.ts`, `server/sources/commandcode/live.ts`, `server/model/office.ts`, `client/src/ui/settings.ts`, `client/src/ui/composer.ts`, `client/src/ui/composer-model.ts`, `client/src/ui/provider.ts`, `server/test/commandcode-mod.test.ts`, `server/README.md`, `mod/README.md`, `shared/locales/*.ts`.

**Fora**: `android/` (226); `mod/habblaud-omp/`; auxiliar; `CHANGELOG.md`.

## Passos
1. **Fio com o mod, compatível com mods antigos já abertos** (eles recusam `aside`): na caixa de entrada, `aside` sai como `deliverAs: 'steer'`; `steer` sai como `deliverAs: 'steer'` mais `interrupt: true`, que o mod antigo ignora. A mensagem no registro guarda o modo pedido.
2. **Mod, `interrupt: true` com o agente ocupado**: se a parada imediata é segura (as mesmas condições de `interruptNow`, sem pergunta, permissão ou compactação), mande o `Esc`, espere o `run_end` (até 3 s) e envie já ocioso. Se não for segura, passar do prazo ou a sessão trocar no meio: `steer` nativo (ou falha por sessão trocada). Nunca perca nem duplique o texto. `interruptNow` hoje usa `escTurn` para um `Esc` por turno: preserve.
   Sem parada imediata disponível: `steer` nativo. Não marque `stopping`: o turno novo não pode nascer bloqueado.
3. **Servidor**: aceite `aside`, `asideDelivery: true`, remova `ERR_COMMANDCODE_ASIDE`.
4. **Comandos**: o mod manda `commands` no `skills_catalog`. Lista curada, com descrição em português: os que aplicam direto (`compact`, `model`, `effort`) e os do CLI com forma de uma linha úteis à distância. Extraia nomes de `dist/cli.mjs` do CLI instalado (procure `{key:"/compact"` e `Hc={INIT:"/init"`), e deixe fora os que só abrem seletor ou tela, os de conta (`login`, `logout`, `connect`), os que publicam conteúdo (`share`, `unshare`, `feedback`, `cloud`), os que encerram (`exit`, `quit`) e `plan`. Some os comandos próprios do usuário e do projeto se o CLI os ler de uma pasta (confira no bundle).
5. **Execução**: `slash` em `commandcode`, só ocioso, como no omp. `/compact` sem argumento, `/model <id>` e `/effort <nível>` usam os controles que já existem, com as mesmas validações (modelo fora da lista e ZDR); `/model` e `/effort` sem argumento são recusados com motivo claro. O resto vai por `sendUserMessage`.
6. **Completar**: em `commandcode`, o servidor responde na hora: `/model ` com os modelos da sessão (com o preço na descrição quando houver) e `/effort ` com os níveis; os outros, lista vazia. Filtre pelo que já foi digitado; mantenha limites e formato do omp.
7. **Web**: modo de envio visível se houver catálogo omp **ou** conta do Command Code; `aside` vale para os dois; textos corrigidos; a dica genérica some também no Command Code.
8. Atualize as linhas correspondentes de `server/README.md` e `mod/README.md`.

## Testes
Mod: `aside` com turno em andamento; `interrupt` seguro, com pergunta aberta, com prazo vencido, com troca de sessão, sem tmux, dois seguidos; comando direto, por mensagem e ocupado. Registro: fio dos três modos, idempotência mantida. HTTP: catálogo, completar e as recusas; omp inalterado. Web: visibilidade e textos.

## Pronto quando
- [ ] `npm test -- server/test/commandcode server/messages server/http server/sources/commandcode server/commandcode server/model client/src/ui` passa; typecheck e i18n saem 0.
- [ ] `HABBLAUD_COMMANDCODE_BIN=$HOME/.local/bin/command-code npm run commandcode:contract` sai 0.

## PARADA
- Não abra sessão real do `cmd`: a prova ao vivo é do revisor.
- Uma verificação falha duas vezes depois de uma correção razoável, ou a solução exige arquivo fora do escopo.

## Manutenção
Se o `cmd` mudar o efeito de `steer`, os modos deixam de equivaler: a prova ao vivo está descrita em "Estado atual".
