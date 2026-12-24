# Plano 214: Zaplaud: Command Code com todos os modelos, retomada, conversa nova e motivos de recusa

> **Executor**: siga passo a passo, rode cada verificação e pare nas condições de PARADA. Mexa só nos arquivos do escopo.
> Um checkout e um branch (`main`), sem worktree, stash, push, tag ou deploy. Outros executores trabalham ao mesmo tempo em
> outros arquivos: não reverta nem "conserte" o que não é seu. Commit só das suas linhas com o objeto `commit` do eval
> (`d = await commit.draft("self")`, `await d.commit("fix(commandcode): ...")`), nunca `git add`. O revisor cuida de
> `plans/README.md`, `CHANGELOG.md` e da suíte inteira.
>
> **Desvio (rode primeiro)**: `git diff --stat d161ac37..HEAD -- android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ android/shared/src/commonMain/composeResources/values/strings.xml android/shared/src/commonTest/ docs/zaplaud-paridade.md`. Mudança que contradiga "Estado atual" = PARADA.

## Status
- **Prioridade**: P1 · **Esforço**: L · **Risco**: MED
- **Depende de**: contrato HTTP do 213
- **Categoria**: bug · **Planejado em**: `d161ac37`, 2026-12-24

## Por que importa
Os 29 modelos Claude e GPT do Command Code não aparecem, conversas encerradas viram só leitura, e toda recusa vira "a sessão recusou" sem motivo.

## Estado atual
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/Roles.kt:202`: `(models + listOfNotNull(keep)).filter { '/' in it }` descarta ids sem barra (`claude-sonnet-5-6`, `gpt-6.2-sol`). A tela de papéis do omp usa a mesma função e precisa de `provedor/modelo`.
- `ConversationMenu.kt:203-212`: sem cabeçalho de fabricante, cada um ainda ganha um "Ver mais (N)" idêntico. `:258`: compactar fica ativo com o agente ocupado, e o mod recusa.
- `CastActions.kt:60` só aceita `omp`/`zeroclaw`; `:81-87` `resumeCastBody` manda `account`, que o servidor recusa para Command Code; `:90-92` `canResumeCast` exige provedor igual ao runtime do elenco.
- `data/MessageController.kt:421-449`: lê só `status`; `CommandResult(kind, result)` não tem erro. `:496` `poll` descarta `error`; `pollControl` (~467) já guarda. `CastActions.kt:233-240` ignora `error` do job.
- `MessageComposer.kt:172,350-352`: parada confirmada some e o botão volta; `strings.xml` tem `stop_ack` sem uso.
- `PermissionSheet.kt:253`: pede motivo da recusa, que o Command Code descarta.
- `data/SessionRepository.kt:15`: personagem de sessão encerrada só para omp/zeroclaw.
- Contrato novo (213): `POST /api/cast/new` aceita `{"runtime":"commandcode","session","room","cast"?}`, `{"runtime":"commandcode","model"?,"cast"?}` e `{"runtime":"commandcode","replace":"<agentId>","model"?}`; `GET /api/cast/commandcode` devolve `{zdr, models, nonZdrModels}` (servidor antigo: só `zdr`).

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
**Pode mudar** (e os testes vizinhos): `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/`, `android/shared/src/commonMain/composeResources/values/strings.xml`, `android/shared/src/commonTest/`, `docs/zaplaud-paridade.md`, `shared/locales/*.ts`.

**Fora**: `zaplaud-rs/` (congelado), servidor, web, versão do app, emulador, simulador, Xvfb e aparelhos: PROIBIDO rodar neles.

## Passos
1. Seletor da sessão aceita ids sem `/`, agrupados pela família (`claude`, `gpt`); a tela de papéis mantém o filtro. Busca, "mais novo primeiro" e modelo atual funcionam para eles.
2. No Command Code, um único "Ver mais (N)" somando todos os antigos.
3. Compactar só com o agente ocioso.
4. `error` do servidor em `CommandResult`, `MessageOperation` e resultado do elenco; a tela mostra o motivo (≤300) e cai no texto atual quando não há. Inclua o corpo de erro 4xx (`ApiException.detail`).
5. Retomar sessão encerrada do Command Code: corpo `runtime`, `session`, `room` e `cast` só se o personagem estiver livre; sem `account`; disponível mesmo com elenco omp.
6. "Nova sessão" no menu do Command Code: confirma e manda `replace`; depois segue o personagem para a conversa nova, como o fluxo de abertura já faz.
7. Novo contato do Command Code oferece modelo quando `models` vier preenchido ("padrão do CLI" pré-selecionado), com a marca não-ZDR já existente.
8. Após a parada ser confirmada e enquanto o status for `working`, mostra o texto de parada pendente e desativa o botão; limpa ao sair de `working` ou trocar de sessão.
9. Permissão do Command Code sem campo de motivo.
10. Sessão encerrada mantém nome e avatar do personagem.
11. Mensagem confirmada com o agente ocupado continua visível como "na fila da sessão" até aparecer na conversa (texto igual) ou o agente ficar ocioso; nunca reenvia.
12. Atualize a linha do Command Code em `docs/zaplaud-paridade.md`.

## Testes
`commonTest`: `RolesTest` (ids reais sem barra), `CommandCodeCapabilitiesTest`, `CastActionsTest` (corpos exatos), e o teste de controles com recusa e motivo; fila visível; parada pendente.

## Pronto quando
- [ ] `android/gradlew -p android :shared:testAndroidHostTest :app:testDebugUnitTest :app:lintDebug` => `BUILD SUCCESSFUL` (rode uma vez, no fim).
- [ ] Nenhum arquivo fora do escopo mudado por você.

## PARADA
- A verificação exigir aparelho, emulador ou Xvfb.
- Uma verificação falha duas vezes depois de uma correção razoável, ou a solução exige arquivo fora do escopo.

## Manutenção
iOS compila do mesmo `commonMain`; não foi compilado aqui: relate.
