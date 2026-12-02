# Plano 158: ZeroClaw: arquivo de estado corrompido não derruba o servidor nem trava conversas

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. O revisor cuida de
> `plans/README.md`.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat c8fd8c83..HEAD -- server/sources/zeroclaw/mirror.ts server/sources/zeroclaw/mirror.test.ts server/sources/zeroclaw/connector.ts server/sources/zeroclaw/connector.test.ts server/sources/zeroclaw/source.ts server/sources/zeroclaw/source.test.ts CHANGELOG.md`
> Mudança esperada e aceitável: `CHANGELOG.md` (outros planos acrescentam linhas); `source.ts` e `source.test.ts`
> se o plano 156 já entrou (ele muda o `catch` do `poll()`, `enter()`, o bloco `session-close` e acrescenta
> `expireLost()`/`DISCONNECT_GRACE_MS`; o início do `try` do `poll()` continua igual). Qualquer outra diferença nos
> trechos de "Estado atual" é PARADA.

## Status

- **Prioridade**: P1 · **Esforço**: S · **Risco**: MED (troca "recusar arquivo inválido" por "guardar ao lado e
  recomeçar vazio" em dois arquivos de estado)
- **Depende de**: nenhum · **Categoria**: bug
- **Planejado em**: commit `c8fd8c83`, 2026-11-26 (auditoria de lançamento comercial)

## Por que importa

Três arquivos de estado do ZeroClaw, todos em `<pasta de dados>/zeroclaw/`, travam o produto quando ficam
ilegíveis (queda de energia no meio de uma gravação, disco cheio, edição manual):

1. `sessions.json` (índice do espelho): o construtor de `ZeroClawMirror` relança o erro. Ele roda no topo de
   `server/index.ts` (`:215`), **antes** da rede de segurança `process.on('uncaughtException')` (`:751`): o servidor
   morre ao subir, o serviço reinicia e morre de novo — laço de quedas, escritório inteiro fora do ar.
2. `open-sessions.json` (intenções do conector): `start()` guarda a promessa rejeitada para sempre; toda abertura e
   todo fechamento de conversa ZeroClaw falham até reiniciar, enquanto a fonte aparece "ok" no painel.
3. Uma linha JSON inválida no **meio** do espelho de uma conversa (`sessions/<uuid>.jsonl`) faz toda leitura
   daquela conversa falhar: ela nunca mais reabre.

O repositório já tem a resposta para estado corrompido: guardar o arquivo como `.corrupt` e recomeçar do zero
(`server/asides/store.ts:332-339`, `server/history/daystats.ts:223-229`). Este plano aplica o mesmo aos dois
índices e faz o espelho pular a linha estragada com aviso.

## Estado atual

Arquivos:

- `server/sources/zeroclaw/mirror.ts` — espelho JSONL das conversas e índice `sessions.json`.
- `server/sources/zeroclaw/connector.ts` — conector; intenções em `open-sessions.json`.
- `server/sources/zeroclaw/source.ts` — fonte; `poll()` a cada 10 s.
- Testes: `mirror.test.ts`, `connector.test.ts`, `source.test.ts` na mesma pasta.

Construtor do espelho (`server/sources/zeroclaw/mirror.ts:36-59`):

```ts
  constructor(options: { dataDir: string; diagnostic?: (message: string) => void }) {
    this.root = join(options.dataDir, 'zeroclaw');
    this.diagnostic = options.diagnostic ?? (() => {});
    let raw: string;
    try {
      raw = readFileSync(join(this.root, 'sessions.json'), 'utf8');
    } catch (error) {
      if (missing(error)) return;
      this.report('Falha ao ler índice de sessões', error);
      throw error;
    }
    try {
      const index: unknown = JSON.parse(raw);
      if (!object(index) || index.version !== 1 || !Array.isArray(index.sessions)) throw new Error('Índice ZeroClaw inválido');
      for (const entry of index.sessions) {
        this.validateMetadata(entry);
        if (this.metadata.has(entry.sessionId)) throw new Error('Sessão duplicada no índice ZeroClaw');
        this.metadata.set(entry.sessionId, { ...entry });
      }
    } catch (error) {
      this.report('Índice de sessões ZeroClaw inválido', error);
      throw error;
    }
  }
```

Chamada no topo do servidor (`server/index.ts:215`):
`const zeroclawMirror = config.zeroclawUrl ? new ZeroClawMirror({ dataDir: config.dataDir, diagnostic: (message) => log.warn(message) }) : undefined;`

Leitura de uma conversa (`mirror.ts:310-330`, dentro de `read()`):

```ts
    while (offset < bytes.length) {
      const newline = bytes.indexOf(10, offset);
      const end = newline < 0 ? bytes.length : newline;
      const line = bytes.subarray(offset, end).toString('utf8');
      try {
        const record: unknown = JSON.parse(line);
        if (!object(record)) throw new Error('Registro JSONL inválido');
        records.push(record);
        lines.push(line);
      } catch (error) {
        if (newline >= 0) throw new Error('Registro inválido no meio do espelho ZeroClaw', { cause: error });
        await truncate(this.pathOf(sessionId), offset);
        this.report('Fragmento final incompleto removido do espelho ZeroClaw');
        break;
      }
      if (newline < 0) {
        await appendFile(this.pathOf(sessionId), '\n');
        break;
      }
      offset = newline + 1;
    }
```

`read()` é usado por `load`, `bootstrap`, `consume` e `recover`; `ZeroClawSource.prepare` (`source.ts:61-74`) chama
`mirror.load` antes de abrir o socket, então a exceção impede reabrir a conversa (o conector tenta de novo para
sempre).

Boot do conector (`server/sources/zeroclaw/connector.ts:88-105`):

```ts
  start(): Promise<void> {
    if (this.boot) return this.boot;
    const epoch = this.epoch;
    this.loaded = (async () => {
      let raw: string;
      try { raw = await readFile(this.file, 'utf8'); } catch (error) { if ((error as NodeJS.ErrnoException).code === 'ENOENT') return; throw error; }
      const saved: unknown = JSON.parse(raw);
      if (!object(saved) || saved.version !== 1 || !Array.isArray(saved.sessions)) throw new Error('Invalid ZeroClaw intentions file');
      const restored = new Map<string, Entry>();
      for (const input of saved.sessions) { validate(input); if (restored.has(input.sessionId)) throw new Error('Duplicate ZeroClaw intention'); restored.set(input.sessionId, this.make(input, true)); }
      if (this.stopped || epoch !== this.epoch) return;
      for (const [id, entry] of restored) this.entries.set(id, entry);
    })();
    this.boot = this.loaded.then(async () => {
      await Promise.all([...this.entries.values()].map((entry) => this.connect(entry).catch(() => undefined)));
    });
    return this.boot;
  }
```

`openSession` faz `await this.start()` (`:120`) e `closeSession` faz `await this.loaded` (`:139`): com `boot`
rejeitado, os dois falham para sempre. A fonte chama `connector.start()` só uma vez, em `start()`
(`source.ts:48-57`), e o `poll()` (`source.ts:113-121`) zera `error` e marca `reachable` a cada consulta HTTP bem
sucedida — por isso o painel mostra "ok".

Exemplar do padrão de quarentena (`server/history/daystats.ts:223-229`):

```ts
    log.warnOnce(`stats-corrupt:${key}`, tr('{0} está ilegível; guardado como .corrupt e o dia recomeça do zero.', [file]));
    try {
      renameSync(file, `${file}.corrupt`);
    } catch {
      // sem permissão: será sobrescrito na próxima gravação
    }
```

Diferença deliberada: aqui o sufixo é `.corrupt-<Date.now()>`, para uma segunda quarentena não apagar a primeira.

### O que muda de contrato (e por que é seguro)

Os testes atuais documentam a escolha oposta: "índice inválido falha sem sobrescrever arquivo"
(`mirror.test.ts:187-194`) e "does not overwrite corrupt persisted intentions" (`connector.test.ts:144-150`). A
intenção deles — **não perder o conteúdo** — continua garantida: o arquivo vai inteiro para `.corrupt-<ms>`, sem
reescrita. O que se perde é só o **uso automático** dele:

- `sessions.json` guarda metadados (agente, nome, pasta, personagem, datas). Eles voltam sozinhos: `session-open`
  regrava agente/nome/pasta (`mirror.ts:193-198`), `prepare` regrava a intenção (`source.ts:63`) e a listagem do
  histórico regrava o que o gateway informa (`history.ts:59`). As conversas (`sessions/*.jsonl`) não são tocadas.
- `open-sessions.json` lista as conversas a reabrir depois de reiniciar. Com ele em quarentena, essas conversas não
  reabrem sozinhas; o dono as reabre pelos Recentes, e o conteúdo continua no espelho. É o mesmo que acontece hoje,
  com a diferença de que hoje nada mais abre nem fecha até alguém apagar o arquivo à mão.

Erro de **leitura** (`EACCES`, `EIO`, `EISDIR`) é tratado assim: no espelho (construtor síncrono, roda uma vez no
topo do servidor) entra na mesma quarentena, porque não há segunda chance; no conector, a promessa rejeitada deixa
de ficar guardada e a próxima chamada (`openSession`, `closeSession` ou o `poll()` da fonte) tenta de novo.

## Regras do repositório (valem para este plano)

- Texto visível passa por `tr('texto em PT')` com traduções em `shared/locales/`; confira com
  `npm run i18n:check -- --strict`. Os diagnósticos novos seguem a convenção dos arquivos que você edita: o espelho
  usa `this.report('…')` em português sem `tr()`, o conector usa `this.diagnostic('…')` em inglês sem `tr()`. Não
  ponha caminho de arquivo nem conteúdo de conversa neles (o teste "erro de disco" em `mirror.test.ts:228-236`
  confere que o diagnóstico não contém a pasta).
- Toda mudança visível ganha uma linha em "Não lançado" no `CHANGELOG.md`.
- Mudança de comportamento num cliente Zaplaud (Kotlin em `android/`, Rust em `zaplaud-rs/`) entra no outro na
  mesma entrega ou vai para `docs/zaplaud-paridade.md`. Este plano é **só do servidor**; nada a registrar.
- O servidor nunca registra conteúdo de conversa no log.
- Verificação só por compilação e testes de host; nada de emulador, simulador, Xvfb ou aparelho.

## Comandos

| Para quê | Comando | Esperado |
|---|---|---|
| Dependências do worktree | `npm ci` | sai com 0 (sem dependência nova) |
| Tipos | `npm run typecheck` | sai com 0 |
| Testes ZeroClaw | `npx vitest run server/sources/zeroclaw` | todos passam (hoje: 4 arquivos, 75 testes) |
| Todos os testes | `npm test` | sai com 0 (base hoje: 206 arquivos, 2972 passam, 7 pulados; + novos) |
| Traduções | `npm run i18n:check -- --strict` | sai com 0 |

## Escopo

**Dentro (os únicos arquivos que você altera):**
- `server/sources/zeroclaw/mirror.ts` e `mirror.test.ts`
- `server/sources/zeroclaw/connector.ts` e `connector.test.ts`
- `server/sources/zeroclaw/source.ts` (uma linha no `poll()`) e `source.test.ts`
- `CHANGELOG.md`

**Fora (não toque):**
- `server/index.ts` — com o construtor sem exceção, a ordem de inicialização não precisa mudar; mover a rede de
  segurança para cima é outra discussão.
- O formato de `sessions.json`, `open-sessions.json` e dos `.jsonl` — nenhuma migração.
- `setMetadata`, `touch` e `append` do espelho — são do plano 159.
- Qualquer outro leitor dos `.jsonl`: já ignoram linha inválida por conta própria (`server/sources/terminal.ts:429-433`,
  `server/sources/transcript.ts:712-716`, `server/deliveries/deliveries.ts:164-168`); não mude.

## Fluxo git

- `git worktree add /tmp/habblaud-158 -b advisor/158-zeroclaw-estado-corrompido producao` a partir do clone de
  desenvolvimento (`/home/anderson/Desenvolvimento/agentes/habblaud`). Nunca trabalhe em `~/apps/habblaud`
  (produção). Rode `npm ci` no worktree.
- Commits convencionais em português, por exemplo:
  `fix(zeroclaw): estado corrompido vai para .corrupt e não derruba o servidor`.
- Sem push, merge nem deploy (publicar nos tenants é do operador).

## Passos

### Passo 1: testes primeiro

1. `server/sources/zeroclaw/mirror.test.ts` (acrescente `readdir` ao import de `node:fs/promises`):
   - Troque `'índice inválido falha sem sobrescrever arquivo'` (`:187-194`) por um `it.each` com três conteúdos —
     `'{"version":99,"sessions":[]}'`, `'not json'` e um índice com a mesma `sessionId` duas vezes
     (`JSON.stringify({ version: 1, sessions: [{ sessionId }, { sessionId }] })`) — chamado
     `'índice ilegível vai para .corrupt-* e o espelho começa vazio: %s'`. Para cada um: `await mkdir(mirror.root, { recursive: true })`,
     grave o conteúdo em `join(mirror.root, 'sessions.json')`; `const second = new ZeroClawMirror({ dataDir, diagnostic: (m) => diagnostics.push(m) })`
     **não** lança; `second.entries()` é `[]`; `readdir(mirror.root)` tem exatamente um nome que casa com
     `/^sessions\.json\.corrupt-\d+$/`, e o conteúdo dele é o original; `sessions.json` não existe mais
     (`readFile` rejeita com `code: 'ENOENT'`); `diagnostics` tem 1 item e não contém `dataDir`;
     `await second.setMetadata(input)` resolve e cria um `sessions.json` novo.
   - Troque `'registro inválido no meio falha sem truncar conversa'` (`:250-256`) por
     `'registro inválido no meio é pulado com aviso, sem truncar a conversa'`: mesmo arquivo `broken`;
     `await mirror.consume(sent('after-broken'))` **resolve**; o arquivo em disco começa com `broken`;
     `(await mirror.load(sessionId))` tem 3 linhas e nenhuma é `'not-json'`; `diagnostics.join(' ')` contém
     `'Registro inválido ignorado'`.
2. `server/sources/zeroclaw/connector.test.ts` (acrescente `readdir` ao import):
   - Troque `'does not overwrite corrupt persisted intentions: %s'` (`:144-150`) por
     `'moves corrupt intentions aside and starts empty: %s'`, mesmos três `raw`: `await value.start()` resolve;
     `value.openSessions()` é `[]`; em `readdir(join(directory, 'zeroclaw'))` há um nome que casa com
     `/^open-sessions\.json\.corrupt-\d+$/` com o conteúdo `raw`; `events` contém
     `expect.objectContaining({ type: 'diagnostic' })`; `await value.openSession(input)` resolve e o
     `open-sessions.json` novo tem `sessions` com a sessão `A`.
   - Novo `'retries the boot after a failed read of the intentions file'`:
     `await mkdir(join(directory, 'zeroclaw/open-sessions.json'), { recursive: true })`;
     `await expect(value.start()).rejects.toThrow()`; `await rm(join(directory, 'zeroclaw/open-sessions.json'), { recursive: true })`;
     `await value.start()` resolve; `await value.openSession(input)` resolve.
3. `server/sources/zeroclaw/source.test.ts` (acrescente `mkdirSync` ao import de `node:fs`): novo
   `'fonte fica fora enquanto as intenções não podem ser lidas e se recupera sozinha'`, no molde de
   `'equilibra boot mesmo quando gateway falha'` (`:215-230`): `const s = await setup(); s.source.stop();`
   `const file = join(s.dataDir, 'zeroclaw', 'open-sessions.json'); mkdirSync(file, { recursive: true });`
   novo `ZeroClawConnector({ url: s.gateway.url, dataDir: s.dataDir, timeoutMs: 100 })` e nova
   `ZeroClawSource({ accounts: s.accounts, office: s.office, connector, mirror: s.mirror })` (com `cleanup.push`);
   `await source.start(); await source.poll();` → `source.sources()[0].ok` é `false`;
   `rmSync(file, { recursive: true }); await source.poll();` → `ok` é `true`.

**Verificação**: `npx vitest run server/sources/zeroclaw` → falham só os testes novos/reescritos deste passo.

### Passo 2: quarentena do índice do espelho

Em `server/sources/zeroclaw/mirror.ts`, acrescente `renameSync` ao import de `node:fs` e troque o construtor por:

```ts
  constructor(options: { dataDir: string; diagnostic?: (message: string) => void }) {
    this.root = join(options.dataDir, 'zeroclaw');
    this.diagnostic = options.diagnostic ?? (() => {});
    const file = join(this.root, 'sessions.json');
    try {
      const index: unknown = JSON.parse(readFileSync(file, 'utf8'));
      if (!object(index) || index.version !== 1 || !Array.isArray(index.sessions)) throw new Error('Índice ZeroClaw inválido');
      for (const entry of index.sessions) {
        this.validateMetadata(entry);
        if (this.metadata.has(entry.sessionId)) throw new Error('Sessão duplicada no índice ZeroClaw');
        this.metadata.set(entry.sessionId, { ...entry });
      }
    } catch (error) {
      if (missing(error)) return;
      // Roda no topo do servidor, antes da rede de segurança: lançar aqui derrubaria o processo em laço.
      // Os metadados se refazem (session-open, prepare, listagem do histórico); o arquivo fica guardado.
      this.metadata.clear();
      this.report('Índice de sessões ZeroClaw ilegível; guardado como .corrupt e o índice recomeça vazio', error);
      try {
        renameSync(file, `${file}.corrupt-${Date.now()}`);
      } catch {
        // sem permissão: será sobrescrito na próxima gravação
      }
    }
  }
```

`this.metadata.clear()` é obrigatório: um índice com a segunda entrada inválida já pôs a primeira na memória.

**Verificação**: `npx vitest run server/sources/zeroclaw/mirror.test.ts -t "índice ilegível"` → os 3 casos passam;
`grep -n "throw error" server/sources/zeroclaw/mirror.ts` não mostra nada entre as linhas do construtor.

### Passo 3: linha estragada no meio é pulada

Em `read()` (`mirror.ts:314-324`), troque o `catch` por:

```ts
      } catch {
        if (newline < 0) {
          await truncate(this.pathOf(sessionId), offset);
          this.report('Fragmento final incompleto removido do espelho ZeroClaw');
          break;
        }
        // Linha estragada no meio fica no arquivo e é pulada: lançar aqui impediria reabrir a conversa para sempre.
        this.report('Registro inválido ignorado no espelho ZeroClaw');
      }
```

O resto do laço (o `if (newline < 0)` do `appendFile` e o `offset = newline + 1`) não muda. A linha não é removida
do arquivo (nada de reescrita da conversa) e não entra em `lines`/`records`.

**Verificação**: `npx vitest run server/sources/zeroclaw/mirror.test.ts` → todos passam, inclusive
`'repara somente fragmento inválido final'` e `'linha JSON completa sem newline'` (que não mudaram).

### Passo 4: boot do conector com quarentena e nova tentativa

Em `server/sources/zeroclaw/connector.ts`, `start()` (`:88-105`) passa a ser:

```ts
  start(): Promise<void> {
    if (this.boot) return this.boot;
    const epoch = this.epoch;
    this.loaded = (async () => {
      let raw: string;
      try { raw = await readFile(this.file, 'utf8'); } catch (error) { if ((error as NodeJS.ErrnoException).code === 'ENOENT') return; throw error; }
      const restored = new Map<string, Entry>();
      try {
        const saved: unknown = JSON.parse(raw);
        if (!object(saved) || saved.version !== 1 || !Array.isArray(saved.sessions)) throw new Error('Invalid ZeroClaw intentions file');
        for (const input of saved.sessions) { validate(input); if (restored.has(input.sessionId)) throw new Error('Duplicate ZeroClaw intention'); restored.set(input.sessionId, this.make(input, true)); }
      } catch {
        // Kept aside, never rewritten: open and close work again; the listed sessions are not reopened automatically.
        await rename(this.file, `${this.file}.corrupt-${Date.now()}`).catch(() => undefined);
        this.diagnostic('ZeroClaw open-sessions file unreadable; moved aside as .corrupt, starting with no open sessions');
        return;
      }
      if (this.stopped || epoch !== this.epoch) return;
      for (const [id, entry] of restored) this.entries.set(id, entry);
    })();
    const boot = this.loaded.then(async () => {
      await Promise.all([...this.entries.values()].map((entry) => this.connect(entry).catch(() => undefined)));
    });
    // A failed read (EACCES, EIO) is not cached: the next start/openSession/closeSession tries again.
    boot.catch(() => { if (this.boot === boot) this.boot = this.loaded = undefined; });
    this.boot = boot;
    return boot;
  }
```

(`rename` já está importado de `node:fs/promises` na linha 2.) Comentários em inglês seguem o arquivo.

**Verificação**: `npx vitest run server/sources/zeroclaw/connector.test.ts` → todos passam, inclusive os 3 casos
reescritos e o teste novo de nova tentativa.

### Passo 5: a fonte tenta o boot de novo a cada consulta

Em `server/sources/zeroclaw/source.ts`, no `poll()` (`:113-121`), acrescente como **primeira linha dentro do
`try`**, antes de `await this.opts.connector.listSessions();`:

```ts
      // Boot que falhou ao ler as intenções tenta de novo aqui; enquanto falhar, a fonte não aparece "ok".
      await this.opts.connector.start();
```

Depois do boot bem sucedido, `start()` devolve a mesma promessa já resolvida (custo nulo).

**Verificação**: `npx vitest run server/sources/zeroclaw` → todos passam.

### Passo 6: CHANGELOG e suíte completa

Em `CHANGELOG.md`, `## [Não lançado]` › `### Corrigido` (a primeira, hoje na linha 216), acrescente:

```markdown
- **ZeroClaw:** um `sessions.json` ou `open-sessions.json` ilegível na pasta `zeroclaw/` dos dados não derruba mais
  o servidor nem trava abrir e fechar conversas: o arquivo é guardado como `.corrupt-<número>` e a lista recomeça
  vazia. Uma linha estragada no espelho de uma conversa é pulada com aviso no log, em vez de impedir que ela reabra.
```

**Verificação**: `npm run typecheck`, `npm test` e `npm run i18n:check -- --strict` saem com 0.

## Plano de testes

- `mirror.test.ts` (modelo: o próprio arquivo, `beforeEach` com `mkdtemp`): 3 casos de índice ilegível (versão
  errada, JSON inválido, sessão duplicada) → sem exceção, vazio, `.corrupt-*` com o conteúdo original, novo índice
  gravável; linha inválida no meio → pulada, arquivo intacto, aviso.
- `connector.test.ts` (modelo: o próprio arquivo, gateway de teste): 3 casos de intenções ilegíveis → boot resolve
  vazio, `.corrupt-*` com o conteúdo, diagnóstico, abrir volta a funcionar; leitura que falha (`EISDIR`) → rejeita
  uma vez e a chamada seguinte funciona.
- `source.test.ts` (modelo: `'equilibra boot mesmo quando gateway falha'`): fonte `ok: false` enquanto as intenções
  não podem ser lidas; volta a `ok: true` no `poll()` seguinte sem reiniciar.
- Sem mudança e precisam continuar passando: "repara somente fragmento inválido final", "falha no índice não altera
  metadados em memória", "failed close persistence keeps the existing descriptor", "keeps intentions on stop".

## Critérios de conclusão

- [ ] `npm run typecheck` sai com 0
- [ ] `npm test` sai com 0, com os testes novos e reescritos passando
- [ ] `npm run i18n:check -- --strict` sai com 0
- [ ] `grep -rn "meio do espelho" server/` não encontra nada
- [ ] `grep -n "corrupt-\${Date.now()}" server/sources/zeroclaw/mirror.ts server/sources/zeroclaw/connector.ts` encontra uma linha em cada
- [ ] `grep -n "connector.start()" server/sources/zeroclaw/source.ts` mostra duas chamadas (`start()` e `poll()`)
- [ ] `CHANGELOG.md` tem a linha nova em "Não lançado › Corrigido"
- [ ] `git status` mostra só os arquivos do escopo

## Condições de PARADA

- Algum outro código ler `sessions.json` ou `open-sessions.json` além de `mirror.ts` e `connector.ts`
  (`grep -rn "sessions.json" server --include=*.ts | grep -v test`): a quarentena pode quebrá-lo.
- Algum teste fora de `server/sources/zeroclaw/` falhar por depender do construtor lançar (por exemplo, um teste de
  configuração que espera o servidor recusar subir).
- O teste de nova tentativa só passar com espera/`sleep`: a limpeza de `this.boot` tem de valer já na chamada
  seguinte.
- Precisar mudar `server/index.ts` ou o formato dos arquivos.

## Notas de manutenção

- Arquivos `.corrupt-*` se acumulam na pasta `zeroclaw/` (um por quarentena). Não há limpeza automática; são raros e
  servem para análise. Se aparecerem com frequência, a causa é a gravação, não a leitura.
- Com o índice em quarentena, as datas das conversas só voltam quando a listagem do gateway roda (e, com o plano
  159, também quando a conversa é lida de novo).
- Um erro de leitura do `open-sessions.json` no `poll()` aparece como "ZeroClaw: gateway indisponível" no painel; a
  causa exata fica no log do conector. Melhorar a mensagem é fora deste plano.
- Plano 159 também edita `mirror.ts` (`setMetadata`, `touch`, `append`, e uma linha no fim de `read()`), e deve ser
  executado depois deste.
