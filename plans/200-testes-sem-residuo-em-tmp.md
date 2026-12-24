# Plan 200: A suíte Node apaga as próprias pastas temporárias, e os resíduos antigos em `/tmp` e no macmira saem com autorização

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 200 em `plans/README.md`.
>
> **Drift check (rode primeiro)**: `git -C ~/Desenvolvimento/agentes/habblaud diff --stat 361b4330..HEAD -- server/test/fixtures.ts vitest.config.ts server/test/attachment-fixture.ts`
> Se mudou, compare com "Estado atual"; divergência = STOP.

## Status

- **Priority**: P3
- **Effort**: S
- **Risk**: LOW (só infraestrutura de teste; a limpeza de resíduos é passo à parte, com autorização)
- **Depends on**: none. **Os passos 4 e 5 apagam arquivos fora do repositório (homex e macmira) e exigem autorização
  expressa do dono.** `/tmp/zapgraal.VSaL` e `/tmp/zaplaud-build` ficam com o Passo 5 do plano 195, não aqui.
- **Category**: tests
- **Planned at**: commit `361b4330`, 2026-12-17
- **Origem**: auditoria Codex 2026-12-10 a 16 (`_geral/dados/entregas/auditoria-codex-2026-12-10a16.md`), achado
  HB-15 (LOW): "ficaram `/tmp/zapgraal.VSaL`, milhares de `habblaud-*` e uma pasta temporária no macmira".

## Why this matters

Conferido no homex em 2026-12-17: `/tmp` tem **5.047** pastas `habblaud-XXXXXX`, com 722 só de 2026-12-17 e 571 de
2026-12-16. Não é só sobra do Codex: a suíte Node cria essas pastas a cada `npm test` e parte dos testes nunca as
apaga. A causa é o helper `tempDir()` de `server/test/fixtures.ts`, que devolve `{ dir, cleanup }`; vários testes
usam só `.dir` e jogam fora o `cleanup`. O conteúdo bate: 214 de 400 pastas de hoje têm `s.jsonl` (de
`server/deliveries/deliveries.test.ts:141`), outras têm `upload` (`server/deliveries/fetcher.test.ts:12`) e pastas
com nome UUID (anexos de `server/test/attachment-fixture.ts:7`). Cada rodada da suíte deixa centenas de pastas, que
enchem `/tmp` e escondem resíduos de verdade. Depois deste plano, toda pasta criada por `tempDir()` some ao fim do
arquivo de teste, e os resíduos antigos saem uma vez, com autorização.

## Current state

- `server/test/fixtures.ts` — helpers de teste. Trecho (HEAD `361b4330`):

```ts
// server/test/fixtures.ts:3-4
import { mkdirSync, mkdtempSync, writeFileSync, appendFileSync, rmSync, symlinkSync } from 'node:fs';
import { tmpdir } from 'node:os';

// :155-159
/** Pasta temporária para um teste (apagada com `cleanup`). */
export function tempDir(prefix = 'habblaud-'): { dir: string; cleanup: () => void } {
  const dir = mkdtempSync(join(tmpdir(), prefix));
  return { dir, cleanup: () => rmSync(dir, { recursive: true, force: true }) };
}
```

- Chamadas que perdem o `cleanup` (`grep -rn "tempDir()\.dir\|tempDir().dir" server --include=*.ts` → 18 linhas em
  7 arquivos): `server/deliveries/deliveries.test.ts` (`:68`, `:100`, `:141`, `:232`, …),
  `server/deliveries/fetcher-cache.test.ts:32`, `server/deliveries/fetcher.test.ts:12`,
  `server/messages/http.test.ts`, `server/messages/registry.test.ts`, `server/spawn/attachments.test.ts` e
  `server/test/attachment-fixture.ts:7`:

```ts
// server/test/attachment-fixture.ts:6-8
export function attachmentStore() {
  return new AttachmentStore({ dir: tempDir().dir });
}
```

- `vitest.config.ts` (inteiro, 9 linhas) — sem `setupFiles`:

```ts
import { defineConfig } from 'vitest/config';

export default defineConfig({
  test: {
    include: ['server/**/*.test.ts', 'shared/**/*.test.ts', 'client/src/**/*.test.ts'],
    environment: 'node',
  },
});
```

- Vitest `^5.1.2` (`package.json:66`). Com o isolamento padrão por arquivo, um arquivo de `setupFiles` roda antes de
  cada arquivo de teste no mesmo grafo de módulos dele: o `fixtures.ts` importado pelo setup é a mesma instância que o
  teste importa. Um `afterAll` registrado no setup roda ao fim de cada arquivo.
- `server/test/fixtures.ts` também é importado por helpers que não são `*.test.ts` (`attachment-fixture.ts`,
  `codex-fixtures.ts`, `permission-server.ts`), todos usados só por testes. **Não** importe `vitest` dentro de
  `fixtures.ts`: o hook fica no arquivo de setup.
- Fora do escopo do conserto, conferido: `scripts/android-smoke.ts:8` cria `habblaud-android-*` e
  `server/test/android-fixture.ts:727` apaga no `close` (SIGINT, SIGTERM ou stdin fechado). As 9 sobras
  `habblaud-android-*` são de fixtures mortas com SIGKILL; o Passo 4 as limpa.
- Resíduos conferidos em 2026-12-17 (homex): `/tmp/zapgraal.VSaL` (2,5 GB; é o GraalVM em uso, **plano 195 Passo
  5**), 5.047 `habblaud-XXXXXX`, 9 `habblaud-android-*`, e dezenas de `/tmp/zap-*` de sessões diversas (algumas de
  outros projetos, ex.: `zap-financas-064-candidato.*`, com dono diferente). macmira: a auditoria cita "uma pasta
  temporária" sem caminho (sessão Codex `01a2721b`, turno 114).

## Commands you will need

| Purpose | Command (na raiz do repo) | Expected on success |
|---|---|---|
| Contar pastas de teste | `find /tmp -maxdepth 1 -name 'habblaud-??????' -user "$USER" 2>/dev/null \| wc -l` | um número |
| Arquivos que vazam | `npx vitest run server/deliveries server/spawn/attachments.test.ts server/messages` | todos passam |
| Typecheck | `npm run typecheck` | exit 0 |
| Suíte Node | `npm test` | exit 0 |

## Scope

**In scope**:
- `server/test/fixtures.ts` (registro e função de limpeza)
- `server/test/temp-cleanup.ts` (criar: arquivo de setup do vitest)
- `vitest.config.ts` (`setupFiles`)
- `plans/README.md` (só a linha do 200)
- Fora do repo, só nos passos 4 e 5 e com autorização: pastas listadas em cada passo.

**Out of scope**:
- Reescrever as 18 chamadas `tempDir().dir`: o registro central resolve todas e as futuras.
- `mkdtempSync` direto com outros prefixos (`server/build.test.ts`, `server/model/cast.test.ts`,
  `server/model/room-aliases.test.ts`, `server/pty/manager.test.ts`): não aparecem entre os resíduos; não mexa.
- `server/dictation/whisper.ts:88` (código de produto).
- `/tmp/zapgraal.VSaL` e `/tmp/zaplaud-build` (plano 195 Passo 5) e qualquer `/tmp/zap-*`, `/tmp/omp-*`,
  `/tmp/cpa-*`: são de outras sessões ou projetos; o Passo 4 só lista para o dono.
- Arquivos não commitados de outros agentes em `git status`.

## Git workflow

- Único checkout `~/Desenvolvimento/agentes/habblaud`, único branch `main`. Proibido: branch, worktree, `git stash`,
  `isolated`, `push --force`, `reset --hard`.
- `git status --short` antes de começar; arquivos sujos que não são seus ficam intactos.
- Commit pelo namespace `commit` do eval, só os seus arquivos:
  `d = await commit.draft(repo="/home/anderson/Desenvolvimento/agentes/habblaud"); await d.only("server/test/fixtures.ts", "server/test/temp-cleanup.ts", "vitest.config.ts", "plans/README.md"); print(d); await d.commit("test: pastas de tempDir() apagadas ao fim de cada arquivo", ["- HB-15: a suíte deixava centenas de /tmp/habblaud-* por rodada"])`.
- Sem push, tag ou deploy (este plano não muda nada publicado).

## Steps

### Step 1: Medir o vazamento hoje

```bash
before=$(find /tmp -maxdepth 1 -name 'habblaud-??????' -user "$USER" 2>/dev/null | wc -l)
npx vitest run server/deliveries server/spawn/attachments.test.ts server/messages
after=$(find /tmp -maxdepth 1 -name 'habblaud-??????' -user "$USER" 2>/dev/null | wc -l)
echo "novas: $((after - before))"
```

**Verify**: os testes passam e `novas` > 0 (anote o número na linha do 200). Se `novas` = 0, STOP: o vazamento não
vem desses arquivos e o diagnóstico acima está errado.

### Step 2: Registrar as pastas e apagar ao fim de cada arquivo

Em `server/test/fixtures.ts`, troque o bloco `:155-159` por:

```ts
const tempDirs = new Set<string>();

/** Pasta temporária para um teste (apagada com `cleanup` ou, no mais tardar, ao fim do arquivo: temp-cleanup.ts). */
export function tempDir(prefix = 'habblaud-'): { dir: string; cleanup: () => void } {
  const dir = mkdtempSync(join(tmpdir(), prefix));
  tempDirs.add(dir);
  return { dir, cleanup: () => { tempDirs.delete(dir); rmSync(dir, { recursive: true, force: true }); } };
}

/** Apaga as pastas de tempDir() que o teste não apagou. */
export function cleanupTempDirs(): void {
  for (const dir of tempDirs) rmSync(dir, { recursive: true, force: true });
  tempDirs.clear();
}
```

Crie `server/test/temp-cleanup.ts`:

```ts
// Setup do vitest: muitos testes usam só tempDir().dir; sem isto cada rodada deixava centenas de pastas em /tmp.
import { afterAll } from 'vitest';
import { cleanupTempDirs } from './fixtures';

afterAll(cleanupTempDirs);
```

Em `vitest.config.ts`, dentro de `test`, acrescente `setupFiles: ['server/test/temp-cleanup.ts'],`.

**Verify**: repita o bloco do Passo 1 → testes passam e `novas: 0`.

### Step 3: Typecheck, suíte, commit

**Verify**: `npm run typecheck` → exit 0 (se o `tsconfig` de `server/` não incluir o arquivo novo e acusar erro, STOP);
`npm test` → exit 0; depois, com a contagem do Passo 1 antes e depois de `npm test`, `novas` ≤ 5 (testes com
`mkdtempSync` direto podem deixar alguma, fora do escopo; anote o número). Commit conforme "Git workflow".

### Step 4 (STOP: peça autorização ao dono): limpar resíduos antigos no homex

Só com autorização expressa do dono. Apaga apenas pastas do próprio usuário, com nome exato dos testes, mais velhas
que 24 h (não pega uma suíte rodando agora):

```bash
find /tmp -maxdepth 1 -user "$USER" \( -name 'habblaud-??????' -o -name 'habblaud-android-*' \) -mmin +1440 -print0 \
  | xargs -0 -r rm -rf --
find /tmp -maxdepth 1 -user "$USER" \( -name 'habblaud-??????' -o -name 'habblaud-android-*' \) | wc -l
```

Depois, **só liste** para o dono os outros resíduos, sem apagar:

```bash
du -sh /tmp/zap-* /tmp/zaplaud* /tmp/omp-* /tmp/habblaud-cfg* 2>/dev/null | sort -h | tail -30
```

**Verify**: a contagem final é pequena (só pastas das últimas 24 h); a lista vai na linha do 200 ou na resposta ao
dono. `/tmp/zapgraal.VSaL` continua lá (plano 195).

### Step 5 (STOP: peça autorização ao dono): pasta temporária no macmira

Host remoto do dono (`mira@100.94.162.61`, Tailscale; veja `plans/arquivo/180-zaplaud-macos-nativo-build-versionado.md:8`).
Só com autorização expressa. Primeiro, só leitura:

```bash
ssh -o BatchMode=yes mira@100.94.162.61 'ls -ld /tmp/zap* /private/tmp/zap* "$TMPDIR"zap* 2>/dev/null; du -sh /tmp/zap* "$TMPDIR"zap* 2>/dev/null'
```

Mostre a lista ao dono. Apague só o que ele apontar, pelo caminho exato (`ssh … 'rm -rf -- <caminho>'`). Não mexa no
`Zaplaud Nativo.app` instalado nem em `~/Applications`.

**Verify**: a mesma listagem não mostra mais os caminhos apagados. Sem autorização: anote "Passo 5 não rodado".

## Test plan

- Sem teste novo de unidade: a prova é a contagem de `/tmp/habblaud-??????` antes e depois de rodar os arquivos que
  vazavam (Passo 2) e a suíte inteira (Passo 3). Testar o próprio helper seria testar `rmSync`.
- Verificação: `npm test` → exit 0 e `novas` ≤ 5 por rodada completa (antes: centenas).

## Done criteria

- [ ] `npm run typecheck` exit 0; `npm test` exit 0
- [ ] Passo 2: `novas: 0` para `server/deliveries server/spawn/attachments.test.ts server/messages`
- [ ] `grep -c "setupFiles" vitest.config.ts` → `1`
- [ ] `git status --short` sem arquivos seus fora do escopo
- [ ] Linha do 200 em `plans/README.md` atualizada com as contagens e o estado dos passos 4 e 5

## STOP conditions

- Passo 1 com `novas: 0` (diagnóstico errado).
- Algum teste passa a falhar depois do Passo 2: significa que ele dependia de uma pasta de outro arquivo ou de uma
  pasta que sobrevive ao `afterAll`; relate o nome, não remova o registro.
- O vitest 5 não aceitar `afterAll` em `setupFiles` (erro "hook outside suite" ou equivalente).
- No Passo 4, qualquer pasta que case o padrão mas não seja do usuário atual, ou um `rm` que peça senha.
- No Passo 5, o host não responde ou a chave pede senha: anote e pare; não tente outro usuário ou host.

## Maintenance notes

- Teste novo que precise de pasta temporária: use `tempDir()`; mesmo sem chamar `cleanup`, a pasta some ao fim do
  arquivo. `mkdtempSync` direto continua sendo responsabilidade de quem chama.
- Revisor: conferir que `fixtures.ts` não importa `vitest` (é importado por helpers usados fora do runner) e que o
  `cleanup` individual continua funcionando para testes que apagam no meio.
