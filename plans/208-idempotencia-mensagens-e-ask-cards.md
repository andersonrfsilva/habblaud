# Plan 208: Chaves de idempotência (`clientRequestId`) em `/api/messages` e `/api/permissions/:id/decision`

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 208 em `plans/README.md`.
>
> **Drift check (rode primeiro)**:
> `git -C ~/Desenvolvimento/agentes/habblaud diff --stat e5dc8fad..HEAD -- server/messages/registry.ts server/messages/http.ts server/permissions/registry.ts server/permissions/http.ts server/http/app.ts android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/MessageController.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/PermissionSheet.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/SessionRepository.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ReadingController.kt`
> Se mudou (inclusive após Planos 203 e 206), compare com "Current state"; divergência = STOP.

## Status

- **Priority**: P2
- **Effort**: M
- **Risk**: MED
- **Depends on**: `plans/203-servidor-sse-presenca-permissoes-resiliencia.md`, `plans/206-zaplaud-estabilidade-sessoes-compositor-ask-cards.md`
- **Category**: direction
- **Planned at**: commit `e5dc8fad`, 2026-12-24
- **Achados cobertos**: Direção 3 (idempotência com `clientRequestId` para eliminar loops de `"unknown"` / `ambiguous = true` e permitir retry seguro).

## Why this matters

Quando o celular envia uma mensagem ou responde a um ask card numa internet instável e a conexão TCP cai **depois** que o servidor recebeu o POST (mas antes da resposta chegar), o cliente não sabe se o pedido foi aceito. Hoje:
- `POST /api/messages` entra em `"unknown"` e obriga confirmação manual de risco de duplicação.
- `POST /api/permissions/:id/decision` trava a `PermissionSheet` em `ambiguous = true` (e um reenvio cego levaria `409`).

Um `clientRequestId` opcional, deduplicado no servidor em um cache com TTL limitado e anunciado em `GET /api/access`, resolve o caso com segurança e mantém total compatibilidade com servidores e clientes antigos.

## Current state

- `server/messages/http.ts:77` — `const send = async (req, res) => reply(res, registry.send(await readJson(req)));` (sem `clientRequestId`).
- `server/permissions/http.ts:71-96` — `decide()` retorna `200 { ok: true }` em `'ok'` e `409` em `'conflict'`, sem `clientRequestId`.
- `server/http/app.ts:577-585` — `GET /api/access` devolve `AccessInfo` (anuncia capacidades do servidor ao Zaplaud).
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/MessageController.kt:252-261` — envia `agentId`, `text`, `expectedSessionId`, `deliverAs`, `attachments` em `POST /api/messages`.
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/PermissionSheet.kt:103-117` — envia `decision` sem `clientRequestId`; qualquer erro não-4xx seta `ambiguous = true`.

## Commands you will need

| Purpose | Command (na raiz do repo) | Expected on success |
|---|---|---|
| Testes Node focados | `npx vitest run server/messages/registry.test.ts server/messages/http.test.ts server/permissions/registry.test.ts server/permissions/http.test.ts` | todos passam |
| Typecheck Node | `npm run typecheck` | exit 0 |
| Testes Kotlin host | `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` | BUILD SUCCESSFUL |

## Scope

**In scope**:
- `shared/types.ts` (ou onde `AccessInfo` estiver definido — confirme com `grep -rn "interface AccessInfo" shared/ server/`)
- `server/http/app.ts`
- `server/messages/registry.ts` e `server/messages/registry.test.ts`
- `server/messages/http.ts` e `server/messages/http.test.ts`
- `server/permissions/registry.ts` e `server/permissions/registry.test.ts`
- `server/permissions/http.ts` e `server/permissions/http.test.ts`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/SessionRepository.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ReadingController.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/MessageController.kt`
- `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/PermissionSheet.kt`
- `android/shared/src/androidHostTest/kotlin/br/com/xlinx/habblaud/MessageSendTest.kt`
- `plans/README.md` (só a linha do 208)

**Out of scope**:
- Persistência em disco das chaves de idempotência (cache em memória com TTL de 10 min cobre quedas de rede sem vazar estado entre reinícios).
- Reenvio automático offline em background (outbox completa) — este plano fornece o primitivo seguro e permite retry na própria UI.
- `zaplaud-rs/` (bloqueado).

## Git workflow

- Único checkout `~/Desenvolvimento/agentes/habblaud`, único branch `main`. Proibido: branch, worktree, `git stash`, `push --force`, `reset --hard`.
- Conferir `git status --short` antes de começar.
- Commit sugerido: `feat(api,zaplaud): idempotencia opcional via clientRequestId em mensagens e permissoes`

## Steps

### Step 1: Anunciar `idempotency: true` em `GET /api/access`

1. Localize `AccessInfo` (`shared/types.ts`) e adicione `idempotency?: boolean;`.
2. Em `server/http/app.ts:581`, inclua `idempotency: true` no objeto retornado por `GET /api/access`.

**Verify**: `npm run typecheck` → exit 0.

### Step 2: Deduplicação limitada por `clientRequestId` em `MessageRegistry`

Em `server/messages/registry.ts`:
1. Crie um pequeno cache em memória (`private readonly byRequestId = new Map<string, { message: OutboxMessage; at: number }>()`, TTL `10 * 60_000` ms, limite `500` entradas removendo a mais antiga ao exceder e expirando em `tick()`).
2. Aceite campo opcional `clientRequestId` (string com `1..64` chars, regex `/^[A-Za-z0-9_-]{1,64}$/`). Se presente e encontrado em `byRequestId` (ainda dentro do TTL e do mesmo `agentId` + `sessionId`), retorne `{ message: entry.message }` sem enfileirar novamente.
3. Se for novo, grave no `byRequestId` após criar `OutboxMessage` (evitando gravar em erros 400/404/409/429).

**Verify**: `npx vitest run server/messages/registry.test.ts server/messages/http.test.ts` → todos passam.

### Step 3: Deduplicação limitada por `clientRequestId` em `PermissionRegistry`

Em `server/permissions/registry.ts` e `server/permissions/http.ts`:
1. Aceite `clientRequestId?: string` opcional no body de `POST /api/permissions/:id/decision` (mesma regex `/^[A-Za-z0-9_-]{1,64}$/`).
2. Mantenha `private readonly decidedByRequest = new Map<string, { id: string; at: number }>()` (TTL 10 min, máximo 500 entradas, limpo em `tick()`).
3. Quando `decide(id, d, clientRequestId)` encontrar `clientRequestId` já registrado para o mesmo `id`, retorne `'ok'` (idempotente `200 { ok: true }`) em vez de `'conflict'` (`409`).
4. Registre em `decidedByRequest` somente quando o resultado for `'ok'`.

**Verify**: `npx vitest run server/permissions/registry.test.ts server/permissions/http.test.ts` → todos passam.

### Step 4: Enviar `clientRequestId` no cliente Kotlin quando o servidor anunciar suporte

1. Em `SessionRepository.kt` e `ReadingController.kt`: leia `idempotency = access.flag("idempotency")` e exponha em `ReadingState`.
2. Em `MessageController.kt`:
   - Gere um `clientRequestId` estável (ex.: `uuid()` multiplataforma — confira se `kotlin.uuid.Uuid` está disponível no Kotlin do repo ou gere com `Random` em hex 16 bytes) por `(key, draft.revision)` e reutilize enquanto o usuário reenviar o mesmo rascunho ambíguo.
   - Quando `idempotencySupported` for `true`, inclua `"clientRequestId"` no body de `POST /api/messages` e permita retentativa direta sem diálogo de duplicação para erros de rede antes de confirmação.
   - Quando `idempotencySupported` for `false` (servidor antigo), **não** envie o campo e preserve exatamente o fluxo atual de confirmação manual.
3. Em `PermissionSheet.kt`:
   - Gere um `clientRequestId` estável por sessão de tentativa de decisão (`remember(id) { mutableStateOf<String?>(null) }`, criado no primeiro clique de `decide()`).
   - Quando `idempotencySupported` for `true` (passado como parâmetro com default `false`), envie `"clientRequestId"` em `POST $path/decision` e, em caso de erro de rede/`ambiguous`, permita clicar novamente no mesmo botão para reenviar de forma idempotente (mantendo também o botão "Conferir status" do Plano 206).

**Verify**: `android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` → BUILD SUCCESSFUL.

### Step 5: Testes (servidor + Kotlin)

1. `server/messages/registry.test.ts` / `http.test.ts`:
   - Reenvio com mesmo `clientRequestId` retorna a mesma `OutboxMessage` sem duplicar na fila.
   - Após TTL ou limite de 500 entradas, chave antiga é descartada.
   - `clientRequestId` inválido é ignorado ou rejeitado com `400` conforme contrato definido.
2. `server/permissions/registry.test.ts` / `http.test.ts`:
   - Reenvio com mesmo `clientRequestId` para o mesmo `id` retorna `200 { ok: true }` (em vez de `409`).
   - Reenvio com `clientRequestId` **diferente** continua retornando `409`.
3. `MessageSendTest.kt`:
   - Com `idempotency = true`, segundo envio do mesmo rascunho após erro de rede envia o mesmo `clientRequestId`.
   - Com `idempotency = false`, não envia `clientRequestId` e mantém confirmação manual.

**Verify**: `npm run typecheck && npx vitest run server/messages/ server/permissions/ && android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` → exit 0.

## Test plan

- Cobertura detalhada no Step 5.

## Done criteria

- [ ] `GET /api/access` anuncia `idempotency: true`
- [ ] `MessageRegistry` e `PermissionRegistry` deduplicam por `clientRequestId` com TTL de 10 min e teto de 500 entradas
- [ ] `MessageController` e `PermissionSheet` enviam `clientRequestId` só quando o servidor anuncia `idempotency: true`
- [ ] `npm run typecheck && npm test && android/gradlew -p android :shared:testAndroidHostTest :shared:jvmTest` passam
- [ ] Apenas arquivos do `Scope` alterados (`git status --short`)
- [ ] Linha do 208 atualizada em `plans/README.md`

## STOP conditions

- Se `server/messages/registry.ts` já rejeitar propriedades extras desconhecidas em `send()` de forma que impeça compatibilidade retroativa.
- Se `byRequestId` ou `decidedByRequest` puder devolver resultado de uma sessão/agente diferente da que pediu.
- Duas falhas seguidas na verificação do mesmo passo.

## Maintenance notes

- Este plano destrava, no futuro, uma fila persistida offline (outbox) no Zaplaud sem risco de duplicar comandos.
- Ao mudar `MessageRegistry.send()`, preserve o limite `MAX_OPEN` apenas para mensagens realmente novas (reenvio idempotente não conta como mensagem nova).
