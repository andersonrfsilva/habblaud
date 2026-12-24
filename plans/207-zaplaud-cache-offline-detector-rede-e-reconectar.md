# Plan 207: Cache offline da lista de sessões, detector de rede do SO e estado visual "Reconectando"

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 207 em `plans/README.md`.
>
> **Drift check (rode primeiro)**:
> `git -C ~/Desenvolvimento/agentes/habblaud diff --stat e5dc8fad..HEAD -- android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/LocalStateStore.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ConversationRepository.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ReadingController.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ReadingScreen.kt`
> Se mudou (inclusive após os Planos 205 e 206), compare com "Current state"; divergência = STOP.

## Status

- **Priority**: P2
- **Effort**: M
- **Risk**: MED
- **Depends on**: `plans/205-zaplaud-transporte-http-sse-resiliente.md`, `plans/206-zaplaud-estabilidade-sessoes-compositor-ask-cards.md`
- **Category**: direction
- **Planned at**: commit `e5dc8fad`, 2026-12-24
- **Achados cobertos**: Direção 1 (cache offline / stale-while-revalidate da lista de sessões), Direção 2 (`ConnectivityManager` / `NWPathMonitor` para acordar SSE), Direção 4 (indicador âmbar "Reconectando" nas falhas 1–2 + ação "Reconectar agora").

## Why this matters

Mesmo com o transporte e a UI blindados (Planos 205–206), três limitações arquiteturais ainda pioram a experiência em rede instável:
1. O Zaplaud já guarda conversas em disco (`LocalStateStore.conversation`), mas a **lista de sessões** começa vazia a cada abertura — impedindo ler o cache offline até o servidor responder.
2. Sem ouvir eventos de rede do SO, quando o celular sai do elevador ou troca Wi-Fi ↔ 5G, um stream em backoff de 16–30 s continua parado esperando o timer.
3. Nas falhas 1–2 (`FAILURES_BEFORE_NOTICE = 3`), o cliente oculta a queda atrás de uma bolinha verde, e puxar para atualizar não acorda o timer de reconexão do SSE.

## Current state

- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/LocalStateStore.kt:100-155` — persiste `lastSession()`, `conversation(key)`, rascunhos e marcas, mas não tem método para lista resumida de sessões por `origin`.
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ConversationRepository.kt:20, 28-32, 92-122` — emite apenas `Connected`, `Data` e `Failure` (suprimindo falhas 1–2) e dorme com `delay(...)` sem sinal externo de wakeup.
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ReadingController.kt:65-83, 277-371` — `reloadSessions()` faz um `GET /api/snapshot` pontual, mas não interrompe o backoff ativo de `start()` / `streams.stream(...)`.
- Busca no repositório confirma ausência de `ConnectivityManager.NetworkCallback` (Android) e `NWPathMonitor` (iOS/macOS).

## Commands you will need

| Purpose | Command (na raiz do repo) | Expected on success |
|---|---|---|
| Testes Kotlin host | `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` | BUILD SUCCESSFUL |
| Testes unitários app | `android/gradlew -p android :app:testDebugUnitTest` | BUILD SUCCESSFUL |
| Traduções | `npm run i18n:check` | exit 0 |

## Scope

**In scope**:
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/LocalStateStore.kt`
- Implementações de `LocalStateStore` em `androidMain`, `jvmMain` e `iosMain` (descobrir caminhos com `find android/shared/src -name '*LocalStateStore*'`)
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/NetworkMonitor.kt` (criar — `expect fun networkChanges(): Flow<Unit>`)
- `android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/data/NetworkMonitor.android.kt` (criar)
- `android/shared/src/iosMain/kotlin/br/com/xlinx/habblaud/data/NetworkMonitor.ios.kt` (criar)
- `android/shared/src/jvmMain/kotlin/br/com/xlinx/habblaud/data/NetworkMonitor.jvm.kt` (criar)
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ConversationRepository.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ReadingController.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ReadingScreen.kt`
- `android/shared/src/commonMain/composeResources/values/strings.xml` (somente se adicionar label de "Reconectando")
- `android/shared/src/jvmTest/kotlin/br/com/xlinx/habblaud/data/ReadingControllerTest.kt`
- `android/shared/src/androidHostTest/kotlin/br/com/xlinx/habblaud/ConversationStreamTest.kt`
- `plans/README.md` (só a linha do 207)

**Out of scope**:
- Escrever/enfileirar mensagens offline (requer Plano 208).
- `zaplaud-rs/` (bloqueado).
- Testes em emulador/aparelho físico sem autorização expressa do dono.

## Git workflow

- Único checkout `~/Desenvolvimento/agentes/habblaud`, único branch `main`. Proibido: branch, worktree, `git stash`, `push --force`, `reset --hard`.
- Conferir `git status --short` antes de começar.
- Commit sugerido: `feat(zaplaud): cache offline de sessoes, monitor de rede do SO e estado reconectando`

## Steps

### Step 1: Persistir resumo da lista de sessões por servidor em `LocalStateStore`

1. Defina um modelo compacto serializável em `LocalStateStore.kt` (ex.: `CachedSessionSummary`) contendo apenas campos necessários para renderizar a lista e abrir conversas em cache (`key`, `title`, `project`, `provider`, `account`, `characterName`, `status`, `lastAt`, `pinned`, `favorite`). Limite a 200 itens por `origin`.
2. Adicione em `expect class LocalStateStore()`:
   - `suspend fun cachedSessions(origin: String): List<SessionItem>` (sempre hidratando com `agentId = null, canMessage = false, permission = false, permissionId = null`).
   - `suspend fun setCachedSessions(origin: String, sessions: List<SessionItem>)`
3. Implemente nos três alvos (`androidMain`, `jvmMain`, `iosMain`) usando o mesmo padrão de gravação atômica e tratamento de falha de `LocalStateStore` (falha de disco nunca derruba o app).
4. Em `ReadingController.kt`:
   - No início de `start()`, quando `liveItem == null && mutable.value.sessions.isEmpty()`, hidrate `mutable.update { it.copy(sessions = cached, snapshotReady = false) }`.
   - Ao aplicar snapshot confirmado (`applySnapshot`), agende persistência throttled (ex.: 5 s) de `setCachedSessions(api.origin, sessions)`.

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` → BUILD SUCCESSFUL.

### Step 2: Adicionar `expect fun networkChanges()` (Android / iOS / JVM) com debounce

1. Crie `NetworkMonitor.kt` em `commonMain`: `internal expect fun networkChanges(): Flow<Unit>` (com helper `debouncedNetworkChanges` aplicando `debounce(750)` em `Flow`).
2. `NetworkMonitor.android.kt`: use `ConnectivityManager.registerDefaultNetworkCallback` (usando o `Context` já disponibilizado pelo inicializador do app Android — se não houver holder de `Context` em `androidMain`, pare e verifique em `LocalStateStore.android.kt` como o `Context` é obtido) emitindo em `onAvailable` e removendo o callback em `awaitClose`.
3. `NetworkMonitor.ios.kt`: use `nw_path_monitor_create()` em fila background (via `platform.Network`), emitindo quando `nw_path_get_status(path) == nw_path_status_satisfied`, e `nw_path_monitor_cancel` em `awaitClose`.
4. `NetworkMonitor.jvm.kt`: retorne `emptyFlow()` (desktop Linux/macOS sem API nativa uniforme; pull-to-refresh cobre wakeup manual).

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest` → BUILD SUCCESSFUL.

### Step 3: Wakeup imediato do backoff em `ConversationRepository` e `ReadingController`

1. Em `ConversationRepository.kt`:
   - Adicione `StreamEvent.Reconnecting(val attempt: Int, val nextRetryMs: Long)` à interface `StreamEvent`.
   - Nas falhas `1 until FAILURES_BEFORE_NOTICE`, emita `StreamEvent.Reconnecting(failures, waitMs)` (mantendo `StreamEvent.Failure` apenas a partir da 3ª falha ou em erros terminais).
   - Aceite `wakeup: Flow<Unit> = emptyFlow()` em `stream(...)`: substitua `delay(waitMs)` por uma corrida (`select` ou `withTimeoutOrNull(waitMs) { wakeup.first() }`). Quando `wakeup` disparar, zere `delayMs = 2000L` e reconecte imediatamente.
2. Em `ReadingController.kt`:
   - Mantenha `private val reconnectSignal = MutableSharedFlow<Unit>(extraBufferCapacity = 1)`.
   - No `start()`, colete `networkChanges()` (enquanto `active`) reemitindo em `reconnectSignal`.
   - Em `reloadSessions()`, emita `reconnectSignal.tryEmit(Unit)` para interromper qualquer backoff ativo imediatamente.
   - Ao receber `StreamEvent.Reconnecting`, atualize `connection = "reconnecting"` sem definir `error = "network"` (evitando banner vermelho nas quedas curtas).

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` → BUILD SUCCESSFUL.

### Step 4: Indicador âmbar sutil para `"reconnecting"` em `ReadingScreen.kt`

1. Atualize o ponto de status na barra superior (`ReadingScreen.kt`) para diferenciar:
   - `"connected"` → cor de sucesso (verde)
   - `"reconnecting"` / `"connecting"` → cor de aviso (âmbar / `warningColor()`)
   - `"offline"` → cor de erro (vermelho)
2. Quando o usuário tocar no ponto de status enquanto `"offline"` ou `"reconnecting"`, chame `controller.reloadSessions()` (que agora acorda o backoff do SSE).
3. Mantenha `messages` e `ask cards` sem banner vermelho durante `"reconnecting"` passageiro; use `strings.xml` apenas se adicionar `contentDescription` novo (e rode `npm run i18n:check`).

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest` → BUILD SUCCESSFUL.

### Step 5: Testes de host

1. Em `ConversationStreamTest.kt`:
   - Teste que falhas 1–2 emitem `StreamEvent.Reconnecting` (e não `Failure`).
   - Teste que emitir no `wakeup: Flow<Unit>` interrompe imediatamente o backoff de 30 s e zera `delayMs = 2000L`.
2. Em `ReadingControllerTest.kt`:
   - Teste que `start()` hidrata `sessions` a partir de `store.cachedSessions(origin)` com `agentId == null` e `snapshotReady == false` antes da primeira resposta do servidor.
   - Teste que `StreamEvent.Reconnecting` muda `connection` para `"reconnecting"` sem setar `error = "network"`.

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest` → BUILD SUCCESSFUL.

## Test plan

- Testes de host descritos no Step 5.
- Nota: `NetworkMonitor.android.kt` e `NetworkMonitor.ios.kt` dependem de callbacks do SO; validação visual/real em aparelho ou simulador fica pendente de autorização expressa do dono.

## Done criteria

- [ ] `LocalStateStore` persiste e hidrata `cachedSessions(origin)` com `agentId = null` e `snapshotReady = false`
- [ ] `ConversationRepository.stream()` aceita `wakeup: Flow<Unit>` e emite `StreamEvent.Reconnecting` nas falhas 1–2
- [ ] `ReadingScreen` mostra cor de aviso para `"reconnecting"` e toque no indicador chama `reloadSessions()`
- [ ] `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest` passa
- [ ] Apenas arquivos do `Scope` alterados (`git status --short`)
- [ ] Linha do 207 atualizada em `plans/README.md`

## STOP conditions

- Falta de permissão `ACCESS_NETWORK_STATE` no `AndroidManifest.xml` (se faltar, pare e relate antes de editar manifest fora do escopo).
- `androidMain` não tiver acesso ao `Context` da aplicação para registrar `ConnectivityManager` sem mudar assinatura pública de `ZaplaudApp`.
- Duas falhas seguidas na verificação do mesmo passo.

## Maintenance notes

- O cache de sessões é estritamente somente leitura até o primeiro snapshot live (`agentId = null`, `canMessage = false`); nunca grave `canMessage = true` em disco.
- No iOS, `Network.framework` (`NWPathMonitor`) deve ser conferido na próxima compilação no Mac (código cinterop).
