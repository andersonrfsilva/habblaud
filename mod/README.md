# Plugins do Claude Code do Habblaud

O repositório é também um marketplace de plugins do Claude Code: `.claude-plugin/marketplace.json` (na raiz)
lista o marketplace `habblaud` com três plugins, um em cada pasta daqui: o mod `habblaud` (só observa),
`habblaud-permissoes` (responder permissões pelo escritório) e `habblaud-mensagens` (mandar mensagens pelo
escritório). O `npm run mod:install` instala os três; `--sem-permissoes` e `--sem-mensagens` deixam o seu de fora.
As versões acompanham o `package.json` (o teste `server/test/mod.test.ts` falha se divergirem).

Testado com o **Claude Code 2.1.293** (o `habblaud-mensagens`, por enquanto só pelo `claude plugin test` do
2.1.295). Mods (hooks em TypeScript carregados pelo próprio Claude Code) existem a partir da 2.1.287; a API ainda é
"early access" e pode mudar entre versões. Em versões anteriores, use os instaladores de sempre
(`npm run usage:install` e `npm run hooks:install`); mandar mensagens pelo escritório só existe com o mod. A
instalação está no README principal.

## `habblaud` — o mod

`habblaud/hooks/register.ts`, um módulo só, sem build. Liga cada sessão ao escritório sem ler a conversa:

- **Uso do plano (5h e semanal):** no início da sessão e a cada `session.measure` (depois de cada turno e quando
  um limite anda um ponto) lê `$.session.usage().rateLimits` e grava `~/.habblaud/usage/<conta>.json` (ou em
  `HABBLAUD_USAGE_DIR`) no mesmo formato do tap de statusline, mais `"source": "mod"`. Substitui o
  `npm run usage:install`: o seu statusline fica intocado. A conta é a pasta de `CLAUDE_CONFIG_DIR` (o primeiro
  item) ou `~/.claude` (`~` é o `HOME`; no Windows sem ele, o `USERPROFILE`). Valores iguais gravados há menos de
  10 s não são regravados; falha ao gravar = silêncio.
- **"Precisa de você" embaixo do prompt:** a cada 5 s pergunta ao Habblaud local
  (`GET http://127.0.0.1:<HABBLAUD_PORT ou 4747>/api/mod/summary`) quem está esperando, já sem esta sessão e os
  subagentes dela, e mostra `🏢 Valentina precisa de você em loja-virtual` ou
  `🏢 2 precisam de você: Valentina (loja-virtual), Elias (app-mobile)` (até 3 nomes, depois "e mais N").
  Ninguém esperando ou Habblaud fora do ar: a linha some; fora do ar, as perguntas passam a ser a cada 30 s até
  ele voltar. Só em sessões que desenham (no `claude -p` não pergunta nada).
- **`/habblaud`:** resumo do escritório inteiro, respondido pelo próprio mod (não chama o modelo, não gasta uso):

  ```
  Habblaud 0.3.0 em http://localhost:4747
  7 agentes · 3 trabalhando · 2 precisam de você
  ✋ Valentina (loja-virtual): aprovar uma permissão · dá para responder pelo escritório
  ✋ Elias (app-mobile): responder no terminal
  ```

  Fora do ar: `O Habblaud não respondeu em http://localhost:4747. Para subir: npm run docker:up na pasta do Habblaud.`

### O que ele acessa

Saída de `claude plugin validate --strict mod/habblaud` (a análise estática que o Claude Code faz antes de
carregar o módulo; nada fora desta lista é chamado):

```
❯ ./register.ts hooks: session.start, session.measure, command.run{command=habblaud}
❯ ./register.ts answers its own command: command.run{command=habblaud}
❯ ./register.ts calls: $.clock.after (via askHabblaud), $.clock.every (via schedule), $.clock.now (via writeUsage), $.command.register, $.env.get (via readEnv), $.fs.write (via writeUsage), $.http.fetch (via askHabblaud), $.session.id (via poll), $.session.surfaces (via poll), $.session.usage, $.ui.status (via setStatus)
❯ ./register.ts env writes: nothing
❯ ./register.ts env reads: CLAUDE_CONFIG_DIR, HABBLAUD_PORT, HABBLAUD_USAGE_DIR, HOME, USERPROFILE
```

Em palavras: só observa (nenhum hook decide nada: não aprova ferramentas, não muda prompts, não lê mensagens),
grava um único arquivo (o de uso), fala só com `127.0.0.1` e lê cinco variáveis de ambiente. `$.clock.after` é o
prazo de 2 s de cada pergunta ao Habblaud (`$.http.fetch` não aceita AbortSignal).

## `habblaud-permissoes` — responder permissões pelo escritório

Um hook `PermissionRequest` comum (sem mod), em `habblaud-permissoes/hooks/hooks.json`:

```json
{ "matcher": "*", "hooks": [{ "type": "command", "command": "node \"${CLAUDE_PLUGIN_ROOT}/hooks/permission-hook.mjs\"", "timeout": 86430, "statusMessage": "Aguardando resposta no Habblaud" }] }
```

O script `hooks/permission-hook.mjs` é o mesmo que o `npm run hooks:install` instala (fonte única; Node puro, só
`node:*`, porque o Claude Code copia apenas a pasta do plugin para o cache). Ele manda o pedido ao Habblaud local
e espera a resposta por até 5 min; o diálogo continua no terminal e vale o que você responder primeiro. Sem o
Habblaud no ar ou sem nenhuma página aberta, sai na hora. Porta: `HABBLAUD_PORT` (padrão 4747); espera:
`HABBLAUD_PERMISSION_TIMEOUT` (padrão 300 s, até 86400 s = 24 h; o tempo limite do hook no plugin é 86430 s). Para aprovar
pelo celular longe do computador, ponha `"env": { "HABBLAUD_PERMISSION_TIMEOUT": "86400" }` no `settings.json` da
conta: vale para as sessões abertas depois. Subagentes em segundo plano só mostram o diálogo quando o hook termina,
por isso o padrão continua 5 min. Precisa de `node` 22+ no `PATH` da sessão.

`claude plugin validate --strict mod/habblaud-permissoes`: `✔ Validation passed` (o validador também confere o
esquema do `hooks.json`).

## `habblaud-mensagens` — mensagens pelo escritório

`habblaud-mensagens/hooks/register.ts`, um módulo só, sem build. Leva para a sessão o que você digita no escritório
(no painel do agente ou no terminal da tecla T), como se você tivesse digitado no terminal:

- **Busca:** a cada 2 s, só em sessões que desenham (no `claude -p` não pergunta nada),
  `POST http://127.0.0.1:<HABBLAUD_PORT ou 4747>/api/mod/inbox` com `{session, account}`. A pergunta também marca a
  sessão como presente: é ela que mostra, na página, a caixa de mensagem do agente (sem o plugin, a página dá a dica
  de instalar). Fora do ar, ou respondendo outra coisa (403 com as mensagens desligadas, 404 numa versão sem a
  rota), passa a perguntar a cada 30 s até ele voltar.
- **Entrega:** cada mensagem, na ordem, vai por `$.prompt.submit({ text, asUser: true })`. O modelo lê o texto como
  seu, sem o "The habblaud-mensagens plugin sent a message" (o registro da sessão ainda diz que veio do plugin), e o
  texto vai exatamente como foi digitado. Com a sessão no meio de um turno, o Claude Code guarda o prompt e o roda
  num turno só dele quando o atual terminar (um prompt de plugin nunca entra no meio do turno, como um digitado
  pode entrar). Um hook que recuse a mensagem (`{drop}`) ou uma exceção viram falha, com o motivo, na página.
- **Confirmação:** um `POST /api/mod/inbox/ack` com o resultado de cada uma (`{session, results: [{id, ok, error?}]}`).
  A espera por mensagem é de no máximo 2 s: passou disso, a sessão está ocupada, a mensagem está na fila dela e
  conta como entregue (as seguintes vão em seguida, na ordem). Assim uma rodada nunca passa de uns poucos segundos e
  a presença (10 s) e a confirmação (30 s) do servidor não vencem com a sessão ocupada; o preço é que uma recusa
  depois desses 2 s não chega à página.

Fica separado do mod `habblaud` de propósito: aquele só observa; este age, digitando na sessão em seu nome. Para
ficar sem ele: `npm run mod:install -- --sem-mensagens` (um já instalado continua; para tirar:
`claude plugin uninstall habblaud-mensagens@habblaud`). O `npm run docker:up` atualiza o plugin de quem já o tem,
mas não o instala sozinho: numa conta com o mod e sem ele, só dá a dica de rodar o `npm run mod:install`.

### O que ele acessa

Saída de `claude plugin validate --strict mod/habblaud-mensagens`:

```
❯ ./register.ts hooks: session.start
❯ ./register.ts calls: $.clock.after (via waitAtMost), $.clock.every (via schedule), $.env.get (via readEnv), $.http.fetch (via postJson), $.prompt.submit (via submitOne), $.session.id (via round), $.session.surfaces (via round)
❯ ./register.ts env writes: nothing
❯ ./register.ts env reads: CLAUDE_CODE_ENTRYPOINT, CLAUDE_CONFIG_DIR, HABBLAUD_PORT, HOME, USERPROFILE
```

Em palavras: um hook só (`session.start`, que liga o relógio das rodadas); a única ação na sessão é o
`$.prompt.submit` das mensagens; não lê a conversa, não grava arquivo nenhum, fala só com `127.0.0.1` e lê quatro
variáveis de ambiente (a conta sai do `CLAUDE_CONFIG_DIR`, como no mod). `$.clock.after` é o prazo de 2 s de cada
pedido ao Habblaud e de cada `$.prompt.submit`.

Porta: `HABBLAUD_PORT` (padrão 4747). Precisa do Claude Code 2.1.287+ e de um Habblaud com as mensagens ligadas: a
mesma trava do terminal e das permissões (porta presa ao `127.0.0.1` e cabeçalho Host local) e `HABBLAUD_MENSAGENS`
não desligado (`0`, `false`, `off` ou `no` desligam). Qualquer processo desta máquina que fale com o Habblaud
consegue mandar uma mensagem às sessões com o plugin: por isso a trava local.

## `habblaud-commandcode` — o mod do Habblaud no Command Code

Rode `npm run commandcode:install` no computador do Command Code. O instalador grava
`~/.commandcode/mods/habblaud.ts`, uma linha que reexporta `habblaud-commandcode/habblaud.ts` deste repositório
(um `git pull` atualiza o mod sem reinstalar), grava a porta em `~/.habblaud/commandcode-mod.json` (use
`-- --port <n>`) e tira do `~/.commandcode/settings.json`, com backup, os hooks de shell que versões anteriores
gravavam, preservando os de terceiros. Os mods do usuário carregam em toda sessão nova, sem pergunta de confiança.
`npm run commandcode:status` diz se o arquivo existe e aponta para este repositório;
`npm run commandcode:uninstall` apaga só esse arquivo. Para testar sem instalar:
`command-code --mod mod/habblaud-commandcode/habblaud.ts`.

O mod roda no Node do `cmd` (API de mods 1.96, experimental) e faz pelo Command Code o que a extensão do omp faz:
eventos com batimento de 10 s para `POST /api/commandcode/events`, caixa de entrada (`POST /api/mod/inbox` →
`cmd.sendUserMessage` → `POST /api/mod/inbox/ack`), troca de modelo e raciocínio, `/compact`, comandos `/` e permissões. Tudo
por `127.0.0.1`, com prazo de 2 s por pedido; nenhum erro chega ao `cmd`. A porta vem de `HABBLAUD_PORT` no
ambiente do `cmd`, de `~/.habblaud/commandcode-mod.json` ou de 4747.

- **Modos de envio** (agente ocupado): "Enfileirar" espera o turno; "Acrescentar agora" usa o `steer` do `cmd`
  (depois da ferramenta atual); "Mudar direção" manda um `Esc`, espera o `run_end` (até 3 s) e envia já parado. Fora
  do tmux, com pergunta, permissão ou compactação, vale o `steer`.
- **Sugestões da próxima mensagem:** 1 s depois do turno, se o servidor pedir, uma chamada ao modelo pedido (sem
  escolha, `Qwen/Qwen3.7-Flash`) com os últimos 6 000 caracteres da conversa, segredos mascarados, e no máximo 1 500 tokens de resposta. Só com
  retenção zero (`CMD_ZDR=1` enquanto a chamada dura) e preço até o teto do pedido, conferidos no catálogo
  (a lista do que dá para escolher vai no evento `suggest_models`); preço maior, modelo sem ZDR ou catálogo fora do ar param as sugestões. Qualquer atividade cancela a chamada e
  devolve o `CMD_ZDR` antes.
- **Recarga automática:** o `cmd` recarrega o mod a cada arquivo gravado na pasta dele. Por isso o mod nunca grava
  em disco (a porta fica fora da pasta de mods).
- **Parar:** a API não tem um Esc. O STOP do escritório faz o turno acabar depois da etapa atual
  (`shouldStopAfterTurn`), bloqueia as ferramentas que faltam (`beforeToolCall`) e, se o `cmd` for o processo do próprio
  pane do tmux, manda um `Esc` a esse pane para parar na hora. Nunca manda `Enter`.
- **Prompt do sistema:** o mod acrescenta a instrução de entrega de arquivos, a leitura de `skill://nome` e as instruções do
  personagem (`HABBLAUD_INSTRUCTIONS_FILE`).
- **Modo plano:** `enter_plan_mode`, `exit_plan_mode` e `plan_review` viram perguntas no escritório. É por instrução: o `cmd`
  não bloqueia a escrita como no modo plano real, que continua sendo respondido no terminal.
- **Alertas de segurança** (comando destrutivo, arquivo sensível): viram pergunta no escritório, com o comando na conversa.
  Dá para aprovar ou recusar, com ou sem instrução. O `cmd` ignora o `allow` de um mod: a aprovação aperta `1` no diálogo
  dele, uma vez, conferido no pane. Fora do tmux, ou com o comando cortado na conversa, só se aprova no terminal.
- **Fila:** as mensagens entregues com o agente ocupado saem da lista quando o `cmd` as lê (`onDrained`).
- **Variáveis** (no ambiente do `command-code`): `HABBLAUD_PORT`; `HABBLAUD_CAST` (membro do elenco, posto pelo
  `npm run codex:bridge`); `HABBLAUD_COMMANDCODE_PERMISSOES=1` liga as permissões pelo escritório;
  `HABBLAUD_COMMANDCODE_PERMISSAO_MS` (padrão 120 000) é a espera pela decisão antes de devolver o pedido ao
  terminal; `HABBLAUD_HOOK_DEBUG=1` escreve os erros no stderr.
- **Contrato:** `npm run commandcode:contract` confere, sem conta nem inferência, se o `cmd` instalado ainda tem o que o
  mod usa.
- **Fora:** conversa nova e retomar outra conversa na mesma sessão; o elenco faz isso reabrindo o terminal.

## Desenvolver

```bash
claude --plugin-dir mod/habblaud                     # carrega o mod numa sessão, sem instalar (recarrega ao salvar)
claude -p "/habblaud" --plugin-dir mod/habblaud      # testa o comando sem sessão interativa (não chama o modelo)
cd mod/habblaud && claude plugin test                # testes do mod (tests/*.test.ts), sem sessão, login nem rede
cd mod/habblaud-mensagens && claude plugin test      # idem para o plugin de mensagens
claude plugin validate --strict mod/habblaud         # análise estática + manifesto (idem para as outras pastas e .)
npx tsc -p mod/habblaud                              # tipos (depois de carregar o mod uma vez com --plugin-dir)
```

Ao carregar um mod, o Claude Code grava os tipos da versão instalada em `<pasta>/.claude-plugin/types/` e um
`<pasta>/tsconfig.json` que os estende; os dois são gerados e ficam fora do git (`mod/.gitignore`). Os testes dos
mods importam `claude-code/testing` e só rodam pelo `claude plugin test`: o `npm test` (vitest) e o
`npm run typecheck` não olham esta pasta.
