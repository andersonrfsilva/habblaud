# Plan 204: Desacoplar throttle do `Hub.current()` e tornar `TranscriptSource.load()` assíncrono sem reset em troca de título OMP

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 204 em `plans/README.md`.
>
> **Drift check (rode primeiro)**:
> `git -C ~/Desenvolvimento/agentes/habblaud diff --stat e5dc8fad..HEAD -- server/http/sse.ts server/http/sse.test.ts server/http/terminal.ts server/http/terminal.test.ts server/sources/tail.ts`
> Se mudou (inclusive após o Plano 203), compare com "Current state"; divergência = STOP.

## Status

- **Priority**: P2
- **Effort**: M
- **Risk**: MED
- **Depends on**: `plans/203-servidor-sse-presenca-permissoes-resiliencia.md`
- **Category**: perf
- **Planned at**: commit `e5dc8fad`, 2026-12-24
- **Achados cobertos**: #16 (`Hub.current()` furando throttle de 200 ms e leituras síncronas de 4 MiB / reset em troca de título OMP).

## Why this matters

Em links móveis lentos, rajadas de reconexão e polls internos amplificam a saturação do event loop do Node:
1. `Hub.current()` chama `this.flush()`, cancelando o timer de throttle de 200 ms e disparando snapshots para todos os clientes SSE toda vez que `DayStatsService` (1 s) ou `GET /api/mod/summary` (5 s por sessão) chamam `current()`.
2. `TranscriptSource.load()` faz leituras síncronas de até 4 MiB (`openSync`/`fstatSync`/`readSync` em `FileTail`) no event loop a cada reconexão de terminal. Isso trava pings SSE e respostas de `/api/mod/inbox` (disparando o timeout de 2 s da extensão OMP e o backoff de 30 s).
3. Quando o OMP reescreve o título da sessão na linha 1 do JSONL, `FileTail.replaced()` detecta mudança em `HEAD_BYTES` e dispara `reset: true`, forçando releitura completa e reenvio de 500 entradas `event: init` pela rede lenta.

## Current state

- `server/http/sse.ts:206-209, 246-249`:
```ts
  /** Fecha a revisão agora e transmite o que houver. Devolve o snapshot atual. */
  flush(): OfficeSnapshot {
    if (this.timer) clearTimeout(this.timer);
    this.timer = null;
    this.lastFlush = Date.now();
```
```ts
  /** Snapshot atual (depois de transmitir o que estiver pendente), com `serverTime` de agora. */
  current(): OfficeSnapshot {
    return { ...this.flush(), serverTime: Date.now() };
  }
```
  Chamado por `DayStatsService` (`server/index.ts:268`) e `GET /api/mod/summary` (`server/http/app.ts:601`).
- `server/http/terminal.ts:119-162` — `TranscriptSource.load()` chama `this.tail.seekTail(this.o.initTailBytes)` (4 MiB) e `this.tail.read()` de forma síncrona; `poll()` chama `this.load()` novamente quando `r.reset` é `true`.
- `server/sources/tail.ts:212-219` — `replaced()` retorna `true` quando `mtimeMs` mudou e os primeiros `HEAD_BYTES` diferem da leitura anterior:
```ts
  private replaced(fd: number, st: { ino: number; birthtimeMs: number; mtimeMs: number }): boolean {
    if (this.ino === undefined) return false;
    if (st.ino !== this.ino) return true;
    const born = this.birthtimeMs > 0 && st.birthtimeMs > 0 && this.birthtimeMs !== st.birthtimeMs;
    const written = st.mtimeMs !== this.mtimeMs;
    if (!born && !written) return false;
    return !!this.head && !readHead(fd, this.head.length).equals(this.head);
  }
```

## Commands you will need

| Purpose | Command (na raiz do repo) | Expected on success |
|---|---|---|
| Testes focados | `npx vitest run server/http/sse.test.ts server/http/terminal.test.ts server/sources/tail.test.ts` (se `tail.test.ts` existir; senão omitir) | todos passam |
| Typecheck | `npm run typecheck` | exit 0 |
| Suíte Node | `npm test` | exit 0 |

## Scope

**In scope**:
- `server/http/sse.ts`
- `server/http/sse.test.ts`
- `server/http/terminal.ts`
- `server/http/terminal.test.ts`
- `server/sources/tail.ts`
- `plans/README.md` (só a linha do 204)

**Out of scope**:
- `server/sources/omp/source.ts` (leituras de catálogo/sessão no startup).
- Alteração no formato da linha 1 do JSONL no repositório `oss/oh-my-pi`.
- `shared/world/`, `server/world/`, `zaplaud-rs/`.

## Git workflow

- Único checkout `~/Desenvolvimento/agentes/habblaud`, único branch `main`. Proibido: branch, worktree, `git stash`, `push --force`, `reset --hard`.
- Conferir `git status --short` antes de começar.
- Commit sugerido: `perf(server): respeita throttle em Hub.current e carrega FileTail sem bloquear event loop`

## Steps

### Step 1: Evitar que `Hub.current()` fure o throttle de `this.throttleMs`

Em `server/http/sse.ts`:
1. Separe o commit do escritório da transmissão imediata aos clientes SSE, ou verifique `const elapsed = Date.now() - this.lastFlush;` dentro de `current()`:
   - Se `elapsed < this.throttleMs` e há um `this.timer` pendente, retorne o último snapshot conhecido com `serverTime: Date.now()` sem cancelar o timer nem chamar `writeAll()`.
   - Ou, mais limpo: mantenha `private lastSnapshot: OfficeSnapshot | null = null;` atualizado em `flush()` e, em `current()`, só chame `this.flush()` quando `!this.lastSnapshot || Date.now() - this.lastFlush >= this.throttleMs`; caso contrário, garanta `this.schedule()` se dirty e retorne `{ ...this.lastSnapshot, serverTime: Date.now() }`.
2. Atenção: no `attach()` inicial (`:168`), pode continuar usando `this.current()` — se o snapshot anterior tiver menos de 200 ms, o cliente recém-conectado ainda recebe o snapshot atual e recebe o próximo commit quando o timer de ≤200 ms disparar.

**Verify**: `npx vitest run server/http/sse.test.ts` → todos passam.

### Step 2: Detectar reescrita de título só na linha 1 em `FileTail` (sem `reset` completo)

Em `server/sources/tail.ts`:
1. Quando `st.ino === this.ino` e `st.size >= this.offset` e `this.head` difere do novo cabeçalho:
   - Leia até o primeiro `\n` (se houver) no arquivo atual e no `this.head` antigo.
   - Se o trecho após o primeiro `\n` (dentro da janela já comparada em `this.head`) for idêntico byte-a-byte **e** o deslocamento da primeira quebra de linha não mudou (rewrite in-place de largura fixa) — ou, opcionalmente, se ambos começarem com JSON de cabeçalho de sessão (`"type":"session"`) e `st.size >= this.size` com mesma amostra de bytes no `offset` anterior — atualize `this.head` sem marcar `reset = true`.
   - Caso contrário (truncamento, inode diferente, `/clear`, bytes após a linha 1 diferentes), mantenha `reset = true`.
2. Adicione comentário conciso explicando que evita reenvio de 500 entradas `init` quando o OMP reescreve apenas o título da sessão na linha 1.

**Verify**: `npm run typecheck && npx vitest run server/http/terminal.test.ts` → exit 0, todos passam.

### Step 3: Tornar `TranscriptSource.load()` assíncrono em blocos (yielding ao event loop)

Em `server/sources/tail.ts` e `server/http/terminal.ts`:
1. Adicione `async seekTailAsync(maxBytes: number): Promise<number>` e `async readAsync(): Promise<TailRead>` em `FileTail` usando `node:fs/promises` (`open`, `stat`, `read`, `close`), reutilizando o mesmo buffer/linha-pendente de `FileTail` para não duplicar lógica de parse de linhas.
2. Em `TranscriptSource`, adicione `async loadAsync(): Promise<TerminalInit>` que usa `seekTailAsync` e `readAsync`, cedendo ao event loop (`await setImmediate()` ou próprio I/O assíncrono) entre blocos.
3. Em `TerminalStreams.serve()` (`:308-338`), verifique `if (source.loadAsync) init = await source.loadAsync(); else init = source.load();` e cheque `if (res.destroyed || req.destroyed) return;` após o `await` antes de registrar o stream em `this.streams` (evitando vazar stream se o cliente desistiu durante a leitura).
4. Mantenha `load()` síncrono intacto para `DemoSource` e compatibilidade com testes síncronos existentes.

**Verify**: `npm run typecheck && npx vitest run server/http/terminal.test.ts` → exit 0, todos passam.

### Step 4: Testes

1. Em `server/http/sse.test.ts`: teste que chamadas repetidas a `hub.current()` dentro da janela de `throttleMs` não cancelam o timer nem disparam transmissões extras aos clientes SSE.
2. Em `server/http/terminal.test.ts`:
   - Teste que reescrever o título na linha 1 de um JSONL (mesmo inode, bytes após linha 1 idênticos) não dispara um novo `event: init`.
   - Teste que truncar ou trocar o conteúdo após a linha 1 continua disparando `event: init` com `reset`.
   - Teste que `loadAsync()` produz exatamente o mesmo `TerminalInit` que `load()` em arquivos maiores que `initTailBytes` e não registra stream se o cliente fechar `res` durante o carregamento.

**Verify**: `npm run typecheck && npx vitest run server/http/sse.test.ts server/http/terminal.test.ts` → exit 0, todos passam.

## Test plan

- Cobertura listada no Step 4, modelada nos testes existentes de `server/http/sse.test.ts` e `server/http/terminal.test.ts`.
- Gate completo: `npm run typecheck && npm test` → exit 0.

## Done criteria

- [ ] `Hub.current()` não fura o throttle de `throttleMs`
- [ ] Reescrita in-place da linha 1 em `FileTail` não dispara `reset` nem novo `event: init`
- [ ] `TerminalStreams.serve()` usa `loadAsync()` quando disponível e checa `res.destroyed` após `await`
- [ ] `npm run typecheck && npm test` exits 0
- [ ] Apenas arquivos do `Scope` alterados (`git status --short`)
- [ ] Linha do 204 atualizada em `plans/README.md`

## STOP conditions

- Algum teste em `server/http/sse.test.ts` ou `server/http/app.test.ts` depender de `hub.current()` forçar broadcast síncrono imediato (ex.: mudança de agente esperada sem avançar timer). Nesse caso, pare e avalie se `flush()` direto deve ser mantido apenas nesse chamador.
- Risco detectado de perder um `/clear` real ao ignorar mudança na linha 1 — se a heurística não for 100% segura para mudança no offset da linha 1, mantenha o bypass estritamente para rewrite de mesma largura ou mesma assinatura pós-`\n`.
- Duas falhas seguidas na verificação do mesmo passo.

## Maintenance notes

- Em `TerminalStreams.serve()`, como há um `await` antes de `this.streams.add(s)`, proteja também o contador de concorrência (`this.streams.size + this.loading >= this.maxStreams`) para que 9 requisições simultâneas não ultrapassem `MAX_STREAMS = 8` enquanto aguardam `loadAsync()`.
- Se `OmpSource.load()` (`server/sources/omp/source.ts:649-654`) continuar causando picos de event loop em transcripts muito grandes, trate-o em plano próprio.
