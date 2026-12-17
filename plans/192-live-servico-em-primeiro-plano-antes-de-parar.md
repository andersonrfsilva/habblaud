# Plan 192: O `LiveCallService` sempre entra em primeiro plano antes de qualquer saída, e o Zaplaud não fecha sozinho

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 192 em `plans/README.md`.
>
> **Drift check (rode primeiro)**: `git -C ~/Desenvolvimento/agentes/habblaud diff --stat b9f1cbed..HEAD -- android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/LiveCallService.kt android/app/src/main/AndroidManifest.xml android/app/src/androidTest/java/br/com/xlinx/habblaud/`
> Se `LiveCallService.kt` mudou, compare com "Estado atual"; divergência em `onStartCommand`/`serve` = STOP.

## Status

- **Priority**: P1
- **Effort**: S
- **Risk**: LOW
- **Depends on**: none para o código; o Passo 5 (rodar no emulador) depende da autorização do dono e usa a trava do
  plano 193 se ele já estiver feito
- **Category**: bug (Android)
- **Planned at**: commit `b9f1cbed`, 2026-12-17
- **Origem**: auditoria Codex 2026-12-10 a 16, achado HB-07 (MED)

## Why this matters

O Live (ligação por voz) roda num serviço iniciado com `startForegroundService`. O Android exige que esse serviço
chame `startForeground` antes de parar; se parar antes, o sistema derruba o app
("Context.startForegroundService() did not then call Service.startForeground()" /
`ForegroundServiceDidNotStartInTimeException`). Hoje há três caminhos que param sem `startForeground`: intent
`start` obsoleto (outra chamada já em curso), notificações bloqueadas entre a checagem da tela e o serviço, e microfone
revogado no mesmo intervalo. O dono relatou "zaplaud tá fechando sozinho" (causa não confirmada). Depois deste plano,
todo intent `start` entra em primeiro plano primeiro e só então decide se segue ou para.

## Current state

- `android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/LiveCallService.kt` — o serviço. Trechos (HEAD
  `b9f1cbed`):

```kotlin
// :46-67  start(): checa notificações, chama onReady(), guarda pending e chama startForegroundService("start")
// :80-101
override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val call = LiveCall.current
    val id = intent?.getStringExtra("call")
    val request = pending?.takeIf { it.first == id && intent?.action == "start" }
    if (request != null && call?.id != id) pending = null
    if (call != null && call.id == id) {
        when {
            owner === call -> when (intent?.action) { "pause" -> ...; "resume" -> ...; "skip" -> ...; "stop" -> call.stop() }
            request != null && owner == null -> {
                owner = call
                scope.launch(Dispatchers.Main.immediate) { serve(call) }
            }
        }
    }
    if (owner == null) stopSelf(startId)          // ← para sem startForeground num "start" obsoleto
    return START_NOT_STICKY
}

// :103-121 (início de serve)
        try {
            if (!notificationsAllowed()) {
                pending?.second?.invoke(BLOCKED)
                return                              // ← finally faz stopForeground/stopSelf sem startForeground
            }
            check(checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED)   // ← idem, via catch(Exception)
            startForeground(NOTE, notification(call, "Live · Iniciando…"))
            ...
        } finally {
            ...
            owner = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
```

- `serve` roda em `scope.launch(Dispatchers.Main.immediate)`: dentro de `onStartCommand` (thread principal) ele começa
  de forma síncrona até a primeira suspensão, então um `startForeground` no início de `serve` acontece antes de
  `onStartCommand` retornar.
- Intents `pause`/`resume`/`skip`/`stop` chegam por `PendingIntent.getService` (início comum, não em primeiro plano):
  não exigem `startForeground` e não mudam.
- `android/app/src/main/AndroidManifest.xml:30` — `<service ... LiveCallService android:foregroundServiceType="microphone|mediaPlayback" />`;
  permissões `FOREGROUND_SERVICE_MICROPHONE` e `FOREGROUND_SERVICE_MEDIA_PLAYBACK` declaradas (linhas 9-10).
- Android 14+ (API 34): `startForeground` com tipo `microphone` exige `RECORD_AUDIO` concedida, senão lança
  `SecurityException`. O `startForeground(id, notification)` de 2 argumentos usa todos os tipos do manifesto. Por
  isso o "primeiro plano antes" precisa pedir só `mediaPlayback` quando o microfone não está concedido.
- `minSdk = 26`, `targetSdk = 36` (`android/app/build.gradle.kts:13-14`). `ServiceInfo.FOREGROUND_SERVICE_TYPE_*` e
  `startForeground(id, n, type)` existem a partir da API 29.
- Não há Robolectric. Testes de serviço rodam em aparelho; molde:
  `android/app/src/androidTest/java/br/com/xlinx/habblaud/NotificationServiceRestartInstrumentedTest.kt`
  (`ActivityScenario.launch(MainActivity::class.java)` antes de iniciar serviço em primeiro plano).
- Regra do `AGENTS.md`: "Testes em emulador, simulador, Xvfb ou nos aparelhos do dono só com autorização expressa
  dele. Pedido de mudança: implementar e compilar." Comentários do arquivo em inglês curto; textos visíveis já
  existentes (`BLOCKED`, `FAILED`) não mudam.

## Commands you will need

Rode em `android/` com JDK 17 (o mesmo do `scripts/verify.sh`).

| Purpose | Command | Expected on success |
|---|---|---|
| Testes de host e unidade (gate do verify) | `./gradlew --max-workers=2 :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest` | `BUILD SUCCESSFUL` |
| Lint | `./gradlew --max-workers=2 :app:lintDebug` | `BUILD SUCCESSFUL`, 0 erros |
| Compilar o teste instrumentado (sem aparelho) | `./gradlew --max-workers=2 :app:assembleDebugAndroidTest` | `BUILD SUCCESSFUL` |
| Rodar no emulador (só com autorização) | ver Passo 5 | 1 teste, 0 falhas |

## Scope

**In scope**:
- `android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/LiveCallService.kt`
- `android/app/src/androidTest/java/br/com/xlinx/habblaud/LiveCallServiceInstrumentedTest.kt` (criar)
- `CHANGELOG.md` (uma linha em "Corrigido")
- `plans/README.md` (só a linha do 192)

**Out of scope**:
- `LiveAudio.android.kt` e a tela do Live — a checagem de microfone da tela continua; o serviço só deixa de confiar
  nela para a ordem do `startForeground`.
- Ditado de notas sem serviço em primeiro plano (achado HB-08, LOW) — outro problema, outro plano.
- `versionCode`/`versionName` e instalação no celular — release do app é ação separada (ver Passo 6).
- `zaplaud-rs/` (bloqueado pelo dono) e iOS.
- Arquivos não commitados de outros agentes em `git status`.

## Git workflow

- Único checkout `~/Desenvolvimento/agentes/habblaud`, único branch `main`. Proibido: branch, worktree, `git stash`,
  `isolated`, `push --force`, `reset --hard`.
- `git status --short` antes de começar; arquivos sujos que não são seus ficam intactos.
- Commit pelo namespace `commit` do eval, só os seus arquivos:
  `d = await commit.draft(); await d.only("android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/LiveCallService.kt", "android/app/src/androidTest/java/br/com/xlinx/habblaud/LiveCallServiceInstrumentedTest.kt", "CHANGELOG.md", "plans/README.md"); await d.commit("fix(live): serviço entra em primeiro plano antes de parar", ["- startForeground antes de checagens e de stopSelf em intent start (HB-07)"])`.

## Steps

### Step 1: Função única para entrar em primeiro plano

Em `LiveCallService`, acrescente (imports: `android.content.pm.ServiceInfo`):

```kotlin
// Android requires startForeground before any stop after startForegroundService; microphone type needs RECORD_AUDIO on 34+.
private fun enterForeground(notification: Notification): Boolean = try {
    if (Build.VERSION.SDK_INT >= 29) {
        val mic = if (checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        startForeground(NOTE, notification, mic or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    } else {
        startForeground(NOTE, notification)
    }
    true
} catch (_: RuntimeException) {
    false
}
```

E uma notificação mínima que não depende de `LiveCall` (para o intent `start` obsoleto):

```kotlin
private fun startingNotification(): Notification = Notification.Builder(this, CHANNEL)
    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
    .setContentTitle(applicationInfo.loadLabel(packageManager))
    .setContentText("Live · Iniciando…")
    .setVisibility(Notification.VISIBILITY_PRIVATE)
    .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
    .build()
```

**Verify**: `./gradlew --max-workers=2 :shared:testAndroidHostTest` em `android/` → `BUILD SUCCESSFUL` (compila).

### Step 2: `onStartCommand` — todo `start` entra em primeiro plano antes de parar

Regra: se `intent?.action == "start"` e o serviço não vai servir esta chamada (o ramo `owner = call` não foi tomado),
chame `enterForeground(startingNotification())` **antes** do `stopSelf(startId)`, e depois
`stopForeground(STOP_FOREGROUND_REMOVE)`. Se o serviço já tem `owner` (uma chamada rodando), não mexa no primeiro
plano dela: com `owner != null` o serviço já está em primeiro plano e o intent `start` obsoleto não precisa de nada
[INFERÊNCIA: o Android não cobra um segundo `startForeground` de serviço já em primeiro plano; não verificado no
código do sistema — se o teste do Passo 5 ou um relato mostrar o contrário, é STOP]. Forma esperada do fim de
`onStartCommand`:

```kotlin
        if (owner == null) {
            if (intent?.action == "start") {
                enterForeground(startingNotification())
                stopForeground(STOP_FOREGROUND_REMOVE)
            }
            stopSelf(startId)
        }
        return START_NOT_STICKY
```

**Verify**: compila (comando do Passo 1).

### Step 3: `serve` — primeiro plano antes das checagens

Reordene o início do `try` de `serve`:

```kotlin
        try {
            if (!enterForeground(notification(call, "Live · Iniciando…"))) {
                pending?.takeIf { it.first == call.id }?.second?.invoke(FAILED)
                return
            }
            if (!notificationsAllowed()) {
                pending?.second?.invoke(BLOCKED)
                return
            }
            check(checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED)
            focused = ...   // resto igual
```

Remova a linha antiga `startForeground(NOTE, notification(call, "Live · Iniciando…"))`. O `finally` continua igual
(`stopForeground` + `stopSelf`), agora sempre depois de um `startForeground` tentado.

**Verify**:
`grep -n "startForeground(NOTE" android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/LiveCallService.kt` → só
as duas chamadas dentro de `enterForeground`. Em `serve`, a linha `enterForeground(notification(call` vem antes de
`notificationsAllowed()` e de `check(checkSelfPermission(RECORD_AUDIO)`.

### Step 4: Teste instrumentado (escrever e compilar; não rodar ainda)

Crie `android/app/src/androidTest/java/br/com/xlinx/habblaud/LiveCallServiceInstrumentedTest.kt`, no molde de
`NotificationServiceRestartInstrumentedTest.kt`:

- `staleStartDoesNotCrashTheApp`: com `ActivityScenario.launch(MainActivity::class.java).use { ... }`, chame
  `context.startForegroundService(Intent(context, LiveCallService::class.java).setAction("start").putExtra("call", "obsoleto"))`
  (nenhuma `LiveCall` corrente, nenhum `pending`), espere 3 s (`Thread.sleep(3_000)`) e confirme que a activity ainda
  está viva (`scenario.state` é `RESUMED`/`STARTED`). Antes da correção, o processo de teste morre com a exceção de
  primeiro plano e a execução falha.

Não teste revogação de permissão: revogar em tempo de teste encerra o processo instrumentado (o comentário do teste
molde avisa isso).

**Verify**: `./gradlew --max-workers=2 :app:assembleDebugAndroidTest` em `android/` → `BUILD SUCCESSFUL`.

### Step 5: Rodar no emulador — STOP: peça autorização ao dono antes de rodar

Sem autorização expressa do dono nesta sessão, pare aqui com o código compilado e relate "teste instrumentado escrito,
não executado". Com autorização, use só um emulador (nunca o celular do dono), com o serial explícito:

```bash
cd ~/Desenvolvimento/agentes/habblaud/android
adb devices                                    # confirme o serial emulator-NNNN; se só houver aparelho físico, STOP
export ANDROID_SERIAL=emulator-NNNN            # Gradle e adb ficam presos a este aparelho
# se o plano 193 já estiver feito, também: export ZAPLAUD_TESTE_AUTORIZADO=1
./gradlew --max-workers=2 :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=br.com.xlinx.habblaud.LiveCallServiceInstrumentedTest
```

Prova de que o teste pega o bug: rode uma vez com o `LiveCallService.kt` de `b9f1cbed`
(`git show b9f1cbed:android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/LiveCallService.kt` num arquivo
temporário trocado só para esta execução e restaurado em seguida; não commite) e confirme a falha.

**Verify**: com a correção, `1 tests completed, 0 failed` (ou o equivalente no XML em
`app/build/outputs/androidTest-results/connected/`); com o arquivo antigo, falha.

### Step 6: CHANGELOG e commit; release do app fica separada

`CHANGELOG.md` → "## [Não lançado]" → "### Corrigido": "Zaplaud Android: iniciar o Live com notificações ou
microfone bloqueados no meio do caminho não fecha mais o app." Commit como em "Git workflow".

Subir `versionCode`/`versionName`, gerar APK de release e instalar no M35/M54 é release do app: só se o dono pedir, e
cada instalação em aparelho dele é "STOP: peça autorização ao dono antes de rodar". Gere sempre de uma tag anotada
(`~/Desenvolvimento/_geral/release.sh tag ~/Desenvolvimento/agentes/habblaud`), nunca da árvore de trabalho.

**Verify**: `git show --stat HEAD` → só arquivos do escopo.

## Test plan

- Novo: `LiveCallServiceInstrumentedTest.staleStartDoesNotCrashTheApp` (Passo 4), modelado em
  `NotificationServiceRestartInstrumentedTest.kt`. Compila sem aparelho; roda só com autorização (Passo 5).
- Gate sem aparelho: `:shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest :app:lintDebug
  :app:assembleDebugAndroidTest` → `BUILD SUCCESSFUL`.

## Done criteria

- [ ] `./gradlew --max-workers=2 :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest` → `BUILD SUCCESSFUL`
- [ ] Em `serve`, `enterForeground(` aparece antes de `notificationsAllowed()` e de `check(checkSelfPermission(RECORD_AUDIO)`
- [ ] Em `onStartCommand`, `stopSelf(startId)` de intent `start` é precedido por `enterForeground(startingNotification())`
- [ ] `LiveCallServiceInstrumentedTest.kt` existe; resultado no emulador relatado (ou "não executado, sem autorização")
- [ ] Nenhum arquivo fora do escopo modificado por você
- [ ] Linha do 192 em `plans/README.md` atualizada

## STOP conditions

- `onStartCommand`/`serve` não batem com os excertos.
- O `lintDebug` acusa erro novo nas linhas alteradas (ex.: `ForegroundServiceType`/`MissingPermission`) que exigiria
  mudar o manifesto.
- O único aparelho disponível para o Passo 5 é físico, ou o dono não autorizou.
- O teste novo falha também com a correção (o `startForeground` vindo da instrumentação pode estar restrito no
  emulador): relate a exceção exata; não "conserte" mudando o tipo de serviço no manifesto.

## Maintenance notes

- Toda saída nova de `serve` ou de `onStartCommand` para intent `start` precisa vir depois de `enterForeground`.
- Se o Live ganhar outro tipo de serviço (ex.: `phoneCall`), ajuste a máscara em `enterForeground` e o manifesto
  juntos.
- Se `startForeground` lançar (`ForegroundServiceStartNotAllowedException`, app em segundo plano), o sistema ainda
  pode reclamar do primeiro plano não iniciado; o caminho normal (tocar no botão com a tela aberta) não cai nisso.
- A causa do "fecha sozinho" relatado não foi confirmada; se continuar depois desta correção, colete o
  `adb logcat -b crash` do aparelho (com autorização) antes de outro plano.
