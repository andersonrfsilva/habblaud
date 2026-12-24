# Plano 171: as sessões abertas do Command Code (`cmd`) aparecem no escritório, com terminal e histórico, só por leitura dos arquivos

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. Ao terminar, atualize a
> linha deste plano em `plans/README.md`, a menos que um revisor tenha dito que cuida do índice.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat 56d36e53..HEAD -- shared/types.ts server/config.ts server/index.ts server/accounts/detect.ts server/sources/source.ts server/sources/session-summary.ts server/sources/omp/ client/src/ui/provider.ts client/src/ui/recent-sessions.ts client/src/ui/favorites.ts client/src/ui/widgets.ts client/src/ui/model.ts client/src/ui/rows.ts client/src/world/render/overlay.ts`
> Mudança esperada: `server/sources/commandcode/fixtures/` e `docs/commandcode-formato.md` (plano 170). Qualquer outro
> arquivo listado que mudou: compare com os trechos de "Estado atual"; se não baterem, é PARADA.

## Status

- **Prioridade**: P1 · **Esforço**: L · **Risco**: MED (novo valor no tipo `Provider` obriga casos novos em
  `Record<Provider, …>` espalhados pelo servidor e pela página)
- **Depende de**: `plans/170-commandcode-spike-formato-e-canal-de-mensagens.md` (DONE, com amostras e documento)
- **Categoria**: direction (recurso novo)
- **Planejado em**: commit `56d36e53`, 2026-12-02

## Por que isto importa

O dono usa o Command Code (CLI `cmd`) com o plano Go, cuja cota só vale dentro do CLI. Hoje essas sessões não
aparecem no Habblaud. Este plano faz o Habblaud ler as conversas do `cmd` no disco e mostrar cada sessão aberta como
um personagem, com atividade, terminal (somente leitura) e histórico de sessões, igual ao que o omp tinha antes de
ganhar a extensão. Eventos ao vivo (plano 172), mensagens e "Novo agente" (173) e o Zaplaud (174) vêm depois e
dependem deste.

## Antes de tudo: leia o resultado do plano 170

Leia `docs/commandcode-formato.md` inteiro e as amostras em `server/sources/commandcode/fixtures/`. Os nomes de
campos citados neste plano vieram do código minificado do pacote e **valem menos que o documento**: onde
discordarem, siga o documento e anote a diferença no relato. Se o documento disser que o formato não é JSONL que só
cresce, é PARADA.

O que se esperava (confirmar no documento):
- Sessões em `~/.commandcode/projects/<slug do cwd>/<id>.jsonl`; arquivos `*.checkpoints.jsonl`, `*.prompts.jsonl`
  e `*.v2.bak` na mesma pasta **não são sessões** (o próprio CLI os pula com
  `e.endsWith(".jsonl") && !e.includes(".checkpoints.") && !e.includes(".prompts.") && !e.includes(".v2.bak")`).
- Linha 1: `{type:"session", version, id, timestamp, cwd, parentSession?}`; depois `{type:"message", id, parentId,
  timestamp, message:{role, content}, usage?, model?, effort?}` e outros `type`.
- Sem marca de fim nem trava: presença só pelo `mtime` do arquivo.

## Estado atual

Arquivos que este plano toca e o papel de cada um:

- `shared/types.ts:83` — o tipo das ferramentas. Hoje:
  ```ts
  export type Provider = 'claude' | 'codex' | 'omp' | 'zeroclaw';
  ```
  Tudo que é `Record<Provider, …>` passa a exigir o caso novo (o `tsc` aponta cada um).
- `server/config.ts:90-99,298,341-345` — chaves do omp que servem de modelo:
  ```ts
  /** Observa as sessões do omp (sources/omp/); HABBLAUD_OMP=0 desliga. */
  omp: boolean;
  /** Agent dirs do omp com sessions/ (HABBLAUD_OMP_DIRS › PI_CODING_AGENT_DIR › ~/.omp/agent); vazio com HABBLAUD_OMP=0. */
  ompDirs: string[];
  …
  const omp = !env.HABBLAUD_OMP?.trim() || isTruthy(env.HABBLAUD_OMP);
  …
  ompDirs: omp ? discoverOmpDirs(env, home) : [],
  ```
- `server/sources/omp/accounts.ts:48-62` — descoberta das pastas do omp (modelo para a do `cmd`):
  ```ts
  export function discoverOmpDirs(env: NodeJS.ProcessEnv = process.env, home: string = env.HOME || homedir()): string[] {
    const override = splitList(env.HABBLAUD_OMP_DIRS);
    const candidates = override.length ? override.map((p) => expandHome(p, home)) : [defaultOmpDir(env, home)];
    return [...new Set(candidates)].filter((dir) => isDir(join(dir, OMP_SESSIONS_DIR)));
  }
  ```
- `server/index.ts:210-216,285` — onde a fonte e o histórico do omp entram:
  ```ts
  const omp = config.ompDirs.length
    ? new OmpSource({ accounts, office, dirs: config.ompDirs, env: process.env, home: config.home, usage: config.ompUsage, roomByProject: () => ompSettings.roomByProject })
    …
  if (omp) agents.add(omp);
  …
  if (history && omp) history.add(new OmpHistory({ accounts: () => accounts.entriesOf('omp'), openAgentOf: (acc, sid) => openMainAgent(office.list(), acc, sid) }));
  ```
  O log de partida do omp fica em `server/index.ts:650-660`; faça uma linha igual para o Command Code.
- `server/sources/source.ts:22-40` — contrato `AgentSource` (`provider`, `start`, `stop`, `sources`,
  `transcriptPathOf`, `terminalParser?`) e `HistoryProvider` (`list`, `resolve`, `hasAccount`). Implemente os dois.
- `server/sources/omp/` — a fonte mais parecida; use como **molde de estrutura**, não copie a lógica do omp:
  `accounts.ts` (pastas e contas), `files.ts` (índice de arquivos, `LivenessCache`), `parser.ts` (estado por sessão,
  `parseOmpLine`), `terminal.ts` (`createOmpTerminalParser`), `history.ts` (`OmpHistory`: valida o id, confere que o
  caminho real fica dentro da pasta), `source.ts` (`OmpSource`). O cabeçalho de comentário de
  `server/sources/omp/source.ts:1-25` explica presença, leitura incremental (`FileTail` de `server/sources/tail.ts`) e
  o par `office.beginBoot()`/`office.endBoot()` em `finally`: siga as mesmas regras.
- `server/sources/session-summary.ts:44-73` — `summarize` escolhe o parser por provedor (`codex`, `omp`, senão o do
  Claude). Sem um caso novo, a sessão do `cmd` seria lida como Claude e o resumo sairia vazio.
- `server/accounts/detect.ts:177-200` — a descoberta automática das contas do Claude só olha pastas `~/.claude*`
  (`if (!ent.name.startsWith('.claude')) continue;`), então `~/.commandcode` (que tem `projects/`) não vira conta do
  Claude sozinha. Não mude isso.
- `server/accounts/service.ts` — `setProviderAccounts(provider, …)` registra as contas de um provedor (veja o uso em
  `server/sources/omp/source.ts`).
- Página: `client/src/ui/provider.ts:73` (`PROVIDER_NAME: Record<Provider, string>`, nome com `unbrand(...)`),
  `:96-121` (`looksLikeOmpId`, `accountProvider`, `fallbackShort`); `client/src/ui/recent-sessions.ts:30` e
  `client/src/ui/favorites.ts:78` (listas que descartam provedor desconhecido:
  `if (o.provider === 'codex' || o.provider === 'omp' || o.provider === 'zeroclaw') s.provider = o.provider;`);
  `client/src/ui/widgets.ts:61` (dica do selo); `client/src/ui/model.ts:350` (termo de busca);
  `client/src/ui/rows.ts:103` (sufixo para leitores de tela); `client/src/world/render/overlay.ts:135,885,917-918`
  (forma do ponto e selo `CODEX_BADGE`/`OMP_BADGE` no personagem).
- `shared/world/projection.ts` e `shared/world/protocol.ts` — **fora do escopo** (ver Escopo).

Convenções do repo (de `AGENTS.md` e `CONTRIBUTING.md`):
- "Todo texto que aparece para quem usa (interface, erros, logs, scripts de instalação) é escrito em português dentro
  de `tr()` (`shared/i18n.ts`)", com tradução em `shared/locales/{en,es,fr}.ts`; o CI roda `npm run i18n:check -- --strict`.
- "Atualize a seção **Não lançado** do `CHANGELOG.md` quando a mudança trouxer algo visível para quem usa o Habblaud."
- Servidor em Node puro, sem dependências de runtime novas.
- Nome de marca: use `unbrand('Command Code')` onde o omp usa `unbrand('omp')` (`shared/i18n.ts` trata o modo sem marca).

## Comandos que você vai usar

| Propósito | Comando | Esperado |
|---|---|---|
| Tipos | `npm run typecheck` | sai 0 |
| Testes da fonte | `npm test -- server/sources/commandcode` | todos passam |
| Testes afetados | `npm test -- server/sources server/accounts client/src/ui shared` | todos passam |
| Tudo | `npm test` | todos passam (anote o total) |
| Traduções | `npm run i18n:check -- --strict` | sai 0 |

## Escopo

**Pode mudar/criar**:
- `shared/types.ts` (só o `Provider` e o que o `tsc` exigir)
- `server/config.ts`, `server/test/config-commandcode.test.ts` (novo, no molde de `server/test/config-zeroclaw.test.ts`)
- `server/index.ts`
- `server/sources/commandcode/` (novo): `accounts.ts`, `files.ts`, `parser.ts`, `terminal.ts`, `history.ts`,
  `source.ts` e um `*.test.ts` para cada um que tiver lógica
- `server/sources/session-summary.ts`
- Cada arquivo que o `tsc` apontar por `Record<Provider, …>` incompleto (só para acrescentar o caso)
- Página: os arquivos listados em "Estado atual" (`client/src/ui/provider.ts`, `recent-sessions.ts`, `favorites.ts`,
  `widgets.ts`, `model.ts`, `rows.ts`, `client/src/world/render/overlay.ts`) e os testes vizinhos deles
- `shared/locales/{en,es,fr}.ts`, `CHANGELOG.md` (Não lançado), `server/README.md` (seção das fontes), os quatro
  `README*.md` da raiz só se eles listam as ferramentas suportadas

**Fora do escopo** (não toque):
- `shared/world/` e `server/world/` — decidem o que vai ao Habblaud World; o `AGENTS.md` exige ler
  `shared/world/README.md` antes e proíbe dados que não reflitam o escritório real. Hoje `toWorldAgent` manda todo
  provedor que não é Codex como `claude`; o Command Code segue esse caminho sem mudança. Se o `tsc` exigir mexer
  ali, é PARADA.
- Eventos ao vivo, rota `/api/commandcode/events`, hooks (plano 172).
- Mensagens, `CastLauncher`, `scripts/codex-bridge.ts`, permissões (plano 173).
- `android/` e `zaplaud-rs/` (plano 174).
- Docker (`scripts/docker-up.ts`, `docker-compose.yml`): no Docker a fonte simplesmente não acha a pasta; anote como
  pendência no `server/README.md`.
- Cota do plano Go.

## Git

- Worktree: `git worktree add /tmp/habblaud-171 -b advisor/171-commandcode-fonte <branch do 170>` (empilhe sobre o
  branch do 170 se ele não estiver mesclado; senão sobre `producao`). Não trabalhe em `~/Desenvolvimento/agentes/habblaud`.
- `npm ci` na worktree antes do primeiro teste.
- Commits por passo, estilo do repo: `feat(commandcode): …` no imperativo em português (ex. do log:
  `feat(zaplaud): mostre as sugestões do omp para a próxima mensagem`). Sem push.

## Passos

### Passo 1: o provedor novo

Em `shared/types.ts`, acrescente `'commandcode'` ao `Provider`. Rode `npm run typecheck` e, para cada erro de
`Record<Provider, …>` incompleto, acrescente o caso: nome com `unbrand('Command Code')`, demais valores iguais aos do
omp quando forem "sem recurso" (ex.: sem modelo editável). Não mude comportamento de outros provedores.

**Verificar**: `npm run typecheck` → sai 0; `npm test -- shared client/src/ui/provider` → passa.

### Passo 2: configuração e contas

Crie `server/sources/commandcode/accounts.ts` no molde de `server/sources/omp/accounts.ts`:
- `discoverCommandCodeDirs(env, home)`: `HABBLAUD_COMMANDCODE_DIRS` (lista por vírgula, substitui tudo) senão
  `<home>/.commandcode`; só entra a pasta que tem `projects/` **e** ao menos uma marca do Command Code vista no
  plano 170 (ex.: `trusted-hooks.json` ou `history.jsonl` junto com ausência de `.claude` no nome — use a marca que o
  documento indicar como exclusiva). Se o documento não indicar marca exclusiva, aceite só o caminho padrão e o da
  variável.
- `detectCommandCodeAccounts(dirs, …)`: uma conta por pasta, id derivado do nome da pasta (`.commandcode`), nome
  "Command Code".
Em `server/config.ts`, acrescente `commandcode: boolean` (`HABBLAUD_COMMANDCODE=0` desliga, ligado por padrão) e
`commandcodeDirs: string[]`, com comentários no estilo dos do omp. Teste em `server/test/config-commandcode.test.ts` e
`server/sources/commandcode/accounts.test.ts` (pastas temporárias, no estilo de `server/sources/omp/accounts.test.ts`).

**Verificar**: `npm test -- server/test/config-commandcode server/sources/commandcode/accounts` → passa, com casos: pasta ausente,
`HABBLAUD_COMMANDCODE=0`, `HABBLAUD_COMMANDCODE_DIRS` com duas pastas, pasta sem `projects/`.

### Passo 3: parser da linha

Crie `server/sources/commandcode/parser.ts`: `parseCommandCodeHead(linha1)` e
`parseCommandCodeLine(state, raw, ctx)`, no desenho de `parseOmpHead`/`parseOmpLine`
(`server/sources/omp/parser.ts:134,678`) mas para o formato do documento do 170. Precisa produzir: título (primeira
mensagem do usuário, cortada como o omp faz), `cwd`, modelo (`model`/`model_change`), tokens (`usage`), atividades
de ferramenta (nome + descrição curta; se os nomes das ferramentas forem os do Claude Code, reutilize `describeTool`
de `shared/activity.ts` como faz a fonte do Claude; senão escreva o mapeamento), início e fim de turno, erro.
Linha que não é JSON, `type` desconhecido ou campo ausente: ignore sem lançar.

Testes em `server/sources/commandcode/parser.test.ts` lendo **as amostras do 170**:
`main-tools.jsonl` (título, modelo, tokens, ≥1 atividade por ferramenta usada), a linha de ferramenta recusada,
linha corrompida, `type` desconhecido.

**Verificar**: `npm test -- server/sources/commandcode/parser` → passa.

### Passo 4: terminal e resumo

Crie `server/sources/commandcode/terminal.ts` (`createCommandCodeTerminalParser(): TerminalParser`) no molde de
`server/sources/omp/terminal.ts:263`, reaproveitando as funções de máscara e corte que o omp importa de
`server/sources/terminal.ts`. Em `server/sources/session-summary.ts`, acrescente o caso `provider === 'commandcode'`
antes do fallback do Claude, usando o parser do passo 3.

**Verificar**: `npm test -- server/sources/commandcode/terminal server/sources/session-summary` → passa, com um teste
novo que resume `main-tools.jsonl` (título, projeto, modelo, `lastAt` preenchidos).

### Passo 5: a fonte

Crie `server/sources/commandcode/files.ts` (índice dos `.jsonl` de sessão em `projects/*/`, com o filtro dos
arquivos irmãos citado acima) e `server/sources/commandcode/source.ts` (`CommandCodeSource implements AgentSource`,
`provider: 'commandcode'`):
- registra as contas com `setProviderAccounts('commandcode', …)`;
- boot síncrono entre `office.beginBoot()` e `office.endBoot()` em `finally`;
- varre as pastas a cada 3 s (mesmo `SCAN_MS` do omp) e lê cada arquivo aberto com `FileTail`;
- **presença**: arquivo de sessão principal mudou nos últimos 10 min ⇒ aberto; depois disso o agente sai. Use o
  sinal mais forte que o documento do 170 indicar (se houver processo identificável por sessão, anote mas **não**
  implemente aqui: fica para o 172);
- id do agente `commandcode:<id da sessão>`; subagentes conforme o documento (se o 170 disser que não há, ignore);
- `transcriptPathOf` e `terminalParser` como no omp.
Ligue em `server/index.ts` ao lado do omp (`if (config.commandcodeDirs.length) agents.add(...)`), com a linha de log
de partida, e registre `CommandCodeHistory` (passo 6) junto com o `OmpHistory`.

Teste `server/sources/commandcode/source.test.ts` no molde de `server/sources/omp/source.test.ts`: pasta
temporária com uma cópia de `main-tools.jsonl` ⇒ um agente presente, `provider: 'commandcode'`, sala do `cwd`;
arquivo envelhecido (mude o `mtime` com `utimesSync`) ⇒ o agente sai; arquivo novo durante a execução ⇒ entra.

**Verificar**: `npm test -- server/sources/commandcode/source` → passa; `npm run typecheck` → sai 0.

### Passo 6: histórico

Crie `server/sources/commandcode/history.ts` (`CommandCodeHistory implements HistoryProvider`) no molde de
`server/sources/omp/history.ts:33`: lista as sessões recentes de todas as pastas de projeto, valida o id (o formato
de id que o 170 registrou), confere com `realpath` que o arquivo fica dentro de `projects/` (nada de path traversal)
e devolve o parser do passo 4.

**Verificar**: `npm test -- server/sources/commandcode/history` → passa, com casos: id inválido ⇒ 400; id de outra
conta ⇒ 404; link simbólico apontando para fora ⇒ 404.

### Passo 7: página

Faça o Command Code aparecer com identidade própria na página: `PROVIDER_NAME`, `looksLikeCommandCodeId` (para ids
`.commandcode`), `accountProvider`, `fallbackShort` (letra "C"? escolha uma que não colida e documente),
`recent-sessions.ts` e `favorites.ts` aceitando `'commandcode'`, dica do selo em `widgets.ts`, termo de busca em
`model.ts`, sufixo em `rows.ts`, selo `CMD` em `overlay.ts` (constante nova ao lado de `OMP_BADGE`, mesmo desenho).
Todo texto novo dentro de `tr()` com tradução em `shared/locales/{en,es,fr}.ts`. Acrescente testes nos `*.test.ts`
vizinhos (ex.: `client/src/ui/provider.test.ts`) para nome, selo e id.

**Verificar**: `npm test -- client/src` → passa; `npm run i18n:check -- --strict` → sai 0.

### Passo 8: documentação e fechamento

`CHANGELOG.md` (Não lançado): uma linha dizendo que as sessões do Command Code (`cmd`) aparecem no escritório, com
terminal e histórico, e que `HABBLAUD_COMMANDCODE=0` desliga. `server/README.md`: a fonte nova, as variáveis e a
pendência do Docker.

**Verificar**: `npm run typecheck && npm run i18n:check -- --strict && npm test` → tudo sai 0.

## Plano de testes

Resumo do que deve existir ao final, todos em `server/sources/commandcode/`: `accounts.test.ts`, `parser.test.ts`,
`terminal.test.ts`, `history.test.ts`, `source.test.ts`, usando as amostras de `fixtures/`; mais casos novos em
`server/test/config-commandcode.test.ts`, `server/sources/session-summary` (onde houver teste dele) e `client/src/ui/provider.test.ts`.
Molde: os testes correspondentes de `server/sources/omp/`.

## Critérios de pronto

- [ ] `npm run typecheck` sai 0
- [ ] `npm test` sai 0, com os arquivos de teste novos listados acima
- [ ] `npm run i18n:check -- --strict` sai 0
- [ ] `grep -n "commandcode" shared/types.ts` mostra o `Provider` com o valor novo
- [ ] `git diff --stat <base>..HEAD -- shared/world server/world android zaplaud-rs` → vazio
- [ ] `CHANGELOG.md` com a linha em Não lançado
- [ ] Linha do 171 atualizada em `plans/README.md`

## Condições de PARADA

- O plano 170 não está DONE ou `docs/commandcode-formato.md` não existe.
- O documento contradiz a premissa "JSONL que só cresce, uma sessão por arquivo".
- O `tsc` exige mudar `shared/world/` ou `server/world/`.
- O parser precisaria ler credenciais ou arquivos fora de `projects/` (ex.: `auth.json`) para funcionar.
- Uma verificação falha duas vezes depois de uma tentativa razoável de correção.

## Notas de manutenção

- O formato do `cmd` muda rápido; o parser ignora o que não conhece e os testes usam amostras reais. Ao atualizar o
  `cmd`, gere amostras novas pelo roteiro do plano 170 e rode `npm test -- server/sources/commandcode`.
- A presença por `mtime` (10 min) mantém um agente "aberto" até 10 min depois de fechado; o plano 172 corrige com os
  hooks.
- O revisor deve conferir: nenhum caminho fora de `~/.commandcode/projects` é lido; nada de credencial; o
  `Provider` novo não mudou o comportamento de Claude, Codex, omp e ZeroClaw.
