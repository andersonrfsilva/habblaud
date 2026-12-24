# Plano 212: Command Code: falhas, erros, ferramentas e tarefas aparecem como são

> **Executor**: siga passo a passo, rode cada verificação e pare nas condições de PARADA. Mexa só nos arquivos do escopo.
> Um checkout e um branch (`main`), sem worktree, stash, push, tag ou deploy. Outros executores trabalham ao mesmo tempo em
> outros arquivos: não reverta nem "conserte" o que não é seu. Commit só das suas linhas com o objeto `commit` do eval
> (`d = await commit.draft("self")`, `await d.commit("fix(commandcode): ...")`), nunca `git add`. O revisor cuida de
> `plans/README.md`, `CHANGELOG.md` e da suíte inteira.
>
> **Desvio (rode primeiro)**: `git diff --stat d161ac37..HEAD -- server/sources/commandcode/parser.ts server/sources/commandcode/terminal.ts server/sources/session-summary.ts server/sources/commandcode/fixtures/ server/sources/commandcode/source.ts (só a linha `tasks:`)`. Mudança que contradiga "Estado atual" = PARADA.

## Status
- **Prioridade**: P1 · **Esforço**: M · **Risco**: MED
- **Depende de**: nenhum
- **Categoria**: bug · **Planejado em**: `d161ac37`, 2026-12-24

## Por que importa
Medido nas 23 conversas reais: 7 de 7 comandos de shell com falha aparecem como sucesso, 7 de 7 erros do CLI aparecem como mensagem do usuário, 190 de 450 ferramentas viram "Usando X" e 6 conversas terminam "trabalhando". A lista de tarefas é sempre vazia.

## Estado atual
- `server/sources/commandcode/parser.ts:86-88`: `commandCodeResultError` só reconhece `is_error === true` ou "Permission denied by the user.". No CLI real nenhum `tool_result` traz `is_error`; shell com falha começa com `Exit code: N` (N ≠ 0), às vezes `Exit code: 1 (No matches found)`. Ferramenta bloqueada começa com `Blocked: `; `web_fetch` com falha com `Error fetching `.
- `parser.ts:90-97`: `commandCodeTool` mapeia só `read_file`, `write_file`, `shell_command`.
- `parser.ts:196-198`: todo texto de `user` com `source !== 'tool'` vira título e abre turno. Erros do CLI são gravados como `role: "user"`, SEM `meta.source`, texto `Error: 400 This model has no zero-data-retention upstream...`, `Error: 403 ...`, `Error: 404 Model '...' not found...`. Mensagens de verdade trazem `meta.source` `user`, `followup` ou `steering`.
- `server/sources/commandcode/terminal.ts`: `if (block.type === 'text' && msg.source !== 'tool')` mostra o erro como `kind: 'user'`; a entrada `tool` leva o nome cru, então `EDIT_TOOLS` (`server/deliveries/deliveries.ts:35`: Edit, Write...) não casa.
- `parser.ts` trata `model_change` mas não `effort_change` (`{type, id, parentId, timestamp, effort}`).
- `server/sources/commandcode/source.ts:~311`: `tasks: [],`.
- Entradas reais: `edit_file` {file_path, old_string, new_string}; `grep` {pattern, path}; `glob` {pattern}; `read_directory` {path}; `web_search` {query}; `web_fetch` {url}; `task_create` {subject, description, activeForm}; `task_update` {taskId, status}; `activate_skill` {name}; `read_file` {file_path} ou {paths}; `shell_output`; `ask_user_question` {questions}; `agent` (subagente).
- `shared/activity.ts` `describeTool` e `server/sources/terminal.ts` `toolView` já descrevem `Edit`, `Grep`, `Glob`, `LS`, `WebSearch`, `WebFetch`, `TaskCreate`, `TaskUpdate`, `TaskList`, `TaskGet`, `BashOutput`, `KillShell`, `Agent`, `AskUserQuestion`. `TaskItem` em `shared/types.ts`: `{id, title, status, activeForm?, phase?}`.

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
**Pode mudar** (e os testes vizinhos): `server/sources/commandcode/parser.ts`, `server/sources/commandcode/terminal.ts`, `server/sources/session-summary.ts`, `server/sources/commandcode/fixtures/`, `server/sources/commandcode/source.ts (só a linha `tasks:`)`, `shared/locales/*.ts`.

**Fora**: `mod/`, `shared/commandcode-events.ts` e o resto da `source.ts` (211); `server/permissions/registry.ts` (usa `commandCodeTool`: preserve a assinatura); clientes.

## Passos
1. **Mapa de ferramentas.** Complete `commandCodeTool` com os nomes acima (`edit_file`→Edit, `read_directory`→LS, `shell_output`/`bash_output`/`task_output`→BashOutput, `kill_shell`→KillShell, `agent`→Agent, `ask_user_question`→AskUserQuestion, `todo_write`→TodoWrite, `run_command`→Bash, etc.). `activate_skill` ganha descrição pelo equivalente existente (`Skill`, se `describeTool` tiver). `read_file` com `paths` descreve o primeiro arquivo.
2. **Falhas.** `commandCodeResultError(block, text, tool?)`: para ferramentas de shell, `^Exit code: [1-9]\d*`; mas `Exit code: 1 (No matches found)` de busca NÃO é falha. Para qualquer ferramenta, `^Blocked: `. Para `web_fetch`, `^Error fetching `. Passe a ferramenta nos dois chamadores (o terminal precisa guardar `tool_use_id -> nome`).
3. **Erro do CLI.** Função única `commandCodeCliError(msg)`: `role === 'user'`, sem `source`, um bloco de texto `^Error: `; devolve o texto sem o rodapé (`Type "continue" to try again...` e `Trace ID`). O parser não o usa como título, cria atividade de erro e fecha o turno (`turnAt` indefinido, status idle). O terminal mostra numa entrada que não seja `user`: use o tipo que o terminal já usa para erros de turno do omp (`server/sources/omp/terminal.ts` ~262).
4. **Nome no terminal.** A entrada `tool` leva o nome mapeado, para edições terem diff e contarem nas entregas.
5. **`effort_change`** atualiza `effort` do ramo como `model_change` faz com o modelo.
6. **Tarefas.** `Branch.tasks?: TaskItem[]`, imutável por ramo. `task_create` cria pendente; o id real vem no `tool_result` (leia uma amostra de `~/.commandcode/projects/*/*.jsonl` só pela estrutura; sem id legível use a ordem 1, 2, 3...). `task_update` muda status, título; `deleted` remove. Na `source.ts`, `tasks: current?.tasks ?? []`. Preencha também o resumo da sessão (`session-summary.ts`) se ele tiver `tasks`.
7. **Amostra.** `fixtures/main-1.96.jsonl` anonimizada e inventada (nada copiado de conversa real) com cada caso acima.

## Testes
`parser.test.ts`, `terminal.test.ts`, `session-summary.test.ts`, `source.test.ts` (um caso de tarefas): cada linha dos passos 1-6, mais: mensagem real do usuário começando por `Error: ` com `source: 'user'` continua sendo do usuário; `Exit code: 0`; `Exit code: 1 (No matches found)`; bifurcação não mistura tarefas.

## Pronto quando
- [ ] `npm test -- server/sources/commandcode server/sources/session-summary server/permissions/commandcode server/deliveries` passa.
- [ ] Nenhum arquivo fora do escopo mudado por você.

## PARADA
- Erro do CLI passar a trazer `meta.source`.
- Uma verificação falha duas vezes depois de uma correção razoável, ou a solução exige arquivo fora do escopo.

## Manutenção
Nomes novos de ferramenta caem no rótulo genérico; o 216 lista os nomes conhecidos.
