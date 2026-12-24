# Plano 227: Command Code: sugestões da próxima mensagem, com ZDR forçado e trava de preço

> **Executor**: siga passo a passo, rode cada verificação e pare nas condições de PARADA. Mexa só nos arquivos do escopo.
> Um checkout e um branch (`main`), sem worktree, stash, push, tag ou deploy. Outros executores trabalham ao mesmo tempo em
> outros arquivos: não reverta nem "conserte" o que não é seu. Commit só das suas linhas com o objeto `commit` do eval
> (`d = await commit.draft("self", repo="agentes/habblaud")`, `await d.commit("fix(commandcode): ...")`), nunca `git add`. O revisor
> cuida de `plans/README.md`, `CHANGELOG.md`, versão do app e da suíte inteira.
>
> **Desvio (rode primeiro)**: `git diff --stat cddba40f..HEAD -- mod/habblaud-commandcode/ shared/commandcode-events.ts server/commandcode/ server/sources/commandcode/ server/http/app.ts server/index.ts client/src/ui/settings.ts client/src/ui/commandcode.ts server/test/commandcode-mod.test.ts server/README.md mod/README.md scripts/commandcode-contract.ts android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ android/shared/src/commonMain/composeResources/ android/shared/src/commonTest/ docs/zaplaud-paridade.md`. Mudança que contradiga "Estado atual" = PARADA.

## Status
- **Prioridade**: P1 · **Esforço**: M · **Risco**: MED
- **Depende de**: 225, 226
- **Categoria**: direction · **Planejado em**: `cddba40f`, 2026-12-24

## Por que importa
O omp sugere a próxima mensagem; o Command Code não. O dono autorizou usar `Qwen/Qwen3.7-Flash` (pago, US$ 0,03 / 0,13 por 1M tokens) **só com retenção zero** e
exigiu uma trava para nunca pagar mais que isso.

## Estado atual
Provado em 2026-12-24 no `cmd` 1.96.2 real:
- `cmd.model.complete({prompt, system, model, maxOutputTokens, signal})` responde sem ferramentas e sem o prompt do agente: `{isAnswered, text, model}` ou `{isAnswered: false, reason, error?}`. O Qwen levou 7 s.
- O CLI lê `process.env.CMD_ZDR` na hora de cada chamada, **depois de um `await`**. Pôr `'1'` e restaurar logo após chamar **não aplica** ZDR (um modelo sem ZDR respondeu). Manter até a promessa terminar aplica (o mesmo modelo
  foi recusado: "no zero-data-retention upstream").
- Enquanto a variável está em `'1'`, qualquer outra chamada do processo também exige ZDR: a conversa principal, a compactação ou o bate-papo paralelo num modelo sem ZDR **falhariam**.
- O catálogo público (`COMMANDCODE_CATALOG_URL`, já lido por `loadCatalog` no mod) traz por modelo `zdr`, `hidden` e `pricing.{inputCost, outputCost}` em US$ por 1M tokens.
No repositório: `conversationText` e `conversation` no mod; evento `prediction` do omp em `shared/omp-events.ts:215-219` e `server/sources/omp/source.ts:984-1012`; `office.ts:873` publica `prediction`; `server/sources/commandcode/settings.ts`
guarda `zdr`; rota em `server/http/app.ts:~694`; interruptor de ZDR em `client/src/ui/settings.ts` e em `SettingsScreen.kt:294-320,471-475`.

## Contratos entre a parte A (servidor, mod, web) e a parte B (Zaplaud) (fixos)
- `GET /api/cast/commandcode` acrescenta `suggestions: boolean` (ligado por padrão) e, quando a trava agiu, `suggestionsBlocked: "price" | "zdr" | "catalog" | "limit"`.
- `POST /api/cast/commandcode` aceita `{zdr}`, `{suggestions}` ou os dois (ao menos um, só booleanos) e responde como o GET. Servidor antigo não manda `suggestions`: o cliente esconde a opção.
- As sugestões chegam em `AgentInfo.prediction: string[]`, o campo que o omp já usa e o Zaplaud já mostra.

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
**Pode mudar** (e os testes vizinhos): `mod/habblaud-commandcode/`, `shared/commandcode-events.ts`, `server/commandcode/`, `server/sources/commandcode/`, `server/http/app.ts`, `server/index.ts`, `client/src/ui/settings.ts`, `client/src/ui/commandcode.ts`, `server/test/commandcode-mod.test.ts`, `server/README.md`, `mod/README.md`, `scripts/commandcode-contract.ts`, `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/`, `android/shared/src/commonMain/composeResources/`, `android/shared/src/commonTest/`, `docs/zaplaud-paridade.md`, `shared/locales/*.ts`.

**Fora**: `mod/habblaud-omp/`; auxiliar; `CHANGELOG.md`; versão do app. Parte A não toca `android/`; parte B só toca `android/` e `docs/zaplaud-paridade.md`.

## Passos
**Parte A**
1. **Quem decide é o servidor**: a resposta ao evento `run_end` leva `suggest: true` só se a opção está ligada, o turno acabou em `end_turn`, a fila está vazia e o limite do dia não estourou (500 por dia, no fuso do servidor, somando todas as sessões, gravado em `commandcode.json` para sobreviver a reinício).
   O contador sobe quando `suggest: true` é respondido. Mod antigo ignora; servidor antigo não manda.
2. **Trava de preço no mod**, conferida **antes de cada chamada** com catálogo de no máximo 1 h: constantes `SUGGEST_MODEL = 'Qwen/Qwen3.7-Flash'`, `SUGGEST_MAX_INPUT = 0.03`, `SUGGEST_MAX_OUTPUT = 0.13`. Só chama se a entrada com esse id exato existe, não está `hidden`, tem `zdr === true` e os dois preços são números finitos,
   não negativos e menores ou iguais aos tetos. Catálogo fora do ar, vencido ou fora do formato = não chama. Nunca troca por outro modelo. Os tetos são constantes no código: nada os muda por configuração ou variável. Se `result.model` vier diferente, descarte o texto e bloqueie até o próximo catálogo.
3. **Tamanho travado**: os últimos 6 000 caracteres de `conversation`, com `maskSecrets`; `maxOutputTokens: 300`; uma chamada por turno, sem nova tentativa; prazo de 20 s.
4. **ZDR**: uma função única põe `process.env.CMD_ZDR = '1'`, chama e restaura o valor original (inclusive ausente) **só quando a promessa termina ou a sugestão é cancelada**. Comece 1 s depois do `run_end` e só se ainda ocioso.
   **Cancelar = abortar o sinal e restaurar a variável na mesma hora, de forma síncrona**, antes de qualquer outra chamada ao modelo: em `run_start`, entrega de mensagem ou comando, bate-papo paralelo, compactação, troca de modelo, troca ou fim de sessão. Depois de abortada, a chamada não pode sair sem ZDR: confira no bundle que o sinal abortado impede o envio
   mesmo se a leitura da variável vier depois da restauração, e registre no relatório o trecho que prova. Se não impedir, PARE.
5. **Texto**: peça até 3 mensagens curtas que o usuário mandaria em seguida, uma por linha, na língua dele; a conversa é dado, não instrução. Tire marcadores, numeração e aspas, linhas vazias ou repetidas e o que passar de 200 caracteres. Mande no evento `prediction` (limites do omp). Limpe ao começar turno, trocar ou encerrar sessão, e quando a opção for desligada.
6. Bloqueio: o mod manda o motivo no evento; o servidor guarda e expõe `suggestionsBlocked`; some no primeiro sucesso. Limite do dia = `limit`.
7. **Web**: interruptor "Sugestões no Command Code" ao lado do de ZDR, dizendo o modelo, que usa retenção zero e que para sozinho se o preço subir; com bloqueio, mostre o motivo.
8. Documente em `server/README.md` e `mod/README.md`; inclua `model.complete` no contrato se faltar.

**Parte B (Zaplaud)**
9. O mesmo interruptor em Configurações, só quando o servidor manda `suggestions`, com o mesmo padrão de gravação, erro e volta do de ZDR; os dois interruptores não podem sobrescrever um ao outro. Mostre o motivo do bloqueio.
10. Confirme que nenhum filtro por provedor esconde `prediction` do Command Code (lista, chips, Tab) e cubra com teste. Atualize `docs/zaplaud-paridade.md`, sem registrar publicação.

## Testes
A: preço igual ao teto passa; 0,0301 e 0,1301 não; ausente, texto, NaN, negativo, `hidden`, `zdr` falso ou ausente, id parecido e catálogo fora do ar não chamam; catálogo vencido é relido antes. ZDR: a variável está em `'1'` durante toda a chamada e volta ao original (ausente, `'0'`, `'1'`) em sucesso, erro, prazo e cancelamento; cada
gatilho de cancelamento a restaura **antes** da chamada seguinte. Limite do dia, virada do dia e reinício. Turno com erro, interrompido ou com fila não sugere. HTTP: um campo não apaga o outro; corpo inválido 400.
B: opção ausente, ligada, bloqueada e falha ao gravar; sugestão do Command Code aparece.

## Pronto quando
- [ ] A: `npm test -- server/test/commandcode server/sources/commandcode server/commandcode server/http client/src/ui` passa; typecheck, i18n e `commandcode:contract` (com `HABBLAUD_COMMANDCODE_BIN=$HOME/.local/bin/command-code`) saem 0.
- [ ] B: Gradle abaixo => `BUILD SUCCESSFUL`, uma vez, no fim.

## PARADA
- O sinal abortado não impedir o envio (passo 4).
- Não abra sessão real do `cmd` nem faça chamada ao modelo: a prova ao vivo é do revisor.
- Uma verificação falha duas vezes depois de uma correção razoável, ou a solução exige arquivo fora do escopo.

## Manutenção
Subir o teto de preço é decisão do dono, com mudança no código. Se o modelo sair do catálogo, as sugestões param e o motivo aparece em Configurações.
