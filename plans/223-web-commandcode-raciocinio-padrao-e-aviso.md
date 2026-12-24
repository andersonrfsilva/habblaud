# Plano 223: Web: raciocínio padrão e aviso com o nome certo no Command Code

> **Executor**: siga passo a passo, rode cada verificação e pare nas condições de PARADA. Mexa só nos arquivos do escopo.
> Um checkout e um branch (`main`), sem worktree, stash, push, tag ou deploy. Outros executores trabalham ao mesmo tempo em
> outros arquivos: não reverta nem "conserte" o que não é seu. Commit só das suas linhas com o objeto `commit` do eval
> (`d = await commit.draft("self", repo="agentes/habblaud")`, `await d.commit("fix(commandcode): ...")`), nunca `git add`. O revisor
> cuida de `plans/README.md`, `CHANGELOG.md`, versão do app e da suíte inteira.
>
> **Desvio (rode primeiro)**: `git diff --stat f3a9634e..HEAD -- client/src/ui/drawer.ts`. Mudança que contradiga "Estado atual" = PARADA.

## Status
- **Prioridade**: P3 · **Esforço**: S · **Risco**: LOW
- **Depende de**: —
- **Categoria**: bug · **Planejado em**: `f3a9634e`, 2026-12-24

## Por que importa
A web mostra raciocínio em branco e manda a pessoa "ao terminal da conta" sem dizer que é o Command Code.

## Estado atual
- `client/src/ui/drawer.ts:718`: `where` trata zeroclaw, codex e omp; o resto cai em "ao terminal da {0}".
- `client/src/ui/drawer.ts:889-947`: linha e seletor de raciocínio usam `a.thinking ?? ''`.
- `client/src/ui/terminal.ts:388-396` já cita o Command Code no rodapé equivalente.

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
**Pode mudar** (e os testes vizinhos): `client/src/ui/drawer.ts`, `shared/locales/*.ts`.

**Fora**: Servidor, mod, Android e o restante da web.

## Passos
1. Aviso: "ao Command Code" quando o provedor é `commandcode`.
2. Raciocínio ausente em `commandcode`: mostre "Padrão do modelo" na linha e uma opção inicial desabilitada com o mesmo texto no seletor; escolher um nível continua igual. Outros provedores não mudam.
3. Nenhum filtro da web pode esconder o cartão de pergunta do modo plano (chega como pergunta comum): confira e relate.

## Testes
Aviso e raciocínio para `commandcode` com e sem nível, e omp inalterado, no padrão dos testes de `client/src/ui`.

## Pronto quando
- [ ] `npm test -- client/src/ui` passa; typecheck e i18n saem 0.

## PARADA
- O seletor precisar de um valor vazio aceito pelo servidor.
- Uma verificação falha duas vezes depois de uma correção razoável, ou a solução exige arquivo fora do escopo.

## Manutenção
Se o CLI passar a informar o nível padrão, troque o texto pelo valor.
