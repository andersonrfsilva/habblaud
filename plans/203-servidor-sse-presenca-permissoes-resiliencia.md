# Plan 203: Servidor SSE resiliente — `PRESENCE_MS`, graça de permissões, `keepAliveTimeout`, backpressure e logs

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 203 em `plans/README.md`.
>
> **Drift check (rode primeiro)**:
> `git -C ~/Desenvolvimento/agentes/habblaud diff --stat e5dc8fad..HEAD -- server/messages/registry.ts server/messages/registry.test.ts server/permissions/registry.ts server/permissions/registry.test.ts server/index.ts server/http/remote.ts server/http/sse.ts server/http/sse.test.ts server/http/terminal.ts server/http/terminal.test.ts`
> Se mudou, compare com "Current state"; divergência = STOP.

## Status

- **Priority**: P1
- **Effort**: M
- **Risk**: LOW
- **Depends on**: none
- **Category**: bug
- **Planned at**: commit `e5dc8fad`, 2026-12-24
- **Achados cobertos**: #3 (`PRESENCE_MS`/ack), #5 (TCP keepalive / sockets meio-abertos / `MAX_STREAMS`), #6 (`keepAliveTimeout`/`headersTimeout`), #9 (backpressure coalescing e deduplicação de `readerSnapshot`), #12 (graça `offline` em `PermissionRegistry`), #17 (testes de servidor), #18 (logs de evicção e 429).

## Why this matters

Em internet lenta ou móvel, cinco falhas no servidor Habblaud amplificam os sintomas do Zaplaud:
1. O `PRESENCE_MS` de 10 s expira `canMessage` se um único poll da extensão OMP/Command Code (a cada 5 s, timeout de 2 s) atrasar ou falhar — derrubando a caixa de texto por ~27 s até o fim do backoff de 30 s da extensão.
2. O `PermissionRegistry.tick()` remove ask cards (`gone`) em 500 ms se o agente piscar `offline`, ignorando o `OFFLINE_GRACE_MS = 20_000` do `Office`.
3. O Node deixa `keepAliveTimeout` no padrão de 5 s, causando `EOFException`/502 quando proxies (Traefik) ou o pool HTTP reutilizam conexão ociosa.
4. Streams SSE não ativam TCP keepalive nem limitam drenagem: 8 reconexões móveis sem FIN/RST saturam `MAX_STREAMS = 8` com HTTP 429 por até 15–30 min, sem nenhum log no servidor.
5. O `Hub` e o `TerminalStreams` ignoram o retorno `false` de `res.write()`/`z.write()`, empilhando snapshots inteiros atrás dos `: ping\n\n` até bater 8 MiB e derrubar o cliente.

Corrigir o lado servidor primeiro estabiliza o protocolo para todos os clientes (web, Android, iPad e desktop).

## Current state

- `server/messages/registry.ts:34-35` — `PRESENCE_MS = 10_000`:
```ts
/** Sessão que perguntou pela caixa de entrada há até este tempo: recebe mensagens (canMessage). */
export const PRESENCE_MS = 10_000;
```
- `server/messages/registry.ts:581-593` — `ack()` não atualiza `this.seen` (diferente de `codexAck` em `:636`, que faz `this.bridgeAt = now`):
```ts
  ack(raw: unknown): void {
    const r = rec(raw);
    const session = shortStr(r?.session, ID_MAX);
    if (!r || !session || !Array.isArray(r.results)) throw new InvalidRequest('esperado {session, results: [{id, ok, error?}]}');
    const now = this.now();
    for (const x of ackResults(r)) {
      const e = this.messages.get(x.id);
      if (!e || e.demo || e.codex || e.zeroclaw || e.session !== session) continue;
      if (e.msg.status !== 'sent' && !(e.msg.status === 'failed' && e.late)) continue;
      if (x.ok) this.finish(e, 'delivered', now);
      else this.fail(e, now, x.error ?? ERR_REFUSED);
    }
  }
```
- `server/messages/registry.ts:673-678` — expiração de presença a cada 500 ms:
```ts
    for (const [agentId, at] of this.seen) {
      if (now - at < this.presenceMs && present(this.opts.office.get(agentId))) continue;
      this.seen.delete(agentId);
      this.opts.office.markDirty();
    }
```
- `server/permissions/registry.ts:579-583` — libera com `'gone'` assim que `present()` retorna `false` (incluindo `status === 'offline'`), mesmo com `OFFLINE_GRACE_MS = 20_000` em `server/model/office.ts:43`:
```ts
      if (now >= p.info.expiresAt + EXPIRY_GRACE_MS) this.release(p, 'expired');
      else if (!p.waiters.size && now - p.idleSince >= this.orphanMs) this.release(p, 'orphan');
      else if (!present(this.opts.office.get(p.agentId))) this.release(p, 'gone');
```
- `server/index.ts:577` e `server/http/remote.ts:737,744` — servidores `http.createServer()` / `https.createServer()` sem `keepAliveTimeout` nem `headersTimeout`.
- `server/http/sse.ts:164-169` — `attach()` chama `req.socket.setTimeout(0)` e `req.socket.setNoDelay(true)`, sem `setKeepAlive`.
- `server/http/sse.ts:218-227` — `flush()` envia `readerSnapshot(r.snapshot)` sem deduplicação (diferente de `alerts`, que compara com `this.lastAlertSnapshot`):
```ts
    if (r.changed) {
      if (this.clients.size > this.alerts.size + this.readers.size) this.writeAll(frame('snapshot', r.snapshot), 'full');
      if (this.readers.size) this.writeAll(readerSnapshot(r.snapshot), 'reader');
      if (this.alerts.size) {
        const alerts = alertSnapshot(r.snapshot);
        if (alerts !== this.lastAlertSnapshot) {
          this.lastAlertSnapshot = alerts;
          this.writeAll(alerts, 'alerts');
        }
      }
```
- `server/http/sse.ts:274-320` — `writeAll()` e `openSse()` ignoram retorno `false` de `res.write()`/`z.write()`, e descartam clientes acima de `MAX_BUFFERED` (8 MiB) sem logar.
- `server/http/terminal.ts:308-331,382-391` — `serve()` retorna 429 silenciosamente em `this.streams.size >= this.maxStreams` (`MAX_STREAMS = 8`), chama `req.socket.setTimeout(0)` sem `setKeepAlive`, e `write()` descarta acima de `MAX_BUFFERED` sem logar.
- Convenção de logs: `log.warnOnce(chave, mensagem)` em `server/log.ts`, com textos visíveis via `tr(...)`.

## Commands you will need

| Purpose | Command (na raiz do repo) | Expected on success |
|---|---|---|
| Testes focados | `npx vitest run server/http/sse.test.ts server/http/terminal.test.ts server/messages/registry.test.ts server/permissions/registry.test.ts` | todos passam |
| Typecheck | `npm run typecheck` | exit 0 |
| Traduções | `npm run i18n:check` | exit 0 |
| Suíte Node | `npm test` | exit 0 |

## Scope

**In scope**:
- `server/messages/registry.ts`
- `server/messages/registry.test.ts`
- `server/permissions/registry.ts`
- `server/permissions/registry.test.ts`
- `server/index.ts`
- `server/http/remote.ts`
- `server/http/sse.ts`
- `server/http/sse.test.ts`
- `server/http/terminal.ts`
- `server/http/terminal.test.ts`
- `plans/README.md` (só a linha do 203)

**Out of scope**:
- `server/http/sse.ts` `Hub.current()` throttle (fica no Plano 204).
- `server/sources/tail.ts` e `TranscriptSource.load()` assíncrono (ficam no Plano 204).
- `mod/habblaud-omp/habblaud.ts` e `mod/habblaud-commandcode/habblaud.ts` (não exigem mudança para este plano; o aumento de `PRESENCE_MS` para `30_000` absorve um poll perdido e o backoff).
- `shared/world/`, `server/world/`, `zaplaud-rs/` (proibidos).
- Deploy em produção (`deploy/podman/deploy.sh`) — exige autorização expressa do dono.

## Git workflow

- Único checkout `~/Desenvolvimento/agentes/habblaud`, único branch `main`. Proibido: branch, worktree, `git stash`, `push --force`, `reset --hard`.
- Conferir `git status --short` antes de começar; não tocar arquivos sujos de outros agentes.
- Commit sugerido (apenas os arquivos em escopo):
  `fix(server): resiliencia SSE, keepAlive, PRESENCE_MS e graca de permissoes`

## Steps

### Step 1: Aumentar `PRESENCE_MS` e renovar presença em `ack()`

Em `server/messages/registry.ts`:
1. Altere `export const PRESENCE_MS = 10_000;` (`:35`) para `export const PRESENCE_MS = 30_000;` (mantendo `this.presenceMs = opts.presenceMs ?? PRESENCE_MS` se existir).
2. Em `ack()` (`:581-593`), após confirmar que `e` é válido e pertence à `session`, renove a presença do agente:
   ```ts
   const agent = this.opts.office.get(e.msg.agentId);
   if (present(agent)) {
     const was = this.seen.has(e.msg.agentId);
     this.seen.set(e.msg.agentId, now);
     if (!was) this.opts.office.markDirty();
   }
   ```
   Espelhe o comportamento de `codexAck` (`:636`) sem ressuscitar agentes que já saíram do escritório.

**Verify**: `npx vitest run server/messages/registry.test.ts` → todos passam.

### Step 2: Respeitar janela de graça `offline` em `PermissionRegistry.tick()`

Em `server/permissions/registry.ts`:
1. Em `tick()` (`:581`), em vez de `!present(this.opts.office.get(p.agentId))`, libere com `'gone'` apenas quando o agente não existir mais no escritório ou estiver com `status === 'done'`:
   ```ts
   const agent = this.opts.office.get(p.agentId);
   if (!agent || agent.status === 'done') this.release(p, 'gone');
   ```
   Mantenha `ORPHAN_MS` (`:580`) e `EXPIRY_GRACE_MS` (`:579`) intactos para liberar hooks que realmente morreram.
2. Revise os testes em `server/permissions/registry.test.ts` que verificam `'gone'`: se algum esperar `'gone'` imediato em `status === 'offline'`, ajuste para `status === 'done'` ou remoção do agente, e adicione teste provando que `offline` transitório preserva o pedido até o agente voltar ou expirar como órfão.

**Verify**: `npx vitest run server/permissions/registry.test.ts` → todos passam.

### Step 3: Configurar `keepAliveTimeout` e `headersTimeout` nos listeners HTTP/HTTPS

1. Em `server/index.ts`, logo após `const server = http.createServer();` (`:577`):
   ```ts
   server.keepAliveTimeout = 65_000;
   server.headersTimeout = 70_000;
   ```
2. Em `server/http/remote.ts`, logo após criar `plain` (`:737`) e `secure` (`:744`):
   ```ts
   plain.keepAliveTimeout = 65_000;
   plain.headersTimeout = 70_000;
   ```
   e igualmente para `secure`.

**Verify**: `npm run typecheck && npx vitest run server/http/remote.test.ts` → exit 0, todos passam.

### Step 4: TCP keepalive, deduplicação de `readerSnapshot`, coalescência de backpressure e logs em `server/http/sse.ts`

1. Em `Hub.attach()` (`:164-166`), adicione `req.socket?.setKeepAlive?.(true, 15_000);` (com optional chaining para compatibilidade com mocks de teste).
2. Adicione `private lastReaderSnapshot = '';` no `Hub`. Em `flush()` (`:220`), compare o payload serializado de `readerSnapshot(r.snapshot)` sem campos voláteis (`rev`/`serverTime`) — ou armazene a string substantiva — e só chame `writeAll(..., 'reader')` quando houver mudança real (e também atualize `lastReaderSnapshot` em `attach()` para `view === 'reader' | 'desktop'`).
   Nota: use regex ou helper simples sobre o objeto projetado antes de `JSON.stringify` para não retransmitir `reader` quando só campos removidos por `readerSnapshot` (`models`, `modelPrices`, `nonZdrModels`, `modelIntelligence`) mudarem.
3. Em `openSse()` (`:300-320`):
   - Logue evicção por `MAX_BUFFERED` e erros do zlib com `log.warnOnce('sse-gzip-drop', ...)` / `log.warnOnce('sse-gzip-err', ...)`, usando `tr(...)` ou texto em PT conforme o padrão de `server/http/sse.ts` (note que `log.warnOnce` aceita `tr(...)`).
   - Retorne uma função de escrita ou objeto que exponha coalescência: quando `res.write(chunk)` ou `z.write(chunk)` retornar `false` (backpressure), guarde apenas o **último** evento `snapshot` pendente por cliente e envie-o no evento `'drain'` de `res`/`z` em vez de empilhar snapshots obsoletos antes dos `: ping\n\n`.
4. Em `Hub.writeAll()` (`:274-289`), logue evicção por `res.writableLength > MAX_BUFFERED` com `log.warnOnce('sse-max-buffered', ...)`.

**Verify**: `npm run typecheck && npx vitest run server/http/sse.test.ts` → exit 0, todos passam.

### Step 5: TCP keepalive, logs de 429/evicção e proteção de drenagem em `server/http/terminal.ts`

1. Em `TerminalStreams.serve()` (`:308-331`):
   - Antes de retornar `429` em `this.streams.size >= this.maxStreams`, registre `log.warnOnce('terminal-max-streams', tr('Terminal SSE: limite de {0} streams atingido (429).', [this.maxStreams]))`.
   - Ative `req.socket?.setKeepAlive?.(true, 15_000);` após `setNoDelay(true)`.
2. Em `TerminalStreams.write()` (`:382-391`), ao desconectar por `MAX_BUFFERED`, registre `log.warnOnce('terminal-max-buffered', tr('Terminal SSE: cliente lento desconectado por excesso de buffer.', []))`.
3. Para evitar que sockets meio-abertos segurem vagas de `MAX_STREAMS = 8`:
   - Rastreie `drainingSince?: number` por `Stream` e coalesce frames `live_text` (mesmo `streamId`) enquanto o stream aguarda `'drain'`.
   - No ciclo do `pinger` (a cada `this.pingMs`), se `s.drainingSince !== undefined && Date.now() - s.drainingSince >= 45_000`, desconecte o stream com `this.drop(s); s.res.destroy();` e `log.warnOnce('terminal-drain-stall', ...)`.

**Verify**: `npm run typecheck && npx vitest run server/http/terminal.test.ts` → exit 0, todos passam.

### Step 6: Adicionar testes automatizados no servidor

1. Em `server/http/sse.test.ts`:
   - Teste `openSse` com `Accept-Encoding: gzip` validando entrega descompactada de frames.
   - Teste evicção `MAX_BUFFERED` em stream simples (`res.writableLength > MAX_BUFFERED`) e comprimido (`z.writableLength > MAX_BUFFERED`).
   - Teste coalescência de snapshots `reader` durante backpressure (`write()` retornando `false` seguido de `'drain'`), garantindo que apenas o snapshot mais recente é descarregado e não se empilha atrás do ping.
   - Teste deduplicação de `readerSnapshot` quando só campos descartados pela visão `reader` mudam.
2. Em `server/http/terminal.test.ts`:
   - Teste evicção por `MAX_BUFFERED` e por stall de drenagem (`drainingSince` > 45 s).
   - Teste rejeição 429 ao atingir `MAX_STREAMS`.
3. Em `server/messages/registry.test.ts`:
   - Teste que `PRESENCE_MS` é `30_000` e que `ack()` renova `this.seen` para agente presente (evitando perda de `canMessage` após 10 s).
4. Em `server/permissions/registry.test.ts`:
   - Teste que `status === 'offline'` não libera o pedido com `'gone'` imediatamente, mas `status === 'done'` ou remoção do agente libera.

**Verify**: `npx vitest run server/http/sse.test.ts server/http/terminal.test.ts server/messages/registry.test.ts server/permissions/registry.test.ts` → exit 0, todos os novos testes passam.

## Test plan

- **Novos testes**: listados no Step 6, seguindo os padrões existentes com Vitest e fake timers/mocks `EventEmitter` já usados em `server/http/sse.test.ts`, `server/http/terminal.test.ts`, `server/messages/registry.test.ts` e `server/permissions/registry.test.ts`.
- **Verificação final**: `npm run typecheck && npm run i18n:check && npm test` → exit 0.

## Done criteria

- [ ] `server/messages/registry.ts` usa `PRESENCE_MS = 30_000` e `ack()` renova `this.seen`
- [ ] `server/permissions/registry.ts` não libera `'gone'` em `status === 'offline'`
- [ ] `server/index.ts` e `server/http/remote.ts` configuram `keepAliveTimeout = 65_000` e `headersTimeout = 70_000`
- [ ] `server/http/sse.ts` e `server/http/terminal.ts` ativam `setKeepAlive(true, 15_000)`, fazem coalescência de backpressure e registram `log.warnOnce` em evicções/429
- [ ] `npm run typecheck && npm run i18n:check && npm test` sai com código 0
- [ ] Nenhum arquivo fora do escopo foi alterado (`git status --short`)
- [ ] Linha do 203 atualizada em `plans/README.md`

## STOP conditions

- Algum teste existente exigir `PRESENCE_MS === 10_000` como contrato de segurança/produto documentado — pare e relate antes de alterar a asserção.
- `openSse` quebrar a interface de algum chamador fora de `server/http/sse.ts` e `server/http/terminal.ts`.
- Duas falhas seguidas no mesmo passo de verificação após tentativa razoável de correção.
- Necessidade de mexer em arquivos fora do `Scope`.

## Maintenance notes

- O `keepAliveTimeout` do servidor (65 s) foi alinhado com o `ConnectionPool(8, 30, SECONDS)` planejado no Plano 205 (cliente Kotlin). Se reduzir o servidor abaixo de 35 s, revisite o pool do cliente.
- Se `server/http/sse.ts` ganhar novos tipos de evento SSE idempotentes (além de `snapshot`), adicione-os à regra de coalescência de backpressure.
- O throttle de `Hub.current()` e o `FileTail` assíncrono foram propositalmente separados no Plano 204 para manter este diff pequeno e seguro.
