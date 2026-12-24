# Plan 210: Decompor `ReadingScreen.kt` e remover estado global `recentLoad` / `mutableStateListOf` da camada de dados

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 210 em `plans/README.md`.
>
> **Drift check (rode primeiro)**:
> `git -C ~/Desenvolvimento/agentes/habblaud diff --stat e5dc8fad..HEAD -- android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ReadingScreen.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/RecentHistory.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ApiModels.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ReadingController.kt`
> Se mudou (inclusive após Planos 206 e 207), compare com "Current state"; divergência = STOP.

## Status

- **Priority**: P3
- **Effort**: L
- **Risk**: MED
- **Depends on**: `plans/206-zaplaud-estabilidade-sessoes-compositor-ask-cards.md`, `plans/207-zaplaud-cache-offline-detector-rede-e-reconectar.md`
- **Category**: tech-debt
- **Planned at**: commit `e5dc8fad`, 2026-12-24
- **Achados cobertos**: #19 (decomposição do `ReadingScreen.kt` de 2.658 linhas) e `DEBT-01` (singleton global `recentLoad` em `RecentHistory.kt` e `mutableStateListOf` em `ApiModels.kt`).

## Why this matters

Três dívidas estruturais tornam bugs de reconexão e estado difíceis de diagnosticar e testar:
1. `ReadingScreen()` é um único composable de ~1.460 linhas (num arquivo de 2.658 linhas) que coleta `controller.state` de **todos** os servidores no topo e mistura lista, conversa, compositor, menu e modais — qualquer atualização em um servidor recompõe a tela inteira.
2. `recentLoad` em `RecentHistory.kt:21` é um `MutableStateFlow` global de processo: paginar "Carregar mais" em um servidor altera `step` para todos os outros e sobrevive a logout/login.
3. `ConversationState` em `ApiModels.kt:118` usa `androidx.compose.runtime.mutableStateListOf` na camada de dados, mesmo sempre copiando via `entries.toList()` em `snapshot()`.

Este plano é estritamente uma refatoração de preservação de comportamento (executar **depois** que os Planos 206 e 207 estiverem estáveis).

## Current state

- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/RecentHistory.kt:21` — `internal val recentLoad = MutableStateFlow(RecentLoad())`.
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ApiModels.kt:3, 118` — `private val entries = mutableStateListOf<TerminalEntry>()`.
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ReadingScreen.kt:196-1658` — composable único contendo `listTopBar`, `conversationTopBar`, `listContent`, `conversationContent`, `conversationMenu` e `composerArea`.

## Commands you will need

| Purpose | Command (na raiz do repo) | Expected on success |
|---|---|---|
| Testes Kotlin host | `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` | BUILD SUCCESSFUL |
| Testes unitários app | `android/gradlew -p android :app:testDebugUnitTest` | BUILD SUCCESSFUL |

## Scope

**In scope**:
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/RecentHistory.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ApiModels.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ReadingController.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ReadingScreen.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/SessionListPane.kt` (criar)
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ConversationPane.kt` (criar)
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/MessageComposer.kt` (criar)
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ConversationMenu.kt` (criar)
- `plans/README.md` (só a linha do 210)

**Out of scope**:
- Mudanças de comportamento visual, strings, `testTag`s ou regras de negócio.
- Testes de UI em emulador/aparelho físico sem autorização expressa.
- `zaplaud-rs/` (bloqueado).

## Git workflow

- Único checkout `~/Desenvolvimento/agentes/habblaud`, único branch `main`. Proibido: branch, worktree, `git stash`, `push --force`, `reset --hard`.
- Conferir `git status --short` antes de começar.
- Faça um commit por etapa (ou único ao final se pequeno) — sugerido: `refactor(zaplaud): decompoe ReadingScreen e remove estado global recentLoad`

## Steps

### Step 1: Trocar `mutableStateListOf` por `ArrayList` em `ApiModels.kt`

Em `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ApiModels.kt`:
1. Troque `private val entries = mutableStateListOf<TerminalEntry>()` (`:118`) por `private val entries = ArrayList<TerminalEntry>()`.
2. Remova o import não utilizado `androidx.compose.runtime.mutableStateListOf`.

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` → BUILD SUCCESSFUL.

### Step 2: Tirar `recentLoad` do escopo global de processo

1. Em `RecentHistory.kt`, remova `internal val recentLoad` global e crie uma classe `internal class RecentLoadState(private val flow: MutableStateFlow<RecentLoad> = MutableStateFlow(RecentLoad()))` (ou mantenha `MutableStateFlow<RecentLoad>` por `ReadingController` / passado por `ZaplaudApp` via `remember(apis)` para coordenar paginação apenas entre os servidores atualmente logados, zerando em logout).
2. Atualize todos os usos (`grep -rn "recentLoad" android/shared/src`) para usar a instância do controlador/coordenador.

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` → BUILD SUCCESSFUL.

### Step 3: Extrair `MessageComposer.kt` e `ConversationMenu.kt`

1. Mova o bloco `composerArea` (`ReadingScreen.kt:1237-...`) e o `ComposerGestureButton` + `ContextRing` para `MessageComposer.kt`, passando apenas o estado necessário (`selected`, `composer`, flags de conectividade/acesso e callbacks).
2. Mova a lógica e `DropdownMenu` do menu da conversa para `ConversationMenu.kt`.
3. Preserve **todas** as `testTag`, `rememberSaveable` keys, `semantics`, `heightIn(max = MENU_MAX_HEIGHT)` (documentado em `docs/zaplaud-paridade.md:215`) e regras de `Modifier.clickable` (documentado em `docs/zaplaud-paridade.md:32-35`).

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest` → BUILD SUCCESSFUL.

### Step 4: Extrair `SessionListPane.kt` e `ConversationPane.kt`

1. Mova `listTopBar` e `listContent` para `SessionListPane.kt`.
2. Mova `conversationTopBar` e `conversationContent` para `ConversationPane.kt`.
3. Deixe `ReadingScreen.kt` como orquestrador fino (seleção de servidor, `BackHandler`, layout de 1/2 colunas, `PermissionSheet` e `AsideSheet`).
4. Não mude nenhuma `testTag`, chave de `rememberSaveable` ou ordem de `BackHandler`.

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest` → BUILD SUCCESSFUL.

## Test plan

- Todos os testes existentes em `:shared:testAndroidHostTest`, `:shared:jvmTest` e `:app:testDebugUnitTest` devem continuar passando sem alteração de asserção.
- Confira com `git grep -n "testTag(" android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/` antes e depois para garantir que nenhuma tag foi perdida na extração.

## Done criteria

- [ ] `ConversationState` não importa `mutableStateListOf`
- [ ] Não existe `recentLoad` global em `RecentHistory.kt`
- [ ] `ReadingScreen.kt` reduzido para orquestrador fino; `SessionListPane.kt`, `ConversationPane.kt`, `MessageComposer.kt` e `ConversationMenu.kt` criados
- [ ] Todos os `DropdownMenu` extraídos preservam `heightIn(max = MENU_MAX_HEIGHT)`
- [ ] `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest` passa
- [ ] Apenas arquivos do `Scope` alterados (`git status --short`)
- [ ] Linha do 210 atualizada em `plans/README.md`

## STOP conditions

- Algum uso de `recentLoad` aparecer fora de `android/shared/src` e exigir alterar arquivos fora do `Scope`.
- Algum `Material3 IconButton`/`TextButton` novo em `LazyColumn` ou painel que some violar a nota de crash do desktop (`docs/zaplaud-paridade.md:32-35`).
- Duas falhas seguidas na verificação do mesmo passo.

## Maintenance notes

- Este plano não altera comportamento funcional; qualquer regressão visual encontrada depois deve ser corrigida no arquivo extraído correspondente.
- Mantenha a regra do `docs/zaplaud-paridade.md`: `SelectionCopyHook()` dentro de todo `SelectionContainer` no iOS/Mac.
