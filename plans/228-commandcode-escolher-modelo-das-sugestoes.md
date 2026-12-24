# Plano 228: Command Code: escolher o modelo das sugestões, com o preço da escolha como teto

> **Executor**: siga passo a passo, rode cada verificação e pare nas condições de PARADA. Mexa só nos arquivos do escopo.
> Um checkout e um branch (`main`), sem worktree, stash, push, tag ou deploy. Outros executores trabalham ao mesmo tempo em
> outros arquivos: não reverta nem "conserte" o que não é seu. Commit só das suas linhas com o objeto `commit` do eval
> (`d = await commit.draft("self", repo="agentes/habblaud")`, `await d.commit("fix(commandcode): ...")`), nunca `git add`. O revisor
> cuida de `plans/README.md`, `CHANGELOG.md`, versão do app e da suíte inteira.
>
> **Desvio (rode primeiro)**: `git diff --stat 96a56f6c..HEAD -- mod/habblaud-commandcode/ shared/commandcode-events.ts server/commandcode/ server/sources/commandcode/ server/http/app.ts server/index.ts client/src/ui/settings.ts client/src/ui/commandcode.ts server/test/commandcode-mod.test.ts server/README.md mod/README.md android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ android/shared/src/commonMain/composeResources/ android/shared/src/commonTest/ docs/zaplaud-paridade.md`. Mudança que contradiga "Estado atual" = PARADA.

## Status
- **Prioridade**: P1 · **Esforço**: M · **Risco**: MED
- **Depende de**: 227
- **Categoria**: direction · **Planejado em**: `96a56f6c`, 2026-12-24

## Por que importa
O dono quer escolher o modelo das sugestões nas Configurações do Zaplaud. A retenção zero e a trava contra aumento de preço, que ele exigiu, continuam valendo para qualquer escolha.

## Estado atual
- `mod/habblaud-commandcode/habblaud.ts:82-85` fixa `SUGGEST_MODEL`, `SUGGEST_MAX_INPUT` e `SUGGEST_MAX_OUTPUT`; `suggestBlock` (~l.213) confere id exato, `hidden`, `zdr === true` e tetos; `checkSuggestModel` (~l.885) guarda o resultado por até 1 h; `suggest` (~l.911) chama e confere `result.model`;
  a resposta ao `run_end` com `suggest === true` agenda (~l.551).
- `server/sources/commandcode/settings.ts` guarda `zdr`, `suggestions`, contador do dia e catálogo em `commandcode.json`; `source.ts:~288-320,376` responde `suggest: true` e recebe `prediction`.
- O catálogo público é lido **pelo mod, nunca pelo servidor** (regra do projeto). `loadCatalog` já o busca no início e casa preço pelo último segmento do id, o que **não serve** para a trava: aqui só id exato.
- Um evento com campo desconhecido leva 400 num servidor antigo; veja como `noCommands` trata isso para `commands`.
- Zaplaud: `CommandCodeZdr.kt` (`CommandCodeSettings`, `saveCommandCodeOption`) e `SettingsScreen.kt:~295-325,481-492`. O seletor de modelo com busca, preço e «Ver mais» já existe (`ConversationMenu.kt`, `data/Roles.kt`, seletor dos papéis em Configurações).

## Contratos entre a parte A (servidor, mod, web) e a parte B (Zaplaud) (fixos)
- `GET /api/cast/commandcode` acrescenta `suggestionsModel: {id, input, output}` (modelo em uso e os **tetos** gravados, US$ por 1M tokens) e
  `suggestionsModels: {id, input, output}[]` (modelos que podem ser escolhidos, com o **preço de agora**; vazio enquanto nenhuma sessão informou).
- `POST /api/cast/commandcode` aceita também `{suggestionsModel: {id, input, output}}`, com o preço que a tela mostrou. O servidor grava esse preço como teto e responde como o GET. Preço diferente do atual: 409 com o motivo, sem gravar. Id fora da lista: 422.
- Escolher de novo o mesmo modelo aceita o preço atual como teto novo e tira o bloqueio `price`.
- Servidor antigo não manda `suggestionsModel`: o cliente esconde a escolha.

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
| Android (B) | `ANDROID_HOME=$HOME/Android/Sdk android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` | `BUILD SUCCESSFUL` |

## Escopo
**Pode mudar** (e os testes vizinhos): `mod/habblaud-commandcode/`, `shared/commandcode-events.ts`, `server/commandcode/`, `server/sources/commandcode/`, `server/http/app.ts`, `server/index.ts`, `client/src/ui/settings.ts`, `client/src/ui/commandcode.ts`, `server/test/commandcode-mod.test.ts`, `server/README.md`, `mod/README.md`, `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/`, `android/shared/src/commonMain/composeResources/`, `android/shared/src/commonTest/`, `docs/zaplaud-paridade.md`, `shared/locales/*.ts`.

**Fora**: `onPermissionRequest`, `askSafety` e o que for de alerta de segurança (outra sessão trabalha nisso); `mod/habblaud-omp/`; auxiliar; `CHANGELOG.md`; versão do app. Parte A não toca `android/`; parte B só toca `android/` e `docs/zaplaud-paridade.md`.

## Passos
**Parte A**
1. **Lista vinda do mod**: evento próprio (`suggest_models`), depois do `session_start` aceito e sempre que o catálogo for relido, com os modelos que têm id exato no `--list-models` da sessão, `zdr === true`, não `hidden` e os dois preços finitos e não negativos. Limites de tamanho como os da lista de modelos. Servidor antigo que recuse o evento não pode pôr a sessão em perda (`lost`) nem repetir em laço.
2. **Servidor**: guarda a lista e a escolha em `commandcode.json`. Sem escolha: `Qwen/Qwen3.7-Flash` com tetos 0,03 e 0,13. Escolha ilegível no arquivo = sugestões desligadas, nunca outro modelo. Os tetos mudam **só** pelo POST do dono; lista nova, reinício ou queda de preço não os mexem. Trocar de modelo limpa bloqueio e sugestões na tela e não zera o contador do dia.
3. **Pedido ao mod**: na resposta do `run_end`, escolha padrão continua `suggest: true` (mods já abertos seguem funcionando); outra escolha vai como `suggest: {model, maxInput, maxOutput}`, que o mod antigo ignora (sem sugestão, nunca com o modelo errado).
4. **Mod**: `suggestBlock` e a chamada passam a usar o pedido recebido, validado (id com `COMMANDCODE_MODEL`, tetos finitos e não negativos); `true` = padrão. O cache do catálogo guarda o catálogo, não o veredito: o bloqueio é recalculado por pedido. `result.model` diferente do pedido: descarta e bloqueia aquele modelo até reler o catálogo. ZDR, cancelamento, prazo, tamanho e limite do dia ficam como estão.
5. **Web**: o texto da opção mostra o modelo em uso, sem nome fixo. A escolha na web fica de fora.
6. Documente em `server/README.md` e `mod/README.md`.

**Parte B (Zaplaud)**
7. Em Configurações, abaixo do interruptor de sugestões: linha «Modelo das sugestões» com o modelo e o teto; ao tocar, o seletor que o app já usa, com busca, ordenado por preço, mostrando entrada e saída por 1M tokens e uma estimativa por 1.000 sugestões (2.000 tokens de entrada e 100 de saída cada). Texto curto: só modelos com retenção zero; o preço de agora vira o limite.
8. Com bloqueio `price`: a linha diz que o preço subiu, mostra o preço atual e o teto, e reescolher o modelo aceita o novo. Lista vazia: explique que ela aparece depois de abrir um Command Code. 409: mostre o motivo, recarregue a lista e não grave.
9. Mesmo padrão de gravação dos interruptores: cada opção grava só o seu campo. Preço `0` = «grátis». Atualize `docs/zaplaud-paridade.md`, sem registrar publicação.

## Testes
A: lista filtra não-ZDR, oculto, sem preço e id parecido; escolha com preço igual, diferente (409) e id fora (422); teto intacto após lista nova com preço maior ou menor e após reinício; arquivo estragado; pedido padrão x objeto; mod com pedido inválido, preço 0,0001 acima do teto, troca de modelo com catálogo em cache; servidor antigo recusando o evento.
B: opção ausente, lista vazia, escolha, 409, bloqueio por preço e reescolha, estimativa, grátis, gravação que falha.

## Pronto quando
- [ ] A: `npm test -- server/test/commandcode server/sources/commandcode server/commandcode server/http client/src/ui` passa; typecheck, i18n e `commandcode:contract` (com `HABBLAUD_COMMANDCODE_BIN=$HOME/.local/bin/command-code`) saem 0.
- [ ] B: Gradle abaixo => `BUILD SUCCESSFUL`, uma vez, no fim.

## PARADA
- Alguma etapa permitir chamada acima do teto gravado ou sem ZDR.
- Não abra sessão real do `cmd` nem faça chamada ao modelo: a prova ao vivo é do revisor.
- Uma verificação falha duas vezes depois de uma correção razoável, ou a solução exige arquivo fora do escopo.

## Manutenção
O teto é o preço visto na escolha. Quem quiser aceitar um aumento reescolhe o modelo na tela.
