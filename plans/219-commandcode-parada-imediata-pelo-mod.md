# Plano 219: Command Code: parar na hora com um Esc enviado pelo próprio mod

> **Executor**: siga passo a passo, rode cada verificação e pare nas condições de PARADA. Mexa só nos arquivos do escopo.
> Um checkout e um branch (`main`), sem worktree, stash, push, tag ou deploy. Outros executores trabalham ao mesmo tempo em
> outros arquivos: não reverta nem "conserte" o que não é seu. Commit só das suas linhas com o objeto `commit` do eval
> (`d = await commit.draft("self")`, `await d.commit("fix(commandcode): ...")`), nunca `git add`. O revisor cuida de
> `plans/README.md`, `CHANGELOG.md` e da suíte inteira.
>
> **Desvio (rode primeiro)**: `git diff --stat d161ac37..HEAD -- mod/habblaud-commandcode/habblaud.ts shared/commandcode-events.ts server/sources/commandcode/source.ts shared/types.ts server/model/office.ts`. Mudança que contradiga "Estado atual" = PARADA.

## Status
- **Prioridade**: P2 · **Esforço**: S · **Risco**: MED
- **Depende de**: 211 DONE; mesmo executor do 217
- **Categoria**: direction · **Planejado em**: `d161ac37`, 2026-12-24

## Por que importa
Hoje a parada só vale depois da etapa atual: um shell de dez minutos roda até o fim. A API de mods não tem abort, mas o `Esc` do TUI tem.

## Estado atual
Provado em 2026-12-24 no `cmd` 1.96.2 real (sessão descartável, modelo grátis), um `Esc` por `tmux send-keys`:

| Situação | Resultado |
|---|---|
| Modelo respondendo | `interrupted` em ~35 ms e `run_end` com `stopReason: interrupted` |
| Shell com processo filho | filho morto; `tool_completed`, `interrupted`, `run_end` em ~40 ms |
| Rascunho no campo, turno em andamento | interrompe na primeira tecla |
| Mensagem na fila | interrompe o turno; a mensagem da fila entra na conversa sem resposta própria |
| `ask_user_question` aberta | NÃO interrompe: recusa a pergunta e o agente continua |
| Ocioso ou recém-ocioso | nenhum efeito |
| Compactação longa | não testado |

- `process.pid` do mod = `#{pane_pid}`; `process.env.TMUX_PANE` = `%N`.
- `mod/habblaud-commandcode/habblaud.ts` `applyControl`: `if (control.stop) { if (cmd.isIdle()) return {... 'o agente já está parado'}; stopping = true; return { id, ok: true }; }`; `stopping` faz `shouldStopAfterTurn` devolver true e `beforeToolCall` bloquear; zera em `run_end`.
- A decisão de 2026-12-02 (`docs/commandcode-formato.md`) proíbe MENSAGENS por `send-keys` porque um `Enter` aprovou um comando. Continua valendo: só `Escape`, nunca texto nem `Enter`.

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
**Pode mudar** (e os testes vizinhos): `mod/habblaud-commandcode/habblaud.ts`, `shared/commandcode-events.ts`, `server/sources/commandcode/source.ts`, `shared/types.ts`, `server/model/office.ts`, `shared/locales/*.ts`.

**Fora**: Auxiliar, lançador, clientes (218), qualquer outra tecla.

## Passos
1. Função `interruptNow()` no mod, com `execFile` do Node (sem shell, prazo 2 s) injetável por `Deps`. Condições, todas: `TMUX` e `TMUX_PANE` (`/^%\d{1,9}$/`) no ambiente; `tmux display-message -p -t <pane> '#{pane_pid} #{pane_in_mode} #{pane_dead}'` devolve o próprio `process.pid`, `0` e `0`; e, conferido de novo logo antes de enviar, o mesmo turno em andamento, sem compactação, sem pedido de permissão e sem `ask_user_question` em execução.
2. `stop`: marca `stopping` (a parada após a etapa continua como garantia), confirma, e tenta `tmux send-keys -t <pane> Escape` UMA vez por turno. Falha ou condição não atendida: fica a parada após a etapa. Sem repetição.
3. Se uma pergunta interceptada (217) estiver aberta, o STOP a encerra pelo próprio mod, sem `Esc`.
4. O evento de sessão leva `stopNow?: true` quando o terminal foi conferido no início; a fonte publica `AgentInfo.stopNow?: true` (documentado em `shared/types.ts`); ausente nas demais sessões.

## Testes
Com `execFile` falso: envia uma vez; PID diferente, pane morto, modo de cópia, fora do tmux, pergunta, permissão, compactação, turno que acabou durante a conferência => nenhuma tecla; dois STOPs => uma tecla; os argumentos são exatamente `send-keys -t %N Escape`.

## Pronto quando
- [ ] `npm test -- server/test/commandcode-mod server/sources/commandcode shared/commandcode-events` passa.
- [ ] `grep -n "send-keys" -r mod scripts server --include=*.ts` só acha o `Escape` do mod e testes.
- [ ] Nenhum arquivo fora do escopo mudado por você.

## PARADA
- Precisar de outra tecla ou de mais de um `Esc`.
- Uma verificação falha duas vezes depois de uma correção razoável, ou a solução exige arquivo fora do escopo.

## Manutenção
Refazer a tabela a cada versão grande do CLI: o `Esc` é comportamento de tela, não API.
