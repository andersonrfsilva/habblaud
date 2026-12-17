# Plan 196: A suíte instrumentada termina sozinha quando trava e roda os dois módulos mesmo com falha no app

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 196 em `plans/README.md`.
>
> **Drift check (rode primeiro)**: `git -C ~/Desenvolvimento/agentes/habblaud diff --stat d4ebea94..HEAD -- scripts/android-instrumented-ci.py`
> Se mudou, compare com "Estado atual"; divergência = STOP.

## Status

- **Priority**: P2
- **Effort**: S
- **Risk**: LOW (só o roteiro de CI; nada de produto)
- **Depends on**: none (usa a trava do 193, já no código). O Passo 4 roda no emulador e exige autorização do dono.
- **Category**: tests / dx
- **Planned at**: commit `d4ebea94`, 2026-12-17
- **Origem**: execução dos planos 192/194 em 2026-12-17

## Why this matters

`scripts/android-instrumented-ci.py` é o único jeito de rodar a suíte instrumentada (emulador) com as fixtures. Em
2026-12-17 um teste travou (`FixtureUiInstrumentedTest`, ver plano 197) e o roteiro ficou mais de 30 min parado até
alguém mandar SIGINT. Depois disso foi preciso parar os pacotes no emulador à mão, porque matar o Gradle não para a
instrumentação no aparelho. O roteiro espera o Gradle num laço sem prazo nenhum. E roda os dois módulos numa só
chamada do Gradle sem `--continue`: quando `:app:connectedDebugAndroidTest` falha, `:shared:connectedAndroidDeviceTest`
nem roda, e a rodada não diz nada sobre o `shared`. Com este plano, uma trava vira falha com logcat em no máximo 40
min, o aparelho fica limpo (também no Ctrl-C), e uma rodada vermelha mostra o resultado dos dois módulos.

## Current state

- `scripts/android-instrumented-ci.py` (HEAD `d4ebea94`) — roteiro da suíte instrumentada; chamado por
  `.github/workflows/android.yml:131` (workflow desativado pelo dono; o arquivo fica) e à mão com autorização.
  - Laço de espera sem prazo, `scripts/android-instrumented-ci.py:192-206`:

```python
        started = time.time()
        gradle = subprocess.Popen([
            './gradlew', '--max-workers=4', ':shared:connectedAndroidDeviceTest', ':app:connectedDebugAndroidTest',
            '-Pandroid.testInstrumentationRunnerArguments.fixture=true',
            ...
        ], cwd='android', start_new_session=True)
        while gradle.poll() is None:
            if fixture.poll() is not None:
                raise RuntimeError('Fixture exited during tests')
            time.sleep(0.5)
        if gradle.returncode:
            return gradle.returncode
```

  - Limpeza, `scripts/android-instrumented-ci.py:215-218`. Ela mata o grupo do Gradle, mas não para nada no aparelho:

```python
    finally:
        if gradle is not None and gradle.poll() is None:
            os.killpg(gradle.pid, signal.SIGTERM)
            gradle.wait()
        if not succeeded:
            ...  # grava android/build/instrumented-diagnostics/logcat.txt (adb logcat -d, timeout=30)
```

  - `self_test()` (linhas 70-113) roda sem aparelho e sem trava (`--self-test`, linhas 117-118); é onde a lógica
    nova ganha teste.
  - `adb` é chamado sem `-s`: o `adb` respeita `ANDROID_SERIAL`, que a trava (`scripts/device-guard.sh android`,
    linha 119) exige.
- Duração real, dos XML da última rodada verde (2026-12-17, emulador `habblaud034`, API 36): `app` 52 testes em
  130 s, `shared` 309 testes em 50 s. Mesmo somando build e instalação, a rodada inteira cabe com folga em 40 min.
- Pacotes no aparelho, confirmados no logcat da rodada (`cmp=...`): `br.com.xlinx.habblaud` (app, onde os testes do
  app rodam), `br.com.xlinx.habblaud.test` (APK de teste do app), `br.com.xlinx.habblaud.shared.test` (APK de teste
  do `shared`). `am force-stop` com pacote não instalado não dá erro.
- Por que não usar o prazo por teste do AndroidJUnitRunner (`timeout_msec`): ele só cobre o corpo do `@Test`, não o
  `@Before`. O travamento observado foi no `@Before` (plano 197), então não ajudaria.
- Convenções do roteiro: mensagens de erro em inglês dentro de `RuntimeError` (o `__main__` imprime
  `Instrumented CI failed: ...` e sai 1), subprocessos com `check=False` na limpeza.

## Commands you will need

| Purpose | Command (na raiz do repo) | Expected on success |
|---|---|---|
| Sintaxe | `python3 -m py_compile scripts/android-instrumented-ci.py` | exit 0 |
| Self-test (sem aparelho) | `python3 scripts/android-instrumented-ci.py --self-test` | imprime `self-test ok`, exit 0 |
| Trava continua na frente | `env -u ZAPLAUD_TESTE_AUTORIZADO -u GITHUB_ACTIONS python3 scripts/android-instrumented-ci.py; echo $?` | mensagem `Bloqueado: ...`, `3` |
| Limpeza | `rm -rf scripts/__pycache__` | — |

## Scope

**In scope**:
- `scripts/android-instrumented-ci.py`
- `plans/README.md` (só a linha do 196)

**Out of scope**:
- Corrigir o teste que trava. Isso é o plano 197.
- `scripts/device-guard.sh`, `scripts/android-files-instrumented.py`, `.github/workflows/*.yml`.
- Prazo por teste (`timeout_msec` ou regra `Timeout` do JUnit). Não cobre o `@Before` e muda a thread dos testes
  Compose; fica de fora.
- Variável de ambiente para configurar o prazo. Ninguém pediu; uma constante com comentário basta.
- Arquivos não commitados de outros agentes em `git status`.

## Git workflow

- Único checkout `~/Desenvolvimento/agentes/habblaud`, único branch `main`. Proibido: branch, worktree, `git stash`,
  `isolated`, `push --force`, `reset --hard`.
- `git status --short` antes de começar; arquivos sujos que não são seus ficam intactos.
- Commit pelo namespace `commit` do eval, só as suas linhas:
  `d = await commit.draft(repo="/home/anderson/Desenvolvimento/agentes/habblaud"); await d.only("scripts/android-instrumented-ci.py", "plans/README.md"); print(d); await d.commit("test(android): suíte instrumentada com prazo e --continue", ["- trava vira falha em 40 min, para os pacotes no aparelho; shared roda mesmo com app vermelho"])`.
- Sem push, tag ou deploy.
- Nunca imprima segredos; este roteiro não lê nenhum.

## Steps

### Step 1: Prazo no laço de espera, numa função testável

Em `scripts/android-instrumented-ci.py`:

1. Perto de `REQUIRED_SHARED`, uma constante com o porquê numa linha:

```python
# Rodada verde de 2026-12-17: ~3 min de testes; o resto é build e instalação. Passou disso, travou.
GRADLE_TIMEOUT = 40 * 60
```

2. Uma função no lugar do laço (antes de `self_test`):

```python
def wait_for_gradle(gradle, fixture, timeout):
    deadline = time.monotonic() + timeout
    while gradle.poll() is None:
        if fixture.poll() is not None:
            raise RuntimeError('Fixture exited during tests')
        if time.monotonic() >= deadline:
            raise RuntimeError(f'Instrumented tests exceeded {timeout} s; stopping Gradle and the test packages')
        time.sleep(0.5)
```

3. Em `main()`, troque as linhas 201-204 (o `while gradle.poll() is None:` e seu corpo) por
   `wait_for_gradle(gradle, fixture, GRADLE_TIMEOUT)`. O `if gradle.returncode:` seguinte fica igual.

**Verify**: `python3 -m py_compile scripts/android-instrumented-ci.py` → exit 0;
`grep -c "while gradle.poll" scripts/android-instrumented-ci.py` → `1` (só dentro de `wait_for_gradle`).

### Step 2: Parar os pacotes no aparelho antes de matar o Gradle

No `finally` de `main()`, dentro do `if gradle is not None and gradle.poll() is None:` e **antes** do
`os.killpg(gradle.pid, signal.SIGTERM)`, pare a instrumentação no aparelho. Esse bloco roda no prazo estourado e
também no Ctrl-C (`Interrupted`). Os dois casos deixavam o teste rodando no emulador.

```python
        if gradle is not None and gradle.poll() is None:
            # Matar o Gradle não para a instrumentação no aparelho.
            for package in ('br.com.xlinx.habblaud', 'br.com.xlinx.habblaud.test', 'br.com.xlinx.habblaud.shared.test'):
                try:
                    subprocess.run(['adb', 'shell', 'am', 'force-stop', package], check=False, timeout=30)
                except subprocess.TimeoutExpired:
                    print(f'adb force-stop {package} timed out', file=sys.stderr)
            os.killpg(gradle.pid, signal.SIGTERM)
            gradle.wait()
```

O logcat continua sendo coletado depois disso, pelo bloco `if not succeeded:` que já existe.

**Verify**: `python3 -m py_compile scripts/android-instrumented-ci.py` → exit 0;
`grep -c "am', 'force-stop'" scripts/android-instrumented-ci.py` → `1`.

### Step 3: `--continue` e self-test do prazo

1. Na lista do `subprocess.Popen` do Gradle, logo depois de `'--max-workers=4',`, acrescente `'--continue',`.
   O retorno não muda: Gradle com falha devolve código diferente de zero, e o roteiro sai com ele (linha
   `if gradle.returncode: return gradle.returncode`). A diferença é que os dois módulos rodam e o Gradle lista
   cada tarefa que falhou.
2. Em `self_test()`, antes do `print('self-test ok')`, um caso para o prazo com processos `sleep` (sem aparelho):

```python
    stuck = subprocess.Popen(['sleep', '30'])
    alive = subprocess.Popen(['sleep', '30'])
    try:
        try:
            wait_for_gradle(stuck, alive, 0.2)
        except RuntimeError as error:
            assert 'exceeded' in str(error), str(error)
        else:
            raise AssertionError('Expected timeout')
        alive.kill(); alive.wait()
        try:
            wait_for_gradle(stuck, alive, 30)
        except RuntimeError as error:
            assert 'Fixture exited' in str(error), str(error)
        else:
            raise AssertionError('Expected fixture exit')
    finally:
        for process in (stuck, alive):
            process.kill()
            process.wait()
```

**Verify**: `python3 scripts/android-instrumented-ci.py --self-test` → `self-test ok`, exit 0, em menos de 5 s;
`grep -c "'--continue'" scripts/android-instrumented-ci.py` → `1`;
`env -u ZAPLAUD_TESTE_AUTORIZADO -u GITHUB_ACTIONS python3 scripts/android-instrumented-ci.py; echo $?` → `Bloqueado: ...` e `3`;
`rm -rf scripts/__pycache__`.

### Step 4 (STOP sem autorização): rodada real no emulador

**Só rode com autorização expressa do dono nesta sessão** (regra do `AGENTS.md`; o pedido de mudança não conta como
autorização). Sem ela, pule este passo e anote "Passo 4 não rodado (sem autorização)" na linha do 196.

Com autorização: emulador `habblaud034` (`$ANDROID_HOME/emulator/emulator -avd habblaud034 -no-window -no-audio
-no-snapshot-save`), e então
`ANDROID_SERIAL=emulator-5554 ZAPLAUD_TESTE_AUTORIZADO=1 python3 scripts/android-instrumented-ci.py`. Use o serial
que `adb devices` mostrar para o emulador, nunca o do tablet `10.10.10.181:5555` nem outro aparelho físico.
Depois feche o emulador com `adb -s emulator-5554 emu kill`.

**Verify**: exit 0 e `Android test results: N tests, 0 failures, 0 errors`; se sair diferente de zero, o log do
Gradle precisa mostrar as duas tarefas (`:shared:connectedAndroidDeviceTest` e `:app:connectedDebugAndroidTest`)
executadas. Um travamento real agora termina em até 40 min com `Instrumented tests exceeded 2400 s` e
`android/build/instrumented-diagnostics/logcat.txt` novo. Nesse caso, guarde o logcat para o plano 197
(`cp android/build/instrumented-diagnostics/logcat.txt dados/hb-trava-$(date +%Y%m%d-%H%M).txt`).

## Test plan

- Caso novo no `self_test()` (Passo 3): o prazo estoura com Gradle parado, e a fixture morta continua sendo
  detectada. Molde: os casos `expect_rejection` já existentes na mesma função.
- Verificação: `python3 scripts/android-instrumented-ci.py --self-test` → `self-test ok`.

## Done criteria

- [ ] `python3 -m py_compile scripts/android-instrumented-ci.py` exit 0
- [ ] `python3 scripts/android-instrumented-ci.py --self-test` imprime `self-test ok`
- [ ] `grep -c "'--continue'" scripts/android-instrumented-ci.py` → 1; `grep -c "GRADLE_TIMEOUT" scripts/android-instrumented-ci.py` → 2
- [ ] Sem autorização, o roteiro ainda sai 3 pela trava
- [ ] `git status --short` sem arquivos seus fora do escopo; `scripts/__pycache__` apagado
- [ ] Linha do 196 em `plans/README.md` atualizada (com o resultado do Passo 4 ou "não rodado")

## STOP conditions

- O laço das linhas 201-204 ou o `finally` das linhas 215-218 não batem com os trechos acima (drift).
- O `--self-test` passaria a exigir `adb`, emulador ou a trava (a lógica nova vazou para fora de `wait_for_gradle`).
- Qualquer verificação dos passos 1-3 exigiria `adb` ou emulador de verdade.
- No Passo 4, `adb devices` mostra só aparelho físico, ou mais de um emulador e você não sabe qual é o
  `habblaud034`. Não escolha: relate.
- No Passo 4, a rodada verde passa de 40 min sem travar (o prazo está curto para esta máquina). Relate a duração em
  vez de aumentar a constante por conta própria.

## Maintenance notes

- Se a suíte crescer muito (hoje são ~3 min de testes), reveja `GRADLE_TIMEOUT` com base na duração dos XML
  (`time=` do `testsuite`), não no palpite.
- Pacote de teste novo (outro módulo com `connected*Test`) entra na tupla do `force-stop`.
- O revisor deve conferir que o `force-stop` está no bloco que só roda com o Gradle ainda vivo. Fora dele, uma
  rodada verde mataria o app à toa, o que não faz mal, mas mascara a intenção.
