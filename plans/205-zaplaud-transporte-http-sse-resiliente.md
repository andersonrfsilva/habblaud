# Plan 205: Transporte HTTP/SSE resiliente no Zaplaud (pool dedicado, timeouts, watchdog, jitter, `AlertWatcher`, `AsideController`)

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 205 em `plans/README.md`.
>
> **Drift check (rode primeiro)**:
> `git -C ~/Desenvolvimento/agentes/habblaud diff --stat e5dc8fad..HEAD -- android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/data/HttpTransport.android.kt android/shared/src/jvmMain/kotlin/br/com/xlinx/habblaud/data/HttpTransport.jvm.kt android/shared/src/iosMain/kotlin/br/com/xlinx/habblaud/data/HttpTransport.ios.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/HabblaudApi.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/BoundedSse.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ConversationRepository.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/AlertWatcher.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/AsideController.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/AsideSheet.kt`
> Se mudou, compare com "Current state"; divergência = STOP.

## Status

- **Priority**: P1
- **Effort**: M
- **Risk**: MED
- **Depends on**: `plans/203-servidor-sse-presenca-permissoes-resiliencia.md`
- **Category**: bug
- **Planned at**: commit `e5dc8fad`, 2026-12-24
- **Achados cobertos**: #1 (pool SSE vs HTTP / `maxRequestsPerHost`), #4 (3xx/404 não terminais, jitter, reset em dados), #7 (timeouts, `retryOnConnectionFailure`, HTTP/2 ping, watchdog SSE), #15 (`AlertWatcher` isolado, validação JSON em `HabblaudApi`/`AsideController`), #17 (testes de host para `HabblaudApi`, `AlertWatcher`, `ConversationStreamTest`), #19 (deduplicação `HttpTransport` em `androidJvmMain`).

## Why this matters

Em rede móvel lenta ou com troca Wi-Fi ↔ 5G, o cliente Kotlin sofre quedas em cascata na camada de transporte:
- Um único `HttpClient` por servidor divide o limite padrão de 4–5 conexões por host entre streams SSE longos, avatares, Mermaid e downloads — travando envios e respostas de ask cards por até 45 s.
- `retryOnConnectionFailure(false)` impede failover IPv6→IPv4 em redes dual-stack; `connectTimeout`/`writeTimeout` de 10 s falham TLS e uploads lentos; sem watchdog de inatividade em `BoundedSse.kt`, sockets meio-abertos ficam travados até o timeout do motor.
- Um único `302` de portal cativo ou `404` transitório mata o loop SSE permanentemente; quedas a cada 5–14 s nunca resetam `failures` e travam o backoff em 30 s sem jitter.
- Uma exceção não-`IOException` no `AlertWatcher` derruba os alertas de **todos** os servidores.
- Respostas HTML 200 de proxy/portal cativo lançam `SerializationException`/NPE em `HabblaudApi` e `AsideController`.

## Current state

- `android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/data/HttpTransport.android.kt:1-41` e `android/shared/src/jvmMain/kotlin/br/com/xlinx/habblaud/data/HttpTransport.jvm.kt:1-42` — idênticos (o `.jvm.kt` traz o comentário `// Cópia de HttpTransport.android.kt: mantenha as duas iguais.`). Ambos usam:
  - `retryOnConnectionFailure(false)`
  - `connectionPool(okhttp3.ConnectionPool(5, 3, TimeUnit.SECONDS))`
  - `readTimeout(45, TimeUnit.SECONDS)`
  - interceptor `isOneShot() = true` para evitar replay de body em POST.
- `android/shared/src/iosMain/kotlin/br/com/xlinx/habblaud/data/HttpTransport.ios.kt:15-22` — `setTimeoutIntervalForRequest(45.0)`, sem `setHTTPMaximumConnectionsPerHost`.
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/HabblaudApi.kt:99-111` — único `base = httpClient()`; `:170` (`login`), `:178` (`live`), `:213` (`summary`, com `["summary"]!!`).
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/BoundedSse.kt:43-48` — `input.readAvailable(buffer)` sem timeout de inatividade por stream.
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ConversationRepository.kt:65-78, 92-122` — `once()` só captura `CancellationException`, `SSEClientException`, `SseLimitException`, `IOException`; `stream()` trata `300..399` e `404` como terminais (`return@flow`), não usa jitter, e só zera `delayMs`/`failures` após `15.seconds` ininterruptos.
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/AlertWatcher.kt:29-34, 49-95` — usa `coroutineScope` (uma falha cancela todos os servidores) e `delay(30_000)` no laço externo mesmo em 403/404/-1.
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/AsideController.kt:85-155` — `pause()` zera `sending = false` sem cancelar o `scope.launch` de `ask()`; `wireJson.parseToJsonElement` fica fora de `call {}`; `poll()` sai permanentemente se a carga inicial falhar (`topics == null && !running`).

## Commands you will need

| Purpose | Command (na raiz do repo) | Expected on success |
|---|---|---|
| Testes Kotlin host | `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` | BUILD SUCCESSFUL |
| Testes unitários app | `android/gradlew -p android :app:testDebugUnitTest` | BUILD SUCCESSFUL |
| Gate completo | `npm run verify` (opcional ao final; não exige emulador) | exit 0 |

## Scope

**In scope**:
- `android/shared/src/androidJvmMain/kotlin/br/com/xlinx/habblaud/data/HttpTransport.androidJvm.kt` (criar)
- `android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/data/HttpTransport.android.kt` (remover)
- `android/shared/src/jvmMain/kotlin/br/com/xlinx/habblaud/data/HttpTransport.jvm.kt` (remover)
- `android/shared/src/iosMain/kotlin/br/com/xlinx/habblaud/data/HttpTransport.ios.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/HabblaudApi.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/BoundedSse.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ConversationRepository.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/AlertWatcher.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/AsideController.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/AsideSheet.kt`
- `android/shared/src/androidHostTest/kotlin/br/com/xlinx/habblaud/ConversationStreamTest.kt`
- `android/shared/src/androidHostTest/kotlin/br/com/xlinx/habblaud/HabblaudApiResilienceTest.kt` (criar)
- `android/shared/src/jvmTest/kotlin/br/com/xlinx/habblaud/data/AlertWatcherHostTest.kt` (criar)
- `android/shared/src/commonMain/composeResources/values/strings.xml` (somente se faltar string de "Tentar de novo")
- `plans/README.md` (só a linha do 205)

**Out of scope**:
- `ReadingScreen.kt`, `ReadingController.kt`, `PermissionSheet.kt`, `MessageController.kt` (ficam no Plano 206).
- `ConnectivityManager` / `NWPathMonitor` (ficam no Plano 207).
- `zaplaud-rs/` (bloqueado).
- Emulador, simulador ou aparelho físico (exigem autorização expressa do dono).

## Git workflow

- Único checkout `~/Desenvolvimento/agentes/habblaud`, único branch `main`. Proibido: branch, worktree, `git stash`, `push --force`, `reset --hard`.
- Conferir `git status --short` antes de começar.
- Commit sugerido: `fix(zaplaud): isola SSE, ajusta timeouts/watchdog, jitter e resiliencia do transporte`

## Steps

### Step 1: Deduplicar OkHttp em `androidJvmMain` e ajustar pool/timeouts/HTTP2 ping

1. Crie `android/shared/src/androidJvmMain/kotlin/br/com/xlinx/habblaud/data/HttpTransport.androidJvm.kt` com `internal actual fun httpClient()` e `internal actual suspend fun platformUpload(...)`, e remova `HttpTransport.android.kt` e `HttpTransport.jvm.kt`.
2. Configure o OkHttp:
   - `dispatcher(okhttp3.Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 16 })`
   - `retryOnConnectionFailure(true)` (mantenha o interceptor `isOneShot() = true` em todo body não nulo — garante que POSTs nunca sejam reenviados).
   - `connectionPool(okhttp3.ConnectionPool(8, 30, TimeUnit.SECONDS))` (alinhado ao `keepAliveTimeout = 65_000` do Plano 203).
   - `connectTimeout(20, TimeUnit.SECONDS)`
   - `writeTimeout(25, TimeUnit.SECONDS)`
   - `readTimeout(45, TimeUnit.SECONDS)`
   - `pingInterval(15, TimeUnit.SECONDS)`
3. Em `HttpTransport.ios.kt`, adicione `setHTTPMaximumConnectionsPerHost(12)` e mantenha `setTimeoutIntervalForRequest(45.0)`.

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` → BUILD SUCCESSFUL.

### Step 2: Isolar o `HttpClient` de SSE em `HabblaudApi` e validar JSON

Em `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/HabblaudApi.kt`:
1. Crie `private val sseBase = httpClient()` separado de `base = httpClient()`, registrando os mesmos listeners de `cookieGeneration`/`saveFromResponse` em `sseBase.monitor`. Exponha `internal fun sseClient(): HttpClient = sseBase` e feche ambos em `close()`.
2. Mantenha `ApiRequests(base)` (e se quiser cancelar SSE no 401, registre/cancele também via `sseRequests` ou método interno em `close()`).
3. Em `ConversationRepository.kt:39`, troque `{ api.client() }` por `{ api.sseClient() }` no construtor que recebe `HabblaudApi`.
4. Adicione um helper `internal fun parseJsonObject(body: String): JsonObject` que envolve `wireJson.parseToJsonElement(body).jsonObject` capturando `SerializationException` e `IllegalArgumentException` e lançando `IOException("Resposta inválida do servidor")`. Use-o em `login()` (`:170`), `live()` (`:178`) e `summary()` (`:213`, trocando `["summary"]!!` por extração segura que lança `IOException`).

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` → BUILD SUCCESSFUL.

### Step 3: Adicionar watchdog de inatividade em `BoundedSse.kt`

Em `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/BoundedSse.kt`:
1. Defina timeouts de leitura por tipo de stream via `AttributeKey<Long>` opcional (ou derivado da URL): `45_000L` para reader/terminal (ping a cada 15 s) e `75_000L` para `?view=alerts` (ping a cada 30 s).
2. Envolva `input.readAvailable(buffer)` com `withTimeout(readIdleMs) { input.readAvailable(buffer) }`. Quando estourar, feche `output` com `IOException("SSE idle timeout")` para o loop de reconexão agir imediatamente em sockets meio-abertos (em Android, JVM e iOS).

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` → BUILD SUCCESSFUL.

### Step 4: Corrigir terminais, jitter, reset de falhas e exceções em `ConversationRepository.kt`

Em `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ConversationRepository.kt`:
1. Em `once()`, capture `Exception` (depois de `CancellationException`, `SSEClientException`, `SseLimitException` e `IOException`) e emita `StreamEvent.Failure(null)`.
2. Em `stream(...)`, adicione parâmetros opcionais com padrão compatível:
   - `terminalStatuses: Set<Int> = setOf(-1, 401, 403)` (adicione `404` apenas quando o caller passar `terminalOnNotFound = true`, ex.: streams de conversa; não para `/api/stream?view=reader` nem `alerts` — atenção: mantenha compatibilidade com o chamador atual em `ReadingController.kt` até o Plano 206 ajustá-lo, usando `terminalOnNotFound: Boolean = path().contains("/terminal")`).
   - Trate `300..399` como **retentável** (nunca siga redirect — `followRedirects = false` continua intacto).
   - `jitter: (Long) -> Long = { ms -> ms + ((ms * 0.25) * (Random.nextDouble() * 2 - 1)).toLong() }` (injetável nos testes para determinismo).
3. Zere `delayMs = 2000L` e `failures = 0` assim que a conexão atual receber pelo menos um `StreamEvent.Data` válido **ou** permanecer conectada por `>= 15.seconds`.

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` → BUILD SUCCESSFUL.

### Step 5: Isolar servidores em `AlertWatcher.kt` e corrigir `AsideController.kt` / `AsideSheet.kt`

1. Em `AlertWatcher.kt`:
   - Troque `coroutineScope {` (`:29`) por `supervisorScope {`.
   - Envolva o corpo de cada `launch` por origem em `try { ... } catch (e: Exception) { if (e is CancellationException) throw e }` com backoff de 30 s, para que uma falha em um servidor nunca cancele os demais nem derrube o `NotificationService`.
   - Se `event.status` for `-1`, `403` ou `401` (permanentes), encerre o `launch` daquela origem em vez de ficar no `while` eterno de 30 s.
2. Em `AsideController.kt`:
   - Guarde `private var askJob: Job? = null` em `ask()` e cancele em `pause()` e `close()`.
   - Mova `wireJson.parseToJsonElement(it).jsonObject` para dentro de `call {}` (capturando `SerializationException`/`IllegalArgumentException` como erro de rede).
   - Quando `topics == null` na carga inicial em `poll()`, mantenha estado `error = "network"` e não impeça o usuário de tentar de novo.
3. Em `AsideSheet.kt`, quando `state.error != null` e `state.topics.isEmpty()`, exiba um botão "Tentar de novo" que chama uma função `retry()` no `AsideController`. (Se não existir string pronta em `strings.xml`, adicione `retry` ou reutilize uma existente; confira com `grep -n "Tentar" android/shared/src/commonMain/composeResources/values/strings.xml`.)

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` → BUILD SUCCESSFUL.

### Step 6: Testes de host (sem emulador)

1. Crie `android/shared/src/androidHostTest/kotlin/br/com/xlinx/habblaud/HabblaudApiResilienceTest.kt` (usando `MockWebServer`):
   - `GET` que falha antes dos headers tenta uma vez e sucede.
   - `GET` que falha depois dos headers **não** repete.
   - `POST` **não** repete mesmo falhando antes dos headers.
   - `302` lança `RedirectException` sem seguir redirect.
   - `401` limpa cookie e cancela chamadas apenas da mesma `cookieGeneration`.
   - Corpo HTML `200` em `login()` / `summary()` lança `IOException` (não `SerializationException`/NPE).
   - Tabela para `retryAfterMillis()` (segundos, data HTTP, inválido, clamp 24 h).
2. Atualize `ConversationStreamTest.kt`:
   - Mova os testes de backoff de `delay` real para `runTest` + `MockEngine` (tempo virtual) com `jitter = { it }`.
   - Adicione testes para: `429`/`503` com `Retry-After` sobrepondo backoff, `302` não terminal, `404` não terminal no reader, reset de `failures` ao receber `StreamEvent.Data`.
3. Crie `android/shared/src/jvmTest/kotlin/br/com/xlinx/habblaud/data/AlertWatcherHostTest.kt` portando os cenários de reconexão/diff/401 de `AlertWatcherInstrumentedTest.kt` mais isolamento quando um servidor lança exceção.

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest` → BUILD SUCCESSFUL.

## Test plan

- Novos testes e refatoração detalhados no Step 6, modelados em `ConversationStreamTest.kt` (`MockEngine`) e `AlertWatcherInstrumentedTest.kt`.
- Não execute testes instrumentados nem emulador sem autorização expressa do dono.

## Done criteria

- [ ] `HttpTransport.android.kt` e `HttpTransport.jvm.kt` removidos; `HttpTransport.androidJvm.kt` criado em `androidJvmMain`
- [ ] `HabblaudApi` usa `sseBase` separado de `base` e ambos são fechados em `close()`
- [ ] `BoundedSse` tem timeout de inatividade por tipo de stream
- [ ] `ConversationRepository` tem jitter, reset em `Data`, `3xx` retentável e captura de `Exception`
- [ ] `AlertWatcher` usa `supervisorScope` e não mata outros servidores
- [ ] `AsideController` cancela `askJob` em `pause()` e valida JSON dentro de `call {}`
- [ ] `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest` passa
- [ ] Apenas arquivos do `Scope` alterados (`git status --short`)
- [ ] Linha do 205 atualizada em `plans/README.md`

## STOP conditions

- Conflito de source set Gradle ao mover `HttpTransport` para `androidJvmMain` (confira `android/shared/build.gradle.kts` antes; se não houver `androidJvmMain` configurado, pare e relate).
- `retryOnConnectionFailure(true)` causar qualquer replay de body em teste `POST` com `MockWebServer`.
- Duas falhas seguidas na verificação do mesmo passo.

## Maintenance notes

- O Plano 207 conectará o wakeup de rede do SO (`ConnectivityManager`/`NWPathMonitor`) diretamente no `delay(...)` de `ConversationRepository.stream()`.
- O Plano 209 adicionará o ring buffer `NetworkDiagnostics` nos pontos de falha de `ConversationRepository` e `HabblaudApi`.
- Ao atualizar o Ktor, confirme que `HttpRequestIsReadyForSending` e `ResponseAdapterAttributeKey` em `BoundedSse.kt` continuam compatíveis.
