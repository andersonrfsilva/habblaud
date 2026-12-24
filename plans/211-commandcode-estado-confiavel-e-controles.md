# Plano 211: Command Code: a sessão volta depois de queda e os controles dizem a verdade

> **Executor**: siga passo a passo, rode cada verificação e pare nas condições de PARADA. Mexa só nos arquivos do escopo.
> Um checkout e um branch (`main`), sem worktree, stash, push, tag ou deploy. Outros executores trabalham ao mesmo tempo em
> outros arquivos: não reverta nem "conserte" o que não é seu. Commit só das suas linhas com o objeto `commit` do eval
> (`d = await commit.draft("self")`, `await d.commit("fix(commandcode): ...")`), nunca `git add`. O revisor cuida de
> `plans/README.md`, `CHANGELOG.md` e da suíte inteira.
>
> **Desvio (rode primeiro)**: `git diff --stat d161ac37..HEAD -- mod/habblaud-commandcode/habblaud.ts shared/commandcode-events.ts server/commandcode/http.ts server/sources/commandcode/live.ts server/sources/commandcode/source.ts server/messages/registry.ts server/model/office.ts`. Mudança que contradiga "Estado atual" = PARADA.

## Status
- **Prioridade**: P1 · **Esforço**: L · **Risco**: MED
- **Depende de**: nenhum
- **Categoria**: bug · **Planejado em**: `d161ac37`, 2026-12-24

## Por que importa
Uma sessão viva some por até 10 min depois de 30 s sem batimento; um reinício do servidor deixa a sessão sem lista de modelos; `/compact` longo trava a caixa de entrada e aparece como falha; modelo e raciocínio são confirmados sem conferir; turno com erro avisa "concluiu".

## Estado atual
- `server/sources/commandcode/source.ts:152`: `if (this.ended.has(id) && ev.event !== 'session_start') return true;`. `ended` guarda tanto o fim real (`session_end`) quanto o batimento perdido (`pollFiles`, linha ~293), por `PRESENT_MS` (10 min).
- `server/sources/commandcode/source.ts:177`: `mod = { account, at: now, working: false, tools: new Map() }`; logo depois `setStatus(... 'idle')`: um agente ocupado vira ocioso no primeiro evento após reinício e pode gerar "concluiu" falso.
- `server/sources/commandcode/source.ts:168`: `account ??= this.entries[0]` fixa a conta errada com várias pastas; o arquivo achado em outra conta é pulado em `pollFiles` (`mod.account !== account`).
- `server/sources/commandcode/source.ts:214,221`: atividades do mod usam `${id}:mod:${++this.modActivity}` e as do arquivo `${id}:<msg>:<bloco>`: cada ferramenta aparece duas vezes no histórico.
- `mod/habblaud-commandcode/habblaud.ts:303-306`: qualquer resposta 2xx zera `lost`; só `lost` faz o batimento virar `session_start`. `loadModels()` (~321) desiste para sempre se `--list-models` falhar e não roda em recarga (`source === 'reload'`).
- `mod/habblaud-commandcode/habblaud.ts:393`: `await cmd.sessions.compact()` dentro de `deliver`, dentro de `inboxRound`: sem nova consulta nem ack até acabar. O servidor falha a mensagem em 30 s (`server/messages/registry.ts` `SENT_TIMEOUT_MS`) e a presença vence em 30 s.
- `mod/habblaud-commandcode/habblaud.ts:396-399`: `setModel`/`setEffort` e `ok: true` sem reler `getModel()`/`getEffort()`. No CLI, `setModel` engole erro assíncrono e `setEffort` não valida o nível.
- `mod/habblaud-commandcode/habblaud.ts:524-529`: `run_end` ignora `p.result.stopReason`. Fato do CLI 1.96.2: `run_end` SEMPRE sai, inclusive após `run_error` (payload `error`) e `interrupted`; `result.stopReason` vale `end_turn`, `run_error`, `interrupted`, `stop_hook`, `permission_denied`, `max_turns`...
- `mod/habblaud-commandcode/habblaud.ts:424,429`: uma única falha de consulta espera 30 s.
- `server/model/office.ts:506`: só `omp` e `codex` adiam o aviso de fim até a resposta chegar (`rec.pendingDoneAt`).
- `parseCommandCodeEvent` (shared/commandcode-events.ts) recusa (400) campo desconhecido.
- `server/commandcode/http.ts` responde sempre `{ok}`.
- Fato medido: `process.pid` do mod é igual ao `#{pane_pid}` do tmux e `process.env.TMUX_PANE` traz `%N`.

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
**Pode mudar** (e os testes vizinhos): `mod/habblaud-commandcode/habblaud.ts`, `shared/commandcode-events.ts`, `server/commandcode/http.ts`, `server/sources/commandcode/live.ts`, `server/sources/commandcode/source.ts`, `server/messages/registry.ts`, `server/model/office.ts`, `shared/locales/*.ts`.

**Fora**: `parser.ts`, `terminal.ts` (212), `server/cast/`, `scripts/`, `server/index.ts`, `server/http/app.ts` (213), clientes (214, 215). Na `source.ts`, a linha `tasks: []` é do 212. No `office.ts`, `rememberCast` é do 213.

## Passos
1. **Fim real x batimento perdido.** `ended` guarda `{at, reason: 'ended'|'lost'}`. Sessão `lost` reabre com qualquer evento exceto `session_end`; `ended` só com `session_start` (ou escrita nova, como hoje). Ajuste o teste em `source.test.ts` (~172-201) que fixa o comportamento antigo.
2. **Ressincronização pedida pelo servidor.** `applyModEvent` passa a devolver `{ok: boolean, needsStart?: true}`; `needsStart` quando a sessão não tem `models` e o evento não é `session_start`. A rota responde `{ok, needsStart?}`. O mod, ao ver `needsStart`, manda `session_start` completo se já tem modelos; se não tem, chama `loadModels()` de novo com intervalo mínimo de 60 s, sem laço. `lost` só zera após `session_start` aceito. `loadModels()` roda também em `reload`. Servidor antigo sem `needsStart` continua funcionando.
3. **Estado inicial.** `session_start` aceita `idle?: boolean`; o mod manda. Sem `idle`, a fonte herda o `working` do agente já conhecido.
4. **Identidade do terminal.** `session_start` e `heartbeat` aceitam `pid?: number` (inteiro > 1) e `pane?: string` (`/^%\d{1,9}$/`). `ModSession` guarda. Exponha em `CommandCodeSource`: `terminalOf(agentId: string): { sessionId: string; pid: number; pane: string } | undefined` (os dois presentes e sessão com mod). Opção nova `onCatalog?: (c: { models: string[]; nonZdrModels: string[] }) => void`, chamada quando chega `models`. O 213 consome os dois: não mude os nomes.
5. **Compact fora do laço.** O controle confirma o início (`ok: true`) e roda `compact()` sem segurar `inboxRound`; durante ele, `POST /api/mod/inbox` continua (presença), mas mensagem de texto buscada espera o fim antes de ser entregue: não busque itens de texto que não possa confirmar em 30 s. Como o inbox devolve tudo junto, acrescente ao corpo `hold: true` (o registro marca presença e só devolve itens de `control`). Um segundo compact é recusado com motivo. O resultado vai por evento novo `compaction` com `phase: 'start'|'done'|'failed'` e `error?` (≤500): a fonte mostra a atividade e, em falha, uma atividade de erro.
6. **Modelo e raciocínio conferidos.** Após `setModel`, releia `getModel()`; após `setEffort`, `getEffort()`. Diferente do pedido (comparação sem caixa) => `ok: false` com o valor vigente. Se o modelo falhar, não aplique o raciocínio.
7. **Fim de turno com motivo.** Guarde o texto de `run_error`. `run_end` leva `stopReason?` (≤40) e `error?` (≤500, uma linha, com `maskSecrets` de `shared/activity.ts`, como faz o mod do omp). A fonte: `interrupted` => atividade `SPECIAL.interrupted()`; `run_error` => atividade de erro; nenhum dos dois gera "concluiu".
8. **Aviso de fim com a resposta.** Em `run_end`, leia já o arquivo conhecido (mesma rotina `update`) e inclua `commandcode` no ramo que adia o aviso em `office.ts:506`; turno sem texto final não pode deixar o aviso pendurado (espere no máximo 5 s, pelo relógio que o office já tiver).
9. **Conta provisória.** Conta escolhida por falta de `sessionFile` é provisória: quando o arquivo aparecer em outra conta, adote-a.
10. **Sem atividade repetida.** Se o arquivo já trouxe a chamada (`toolCallId`), o evento do mod não cria outra, e vice-versa; use o id da chamada como chave. Se o parser não expõe o id da chamada na atividade, faça o filtro na fonte.
11. **Recuo do inbox.** Falhas seguidas: 2, 5, 10, 30 s; 403 vai direto a 30 s; sucesso zera.

## Testes
`server/test/commandcode-mod.test.ts`, `server/sources/commandcode/source.test.ts`, `shared/commandcode-events.test.ts`, `server/commandcode/http.test.ts`, `server/messages/registry.test.ts`: perda e volta por batimento; `session_end` não ressuscita; servidor reiniciado sem evento perdido pede e recebe os modelos; `session_start` com agente ocupado não o torna ocioso; compact pendente por 60 s (promessa adiada, relógio falso) mantém presença e segura texto; compact que rejeita; `setModel`/`setEffort` ignorados pelo CLI => falha; `run_end` com `run_error` e `interrupted`; aviso com e sem texto final; duas contas; recuo do inbox. O `cmd` falso deve rejeitar nome de evento ou hook que o CLI não tem.

## Pronto quando
- [ ] `npm test -- server/sources/commandcode server/test/commandcode-mod server/commandcode server/messages/registry shared/commandcode-events server/model/office` passa.
- [ ] `grep -n "await cmd.sessions.compact" mod/habblaud-commandcode/habblaud.ts` não aparece dentro de `applyControl`.
- [ ] Nenhum arquivo fora do escopo mudado por você.

## PARADA
- `run_end` não trouxer `result.stopReason` nos tipos esperados pelo teste de contrato (216).
- Uma verificação falha duas vezes depois de uma correção razoável, ou a solução exige arquivo fora do escopo.

## Manutenção
O mod novo exige o servidor novo (campos extras dão 400 no antigo): publicar o servidor antes de abrir sessões, como já diz `server/README.md`. Atualize essa seção do README do servidor? Não: o revisor faz.
