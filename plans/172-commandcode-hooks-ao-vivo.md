# Plano 172: os hooks do Command Code mandam ao escritório, na hora, o início, as ferramentas e o fim de cada turno

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. Ao terminar, atualize a
> linha deste plano em `plans/README.md`, a menos que um revisor tenha dito que cuida do índice.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat 56d36e53..HEAD -- server/http/app.ts server/codex/ mod/habblaud-codex/ scripts/codex-install.ts server/test/codex-hook.test.ts server/test/codex-install.test.ts package.json`
> Mudança esperada: nenhuma nesses arquivos além das do plano 171 (que não os toca). Se `server/http/app.ts` mudou
> perto das linhas 155-182 ou 644-661, compare com os trechos abaixo; se não baterem, é PARADA.

## Status

- **Prioridade**: P2 · **Esforço**: M · **Risco**: MED (instala hook no `~/.commandcode/settings.json` do usuário;
  hook quebrado pode atrasar o `cmd`)
- **Depende de**: `plans/171-commandcode-fonte-de-sessoes-somente-leitura.md` (DONE)
- **Categoria**: direction (recurso novo)
- **Planejado em**: commit `56d36e53`, 2026-12-02

## Por que isto importa

Depois do plano 171 o Habblaud só sabe do `cmd` pelo arquivo da conversa: o personagem demora a reagir e fica
"aberto" até 10 min depois de fechado. O `cmd` tem hooks no estilo do Claude Code (`SessionStart`, `PreToolUse`,
`PostToolUse`, `Stop`). Um hook do Habblaud que repassa esses eventos ao servidor deixa o status certo na hora:
trabalhando ao começar uma ferramenta, ocioso no fim do turno. É o mesmo desenho que o Codex já usa.

## Antes de tudo

Leia em `docs/commandcode-formato.md` (plano 170) as seções de hooks: payload de cada evento (amostras em
`server/sources/commandcode/fixtures/hooks/`), como o `cmd` pede confiança para um hook novo, quanto ele espera e se
o hook roda antes da pergunta de aprovação. Se o documento disser que o `cmd` instalado não tem hooks por arquivo, é
PARADA.

Esperado (do pacote 1.93.6): stdin `{session_id, transcript_path, cwd, hook_event_name, permission_mode}`, mais
`source` no `SessionStart`, `stop_hook_active` no `Stop`, `tool_use_id`/`tool_name`/`tool_display_name`/`tool_input`
nos de ferramenta e `tool_response` no `PostToolUse`. Configuração em `~/.commandcode/settings.json`, chave `hooks`,
grupos `{matcher?, hooks: [{type:"command", command, timeout?, async?}]}`. Confiança guardada em
`~/.commandcode/trusted-hooks.json` por impressão digital do hook.

## Estado atual (o molde do Codex)

- `mod/habblaud-codex/hook.mjs:1-28` — o hook do Codex. Regras que valem igual aqui (copie o espírito, não o código):
  ```js
  // Regras: Node puro (22+), só `node:*`, sem dependências; nunca trava nem quebra a sessão: todo erro = sair com 0 e
  // sem saída (nunca com 2, que no Codex recusa o pedido). … Nos eventos de observação, nada vai para o stdout (no
  // UserPromptSubmit e no SessionStart ele viraria contexto do modelo). Só fala com 127.0.0.1.
  // HABBLAUD_HOOK_DEBUG=1 escreve o que acontece no stderr.
  ```
  Porta lida de um arquivo em `~/.habblaud/` gravado pelo instalador (`codex-hook.json`), com `HABBLAUD_PORT` de reserva.
- `scripts/codex-install.ts:1-35` — instalador: acrescenta o grupo do Habblaud **no fim** da lista de cada evento,
  faz backup antes de gravar, reconhece o próprio grupo pelo caminho do script (`HOOK_MARK = /habblaud-codex[\\/]+hook\.mjs/`),
  não duplica, nunca grava a confiança por conta própria, comando sem opções (para a confiança não quebrar quando a
  porta muda). `install`, `uninstall`, `status`, `--dry-run`, `--port`.
- `server/codex/http.ts:9,37-79` — a rota: corpo `{account?, codexHome?, event}`, 400 sem `event.hook_event_name`,
  200 `{ok}` dizendo se a fonte aproveitou o evento:
  ```ts
  export async function handleCodexEvent(req, res, deps: { live?: CodexLive; entries: () => readonly AccountEntry[] }): Promise<void> {
    const body = parseCodexEvent(await readJson(req));
    let ok = false;
    if (deps.live) { try { ok = deps.live.applyHookEvent(codexAccountOf(deps.entries(), body.account, body.codexHome), body.event) === true; } catch (err) { log.warnOnce(…) } }
    sendJson(res, 200, { ok });
  }
  ```
- `server/http/app.ts:159-169` — rotas só locais:
  ```ts
  function isLocalOnlyPath(path: string): boolean {
    return (
      path === '/api/permissions' || … ||
      path.startsWith('/api/codex/') ||
      path.startsWith('/api/omp/') ||
      path.startsWith('/api/host/')
    );
  }
  ```
- `server/http/app.ts:644-653` — a trava da rota do Codex (copie para a nova):
  ```ts
  if (path === '/api/codex/events') {
    if (method !== 'POST') methodNotAllowed(res, 'POST');
    else if (!trusted(req) || (!deps.inDocker && !isLoopbackAddress(req.socket.remoteAddress))) {
      sendJson(res, 403, { error: denied(req, tr('eventos do Codex só são aceitos pelo próprio computador (http://localhost ou http://127.0.0.1)')) });
    } else handleCodexEvent(req, res, { live: deps.codexLive, entries: () => accounts.entriesOf('codex') }).catch((err) => fail(res, err));
    return true;
  }
  ```
  `deps.codexLive` e `deps.ompLive` ficam na interface de dependências em `server/http/app.ts:81-91`; `/api/health`
  informa `codexEvents`/`ompEvents` em `server/http/app.ts:478-479`.
- `server/sources/codex/live.ts:4-13` — a interface `CodexLive { applyHookEvent(account, input): boolean }`.
- Testes de molde: `server/codex/http.test.ts`, `server/test/codex-hook.test.ts`, `server/test/codex-install.test.ts`.
- `package.json` — scripts `codex:install|uninstall|status` com `tsx scripts/codex-install.ts <ação>`.

## Comandos que você vai usar

| Propósito | Comando | Esperado |
|---|---|---|
| Tipos | `npm run typecheck` | sai 0 |
| Testes novos | `npm test -- commandcode` | todos passam |
| Tudo | `npm test` | todos passam |
| Traduções | `npm run i18n:check -- --strict` | sai 0 |
| Instalador sem gravar | `npm run commandcode:install -- --dry-run` | mostra o diff, não grava |

## Escopo

**Pode mudar/criar**:
- `mod/habblaud-commandcode/hook.mjs` (novo)
- `scripts/commandcode-install.ts` (novo) e `package.json` (só os 3 scripts `commandcode:install|uninstall|status`)
- `server/commandcode/http.ts` e `server/commandcode/http.test.ts` (novos)
- `server/sources/commandcode/live.ts` (interface `CommandCodeLive`) e `server/sources/commandcode/source.ts`
  (implementa `applyHookEvent`), com testes
- `server/http/app.ts` (rota, `isLocalOnlyPath`, dependência `commandcodeLive`, `/api/health`), `server/index.ts`
  (passa a fonte como `commandcodeLive`)
- `server/test/commandcode-hook.test.ts`, `server/test/commandcode-install.test.ts` (novos)
- `shared/locales/{en,es,fr}.ts`, `CHANGELOG.md`, `server/README.md`, `mod/README.md`

**Fora do escopo**:
- Aprovar ou recusar ferramentas pelo escritório (`PreToolUse` com `permissionDecision`): fica para depois; o hook
  deste plano **nunca** imprime decisão nem sai com 2. Motivo: o `cmd` não tem evento de pedido de aprovação próprio
  e bloquear no `PreToolUse` muda o comportamento da sessão.
- Mensagens e Novo agente (plano 173); Zaplaud (174); `shared/world/`, `server/world/`.
- Gravar em `~/.commandcode/trusted-hooks.json`: a confiança é do usuário.
- Pastas `.commandcode/` de projetos: o instalador só mexe no `settings.json` do usuário.

## Git

- Worktree `/tmp/habblaud-172`, branch `advisor/172-commandcode-hooks`, empilhado sobre o branch do 171 se ele não
  estiver mesclado. `npm ci` antes dos testes. Commits `feat(commandcode): …`. Sem push.

## Passos

### Passo 1: a interface e a fonte aplicando eventos

Crie `server/sources/commandcode/live.ts` com `CommandCodeLive { applyHookEvent(input: Record<string, unknown>): boolean }`.
Em `CommandCodeSource` (plano 171), implemente: acha a sessão pelo `session_id` (e confere o `transcript_path`
contra a pasta da conta: caminho fora de `projects/` ⇒ ignora e devolve `false`), e aplica:
- `SessionStart`: o agente entra ocioso (mesmo sem escrita nova no arquivo); marca "batimento" agora;
- `PreToolUse`: status trabalhando, atividade da ferramenta (mesma descrição que o parser do 171 gera para o nome);
- `PostToolUse`: fecha a atividade;
- `Stop`: fim de turno, status ocioso.
Com eventos de hook chegando, a presença passa a valer pelo último evento: sem evento **nem** escrita no arquivo por
30 min, o agente sai (o `cmd` não tem evento de saída; não há batimento). Sem hook instalado, o comportamento do 171
fica igual. Evento desconhecido ou sessão desconhecida ⇒ `false`, sem lançar.

**Verificar**: `npm test -- server/sources/commandcode/source` → passa, com casos novos usando as amostras de
`fixtures/hooks/`: `SessionStart` faz entrar; `PreToolUse` ⇒ trabalhando; `Stop` ⇒ ocioso; `transcript_path` fora da
pasta ⇒ `false`.

### Passo 2: a rota

Crie `server/commandcode/http.ts` no molde de `server/codex/http.ts`: `POST /api/commandcode/events`, corpo
`{event}` (o stdin do hook, textos cortados), 400 sem `event.hook_event_name` string, 200 `{ok}`. Em
`server/http/app.ts`: acrescente `path.startsWith('/api/commandcode/')` em `isLocalOnlyPath`, a rota com a **mesma
trava** do Codex (texto do erro: `tr('eventos do Command Code só são aceitos pelo próprio computador (http://localhost ou http://127.0.0.1)')`),
`commandcodeLive?: CommandCodeLive` nas dependências e `commandcodeEvents` no `/api/health`. Em `server/index.ts`,
passe a fonte do 171 como `commandcodeLive`.

**Verificar**: `npm test -- server/commandcode` → passa, com: corpo sem `event` ⇒ 400; método GET ⇒ 405; pedido pela
porta remota ⇒ recusado (copie o caso equivalente de `server/http/remote.test.ts` ou de `server/codex/http.test.ts`);
evento válido ⇒ `{ok: true}`.

### Passo 3: o hook

Crie `mod/habblaud-commandcode/hook.mjs`, Node 22 puro, só `node:*`: lê o stdin, corta textos longos
(`tool_input`, `tool_response`) como o hook do Codex faz, manda `POST http://127.0.0.1:<porta>/api/commandcode/events`
com prazo curto (2 s) e **sai 0 sem imprimir nada**, em todos os casos (Habblaud fora do ar, erro, JSON inválido).
Porta: `~/.habblaud/commandcode-hook.json` (`{port}`), senão `HABBLAUD_PORT`, senão 4747. `HABBLAUD_HOOK_DEBUG=1`
escreve no stderr. Nunca lê nada em `~/.commandcode` além do stdin.

**Verificar**: `npm test -- server/test/commandcode-hook` → passa, no molde de `server/test/codex-hook.test.ts`:
servidor de teste recebe o evento; servidor fora do ar ⇒ sai 0 em menos de 3 s e stdout vazio; stdin inválido ⇒ sai 0.

### Passo 4: o instalador

Crie `scripts/commandcode-install.ts` no molde de `scripts/codex-install.ts` (leia o cabeçalho de comentário dele
inteiro antes): `install`, `uninstall`, `status`, `--dry-run`, `--port <n>`. Grava em
`~/.commandcode/settings.json` (cria se não existir; preserva as outras chaves e outros hooks), acrescenta no **fim**
da lista de `SessionStart`, `PreToolUse`, `PostToolUse` e `Stop` um grupo sem `matcher` com
`{type:"command", command:'node "<caminho absoluto>/mod/habblaud-commandcode/hook.mjs"', timeout: 5, async: true}`
(use `async: true` só se o documento do 170 confirmar que existe e não atrasa a sessão; senão omita), faz backup
`settings.json.habblaud-backup-<data>` antes de gravar, não duplica (reconhece pelo caminho do script), grava a porta
em `~/.habblaud/commandcode-hook.json`. Ao terminar `install`, imprime em `tr()` como aprovar o hook no `cmd`
(texto exato que o 170 registrou). `status` diz se os grupos estão lá e se o Habblaud responde. Acrescente os três
scripts no `package.json`.

**Verificar**: `npm test -- server/test/commandcode-install` → passa, no molde de `server/test/codex-install.test.ts`,
com `HOME` temporário: instala em arquivo inexistente; instala preservando hooks de terceiros; segunda instalação não
duplica; `uninstall` tira só os do Habblaud; `--dry-run` não grava.

### Passo 5: documentação e fechamento

`CHANGELOG.md` (Não lançado): `npm run commandcode:install` liga o acompanhamento ao vivo do Command Code.
`server/README.md` e `mod/README.md`: o hook, a rota, a trava local e o passo de aprovar o hook no `cmd`.

**Verificar**: `npm run typecheck && npm run i18n:check -- --strict && npm test` → tudo sai 0.

## Plano de testes

`server/sources/commandcode/source.test.ts` (eventos), `server/commandcode/http.test.ts` (rota e trava),
`server/test/commandcode-hook.test.ts` (hook), `server/test/commandcode-install.test.ts` (instalador). Moldes: os
equivalentes do Codex citados acima.

## Critérios de pronto

- [ ] `npm run typecheck`, `npm run i18n:check -- --strict` e `npm test` saem 0
- [ ] `grep -n "/api/commandcode/" server/http/app.ts` mostra a rota e a entrada em `isLocalOnlyPath`
- [ ] `grep -n "permissionDecision\|process.exit(2)" mod/habblaud-commandcode/hook.mjs` → nada
- [ ] `npm run commandcode:install -- --dry-run` roda sem gravar (confira `git status` e o `mtime` do settings)
- [ ] Nenhum arquivo de `shared/world`, `server/world`, `android`, `zaplaud-rs` mudou
- [ ] Linha do 172 atualizada em `plans/README.md`

## Condições de PARADA

- O 171 não está DONE.
- O `cmd` instalado não lê hooks de `~/.commandcode/settings.json` (o documento do 170 diz outra coisa).
- O hook precisaria de credenciais ou de ler arquivos do `~/.commandcode` para funcionar.
- O teste do hook mostra que o `cmd` espera o hook terminar e isso passa de 3 s com o Habblaud fora do ar.
- Uma verificação falha duas vezes depois de uma tentativa razoável de correção.

## Notas de manutenção

- Aprovar ferramentas pelo escritório é o próximo passo natural (`PreToolUse` com decisão), mas só se o `cmd` ganhar
  um evento de pedido de aprovação; bloquear no `PreToolUse` sem a pessoa ver no terminal confunde.
- Rodar o instalador em outra máquina exige o mesmo caminho do repo no comando; mudar o caminho pede nova aprovação
  no `cmd` (a confiança é por impressão digital do comando).
- O revisor deve conferir que o hook nunca escreve no stdout e nunca sai com código diferente de 0.
