# Plano 215: Web: Command Code com retomada, ZDR, personagem, modelo e textos certos

> **Executor**: siga passo a passo, rode cada verificação e pare nas condições de PARADA. Mexa só nos arquivos do escopo.
> Um checkout e um branch (`main`), sem worktree, stash, push, tag ou deploy. Outros executores trabalham ao mesmo tempo em
> outros arquivos: não reverta nem "conserte" o que não é seu. Commit só das suas linhas com o objeto `commit` do eval
> (`d = await commit.draft("self")`, `await d.commit("fix(commandcode): ...")`), nunca `git add`. O revisor cuida de
> `plans/README.md`, `CHANGELOG.md` e da suíte inteira.
>
> **Desvio (rode primeiro)**: `git diff --stat d161ac37..HEAD -- client/src/ui/ client/src/styles (se precisar)`. Mudança que contradiga "Estado atual" = PARADA.

## Status
- **Prioridade**: P1 · **Esforço**: M · **Risco**: LOW
- **Depende de**: contrato HTTP do 213
- **Categoria**: bug · **Planejado em**: `d161ac37`, 2026-12-24

## Por que importa
A web não retoma conversas do Command Code, não mostra a ZDR, manda responder "no Claude Code" e oferece compactar quando o agente vai recusar.

## Estado atual
- `client/src/ui/history.ts:85,95,114-117`: `canResume` só omp; `canResumeViaCast` exige provedor igual ao do catálogo; corpo manda `account` (422 no Command Code).
- `client/src/ui/terminal.ts:387-393`: codex, omp ou, por padrão, "responda no Claude Code".
- `client/src/ui/composer-model.ts:116-149`: prazo cita o Claude Code; estado diz sempre que entra "quando terminar", mesmo em `steer`.
- `client/src/ui/usage.ts:622-629,697-708`: oferece passos do Claude Code.
- `client/src/ui/cast-screen.ts:83`: dispensar diz "A sessão do omp fecha"; `:120-160` novo Command Code só com prompt.
- `client/src/ui/omp-bar.ts:28,189,274-311`: compactar ativo com agente ocupado.
- `client/src/ui/permission.ts:59` avisa que a recusa não leva motivo, mas `:433` pede "Motivo (opcional, vai para o agente)".
- `client/src/ui/settings.ts:181-191,345`: modo de entrega rotulado só como omp, mas vale para o Command Code.
- `client/src/ui/provider.ts:148-158`: dica do escritório vazio omite o Command Code; `drawer.ts:1044` mostra "—" em permissões.
- `server/messages/registry.ts:706` é do 211: não toque.
- Contrato (213): `POST /api/cast/new` com `{runtime:'commandcode', session, room, cast?}`, `{runtime, prompt?, model?, cast?}`, `{runtime, replace: agentId, model?}`; `GET/POST /api/cast/commandcode` => `{zdr, models, nonZdrModels}` (404 = fonte desligada).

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
**Pode mudar** (e os testes vizinhos): `client/src/ui/`, `client/src/styles (se precisar)`, `shared/locales/*.ts`.

**Fora**: Servidor, mod, `android/`, `zaplaud-rs/`.

## Passos
1. Histórico: "Continuar" em sessão encerrada do Command Code com `runtime`, `session`, `room`, sem `account`; oferece personagens principais livres e "Novo".
2. Configurações: interruptor "Retenção zero no Command Code (ZDR)", só com 200 na rota; falha volta o interruptor e mostra o erro.
3. Novo Command Code: escolha opcional de personagem livre e de modelo (quando `models` vier), com marca não-ZDR.
4. Barra do agente: "Nova conversa" do Command Code usando `replace`, com confirmação, só ocioso e só com `cast` aberto pelo Habblaud; compactar só ocioso.
5. Textos por provedor nos pontos acima. Permissão: sem campo de motivo para o Command Code. Modo de entrega: rótulo que inclua o Command Code e estado conforme `steer`/`followUp`.
6. Cartão de uso do Command Code sem passos do Claude Code: diz que o uso do plano não é informado.

## Testes
Testes vizinhos em tabela sobre todos os `Provider` para os textos; corpos exatos de retomar, novo e `replace`; ZDR 404/erro; compactar ocupado.

## Pronto quando
- [ ] `npm test -- client/src/ui` passa e `npm run i18n:check -- --strict` sai 0.
- [ ] Nenhum arquivo fora do escopo mudado por você.

## PARADA
- O contrato do 213 mudar.
- Uma verificação falha duas vezes depois de uma correção razoável, ou a solução exige arquivo fora do escopo.

## Manutenção
O visual segue os componentes existentes; o revisor confere no navegador com servidor de demonstração.
