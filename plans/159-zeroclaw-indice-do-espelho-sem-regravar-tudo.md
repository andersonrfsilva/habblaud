# Plano 159: ZeroClaw: o índice do espelho só vai ao disco quando muda, e no máximo uma vez por segundo

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. O revisor cuida de
> `plans/README.md`.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat c8fd8c83..HEAD -- server/sources/zeroclaw/mirror.ts server/sources/zeroclaw/mirror.test.ts server/sources/zeroclaw/history.ts server/sources/zeroclaw/history.test.ts server/index.ts`
> Este plano **depende do 158**, então mudanças esperadas e aceitáveis são: em `mirror.ts`, o construtor (quarentena
> `.corrupt-*`, `renameSync` no import) e o `catch` dentro do laço de `read()` (linha inválida no meio é pulada com
> `'Registro inválido ignorado no espelho ZeroClaw'`); em `mirror.test.ts`, os testes `'índice ilegível vai para
> .corrupt-*…'` e `'registro inválido no meio é pulado…'`; em `server/index.ts`, só a opção
> `receiptsFile: join(config.dataDir, 'messages.json')` nas opções do `new MessageRegistry(...)` (plano 160, perto
> da linha 372); `function shutdown` e a lista `steps` continuam iguais. Qualquer outra diferença nos trechos de
> "Estado atual" é PARADA. Se `git log --oneline producao | grep -i "corrupt"` não mostrar o plano 158 mesclado, PARE:
> execute o 158 primeiro.

## Status

- **Prioridade**: P2 · **Esforço**: M · **Risco**: MED (troca gravação imediata por gravação adiada de parte do
  índice; há uma corrida entre gravação e atualização em memória que o plano trata explicitamente)
- **Depende de**: 158 (os dois editam `server/sources/zeroclaw/mirror.ts`) · **Categoria**: perf
- **Planejado em**: commit `c8fd8c83`, 2026-11-26 (auditoria de lançamento comercial)

## Por que importa

O índice `zeroclaw/sessions.json` guarda os metadados de **todas** as conversas ZeroClaw conhecidas. Hoje ele é
serializado inteiro e regravado (arquivo temporário + `rename`) em três situações frequentes:

- a cada linha nova de qualquer conversa (`append` → `touch` → `setMetadata`), ou seja, a cada ferramenta, bloco de
  texto ou fim de turno;
- a cada sessão listada pelo histórico, mesmo sem nada novo: 150 sessões no degrau padrão, até 600 no último
  (`server/sources/history.ts:28-33`);
- e a listagem do histórico roda a cada 30 s por página aberta, porque a lista de entregas da página consulta
  `/api/deliveries` com `POLL_MS = 30_000` (`client/src/ui/deliveries.ts:19`) e `DeliveryIndex` lista o histórico
  (`server/index.ts:295-297`, `sessions: () => history.list()`).

Com algumas centenas de conversas, isso são centenas de regravações de um arquivo que cresce com o uso, a cada 30 s
por aba aberta, mais uma por linha de conversa ativa. Além disso, `history.ts:36` copia o índice inteiro para cada
sessão remota (`mirror.entries().find` dentro de um `map`): custo quadrático. Depois deste plano: `setMetadata` só
grava quando algum campo muda; as datas (`firstAt`/`lastAt`) mudadas por linha nova ficam em memória e vão ao disco
juntas, no máximo uma vez por segundo e ao encerrar o servidor; a busca vira consulta a um `Map`.

## Estado atual

Arquivos:

- `server/sources/zeroclaw/mirror.ts` — espelho JSONL e índice `sessions.json` (este plano: `setMetadata`, `append`,
  `touch`, `bootstrap`, e uma linha em `read()`).
- `server/sources/zeroclaw/history.ts` — histórico ZeroClaw (Recentes).
- `server/index.ts` — criação do espelho (`:215`) e encerramento (`shutdown`, `:704-742`).
- Testes: `server/sources/zeroclaw/mirror.test.ts`, `server/sources/zeroclaw/history.test.ts`.

`setMetadata` (`server/sources/zeroclaw/mirror.ts:76-98`) grava sempre, com tudo:

```ts
  setMetadata(partial: SessionMetadata): Promise<void> {
    this.validateMetadata(partial);
    const operation = this.indexQueue.then(async () => {
      const next = { ...this.metadata.get(partial.sessionId), ...partial };
      const entries = new Map(this.metadata);
      entries.set(next.sessionId, next);
      await mkdir(this.root, { recursive: true });
      const temporary = join(this.root, `sessions.${randomUUID()}.tmp`);
      try {
        await writeFile(temporary, JSON.stringify({ version: 1, sessions: [...entries.values()] }) + '\n', { mode: 0o600 });
        await rename(temporary, join(this.root, 'sessions.json'));
      } catch (error) {
        await unlink(temporary).catch(() => {});
        throw error;
      }
      this.metadata.set(next.sessionId, next);
    });
    this.indexQueue = operation.catch(() => {});
    return operation.catch((error: unknown) => {
      this.report('Falha ao persistir índice de sessões', error);
      throw error;
    });
  }
```

`append` e `touch` (`mirror.ts:353-375`):

```ts
  private async append(sessionId: string, records: RecordLine[]): Promise<void> {
    await mkdir(join(this.root, 'sessions'), { recursive: true });
    const lines = records.map((record) => JSON.stringify(record));
    await appendFile(this.pathOf(sessionId), lines.join('\n') + '\n', { mode: 0o600 });
    const turn = this.turns.get(sessionId)!;
    for (const record of records) if (text(record.uuid)) turn.seen.add(record.uuid);
    await this.touch(sessionId, records);
    for (const line of lines) for (const listener of this.listeners) {
      try { listener(sessionId, line); } catch { this.report('Falha no consumidor de linha ZeroClaw'); }
    }
  }

  private async touch(sessionId: string, records: RecordLine[]): Promise<void> {
    const previous = this.metadata.get(sessionId);
    let firstAt = previous?.firstAt ?? Infinity;
    let lastAt = previous?.lastAt ?? -Infinity;
    for (const record of records) {
      const at = Date.parse(String(record.timestamp));
      firstAt = Math.min(firstAt, at);
      lastAt = Math.max(lastAt, at);
    }
    await this.setMetadata({ sessionId, firstAt, lastAt });
  }
```

`bootstrap` também chama `await this.touch(sessionId, records)` (`mirror.ts:135`). Em `read()`, o bloco que monta o
estado da conversa na primeira leitura (`mirror.ts:331-344`, `if (!this.turns.has(sessionId)) { … for (const record
of records) { … } this.turns.set(sessionId, turn); }`) já percorre todos os registros válidos.

Outros chamadores de `setMetadata` (todos continuam iguais e passam a pular gravação quando nada muda):
`mirror.ts:195` (`session-open`, a cada reconexão), `mirror.ts:379` (`title`), `source.ts:63` (`prepare`, a cada
abertura), `history.ts:59` (por sessão listada), `server/test/android-fixture.ts:220`.

Histórico (`server/sources/zeroclaw/history.ts:33-37` e `:59`):

```ts
    try {
      const remote = await connector.listSessions();
      candidates = remote.filter((s) => isZeroClawSessionId(s.session_id) && ...)
        .map((s): SessionMetadata => ({ ...mirror.entries().find((m) => m.sessionId === s.session_id), sessionId: s.session_id as string, agent: s.agent_alias as string,
          ...(typeof s.name === 'string' ? { name: s.name } : {}), firstAt: dateOf(s.created_at), lastAt: dateOf(s.last_activity) }));
    ...
          await mirror.setMetadata(metadata);
```

`mirror.entries()` (`mirror.ts:72-74`) copia todas as entradas a cada chamada.

Quem lê `firstAt`/`lastAt` do índice: só `history.ts` (`:43-44`, `:57`, `:71`, filtro de idade, ordenação e
`RecentSession`). Com o gateway no ar, a listagem usa as datas do gateway; o índice só decide sozinho quando o gateway
está fora (`history.ts:38-41`, `candidates = mirror.entries()`).

Encerramento (`server/index.ts:704-742`): lista síncrona `steps` (`() => agents.stop()` em `:712`), depois
`server.close(() => process.exit(0))` e `setTimeout(() => process.exit(0), 1_500).unref()`.

### Durabilidade (o que se perde numa queda e por que se recupera)

- **O que continua imediato e aguardado**: a linha da conversa (`appendFile` antes de avisar os ouvintes, como hoje)
  e todo `setMetadata` que muda agente, nome, pasta, personagem, `officeAgentId` ou datas vindas do histórico.
- **O que passa a ser adiado**: só `firstAt`/`lastAt` calculados por `touch` a partir das linhas novas. Ficam em
  memória e vão ao disco em até `INDEX_FLUSH_MS` (1 s), ao encerrar o servidor (passo de `shutdown`), ou junto com a
  próxima gravação de `setMetadata` (que grava o índice inteiro da memória).
- **Numa queda dentro da janela** (`kill -9`, falta de energia, `uncaughtException` — que sai com `process.exit(1)`
  sem passar pelo `shutdown`): o `sessions.json` fica com `lastAt` (e, numa conversa nova, `firstAt`) de até ~1 s
  atrás para as conversas que receberam linhas nessa janela. Nada da conversa se perde: as linhas já estão no
  `.jsonl`, cada uma com `timestamp`.
- **Por que se recupera**: este plano faz `read()` chamar `touch` com todos os registros na **primeira** leitura de
  cada conversa depois de subir (abrir, reabrir, primeiro evento, bootstrap, `load`). `touch` calcula o mínimo e o
  máximo dos `timestamp` do `.jsonl` e corrige o índice (em memória e, adiado, no disco). Até essa leitura, o único
  efeito é a ordem/idade da conversa nos Recentes **com o gateway fora** estar ~1 s atrasada; com o gateway no ar, as
  datas vêm dele. O mesmo caminho refaz as datas de conversas cujo índice o plano 158 pôs em quarentena.
- **Gravação adiada que falha** (disco cheio): é relatada (`'Falha ao persistir índice de sessões'`), a marca de
  "sujo" volta, e a próxima linha agenda nova tentativa. Antes, essa falha fazia o `append` rejeitar **depois** de a
  linha já estar no disco, e os ouvintes não eram avisados; agora o `append` não depende do índice.

## Regras do repositório (valem para este plano)

- Texto visível passa por `tr('texto em PT')` com traduções em `shared/locales/`; confira com
  `npm run i18n:check -- --strict`. Este plano não cria texto visível nem diagnóstico novo.
- Toda mudança visível ganha uma linha em "Não lançado" no `CHANGELOG.md`. Esta mudança não é visível (só menos
  escrita em disco); **não** acrescente linha ao `CHANGELOG.md`.
- Mudança de comportamento num cliente Zaplaud (Kotlin em `android/`, Rust em `zaplaud-rs/`) entra no outro na
  mesma entrega ou vai para `docs/zaplaud-paridade.md`. Este plano é só do servidor; nada a registrar.
- O servidor nunca registra conteúdo de conversa no log.
- Verificação só por compilação e testes de host; nada de emulador, simulador, Xvfb ou aparelho.

## Comandos

| Para quê | Comando | Esperado |
|---|---|---|
| Dependências do worktree | `npm ci` | sai com 0 (sem dependência nova) |
| Tipos | `npm run typecheck` | sai com 0 |
| Testes ZeroClaw | `npx vitest run server/sources/zeroclaw server/messages/zeroclaw.test.ts server/messages/http.test.ts` | todos passam |
| Todos os testes | `npm test` | sai com 0 (base hoje: 206 arquivos, 2972 passam, 7 pulados; + novos dos planos 158 e 159) |
| Traduções | `npm run i18n:check -- --strict` | sai com 0 |

## Escopo

**Dentro (os únicos arquivos que você altera):**
- `server/sources/zeroclaw/mirror.ts`
- `server/sources/zeroclaw/mirror.test.ts`
- `server/sources/zeroclaw/history.ts`
- `server/sources/zeroclaw/history.test.ts`
- `server/index.ts` (uma linha na lista `steps` do encerramento)

**Fora (não toque):**
- O formato de `sessions.json` — nenhuma migração; os campos e a ordem continuam.
- `appendFile` das linhas e o aviso aos ouvintes — continuam imediatos.
- `server/sources/zeroclaw/source.ts` e `connector.ts` — não chamam `touch` e não precisam do `flush`.
- `DeliveryIndex` e o intervalo de 30 s da página — o custo some na origem; mudar a frequência é outra decisão.
- `server/test/android-fixture.ts`, `server/messages/*.test.ts` — não precisam mudar (ver passo 4).

## Fluxo git

- `git worktree add /tmp/habblaud-159 -b advisor/159-zeroclaw-indice-sem-regravar producao` a partir do clone de
  desenvolvimento (`/home/anderson/Desenvolvimento/agentes/habblaud`), **depois** de o plano 158 estar em
  `producao`. Nunca trabalhe em `~/apps/habblaud` (produção). Rode `npm ci` no worktree.
- Commits convencionais em português, por exemplo:
  `perf(zeroclaw): índice do espelho só grava o que mudou, no máximo uma vez por segundo`.
- Sem push, merge nem deploy (publicar nos tenants é do operador).

## Passos

### Passo 1: `setMetadata` pula o que não mudou

Em `server/sources/zeroclaw/mirror.ts`:

1. Campos novos na classe, junto de `indexQueue`:
   ```ts
   /** `touch` mudou datas só em memória; `flush` grava. */
   private indexDirty = false;
   private indexTimer?: ReturnType<typeof setTimeout>;
   ```
2. Extraia a gravação para um método privado; ele zera `indexDirty` **antes** do primeiro `await` (o retrato da
   memória e a marca andam juntos) e a devolve em caso de falha:
   ```ts
   private async writeIndex(entries: Map<string, SessionMetadata>): Promise<void> {
     this.indexDirty = false;
     const temporary = join(this.root, `sessions.${randomUUID()}.tmp`);
     try {
       await writeFile(temporary, JSON.stringify({ version: 1, sessions: [...entries.values()] }) + '\n', { mode: 0o600 });
       await rename(temporary, join(this.root, 'sessions.json'));
     } catch (error) {
       this.indexDirty = true;
       await unlink(temporary).catch(() => {});
       throw error;
     }
   }
   ```
3. O corpo da operação em `setMetadata` passa a ser:
   ```ts
     const operation = this.indexQueue.then(async () => {
       const current = this.metadata.get(partial.sessionId);
       const next = { ...current, ...partial };
       // Nada mudou no disco: não regrava o índice inteiro (a listagem do histórico passa aqui por sessão).
       if (current && JSON.stringify(next) === JSON.stringify(current)) return;
       await mkdir(this.root, { recursive: true });
       const entries = new Map(this.metadata);
       entries.set(next.sessionId, next);
       await this.writeIndex(entries);
       // Reaplica sobre a memória de agora: `touch` pode ter mudado as datas durante a gravação.
       this.metadata.set(next.sessionId, { ...this.metadata.get(next.sessionId), ...partial });
     });
   ```
   O resto de `setMetadata` (validação, `indexQueue`, relatório de falha) não muda. A comparação por
   `JSON.stringify` é a certa aqui: `next` preserva a ordem das chaves de `current` e `undefined` some na
   serialização, exatamente como no arquivo. Note que `entries` é montado **depois** do `await mkdir`.

**Verificação**: `npm run typecheck` sai com 0; `npx vitest run server/sources/zeroclaw/mirror.test.ts` → todos
passam (inclusive `'falha no índice não altera metadados em memória'` e `'índice versionado persiste metadados
parciais'`).

### Passo 2: `touch` só em memória, `flush` adiado

Ainda em `mirror.ts`:

1. Constante no topo, perto de `UUID`:
   ```ts
   /** Datas novas das conversas vão ao índice em lote: uma gravação por segundo, não uma por linha. */
   const INDEX_FLUSH_MS = 1_000;
   ```
2. `touch` vira síncrono:
   ```ts
   /** Datas da conversa em memória; o disco recebe em até INDEX_FLUSH_MS (`flush`). */
   private touch(sessionId: string, records: RecordLine[]): void {
     const previous = this.metadata.get(sessionId);
     let firstAt = previous?.firstAt ?? Infinity;
     let lastAt = previous?.lastAt ?? -Infinity;
     for (const record of records) {
       const at = Date.parse(String(record.timestamp));
       if (!Number.isFinite(at)) continue;
       firstAt = Math.min(firstAt, at);
       lastAt = Math.max(lastAt, at);
     }
     if (!Number.isFinite(firstAt) || !Number.isFinite(lastAt) || (previous?.firstAt === firstAt && previous.lastAt === lastAt)) return;
     this.metadata.set(sessionId, { ...previous, sessionId, firstAt, lastAt });
     this.indexDirty = true;
     this.indexTimer ??= setTimeout(() => { void this.flush().catch(() => {}); }, INDEX_FLUSH_MS);
     this.indexTimer.unref();
   }
   ```
   (O `continue` para data inválida é necessário porque `read()` passa a chamar `touch` com registros lidos do disco;
   antes, `NaN` faria `validateMetadata` lançar.)
3. Método público novo, logo depois de `setMetadata`:
   ```ts
   /** Grava as datas que `touch` só mudou em memória. Chamado pelo temporizador e ao encerrar o servidor. */
   flush(): Promise<void> {
     clearTimeout(this.indexTimer);
     this.indexTimer = undefined;
     const operation = this.indexQueue.then(async () => {
       // Sem mkdir: `touch` só roda depois de a pasta existir; um temporizador atrasado não recria pasta apagada.
       if (this.indexDirty) await this.writeIndex(new Map(this.metadata));
     });
     this.indexQueue = operation.catch(() => {});
     return operation.catch((error: unknown) => {
       this.report('Falha ao persistir índice de sessões', error);
       throw error;
     });
   }
   ```
4. Em `append` (`:359`) e `bootstrap` (`:135`), troque `await this.touch(...)` por `this.touch(...)`.
5. Em `read()`, dentro de `if (!this.turns.has(sessionId)) { … }`, logo antes de `this.turns.set(sessionId, turn);`,
   acrescente:
   ```ts
      // Primeira leitura depois de subir: refaz as datas do índice pelo JSONL (gravação adiada perdida numa queda).
      this.touch(sessionId, records);
   ```

**Verificação**: `npm run typecheck` sai com 0; `grep -n "await this.touch\|await this.setMetadata({ sessionId, firstAt" server/sources/zeroclaw/mirror.ts`
não encontra nada; `grep -c "this.touch(" server/sources/zeroclaw/mirror.ts` → 3.

### Passo 3: encerramento grava o que falta

Em `server/index.ts`, na lista `steps` do encerramento, logo depois de `() => agents.stop(),`, acrescente:

```ts
    () => void zeroclawMirror?.flush().catch(() => {}),
```

A ordem do `shutdown` não muda (o plano 160 não mexe nela; só acrescenta `receiptsFile` ao `MessageRegistry`). É
melhor esforço: o processo sai em `server.close` ou em 1,5 s; o que não chegar ao disco se recupera como descrito em
"Durabilidade".

**Emenda do revisor (2026-11-26)**: com o servidor ocioso, `server.close` chama o callback na hora e o
`process.exit(0)` corta a gravação que o passo acabou de disparar; o "melhor esforço" quase nunca gravava. Guarde a
promessa e espere por ela antes de sair, sem mexer no teto de 1,5 s:

```ts
  let mirrorFlushed: Promise<void> = Promise.resolve();   // antes da lista `steps`
  // ... na lista, no lugar da linha acima:
    () => { mirrorFlushed = zeroclawMirror?.flush().catch(() => {}) ?? Promise.resolve(); },
  // ... no fim de `shutdown`, no lugar de `server.close(() => process.exit(0));`:
  server.close(() => void mirrorFlushed.then(() => process.exit(0)));
```

A linha `setTimeout(() => process.exit(0), 1_500).unref();` fica igual: é o teto. `shutdown` roda no topo de
`server/index.ts` e não tem teste próprio; não crie um arcabouço para isso. O que sobra descoberto (queda de verdade)
continua em "Durabilidade". O plano 160 passa a encontrar estas duas mudanças no `shutdown`: são esperadas.

**Verificação**: `npm run typecheck` sai com 0; `grep -n "zeroclawMirror?.flush" server/index.ts` mostra a linha.

### Passo 4: histórico sem cópia quadrática, e testes

1. `server/sources/zeroclaw/history.ts`: logo depois de `const remote = await connector.listSessions();`,
   `const local = new Map(mirror.entries().map((entry) => [entry.sessionId, entry]));`, e no `map` troque
   `...mirror.entries().find((m) => m.sessionId === s.session_id)` por `...local.get(s.session_id as string)`.
2. `server/sources/zeroclaw/mirror.test.ts` (acrescente `stat` ao import de `node:fs/promises`):
   - `beforeEach` (`:19-23`): cada teste com sua própria lista de diagnósticos, para um temporizador atrasado de um
     teste não escrever na lista do seguinte:
     ```ts
     beforeEach(async () => {
       dataDir = await mkdtemp(join(tmpdir(), 'habblaud-zc-mirror-'));
       const local: string[] = [];
       diagnostics = local;
       mirror = new ZeroClawMirror({ dataDir, diagnostic: (message) => local.push(message) });
     });
     ```
   - `afterEach`: `await mirror.flush().catch(() => {});` antes do `rm`.
   - Nos testes que trocam `mirror` no meio por "reinício limpo" — `'session_start cria título uma vez…'` (`:38`),
     `'deduplica somente ID…'` (`:68`) e `'repara somente fragmento inválido final…'` (`:242`) — acrescente
     `await mirror.flush();` na linha anterior a `mirror = new ZeroClawMirror(...)`. (Antes, todo `append` já
     gravava o índice; o `flush` reproduz isso.)
   - Testes novos (descritos no Plano de testes).
3. `server/sources/zeroclaw/history.test.ts` (acrescente `statSync` ao import de `node:fs`): teste novo descrito no
   Plano de testes.
4. Não é preciso mexer nos outros arquivos que criam `ZeroClawMirror` (`source.test.ts`,
   `server/messages/zeroclaw.test.ts`, `server/messages/http.test.ts`, `server/test/android-fixture.ts`): o
   temporizador é `unref()`, e o `flush` sem `mkdir` falha com `ENOENT` (sem diagnóstico configurado neles) se a pasta
   temporária já foi apagada, sem recriá-la.

**Verificação**: `npx vitest run server/sources/zeroclaw server/messages/zeroclaw.test.ts server/messages/http.test.ts`
→ todos passam, incluindo os novos; `npm test`, `npm run typecheck` e `npm run i18n:check -- --strict` saem com 0.

## Plano de testes

Em `server/sources/zeroclaw/mirror.test.ts` (modelo: `'índice versionado persiste metadados parciais'`, `:176-185`;
o inode muda a cada gravação porque ela é `writeFile` temporário + `rename`):

- `'metadados iguais não regravam o índice'`: `await mirror.setMetadata(input)`; guarde
  `(await stat(join(mirror.root, 'sessions.json'))).ino`; `await mirror.setMetadata(input)` → mesmo inode;
  `await mirror.setMetadata({ sessionId, name: 'Outro' })` → inode diferente.
- `'linhas novas atualizam datas em memória e vão ao índice no flush'`: `setMetadata(input)`; inode; cinco
  `await mirror.consume(sent(\`id-${i}\`))`; inode igual ao anterior; `mirror.entries()[0].lastAt` é número;
  `await mirror.flush()`; o `lastAt` lido de `sessions.json` é igual ao da memória e o inode mudou.
- `'queda antes do flush: datas voltam do JSONL na primeira leitura'`: `setMetadata(input)`;
  `await mirror.consume(sent('a'))`; `const expected = mirror.entries()[0].lastAt`; **sem** `flush`,
  `mirror = new ZeroClawMirror({ dataDir })`; `mirror.entries()[0].lastAt` é `undefined`;
  `await mirror.load(sessionId)`; `mirror.entries()[0].lastAt` é `expected`.
- `'gravação em andamento não apaga datas novas'`: `await mirror.setMetadata(input)`;
  `const pending = mirror.setMetadata({ sessionId, name: 'Renomeado' })`; `await mirror.consume(sent('durante'))`;
  `await pending`; `mirror.entries()[0]` tem `name: 'Renomeado'` e `lastAt` número; `await mirror.flush()`; o
  `sessions.json` tem os dois.

Em `server/sources/zeroclaw/history.test.ts` (modelo: `'materializa snapshot uma vez'`, `:29-46`):

- `'listar de novo sem novidade não regrava o índice'`: `s.gateway.sessions.push(remote())`; mensagens no
  `s.gateway.messages`; `await s.history.list(); await s.mirror.flush(); await s.history.list(); await s.mirror.flush();`
  guarde `statSync(join(s.mirror.root, 'sessions.json')).ino`; `await s.history.list(); await s.mirror.flush();` →
  mesmo inode, e a lista tem a mesma sessão.

Verificação: `npx vitest run server/sources/zeroclaw` → todos passam, com os 5 novos.

## Critérios de conclusão

- [ ] `npm run typecheck` sai com 0
- [ ] `npm test` sai com 0, com os 5 testes novos passando
- [ ] `npm run i18n:check -- --strict` sai com 0
- [ ] `grep -n "entries().find" server/sources/zeroclaw/history.ts` não encontra nada
- [ ] `grep -n "await this.touch" server/sources/zeroclaw/mirror.ts` não encontra nada
- [ ] `grep -n "INDEX_FLUSH_MS = 1_000" server/sources/zeroclaw/mirror.ts` encontra a constante
- [ ] `grep -n "zeroclawMirror?.flush" server/index.ts` encontra a linha do encerramento
- [ ] `git status` mostra só os 5 arquivos do escopo

## Condições de PARADA

- O plano 158 não está em `producao`, ou `mirror.ts` difere do "Estado atual" além do que o 158 muda.
- Algum código fora de `history.ts` ler `firstAt`/`lastAt` do índice (`grep -rn "lastAt\|firstAt" server --include=*.ts | grep -i zeroclaw | grep -v test`)
  e depender de vê-los no disco imediatamente.
- O teste `'gravação em andamento não apaga datas novas'` falhar de forma intermitente (rode 5 vezes com
  `npx vitest run server/sources/zeroclaw/mirror.test.ts -t "gravação em andamento"`): a reaplicação sobre a memória
  não está fechando a corrida; não aumente prazos, relate.
- Algum teste existente só passar com `sleep`/espera do temporizador real: os testes devem usar `flush()`.
- Precisar mudar `source.ts`, `connector.ts` ou o formato do índice.

## Notas de manutenção

- Qualquer campo novo que `touch` mude em memória precisa marcar `indexDirty`; qualquer gravação nova do índice deve
  passar por `writeIndex` (que zera e restaura a marca). Gravação por fora dessas duas reabre a corrida.
- Se alguém passar a ler `sessions.json` fora do processo (backup, painel), lembre que as datas no disco podem estar
  até 1 s atrasadas.
- O revisor deve conferir: `entries` montado depois do `await mkdir`; `metadata.set` final reaplica `partial` sobre a
  memória atual (e não grava `next`, que pode estar velho); `flush` sem `mkdir`; temporizador com `unref()`.
- A listagem continua chamando `setMetadata` por sessão; agora só grava quando o gateway informa algo diferente. Se
  as datas do gateway e as das linhas locais divergirem sempre, cada listagem gravaria de novo para as conversas
  ativas — aceitável (só as que mudaram), mas é o ponto a medir se o disco ainda aparecer em perfil.
- Com o plano 158, um índice em quarentena volta a ter datas aos poucos, pelo `touch` da primeira leitura de cada
  conversa.
