# Plan 206: Estabilidade de sessões, compositor (caixa de texto) e ask cards durante quedas e reconexões

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 206 em `plans/README.md`.
>
> **Drift check (rode primeiro)**:
> `git -C ~/Desenvolvimento/agentes/habblaud diff --stat e5dc8fad..HEAD -- android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ZaplaudApp.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ReadingScreen.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/PermissionSheet.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ReadingController.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/SessionRepository.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/MessageController.kt android/shared/src/jvmTest/kotlin/br/com/xlinx/habblaud/data/ReadingControllerTest.kt android/shared/src/androidHostTest/kotlin/br/com/xlinx/habblaud/MessageSendTest.kt`
> Se mudou, compare com "Current state"; divergência = STOP.

## Status

- **Priority**: P1
- **Effort**: M
- **Risk**: MED
- **Depends on**: `plans/205-zaplaud-transporte-http-sse-resiliente.md`
- **Category**: bug
- **Planned at**: commit `e5dc8fad`, 2026-12-24
- **Achados cobertos**: #2 (compositor desmontado e ask card fechado em oscilações), #8 (SSE bloqueado atrás de 3 HTTP e `stateJob` morto), #10 (corrida de `reloadSessions`/`SessionRepository`/`recentStale`), #11 (`PermissionSheet` apagando `detail` e travando em `ambiguous`), #13 (erros silenciosos/falsos em `MessageController` e `"oversize"` falso no `ReadingController`), #14 (`stop`→`start` limpando conversa e `LoginForm` destruindo controladores), #17 (testes de host para `ReadingController`).

## Why this matters

Este plano elimina os quatro sintomas visíveis relatados pelo usuário quando a internet oscila:
1. **Sessões somem:** `start()` trava o SSE atrás de `/api/access`, `/api/sessions/recent` e `/api/cast` sequenciais; `reloadSessions()` antes do `access` zera `recent` e trava permissões em `false`; `LoginForm` desmonta todos os `ReadingController`; e `recentStale` booleano perde invalidações.
2. **Caixa de texto some e reaparece:** `ReadingScreen.kt:1237` desmonta toda a árvore do `TextField` quando `selected.agentId` vira `null` momentaneamente, destruindo foco, teclado e cursor; e `messages.open()` seta `loading = true` desabilitando o campo na retomada.
3. **Ask cards somem ou travam:** `ReadingScreen.kt:324-326` fecha `PermissionSheet` com `connection == "connected"` antes mesmo de `snapshotReady == true`; `PermissionSheet.kt:85-86` zera `detail = null` em qualquer piscada de rede; e um timeout no envio trava todos os botões em `ambiguous = true` sem como conferir status.
4. **Falhas enganosas:** `ReadingController.kt:658-663` transforma qualquer erro de parse em `"oversize"` e cancela `conversationJob`; `MessageController.kt` reporta erro falso de `"attachment"` quando `eligible()` oscila durante upload e aborta polling de `ompControl` no primeiro erro transitório.

## Current state

- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ReadingScreen.kt:324-326`:
```kotlin
    LaunchedEffect(permissionSession, permissionLive, permissionState.connection) {
        if (permissionSession != null && permissionLive == null && permissionState.connection == "connected") permissionSession = null
    }
```
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ReadingScreen.kt:1237, 1275-1277`:
```kotlin
            if (composer.key == selected.key && selected.agentId != null && !selected.sub) {
```
```kotlin
                if (!state.messagesAllowed) ChatBanner(stringResource(Res.string.messages_blocked))
                else if (!state.messageGuard) ChatBanner(stringResource(Res.string.message_guard_required))
```
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ReadingScreen.kt:1681` — `key(session, onTap != null, onHold != null, holdLabel)` em `ComposerGestureButton`.
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/PermissionSheet.kt:85-87, 104, 191`:
```kotlin
    LaunchedEffect(id, connected, allowed) {
        detail = null
        if (!connected || !allowed) return@LaunchedEffect
```
```kotlin
            val enabled = allowed && connected && item != null && !expired && !busy && !ambiguous
```
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ReadingController.kt:282-304` — bloqueia SSE até `repository.refresh()` concluir; `:300,334` sai do loop em 403/404; `:316-318` marca `connection = "connected"` com `snapshotReady = false`; `:355-371` `reloadSessions()` não reinicia `stateJob`; `:373-375` `parseReaderSnapshot` não exige `"agents"` presente; `:399-405` remove `agentId`/`canMessage` imediatamente quando sessão some; `:621-641` fecha conversa após 3 falhas de `/api/snapshot`; `:658-663` marca qualquer `Exception` como `"oversize"` e cancela `conversationJob`.
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/SessionRepository.kt:87-151` — mutações sem lock, `recentStale: Boolean` zerado incondicionalmente em `:133`, `serverTime` sem `maxOf`, `refreshRecent()` zera `recent` quando `!terminalAllowed`.
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ZaplaudApp.kt:207-238` — `showLogin` remove `ReadingScreen` da composição, destruindo todos os controladores de todos os servidores.
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/MessageController.kt:119, 227, 241, 248-251, 282-290, 383-397`.

## Commands you will need

| Purpose | Command (na raiz do repo) | Expected on success |
|---|---|---|
| Testes Kotlin host | `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` | BUILD SUCCESSFUL |
| Testes unitários app | `android/gradlew -p android :app:testDebugUnitTest` | BUILD SUCCESSFUL |
| Traduções | `npm run i18n:check` | exit 0 |

## Scope

**In scope**:
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ZaplaudApp.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ReadingScreen.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/PermissionSheet.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ReadingController.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/SessionRepository.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/MessageController.kt`
- `android/shared/src/commonMain/composeResources/values/strings.xml` (se precisar de rótulo de "Conferir status" / "Tentar de novo")
- `android/shared/src/jvmTest/kotlin/br/com/xlinx/habblaud/data/ReadingControllerTest.kt`
- `android/shared/src/androidHostTest/kotlin/br/com/xlinx/habblaud/MessageSendTest.kt`
- `android/shared/src/jvmTest/kotlin/br/com/xlinx/habblaud/data/SessionRepositoryResilienceTest.kt` (criar)
- `plans/README.md` (só a linha do 206)

**Out of scope**:
- Cache persistido da lista de sessões em `LocalStateStore` e detector de rede do SO (ficam no Plano 207).
- `clientRequestId` de idempotência (fica no Plano 208).
- Decomposição do `ReadingScreen.kt` em vários arquivos (fica no Plano 210).
- `zaplaud-rs/` (bloqueado).

## Git workflow

- Único checkout `~/Desenvolvimento/agentes/habblaud`, único branch `main`. Proibido: branch, worktree, `git stash`, `push --force`, `reset --hard`.
- Conferir `git status --short` antes de começar.
- Commit sugerido: `fix(zaplaud): mantem sessoes, compositor e ask cards estaveis em oscilacoes de rede`

## Steps

### Step 1: Proteger `SessionRepository.kt` contra corridas, `recentStale` perdido e `serverTime` regressivo

Em `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/SessionRepository.kt`:
1. Adicione `private val stateLock = Mutex()` (ou `synchronized` multiplataforma; prefira `kotlinx.coroutines.sync.Mutex` nas funções `suspend` e um lock simples ou tornar `snapshot()`/`sessions()` consistentes via cópias imutáveis `State`). Para evitar que `snapshot()` deixe de ser síncrono se chamado por testes, mantenha `private val state = MutableStateFlow(RepoData())` ou atualizações atômicas via `data class RepoData(recent, open, cast, recentGeneration, appliedRecentGeneration, recentWindow, terminalAllowed, serverTime, accessLoaded)`.
2. Substitua `recentStale: Boolean` por `recentGeneration: Long` (incrementado sempre que `recentIsStale(open, next, recent)` for verdadeiro) e `appliedRecentGeneration: Long`. Ao terminar `refreshRecent`, só considere limpo se `recentGeneration` não avançou durante a requisição; exponha `val recentStale: Boolean get() = recentGeneration > appliedRecentGeneration`.
3. Em `snapshot(root)` (`:140`), atualize `serverTime` de forma monotônica: `val parsed = root.string("serverTime")?.toLongOrNull(); if (parsed != null && parsed > serverTime) serverTime = parsed`.
4. Em `refreshRecent()` (`:118-135`), **não** zere `recent`/`recentWindow` se `!accessLoaded` (ou seja, antes de `api.access()` ter respondido com sucesso).
5. Adicione `suspend fun refreshAccess()` (somente `GET /api/access`) e `suspend fun refreshCast()` (tratando erro em `/api/cast` sem derrubar `refresh()`).

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` → BUILD SUCCESSFUL.

### Step 2: Desbloquear SSE inicial, corrigir `reloadSessions`, retomada e `"oversize"` em `ReadingController.kt`

Em `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ReadingController.kt`:
1. Adicione `val accessReady: Boolean = false` em `ReadingState` (`:65-83`).
2. Em `start()` (`:280-314`), no loop inicial exija apenas `repository.refreshAccess()`; dispare `refreshRecent(manual = false)` e `refreshCast()` em paralelo em background após o primeiro acesso (sem bloquear a abertura de `/api/stream?view=reader`).
3. Em `parseReaderSnapshot()` (`:373-375`), exija `root["agents"]?.jsonArray` presente (lance `IllegalArgumentException` se ausente).
4. Em `start()` (`:300, 334`), não trate `403`/`404` transitório de proxy como morte silenciosa definitiva: permita que `reloadSessions()` reinicie `stateJob` se `stateJob?.isActive != true`.
5. Em `applySnapshot()` / `reconcileSessions()` (`:383-413`):
   - Não sete `accessReady = true` a menos que `repository.accessLoaded` seja `true`.
   - Quando o SSE reconectar (`!firstConnection` no `StreamEvent.Data` de `snapshot`), dispare `refreshRecent(manual = false)` não bloqueante.
   - Em `reconcileSessions()` (`:404`), quando `selected` não aparecer num snapshot mas `selected.agentId != null`, preserve o `selected` anterior com `reconnecting = true` (ou só rebaixe para `agentId = null` após `snapshotReady` confirmado e `recent` atualizado, ou se `status == "offline"` confirmado em snapshot fresco).
6. Na retomada (`stop()` → `start()`), não apague `conversation` nem chame `messages.open(item.key)` com `loading = true` se `selected?.key == cachedKey && entries.isNotEmpty()`; reconecte `conversationJob` usando `conversation.resumeAnchor()`.
7. Em `:621-641` (verificação `init` legado sem `session`): após 3 falhas transitórias de `/api/snapshot`, sete `readingError = "network"` sem chamar `close()`.
8. Em `:658-663`: só marque `readingError = "oversize"` e cancele `conversationJob` se `e is SseLimitException || e.message == "event-too-large"`; para outras exceções (ex.: `SerializationException`), sete `readingError = "network"` sem cancelar o loop de reconexão.

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` → BUILD SUCCESSFUL.

### Step 3: Manter `ReadingScreen` vivo sob `LoginForm` em `ZaplaudApp.kt`

Em `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ZaplaudApp.kt:207-239`:
- Em vez de substituir `ReadingScreen` por `LoginForm` no `when`, renderize `ReadingScreen` dentro de um `Box` sempre que `loaded && servers.isNotEmpty()`, e sobreponha `LoginForm` (com fundo opaco `MaterialTheme.colorScheme.background`) quando `showLogin` for `true`.
- Assim, adicionar ou reautenticar um servidor **não** destrói os `ReadingController` nem os streams SSE dos outros servidores saudáveis.

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest` → BUILD SUCCESSFUL.

### Step 4: Manter compositor montado e banners precisos em `ReadingScreen.kt` e `MessageController.kt`

1. Em `ReadingScreen.kt:1237`:
   - Mantenha o compositor montado quando `composer.key == selected.key && !selected.sub && (selected.agentId != null || state.connection != "connected" || !state.snapshotReady || wasLiveSession)`. Use um `remember(selected.key)` simples `var everLive by remember(selected.key) { mutableStateOf(selected.agentId != null) }` atualizado para `true` quando `selected.agentId != null` (e só esconda se `state.snapshotReady && state.connection == "connected" && selected.agentId == null`).
   - Enquanto `selected.agentId == null` ou `state.connection != "connected"`, o campo permanece montado (preservando foco/rascunho) mas com `enabled = false` nos botões de envio/anexo/controle.
2. Em `ReadingScreen.kt:1275-1277`: só mostre `messages_blocked` / `message_guard_required` quando `state.accessReady` for `true`; caso contrário mostre um aviso de conexão (`reading_offline`) se `state.connection != "connected"`.
3. Em `ReadingScreen.kt:1681` (`ComposerGestureButton`): remova `onTap != null` e `onHold != null` da chave de `key(...)` (mantenha `key(session)`), evitando destruir e recriar o nó clicável no meio do toque quando `state.connection` oscila.
4. Em `MessageController.kt`:
   - Em `open(key)` (`:119`): se `mutable.value.key == key && drafts.containsKey(key)`, não sete `loading = true`.
   - Em `sendMessage()` (`:227, 241, 248-251, 276-290`): quando `!visible || !eligible(key, agentId)` durante upload ou antes do POST, não retorne em silêncio e não mapeie para `"attachment"` — sete `error = if (documentAndClose) "send-close" else "send"` (ou `"network"`) usando flag separada `recipientChanged` ao lançar `CancellationException`.
   - Em `ompControl()` (`:383-397`): dentro do `while`, capture `IOException` e `ApiException` com `status >= 500 || status == 408 || status == 429` e continue tentando até `tries == 15` (mantendo `401` e `404` tratados e `CancellationException` relançada).

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` → BUILD SUCCESSFUL.

### Step 5: Blindar `PermissionSheet.kt` e auto-fechamento de ask cards em `ReadingScreen.kt`

1. Em `ReadingScreen.kt:324-326`:
   ```kotlin
   LaunchedEffect(permissionSession, permissionLive, permissionState.connection, permissionState.snapshotReady) {
       if (permissionSession != null && permissionLive == null && permissionState.connection == "connected" && permissionState.snapshotReady) {
           permissionSession = null
       }
   }
   ```
   E adicione um callback `hasDraftAnswers: Boolean` (ou estado no chamador) para não auto-fechar enquanto o usuário estiver digitando respostas — deixando o próprio `404`/`409`/expiração da folha confirmar que o pedido sumiu.
2. Em `PermissionSheet.kt:85-99`:
   - Não execute `detail = null` ao reentrar no `LaunchedEffect(id, connected, allowed, fetchRetry)` quando `detail` já está carregado para o mesmo `id`!
   - Só busque `api.request(path)` quando `detail == null && connected && allowed`; limpe `error = null` antes de cada tentativa.
   - Adicione um botão "Tentar de novo" quando `error == "network"` (incrementando `fetchRetry++`).
3. Em `PermissionSheet.kt:103-117, 191`:
   - Quando `ambiguous == true`, exiba um botão "Conferir status" (ou "Tentar de novo") que refaz `GET $path`: se retornar `404`/`409`, chama `onClose()` (decisão já aplicada); se retornar `200` e ainda não expirou, zera `ambiguous = false` e `error = null` preservando `selections`/`others`/`message`.

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest` → BUILD SUCCESSFUL.

### Step 6: Testes automatizados de host

1. Em `android/shared/src/jvmTest/kotlin/br/com/xlinx/habblaud/data/ReadingControllerTest.kt`:
   - Teste `start()` abrindo SSE mesmo quando `/api/cast` falha.
   - Teste `reloadSessions()` antes de `api.access()` não zerando `recent` nem ligando `accessReady = true`.
   - Teste erro de parse JSON em evento SSE definindo `readingError = "network"` (não `"oversize"`) e mantendo `conversationJob` vivo.
   - Teste erro transitório de `/api/snapshot` em `init` legado mantendo conversa aberta.
   - Teste retomada `stop()` → `start()` preservando entradas em memória.
2. Crie `SessionRepositoryResilienceTest.kt` cobrindo `recentGeneration` concorrente e `serverTime` monotônico.
3. Em `android/shared/src/androidHostTest/kotlin/br/com/xlinx/habblaud/MessageSendTest.kt`:
   - Teste `eligible()` oscilando durante upload não produzindo `"attachment"` nem aborto silencioso.
   - Teste `ompControl()` tolerando falha 503 transitória no poll antes de confirmar `"delivered"`.

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest && npm run i18n:check` → exit 0.

## Test plan

- Testes de host detalhados no Step 6, modelados nos testes já existentes nos mesmos arquivos.
- Não execute testes instrumentados nem emulador sem autorização expressa do dono.

## Done criteria

- [ ] `SessionRepository` usa atualização atômica, `recentGeneration` monotônico e `serverTime` monotônico
- [ ] `ReadingController` desacopla `/api/cast` e `/api/sessions/recent` da abertura do SSE, separa `accessReady`, e restringe `"oversize"` a `SseLimitException`
- [ ] `ZaplaudApp` mantém `ReadingScreen` vivo sob `LoginForm`
- [ ] Compositor permanece montado em quedas transitórias; banners respeitam `accessReady`
- [ ] `PermissionSheet` preserva `detail` e respostas em oscilação e permite reconsultar em `ambiguous`
- [ ] `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest` passa
- [ ] Apenas arquivos do `Scope` alterados (`git status --short`)
- [ ] Linha do 206 atualizada em `plans/README.md`

## STOP conditions

- Mudança no `ZaplaudApp.kt` quebrar foco/teclado do `LoginForm` em algum teste de host existente.
- Alguma asserção de `MessageSendTest` exigir aborto silencioso ou `"attachment"` em queda de elegibilidade (pare e confirme).
- Duas falhas seguidas na verificação do mesmo passo.

## Maintenance notes

- O Plano 207 reutilizará `accessReady` e o `ReadingState` estável para hidratar o cache offline da lista de sessões.
- O Plano 208 evoluirá o botão "Conferir status" da `PermissionSheet` e o envio de `MessageController` com `clientRequestId` quando o servidor anunciar suporte.
- O Plano 210 extrairá os blocos de `ReadingScreen.kt` depois que o comportamento deste plano estiver estabilizado e testado.
