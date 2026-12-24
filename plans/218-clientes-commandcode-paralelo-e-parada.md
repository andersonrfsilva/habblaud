# Plano 218: Web e Zaplaud: bate-papo paralelo e parada imediata no Command Code

> **Executor**: siga passo a passo, rode cada verificação e pare nas condições de PARADA. Mexa só nos arquivos do escopo.
> Um checkout e um branch (`main`), sem worktree, stash, push, tag ou deploy. Outros executores trabalham ao mesmo tempo em
> outros arquivos: não reverta nem "conserte" o que não é seu. Commit só das suas linhas com o objeto `commit` do eval
> (`d = await commit.draft("self")`, `await d.commit("fix(commandcode): ...")`), nunca `git add`. O revisor cuida de
> `plans/README.md`, `CHANGELOG.md` e da suíte inteira.
>
> **Desvio (rode primeiro)**: `git diff --stat d161ac37..HEAD -- android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ android/shared/src/commonMain/composeResources/values/strings.xml android/shared/src/commonTest/ client/src/ui/ docs/zaplaud-paridade.md`. Mudança que contradiga "Estado atual" = PARADA.

## Status
- **Prioridade**: P2 · **Esforço**: M · **Risco**: LOW
- **Depende de**: 214, 215, 217 e 219 DONE
- **Categoria**: direction · **Planejado em**: `d161ac37`, 2026-12-24

## Por que importa
O servidor passa a aceitar bate-papo paralelo e parada imediata; os clientes ainda escondem ou descrevem o comportamento antigo.

## Estado atual
- Zaplaud: `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ReadingScreen.kt:178` `stopLabel` ("Parar depois da etapa atual"), `:491` `asideAgent`, `:172` `deliveryModes`.
- Web: `client/src/ui/omp-bar.ts:184-186` rótulo da parada; `client/src/ui/terminal.ts:910` botão do bate-papo paralelo.
- Contratos: rota de asides aceita agentes `commandcode`; `AgentInfo.stopNow?: true` quando a parada imediata está disponível.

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
**Pode mudar** (e os testes vizinhos): `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/`, `android/shared/src/commonMain/composeResources/values/strings.xml`, `android/shared/src/commonTest/`, `client/src/ui/`, `docs/zaplaud-paridade.md`, `shared/locales/*.ts`.

**Fora**: Servidor, mod, `zaplaud-rs/`, aparelhos e emuladores.

## Passos
1. Bate-papo paralelo visível para `commandcode` principal com mensagens disponíveis, com aviso curto: responde com um resumo recente da conversa e sem ferramentas. Não vira modo de entrega.
2. Rótulo da parada: "Parar agente" com `stopNow`; senão o texto atual.
3. Texto ao vivo e perguntas: confirme que nenhum filtro por `omp` os esconde; corrija se houver.

## Testes
Testes de capacidade nos dois clientes, com e sem `stopNow`; aside só para principal.

## Pronto quando
- [ ] `npm test -- client/src/ui` passa; Gradle do 214 => `BUILD SUCCESSFUL`.
- [ ] Nenhum arquivo fora do escopo mudado por você.

## PARADA
- `stopNow` ou asides ausentes no servidor.
- Uma verificação falha duas vezes depois de uma correção razoável, ou a solução exige arquivo fora do escopo.

## Manutenção
Servidor antigo não manda `stopNow`: o texto antigo permanece.
