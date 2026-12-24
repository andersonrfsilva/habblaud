# Plano 224: Zaplaud: skills, documentar para encerrar, fila real e ajustes no Command Code

> **Executor**: siga passo a passo, rode cada verificação e pare nas condições de PARADA. Mexa só nos arquivos do escopo.
> Um checkout e um branch (`main`), sem worktree, stash, push, tag ou deploy. Outros executores trabalham ao mesmo tempo em
> outros arquivos: não reverta nem "conserte" o que não é seu. Commit só das suas linhas com o objeto `commit` do eval
> (`d = await commit.draft("self", repo="agentes/habblaud")`, `await d.commit("fix(commandcode): ...")`), nunca `git add`. O revisor
> cuida de `plans/README.md`, `CHANGELOG.md`, versão do app e da suíte inteira.
>
> **Desvio (rode primeiro)**: `git diff --stat f3a9634e..HEAD -- android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ android/shared/src/commonMain/composeResources/ android/shared/src/commonTest/ docs/zaplaud-paridade.md`. Mudança que contradiga "Estado atual" = PARADA.

## Status
- **Prioridade**: P1 · **Esforço**: L · **Risco**: MED
- **Depende de**: contrato do 220
- **Categoria**: bug / direction · **Planejado em**: `f3a9634e`, 2026-12-24

## Por que importa
O app esconde skills e "Documentar para encerrar" no Command Code, adivinha a fila e tem pequenas falhas que o omp não tem.

## Estado atual
Em `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/`:
- `data/Skills.kt:17` (`skillAgent`) e `data/SessionRepository.kt:319-320` só aceitam `omp`.
- `data/MessageController.kt:272` recusa `documentAndClose` fora do omp; menu em `ConversationMenu.kt` (`if (omp)`), atalho em `ConversationPane.kt:191`.
- `data/MessageController.kt:61-66,174-207,284-287` deduz a fila (`QueuedMessage`, `awaitingDelivery`, `queued`) comparando textos, só na memória; anexo sem texto fica fora; `MessageComposer.kt:~207` a mostra.
- `ConversationPane.kt:194-198`: o atalho de nova sessão usa `supportsNewSession`, que exclui `commandcode`; o menu (`ConversationMenu.kt:~244`) aceita quando `castOpened`, `cast` e ocioso.
- `ReadingScreen.kt:555-557`: a confirmação do `commandcode` não confere `loading`, `sending`, `controlPending`.
- `MessageController.kt:436` `stopConfirmed`; `open()` (~l.150) não restaura `stopAcknowledged`.
- `SessionListPane.kt:~398` e o cabeçalho não dizem que a conversa é do Command Code.
- Raciocínio ausente não mostra nada (menu, lista, detalhes).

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
| Android | `ANDROID_HOME=$HOME/Android/Sdk android/gradlew -p android :shared:testAndroidHostTest :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` | `BUILD SUCCESSFUL` |

## Escopo
**Pode mudar** (e os testes vizinhos): `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/`, `android/shared/src/commonMain/composeResources/`, `android/shared/src/commonTest/`, `docs/zaplaud-paridade.md`, `shared/locales/*.ts`.

**Fora**: Servidor, mod, web, `zaplaud-rs/`, versão do app, aparelhos e emuladores.

## Passos
1. **Skills**: aceite `commandcode` principal nos dois pontos. Sem `commands` na resposta, nada de comando de terminal nem de completar argumento: `/` oferece só skills e o texto sai por mensagem comum.
2. **Documentar para encerrar**: disponível para `commandcode`, com o mesmo texto, menu e atalho; `/shake` segue só do omp.
3. **Fila**: leia `queuedMessages` da sessão. Presente: é a única fonte, inclusive ao reabrir o app e com só anexo. Ausente (servidor ou mod antigo): mantenha a dedução atual. Uma confirmação e a fila do servidor não podem mostrar a mesma mensagem duas vezes (use o `id`).
4. **Nova sessão**: uma só regra para menu, atalho e confirmação; a confirmação confere tudo de novo no toque.
5. **Parada**: ao reabrir com o turno ainda em andamento, o aviso volta; uma parada antiga não pode bloquear o botão no turno seguinte (compare com o início do estado atual, `statusSince`).
6. **Rótulo**: "Command Code" no subtítulo da lista e no cabeçalho, só para esse provedor.
7. **Raciocínio** ausente em `commandcode`: "Padrão do modelo" no menu e nos detalhes; na lista, nada.
8. Atualize as linhas do Command Code em `docs/zaplaud-paridade.md`, sem registrar publicação.

## Testes
Testes de host para cada passo, com omp inalterado; fila: presente, vazia, ausente, repetida, só anexo e após reabrir; parada antiga x turno novo.

## Pronto quando
- [ ] Gradle abaixo => `BUILD SUCCESSFUL`. Rode uma vez, no fim.

## PARADA
- O contrato da fila não bastar para tirar a mensagem da tela.
- Uma verificação falha duas vezes depois de uma correção razoável, ou a solução exige arquivo fora do escopo.

## Manutenção
A dedução antiga pode sair quando nenhum servidor sem `queuedMessages` existir.
