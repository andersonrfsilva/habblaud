# Plan 209: Diagnóstico sanitizado de rede (ring buffer no app) e crash report completo nas três plataformas

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 209 em `plans/README.md`.
>
> **Drift check (rode primeiro)**:
> `git -C ~/Desenvolvimento/agentes/habblaud diff --stat e5dc8fad..HEAD -- android/shared/src/iosMain/kotlin/br/com/xlinx/habblaud/IosErrors.kt android/desktop/src/main/kotlin/br/com/xlinx/habblaud/desktop/DesktopErrors.kt android/app/src/main/java/br/com/xlinx/habblaud/MainActivity.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/SettingsScreen.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ConversationRepository.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ReadingController.kt`
> Se mudou (inclusive após Planos 205 e 206), compare com "Current state"; divergência = STOP.

## Status

- **Priority**: P2
- **Effort**: M
- **Risk**: LOW
- **Depends on**: `plans/205-zaplaud-transporte-http-sse-resiliente.md`
- **Category**: dx
- **Planned at**: commit `e5dc8fad`, 2026-12-24
- **Achados cobertos**: #18 (parte cliente — ring buffer sanitizado de eventos de rede + elevação do limite de 12 frames em `IosErrors`/`DesktopErrors` + `ultimo-erro.txt` no Android).

## Why this matters

Quando o Zaplaud fica preso offline ou cai em campo, hoje não há nenhum rastro local: `ConversationRepository.kt:65-79` descarta a classe da exceção em silêncio, e no macOS foi preciso aplicar um patch fora do repositório (`dados/diagnostico-mac-2026-12-18.patch`) para diagnosticar uma queda após sleep. Além disso, `IosErrors.kt` e `DesktopErrors.kt` cortam stack traces em `12` frames (em dois crashes reais do Compose isso não chegou nem ao código do app), e o Android não grava `ultimo-erro.txt`.

## Current state

- `android/shared/src/iosMain/kotlin/br/com/xlinx/habblaud/IosErrors.kt:28-38` — `cause.getStackTrace().take(12)` (comentário de privacidade em `:27`: nunca guardar URLs, cookies ou texto do usuário).
- `android/desktop/src/main/kotlin/br/com/xlinx/habblaud/desktop/DesktopErrors.kt:19-26` — `cause.stackTrace.take(12)`.
- `android/app/src/main/java/br/com/xlinx/habblaud/MainActivity.kt` — não instala `Thread.setDefaultUncaughtExceptionHandler` para gravar diagnóstico sanitizado.
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ConversationRepository.kt:65-79, 110-121` — captura exceções silenciosamente sem registrar tipo/status/backoff.

## Commands you will need

| Purpose | Command (na raiz do repo) | Expected on success |
|---|---|---|
| Testes Kotlin host | `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` | BUILD SUCCESSFUL |
| Testes unitários app | `android/gradlew -p android :app:testDebugUnitTest` | BUILD SUCCESSFUL |
| Traduções | `npm run i18n:check` | exit 0 |

## Scope

**In scope**:
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/NetworkDiagnostics.kt` (criar)
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ConversationRepository.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ReadingController.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/HabblaudApi.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/SettingsScreen.kt`
- `android/shared/src/commonMain/composeResources/values/strings.xml`
- `android/shared/src/iosMain/kotlin/br/com/xlinx/habblaud/IosErrors.kt`
- `android/desktop/src/main/kotlin/br/com/xlinx/habblaud/desktop/DesktopErrors.kt`
- `android/app/src/main/java/br/com/xlinx/habblaud/MainActivity.kt`
- `android/shared/src/commonTest/kotlin/br/com/xlinx/habblaud/data/NetworkDiagnosticsTest.kt` (criar)
- `plans/README.md` (só a linha do 209)

**Out of scope**:
- Envio automático de telemetria para servidor externo (tudo permanece local, sob ação explícita de copiar).
- `zaplaud-rs/` (bloqueado).

## Git workflow

- Único checkout `~/Desenvolvimento/agentes/habblaud`, único branch `main`. Proibido: branch, worktree, `git stash`, `push --force`, `reset --hard`.
- Conferir `git status --short` antes de começar.
- Commit sugerido: `feat(zaplaud): diagnostico local sanitizado de rede e stack trace de 40 frames`

## Steps

### Step 1: Criar `NetworkDiagnostics.kt` (ring buffer thread-safe e sanitizado)

Em `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/NetworkDiagnostics.kt`:
1. Defina `NetworkEvent(val timestampMs: Long, val stream: String, val event: String, val status: Int? = null, val errorType: String? = null, val backoffMs: Long? = null)`.
   - `stream`: apenas enum/rótulo fixo (`"reader"`, `"terminal"`, `"alerts"`, `"http"`).
   - `event`: rótulo fixo (`"connected"`, `"disconnected"`, `"reconnecting"`, `"failure"`, `"timeout"`, `"parse_error"`, `"wakeup"`).
   - **Proibido** gravar URL, host, cookie, token, cabeçalho ou mensagem de exceção (`e.message`). Use apenas `e::class.simpleName`.
2. Implemente `object NetworkDiagnostics` com buffer circular de `200` entradas (protegido por `Mutex` ou lock simples compatível com KMP — use `kotlinx.atomicfu` ou `@Volatile` + `ArrayDeque` sob lock de plataforma; se preferir zero dependência nova, use um `MutableStateFlow<List<NetworkEvent>>` com `update { (it + entry).takeLast(200) }`).
3. Exponha `fun record(...)`, `fun format(): String` (uma linha por evento em formato legível), e `fun clear()`.

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` → BUILD SUCCESSFUL.

### Step 2: Instrumentar `ConversationRepository`, `ReadingController` e `HabblaudApi`

1. `ConversationRepository`: registre `connected`, `reconnecting` (com `backoffMs`), `failure` (com `status` e `errorType`), `wakeup`, e `parse_error` (classificando `stream` a partir do `path` em `"reader"`, `"alerts"` ou `"terminal"` — sem gravar o `path` completo).
2. `ReadingController`: registre falhas em `refreshAccess()`, `reloadSessions()` e erro de parse em `parseReaderSnapshot` / `Data`.
3. `HabblaudApi`: registre apenas falhas de `IOException` / `RedirectException` / `parseJsonObject` com `stream = "http"`.

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` → BUILD SUCCESSFUL.

### Step 3: Botão "Copiar diagnóstico de rede" em `SettingsScreen.kt`

1. Adicione string `settings_copy_network_diagnostics` (e confirmação curta de copiado) em `android/shared/src/commonMain/composeResources/values/strings.xml`.
2. Em `SettingsScreen.kt`, adicione um item discreto usando `LocalClipboardManager.current` (ou o mesmo helper de cópia já usado na tela) que copia `NetworkDiagnostics.format()`.

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest && npm run i18n:check` → exit 0.

### Step 4: Elevar limite de frames para 40 e adicionar `ultimo-erro.txt` no Android

1. `IosErrors.kt:31`: altere `take(12)` para `take(40)`.
2. `DesktopErrors.kt:22`: altere `take(12)` para `take(40)`.
3. `MainActivity.kt`: instale um `Thread.setDefaultUncaughtExceptionHandler` (encadeando para o handler anterior no `finally`) que grava tipos de exceção e até 40 frames (sem `e.message`) em `File(filesDir, "ultimo-erro.txt")`. Na abertura seguinte, se o arquivo existir e não estiver vazio, mostre um `AlertDialog` simples com "Copiar" e "Fechar" (apagando o arquivo ao fechar).

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest` → BUILD SUCCESSFUL.

### Step 5: Testes unitários

Crie `android/shared/src/commonTest/kotlin/br/com/xlinx/habblaud/data/NetworkDiagnosticsTest.kt`:
- Valide o teto de 200 entradas (as mais antigas são descartadas).
- Valide que `format()` contém `stream`, `event`, `status`, `errorType` e `backoffMs`, e nunca inclui campos livres/URLs/mensagens.

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest` → BUILD SUCCESSFUL.

## Test plan

- Testes unitários de `NetworkDiagnosticsTest.kt`.
- Compilação do app Android (`:app:testDebugUnitTest`) garante sintaxe e integração do `MainActivity.kt`.

## Done criteria

- [ ] `NetworkDiagnostics` registra até 200 eventos sanitizados (zero URLs/cookies/mensagens)
- [ ] `SettingsScreen` permite copiar o diagnóstico de rede
- [ ] `IosErrors.kt` e `DesktopErrors.kt` guardam até 40 frames; `MainActivity.kt` grava `ultimo-erro.txt`
- [ ] `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest` passa
- [ ] Apenas arquivos do `Scope` alterados (`git status --short`)
- [ ] Linha do 209 atualizada em `plans/README.md`

## STOP conditions

- Se `commonTest` não estiver configurado no módulo `:shared` (nesse caso coloque o teste em `androidHostTest` ou `jvmTest` e relate).
- Duas falhas seguidas na verificação do mesmo passo.

## Maintenance notes

- Sempre que um novo `catch` de rede for adicionado ao Zaplaud, mantenha a regra estrita de privacidade: **nunca** passar `e.message`, URL ou corpo HTTP para `NetworkDiagnostics.record()`.
