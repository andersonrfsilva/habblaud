# Plan 193: Testes em emulador, simulador, Xvfb, sessão gráfica ou aparelho do dono só rodam com autorização explícita

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 193 em `plans/README.md`.
>
> **Drift check (rode primeiro)**: `git -C ~/Desenvolvimento/agentes/habblaud diff --stat b9f1cbed..HEAD -- AGENTS.md CLAUDE.md CONTRIBUTING.md scripts/android-instrumented-ci.py scripts/android-files-instrumented.py scripts/android-screens.sh scripts/ios-smoke.sh scripts/ios-native-tests.sh android/desktop/macos-smoke/ android/desktop/install-andersonix.sh`
> Se algum mudou, compare com "Estado atual"; divergência = STOP.

## Status

- **Priority**: P2
- **Effort**: S
- **Risk**: LOW
- **Depends on**: none
- **Category**: dx / process
- **Planned at**: commit `b9f1cbed`, 2026-12-17
- **Origem**: auditoria Codex 2026-12-10 a 16, achado HB-05 (MED)

## Why this matters

O `AGENTS.md` já diz que testes em emulador, simulador, Xvfb ou nos aparelhos do dono exigem autorização expressa,
mas a regra é só texto. Entre 12-12 e 12-16 agentes subiram emuladores em seis sessões, rodaram `xvfb-run` no
andersonix, injetaram teclado/mouse na sessão gráfica real do macmira (`launchctl asuser`) e mandaram `input tap`,
`keyevent BACK` e `uiautomator` para o celular M35 do dono, quase sempre sem autorização clara ("confere aí" foi
lido como autorização). Pior: os roteiros Android chamam `adb` e `connected*AndroidTest` sem serial, e o Gradle
instala e roda em **todos** os aparelhos conectados, incluindo o celular do dono se ele estiver no `adb`. Depois
deste plano, a regra diz o que conta como autorização, e cada roteiro que toca aparelho/sessão gráfica recusa rodar
sem um sinal explícito, e nunca escolhe o celular por padrão.

## Current state

- `AGENTS.md:11-12` (texto atual):

```
Testes em emulador, simulador, Xvfb ou nos aparelhos do dono só com autorização expressa dele. Pedido de mudança:
implementar e compilar.
```

- `CLAUDE.md` — cópia quase igual do `AGENTS.md` (arquivo separado, não link) que **não** tem essa regra nem o
  parágrafo do Zaplaud/Rust. O Claude Code lê `CLAUDE.md`.
- Roteiros que tocam aparelho ou sessão gráfica (todos lidos em `b9f1cbed`):
  - `scripts/android-instrumented-ci.py` — sobe fixtures, faz `adb reverse` sem `-s` e roda
    `./gradlew :shared:connectedAndroidDeviceTest :app:connectedDebugAndroidTest` (linhas 175-197); `main()` começa
    na linha 116 e trata `--self-test` nas linhas 117-118 (`self_test()` nas linhas 70-114). É chamado pelo workflow `.github/workflows/android.yml:131`
    (GitHub Actions, hoje desativado pelo dono, mas o arquivo continua).
  - `scripts/android-files-instrumented.py` — `main()` na linha 68: `adb reverse` sem `-s` e
    `./gradlew :app:connectedDebugAndroidTest` (linhas 77-90). Também é importado como módulo pelo
    `android-instrumented-ci.py` (só `start_fixture`/`stop_fixture`): a trava vai no `main()`, não no topo do módulo.
  - `scripts/android-screens.sh` — sobe/usa o emulador `habblaud034`, sempre com `adb -s "$SERIAL"` depois de achar um
    `emulator-*` (linhas 65-95), mas mexe em tamanho, densidade, fonte e modo noturno do aparelho.
  - `scripts/ios-smoke.sh` e `scripts/ios-native-tests.sh` — simulador iOS no Mac (chamados por
    `.github/workflows/ios.yml:67,70`).
  - `android/desktop/macos-smoke/smoke.sh` — abre o app na sessão gráfica do Mac com `DYLD_INSERT_LIBRARIES`.
  - `android/desktop/macos-smoke/consumo.sh` — fecha o Zaplaud Nativo **real** do dono, sobe variantes pela sessão
    gráfica (`launchctl asuser`) e reabre o app.
  - `android/desktop/install-andersonix.sh` — instala o binário no andersonix (máquina do dono) e reabre o app na
    sessão gráfica dele (`systemd-run --user ... DISPLAY=:0`). É instalação em máquina do dono: também precisa da trava.
- O Gradle Android respeita a variável `ANDROID_SERIAL` para limitar `connected*Test` a um aparelho; o `adb` também.
- O repositório não tem teste para roteiros de shell; testes Node ficam em `server/**/*.test.ts`
  (`vitest.config.ts`). Molde de teste que executa processo: `server/test/hooks-install.test.ts` (usa `spawnSync`).
- Convenções: bash com `set -euo pipefail`, mensagens de erro em português, saída `>&2`.

## Commands you will need

| Purpose | Command (na raiz do repo) | Expected on success |
|---|---|---|
| Sintaxe bash | `bash -n scripts/device-guard.sh scripts/android-screens.sh scripts/ios-smoke.sh scripts/ios-native-tests.sh android/desktop/macos-smoke/*.sh android/desktop/install-andersonix.sh` | exit 0 |
| Sintaxe Python | `python3 -m py_compile scripts/android-instrumented-ci.py scripts/android-files-instrumented.py` | exit 0 |
| Self-test existente | `python3 scripts/android-instrumented-ci.py --self-test` | exit 0 |
| Teste novo | `npx vitest run server/test/device-guard.test.ts` | passa |
| Suíte | `npm test` | exit 0 |

## Scope

**In scope**:
- `scripts/device-guard.sh` (criar)
- `server/test/device-guard.test.ts` (criar)
- `scripts/android-instrumented-ci.py`, `scripts/android-files-instrumented.py`, `scripts/android-screens.sh`,
  `scripts/ios-smoke.sh`, `scripts/ios-native-tests.sh`, `android/desktop/macos-smoke/smoke.sh`,
  `android/desktop/macos-smoke/consumo.sh`, `android/desktop/install-andersonix.sh` (só a chamada da trava)
- `AGENTS.md`, `CLAUDE.md` (regra), `CONTRIBUTING.md` (como rodar com a variável)
- `plans/README.md` (só a linha do 193)

**Out of scope**:
- Rodar qualquer um desses roteiros de verdade (é justamente o que exige autorização).
- `.github/workflows/*.yml` — a trava libera `GITHUB_ACTIONS=true`; não religue nem edite workflows.
- `zaplaud-rs/**` (bloqueado pelo dono).
- `~/.omp/agent/AGENTS.md` e `~/Desenvolvimento/AGENTS.md` (regras globais do dono; fora deste repositório).
- Arquivos não commitados de outros agentes em `git status`.

## Git workflow

- Único checkout `~/Desenvolvimento/agentes/habblaud`, único branch `main`. Proibido: branch, worktree, `git stash`,
  `isolated`, `push --force`, `reset --hard`.
- `git status --short` antes de começar; arquivos sujos que não são seus ficam intactos.
- Commit pelo namespace `commit` do eval, só os arquivos do escopo (`d.only(...)` com a lista acima), mensagem
  `chore(testes): roteiros de aparelho exigem autorização explícita` com corpo `- trava ZAPLAUD_TESTE_AUTORIZADO e serial explícito (HB-05)`.
- Sem push, tag ou deploy (este plano não publica nada).

## Steps

### Step 1: A trava, num lugar só

Crie `scripts/device-guard.sh` (executável, `chmod 755`), chamado como processo (não `source`), com um argumento de
alvo: `android`, `android-emulator`, `ios-simulator`, `xvfb`, `macos-gui` ou `andersonix`. Comportamento:

1. `GITHUB_ACTIONS=true` → exit 0 (runner descartável do CI).
2. `ZAPLAUD_TESTE_AUTORIZADO` diferente de `1` → mensagem em `>&2` e **exit 3**:
   `Bloqueado: <alvo> exige autorização expressa do dono nesta sessão (AGENTS.md). Depois dela, rode com ZAPLAUD_TESTE_AUTORIZADO=1.`
3. Alvo `android`: exige `ANDROID_SERIAL` definido (senão exit 3, "defina ANDROID_SERIAL; o Gradle roda em todos os
   aparelhos conectados"). Se `ANDROID_SERIAL` não começa com `emulator-`, exige também
   `ZAPLAUD_APARELHO_FISICO` igual a `ANDROID_SERIAL` (o dono nomeou aquele aparelho); senão exit 3 com
   "aparelho físico <serial> exige ZAPLAUD_APARELHO_FISICO=<serial>".
4. Alvo `android-emulator` (o `android-screens.sh`, que escolhe sozinho um `emulator-*`): só os itens 1-2.
5. Demais alvos: só os itens 1-2.
6. Alvo desconhecido ou ausente → exit 2 com uso.

Comentário de uma linha no topo dizendo o porquê (regra do `AGENTS.md`).

**Verify**:
`bash -n scripts/device-guard.sh`; `env -u ZAPLAUD_TESTE_AUTORIZADO -u GITHUB_ACTIONS bash scripts/device-guard.sh xvfb; echo $?` → `3`;
`ZAPLAUD_TESTE_AUTORIZADO=1 bash scripts/device-guard.sh xvfb; echo $?` → `0`.

### Step 2: Teste da trava

Crie `server/test/device-guard.test.ts` (vitest; rode o script com `spawnSync('bash', ['scripts/device-guard.sh', alvo], { env })`,
partindo de um `env` sem `ZAPLAUD_*`, `ANDROID_SERIAL` nem `GITHUB_ACTIONS`). Casos:

1. sem autorização → status 3 (alvo `xvfb`);
2. `GITHUB_ACTIONS=true` sem autorização → 0 (alvo `android`, sem serial);
3. autorizado, `android`, sem `ANDROID_SERIAL` → 3;
4. autorizado, `android`, `ANDROID_SERIAL=emulator-5554` → 0;
5. autorizado, `android`, `ANDROID_SERIAL=R5CX123` sem `ZAPLAUD_APARELHO_FISICO` → 3;
6. o mesmo com `ZAPLAUD_APARELHO_FISICO=R5CX123` → 0; com `ZAPLAUD_APARELHO_FISICO=outro` → 3;
7. alvo desconhecido → 2.

**Verify**: `npx vitest run server/test/device-guard.test.ts` → 7 (ou mais) testes passam.

### Step 3: Ligar a trava nos roteiros

- Bash: logo depois de `set -euo pipefail` (e antes de qualquer `adb`, emulador, Xvfb, `ssh` ou app), uma linha:
  - `scripts/android-screens.sh`: `bash "$ROOT/scripts/device-guard.sh" android-emulator` (depois de definir `ROOT`);
  - `scripts/ios-smoke.sh`, `scripts/ios-native-tests.sh`: `bash "$(dirname "$0")/device-guard.sh" ios-simulator`
    antes do `cd`/do Python embutido;
  - `android/desktop/macos-smoke/smoke.sh`, `consumo.sh`: `bash "$(dirname "$0")/../../../scripts/device-guard.sh" macos-gui`;
  - `android/desktop/install-andersonix.sh`: `bash "$repo/scripts/device-guard.sh" andersonix` logo depois de
    calcular `repo`.
  Com `set -e`, exit 3 da trava encerra o roteiro.
- Python: no início de `main()` de `scripts/android-instrumented-ci.py` e de `scripts/android-files-instrumented.py`
  (não no topo do módulo, porque o primeiro importa o segundo):

```python
    guard = subprocess.run(['bash', str(Path(__file__).with_name('device-guard.sh')), 'android'], check=False)
    if guard.returncode:
        return guard.returncode
```

  No `android-instrumented-ci.py`, a trava fica logo depois do `if sys.argv[1:] == ['--self-test']: return self_test()`
  (linhas 117-118) e antes de subir a fixture: o self-test não toca aparelho e continua rodando sem autorização.

**Verify**: os comandos de sintaxe da tabela → exit 0;
`env -u ZAPLAUD_TESTE_AUTORIZADO -u GITHUB_ACTIONS python3 scripts/android-files-instrumented.py; echo $?` → `3`, sem
nenhuma linha de fixture/gradle impressa;
`env -u ZAPLAUD_TESTE_AUTORIZADO -u GITHUB_ACTIONS bash scripts/android-screens.sh; echo $?` → `3` sem subir emulador;
self-test do `android-instrumented-ci.py` continua exit 0 sem a variável.

### Step 4: A regra escrita

Em `AGENTS.md`, troque as linhas 11-12 por (mesmo parágrafo, mesma largura de linha ~120):

```
Testes em emulador, simulador, Xvfb, na sessão gráfica ou nos aparelhos e máquinas do dono (M35, M54, andersonix,
macmira) só com autorização expressa dele nesta sessão, que nomeie o alvo; "confere aí" ou pedido de mudança não é
autorização. Pedido de mudança: implementar e compilar. Com a autorização, rode o roteiro com
ZAPLAUD_TESTE_AUTORIZADO=1 e, no Android, ANDROID_SERIAL=<serial> (aparelho físico também exige
ZAPLAUD_APARELHO_FISICO=<serial>). Nunca injete toque, tecla ou mouse (`adb shell input`, `uiautomator`,
`launchctl asuser`, `xdotool`) na sessão real do dono sem essa autorização.
```

Copie o mesmo parágrafo para `CLAUDE.md`, no mesmo ponto (depois do primeiro parágrafo). Em `CONTRIBUTING.md:46`,
onde diz "Rode os testes instrumentados em um emulador isolado com `python3 scripts/android-instrumented-ci.py`",
acrescente: "com `ANDROID_SERIAL=emulator-NNNN` e `ZAPLAUD_TESTE_AUTORIZADO=1` (sem isso o roteiro recusa)".

**Verify**: `grep -c "ZAPLAUD_TESTE_AUTORIZADO" AGENTS.md CLAUDE.md CONTRIBUTING.md` → cada arquivo ≥ 1.

### Step 5: Suíte e commit

**Verify**: `npm test` → exit 0; `git show --stat HEAD` → só arquivos do escopo.

## Test plan

- Novo: `server/test/device-guard.test.ts`, 7 casos do Passo 2 (bloqueio, CI, serial ausente, emulador, físico sem e
  com nome, alvo inválido).
- Prova de ligação sem aparelho: os comandos de "Verify" do Passo 3 (exit 3 antes de qualquer efeito).
- Nada roda em emulador/aparelho neste plano.

## Done criteria

- [ ] `npx vitest run server/test/device-guard.test.ts` passa; `npm test` exit 0
- [ ] `grep -l "device-guard.sh" scripts/android-instrumented-ci.py scripts/android-files-instrumented.py scripts/android-screens.sh scripts/ios-smoke.sh scripts/ios-native-tests.sh android/desktop/macos-smoke/smoke.sh android/desktop/macos-smoke/consumo.sh android/desktop/install-andersonix.sh | wc -l` → `8`
- [ ] Sem a variável, `python3 scripts/android-files-instrumented.py` e `bash scripts/android-screens.sh` saem com 3 sem efeito
- [ ] `AGENTS.md`, `CLAUDE.md` e `CONTRIBUTING.md` citam `ZAPLAUD_TESTE_AUTORIZADO`
- [ ] Nenhum arquivo fora do escopo modificado por você
- [ ] Linha do 193 em `plans/README.md` atualizada

## STOP conditions

- Algum roteiro listado não existe mais ou ganhou outro ponto de entrada (drift).
- O self-test do `android-instrumented-ci.py` passaria a exigir a variável (a trava ficou no lugar errado).
- Qualquer verificação exigiria rodar emulador, simulador, Xvfb, `ssh` para o andersonix/macmira ou `adb` de verdade.
- Aparecer outro roteiro do repositório (fora de `zaplaud-rs/`) que chama `adb`, `xvfb-run`, `simctl`,
  `launchctl asuser` ou `xdotool` e não está na lista: relate em vez de ampliar o escopo por conta própria.

## Maintenance notes

- Roteiro novo que toque aparelho, simulador, Xvfb ou sessão gráfica deve chamar `scripts/device-guard.sh <alvo>` na
  primeira linha útil; o revisor deve recusar sem isso.
- A trava é um freio contra engano, não segurança: quem tem shell pode definir a variável. O que a torna útil é a
  regra do `AGENTS.md` dizer quando defini-la.
- `zaplaud-rs/scripts/*` ficou de fora porque o Rust está bloqueado; se for desbloqueado, aplique a mesma trava.
