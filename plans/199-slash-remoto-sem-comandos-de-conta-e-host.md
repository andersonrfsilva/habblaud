# Plan 199: Slash remoto do Zaplaud não dispara comandos nativos de conta, publicação, host ou encerramento do omp

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 199 em `plans/README.md`.
>
> **Drift check (rode primeiro)**: `git -C ~/Desenvolvimento/agentes/habblaud diff --stat 361b4330..HEAD -- mod/habblaud-omp/habblaud.ts server/test/omp-extension.test.ts docs/zaplaud-paridade.md`
> Se mudou, compare com "Estado atual"; divergência = STOP.

## Status

- **Priority**: P3
- **Effort**: S
- **Risk**: LOW (só a extensão do omp; o servidor já confia no catálogo que ela publica)
- **Depends on**: none. **O Passo 4 (publicar) é ação de produção e exige autorização expressa do dono.**
- **Category**: security
- **Planned at**: commit `361b4330`, 2026-12-17
- **Origem**: auditoria Codex 2026-12-10 a 16 (`_geral/dados/entregas/auditoria-codex-2026-12-10a16.md`), achado
  HB-12 (LOW) e, do lado consumidor, OMP-01 (a API `submitSlashCommand` do fork do omp aceita qualquer slash nativo).

## Why this matters

O Zaplaud manda comandos `/…` para a TUI do omp pela extensão (`control.slash`). Hoje a extensão publica e aceita
**todos** os comandos nativos que `getBuiltinSlashCommands()` lista, mais os de extensão e prompt. Com o recurso
`terminal` liberado no acesso remoto (é o caso do homex), quem tiver um login remoto válido dispara `/login`,
`/logout`, `/secrets`, `/share`, `/collab`, `/ssh`, `/marketplace`, `/quit`, `/delete` etc. Esses comandos mexem em
credenciais, publicam a sessão para fora, instalam código, abrem coisas na tela do host ou matam o omp sem volta pelo
Zaplaud. O usuário remoto hoje é o dono, que já pode pedir ao agente para rodar comandos; por isso a severidade é
baixa. Mas um cookie remoto roubado não deveria virar logout das contas OAuth ou link público da sessão. Depois deste
plano, esses nomes saem do catálogo publicado e são recusados na execução e no autocompletar. Comandos de trabalho
(`/compact`, `/model`, `/new`, `/resume`, `/mcp`, `/restart`, `/plan`, `/goal` etc.) continuam iguais.

## Current state

- `mod/habblaud-omp/habblaud.ts` — extensão do omp carregada pelo Habblaud. Trechos (HEAD `361b4330`):

```ts
// :54-55 (imports do shared)
import { OMP_COMMANDS, OMP_HEARTBEAT_MS, OMP_MODEL_ID_MAX, OMP_MODELS_MAX, OMP_NOTICE_ENTRY, OMP_SESSION_ID,
  OMP_COMMANDS_MAX, OMP_LIVE_TEXT_MAX, ompSlashName, parseOmpCommandName,

// :1205-1215 — catálogo de comandos: nativos + extensão/prompt, sem filtro
  function slashCommands(ctx: OmpContext, dynamic: readonly { source: string; name: string; description?: string }[]): OmpSkill[] | undefined {
    if (ctx.mode !== 'tui' || !ctx.ui.submitSlashCommand || !ctx.ui.getBuiltinSlashCommands) return undefined;
    const entries = new Map<string, OmpSkill>();
    for (const cmd of [...ctx.ui.getBuiltinSlashCommands(), ...dynamic.filter(c => c.source === 'extension' || c.source === 'prompt')]) {
      const name = parseOmpCommandName(cmd.name);
      if (!name || entries.has(name)) continue;
      entries.set(name, catalogItem(name, cmd.description));
      if (entries.size === OMP_COMMANDS_MAX) break;
    }
    return [...entries.values()];
  }
```

- `slashCommands` é a única porta: o catálogo publicado (`syncSkills`, `:1231`), a execução (`applyControl`,
  `:1720-1735`, recusa com `'comando indisponível nesta sessão do omp'` se o nome não está no catálogo) e o
  autocompletar (`complete`, `:1781`, retorna sem sugestões) consultam a mesma função. O servidor
  (`server/messages/registry.ts:457-462`) só aceita `slash` cujo nome esteja em `commandsOf(agentId)`, que é o
  catálogo vindo da extensão. Logo, filtrar em `slashCommands` fecha os três caminhos e o servidor de uma vez.
- Lado do omp (fork `~/Desenvolvimento/oss/oh-my-pi`, HEAD `2264fe1bbc8`, **só leitura** para este plano):
  `packages/coding-agent/src/modes/controllers/extension-ui-controller.ts:284-288` — `getBuiltinSlashCommands`
  devolve nome **e aliases** de cada comando (`[name, ...(aliases ?? [])]`), então a lista negra precisa dos aliases.
  Nomes e aliases relevantes, conferidos em `packages/coding-agent/src/slash-commands/builtin-*.ts`:
  - conta/credenciais: `login`, `logout`, `secrets`, `setup` (alias `providers`)
  - publicação/colaboração: `share`, `collab`, `join`, `leave`
  - outro host, código de terceiros ou controle do host: `ssh`, `marketplace`, `plugins` (alias `plugin`),
    `reload-plugins`, `computer`, `browser`
  - encerra o omp ou apaga a sessão: `quit` (alias `q`), `exit`, `delete`
  - age na tela ou área de transferência do host: `open`, `copy`, `dump`
  O próprio omp já tem uma lista parecida para convidados de colaboração
  (`packages/coding-agent/src/collab/guest.ts:53-67`, `COLLAB_GUEST_ALLOWED_COMMANDS`), mas é lista **permitida**
  pensada para outro caso; não reutilize.
- Comandos que continuam liberados de propósito (decisão deste plano):
  - `mcp`: o guia do Zaplaud usa `/mcp test` como exemplo de autocompletar remoto
    (`docs/zaplaud-paridade.md:76`). O teste existente de autocompletar também usa `mcp`
    (`server/test/omp-extension.test.ts:758-780`).
  - `restart`: retoma a mesma sessão; é o jeito de uma sala aberta pegar a extensão nova depois de um deploy.
  - `export`: grava um HTML na pasta da sessão; sem efeito fora dela.
- Testes existentes do slash remoto: `server/test/omp-extension.test.ts:758-806`
  (`'sugere argumentos sem executar…'` e `'publica comandos da TUI e extensões e entrega a linha…'`). O segundo é o
  molde do teste novo: monta `ctx.ui.getBuiltinSlashCommands`, `ctx.ui.submitSlashCommand = vi.fn(() => true)`,
  uma `inbox` com `control: { slash }` e confere `skills_catalog` e os `results` do ack.

## Commands you will need

| Purpose | Command (na raiz do repo) | Expected on success |
|---|---|---|
| Testes do arquivo | `npx vitest run server/test/omp-extension.test.ts` | todos passam |
| Typecheck | `npm run typecheck` | exit 0 |
| Suíte Node | `npm test` | exit 0 |

## Scope

**In scope**:
- `mod/habblaud-omp/habblaud.ts` (constante nova e `slashCommands`)
- `server/test/omp-extension.test.ts` (um teste novo ao lado de `:783`)
- `docs/zaplaud-paridade.md` (uma frase na linha "Comandos do OMP", `:75`)
- `CHANGELOG.md` (uma linha em "Segurança" ou "Alterado", no formato das vizinhas)
- `plans/README.md` (só a linha do 199)

**Out of scope**:
- `~/Desenvolvimento/oss/oh-my-pi/**`: restringir `submitSlashCommand` no próprio omp (OMP-01) é outro repositório.
  A API é genérica de propósito; quem decide o que um cliente remoto pode é o consumidor.
- Comandos de extensão e prompt (`source === 'extension' | 'prompt'`): são do dono e continuam liberados; a lista
  negra vale só para nomes vindos de `getBuiltinSlashCommands()`. Atenção: se uma extensão registrar um comando com
  o mesmo nome de um nativo bloqueado (ex.: `share`), ele também sai, porque o nome é o mesmo na TUI. Isso é o
  desejado.
- `OMP_COMMANDS` (`/new`, `/shake` etc., digitados por `typeCommands`): caminho próprio, sem `submitSlashCommand`.
- Trocar por lista permitida: rejeitado neste plano porque cortaria comandos de trabalho que o dono usa e cada
  comando novo do omp exigiria release do Habblaud. Se o dono preferir, é outro plano.
- Arquivos não commitados de outros agentes em `git status`.

## Git workflow

- Único checkout `~/Desenvolvimento/agentes/habblaud`, único branch `main`. Proibido: branch, worktree, `git stash`,
  `isolated`, `push --force`, `reset --hard`.
- `git status --short` antes de começar; arquivos sujos que não são seus ficam intactos.
- Commit pelo namespace `commit` do eval, só os seus arquivos:
  `d = await commit.draft(repo="/home/anderson/Desenvolvimento/agentes/habblaud"); await d.only("mod/habblaud-omp/habblaud.ts", "server/test/omp-extension.test.ts", "docs/zaplaud-paridade.md", "CHANGELOG.md", "plans/README.md"); print(d); await d.commit("fix(omp): slash remoto sem comandos de conta, publicação, host e encerramento", ["- HB-12: lista negra de nativos em slashCommands; catálogo, execução e autocompletar"])`.
- Sem push, tag ou deploy fora do Passo 4.

## Steps

### Step 1: Teste que falha hoje

Em `server/test/omp-extension.test.ts`, logo depois do teste `'publica comandos da TUI e extensões e entrega a linha
sem enviar ao modelo ou simular Enter'` (termina em `:806`), acrescente um `it` no mesmo molde:

- `ctx.ui.getBuiltinSlashCommands = () => [{ name: 'compact' }, { name: 'login' }, { name: 'share' }, { name: 'q' }, { name: 'plugin' }, { name: 'mcp' }]`
- `pi.getCommands` devolve `[{ source: 'extension', name: 'equipe' }]`
- inbox com as linhas `['/login', '/share', '/q', '/plugin list', '/compact', '/mcp list', '/equipe']`
- Espere:
  - `catalog.commands` (evento `skills_catalog`) igual a `[{ name: 'compact' }, { name: 'mcp' }, { name: 'equipe' }]`
  - `submit.mock.calls` igual a `[['/compact'], ['/mcp list'], ['/equipe']]`
  - `results` do ack: `ok: false` com `error: 'comando indisponível nesta sessão do omp'` nos 4 primeiros e
    `ok: true` nos 3 últimos.

**Verify**: `npx vitest run server/test/omp-extension.test.ts -t "nativos"` (use um título que contenha "nativos",
por exemplo `'não publica nem entrega comandos nativos de conta, publicação, host ou encerramento'`) → o teste novo
falha (hoje `login`, `share`, `q` e `plugin` aparecem no catálogo e são entregues).

### Step 2: Lista negra em `slashCommands`

Em `mod/habblaud-omp/habblaud.ts`, perto das outras constantes do topo (depois dos imports, junto de
`DECISION_UI_MS`, `:79`), acrescente:

```ts
/**
 * Nativos do omp que o Zaplaud não dispara (nome e aliases, como getBuiltinSlashCommands lista): mexem em
 * credenciais, publicam a sessão, alcançam outro host ou instalam código, agem na tela do host ou encerram o omp.
 */
const REMOTE_SLASH_BLOCKED: ReadonlySet<string> = new Set([
  'login', 'logout', 'secrets', 'setup', 'providers',
  'share', 'collab', 'join', 'leave',
  'ssh', 'marketplace', 'plugins', 'plugin', 'reload-plugins', 'computer', 'browser',
  'quit', 'q', 'exit', 'delete',
  'open', 'copy', 'dump',
]);
```

Em `slashCommands` (`:1209`), troque

```ts
      if (!name || entries.has(name)) continue;
```

por

```ts
      if (!name || entries.has(name) || REMOTE_SLASH_BLOCKED.has(name)) continue;
```

Não mexa em `applyControl` nem em `complete`: os dois já recusam nome fora do catálogo.

**Verify**: `npx vitest run server/test/omp-extension.test.ts` → todos passam, inclusive o novo e os dois antigos de
slash.

### Step 3: Documentação, CHANGELOG, typecheck, suíte, commit

- `docs/zaplaud-paridade.md:75`, coluna de observações da linha "Comandos do OMP": acrescente ao fim
  "Comandos nativos de conta, publicação, outro host, plugins, tela do host ou que encerram o OMP (como `/login`,
  `/share`, `/ssh`, `/quit`) não aparecem nem são executados pelo Zaplaud."
- `CHANGELOG.md` → "## [Não lançado]": uma linha no formato das vizinhas, por exemplo "O Zaplaud não dispara mais
  comandos nativos do OMP que mexem em contas, publicam a sessão, alcançam outro host ou encerram o OMP." (use a
  seção "Segurança" se existir no arquivo; senão "Alterado").

**Verify**: `npm run typecheck` → exit 0; `npm test` → exit 0; commit conforme "Git workflow";
`git show --stat HEAD` → só os arquivos do escopo.

### Step 4: Publicar (ação de produção) — STOP: peça autorização ao dono antes de rodar

A extensão em uso vem do snapshot publicado (`~/.local/share/habblaud/current/mod/habblaud-omp/habblaud.ts`). Só com
autorização expressa do dono:

```bash
cd ~/Desenvolvimento/agentes/habblaud
git push origin main
tag=$(~/Desenvolvimento/_geral/release.sh tag "$PWD" "slash remoto sem comandos de conta e host (HB-12)")
git push origin "$tag"
prev=$(readlink ~/.local/share/habblaud/current); prev=${prev#releases/}
deploy/podman/deploy.sh "$tag"
```

Rollback: `deploy/podman/deploy.sh "$prev"`. Salas do omp abertas só pegam a extensão nova ao reiniciar; reiniciar
sessões do dono também exige autorização.

**Verify**: `curl -fsS http://127.0.0.1:4747/api/health` → ok;
`grep -c "REMOTE_SLASH_BLOCKED.has(name)" ~/.local/share/habblaud/current/mod/habblaud-omp/habblaud.ts` → `1`.

## Test plan

- Novo, em `server/test/omp-extension.test.ts`, modelado no teste de `:783-806`: catálogo sem os bloqueados (inclui
  dois aliases, `q` e `plugin`), execução recusada para eles, `compact`, `mcp` e um comando de extensão continuam.
- Os testes antigos de slash (`:758-806`) passam sem alteração.
- Verificação: `npx vitest run server/test/omp-extension.test.ts` → todos passam, com 1 teste novo.

## Done criteria

- [ ] `npm run typecheck` exit 0
- [ ] `npm test` exit 0; o teste novo com "nativos" no título existe e passa
- [ ] `grep -c "REMOTE_SLASH_BLOCKED" mod/habblaud-omp/habblaud.ts` → `2`
- [ ] `git status --short` sem arquivos seus fora do escopo
- [ ] Linha do 199 em `plans/README.md` atualizada (com "Passo 4 não rodado (sem autorização)" se for o caso)

## STOP conditions

- `slashCommands` não é mais a única fonte do catálogo, da execução e do autocompletar (outra chamada a
  `submitSlashCommand` ou outro caminho que publique `commands`): a lista negra num lugar só não basta.
- O teste existente `'sugere argumentos sem executar…'` quebra: significa que `mcp` entrou na lista por engano.
- O dono pedir lista permitida em vez de negra, ou incluir/retirar nomes: siga a decisão dele e anote na linha.
- Qualquer passo exigir editar `~/Desenvolvimento/oss/oh-my-pi`.

## Maintenance notes

- Ao atualizar o omp, rode `grep -hoE 'name: "[a-z0-9-]+"|aliases: \[[^]]*\]' ~/Desenvolvimento/oss/oh-my-pi/packages/coding-agent/src/slash-commands/builtin-*.ts`
  e confira se surgiu comando novo de conta, publicação, host ou encerramento; se sim, acrescente nome e aliases à
  lista.
- Revisor: conferir que a lista tem os aliases (`providers`, `plugin`, `q`) e que `mcp`, `restart` e `export`
  ficaram de fora de propósito.
- Lado do omp (OMP-01): se um dia o fork restringir `submitSlashCommand`, esta lista continua valendo como camada do
  consumidor.
