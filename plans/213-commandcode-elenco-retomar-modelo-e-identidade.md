# Plano 213: Command Code no elenco: retomar pelo CLI certo, modelo na abertura, troca segura de sessão

> **Executor**: siga passo a passo, rode cada verificação e pare nas condições de PARADA. Mexa só nos arquivos do escopo.
> Um checkout e um branch (`main`), sem worktree, stash, push, tag ou deploy. Outros executores trabalham ao mesmo tempo em
> outros arquivos: não reverta nem "conserte" o que não é seu. Commit só das suas linhas com o objeto `commit` do eval
> (`d = await commit.draft("self")`, `await d.commit("fix(commandcode): ...")`), nunca `git add`. O revisor cuida de
> `plans/README.md`, `CHANGELOG.md` e da suíte inteira.
>
> **Desvio (rode primeiro)**: `git diff --stat d161ac37..HEAD -- server/cast/launcher.ts scripts/codex-bridge.ts shared/types.ts server/model/cast.ts server/model/office.ts (só `rememberCast`) server/sources/commandcode/settings.ts server/http/app.ts server/index.ts`. Mudança que contradiga "Estado atual" = PARADA.

## Status
- **Prioridade**: P1 · **Esforço**: L · **Risco**: MED
- **Depende de**: nenhum (usa nomes combinados com o 211)
- **Categoria**: bug · **Planejado em**: `d161ac37`, 2026-12-24

## Por que importa
"Continuar" de um personagem usado no Command Code roda `omp --resume` com um id que não é do omp. Falhas de abertura são genéricas. Não há como escolher o modelo ao abrir nem abrir conversa nova no mesmo contato, e o encerramento usa só o nome `hb-<cast>`, que é reutilizado.

## Estado atual
- `server/model/office.ts:1044` `rememberCast`: `last: { ...rest, [info.roomId]: info.sessionId }` sem o CLI. `CastMember.last?: Record<string, string>` em `shared/types.ts:38`; leitura em `server/model/cast.ts:28`.
- `server/cast/launcher.ts:58-104` `start()`: `[room, resume] = Object.entries(member.last ?? {}).at(-1)` e sempre monta job do omp.
- `launcher.ts:110-135` `startNew()`: com `runtime: 'commandcode'` recusa `model`, `account` e `cast` junto de `session`.
- `launcher.ts:~384-389`: sem confirmação em 60 s falha com "o auxiliar não confirmou a sessão" e enfileira `stop`.
- `scripts/codex-bridge.ts:480-536`: valida o job, `has-session`, `kill-session -t =hb-<cast>`, `new-session`. Abre com `/bin/sh -c 'cd "$0" && exec "$@"'`, então `#{pane_pid}` é o PID do `cmd` (medido).
- CLI: `-m <modelo>`, `--session <id>`, `--trust`, `--yolo`.
- O 211 entrega em `CommandCodeSource`: `terminalOf(agentId): {sessionId, pid, pane} | undefined` e a opção `onCatalog({models, nonZdrModels})`.
- `server/sources/commandcode/settings.ts`: `commandcode.json` com `{version: 1, zdr}`. Rota `GET/POST /api/cast/commandcode` em `server/http/app.ts:694` devolve `{zdr}`.
- O instalador grava `~/.commandcode/mods/habblaud.ts` com a marca `// @habblaud-managed-commandcode-mod` (`scripts/commandcode-install.ts`).

Convenções: TypeScript estrito, sem dependências novas; textos visíveis ao usuário por `tr('texto em PT')`, com tradução em
`shared/locales/{en,es,fr}.ts` (acrescente as suas chaves; outros também editam esses arquivos). Textos do mod (`mod/`) são
em português fixo, sem `tr`. Comentário só do porquê. Nunca leia `~/.commandcode/auth.json`. Testes com vitest ao lado do código.

## Comandos
| Propósito | Comando | Esperado |
|---|---|---|
| Testes | `npm test -- <arquivos>` | passam |
| Tipos | `npm run typecheck` | sai 0 (erro em arquivo de outro executor: relate, não corrija) |
| Traduções | `npm run i18n:check -- --strict` | sai 0 |

## Escopo
**Pode mudar** (e os testes vizinhos): `server/cast/launcher.ts`, `scripts/codex-bridge.ts`, `shared/types.ts`, `server/model/cast.ts`, `server/model/office.ts (só `rememberCast`)`, `server/sources/commandcode/settings.ts`, `server/http/app.ts`, `server/index.ts`, `shared/locales/*.ts`.

**Fora**: `mod/`, `source.ts`, `registry.ts` (211), clientes (214, 215), qualquer mudança no fluxo do omp e do ZeroClaw.

## Passos
1. **CLI da última conversa.** `CastMember.lastRuntime?: Record<string, 'commandcode'>` (sala => CLI; ausente = como hoje). `rememberCast` grava ou apaga junto com `last`; `cast.ts` lê, valida e descarta chaves sem par em `last`.
2. **Continuar.** Em `start()` com `mode: 'resume'` sem `session` e última sala do Command Code: job `runtime: 'commandcode'`, `cast: id`, `folder`, `resume`, `zdr`, `trust` (mesmas regras de `startNew`). Com `session` no corpo e `runtime: 'commandcode'`, idem. O id é validado por `COMMANDCODE_SESSION_ID`. Personagem sem `lastRuntime` segue no omp.
3. **`startNew` do Command Code** aceita `model` (string, `/^[A-Za-z0-9][\w./:-]{0,199}$/`, só sem `session`) e `cast` junto de `session`. O auxiliar valida de novo e passa `-m <modelo>`.
4. **Conversa nova no mesmo contato.** `POST /api/cast/new` com `{runtime:'commandcode', replace:'<agentId>', model?}`: o agente precisa ser `commandcode`, principal, com `cast` aberto por nós e ocioso (senão 409 com motivo). Um job `start` com `replace: {pid, pane}`: o auxiliar confere a identidade, encerra e abre com o mesmo `cast` e pasta. Se `terminalOf` não conhecer o terminal, 409.
5. **Identidade no encerramento.** Jobs `stop` do Command Code levam `pid`/`pane` quando conhecidos. O auxiliar compara com `tmux display-message -p -t <pane> '#{session_name} #{pane_id} #{pane_pid}'` e só age se os três batem; o alvo é o pane ou a sessão daquele pane. Não bateu => falha "a sessão mudou". Sem `pid` (mod antigo), comportamento atual. Jobs só do Command Code: omp intocado.
6. **Falha de abertura clara.** Antes de abrir, o auxiliar confere que o arquivo do mod existe em `~/.commandcode/mods/habblaud.ts` com a marca; senão falha "mod do Habblaud não instalado (npm run commandcode:install)" sem abrir nada. No prazo de 60 s do Command Code, em pasta sem `--trust`, a mensagem diz que o `cmd` pode estar esperando a confiança na pasta. Não amplie a confiança automática.
7. **Catálogo guardado.** `CommandCodeSettings` guarda `models` e `nonZdrModels` (≤1000 ids, ≤200 caracteres), sem perder `zdr`; arquivo antigo continua válido. `index.ts` liga `onCatalog` a ele e `terminalOf` ao lançador. `GET /api/cast/commandcode` devolve `{zdr, models, nonZdrModels}`; o `POST` responde igual.
8. **ZDR x modelo.** Abrir com `zdr` ligado e modelo em `nonZdrModels` => 422 "este modelo não aceita retenção zero: escolha outro ou desligue a ZDR".

## Testes
`launcher.test.ts`, `codex-bridge.test.ts`, `settings.test.ts`, `http.test.ts` e o teste do elenco: Continuar no CLI certo e omp inalterado; `cast.json` antigo; `cast`+`session`; modelo válido, inválido, começando por `-`; `replace` ocupado, de outro provedor e sem identidade; pane, PID ou nome diferente não mata nada; mod ausente; prazo com e sem confiança; ZDR x modelo.

## Pronto quando
- [ ] `npm test -- server/cast server/test/codex-bridge server/sources/commandcode/settings server/http/http.test.ts server/model` passa.
- [ ] Nenhum arquivo fora do escopo mudado por você.

## PARADA
- Alguma mudança exigir alterar argumentos do `omp`.
- Uma verificação falha duas vezes depois de uma correção razoável, ou a solução exige arquivo fora do escopo.

## Manutenção
O auxiliar e o servidor são publicados juntos; auxiliar antigo ignora `pid`/`pane`, o que equivale a hoje.
