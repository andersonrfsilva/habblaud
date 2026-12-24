# Plano 220: Command Code: entregas, contexto desde o início, modo plano, skills e fila pelo mod

> **Executor**: siga passo a passo, rode cada verificação e pare nas condições de PARADA. Mexa só nos arquivos do escopo.
> Um checkout e um branch (`main`), sem worktree, stash, push, tag ou deploy. Outros executores trabalham ao mesmo tempo em
> outros arquivos: não reverta nem "conserte" o que não é seu. Commit só das suas linhas com o objeto `commit` do eval
> (`d = await commit.draft("self", repo="agentes/habblaud")`, `await d.commit("fix(commandcode): ...")`), nunca `git add`. O revisor
> cuida de `plans/README.md`, `CHANGELOG.md`, versão do app e da suíte inteira.
>
> **Desvio (rode primeiro)**: `git diff --stat f3a9634e..HEAD -- mod/habblaud-commandcode/ shared/commandcode-events.ts server/commandcode/ server/sources/commandcode/source.ts server/sources/commandcode/live.ts server/model/office.ts server/http/app.ts server/index.ts server/permissions/registry.ts shared/types.ts scripts/commandcode-contract.ts server/test/commandcode-mod.test.ts server/test/commandcode-contract.test.ts`. Mudança que contradiga "Estado atual" = PARADA.

## Status
- **Prioridade**: P1 · **Esforço**: L · **Risco**: MED
- **Depende de**: —
- **Categoria**: bug / direction · **Planejado em**: `f3a9634e`, 2026-12-24

## Por que importa
O agente do `cmd` não sabe entregar arquivos no Zaplaud, fica sem anel de contexto no primeiro turno, trava num diálogo invisível ao usar o modo plano,
não oferece skills e a fila mostrada no app é adivinhada.

## Estado atual
Provado em 2026-12-24 no `cmd` 1.96.2 real, com `--yolo`:
- `cmd.hooks({appendSystemPrompt: () => string})` chega ao modelo.
- `cmd.getContextUsage()` devolve `{tokens: null, contextWindow: N}` durante **todo** o primeiro turno e ainda no `run_end` dele. O evento
  `model_request_end` traz `{model, usage: {inputTokens, outputTokens, cacheReadTokens, cacheWriteTokens}}`; `inputTokens` já é o total.
- `enter_plan_mode` (entrada `{}`) e `exit_plan_mode` (entrada `{plan?}`) passam por `beforeToolCall` e depois ficam presos num diálogo do
  terminal: sai `tool_running` e nunca `tool_completed`. `onPermissionRequest` **não** dispara. Devolver
  `{result: [{type: 'text', text}]}` em `beforeToolCall` responde a ferramenta sem diálogo e o turno segue.
- `exit_plan_mode` fora do modo plano real devolve erro sem abrir diálogo; `plan_review` (entrada `{}`) só funciona fora dele e lê o plano
  mais novo em `~/.commandcode/plans/*.md`, escrito com `write_file`/`edit_file` (`input.file_path`).
- O mod não consegue trocar o modo de permissão. `send-keys` de texto ou `Enter` continua proibido.
- `cmd.session.appendCustomEntry({customType, data})` recebe **um objeto**; grava linha `custom`, fora do contexto do modelo.
- `cmd.sendUserMessage(texto, {deliverAs, onDrained})` existe no código do CLI: `onDrained` avisa quando a mensagem sai da fila.

No repositório: `mod/habblaud-commandcode/habblaud.ts` — `state()` (~l.380) só manda contexto se `u.tokens` é número; `beforeToolCall` (~l.823)
trata só `ASK_TOOL` com `askHabblaud`; `deliver` (~l.470) chama `sendUserMessage`. Modelo da instrução de entrega:
`mod/habblaud-omp/habblaud.ts:1378-1387` (`artifacts`). Catálogo do omp: `shared/omp-events.ts` (`OmpSkill`, `parseOmpSkillName`, limites),
`server/sources/omp/source.ts:265-275`, `server/http/app.ts` (`/api/skills`, ~l.1055), `server/sources/commandcode/live.ts`.
`server/sources/commandcode/source.ts` ~l.416 `applySummary` usa só `mod?.context`, embora `current.contextTokens` venha do arquivo.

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
**Pode mudar** (e os testes vizinhos): `mod/habblaud-commandcode/`, `shared/commandcode-events.ts`, `server/commandcode/`, `server/sources/commandcode/source.ts`, `server/sources/commandcode/live.ts`, `server/model/office.ts`, `server/http/app.ts`, `server/index.ts`, `server/permissions/registry.ts`, `shared/types.ts`, `scripts/commandcode-contract.ts`, `server/test/commandcode-mod.test.ts`, `server/test/commandcode-contract.test.ts`, `shared/locales/*.ts`.

**Fora**: `server/sources/commandcode/{terminal,parser}.ts` e `server/deliveries/` (221); `server/cast/`, `scripts/codex-bridge.ts` e `CastJob` em `shared/types.ts` (222); clientes (223, 224); `mod/habblaud-omp/`.

## Passos
1. **Prompt do sistema**: `appendSystemPrompt` devolve, sempre o mesmo texto na sessão (cache do modelo): a instrução de entrega do omp, com a mesma
   regra de pasta; a linha "`skill://nome` numa mensagem do usuário = ative a skill `nome` com a ferramenta activate_skill antes de responder";
   e as instruções do personagem lidas uma vez de `HABBLAUD_INSTRUCTIONS_FILE` (caminho absoluto, arquivo regular, até 32 KiB; falha = segue sem).
2. **Contexto**: guarde o `inputTokens` do último `model_request_end` da sessão e use-o com `contextWindow` quando `tokens` for nulo. Zere em troca de
   sessão e após compactação concluída. Emita um batimento após o primeiro `model_request_end` de cada turno, para o anel aparecer logo. No servidor, sem mod ou sem
   contexto do mod, use `contextTokens` do arquivo só se `ContextUsage` permitir janela ausente; se não permitir, deixe como está e relate.
3. **Modo plano pelo app** (reaproveite `askHabblaud`/`askCalls`/`permission_requested`):
   - `enter_plan_mode`: pergunta "Entrar no modo plano?" com "Sim" e "Não". Sim: `planning = true` e devolva resultado mandando só ler, escrever o plano em
     `~/.commandcode/plans/<nome>.md` e chamar `exit_plan_mode` com ele. Não: resultado "o usuário preferiu seguir sem modo plano".
   - `exit_plan_mode` com `planning`, e `plan_review` sempre: pergunta com o plano no texto (entrada `plan` ou o último arquivo de plano escrito na sessão; corte no
     limite que o registro aceita e diga que foi cortado) e as opções "Aprovar e implementar" e "Continuar planejando"; texto livre vira comentário. Aprovado: `planning = false`.
   - `exit_plan_mode` sem `planning` (modo plano real, ligado no terminal): só marque como esperando no terminal, com `permission_requested`, e devolva `undefined`.
   - Sem resposta, "responder no terminal", Habblaud fora do ar: `undefined`, e o diálogo do `cmd` abre, como em `ask_user_question`. STOP vale igual.
4. **Skills**: leia `SKILL.md` (nome e descrição do frontmatter) em `~/.commandcode/skills`, `~/.agents/skills` e nas mesmas pastas de `cmd.cwd` e da raiz do Git
   (projeto vence usuário; siga link simbólico só para dentro de pasta existente; ignore o que falhar). Evento `skills_catalog` com os limites do omp, depois de cada
   `session_start` aceito e quando a lista mudar no `run_end`. Servidor: guarde na fonte, `skillsAvailable`, `skillsOf`, e `/api/skills` atendendo os dois provedores com a mesma checagem de sessão.
5. **Fila**: registre `{id, text}` de toda mensagem entregue com o agente ocupado; remova no `onDrained`; esvazie no `run_end` e na troca de sessão. Evento `queue` com a lista inteira
   (até 20 itens, texto até 300) a cada mudança, e o campo também em `session_start` e `heartbeat`. Servidor: `queuedMessages`, com `maskSecrets`.
   Mensagem só com anexo entra com o texto que o mod recebeu.
6. **Interrupção**: no `run_end` com `interrupted`, grave a linha do contrato (uma por turno).
7. **Contrato com o CLI** (`scripts/commandcode-contract.ts`): inclua `appendSystemPrompt`, `model_request_end`, `onDrained`, `appendCustomEntry`, `enter_plan_mode`, `exit_plan_mode`, `plan_review`.

## Testes
Em `server/test/commandcode-mod.test.ts`, no padrão existente: prompt com e sem arquivo de instruções; contexto com `tokens` nulo e após compactar; cada caminho do modo plano,
inclusive sem Habblaud e com STOP; fila com `onDrained`, `run_end` e troca de sessão; interrupção grava uma linha. Na fonte e no HTTP: skills, 409 em sessão trocada, fila ausente x vazia.

## Pronto quando
- [ ] `npm test -- server/test/commandcode-mod server/test/commandcode-contract server/sources/commandcode server/http server/model server/permissions` passa.
- [ ] `npm run commandcode:contract` sai 0 contra o CLI instalado. `npm run typecheck` e i18n saem 0.

## PARADA
- `onDrained` não existir no CLI instalado (confira em `~/.local/lib/node_modules/command-code/dist/cli.mjs`): faça a fila só com `run_end` e relate.
- Não abra sessão real do `cmd`: a prova de ponta a ponta é do revisor.
- Uma verificação falha duas vezes depois de uma correção razoável, ou a solução exige arquivo fora do escopo.

## Manutenção
API de mods experimental: rode `npm run commandcode:contract` a cada atualização do `cmd`. O modo plano pelo app é por instrução: o `cmd` não bloqueia escrita como no modo real.
