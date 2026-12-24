# Plano 226: Zaplaud: uma só caixa de texto para omp e Command Code

> **Executor**: siga passo a passo, rode cada verificação e pare nas condições de PARADA. Mexa só nos arquivos do escopo.
> Um checkout e um branch (`main`), sem worktree, stash, push, tag ou deploy. Outros executores trabalham ao mesmo tempo em
> outros arquivos: não reverta nem "conserte" o que não é seu. Commit só das suas linhas com o objeto `commit` do eval
> (`d = await commit.draft("self", repo="agentes/habblaud")`, `await d.commit("fix(commandcode): ...")`), nunca `git add`. O revisor
> cuida de `plans/README.md`, `CHANGELOG.md`, versão do app e da suíte inteira.
>
> **Desvio (rode primeiro)**: `git diff --stat 00fd7f8c..HEAD -- android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ android/shared/src/commonMain/composeResources/ android/shared/src/commonTest/ android/shared/src/jvmTest/ docs/zaplaud-paridade.md`. Mudança que contradiga "Estado atual" = PARADA.

## Status
- **Prioridade**: P1 · **Esforço**: M · **Risco**: MED
- **Depende de**: contrato do 225
- **Categoria**: bug · **Planejado em**: `00fd7f8c`, 2026-12-24

## Por que importa
A mesma tela tem duas caixas de texto: gestos, anel, parada, comandos e modos de envio mudam conforme o CLI.

## Estado atual
Em `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/MessageComposer.kt`, `val omp = ompTools(...)` decide:
- `leadingIcon`: omp usa `ComposerGestureButton` com `ContextRing` de 34 dp em volta do clipe e segurar = diálogo de shake com o contexto; os outros, `IconButton` simples e o anel de 20 dp em `trailingIcon`.
- Enviar: `if (omp || startLive != null)` = botão com gesto (segurar para, com o quadradinho vermelho); senão, botão vermelho de parar separado e outro botão de enviar.
- `candidate`: só o omp aceita comandos `/`; `attach()` e `stop()` conferem `currentSession()` só no omp.
Em `ReadingScreen.kt:172` `deliveryModes` e em `data/MessageController.kt` `messageDelivery` (~l.50) o `commandcode` não tem `aside`. `data/Skills.kt` já lê `commands` e `completions`. `SettingsScreen.kt:~369` lista os modos.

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
| Android | `ANDROID_HOME=$HOME/Android/Sdk android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` | `BUILD SUCCESSFUL` |

## Escopo
**Pode mudar** (e os testes vizinhos): `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/`, `android/shared/src/commonMain/composeResources/`, `android/shared/src/commonTest/`, `android/shared/src/jvmTest/`, `docs/zaplaud-paridade.md`, `shared/locales/*.ts`.

**Fora**: Servidor, mod, web, versão do app, aparelhos e emuladores. ZeroClaw, Claude e Codex mantêm o que têm hoje.

## Passos
1. Troque a condição por uma capacidade única (omp e `commandcode`) e apague os ramos que sobrarem só para o Command Code. Layout, tamanhos, posição, cores, gestos e textos de acessibilidade iguais.
2. **Segurar o clipe** no Command Code: mesmo diálogo com o contexto em uso; a ação é "Compactar" (`controller.messages.compact`), habilitada só ocioso, com uma linha dizendo que é preciso esperar o turno quando ocupado. Anel no mesmo lugar.
3. **Segurar enviar**: para o agente, com o mesmo indicador; o texto de acessibilidade segue `stopLabel`.
4. **Comandos**: mesmo caminho do omp (sugestão, completar argumento, execução por `slash`, avisos), quando `commands` vier na resposta. Sem `commands`, como hoje.
5. **Modos de envio**: `aside`, `followUp`, `steer` com `asideDelivery`; sem ele, `aside` vira `followUp` e o menu não o mostra. A preferência padrão é a mesma dos dois.
6. `attach()` e `stop()` com a mesma guarda de sessão para todos.
7. Revise outros ramos por provedor dentro da caixa (`MessageComposer.kt`, `LiveControls.kt`, `ConversationPane.kt` onde a monta) e iguale o que não for limite do servidor. Liste no relatório todo ramo que ficar e o motivo.
8. Atualize as linhas do compositor e do Command Code em `docs/zaplaud-paridade.md`, sem registrar publicação.

## Testes
Teste em `jvmTest` com Compose UI (`runDesktopComposeUiTest` ou o que as dependências já instaladas oferecerem; sem dependência nova): monta a **mesma** `MessageComposer` para omp e `commandcode` com dados equivalentes em três estados
(ocioso vazio, ocioso com texto, trabalhando) e compara a árvore de semântica (papéis, rótulos, ações, posições e tamanhos), aceitando só a diferença shake/compactar. O mesmo teste grava as imagens em `/tmp/zap-composer/<provedor>-<estado>.png` quando a
variável `ZAP_COMPOSER_SHOTS` existir. Se a API de teste de UI não estiver disponível sem dependência nova, renderize com `ImageComposeScene`. Testes de host para modos, comandos com e sem `commands` e o diálogo do clipe.

## Pronto quando
- [ ] Gradle abaixo => `BUILD SUCCESSFUL`, uma vez, no fim.
- [ ] As seis imagens existem em `/tmp/zap-composer/`.

## PARADA
- Não der para montar `MessageComposer` em teste sem mudar a assinatura pública: extraia o menor pedaço possível e relate.
- Uma verificação falha duas vezes depois de uma correção razoável, ou a solução exige arquivo fora do escopo.

## Manutenção
Nova função na caixa deve usar a capacidade, não o nome do provedor; o teste de paridade acusa.
