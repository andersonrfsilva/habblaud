# Plan 202: Causa e correção de `systemBackReturnsToSessionsThenExits` falhar em `:395` (Activity não chega a `DESTROYED`) no laço do par

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 202 em `plans/README.md`.
>
> **Drift check (rode primeiro)**: `git -C ~/Desenvolvimento/agentes/habblaud diff --stat 361b4330..HEAD -- android/app/src/androidTest/java/br/com/xlinx/habblaud/FixtureUiInstrumentedTest.kt android/app/src/main android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ReadingScreen.kt`
> Se mudou, compare com "Estado atual"; divergência = STOP.

## Status

- **Priority**: P3
- **Effort**: M
- **Risk**: LOW (investigação; a correção prevista mexe só no teste instrumentado)
- **Depends on**: plano 198 (FEITO, `4fc2c243`). **Passos 2 a 5 rodam no emulador e exigem autorização expressa do
  dono** (regra do plano 193 / `AGENTS.md`). O Passo 1 roda sem aparelho.
- **Category**: tests
- **Planned at**: commit `361b4330`, 2026-12-17
- **Origem**: execução do plano 198, Passo 6 (2026-12-17): `:395` falhou em 36 de 50 rodadas do par
  `uncertainSendAsksBeforeResending` + `systemBackReturnsToSessionsThenExits`. Evidência em `dados/hb-198/run-*.txt`
  (ignorado pelo git).

## Why this matters

O teste confere que o "voltar" do sistema leva da conversa à lista e, na segunda vez, sai do app. No laço do par com
a mesma fixture ele falha em 72% das rodadas: a espera de 15 s por `Lifecycle.State.DESTROYED` estoura. Na classe
inteira (10 rodadas do plano 197, `dados/hb-trava/class-*.txt`) e na suíte (361/0 no plano 196) ele passa. Um teste
que depende da ordem vira ruído: ou esconde uma regressão real do voltar, ou gera falso vermelho no gate do plano 194.
Este plano descobre a causa com diagnóstico no próprio teste e corrige no teste, se a causa estiver nele; se estiver
no produto, para e relata.

## Current state

- `android/app/src/androidTest/java/br/com/xlinx/habblaud/FixtureUiInstrumentedTest.kt` (1.174 linhas). O teste
  (HEAD `361b4330`):

```kotlin
// :385-396
    @Test fun systemBackReturnsToSessionsThenExits() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
        fun pressBack() {
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK").close()
        }
        pressBack()
        await(R.string.open_sessions)
        compose.onNodeWithText(text(R.string.open_sessions)).assertIsDisplayed()
        pressBack()
        compose.waitUntil(15_000) { scenario?.state == androidx.lifecycle.Lifecycle.State.DESTROYED }
    }
```

- Falha típica (`dados/hb-198/run-10.txt`):

```
androidx.compose.ui.test.ComposeTimeoutException: Condition still not satisfied after 15000 ms
	at br.com.xlinx.habblaud.FixtureUiInstrumentedTest.systemBackReturnsToSessionsThenExits(FixtureUiInstrumentedTest.kt:395)
Tests run: 2,  Failures: 1
```

  Contagens: `grep -h "^OK (\|^Tests run" dados/hb-198/run-*.txt | sort | uniq -c` → 14 `OK (2 tests)`, 36
  `Failures: 1` (todas em `:395`). No laço anterior (plano 197, `dados/hb-trava/run-*.txt`) eram 23 falhas só em
  `:395` em 50. Nas 10 rodadas da classe (`dados/hb-trava/class-*.txt`) nenhuma falha em `:395`.
- `@Before prepare()` (`:157-178`): limpa o `LocalStateStore`, adiciona o servidor da fixture, `setLastSession(key)`
  e faz login. `@After cleanup()` (`:180-191`): `scenario?.close()`, restaura a tela, limpa o store.
- O teste anterior do par, `uncertainSendAsksBeforeResending` (`:820-851`), deixa na fixture (que é reaproveitada no
  laço) mensagens em `/api/messages` e passa por um diálogo de "envio incerto".
- Voltar no produto: não há `onBackPressed`, `finish()` nem `OnBackPressedCallback` próprio no app; só
  `PlatformBackHandler` (= `androidx.activity.compose.BackHandler`, `UiPlatform.android.kt:21`) em telas e estados:
  `ReadingScreen.kt:455` (`enabled = selected != null && permissionSession == null && !menuExpanded` → fecha a
  conversa), `:475` (busca dentro da conversa), `:491` (busca da lista), `SettingsScreen.kt:108`,
  `NotesScreen.kt:211`, `SkillPicker.kt:120`, `FilesSheet.kt:48`.
- `AndroidManifest.xml:18-20`: `MainActivity` exportada com `MAIN`/`LAUNCHER`, sem `launchMode`.
  `targetSdk = 36`; emulador `habblaud034` = `system-images/android-36/google_apis/x86_64`, 320×640 a 160 dpi.
- Fatos de plataforma que entram nas hipóteses:
  - Desde o Android 12 (API 31), "voltar" na Activity **raiz** de uma tarefa iniciada pelo launcher
    (`ACTION_MAIN` + `CATEGORY_LAUNCHER`) **não finaliza** a Activity: a tarefa vai para o fundo e a Activity fica
    `STOPPED` (estado `CREATED` no `Lifecycle`). `ActivityScenario.launch(Class)` monta o intent com
    `Intent.makeMainActivity`, que tem `MAIN` + `LAUNCHER`.
  - `uiAutomation.executeShellCommand(...)` é assíncrono e devolve um `ParcelFileDescriptor`. O teste fecha o pipe na
    hora (`.close()`), sem esperar o comando terminar. Outros pontos do mesmo arquivo leem a saída até o fim antes de
    seguir (`:582-584`: `AutoCloseInputStream(...).use { it.readBytes() }`).

## Hipóteses (ordem de verificação)

1. **H1, tarefa para o fundo (Android 12+)**: a segunda tecla chega, mas `MainActivity` é raiz de tarefa de launcher e
   só vai a `CREATED` (`STOPPED`); `DESTROYED` nunca vem. Passa quando a Activity não é raiz (sobrou outra Activity na
   tarefa, vinda do teste anterior ou de `ActivityScenario`). Sinal: no estouro, `scenario.state == CREATED`, nenhuma
   `MainActivity` em `RESUMED`, `isTaskRoot == true`, `isFinishing == false`.
2. **H2, voltar consumido por um `BackHandler`**: algum estado deixado pelo teste anterior (diálogo, permissão, busca,
   menu) deixa um `BackHandler` ligado na lista. Sinal: no estouro, `scenario.state == RESUMED` e a lista continua na
   tela.
3. **H3, tecla perdida**: o `input keyevent` é morto ou chega antes da janela recuperar o foco, porque o pipe é fechado
   sem esperar. Sinal: `RESUMED`, lista na tela, e `dumpsys input` / logcat sem o segundo `KEYCODE_BACK` entregue à
   janela do app.
4. **H4, destruição lenta**: `isFinishing == true`, mas `onDestroy` demora mais de 15 s (thread principal presa).
   Sinal: `state` em `CREATED`/`STARTED` com `isFinishing == true`.

## Commands you will need

| Purpose | Command (na raiz do repo) | Expected on success |
|---|---|---|
| Compilar o teste | `cd android && ./gradlew :app:compileDebugAndroidTestKotlin` | `BUILD SUCCESSFUL` |
| Instalar app + teste (emulador, autorizado) | `cd android && ./gradlew :app:installDebug :app:installDebugAndroidTest` | `BUILD SUCCESSFUL` |
| Laço do par (autorizado) | Passo 3 | arquivos `dados/hb-202/pair-*.txt` |
| Suíte completa (autorizado) | `ANDROID_SERIAL=<emulador> ZAPLAUD_TESTE_AUTORIZADO=1 python3 scripts/android-instrumented-ci.py` | `0 failures, 0 errors` |

## Scope

**In scope**:
- `android/app/src/androidTest/java/br/com/xlinx/habblaud/FixtureUiInstrumentedTest.kt`: diagnóstico temporário
  (Passo 2, revertido no Passo 5) e a correção, **só se** a causa for H1 ou H3 (causa no teste).
- `dados/hb-202/` (ignorado pelo git): saídas, logcat, `dumpsys`.
- `plans/README.md` (só a linha do 202).

**Out of scope**:
- Qualquer arquivo de produto (`android/app/src/main/**`, `android/shared/src/**`). Se a causa for H2 ou H4: STOP com
  a evidência; a correção vira outro plano, decidido pelo dono. Em particular, **não** acrescente `finish()` no voltar
  da raiz para o teste passar: isso muda o comportamento padrão do Android 12+ para o usuário.
- `@Ignore` / quarentena deste teste: só com decisão do dono (gate do plano 194).
- `scripts/android-instrumented-ci.py` e a fixture `server/test/android-fixture.ts`.
- `tabletListUsesFilteredServerWithoutChangingConversation` (falhou em `:254` nas 10 rodadas da classe do plano 197):
  outro problema; anote se reaparecer, não investigue aqui.
- O tablet `10.10.10.181:5555` e qualquer aparelho físico.

## Git workflow

- Único checkout `~/Desenvolvimento/agentes/habblaud`, único branch `main`. Proibido: branch, worktree, `git stash`,
  `isolated`, `push --force`, `reset --hard`.
- `git status --short` antes de começar; arquivos sujos que não são seus ficam intactos.
- Commit (só com correção no teste) pelo namespace `commit` do eval, só as suas linhas:
  `d = await commit.draft(repo="/home/anderson/Desenvolvimento/agentes/habblaud"); await d.only("android/app/src/androidTest/java/br/com/xlinx/habblaud/FixtureUiInstrumentedTest.kt", "plans/README.md"); print(d); await d.commit("test(android): <causa> em systemBackReturnsToSessionsThenExits", ["- <H1|H3>: <uma linha>; 50 rodadas do par sem :395"])`.
  Sem correção, commite só `plans/README.md` com `docs(plans): resultado da investigação do 202`.
- Sem push, tag ou deploy. Nunca imprima segredos (este plano não usa nenhum; a senha `android-test` é da fixture).

## Steps

### Step 1: Guardar a evidência e o diagnóstico (sem aparelho)

```bash
mkdir -p dados/hb-202
grep -h "^OK (\|^Tests run" dados/hb-198/run-*.txt | sort | uniq -c | tee dados/hb-202/baseline-198.txt
```

Escreva o diagnóstico temporário em `FixtureUiInstrumentedTest.kt`, **sem** mudar a lógica do teste:

1. Antes do segundo `pressBack()` (linha `:394`), capture:

```kotlin
        val before = compose.runOnUiThread {
            val a = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<MainActivity>().single()
            "taskRoot=${a.isTaskRoot} task=${a.taskId} focus=${a.hasWindowFocus()} categories=${a.intent.categories}"
        }
```

2. Troque a espera `:395` por um `try/catch` de `androidx.compose.ui.test.ComposeTimeoutException` que, no estouro,
   lança `AssertionError` com: `before`, `scenario?.state`, para cada `Stage` a lista de Activities
   (`getActivitiesInStage(stage).map { "${it.javaClass.simpleName} finishing=${it.isFinishing}" }`, dentro de
   `runOnUiThread`), se `onAllNodes(hasText(text(R.string.open_sessions)))` ainda acha nós, e a saída de
   `dumpsys activity activities | grep -E "Task|ActivityRecord|br.com.xlinx"` lida até o fim
   (`ParcelFileDescriptor.AutoCloseInputStream(uiAutomation.executeShellCommand(cmd)).bufferedReader().readText()`;
   `executeShellCommand` não passa pelo shell, então rode `dumpsys activity activities` e filtre em Kotlin com
   `lines().filter { … }`). Em caso de sucesso, registre `before` com `android.util.Log.i("HB202", before)`.

**Verify**: `cd android && ./gradlew :app:compileDebugAndroidTestKotlin` → `BUILD SUCCESSFUL`.

### Step 2 (STOP sem autorização): emulador e fixture

**Só com autorização expressa do dono nesta sessão** para usar o emulador. Sem ela, pare aqui, reverta o diagnóstico
(`git checkout -- android/app/src/androidTest/java/br/com/xlinx/habblaud/FixtureUiInstrumentedTest.kt` só se o
arquivo não tiver mudanças de outra pessoa; senão desfaça à mão) e anote "Passos 2-5 aguardam autorização".

Siga o plano 197 (`plans/197-instrumentado-que-trava-no-before.md`, Passo 2), itens 1, 3 e 4, trocando
`dados/hb-trava/` por `dados/hb-202/`. `adb root` não é necessário. Use o `emulator-NNNN` do AVD `habblaud034`
(`adb -s emulator-NNNN emu avd name`) em `ANDROID_SERIAL`; nunca o tablet. Deixe um logcat gravando:
`adb logcat -c && (adb logcat -v time > dados/hb-202/logcat.txt &)`.

**Verify**: `grep -q '"ready":true' dados/hb-202/fixture.out` e `adb reverse --list` mostra as duas portas.

### Step 3 (autorizado): reproduzir com diagnóstico

```bash
T=br.com.xlinx.habblaud.FixtureUiInstrumentedTest
run() { timeout 120 adb shell am instrument -w -r -e fixture true -e fixtureLocalPort "$PORT" -e class "$1" \
  br.com.xlinx.habblaud.test/androidx.test.runner.AndroidJUnitRunner > "$2" 2>&1; }
for i in $(seq 1 20); do run "$T#uncertainSendAsksBeforeResending,$T#systemBackReturnsToSessionsThenExits" dados/hb-202/pair-$i.txt; done
for i in $(seq 1 20); do run "$T#systemBackReturnsToSessionsThenExits" dados/hb-202/alone-$i.txt; done
grep -l "kt:39[0-9]\|AssertionError" dados/hb-202/pair-*.txt | wc -l
grep -l "kt:39[0-9]\|AssertionError" dados/hb-202/alone-*.txt | wc -l
grep "HB202" dados/hb-202/logcat.txt | sort | uniq -c
```

**Verify**: há pelo menos uma falha com a mensagem do diagnóstico. Se 0 falhas em 40 rodadas, STOP: não reproduziu
com o diagnóstico (o próprio diagnóstico pode ter mudado o tempo); relate as contagens.

### Step 4 (autorizado): classificar e corrigir

Compare `before` e o estado no estouro das rodadas que falharam com o `before` das que passaram (`HB202` no logcat):

- **H1** (`state=CREATED`, nenhuma `MainActivity` em `RESUMED`, `taskRoot=true`, `finishing=false`; nas que passam,
  `taskRoot=false`): o teste espera um comportamento que o Android 12+ não tem. Correção no teste: a segunda tecla
  deve tirar o app do primeiro plano. Troque a espera por
  `compose.waitUntil(15_000) { scenario?.state?.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) == false }`
  (o arquivo não importa `Lifecycle`; use o nome completo, como a linha `:395` faz) (aceita `CREATED`, o
  fundo, e `DESTROYED`) e mantenha o nome do teste (o app sai da tela). Anote na linha do 202 que, no Android 12+,
  voltar na raiz manda a tarefa para o fundo.
- **H3** (`state=RESUMED`, lista na tela, e o logcat não mostra a segunda tecla entregue, ou `focus=false` no
  `before`): troque `pressBack()` para ler a saída até o fim, como em `:582-584`, e espere foco antes da segunda
  tecla (`compose.waitUntil(15_000) { compose.runOnUiThread { <a Activity RESUMED>.hasWindowFocus() } }`).
- **H2** ou **H4**: STOP. Relate o `before`, o estado, a lista por `Stage` e o trecho do logcat; não mexa no produto.

Depois da correção (H1 ou H3), **remova o diagnóstico do Passo 1**, mantendo só a correção.

**Verify**: `cd android && ./gradlew :app:compileDebugAndroidTestKotlin :app:installDebugAndroidTest` →
`BUILD SUCCESSFUL`; `git diff --stat` mostra só `FixtureUiInstrumentedTest.kt` com poucas linhas.

### Step 5 (autorizado): provar e encerrar

Com a correção instalada, na mesma fixture:

```bash
for i in $(seq 1 50); do run "$T#uncertainSendAsksBeforeResending,$T#systemBackReturnsToSessionsThenExits" dados/hb-202/fix-$i.txt; done
grep -l "kt:39[0-9]" dados/hb-202/fix-*.txt | wc -l
```

Depois, uma rodada da suíte completa (`ZAPLAUD_TESTE_AUTORIZADO=1 python3 scripts/android-instrumented-ci.py`, com a
fixture do laço fechada antes, porque a porta 14748 é a mesma). Ao terminar:
`for p in br.com.xlinx.habblaud br.com.xlinx.habblaud.test; do adb shell am force-stop $p; done`, feche a fixture
(`exec 7>&-`), `adb reverse --remove-all`, pare o logcat, `adb emu kill`.

**Verify**: `0` arquivos com `kt:39x` em 50 rodadas; a suíte termina com `0 failures, 0 errors` (ou só as falhas que já
estavam em quarentena, como `@Ignore`). Commit conforme "Git workflow".

## Test plan

- Não há teste novo: o próprio instrumentado é o alvo. A prova é 0/50 falhas no par (antes 36/50) mais a suíte
  completa verde.
- Se a correção for H1, conferir à mão no `fix-*.txt` que o teste continua falhando se a segunda tecla **não** for
  enviada (comente o segundo `pressBack()` numa rodada, rode só `systemBack…`, veja a falha e desfaça). Isso prova que
  a nova condição não passa sempre.

## Done criteria

- [ ] Causa classificada (H1, H2, H3 ou H4) com a evidência copiada para a linha do 202
- [ ] Se H1/H3: `grep -l "kt:39[0-9]" dados/hb-202/fix-*.txt | wc -l` → `0` em 50 rodadas; suíte completa sem falha
      nova; diagnóstico removido (`grep -c "HB202" android/app/src/androidTest/java/br/com/xlinx/habblaud/FixtureUiInstrumentedTest.kt` → `0`)
- [ ] Se H2/H4: nenhum arquivo do repositório modificado além de `plans/README.md`
- [ ] Emulador desligado, `adb reverse --list` vazio, fixture fechada
- [ ] Linha do 202 em `plans/README.md` atualizada

## STOP conditions

- Sem autorização do dono para o emulador (Passos 2-5).
- Não reproduz com o diagnóstico em 40 rodadas (Passo 3).
- A causa é H2 ou H4, ou qualquer outra que exija mudar arquivo de produto.
- A correção H1 faria o teste passar mesmo sem a segunda tecla (controle do "Test plan" falha).
- O emulador disponível não é o `habblaud034` (API 36) ou só há aparelho físico conectado.

## Maintenance notes

- Se o produto um dia tratar o voltar na raiz (ex.: "toque de novo para sair"), este teste precisa mudar junto.
- O padrão `executeShellCommand(...).close()` também aparece em `:118`, `:290` e `:681`. Se a causa for H3, vale
  aplicar a mesma leitura até o fim nesses pontos em outro plano (não aqui: eles não falham hoje).
