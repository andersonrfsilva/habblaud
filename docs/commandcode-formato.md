# Command Code (`cmd`): formato das sessões, hooks e canal de mensagens

Levantado em 2026-12-02 (plano 170) com o Command Code **1.93.6** (`npm i -g --prefix ~/.local command-code`),
Node 26, Linux, modelo grátis `stealth/glyph-cluster:free`, numa pasta descartável (`/tmp/cc-spike`). As amostras
anonimizadas estão em `server/sources/commandcode/fixtures/` (caminhos de casa trocados por `/home/user`, ids de
sessão trocados por UUIDs fixos e coerentes entre arquivos).

## Binários e login

- Binários: `cmd`, `cmdc`, `commandcode`, `command-code` (use `command-code`: `cmd` colide com o `cmd.exe` do Windows).
- Login: `command-code login` abre `https://commandcode.ai/studio/auth/cli?callback=http://127.0.0.1:<porta>/callback…`.
  O site só aceita retorno em `localhost` ("Only localhost URLs are allowed for security"). Fora do navegador da
  própria máquina, use um túnel SSH (`ssh -N -L <porta>:127.0.0.1:<porta> <host>`) e o link original. A credencial
  fica em `~/.commandcode/auth.json` (modo 600). O Habblaud não deve ler esse arquivo, com uma exceção autorizada pelo
  dono em 2026-12-28: `server/sources/commandcode/usage.ts` usa a chave só para consultar o uso do plano em
  `https://api.commandcode.ai/alpha/billing/credits` e a renovação em `/alpha/billing/subscriptions` (a API do `/usage`,
  sem contrato público: pode mudar sem aviso).
  A chave nunca vai a logs, clientes ou outro endereço.
- Na primeira vez numa pasta, o TUI pergunta "Do you trust the files in this folder?" (`-t/--trust` pula).

## Arquivos

| Caminho | Conteúdo |
|---|---|
| `~/.commandcode/projects/<slug>/<id>.jsonl` | a conversa (ver abaixo) |
| `~/.commandcode/projects/<slug>/<id>.meta.json` | `{"traceIds":[…],"title":"Create And Read File"}`: **o título fica aqui**, não no `.jsonl` |
| `~/.commandcode/projects/<slug>/<id>.checkpoints.jsonl` | pontos de restauração de arquivos (não é conversa) |
| `~/.commandcode/sessions/hooks-audit-<id>.jsonl` | auditoria dos hooks que rodaram |
| `~/.commandcode/history.jsonl` | prompts digitados, global, **sem id de sessão**: `{"p":"<texto>","t":<ms>}` |
| `~/.commandcode/settings.json` | configuração do usuário, incluindo `hooks` (não existia antes do teste) |
| `~/.commandcode/trusted-hooks.json` | `{"<pasta>":[{"fingerprint":"…","trustedAt":"…"}]}` |
| `<projeto>/.commandcode/` | criado na pasta do projeto (`taste/`) |
| `/tmp/commandcode-<uid>/<cwd com / trocado por ->/<id>/scratchpad` | rascunho da sessão |

Slug da pasta de projeto: `/tmp/cc-spike` → `tmp-cc-spike` (barras viram `-`, sem o `-` inicial; o rascunho em
`/tmp/commandcode-<uid>/` usa `-tmp-cc-spike`, com o `-` inicial). Não testei caminhos com espaço ou acentos.

## O `.jsonl` da conversa

- **Só existe depois do primeiro passo gravado.** Enquanto o modelo pensa ou espera aprovação, não há arquivo
  (só `.meta.json` e `.checkpoints.jsonl`). A primeira mensagem do usuário, digitada às 14:18:06, entrou no arquivo
  às 14:18:35, quando a primeira ferramenta terminou.
- **Grava em blocos**: o usuário, a resposta e o resultado da ferramenta entram juntos, com o mesmo `timestamp` (hora
  da gravação). A hora real de cada mensagem está em `message.meta.createdAt` (ms).
- Só cresce durante a sessão; não vi reescrita. **Sem marca de fim**: saída limpa (`/exit`) e `kill -9` deixam o
  arquivo igual. Sem trava nem pid.
- **Pode bifurcar**: `cmd -p --session <id>` com o TUI da mesma sessão aberto grava num ramo; o TUI continua no dele
  (o `parentId` da mensagem seguinte do TUI aponta para antes do ramo do `-p`). Os dois ramos ficam no mesmo arquivo
  (`fixtures/main-headless-fork.jsonl`, linhas 10–13). Para mostrar a conversa, siga a cadeia de `parentId` a partir
  da **última** linha.
- `/clear` (ou `/new`) abre outro arquivo com outro id; o anterior fica no disco.

Linhas:

```json
{"type":"session","version":3,"id":"<uuid>","timestamp":"<iso>","cwd":"/tmp/cc-spike"}
{"type":"message","id":"db978ab0","parentId":null,"timestamp":"<iso>","message":{"role":"user","content":[{"type":"text","text":"…"}],"meta":{"source":"user","createdAt":<ms>,"messageId":"<uuid>"}}}
{"type":"message","id":"e21b6498","parentId":"db978ab0","timestamp":"<iso>","message":{"role":"assistant","content":[{"type":"thinking","thinking":"…","signature":""},{"type":"tool_use","id":"call_…","name":"write_file","input":{"file_path":"/tmp/cc-spike/a.txt","content":"ola"}}],"meta":{"source":"model","createdAt":<ms>,"messageId":"<uuid>"}},"usage":{"inputTokens":22202,"outputTokens":59,"cacheReadTokens":22016,"cacheWriteTokens":0,"costUsd":0},"model":"stealth/glyph-cluster:free"}
{"type":"message","id":"5571ba74","parentId":"e21b6498","timestamp":"<iso>","message":{"role":"user","content":[{"type":"tool_result","tool_use_id":"call_…","content":[{"type":"text","text":"File created successfully at: /tmp/cc-spike/a.txt"}]}],"meta":{"source":"tool","messageId":"<uuid>"}}}
```

- `id` da entrada: 8 hex. `id` da sessão: UUID.
- Papéis vistos: só `user` e `assistant`. **Resultado de ferramenta é `role:"user"`** com blocos `tool_result`
  (`meta.source:"tool"`); texto do usuário tem `meta.source:"user"`.
- Blocos: `text`, `thinking` (`{thinking, signature}`), `tool_use` (`{id, name, input}`), `tool_result`
  (`{tool_use_id, content:[{type:"text",text}]}`).
- `usage`, `model` (e `effort`, quando há) ficam **fora** de `message`, só nas linhas de `assistant`.
- Ferramenta recusada: `tool_result` com o texto `"Permission denied by the user."`.
- Nomes das ferramentas vistos: `write_file`, `read_file`, `shell_command` (`input.command`, `input.description`);
  nos hooks, `tool_display_name` dá `WRITE`, `READ`, `SHELL`. Não são os nomes do Claude Code.
- Só vi `type` `session` e `message` nas três sessões. O pacote também grava `model_change`, `compaction`, `custom`,
  `label`, `branch_summary`, `session_info`: o parser deve ignorar o que não conhece.

## Hooks

Configuração usada (em `~/.commandcode/settings.json`):

```json
{"hooks":{"SessionStart":[{"hooks":[{"type":"command","command":"node /tmp/cc-spike/log-hook.mjs","timeout":5}]}],
          "PreToolUse":[…mesmo…],"PostToolUse":[…],"Stop":[…]}}
```

- **Confiança**: hook do `settings.json` do usuário foi confiado sozinho, sem pergunta; o `cmd` gravou
  `trusted-hooks.json` com a impressão digital e mostrou "◼ Ran 1 session start hook". (Hooks de projeto não testados.)
- Payload (stdin), amostras em `fixtures/hooks/`:
  - todos: `session_id`, `transcript_path` (caminho do `.jsonl`, mesmo antes de ele existir), `cwd`,
    `hook_event_name`, `permission_mode`;
  - `SessionStart`: `source` = `startup` (abriu), `clear` (`/clear`, **com o id novo**), `resume` (`--session`);
  - `PreToolUse`/`PostToolUse`: `tool_use_id`, `tool_name`, `tool_display_name`, `tool_input`; o `PostToolUse` traz
    `tool_response` (texto);
  - `Stop`: `stop_hook_active`.
- Ambiente do hook: `COMMANDCODE_SESSION_ID`, `COMMANDCODE_CWD`, `COMMANDCODE_PROJECT_DIR`,
  `COMMANDCODE_PERMISSION_MODE`, `COMMANDCODE_HOOK_EVENT`, `COMMANDCODE_SCRATCHPAD`, mais o ambiente do processo
  (`HABBLAUD_CAST`, `TMUX`, `TMUX_PANE` chegaram). `cwd` do hook = pasta do projeto.
- **`PreToolUse` só dispara depois da aprovação.** Enquanto a pergunta "Do you want to create a.txt?" está na tela,
  nenhum hook roda.
- **Recusa (Esc no pedido de aprovação) não dispara nenhum hook**: nem `PreToolUse`, nem `Stop`. **Interromper o
  turno com Esc também não dispara `Stop`.** Depois disso, o último hook visto pode ser `PreToolUse`/`PostToolUse`
  com o agente parado.
- Não há evento de prompt enviado (`UserPromptSubmit`) nem de saída (`SessionEnd`): `/exit` e `kill -9` não disparam
  nada.
- Ferramentas em paralelo disparam vários `PreToolUse` no mesmo milissegundo (o registro de teste perdeu um por
  nome de arquivo repetido).
- No modo sem tela (`-p`) os hooks também rodam.

## Presença

Nenhum sinal no disco. O que existe:
- processo: o pane do `tmux` mostra `#{pane_current_command}` = `command-code` e `/proc/<pid>/cmdline` =
  `command-code`; o processo não abre o `.jsonl` (não dá para ligar processo a sessão pelos arquivos abertos);
- `mtime` do `.jsonl` (só muda quando um passo é gravado);
- hooks (`SessionStart` abre; não há fim).
Com `-- command-code …` como comando do `tmux new-session`, `/exit` e `kill -9` encerram a sessão do `tmux`.

## Modo sem tela

- `command-code -p "<texto>" --output-format json -m <modelo> --skip-onboarding` → NDJSON. Linhas
  `{"type":"event","event":{"type":…}}` com `run_start`, `turn_start`, `model_request_start/end`, `model_trace`,
  `message_start/update/end`, `thinking_start/delta/end`, `text_delta`, `tool_queued`, `tool_running`,
  `tool_completed`, `tool_hook_blocked`, `turn_end`, `run_end`; última linha
  `{"type":"result","subtype":"success","sessionId":"<uuid>","stopReason":"end_turn","usage":{…},"durationMs":…,"finalText":"…"}`.
- Sem `--yolo`, o `-p` **bloqueia shell e escrita** (`tool_hook_blocked`: "requires permissions. Use --yolo …").
- `--session <prefixo do id>` retoma e grava no mesmo arquivo; com o TUI da sessão aberto, bifurca (ver acima).
- Outros recursos vistos no `--help`, não testados: `command-code acp` ("Run as an ACP agent over stdio"),
  `--mod <caminho>`, `/rc` no TUI ("Drive this session from Telegram or Discord").

## Tela do TUI (`fixtures/screens/`)

- Parado, campo vazio (`idle.txt`): as últimas linhas não vazias são
  ```
  ──────…
  ❯ Ask your question...
  ──────…
    ? for shortcuts · taste on
  ```
- **Ocupado também mostra o campo vazio** (`busy.txt`, `busy3-queued.txt`), às vezes com uma linha
  `esc to interrupt • <tempo>` acima, às vezes sem. Mensagem digitada com o agente ocupado **entra na fila**
  ("Queued (1) shift+↑ to edit") e sai no fim do turno.
- Pedido de aprovação (`approval.txt`): sem a linha `❯ Ask your question...`; termina em
  `↑/↓ navigate · enter select`. Menus (`/model`, `model-menu.txt`) e a lista de comandos (`slash-menu.txt`, campo
  com `❯ /`) também não mostram a linha do campo vazio. Texto digitado aparece como `❯ <texto>` (`typed.txt`).

## Canal de mensagens: o que não serve

Em uso desde o plano 175: o mod (`cmd.sendUserMessage`). As provas abaixo, de 2026-12-02, são o motivo de não digitar pelo `tmux`.

- **B (tmux)**, provas do plano 170:
  1. Processo certo: **provado** (`#{pane_pid}` = `command-code`, 1 pane, a sessão do `tmux` some com `/exit` e
     com `kill -9`).
  2. Sessão certa: **provado** (`HABBLAUD_CAST=teste` chega ao hook; `/clear` dispara `SessionStart` com `source:"clear"`
     e o id novo).
  3. Prompt vazio: **falhou.** O padrão `❯ Ask your question...` + `? for shortcuts` não casa em aprovação, menu,
     lista de comandos nem campo preenchido, **mas casa com o turno em andamento**. E o turno em andamento é
     justamente quando um pedido de aprovação pode abrir entre a conferência e o `send-keys`. **Isso aconteceu no
     teste**: uma mensagem digitada pelo `tmux` caiu num pedido de aprovação que abriu nesse intervalo, e o `Enter`
     aprovou um comando de shell (`sleep 8`), duas vezes; o texto da mensagem se perdeu. Os hooks não fecham a
     brecha: não há evento de prompt enviado, a recusa e a interrupção não disparam `Stop`, e o `PreToolUse` só vem
     depois da aprovação.
  4. Confirmação pela conversa: **parcial.** A mensagem do usuário aparece no `.jsonl` da sessão, mas só quando o
     primeiro passo do turno é gravado (4–11 s com o modelo grátis; 29 s quando havia aprovação pendente; sem limite
     quando a aprovação fica esperando).
- **C (`cmd -p --session`)**: não serve com o TUI aberto (bifurca a conversa sem o TUI saber) e, sem `--yolo`, não
  roda shell nem escrita.
- **`command-code acp`**: não testado e recusado por ora (2026-12-24). Perde o terminal no `tmux`, morre com o auxiliar e exigiria serviço próprio.
  Reavaliar se a API de mods quebrar a cada versão ou se for preciso aprovar cada ferramenta por protocolo.

## Atualização de 2026-12-24 (`cmd` 1.96.2)

- Mensagens vão pelo mod (plano 175); a proibição de `send-keys` continua para texto e `Enter`.
- Alerta de segurança (`isSafetyPrompt`): `onPermissionRequest` só vale para recusar. O menu aceita `1`-`9` sem `Enter`, e
  `interaction_requested`/`interaction_resolved` (`kind: "permission"`) marcam o diálogo aberto e fechado. É a única tecla
  além do `Esc` que o mod manda, e só depois de o usuário aprovar aquele pedido.
- Decisão do dono (2026-12-24): aprovar o alerta pelo app apertando `1`, com o risco aceito de ser uma tecla, não uma
  resposta com id do pedido (o `cmd` não oferece isso com o TUI; `command-code acp` ofereceria, sem o TUI). Não tire a espera
  por `keyInFlight` dos hooks `onPermissionRequest` e `beforeToolCall`: sem ela, quem responde no terminal no mesmo instante
  abre o diálogo seguinte, e ele recebe o `1`.
- Testar o TUI de verdade a partir de um agente: tire `CI` e `NO_COLOR` do ambiente do `tmux`. Com `CI=true`, o `cmd` não
  desenha o campo nem o diálogo, e a aprovação parece quebrada. Alerta inofensivo para o teste: `rm -f <arquivo em /tmp>`
  e, na linha seguinte, `echo "a / b"` (o detector do `cmd` lê a `/` do texto como alvo do `rm`).
- Um pedido que já estava aberto quando o Habblaud reinicia aparece como "trabalhando" (visto com o mod anterior à
  `v2026.12.24.6`): confira o pane antes de concluir que o agente travou. Sessão aberta só recebe o mod novo ao ser reaberta.
- `tool_result` não traz `is_error`: shell com falha começa com `Exit code: N`; ferramenta bloqueada, com `Blocked: `.
- Erros do CLI (400/403/404) são gravados como `role: "user"`, sem `meta.source`, começando por `Error: `.
- `run_end` sempre sai, inclusive após `run_error` e `interrupted`; o motivo está em `result.stopReason`.
- Um `Esc` no pane interrompe o turno em ~40 ms e mata o shell filho, mesmo com rascunho no campo. Com
  `ask_user_question` aberta, só recusa a pergunta e o agente continua; ocioso, não faz nada. Medição no plano 219.
- `beforeToolCall` pode devolver `result` e responder a ferramenta sem rodá-la.
- `enter_plan_mode` e `exit_plan_mode` abrem um diálogo no terminal mesmo com `--yolo`, sem evento de permissão: sai
  `tool_running` e nunca `tool_completed`. Só `beforeToolCall` os evita.
- `getContextUsage().tokens` é nulo durante todo o primeiro turno; `model_request_end` traz `usage.inputTokens`.
- Mensagens `follow-up` sobrevivem a um `Esc`: o `cmd` as envia no fim do turno seguinte.
- `sendUserMessage` com `steer` entra depois da ferramenta atual, sem parar o turno. Texto que começa com `/`: skill roda nativa; comando
  do CLI passa pela ferramenta `run_command` do modelo e roda no fim do turno.
- `cmd.model.complete` lê `process.env.CMD_ZDR` depois de um `await`: a variável só vale se ficar em `1` até a chamada terminar, e
  enquanto isso afeta toda chamada do processo.
- Skill com `disable-model-invocation: true` é recusada por `activate_skill`.
- `appendCustomEntry({customType, data})` grava na hora uma linha `custom`, fora do contexto do modelo.

## Sugestões da próxima mensagem (planos 227 e 228)

- Decisão do dono (2026-12-24): chamada paga só com retenção zero e com teto de preço. O teto é o preço visto na escolha do modelo; só o dono o muda,
  reescolhendo. Na dúvida (catálogo fora do ar, preço, ZDR), não chama e não troca de modelo.
- Em 2026-12-24 nenhum modelo grátis com ZDR respondia: os marcados no catálogo estão `hidden` ("no longer available") e os 4 disponíveis são `zdr: false`.
- Modelos que raciocinam gastam a saída antes do texto: com 300 tokens voltavam vazios; com 1 500, respondem.
- O `--list-models` escreve o id em minúsculas (`qwen/qwen3.7-flash`) e o catálogo não (`Qwen/Qwen3.7-Flash`): compare sem diferenciar, chame com o do catálogo.
- O catálogo não garante o modelo: `stepfun/Step-3.5-Flash` está listado e o provedor já o desligou.
- O teto vale para o preço do catálogo do Command Code. Com chave própria (`~/.commandcode/providers.json`), o provedor cobra o preço dele.

## Provar com o `cmd` real

Os testes com API falsa passaram com defeitos que derrubavam o turno. Antes de publicar mudança no mod, prove assim:

- Rode uma cópia (`git archive HEAD` em `/tmp`, com link para `node_modules`): o `cmd` recarrega o mod quando o arquivo muda, e uma edição no checkout
  no meio do teste apaga o estado do mod.
- Servidor e auxiliar em outra porta (`HABBLAUD_PORT`), com `HABBLAUD_DATA_DIR`, `HABBLAUD_CAST_FOLDER` e `TMUX_TMPDIR` próprios, `HABBLAUD_OMP=0`, `HABBLAUD_CODEX=0` e
  `HABBLAUD_COMMANDCODE_BIN` num script que chama `command-code --mod <cópia>/mod/habblaud-commandcode/habblaud.ts "$@"`. Mantenha um leitor em `/api/stream`: sem ninguém
  olhando, perguntas vão para o terminal.
- Modelos grátis que chamam ferramentas adiadas (`enter_plan_mode`): `stealth/crux-alpha:free` e `reflection/beam-contributor:free`. O `stealth/glyph-cluster:free` não consegue.
- `sleep` no começo do comando é bloqueado pelo `cmd`; para um shell demorado, use `python3 -c "import time; time.sleep(…)"` num script.
- Ao terminar, apague `~/.commandcode/projects/<pasta do teste>`, os planos de teste em `~/.commandcode/plans` e a pasta em `trusted-projects.json`.

## Sem resposta

- Conversa dos subagentes: os eventos `subagent_*` chegam ao mod, mas nenhum registro deles apareceu em disco; sem ele o app só mostra que trabalham.
- Hooks de projeto (`.commandcode/settings.json`) e se pedem confiança.
- Comportamento com caminhos de projeto com espaço ou acentos (slug).
- `async: true` nos hooks (não testado; o hook síncrono de 5 s não atrasou a sessão de forma perceptível).
