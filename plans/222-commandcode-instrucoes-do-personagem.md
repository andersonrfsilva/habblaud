# Plano 222: Command Code: o personagem leva as instruções dele

> **Executor**: siga passo a passo, rode cada verificação e pare nas condições de PARADA. Mexa só nos arquivos do escopo.
> Um checkout e um branch (`main`), sem worktree, stash, push, tag ou deploy. Outros executores trabalham ao mesmo tempo em
> outros arquivos: não reverta nem "conserte" o que não é seu. Commit só das suas linhas com o objeto `commit` do eval
> (`d = await commit.draft("self", repo="agentes/habblaud")`, `await d.commit("fix(commandcode): ...")`), nunca `git add`. O revisor
> cuida de `plans/README.md`, `CHANGELOG.md`, versão do app e da suíte inteira.
>
> **Desvio (rode primeiro)**: `git diff --stat f3a9634e..HEAD -- server/cast/launcher.ts scripts/codex-bridge.ts shared/types.ts server/test/codex-bridge.test.ts server/cast/launcher.test.ts`. Mudança que contradiga "Estado atual" = PARADA.

## Status
- **Prioridade**: P2 · **Esforço**: S · **Risco**: MED
- **Depende de**: contrato do 220
- **Categoria**: direction · **Planejado em**: `f3a9634e`, 2026-12-24

## Por que importa
O mesmo personagem tem personalidade no omp e nenhuma no Command Code.

## Estado atual
- `server/cast/launcher.ts:~97-101` (`start` retomando `commandcode`), `startNew` com `cast` escolhido (~l.131-157) e `replaceCommandCode` (~l.172-190) montam o pedido sem instruções.
- O omp grava `join(dataDir,'cast',`${id}.md`)` com modo 600 em pasta 700 (~l.110-119) e manda `instructionsFile`.
- `scripts/codex-bridge.ts:493` recusa `instructionsFile` para `commandcode`; `:539-543` valida, para o omp, que o arquivo está em `<dataDir>/cast`; `:526` monta o ambiente do `cmd`.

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
**Pode mudar** (e os testes vizinhos): `server/cast/launcher.ts`, `scripts/codex-bridge.ts`, `shared/types.ts`, `server/test/codex-bridge.test.ts`, `server/cast/launcher.test.ts`, `shared/locales/*.ts`.

**Fora**: Mod (220 lê o arquivo); ZeroClaw; caminho do omp, salvo extrair a gravação e a validação para uso comum. Em `shared/types.ts`, só `CastJob`.

## Passos
1. Extraia a gravação do arquivo de instruções para um método usado pelos dois CLIs. "Novo" (`novo-…`) não tem instruções.
2. Inclua `instructionsFile?` no `CastJob` do `commandcode` e preencha nos três caminhos, a partir do personagem.
3. Auxiliar: mesma validação do omp para os dois; no `cmd`, passe sempre `-e HABBLAUD_INSTRUCTIONS_FILE=<caminho ou vazio>`, porque o servidor tmux pode ter ambiente herdado.

## Testes
Os três caminhos com e sem instruções; "Novo" sem; caminho fora de `<dataDir>/cast`, relativo ou com link simbólico recusado; variável vazia presente.

## Pronto quando
- [ ] `npm test -- server/cast server/test/codex-bridge` passa; typecheck e i18n saem 0.

## PARADA
- Um pedido do servidor novo quebrar o auxiliar antigo de forma silenciosa: relate (os dois são publicados juntos).
- Uma verificação falha duas vezes depois de uma correção razoável, ou a solução exige arquivo fora do escopo.

## Manutenção
O texto vale na abertura: mudar o personagem só afeta a próxima sessão.
