# Plan 197: Achar e corrigir o travamento intermitente no `@Before` do `FixtureUiInstrumentedTest`

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 197 em `plans/README.md`.
>
> **Drift check (rode primeiro)**: `git -C ~/Desenvolvimento/agentes/habblaud diff --stat d4ebea94..HEAD -- android/app/src/androidTest/java/br/com/xlinx/habblaud/FixtureUiInstrumentedTest.kt android/app/src/androidTest/java/br/com/xlinx/habblaud/FixtureWait.kt android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/data/LocalStateStore.android.kt`
> Se mudou, compare com "Estado atual"; divergência = STOP.

## Status

- **Priority**: P2
- **Effort**: M
- **Risk**: MED (investigação em emulador; a correção pode cair no produto, e aí é STOP)
- **Depends on**: plans/arquivo/196-instrumentados-com-prazo-e-continue.md só para o Passo 5 (rodada completa que termina
  sozinha se travar). **Os passos 2-6 rodam no emulador e exigem autorização expressa do dono.**
- **Category**: tests / bug
- **Planned at**: commit `d4ebea94`, 2026-12-17
- **Origem**: execução do plano 194 em 2026-12-17 (1 travamento em 3 rodadas da suíte na HEAD)

## Why this matters

Em 2026-12-17 a suíte instrumentada travou numa de três rodadas, no emulador `habblaud034` (API 36,
`google_apis/x86_64`), e só parou mais de 30 min depois, com SIGINT. O travamento foi atribuído a
`systemBackReturnsToSessionsThenExits`, mas o logcat guardado mostra que esse teste nem chegou a abrir a Activity:
ele parou **no `@Before prepare()`**, logo depois de `uncertainSendAsksBeforeResending`. Um teste que trava ao acaso
tira o valor da suíte como sinal: depois de uma rodada travada, ninguém sabe se o código está bom. Se a causa for um
lock do app preso por uma corrotina vazada, o mesmo travamento pode acontecer com o usuário. Com este plano, a causa
fica provada por uma pilha de threads capturada durante a trava. Depois disso, ou o teste é corrigido, ou o defeito
do produto sobe para o dono com a evidência.

## Current state

### Evidência já disponível (lida no logcat da rodada travada)

O roteiro de CI gravou o logcat ao ser interrompido em
`android/build/instrumented-diagnostics/logcat.txt` (25,5 MB, 148209 linhas, mtime 2026-12-17 18:22). Esse arquivo
fica no diretório de build: a próxima rodada com falha o sobrescreve, e o Passo 1 o guarda. Trechos:

Rodada que passou (processo 5923). A Activity sobe cerca de 100 ms depois do `started`:

```
17:48:00.883  5923  5936 I TestRunner: started: systemBackReturnsToSessionsThenExits(br.com.xlinx.habblaud.FixtureUiInstrumentedTest)
17:48:00.887  5923  5936 D IdlingRegistry: Registering idling resources: [androidx.compose.ui.test.EspressoLink@edc8ff2]
17:48:00.992  5923  5936 W Settings: Setting always_finish_activities has moved from ...   <- ActivityScenario.launch começando
17:48:00.996   686   713 I ActivityTaskManager: START u0 {act=android.intent.action.MAIN ... cmp=br.com.xlinx.habblaud/.MainActivity}
```

Rodada travada (processo 8009). Depois do registro da regra do Compose, o processo 8009 não escreve mais nenhuma
linha até 18:22, e não aparece `ActivityTaskManager: START` nem `ANR`:

```
17:53:52.898  8009  8023 I TestRunner: finished: uncertainSendAsksBeforeResending(br.com.xlinx.habblaud.FixtureUiInstrumentedTest)
17:53:52.922  8009  8023 I TestRunner: ignored: answersOmpQuestionWithOriginalPositions(br.com.xlinx.habblaud.FixtureUiInstrumentedTest)
17:53:52.925  8009  8023 I TestRunner: started: systemBackReturnsToSessionsThenExits(br.com.xlinx.habblaud.FixtureUiInstrumentedTest)
17:53:52.944  8009  8023 D IdlingRegistry: Registering idling resources: [androidx.compose.ui.test.EspressoLink@cb1cbc5]
(nada mais do pid 8009; o roteiro foi interrompido depois de 18:22)
```

Conclusão: a thread de instrumentação (tid 8023) ficou presa entre a regra do Compose e o
`ActivityScenario.launch`. Esse trecho é o `@Before prepare()`. O JUnit loga `finished` do teste anterior depois do
`@After` dele, então a limpeza de `uncertainSendAsksBeforeResending` terminou. Nas três rodadas a ordem dos testes foi
a mesma (`uncertainSendAsksBeforeResending` → `answersOmpQuestionWithOriginalPositions` ignorado →
`systemBackReturnsToSessionsThenExits`).

### Código envolvido

- `android/app/src/androidTest/java/br/com/xlinx/habblaud/FixtureUiInstrumentedTest.kt` — classe de testes de UI com
  fixture; `@Before prepare()` nas linhas 157-178:

```kotlin
    @Before fun prepare() {
        check(InstrumentationRegistry.getArguments().getString("fixture") == "true") { ... }
        if (Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        prepared = true
        br.com.xlinx.habblaud.data.initializeStorage(context)
        runBlocking {
            val store = LocalStateStore(context)
            store.clear()
            store.setNotificationsEnabled(false)
            store.addServer(origin)
            store.setLastSession(key)
            try {
                HabblaudApi(origin).use { it.login("android-test", "android-test") }
            } catch (e: Exception) { throw AssertionError("Fixture indisponível ou login falhou; ...", e) }
        }
    }
```

  `@After cleanup()` (linhas 180-191) fecha o `scenario` e limpa o estado com `compose.withFixture {
  LocalStateStore(context).clear() }`. O teste anterior, `uncertainSendAsksBeforeResending` (linhas 820-849), usa o
  comando de fixture `drop-next-response` (o servidor processa o POST e descarta a resposta), espera o estado
  "envio incerto" e manda mais uma mensagem.
  Os números de linha são de `d4ebea94`, que já tem as 9 quarentenas `@Ignore("Quarentena HB-06 ...")` do plano 194.
- `android/app/src/androidTest/java/br/com/xlinx/habblaud/FixtureWait.kt:17-27` — `withFixture` roda o trabalho
  numa thread `fixture-worker` com `runBlocking`, espera até 15 s e cancela com interrupção.
- `android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/data/LocalStateStore.android.kt` — estado local em
  DataStore. Há um `Mutex` de corrotina por processo (`ConversationCoordinator.lock`, linha 34). `clear()` (linhas
  394-402) e `addServer()` (linhas 231-243) o tomam dentro de `withContext(NonCancellable)`, e escritas de conversa
  feitas pelo app também o tomam (linhas 169-188). Um `Mutex` não é reentrante e não tem prazo.
- `HabblaudApi.login` usa OkHttp com `readTimeout(45, SECONDS)` e connect timeout padrão de 10 s
  (`android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/data/HttpTransport.android.kt:8-18`). Sozinho, o
  login não trava para sempre.

### Hipóteses (nenhuma provada; quem decide é a pilha do Passo 3)

1. **Lock do app preso**: uma corrotina do app que sobreviveu ao fechamento da Activity do teste anterior (envio
   incerto, retomada, gravação de conversa) segura `coordinator.lock` ou uma escrita do DataStore. Aí o
   `store.clear()`/`addServer()` do `prepare()` espera para sempre. Pilha esperada: `prepare` →
   `LocalStateStore...clear`/`addServer` → `Mutex`/`runBlocking` parado em `LockSupport.park`.
2. **`grantRuntimePermission` preso** no `UiAutomation` (chamada ao sistema). Pilha: `prepare` →
   `UiAutomation.grantRuntimePermission`.
3. **Outra coisa** (DataStore, `initializeStorage`, rede). Pilha em outro ponto.

### Ambiente

- Emulador `habblaud034`, imagem `system-images/android-36/google_apis/x86_64/` (`~/.android/avd/habblaud034.avd/config.ini`).
  Imagem `google_apis` aceita `adb root`, que permite capturar pilhas Java do app.
- O homex tem também um tablet físico (`SM_T113NU`, serial `10.10.10.181:5555`) no `adb`. **Nunca** use esse serial;
  todo comando `adb` deste plano vai com `ANDROID_SERIAL` do emulador. `scripts/device-guard.sh` recusa serial que não
  começa com `emulator-`, a menos que se defina `ZAPLAUD_APARELHO_FISICO`; não defina.
- Fixture: `npx tsx scripts/android-smoke.ts --port 14748 --allow terminal,permissions,messages` imprime uma linha JSON
  `{"ready":true,"url":"http://127.0.0.1:14748","localUrl":"http://127.0.0.1:<porta>",...}` e roda enquanto o stdin
  estiver aberto. As credenciais na linha (`android-test`) são fictícias, da fixture.
- Pacotes: app `br.com.xlinx.habblaud`; APK de teste `br.com.xlinx.habblaud.test`, runner
  `androidx.test.runner.AndroidJUnitRunner`. Os testes do app rodam no processo `br.com.xlinx.habblaud`.

## Commands you will need

| Purpose | Command (na raiz do repo) | Expected on success |
|---|---|---|
| Compilar o teste | `cd android && ./gradlew :app:compileDebugAndroidTestKotlin` | `BUILD SUCCESSFUL` |
| Instalar app + teste (emulador, autorizado) | `cd android && ./gradlew :app:installDebug :app:installDebugAndroidTest` | `BUILD SUCCESSFUL`, `Installed on 1 device` |
| Rodar o par suspeito (autorizado) | ver Passo 2 | termina com `OK (2 tests)` |
| Suíte completa (autorizado) | `ANDROID_SERIAL=<emulador> ZAPLAUD_TESTE_AUTORIZADO=1 python3 scripts/android-instrumented-ci.py` | `Android test results: N tests, 0 failures, 0 errors` |

## Scope

**In scope**:
- `android/app/src/androidTest/java/br/com/xlinx/habblaud/FixtureUiInstrumentedTest.kt`. Só se a pilha provar que a
  causa está no teste (hipótese 2, ou o teste segurando algo que ele mesmo criou).
- `dados/hb-trava/` (ignorado pelo git): logcat, saídas e pilhas da investigação.
- `plans/README.md` (só a linha do 197).

**Out of scope**:
- Qualquer arquivo de produto (`android/shared/src/**`, `android/app/src/main/**`). Se a causa for a hipótese 1 ou
  outra no produto: STOP com a pilha. A correção vira outro plano, decidido pelo dono.
- `scripts/android-instrumented-ci.py`. O prazo e o `--continue` são do plano 196.
- Pôr o teste em quarentena com `@Ignore`. A trava acontece no `@Before`, comum a todos os testes da classe, então
  ignorar `systemBackReturnsToSessionsThenExits` só muda qual teste trava.
- Prazo artificial no `prepare()` (envolver em `withTimeout`). Esconde a causa; só com decisão do dono.
- O tablet `10.10.10.181:5555` e qualquer aparelho físico.

## Git workflow

- Único checkout `~/Desenvolvimento/agentes/habblaud`, único branch `main`. Proibido: branch, worktree, `git stash`,
  `isolated`, `push --force`, `reset --hard`.
- `git status --short` antes de começar; arquivos sujos que não são seus ficam intactos.
- Commit (só se houver correção no teste) pelo namespace `commit` do eval, só as suas linhas:
  `d = await commit.draft(repo="/home/anderson/Desenvolvimento/agentes/habblaud"); await d.only("android/app/src/androidTest/java/br/com/xlinx/habblaud/FixtureUiInstrumentedTest.kt", "plans/README.md"); print(d); await d.commit("test(android): <causa> no prepare do FixtureUiInstrumentedTest", ["- pilha capturada na trava: <uma linha>; 50 rodadas do par sem travar"])`.
  Sem correção, commite só `plans/README.md` com `docs(plans): resultado da investigação do 197`.
- Sem push, tag ou deploy.
- Nunca imprima segredos. Este plano não usa nenhum; não leia `~/.habblaud` nem tokens.

## Steps

### Step 1: Guardar a evidência (sem aparelho; não precisa de autorização)

```bash
mkdir -p dados/hb-trava
cp -n android/build/instrumented-diagnostics/logcat.txt dados/hb-trava/logcat-2026-12-17-trava.txt 2>/dev/null || true
```

**Verify**: se o arquivo de origem existia, `grep -c "started: systemBackReturnsToSessionsThenExits" dados/hb-trava/logcat-2026-12-17-trava.txt`
→ `3` e a última ocorrência sem `finished` correspondente
(`grep -n "systemBackReturnsToSessionsThenExits" dados/hb-trava/logcat-2026-12-17-trava.txt | tail -2`
termina numa linha `started:`). Se o arquivo de origem já tinha sumido (sobrescrito), anote isso e siga: os trechos
acima bastam.

### Step 2 (STOP sem autorização): laço de reprodução com o par suspeito

**Só com autorização expressa do dono nesta sessão** para usar o emulador. Sem ela, pare aqui e anote "Passos 2-6
aguardam autorização" na linha do 197.

1. Suba o emulador (se não estiver de pé) e descubra o serial dele:
   `$ANDROID_HOME/emulator/emulator -avd habblaud034 -no-window -no-audio -no-snapshot-save &`, depois `adb devices`.
   Use o `emulator-NNNN` correspondente (`adb -s emulator-NNNN emu avd name` → `habblaud034`).
   `export ANDROID_SERIAL=emulator-NNNN`.
2. Root antes de tudo (reinicia o `adbd`, então vem antes do `reverse`): `adb root && adb wait-for-device`.
3. Instale: `(cd android && ./gradlew :app:installDebug :app:installDebugAndroidTest)`.
4. Fixture com o stdin preso num FIFO:

```bash
mkfifo dados/hb-trava/fixture.in
exec 7<>dados/hb-trava/fixture.in
npx tsx scripts/android-smoke.ts --port 14748 --allow terminal,permissions,messages \
  <dados/hb-trava/fixture.in >dados/hb-trava/fixture.out 2>&1 &
for _ in $(seq 60); do grep -q '"ready":true' dados/hb-trava/fixture.out && break; sleep 1; done
PORT=$(grep -m1 '"ready":true' dados/hb-trava/fixture.out | jq -r .localUrl | sed 's/.*://')
adb reverse tcp:14748 tcp:14748 && adb reverse tcp:$PORT tcp:$PORT
```

5. Laço (até 50 rodadas; para na primeira trava):

```bash
T=br.com.xlinx.habblaud.FixtureUiInstrumentedTest
for i in $(seq 1 50); do
  timeout 120 adb shell am instrument -w -r -e fixture true -e fixtureLocalPort "$PORT" \
    -e class "$T#uncertainSendAsksBeforeResending,$T#systemBackReturnsToSessionsThenExits" \
    br.com.xlinx.habblaud.test/androidx.test.runner.AndroidJUnitRunner >"dados/hb-trava/run-$i.txt" 2>&1
  status=$?
  if [ $status -eq 124 ]; then echo "TRAVOU na rodada $i"; break; fi
  grep -q 'OK (2 tests)' "dados/hb-trava/run-$i.txt" || echo "rodada $i falhou sem travar (status $status)"
done
```

`timeout` mata só o cliente `adb` local. No emulador a instrumentação continua presa, e é isso que permite capturar
a pilha no Passo 3.

**Verify**: cada rodada sem trava termina em menos de 60 s com `OK (2 tests)`. Uma rodada que sai 124 = trava
reproduzida → Passo 3 **imediatamente** (não force-stop antes).

### Step 3 (autorizado): capturar a pilha durante a trava

```bash
pid=$(adb shell pidof br.com.xlinx.habblaud | tr -d '\r')
adb shell debuggerd -j "$pid" >dados/hb-trava/pilhas.txt 2>&1
adb logcat -d -v threadtime >dados/hb-trava/logcat-trava.txt
```

Se `pilhas.txt` vier vazio ou com erro de permissão, alternativa (precisa do `adb root` do Passo 2):
`adb shell kill -3 "$pid"; sleep 3; f=$(adb shell ls -t /data/anr | head -1 | tr -d '\r'); adb pull "/data/anr/$f" dados/hb-trava/pilhas.txt`.

Depois, limpe o aparelho:
`for p in br.com.xlinx.habblaud br.com.xlinx.habblaud.test; do adb shell am force-stop $p; done`.

**Verify**: `grep -n "FixtureUiInstrumentedTest.prepare" dados/hb-trava/pilhas.txt` → pelo menos uma linha. Essa é
a thread de instrumentação. Copie a pilha dela, das linhas do topo até `prepare`, para o relatório.

### Step 4 (autorizado): classificar e decidir

Pela pilha da thread que contém `FixtureUiInstrumentedTest.prepare`:

| O topo da pilha (abaixo de `prepare`) passa por | Causa | O que fazer |
|---|---|---|
| `LocalStateStore` (`clear`, `addServer`, `setLastSession`) e para em `Mutex`/`LockSupport.park`/`runBlocking`, ou em `DataStore` | Hipótese 1: lock do produto preso | **STOP**. Procure na mesma `pilhas.txt` a thread que segura o lock (outra pilha dentro de `LocalStateStore` ou `ConversationRepository`). Relate as duas pilhas. Não edite produto. |
| `UiAutomation.grantRuntimePermission` | Hipótese 2 | Corrija no teste: só peça a permissão se ainda não foi dada. Use `if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)` no lugar do `if` da linha 161. Siga ao Passo 5. |
| `HabblaudApi.login` / OkHttp | Rede | **STOP** e relate. O login tem prazo de ~55 s, então trava infinita aqui contradiz o código. |
| Outro ponto | Desconhecida | **STOP** e relate a pilha. |

Se as 50 rodadas do Passo 2 passarem sem travar, repita o laço com a classe inteira (`-e class "$T"`, `timeout 600`,
10 rodadas). Alguns testes da classe falham sem os argumentos `filesOrigin`/`filesName`, e tudo bem: aqui só
interessa trava (status 124). Se ainda não reproduzir, rode a suíte completa até 3 vezes com o roteiro de CI. Com o
plano 196 aplicado, uma trava ali termina sozinha em 40 min, mas sem pilha. Nesse caso guarde o logcat em
`dados/hb-trava/` e registre "não reproduzido em N rodadas" na linha do 197. Não mude código sem pilha.

**Verify**: a classificação está escrita no relatório com a pilha que a sustenta.

### Step 5 (autorizado, só com correção no teste): provar a correção

1. `cd android && ./gradlew :app:compileDebugAndroidTestKotlin` → `BUILD SUCCESSFUL`.
2. Reinstale o APK de teste (`./gradlew :app:installDebugAndroidTest`) e repita o laço do Passo 2 com 50 rodadas.
3. Suíte completa uma vez: `ZAPLAUD_TESTE_AUTORIZADO=1 python3 scripts/android-instrumented-ci.py` (com o mesmo
   `ANDROID_SERIAL`; feche antes a fixture do Passo 2, porque a porta 14748 é a mesma).

**Verify**: 50/50 `OK (2 tests)`, nenhum status 124; suíte completa com `0 failures, 0 errors`.

### Step 6 (autorizado): limpar

```bash
exec 7>&-                 # fecha o stdin da fixture; ela sai sozinha
adb reverse --remove-all
adb unroot || true
adb emu kill
rm -f dados/hb-trava/fixture.in
```

**Verify**: `adb devices` não lista mais `emulator-NNNN`; `pgrep -f android-smoke.ts` não devolve nada;
`git status --short` sem arquivos seus fora do escopo.

## Test plan

- Não há teste novo. Este plano corrige um teste existente (ou só investiga). A prova é o laço de reprodução: 50
  rodadas do par sem trava depois da correção, contra a trava observada antes (1 em 3 rodadas da suíte; a taxa do par
  isolado sai do Passo 2).
- Se a correção for a do `grantRuntimePermission`, nenhum outro teste muda de comportamento: a permissão continua
  concedida em todos.

## Done criteria

- [ ] `dados/hb-trava/` tem o logcat da trava original (ou a nota de que ele já tinha sumido)
- [ ] Com autorização: pilha capturada **ou** "não reproduzido em N rodadas" registrado, com N
- [ ] Se houve correção: `:app:compileDebugAndroidTestKotlin` verde, 50/50 do par e suíte completa verde
- [ ] Nenhum arquivo de produto (`android/shared/src/**`, `android/app/src/main/**`) alterado
- [ ] Emulador fechado, fixture parada, `adb reverse` limpo
- [ ] Linha do 197 em `plans/README.md` atualizada (causa, ou STOP com a pilha, ou "não reproduzido em N")

## STOP conditions

- Sem autorização expressa do dono para o emulador nesta sessão (passos 2-6).
- `adb devices` mostra só aparelho físico, ou você não consegue confirmar qual `emulator-NNNN` é o `habblaud034`.
- `adb root` recusado (imagem trocada). Relate; não troque de imagem nem crie outro AVD.
- A pilha aponta para código de produto (tabela do Passo 4) ou para algo que não está na tabela.
- O `prepare()` ou o teste anterior não batem com os trechos acima (drift).
- A correção no teste exigiria mexer em `FixtureWait.kt` ou em outro teste além da linha do `grantRuntimePermission`.
  Relate a proposta primeiro.

## Maintenance notes

- Se a causa for a hipótese 1, o defeito é do app e não do teste: uma corrotina que sobrevive à Activity segura o
  `Mutex` de `LocalStateStore`, e um usuário que sai e volta pode ver o app parado. Isso pede plano próprio, com a pilha
  como evidência.
- O laço do Passo 2 (fixture + `am instrument` com `-e class`) é o jeito mais barato de repetir um teste instrumentado.
  Vale reaproveitar para outros intermitentes.
- O roteiro de CI ganha prazo no plano 196. Mesmo com esta trava resolvida, mantenha o prazo.
