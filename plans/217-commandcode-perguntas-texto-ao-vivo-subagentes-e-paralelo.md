# Plano 217: Command Code: perguntas pelo app, texto ao vivo, subagentes e bate-papo paralelo

> **Executor**: siga passo a passo, rode cada verificação e pare nas condições de PARADA. Mexa só nos arquivos do escopo.
> Um checkout e um branch (`main`), sem worktree, stash, push, tag ou deploy. Outros executores trabalham ao mesmo tempo em
> outros arquivos: não reverta nem "conserte" o que não é seu. Commit só das suas linhas com o objeto `commit` do eval
> (`d = await commit.draft("self")`, `await d.commit("fix(commandcode): ...")`), nunca `git add`. O revisor cuida de
> `plans/README.md`, `CHANGELOG.md` e da suíte inteira.
>
> **Desvio (rode primeiro)**: `git diff --stat d161ac37..HEAD -- mod/habblaud-commandcode/habblaud.ts shared/commandcode-events.ts server/commandcode/http.ts server/sources/commandcode/source.ts server/http/terminal.ts server/http/app.ts server/asides/store.ts server/messages/registry.ts server/permissions/registry.ts`. Mudança que contradiga "Estado atual" = PARADA.

## Status
- **Prioridade**: P2 · **Esforço**: L · **Risco**: MED
- **Depende de**: 211 e 212 DONE
- **Categoria**: direction · **Planejado em**: `d161ac37`, 2026-12-24

## Por que importa
São os recursos do omp que a API do `cmd` 1.96 já permite. Sem as perguntas, um agente aberto pelo elenco para num diálogo que ninguém vê.

## Estado atual
- **Perguntas.** `beforeToolCall({toolCallId, toolName, input})` pode devolver `{result: [{type:'text', text}]}`: o CLI usa como saída da ferramenta sem abrir o diálogo (lido no bundle 1.96.2). `ask_user_question` tem `{questions: [{question, header, options: [{label, description}], multiSelect?}]}`: já é o formato que `POST /api/permissions` espera com `tool_name: 'AskUserQuestion'`. O mod do omp tem o modelo: `askResult` (~1013), `poll`, `parseAnswers` em `mod/habblaud-omp/habblaud.ts`; decisão `answer` traz `answers: [{question, options?, other?}]`. `server/permissions/registry.ts` `isQuestion`: `info.tool === ASK_TOOL && info.provider !== 'codex'`.
- **Texto ao vivo.** `cmd.on('text_delta', {delta...})`. O omp usa `live_probe` e `live_text` com `streamId` e texto ACUMULADO (`scheduleLiveText`, ~1175: sonda a cada 2 s, envia a cada 150 ms só com leitor). Servidor: `server/omp/http.ts`; `server/http/terminal.ts:298` fixa `omp:` e `provider !== 'omp'`; `:391` `init.session?.provider === 'omp'`.
- **Subagentes.** Eventos `subagent_start {toolCallId, subagentType}`, `subagent_progress {toolCallId, toolName, toolInput}`, `subagent_stop {toolCallId, tokensUsed}`. `office.addSub` aceita qualquer provedor; veja como a fonte do omp cria, atualiza e encerra.
- **Paralelo.** `cmd.model.complete({prompt, system?, maxOutputTokens?, signal?}) => {isAnswered, text, model} | {isAnswered:false, reason}`: sem transcript, sem ferramentas, cobrado como a sessão. `onTurnEnd({state})` dá `state.messages`. `server/asides/store.ts:256` `ompSession` e `server/messages/registry.ts:395,529` só aceitam omp; progresso em `POST /api/omp/aside`. `OMP_SESSION_ID` aceita UUID.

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
**Pode mudar** (e os testes vizinhos): `mod/habblaud-commandcode/habblaud.ts`, `shared/commandcode-events.ts`, `server/commandcode/http.ts`, `server/sources/commandcode/source.ts`, `server/http/terminal.ts`, `server/http/app.ts`, `server/asides/store.ts`, `server/messages/registry.ts`, `server/permissions/registry.ts`, `shared/locales/*.ts`.

**Fora**: mod do omp (não refatore; se for extrair algo, copie o mínimo), clientes (218), launcher e auxiliar.

## Passos
1. **Perguntas.** Em `beforeToolCall`, se `stopping`, mantém o bloqueio atual. Se `ask_user_question` e a sessão está conectada: registra (`provider: 'commandcode'`, prazo 24 h), espera por long-poll e devolve `result` com as respostas em texto claro ("pergunta: resposta"; texto livre incluído). "Não responder" => `result` dizendo que o usuário preferiu não responder e que siga com o melhor julgamento. `skip`, fora do ar, liberado ou prazo => `undefined` (abre o diálogo nativo). Enquanto espera, status `waiting` e o STOP/interrupção encerra a espera (use o `signal` do contexto do hook, 2º argumento) e retira o cartão.
   Vale sempre, sem `HABBLAUD_COMMANDCODE_PERMISSOES`.
2. **Texto ao vivo.** Eventos `live_probe` e `live_text` (`streamId`, `text` ≤ 32 000) com as mesmas cadências; acumula por turno do modelo e zera em `stream_restart`, `message_end` e `run_end`. Generalize `liveReaders` por `provider:sessionId`; texto continua passando por máscara de segredos do servidor.
3. **Subagentes.** Evento `subagent` com `phase`, `id`, `type?`, `tool?`; a fonte cria, mostra a atividade e encerra; fim do turno e perda de sessão encerram os que sobraram. `stats.subagents` conta os iniciados.
4. **Paralelo.** `aside` aceito para `commandcode` só quando a pergunta é paralela explícita (rota de asides); `deliverAs: 'aside'` em `/api/messages` continua recusado. O mod monta o contexto com as últimas mensagens de texto da conversa (≤ 40 000 caracteres, sem resultados de ferramenta), chama `complete` com `AbortController`, manda batimento a cada 1 s e a resposta final. Um por vez. CLI sem `model.complete` => recusa com motivo.
5. Todo campo novo do evento tem limite e teste de recusa.

## Testes
Mod, eventos, http, fonte, asides, permissões e terminal: cada passo com caminho feliz, cancelamento, servidor fora do ar, troca de sessão e limites; pergunta múltipla e texto livre; dois leitores ao vivo e nenhum; subagente órfão; omp inalterado (os testes dele passam).

## Pronto quando
- [ ] `npm test -- server/test/commandcode-mod server/test/omp server/sources server/asides server/permissions server/messages server/http shared` passa.
- [ ] `npm run commandcode:contract` sai 0.
- [ ] Nenhum arquivo fora do escopo mudado por você.

## PARADA
- `beforeToolCall.result` não existir no CLI instalado.
- Uma verificação falha duas vezes depois de uma correção razoável, ou a solução exige arquivo fora do escopo.

## Manutenção
O bate-papo paralelo é mais fraco que o do omp: contexto recortado e sem ferramentas. Diga isso na interface (218).
