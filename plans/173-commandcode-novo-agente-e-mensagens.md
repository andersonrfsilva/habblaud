# Plano 173: o escritório abre um agente do Command Code no host e manda mensagens a ele

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. Ao terminar, atualize a
> linha deste plano em `plans/README.md`, a menos que um revisor tenha dito que cuida do índice.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat 56d36e53..HEAD -- server/cast/launcher.ts scripts/codex-bridge.ts server/messages/ shared/types.ts client/src/ui/provider.ts client/src/ui/cast-screen.ts client/src/ui/composer-model.ts`
> Mudança esperada: `shared/types.ts` e `client/src/ui/provider.ts` (plano 171). Outras: compare com os trechos de
> "Estado atual"; se não baterem, é PARADA.

## Status

- **Prioridade**: P2 · **Esforço**: L · **Risco**: HIGH (roda o `cmd` e digita texto numa sessão do host)
- **Depende de**: `plans/170-…` (com a decisão do canal = **B, tmux**), `plans/171-…` e `plans/172-…` (DONE)
- **Categoria**: direction (recurso novo)
- **Planejado em**: commit `56d36e53`, 2026-12-02

## Por que isto importa

A cota do Command Code Go só vale dentro do CLI. Para usá-la pelo escritório e pelo celular, o Habblaud precisa
**abrir** um `cmd` no host e **mandar mensagens** a ele. O Habblaud já faz isso com o omp: o elenco ("Novo agente")
abre o `omp` numa sessão `tmux` `hb-<id>` pelo auxiliar do host (`npm run codex:bridge`). Este plano faz o mesmo com o
`cmd` e entrega mensagens digitando na sessão `tmux` com `tmux send-keys`. Só os agentes do Command Code que o
próprio Habblaud abriu recebem mensagens; um `cmd` aberto à mão no terminal continua só observado.

## Antes de tudo

1. Em `docs/commandcode-formato.md`, a seção "Decisão: canal de mensagens" precisa dizer **B (tmux)** e trazer as
   **provas 1–4** do passo 6 do plano 170 (processo certo, sessão certa, expressão regular do prompt vazio,
   confirmação pela conversa). Se disser A (mod) ou C (`cmd -p --session`), é PARADA: o advisor reescreve. Se disser
   "sem canal de mensagens", ou se faltar qualquer uma das provas 1–4: faça **só** os passos 1, 2, 5 (sem a parte de
   mensagens) e 6; **não** faça os passos 3 e 4; `runtimeAllowsMessages` continua falso para `commandcode`; anote
   "mensagens: não, sem prova de entrega segura" na linha do índice.
2. Anote do documento: como o `cmd` recebe um prompt inicial na linha de comando (posicional? flag?), como retoma
   (`--session <id>`), se texto com quebra de linha digitado no TUI envia antes da hora, o comando de sair, a
   expressão regular do prompt vazio e como reconhecer texto digitado no campo.

## Estado atual

- `scripts/codex-bridge.ts:410-477` — `castRound`: o auxiliar busca trabalhos em `/api/host/cast/poll`, valida
  cada campo e abre o `omp` no `tmux`. Trecho que serve de molde:
  ```ts
  const name = `hb-${job.cast}`;
  …
  const args = ['new-session', '-d', '-s', name, '-c', folder, '-e', `HABBLAUD_CAST=${job.cast}`, '-e', `PI_CODING_AGENT_DIR=${job.agentDir}`, '-e', `HABBLAUD_PORT=${opts.port}`];
  …
  args.push('--', opts.omp);
  if (typeof job.model === 'string') args.push('--model', job.model);
  if (typeof job.instructionsFile === 'string') args.push('--append-system-prompt', job.instructionsFile);
  if (typeof job.resume === 'string') args.push('--resume', job.resume);
  if (typeof job.prompt === 'string' && job.prompt) args.push(job.prompt);
  await run(opts.tmux, args);
  ```
  Antes disso ele recusa `prompt` que começa com `-` e `resume` fora de `/^[0-9a-f][0-9a-f-]{7,199}$/i`; `op: 'stop'`
  faz `tmux kill-session -t =hb-<cast>` (serve igual para o `cmd`).
- `server/cast/launcher.ts:105-121` — `startNew`: valida `account`, `model`, `prompt` (≤ `PROMPT_MAX`, sem `-` no
  começo), `session`/`room` para retomar, exige o auxiliar presente (`503 'auxiliar do host desligado (npm run codex:bridge)'`)
  e enfileira `{id, op:'start', cast:'novo-<8 hex>', folder, agentDir, resume?, prompt?}`. Hoje o runtime é omp, ou
  ZeroClaw quando configurado (`this.opts.zeroclaw`). O personagem vira "aberto" quando aparece um agente com
  `a.cast === <cast>`: no omp quem informa o `cast` é a extensão, que lê `HABBLAUD_CAST` do ambiente.
- `server/messages/registry.ts:14-19,321-342` — como o Codex recebe mensagens sem plugin: um entregador
  (`server/messages/codex.ts`, `codex queue …`) que o servidor roda direto no modo Node; `canMessage` do Codex =
  entregador disponível + agente principal presente:
  ```ts
  canMessage(agentId: string): boolean {
    const a = this.opts.office.get(agentId);
    if (a?.provider === 'codex') return this.codexAvailable() && present(a) && a.kind === 'main';
    …
  ```
  `unavailableReason` (`:183-192`) dá o texto de "não recebe agora" por provedor.
- `server/messages/codex.ts:1-30` — o molde do entregador: `execFile` sem shell, prazo, validação do id, só a 1ª
  linha do stderr no erro, texto nunca no log.
- `client/src/ui/provider.ts:12-14` — a página só deixa mandar para provedores listados:
  ```ts
  export function runtimeAllowsMessages(provider: unknown): boolean {
    return provider === undefined || provider === 'claude' || provider === 'codex' || provider === 'omp' || provider === 'zeroclaw';
  }
  ```
- `client/src/ui/cast-screen.ts` — tela do elenco/"Novo"; textos como `tr('Abrindo o omp no host…')` (linhas ~139,
  ~171) e a lista de contas do omp (~262). Leia o arquivo inteiro antes do passo 5.

## Comandos que você vai usar

| Propósito | Comando | Esperado |
|---|---|---|
| Tipos | `npm run typecheck` | sai 0 |
| Testes | `npm test -- server/cast server/messages server/codex server/test/codex-bridge client/src/ui` | passam |
| Tudo | `npm test` | passa |
| Traduções | `npm run i18n:check -- --strict` | sai 0 |

## Escopo

**Pode mudar/criar**:
- `shared/types.ts` (campo `runtime?: 'commandcode'` no trabalho do elenco e o que decorrer)
- `server/cast/launcher.ts`, `server/cast/launcher.test.ts`
- `scripts/codex-bridge.ts`, `server/test/codex-bridge.test.ts`
- `server/messages/commandcode.ts` e `server/messages/commandcode.test.ts` (novos), `server/messages/registry.ts`,
  `server/messages/registry.test.ts`
- `server/sources/commandcode/source.ts` (usar o `cast` vindo do hook) e `mod/habblaud-commandcode/hook.mjs`
  (mandar `HABBLAUD_CAST`), com seus testes
- `server/index.ts`, `server/config.ts` (variáveis novas abaixo)
- `client/src/ui/provider.ts`, `client/src/ui/cast-screen.ts`, `client/src/ui/composer-model.ts` e testes vizinhos
- `shared/locales/{en,es,fr}.ts`, `CHANGELOG.md`, `server/README.md`

**Fora do escopo**:
- Mensagens para um `cmd` aberto à mão (sem `tmux hb-*`): continua só observado.
- Anexos, modos de entrega (`steer`/`aside`), troca de modelo/raciocínio, parar turno: recuse com 400 e texto claro.
- Docker: no Docker o servidor não roda `tmux` do host; nada novo para Docker.
- `android/`, `zaplaud-rs/` (plano 174), `shared/world/`, `server/world/`.
- `cmd --yolo` ou qualquer flag que pule aprovações: **nunca** passe.

## Git

- Worktree `/tmp/habblaud-173`, branch `advisor/173-commandcode-mensagens`, empilhado sobre o branch do 172 se não
  mesclado. `npm ci`. Commits `feat(commandcode): …`. Sem push.

## Passos

### Passo 1: o hook informa o personagem

Em `mod/habblaud-commandcode/hook.mjs`, mande também `cast: process.env.HABBLAUD_CAST` (só se casar com
`/^[a-z0-9-]{1,40}$/`). Na fonte (`applyHookEvent`), guarde o `cast` no agente da sessão, como a fonte do omp faz
com o evento da extensão (procure `cast` em `server/sources/omp/source.ts`).

**Verificar**: `npm test -- server/test/commandcode-hook server/sources/commandcode/source` → passa, com caso novo:
evento com `cast: 'novo-1a2b3c4d'` ⇒ agente com `cast` igual; `cast` inválido ⇒ ignorado.

### Passo 2: o elenco abre o `cmd`

Em `shared/types.ts`, acrescente ao tipo do trabalho do elenco (procure `CastJob` e `CastJobInfo`) o campo opcional
`runtime?: 'commandcode'` (ausente = omp, como hoje). Em `server/cast/launcher.ts`, `startNew` aceita
`body.runtime === 'commandcode'`: só quando a fonte do Command Code está ligada (passe um `commandcode?: boolean` nas
opções); recusa `model` e `account` com esse runtime (422); enfileira
`{id, op:'start', runtime:'commandcode', cast, folder, resume?, prompt?}` sem `agentDir`. `start(id, …)` (personagem do
elenco) fica só omp/ZeroClaw neste plano.

Em `scripts/codex-bridge.ts` (`castRound`), para `job.runtime === 'commandcode'`:
- binário: `HABBLAUD_COMMANDCODE_BIN` (absoluto) ou `command-code` do PATH (use o nome `command-code`, não `cmd`, que
  colide com o `cmd.exe` do Windows); sem binário ⇒ erro `tr('Command Code não encontrado no host')`;
- `tmux new-session -d -s hb-<cast> -c <folder> -e HABBLAUD_CAST=<cast> -e HABBLAUD_PORT=<porta> -e CMD_ZDR=1 -- <bin> …`
  com `--session <resume>` quando houver e o prompt inicial do jeito que o 170 registrou. `CMD_ZDR=1` sempre, a menos
  que `HABBLAUD_COMMANDCODE_ZDR=0` no ambiente do auxiliar;
- mesmas validações do omp (pasta absoluta que existe, `prompt` sem `-` no começo, `resume` no formato de id do `cmd`
  que o 170 registrou).

**Verificar**: `npm test -- server/cast/launcher server/test/codex-bridge` → passa, com casos: runtime commandcode
desligado ⇒ 422; com `model` ⇒ 422; trabalho enfileirado sem `agentDir`; o auxiliar monta exatamente os argumentos
acima (teste com `run` falso, no estilo dos testes do `castRound` do omp); `prompt` com `-` ⇒ recusado.

### Passo 3: o entregador por tmux, com portão e confirmação

Por que o portão: `hb-<cast>` existir não prova nada. O `cmd` pode ter saído (sobrando outro processo), ter trocado
de conversa dentro do TUI, estar no meio de um turno, num pedido de aprovação ou num menu. Um `Enter` digitado aí
aprova uma ferramenta, escolhe uma opção ou manda o texto para a conversa errada. Por isso o entregador só digita
quando **todas** as checagens passam, e só chama de entregue o que aparecer na conversa certa.

Crie `server/messages/commandcode.ts` no molde de `server/messages/codex.ts`:
`createCommandCodeDelivery({tmux, bin, promptPattern, inputPattern})`, com `send({cast, sessionId, text})`. Tudo com
`execFile` (sem shell) e prazo de 5 s por comando. Ordem obrigatória; qualquer falha para sem digitar nada:

1. `cast` casa com `/^[a-z0-9-]{1,40}$/`, `sessionId` com o formato de id do `cmd`; senão recusa sem rodar nada.
2. **Processo**: `tmux display-message -p -t =hb-<cast> '#{pane_pid} #{pane_dead} #{window_panes}'` ⇒ exatamente 1
   pane, `pane_dead` = 0, e a linha de comando do `pane_pid` (Linux `/proc/<pid>/cmdline`; macOS
   `ps -o command= -p <pid>`) contém o binário do Command Code que o auxiliar usou (`bin`). Senão:
   `tr('a sessão do Command Code aberta pelo Habblaud não está mais rodando o Command Code')`.
3. **Prompt vazio**: `tmux capture-pane -p -t =hb-<cast>` e as últimas linhas não vazias casam com `promptPattern`
   (a expressão regular do 170, como constante no código, com comentário citando a versão do `cmd` testada). Senão:
   resultado `busy` (não é falha: a mensagem continua na fila e tenta de novo na próxima rodada, até o prazo de
   fila que o registro já aplica).
4. `tmux send-keys -t =hb-<cast> -l -- <texto>`.
5. **Texto no campo**: nova `capture-pane`; o texto (ou o começo dele, como o 170 registrou) aparece no campo de
   mensagem conforme `inputPattern`. Senão **não** aperte Enter: falha
   `tr('o Command Code não mostrou a mensagem no campo; nada foi enviado')`.
6. `tmux send-keys -t =hb-<cast> Enter`.

Texto com `\n`: se o 170 registrou que quebra de linha envia antes da hora, recuse (400,
`tr('mensagens ao Command Code vão em uma linha só')`). Texto nunca no log.

**Verificar**: `npm test -- server/messages/commandcode` → passa, com `execFile` falso: argumentos exatos de cada
comando; pane morto, 2 panes ou `pane_pid` de um shell ⇒ falha sem `send-keys`; captura de turno em andamento, de
aprovação aberta, de menu e de campo já preenchido (use as capturas que o 170 gravou em `fixtures/`, se gravou; senão
copie as do documento) ⇒ `busy` sem `send-keys`; texto não aparece no campo ⇒ falha **sem** `Enter`.

### Passo 4: o registro entrega e confirma pela conversa

Em `server/messages/registry.ts`:
- `canMessage` de `provider === 'commandcode'` = agente principal presente, **com `cast`**, entregador disponível
  (modo Node, `tmux` achado; no Docker, falso) **e** o último evento de hook do agente é `Stop` ou `SessionStart`
  (ocioso pelos hooks do 172, sem ferramenta aberta). `reachable()` inclui esses agentes.
- A fonte do Command Code (`applyHookEvent`) guarda, por `cast`, o `session_id` do último `SessionStart`: o vínculo
  `cast → sessão`. Entrega só se `expectedSessionId` da mensagem (obrigatório para este provedor) = `sessionId` do
  agente = vínculo atual do `cast`. Se o vínculo mudou depois que a mensagem entrou na fila, a mensagem **falha**
  (`tr('a conversa do Command Code mudou; mande de novo')`), como o registro já faz quando a conversa troca.
- `unavailableReason` ganha os casos do Command Code (`tr('o Habblaud só manda mensagens a agentes do Command Code que ele mesmo abriu')`
  e `tr('o Command Code está ocupado; a mensagem sai quando ele parar')`).
- Pedido com anexos, `deliverAs` ou controle para esse provedor ⇒ `InvalidRequest` com texto claro.
- Estados: depois do `Enter`, a mensagem fica `sent`; só vira `delivered` quando a fonte do 171 ler, **no `.jsonl`
  daquela sessão**, uma entrada `message` de papel `user` cujo texto bate com o enviado (compare o texto inteiro, ou
  o hash dele guardado só em memória) em até 15 s. Sem isso: `failed` com `tr('o Command Code não confirmou a mensagem')`.
  Exponha na fonte um método pequeno para isso (ex.: `userMessageSince(sessionId, sinceMs, textHash)`), sem guardar o
  texto em disco.

Ligue em `server/index.ts`.

**Verificar**: `npm test -- server/messages/registry server/sources/commandcode/source` → passa, com casos: sem
`cast` ⇒ não recebe; último hook `PreToolUse` ⇒ não recebe; vínculo `cast → sessão` mudou ⇒ `failed`; `busy` do
entregador ⇒ continua `queued`; `Enter` dado e a entrada de usuário aparece no arquivo ⇒ `delivered`; não aparece em
15 s ⇒ `failed`; com anexo ⇒ 400.

### Passo 5: página

`runtimeAllowsMessages` aceita `'commandcode'`; `runtimeAllowsControl`, `runtimeAllowsDeliveryModes`,
`runtimeAllowsOmpTools` e `runtimeAllowsContext` continuam falsos para ele. Em `client/src/ui/cast-screen.ts`, o
"Novo" oferece "Command Code" quando o servidor informar que a fonte está ligada (use o que o snapshot já traz das
contas: existe conta com `provider: 'commandcode'`), mandando `runtime: 'commandcode'` em `POST /api/cast/new`, sem
escolha de modelo nem de conta; textos de espera `tr('Abrindo o Command Code no host…')`. Em
`client/src/ui/composer-model.ts`, confira que nenhum texto de "não recebe" cai no do Claude para esse provedor.

**Verificar**: `npm test -- client/src/ui` → passa, com casos novos em `provider.test.ts` (as cinco funções acima) e
no teste da tela do elenco, se existir.

### Passo 6: documentação e fechamento

`CHANGELOG.md` (Não lançado): "Novo agente" abre o Command Code no host (com `npm run codex:bridge`) e o escritório
manda mensagens a ele. `server/README.md`: `HABBLAUD_COMMANDCODE_BIN`, `HABBLAUD_COMMANDCODE_ZDR`, a regra "só os
abertos pelo Habblaud" e o motivo (`CMD_ZDR=1` por padrão: sem ele a Command Code guarda os prompts por até 30 dias).

**Verificar**: `npm run typecheck && npm run i18n:check -- --strict && npm test` → tudo sai 0.

## Plano de testes

`server/messages/commandcode.test.ts` (novo); casos novos em `server/cast/launcher.test.ts`,
`server/test/codex-bridge.test.ts`, `server/messages/registry.test.ts`, `server/test/commandcode-hook.test.ts`,
`server/sources/commandcode/source.test.ts`, `client/src/ui/provider.test.ts`. Nenhum teste roda `tmux` ou o `cmd`
de verdade: use os `run`/`execFile` falsos que os testes vizinhos já usam.

## Critérios de pronto

- [ ] `npm run typecheck`, `npm run i18n:check -- --strict` e `npm test` saem 0
- [ ] `grep -n "yolo" scripts/codex-bridge.ts server/messages/commandcode.ts` → nada
- [ ] `grep -n "CMD_ZDR=1" scripts/codex-bridge.ts` → presente
- [ ] Nenhum arquivo de `android`, `zaplaud-rs`, `shared/world`, `server/world` mudou
- [ ] Linha do 173 atualizada em `plans/README.md`

## Condições de PARADA

- A decisão do 170 é A ou C, ou 171/172 não estão DONE. (Decisão "sem canal de mensagens" ou provas 1–4 incompletas
  **não** é PARADA: siga o item 1 de "Antes de tudo" e entregue só o "Novo agente".)
- O `cmd` não aceita prompt inicial nem retomada pela linha de comando e o 170 não registrou alternativa.
- Entregar exigiria passar `--yolo` ou outra flag que pule aprovações.
- Qualquer checagem do passo 3 exigiria afrouxar o portão (ex.: aceitar mais de um pane, apertar Enter sem ver o
  texto no campo, chamar de entregue sem a entrada no `.jsonl`).
- `tmux send-keys` com `-l` não chega ao campo de texto do TUI do `cmd` (o 170 deve ter provado; se não provou, PARE
  e peça ao dono um teste manual).
- Uma verificação falha duas vezes depois de uma tentativa razoável de correção.

## Notas de manutenção

- Digitar no `tmux` depende do TUI do `cmd`: atualização dele pode mudar atalhos (ex.: Enter vs. Ctrl+Enter). O teste
  manual do roteiro do 170 deve ser refeito a cada atualização grande.
- O portão do passo 3 reduz, mas não zera, a janela entre conferir o prompt e apertar Enter: se a pessoa digitar no
  mesmo `tmux` ao mesmo tempo, o texto mistura. A conferência do texto no campo (passo 3, item 5) e a confirmação pela
  conversa (passo 4) pegam esse caso como falha; não tente "limpar" o campo com `C-u` ou similar.
- Modelos grátis do Command Code não têm retenção zero: com `CMD_ZDR=1` (padrão do auxiliar) eles falham. Quem
  quiser usar modelo grátis num agente aberto pelo Habblaud precisa de `HABBLAUD_COMMANDCODE_ZDR=0`, e aí a conversa
  pode ir para treino. Documente isso no `server/README.md`.
- O revisor deve conferir: texto do usuário nunca no log; `tmux` só com `-t =hb-<cast>` validado; nenhum caminho de
  shell (`exec` com string) foi introduzido.
