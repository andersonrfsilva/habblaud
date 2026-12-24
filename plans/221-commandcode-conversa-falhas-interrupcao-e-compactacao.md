# Plano 221: Command Code: falha e interrupção fora das entregas, compactação visível

> **Executor**: siga passo a passo, rode cada verificação e pare nas condições de PARADA. Mexa só nos arquivos do escopo.
> Um checkout e um branch (`main`), sem worktree, stash, push, tag ou deploy. Outros executores trabalham ao mesmo tempo em
> outros arquivos: não reverta nem "conserte" o que não é seu. Commit só das suas linhas com o objeto `commit` do eval
> (`d = await commit.draft("self", repo="agentes/habblaud")`, `await d.commit("fix(commandcode): ...")`), nunca `git add`. O revisor
> cuida de `plans/README.md`, `CHANGELOG.md`, versão do app e da suíte inteira.
>
> **Desvio (rode primeiro)**: `git diff --stat f3a9634e..HEAD -- server/sources/commandcode/terminal.ts server/sources/commandcode/parser.ts server/deliveries/deliveries.ts`. Mudança que contradiga "Estado atual" = PARADA.

## Status
- **Prioridade**: P1 · **Esforço**: S · **Risco**: LOW
- **Depende de**: contrato do 220
- **Categoria**: bug · **Planejado em**: `f3a9634e`, 2026-12-24

## Por que importa
Um turno que falhou ou foi interrompido pode aparecer em Entregas como concluído, e a compactação automática encolhe o contexto sem explicação.

## Estado atual
- `server/sources/commandcode/terminal.ts:25-28`: erro do CLI sai com id `${msg.id}:0`.
- `server/deliveries/deliveries.ts:~262`: só invalida a resposta parcial com id de sistema que case `/:(err|int)$/`.
- `server/sources/omp/terminal.ts:182-183` mostra "Conversa compactada" (`${id}:c`); `:260-264` usa `:err` e `:int` com "Interrompido pelo usuário".
- O `cmd` grava a compactação como linha própria (`appendCompaction` no CLI): `{"type":"compaction","id","parentId","timestamp","firstKeptEntryId","tokensBefore",…}`. Não há amostra real no disco: seja tolerante a campos.
- `parser.ts:~178` já encadeia linhas que não são `message` pelo `parentId`.

## Contratos entre os planos 220 a 224 (fixos)
- **Instruções do personagem**: o auxiliar passa `HABBLAUD_INSTRUCTIONS_FILE=<caminho absoluto>` no ambiente do `cmd`; vazio = sem instruções.
- **Skills**: `AgentInfo.skillsAvailable: true` também para `commandcode` principal; `GET /api/skills?agent=&expectedSessionId=` responde
  `{sessionId, skills}` (sem `commands`). A mensagem segue com `Use skill://nome` como no omp; o mod ensina o modelo a ler isso.
- **Fila**: `AgentInfo.queuedMessages?: {id: string; text: string}[]`, só `commandcode`. Ausente = mod antigo; `[]` = fila vazia.
  `id` é o id da mensagem devolvido por `POST /api/messages`.
- **Interrupção**: o mod grava na conversa a linha `{"type":"custom","customType":"habblaud-notice","data":{"kind":"interrupted"}}`.
- **Raciocínio**: `thinking` ausente em `commandcode` = nível padrão do modelo (o CLI não informa qual é).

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
**Pode mudar** (e os testes vizinhos): `server/sources/commandcode/terminal.ts`, `server/sources/commandcode/parser.ts`, `server/deliveries/deliveries.ts`, `shared/locales/*.ts`.

**Fora**: Mod, eventos e fonte (220); `server/sources/omp/`; clientes.

## Passos
1. Erro do CLI passa a `${msg.id}:err`.
2. Linha `custom` com `customType: "habblaud-notice"` e `data.kind: "interrupted"`: entrada de sistema `${id}:int`, nível `warn`, "Interrompido pelo usuário".
3. Linha `compaction`: entrada de sistema `${id}:c`, "Conversa compactada". Confira que o contexto derivado do arquivo não fica com o valor anterior depois dela.
4. `enter_plan_mode`, `exit_plan_mode` e `plan_review` com rótulo legível, no vocabulário que `toolView` já conhece (Claude: `EnterPlanMode`/`ExitPlanMode`), mostrando o plano da entrada.
5. Se `deliveries.ts` já tratar tudo pelo id, não o mude.

## Testes
Parser do terminal para os três tipos de linha; `parseTurns` com turno que falhou e turno interrompido depois de texto e ferramenta, que não podem virar entrega; mensagem seguinte cujo `parentId` é a linha `custom` ou `compaction` mantém estatísticas e tarefas.

## Pronto quando
- [ ] `npm test -- server/sources/commandcode server/deliveries server/sources/search` passa; typecheck e i18n saem 0.

## PARADA
- Mudar o id do erro quebrar deduplicação ou posição de leitura em outro consumidor: liste os consumidores e relate.
- Uma verificação falha duas vezes depois de uma correção razoável, ou a solução exige arquivo fora do escopo.

## Manutenção
Se o `cmd` mudar o nome da linha, a compactação some da conversa sem erro.
