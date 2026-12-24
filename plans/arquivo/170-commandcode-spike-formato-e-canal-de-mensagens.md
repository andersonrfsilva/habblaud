# Plano 170: o formato das sessões e dos hooks do Command Code fica registrado com amostras reais, e o canal de mensagens está decidido

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. Ao terminar, atualize a
> linha deste plano em `plans/README.md`, a menos que um revisor tenha dito que cuida do índice.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat 56d36e53..HEAD -- server/sources/omp/ mod/habblaud-codex/ docs/`
> Este plano não muda código; o desvio só importa para os trechos citados como comparação. Se `server/sources/omp/`
> mudou muito (arquivos renomeados ou removidos), relate antes de seguir.

## Status

- **Prioridade**: P1 (os planos 171–174 dependem dele) · **Esforço**: S · **Risco**: LOW (nada muda no Habblaud)
- **Depende de**: nenhum · **Categoria**: direction (spike)
- **Planejado em**: commit `56d36e53`, 2026-12-02

## Por que isto importa

O dono quer usar o plano **Command Code Go** (US$ 1/mês, cota só vale dentro do CLI `cmd`) pelo Habblaud e pelo
Zaplaud. Para isso o Habblaud precisa observar e comandar o `cmd` como já faz com Claude Code, Codex e omp. Tudo o
que se sabe do `cmd` hoje veio de ler o código minificado do pacote `command-code@1.93.6` no npm; nenhuma sessão real
foi vista. Os planos 171–174 escrevem um parser e um hook a partir deste plano: amostra errada vira parser errado.
Este spike produz amostras reais, anonimizadas, e um documento com o formato e a decisão sobre como entregar
mensagens ao `cmd`.

## Estado atual (o que já se sabe, a confirmar)

Lido do pacote `command-code@1.93.6` (`dist/cli.mjs`, minificado), **não confirmado em execução**:

- Binários: `cmd`, `cmdc`, `commandcode`, `command-code`; Node `>=22`. Login: `cmd` pede a conta na primeira vez.
- Sessões: `~/.commandcode/projects/<slugify(cwd)>/<id>.jsonl` (`getProjectsBasePath` = `${HOME}/.commandcode/projects`,
  `getProjectDirName` = `slugify(cwd) || "root"`). Arquivos irmãos: `<id>.checkpoints.jsonl`, `<id>.prompts.jsonl`,
  `*.v2.bak`. Histórico de prompts em `~/.commandcode/history.jsonl`. Auditoria de hooks em
  `~/.commandcode/sessions/hooks-audit-<sessionId>.jsonl`.
- Linha de cabeçalho: `{type:"session", version, id, timestamp, cwd, parentSession?}` (mesmo desenho do Pi v3, do
  qual o omp também deriva). Entradas: `type` ∈ `message`, `model_change`, `compaction`, `custom`, `custom_message`,
  `label`, `branch_summary`, `session_info`.
- Entrada de mensagem gravada por `appendMessage`: `{type:"message", id, parentId, timestamp, message, usage?, model?, effort?}`;
  `usage`, `model` e `effort` só nas mensagens `assistant`. **Diferente do omp/Pi**: ali `usage` fica dentro de
  `message`. Papéis vistos no código: `user`, `assistant`, `tool`; blocos de conteúdo: `text`, `image`, `tool_result`
  (o nome do bloco de chamada de ferramenta não apareceu; confirmar).
- Não há marca de fim de sessão (nada como o `session_exit` do omp) nem arquivo de trava/pid por sessão.
- Hooks: eventos **só** `PreToolUse`, `PostToolUse`, `Stop`, `SessionStart` (não há `UserPromptSubmit`,
  `SessionEnd`, `PermissionRequest`). Configuração em `~/.commandcode/settings.json` (usuário),
  `<projeto>/.commandcode/settings.json` e `<projeto>/.commandcode/settings.local.json`, no formato de grupos com
  `matcher` e handlers `{type:"command", command, timeout (0–600 s), async?, failClosed?}`. Hook novo só roda depois
  de aprovado (`~/.commandcode/trusted-hooks.json`, por impressão digital SHA-256).
- Payload no stdin (`buildHookPayload`): `{session_id, transcript_path, cwd, hook_event_name, permission_mode}`; mais
  `stop_hook_active` no `Stop`, `source` (`startup`…) no `SessionStart`, e `tool_use_id`, `tool_name`,
  `tool_display_name`, `tool_input` nos de ferramenta (`tool_response` só no `PostToolUse`). No `PreToolUse`,
  `hookSpecificOutput.permissionDecision: "deny"` (ou saída 2) bloqueia a ferramenta.
- Modo sem tela: `cmd -p "<texto>" --output-format json` emite um evento JSON por linha (`turn_start`,
  `message_update`, `turn_end` com `usage`, …) e uma linha final `{type:"result", subtype:"success"|"error", sessionId?…}`;
  `--session <caminho .jsonl | prefixo do id>` retoma; `--no-session` não grava; `--max-turns`, `--yolo`.
- Extensões: `--mod <caminho>` carrega um "mod" que pode registrar hooks, ferramentas e comandos (API não estudada).
- Privacidade: `CMD_ZDR=1` no ambiente força retenção zero; sem ele, a Command Code guarda prompts por até 30 dias.

Comparação (o que o Habblaud já faz):

- omp: `server/sources/omp/` lê `sessions/<pasta>/<início>_<id>.jsonl`; a extensão `mod/habblaud-omp/habblaud.ts`
  manda eventos a `POST /api/omp/events` e busca mensagens em `/api/mod/inbox` (a cada 2 s parada, 5 s ocupada).
- Codex: `mod/habblaud-codex/hook.mjs` recebe o stdin do hook e manda a `POST /api/codex/events`; instalado por
  `scripts/codex-install.ts` (`npm run codex:install`). As amostras de sessão do omp ficam em
  `server/sources/omp/fixtures/` (`main-tools.jsonl`, `main-task.jsonl`, `main-clean-exit.jsonl`, `main-error.jsonl`,
  `sub-ArchScout.jsonl`): siga a mesma convenção de nomes.

## Pré-requisitos (do dono, não do executor)

**Este plano roda o `cmd` com a conta do dono.** O executor NÃO instala, NÃO faz login e NÃO assina nada sozinho.

**Só modelos grátis** (pedido do dono, 2026-12-02): todo teste usa um modelo marcado como grátis no `/model` do
`cmd` (em 2026-12 o catálogo listava, por exemplo, `recursive/flint-v1.0:free`, `stealth/glyph-cluster:free`,
`minimax/minimax-m3.1-flash:free`, `meituan/LongCat-2.0:free`; confira a lista da versão instalada). Nenhuma
mensagem a modelo pago. Duas consequências:
- **Sem `CMD_ZDR=1`**: modelo grátis não tem provedor com retenção zero, e com a variável o pedido falha (`422
  cmd_zdr_no_providers`). Pela política da Command Code, conversas com modelos grátis "may be used to improve AI
  models". Por isso a pasta de teste só tem conteúdo inventado (arquivos `a.txt` etc.), nunca código ou dado real.
- Os modelos grátis têm limite diário (ex.: 1000 pedidos/dia no Glyph Cluster): o spike inteiro cabe nisso.

Antes do passo 1, confirme por escrito com o dono:

1. que o `cmd` pode ser instalado globalmente (`npm i -g command-code`) nesta máquina;
2. que o login no `cmd` já foi feito por ele (ou que ele faz agora, interativo);
3. que as sessões de teste rodam numa pasta descartável, só com conteúdo inventado, com modelo grátis e sem `CMD_ZDR`.

Sem as três confirmações: PARADA.

## Comandos que você vai usar

| Propósito | Comando | Esperado |
|---|---|---|
| Versão | `cmd --version` | `1.9x.y` (anote) |
| Pasta de teste | `mkdir -p /tmp/cc-spike && cd /tmp/cc-spike && git init -q` | sai 0 |
| Sessão interativa | `cd /tmp/cc-spike && cmd` (num `tmux new -s cc-spike`); no TUI, `/model` → um modelo `:free` | abre o TUI |
| Sem tela | `cd /tmp/cc-spike && cmd -p "liste os arquivos" --output-format json > /tmp/cc-spike/headless.ndjson` | sai 0; a linha `{"type":"result",…}` mostra o modelo grátis |
| Testes do repo | `npm test -- server/sources/omp` | todos passam (só para provar que nada quebrou) |

## Escopo

**Pode criar** (e só isto):
- `server/sources/commandcode/fixtures/` (pasta nova) com amostras anonimizadas `.jsonl` e `.json`;
- `docs/commandcode-formato.md` (novo).

**Fora do escopo**: qualquer `.ts`, `.kt`, `.rs`; `~/.commandcode/settings.json` do dono só recebe o hook de
registro temporário do passo 3 e volta ao original no passo 7; `CHANGELOG.md` (nada visível muda).

## Git

- Worktree descartável: `git worktree add /tmp/habblaud-170 -b advisor/170-commandcode-spike producao` e trabalhe
  em `/tmp/habblaud-170` (a árvore de `~/Desenvolvimento/agentes/habblaud` tem mudanças do dono: não mexa nela).
- Commit único, estilo do repo (ex.: `docs(commandcode): registre o formato das sessões e dos hooks`). Sem push.

## Passos

### Passo 1: sessão interativa com ferramentas

No `tmux` `cc-spike`, em `/tmp/cc-spike`, escolha um modelo grátis com `/model` (anote qual e se a escolha fica
gravada para as próximas sessões e para o `-p`). Peça ao `cmd` para criar `a.txt`, ler `a.txt`, rodar `ls` e
responder "ok". Se o modelo grátis não fizer chamada de ferramenta, troque por outro grátis; se nenhum grátis usar
ferramentas, é PARADA (não troque para pago sem o dono).
Aprove o que ele pedir. Saia com o comando de sair do TUI (anote qual é).

**Verificar**: `ls -la ~/.commandcode/projects/` → existe uma pasta para `/tmp/cc-spike`; anote o nome exato (é o
slug). `ls` dentro dela → um `<id>.jsonl` novo. Anote também o que mais apareceu ali e em `~/.commandcode/sessions/`.

### Passo 2: registrar o formato da linha

Leia o `.jsonl` do passo 1 inteiro. Para cada `type` de entrada e cada `message.role`, anote: campos, formato dos
blocos de conteúdo (chamada de ferramenta, resultado, texto, raciocínio), onde ficam `usage`, `model`, `stopReason`
e erros, e se alguma linha marca fim de sessão. Responda: o arquivo é **reescrito** em algum momento (ex.: título,
migração para v3, `*.v2.bak`) ou só cresce?

**Verificar**: `wc -l` do arquivo antes e depois de sair do TUI; `node -e` lendo cada linha com `JSON.parse` → 0
erros.

### Passo 3: capturar os hooks

Crie fora do repo um script `/tmp/cc-spike/log-hook.mjs` que só copia o stdin para
`/tmp/cc-spike/hooks/<hook_event_name>-<Date.now()>.json` e sai 0 sem imprimir nada. Faça backup de
`~/.commandcode/settings.json` (`cp` para `/tmp/cc-spike/settings.json.bak`; se não existir, anote isso) e
acrescente grupos sem `matcher` para `SessionStart`, `PreToolUse`, `PostToolUse` e `Stop` chamando
`node /tmp/cc-spike/log-hook.mjs`. Abra o `cmd` de novo e aprove o hook quando ele pedir (anote **como** ele pede a
confiança e o texto exato). Repita a tarefa do passo 1, incluindo uma ferramenta que você **recusa**.

**Verificar**: `ls /tmp/cc-spike/hooks/` → ao menos um arquivo de cada um dos 4 eventos. Anote: o hook roda com que
`cwd` e que variáveis de ambiente; quanto o `cmd` espera; se o `PreToolUse` roda antes ou depois da pergunta de
aprovação no terminal; o que chega quando a ferramenta é recusada.

### Passo 4: presença e fim

Com o `cmd` aberto e parado, observe por 2 min se o `.jsonl` ou outro arquivo muda (`stat`), e se existe algum
arquivo/processo que indique "sessão aberta" (`ls -la ~/.commandcode`, `pgrep -af command-code`, `ls /proc/<pid>/fd`).
Mate o processo com `kill` (sem sair limpo) e veja o que fica no disco.

**Verificar**: anote os sinais de presença possíveis (mtime, processo, nenhum) e o que distingue saída limpa de
morte do processo.

### Passo 5: subagentes, retomada e modo sem tela

1. Peça ao `cmd` uma tarefa que use subagente (se existir; procure no `/help`). Anote onde o subagente grava
   (`parentSession` no cabeçalho? arquivo separado?).
2. Rode o comando "Sem tela" da tabela. Depois rode `cmd -p "diga ok" --session <id do passo 1> --output-format json`
   **com o TUI do passo 1 fechado**. Anote se continua o mesmo arquivo e se o `-p` dispara os hooks.
3. Rode o mesmo `--session` **com o TUI aberto em outra janela** e anote o que acontece (erro, segunda escrita,
   arquivo novo). Isto decide se o Habblaud pode mandar mensagens assim.

**Verificar**: `headless.ndjson` tem a linha final `{"type":"result",…}`; anote todos os `type` de evento vistos.

### Passo 6: decidir o canal de mensagens

Avalie, com o que viu, as três formas de entregar ao `cmd` uma mensagem digitada no escritório (o omp usa a extensão
buscando `/api/mod/inbox`; o elenco do omp abre `omp` dentro de `tmux new-session -d -s hb-<elenco>` em
`scripts/codex-bridge.ts:454-465`):

- **A — mod do Command Code** (`--mod`): o mod busca `/api/mod/inbox` e injeta a mensagem na sessão. Só vale se a
  API de mods permitir injetar mensagem de usuário numa sessão em andamento. Leia a documentação de mods
  (`cmd --help`, `/help`, https://commandcode.ai/docs) e o código do pacote se preciso.
- **B — tmux**: só para agentes que o próprio Habblaud abriu em `tmux` (`hb-<elenco>`): `tmux send-keys`. **B só
  pode ser escolhida se você provar, com o `cmd` aberto por `tmux new-session -d -s hb-teste -c /tmp/cc-spike -e HABBLAUD_CAST=teste -- command-code`,
  as quatro coisas abaixo; registre os comandos e as saídas no documento.** Faltou uma: B fica proibida.
  1. **Processo certo**: `tmux display-message -p -t =hb-teste '#{pane_pid} #{pane_dead} #{window_panes}'` dá um pid
     cuja linha de comando (Linux: `/proc/<pid>/cmdline`; macOS: `ps -o command= -p <pid>`) é o binário do Command
     Code, e o pane morre/some quando o `cmd` sai (nunca sobra um shell no lugar).
  2. **Sessão certa**: o hook do passo 3, rodando dentro desse `cmd`, vê `HABBLAUD_CAST=teste` no ambiente; e trocar
     de conversa dentro do TUI (comando de nova conversa e de retomar, se existirem) dispara um `SessionStart` com o
     `session_id` novo. Anote o `source` de cada caso.
  3. **Esperando no prompt vazio**: existe um sinal determinístico de "parado, com o campo de mensagem vazio": o
     último hook foi `Stop` ou `SessionStart` **e** as últimas linhas de `tmux capture-pane -p -t =hb-teste` casam
     com um padrão fixo (registre a expressão regular). Prove que o padrão **não** casa em: turno em andamento, pedido
     de aprovação de ferramenta aberto, menu ou diálogo aberto (ex.: `/help`, troca de modelo), texto já digitado no
     campo. Para cada caso, mostre a captura.
  4. **Confirmação pela conversa**: depois de `send-keys -l -- "<texto de teste>"` e `send-keys Enter`, uma entrada
     `message` com papel `user` e esse texto aparece no `.jsonl` daquela `session_id` em menos de 10 s; e `send-keys`
     do mesmo texto, **sem** Enter, aparece na captura do pane dentro do campo de mensagem (registre como reconhecer).
- **C — `cmd -p --session`**: só quando o TUI daquela sessão está fechado.

**Verificar**: o documento do passo 7 tem uma seção "Decisão: canal de mensagens" com a opção escolhida, o motivo e
o que foi testado. Se a escolha for B, a seção traz as provas 1–4 (comandos, saídas e a expressão regular do prompt
vazio). Se nenhuma opção ficar provada, escreva "sem canal de mensagens": o "Novo agente" do 173 continua valendo, as
mensagens não.

### Passo 7: amostras e documento

1. Copie as amostras para `server/sources/commandcode/fixtures/` com nomes no padrão do omp: `main-tools.jsonl`,
   `main-killed.jsonl` (se diferente), `main-headless.jsonl`, `sub-*.jsonl` (se houver),
   `hooks/SessionStart.json`, `hooks/PreToolUse.json`, `hooks/PostToolUse.json`, `hooks/Stop.json`,
   `hooks/PreToolUse-denied.json`, `headless.ndjson`.
2. **Anonimize**: troque caminhos de casa por `/home/user`, ids por UUIDs inventados coerentes entre arquivos, e
   remova qualquer token, e-mail, chave ou id de conta. Nenhum segredo pode entrar no repositório.
3. Escreva `docs/commandcode-formato.md`: versão do `cmd` testada; caminhos e slug (com 3 exemplos de `cwd` → pasta);
   esquema de cada tipo de linha; payload de cada hook; sinais de presença; subagentes; modo sem tela; confiança dos
   hooks; decisão do canal de mensagens; o que ficou sem resposta.
4. Restaure `~/.commandcode/settings.json` do backup (ou apague, se não existia) e apague `/tmp/cc-spike`.

**Verificar**:
- `grep -rInE 'anderson|@|sk-|token|Bearer' server/sources/commandcode/fixtures/` → nenhuma ocorrência;
- `diff ~/.commandcode/settings.json /tmp/cc-spike/settings.json.bak` antes de apagar → igual;
- `npm test -- server/sources/omp` → passa.

## Critérios de pronto

- [ ] `docs/commandcode-formato.md` existe e responde aos passos 2–6, com a seção "Decisão: canal de mensagens"
- [ ] `server/sources/commandcode/fixtures/` tem ao menos `main-tools.jsonl` e os 4 `hooks/*.json`
- [ ] Toda linha de todo `.jsonl` da pasta passa em `JSON.parse`
- [ ] A busca por segredos do passo 7 não acha nada
- [ ] `git status` na worktree mostra só os arquivos do escopo
- [ ] `settings.json` do Command Code do dono restaurado
- [ ] Linha do 170 atualizada em `plans/README.md`

## Condições de PARADA

- Qualquer um dos três pré-requisitos do dono não foi confirmado.
- Os termos da Command Code (https://commandcode.ai/terms ou equivalente) proíbem automatizar o CLI ou usar a cota do
  Go fora do uso interativo: relate com a citação; os planos 171–174 precisam ser revistos.
- O formato real **não** é JSONL com cabeçalho `type:"session"` (ex.: banco SQLite, arquivo binário): relate; o
  plano 171 foi escrito supondo JSONL que só cresce.
- O `cmd` não oferece hooks configuráveis por arquivo na versão instalada.
- Você precisaria colocar o hook de registro em pastas de projeto reais do dono.

## Notas de manutenção

- O `cmd` muda rápido (1.67 → 1.93 em dois meses). O documento deve dizer a versão testada; os planos seguintes
  pedem que o parser ignore campos e tipos desconhecidos.
- Ficou fora daqui, de propósito: cota do plano Go no Habblaud (ver "Achados anotados para depois" no índice).
