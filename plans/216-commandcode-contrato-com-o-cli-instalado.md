# Plano 216: Command Code: verificação do contrato com o CLI instalado

> **Executor**: siga passo a passo, rode cada verificação e pare nas condições de PARADA. Mexa só nos arquivos do escopo.
> Um checkout e um branch (`main`), sem worktree, stash, push, tag ou deploy. Outros executores trabalham ao mesmo tempo em
> outros arquivos: não reverta nem "conserte" o que não é seu. Commit só das suas linhas com o objeto `commit` do eval
> (`d = await commit.draft("self")`, `await d.commit("fix(commandcode): ...")`), nunca `git add`. O revisor cuida de
> `plans/README.md`, `CHANGELOG.md` e da suíte inteira.
>
> **Desvio (rode primeiro)**: `git diff --stat d161ac37..HEAD -- scripts/commandcode-contract.ts server/test/commandcode-contract.test.ts package.json server/sources/commandcode/fixtures/`. Mudança que contradiga "Estado atual" = PARADA.

## Status
- **Prioridade**: P1 · **Esforço**: M · **Risco**: LOW
- **Depende de**: nenhum
- **Categoria**: tests · **Planejado em**: `d161ac37`, 2026-12-24

## Por que importa
O mod usa uma API experimental declarada à mão e testada contra um `cmd` falso. O CLI se atualiza sozinho: durante a auditoria, um 1.96.2 baixou o 1.100.3 em segundo plano. Uma mudança de nome hoje passa em todos os testes.

## Estado atual
- `mod/habblaud-commandcode/habblaud.ts` `CmdApi`: `cwd, hooks, on, sendUserMessage, isIdle, setModel, setEffort, getModel, getEffort, getContextUsage, exec, sessions.compact, clock.every/after`. O 217 usa também `model.complete`.
- Hooks usados: `onSessionStart, onSessionEnd, shouldStopAfterTurn, beforeToolCall, onPermissionRequest`. Eventos: `run_start, run_end, run_error, interrupted, tool_queued, tool_running, tool_completed, tool_errored, tool_denied, tool_hook_blocked, text_delta, subagent_start, subagent_progress, subagent_stop, compaction_start, compaction_done`.
- O pacote não traz tipos. O bundle fica em `<prefixo>/lib/node_modules/command-code/dist/cli.mjs` (o binário `~/.local/bin/command-code` é link para `dist/index.mjs`).
- `bwrap` existe no host. `command-code --list-models` roda sem conta dentro de `bwrap --ro-bind / / --dev /dev --proc /proc --tmpfs /tmp --tmpfs $HOME/.commandcode --setenv HOME /tmp --unshare-pid`.
- Scripts do projeto rodam com `tsx` (`package.json`, padrão `commandcode:install`). `parseCommandCodeModels` está em `shared/commandcode-events.ts`.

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
**Pode mudar** (e os testes vizinhos): `scripts/commandcode-contract.ts`, `server/test/commandcode-contract.test.ts`, `package.json`, `server/sources/commandcode/fixtures/`, `shared/locales/*.ts`.

**Fora**: `mod/`, CI (desligado), instalar ou atualizar o CLI, usar conta ou modelo.

## Passos
1. `npm run commandcode:contract`: acha o CLI (`HABBLAUD_COMMANDCODE_BIN` ou PATH), mostra a versão e confere, sem conta nem inferência: (a) `--list-models` no `bwrap` com casa vazia passa por `parseCommandCodeModels` e dá ≥ 1 modelo; (b) os métodos da API: tente carregar um mod de sonda no mesmo isolamento; se o CLI não carregar mods sem conta, confira os nomes no bundle; (c) hooks e eventos usados existem no bundle como texto entre aspas ou propriedade; (d) `beforeToolCall` ainda aceita `result`. Diga na saída qual parte foi executada e qual só lida.
2. Sai 0/1 com a lista do que falta; sem CLI ou sem `bwrap`, sai 2 com motivo. Nunca escreve fora de um diretório temporário próprio, que apaga.
3. A função pura de comparação recebe texto e listas e é testada com amostras pequenas; a suíte normal não depende do CLI.
4. Fixtures sem uso em `server/sources/commandcode/fixtures/`: apague `headless.ndjson`, `resume.ndjson`, `concurrent.ndjson`, `hooks/` e `screens/` SÓ se nenhum `.ts` e nem `docs/commandcode-formato.md` os citar; citados ficam.

## Testes
`server/test/commandcode-contract.test.ts`: tudo presente; evento ausente; método ausente; lista de modelos vazia.

## Pronto quando
- [ ] `npm test -- server/test/commandcode-contract` passa.
- [ ] `npm run commandcode:contract` sai 0 no host (ou lista uma quebra real: relate, é achado).
- [ ] `~/.commandcode` sem arquivos novos depois da execução.
- [ ] Nenhum arquivo fora do escopo mudado por você.

## PARADA
- A sonda exigir credencial.
- Uma verificação falha duas vezes depois de uma correção razoável, ou a solução exige arquivo fora do escopo.

## Manutenção
Rodar antes de cada release que toque o mod e depois de cada atualização do CLI.
