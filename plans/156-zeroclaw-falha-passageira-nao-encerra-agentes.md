# Plano 156: ZeroClaw: uma falha passageira do gateway não tira os agentes do escritório

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. O revisor cuida de
> `plans/README.md`.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat c8fd8c83..HEAD -- server/sources/zeroclaw/source.ts server/sources/zeroclaw/source.test.ts server/sources/zeroclaw/connector.ts server/model/office.ts server/messages/registry.ts CHANGELOG.md`
> Mudança esperada e aceitável: `CHANGELOG.md` (outros planos acrescentam linhas); `server/messages/registry.ts`
> (plano 160 mexe no fechamento da fila, não nas linhas citadas aqui); `server/sources/zeroclaw/source.ts` só se o
> plano 158 já entrou, e então a única diferença no `poll()` é a linha `await this.opts.connector.start();` no início
> do `try`. Qualquer outra diferença nos trechos de "Estado atual" é PARADA.

## Status

- **Prioridade**: P1 · **Esforço**: S · **Risco**: MED (muda quando um agente ZeroClaw sai do escritório; a fila de
  mensagens decide entregar ou falhar por essa presença)
- **Depende de**: nenhum · **Categoria**: bug
- **Planejado em**: commit `c8fd8c83`, 2026-11-26 (auditoria de lançamento comercial)

## Por que importa

Hoje, qualquer falha numa consulta periódica ao gateway ZeroClaw (uma `GET /api/sessions` que demora mais de 5 s,
um 503 durante o reinício do gateway) tira **todos** os agentes ZeroClaw do escritório de uma vez, com o aviso
"🚪 Fulano encerrou a sessão" para cada um, e as mensagens na fila deles falham com "o agente saiu do escritório".
O mesmo acontece, por sessão, quando o socket de uma conversa cai e volta 1 s depois (o conector já reconecta
sozinho). O dono vê sessões "encerradas" que não terminaram e perde mensagens que só precisavam esperar.

Depois deste plano: a presença de cada agente segue o socket da própria conversa; falha só do HTTP marca a fonte
como fora (diagnóstico), sem tirar ninguém; socket que cai e volta dentro de 1 minuto não muda nada no escritório; o
agente só sai (com o aviso de hoje) se a conversa ficar 1 minuto sem reconectar.

## Estado atual

Arquivos:

- `server/sources/zeroclaw/source.ts` — fonte ZeroClaw: liga o conector (sockets por sessão) ao escritório.
- `server/sources/zeroclaw/connector.ts` — conector: HTTP com prazo de 5 s (`:183`), sockets por sessão e
  reconexão automática com espera exponencial.
- `server/model/office.ts` — `closeMain` (`:597-620`) põe o agente `offline`, agenda a remoção em
  `OFFLINE_GRACE_MS` (20 s, `:41`) e emite o aviso `tr('🚪 {0} encerrou a sessão', [info.name])` (`:618`).
- `server/messages/registry.ts` — fila de mensagens; `present(a)` (`:173-175`) é `status !== 'offline' && !== 'done'`.
- `server/sources/zeroclaw/source.test.ts` — testes da fonte com gateway de teste real (`test-gateway.ts`).

O `poll()` roda a cada `pollMs` (10 s) e, em **qualquer** exceção, tira todos os agentes
(`server/sources/zeroclaw/source.ts:113-137`):

```ts
  async poll(): Promise<void> {
    if (this.stopped) return;
    try {
      await this.opts.connector.listSessions();
      if (this.stopped) return;
      this.reachable = true;
      this.error = undefined;
      for (const session of this.opts.connector.openSessions()) {
        if (session.connected) this.enter(session);
        ...
      }
      await this.pending;
    } catch {
      this.reachable = false;
      this.diagnostic('ZeroClaw: gateway indisponível');
      for (const t of this.trackers.values()) if (t.present) { this.opts.office.closeMain(t.id); t.present = false; }
    }
  }
```

O fechamento de um socket faz o mesmo para a sessão, inclusive quando não foi pedido
(`server/sources/zeroclaw/source.ts:176-183`):

```ts
    const t = this.trackers.get(event.sessionId);
    if (!t) return;
    if (event.type === 'session-close') {
      t.present = false;
      if (!event.replacement) this.opts.office.closeMain(t.id);
      if (!event.intentional) { this.reachable = false; this.error = 'ZeroClaw: sessão desconectada'; }
      return;
    }
```

O conector emite `session-close` com `intentional: false, replacement: false` quando o socket cai
(`connector.ts:286-293`, `disconnect`) e agenda a reconexão (`retry`, `:294-299`: 1 s, 2 s, 4 s, 8 s, 16 s, até
30 s, +20 % de variação). Ao reconectar emite `session-open`, e a fonte chama `enter()`
(`source.ts:145-156`), que hoje devolve cedo se `t.present` já é verdadeiro:

```ts
  private enter(session: SessionDescriptor): void {
    const t = this.trackers.get(session.sessionId);
    if (!t || !session.cwd || !session.connected) return;
    if (t.present) return;
```

Fechamentos **pedidos** (`closeSession`, `stop`) chegam com `intentional: true`; troca de sessão (`/new`) chega com
`replacement: true` e não fecha o personagem (teste "replacement conserva handle" em `source.test.ts:186-199`).

A fila não precisa mudar: enquanto o agente está presente mas o socket caiu, `ZeroClawDelivery.available()`
(`server/messages/zeroclaw.ts:44-47`) é falso, então `pumpZeroClaw` (`registry.ts:673-705`) **não envia e não
falha** a mensagem na fila (`if (!delivery.available(...)) continue;`); ela espera a reconexão até
`QUEUED_TIMEOUT_MS` (60 s, `registry.ts:36`). Mensagem nova para agente sem socket é recusada com o motivo de
indisponível (409), como hoje. Só `!present(agent)` produz `ERR_GONE` (`registry.ts:628` e `:682`).

Exemplar do padrão "sumiu há quanto tempo" no repositório: `server/sources/codex/source.ts:318-325`
(`t.missingSince ??= now; if (... now - t.missingSince < CLOSE_AFTER_MISSING_MS) continue; this.leave(t);`). Siga-o.

### Decisão (regra mínima)

1. **Falha do `poll()` não tira ninguém.** O conector fala com um gateway em loopback (só `127.0.0.1`/`localhost`,
   `connector.ts:66-67`): se o gateway morre, cada socket fecha e cada sessão recebe o próprio `session-close`. HTTP
   falhando com o socket vivo é lentidão passageira. O `catch` continua marcando a fonte fora (`reachable = false` +
   diagnóstico), sem o laço de `closeMain`.
2. **Queda de socket não pedida dá 60 s de carência.** A sessão fica presente; o tracker guarda `lostSince`. Ao
   reconectar (`enter`), `lostSince` volta a `undefined`. A cada `poll()` (antes da consulta HTTP, para rodar mesmo
   com o gateway fora), quem está com `lostSince` há `disconnectGraceMs` (padrão 60 s) ou mais sai com
   `closeMain` — com o aviso de hoje, porque aí a sessão de fato ficou inacessível. 60 s cobrem as cinco primeiras
   tentativas de reconexão (1+2+4+8+16 s ≈ 31 s, ≤ 37 s com a variação) e igualam o prazo da fila.
3. Fechamento pedido (`intentional: true`) e troca (`replacement: true`) seguem exatamente como hoje.

## Regras do repositório (valem para este plano)

- Texto visível passa por `tr('texto em PT')` com traduções em `shared/locales/`; confira com
  `npm run i18n:check -- --strict`. Este plano **não** cria texto visível novo: os diagnósticos da fonte ZeroClaw
  (`'ZeroClaw: gateway indisponível'`, `'ZeroClaw: sessão desconectada'`) já existem e não passam por `tr()`; não
  crie outros.
- Toda mudança visível ganha uma linha em "Não lançado" no `CHANGELOG.md`.
- Mudança de comportamento num cliente Zaplaud (Kotlin em `android/`, Rust em `zaplaud-rs/`) entra no outro na
  mesma entrega ou vai para `docs/zaplaud-paridade.md`. Este plano é **só do servidor**: os dois clientes recebem o
  mesmo escritório; nada a registrar na paridade.
- O servidor nunca registra conteúdo de conversa no log.
- Verificação só por compilação e testes de host; nada de emulador, simulador, Xvfb ou aparelho.

## Comandos

| Para quê | Comando | Esperado |
|---|---|---|
| Dependências do worktree | `npm ci` | sai com 0 (sem dependência nova) |
| Tipos | `npm run typecheck` | sai com 0 |
| Testes ZeroClaw | `npx vitest run server/sources/zeroclaw server/messages/zeroclaw.test.ts server/messages/http.test.ts` | todos passam |
| Todos os testes | `npm test` | sai com 0 (base hoje: 206 arquivos, 2972 passam, 7 pulados; + 2 novos) |
| Traduções | `npm run i18n:check -- --strict` | sai com 0 |

## Escopo

**Dentro (os únicos arquivos que você altera):**
- `server/sources/zeroclaw/source.ts`
- `server/sources/zeroclaw/source.test.ts`
- `CHANGELOG.md`

**Fora (não toque):**
- `server/sources/zeroclaw/connector.ts` — a reconexão e a espera exponencial já estão certas; mudar o prazo HTTP
  ou criar novas tentativas no conector não é necessário com a regra acima.
- `server/model/office.ts` — o texto "encerrou a sessão" e `closeMain` ficam como estão; o plano só deixa de
  chamá-lo em falha passageira.
- `server/messages/registry.ts` e `server/messages/zeroclaw.ts` — a fila já espera socket caído com o agente
  presente (ver "Estado atual").
- Clientes Zaplaud e a página.

## Fluxo git

- `git worktree add /tmp/habblaud-156 -b advisor/156-zeroclaw-falha-passageira producao` a partir do clone de
  desenvolvimento (`/home/anderson/Desenvolvimento/agentes/habblaud`). Nunca trabalhe em `~/apps/habblaud`
  (produção). Rode `npm ci` no worktree.
- Commits convencionais em português, por exemplo:
  `fix(zeroclaw): falha passageira do gateway não encerra os agentes`.
- Sem push, merge nem deploy (publicar nos tenants é do operador).

## Passos

### Passo 1: testes primeiro

Em `server/sources/zeroclaw/source.test.ts`:

1. `setup()` (`:22-38`) passa a aceitar opções da fonte e repassá-las:
   ```ts
   async function setup(options: Pick<ZeroClawSourceOptions, 'disconnectGraceMs'> = {}) {
     ...
     source = new ZeroClawSource({ accounts, office, connector, mirror, ...options });
   ```
   Importe o tipo: `import { ZeroClawSource, type ZeroClawSourceOptions } from './source';`.
2. Reescreva o teste `'queda HTTP remove presença mas preserva histórico e intenção'` (`:201-213`) com o nome
   `'falha HTTP passageira não tira a sessão do escritório'`: mesmo roteiro, mas depois do primeiro `poll()` espere
   `toMatchObject({ ok: false, sessions: 1 })`, `expect(s.office.get(id)?.status).not.toBe('offline')` (com
   `const id = \`zeroclaw:${s.source.accountId}:${SID}\``) e um `vi.spyOn(s.office, 'closeMain')` criado antes do
   `poll()` que **não** foi chamado. Mantenha as asserções de intenção (`connector.session(SID)`) e histórico, e o
   segundo `poll()` com `sessions` 1.
3. Novo teste `'socket que cai e volta não encerra a sessão'`: `setup()`; `openSession(open)`; `flush()`;
   `const close = vi.spyOn(s.office, 'closeMain')`; `s.gateway.connections[0].drop()`;
   `await vi.waitFor(() => expect(s.gateway.connections).toHaveLength(2), { timeout: 4000 })`;
   `await settled(s.source, () => s.connector.session(SID)?.connected === true)`; `await s.source.poll()`;
   espere `close` não chamado e status diferente de `'offline'`. (Modelo de queda e reconexão: o teste
   `'recupera HTTP depois da reconexão'`, `:87-117`.)
4. Novo teste `'socket que não volta sai depois da carência'`: `setup({ disconnectGraceMs: 0 })`; abra e
   `flush()`; `s.gateway.options.status = 503` (a reconexão falha na consulta HTTP); `drop()`;
   `await vi.waitFor(() => expect(s.connector.session(SID)?.connected).toBe(false))`; `await s.source.flush()`;
   `await s.source.poll()`; espere `s.office.get(id)?.status` igual a `'offline'`.

**Verificação**: `npx vitest run server/sources/zeroclaw/source.test.ts` → falham exatamente os testes dos itens 2
e 3 (o 4 já passa hoje, porque hoje a queda tira o agente na hora); typecheck falha só pela opção
`disconnectGraceMs` ainda inexistente — se preferir, faça o passo 2 antes de rodar.

### Passo 2: presença segue o socket, com carência

Em `server/sources/zeroclaw/source.ts`:

1. `Tracker` (`:11`) ganha `lostSince?: number` (quando o socket caiu sem ser pedido).
2. `ZeroClawSourceOptions` (`:12-18`) ganha `disconnectGraceMs?: number;` e, no topo do arquivo, exporte:
   ```ts
   /** Socket que caiu sem ser pedido: a sessão fica no escritório enquanto o conector reconecta. */
   export const DISCONNECT_GRACE_MS = 60_000;
   ```
3. `poll()`: chame `this.expireLost();` logo depois de `if (this.stopped) return;` (antes do `try`), e troque o
   `catch` por:
   ```ts
       } catch {
         // HTTP lento ou fora não prova que a conversa acabou: a presença segue o socket de cada sessão.
         this.reachable = false;
         this.diagnostic('ZeroClaw: gateway indisponível');
       }
   ```
4. Novo método, perto de `schedule()`:
   ```ts
   /** Quem perdeu o socket há mais que a carência sai do escritório (o conector desistiu ou ainda não conseguiu). */
   private expireLost(): void {
     const now = Date.now();
     for (const t of this.trackers.values()) {
       if (!t.present || t.lostSince === undefined || now - t.lostSince < (this.opts.disconnectGraceMs ?? DISCONNECT_GRACE_MS)) continue;
       t.present = false;
       t.lostSince = undefined;
       this.opts.office.closeMain(t.id);
     }
   }
   ```
5. `enter()`: logo depois de `if (!t || !session.cwd || !session.connected) return;`, acrescente
   `t.lostSince = undefined;` (reconectou; vale também para o `poll()`, que chama `enter` para sessões conectadas).
6. Bloco `session-close` em `event()` (`:178-183`) passa a ser:
   ```ts
       if (event.type === 'session-close') {
         if (!event.intentional) {
           // Queda do socket: o conector reconecta sozinho; a presença fica até a carência vencer (expireLost).
           this.reachable = false;
           this.error = 'ZeroClaw: sessão desconectada';
           if (t.present) t.lostSince ??= Date.now();
           return;
         }
         t.present = false;
         t.lostSince = undefined;
         if (!event.replacement) this.opts.office.closeMain(t.id);
         return;
       }
   ```
   `stop()` (`:76-82`) não muda: encerrar a fonte continua tirando todos.
7. **Emenda do revisor (2026-11-26, depois da primeira execução)**: sem o `closeMain`, a queda do socket deixa de
   avisar os clientes, e `server/messages/zeroclaw.test.ts:705-718` falha em `expect(s.office.commit().changed).toBe(true)`:
   `registry.canMessage` vira falso, mas o snapshot não é marcado como alterado, então a página e o Zaplaud
   continuariam mostrando o agente como apto a receber mensagens. Use o método público que já existe,
   `Office.markDirty()` (`server/model/office.ts:247`), sem editar `office.ts`:
   - no ramo `!event.intentional` do bloco `session-close`, depois de marcar `lostSince`: `this.opts.office.markDirty();`
   - em `enter()`, troque `t.lostSince = undefined;` por
     `if (t.lostSince !== undefined) { t.lostSince = undefined; this.opts.office.markDirty(); }`
   Em `source.test.ts`, no teste do socket que cai e volta, acrescente: `office.commit()` antes da queda, e depois
   da queda `expect(office.commit().changed).toBe(true)`; idem depois da volta.
8. **Segunda emenda do revisor (2026-11-26)**: a cada reconexão o conector chama `beforeOpen`, que é
   `source.prepare()` (`connector.ts`, `establish`), e `prepare()` troca o tracker por um novo, com `present: false`
   e sem `lostSince`. Consequências: o `markDirty()` de `enter()` (item 7) nunca dispara na volta; e, se o
   handshake falhar depois do `prepare()`, o tracker novo não tem `lostSince`, `expireLost()` o pula e o agente
   fica no escritório para sempre. A carência tem de sobreviver à troca do tracker. Só em `source.ts`:
   - `prepare()`: o tracker novo herda só a carência do anterior:
     `const tracker: Tracker = { id, state: createTranscriptState(), present: false, backlog: [], lostSince: this.trackers.get(input.sessionId)?.lostSince };`
     (`present` continua `false`: `enter()` segue chamando `addMain` e reaplicando o backlog, como hoje).
   - `expireLost()`: itere `for (const [sessionId, t] of this.trackers)`, pule só quem tem `lostSince === undefined`
     ou ainda dentro da carência (tire o `!t.present` da condição), zere `present` e `lostSince`, e chame
     `closeMain(t.id)` **somente se** `this.opts.office.get(t.id)?.sessionId === sessionId` (depois de um `/new`
     o mesmo personagem pode estar em outra sessão).
   - `stop()`: troque `if (t.present)` por `if (t.present || t.lostSince !== undefined)`, e zere os dois campos.
   - o resto do item 7 fica como está.
   Em `source.test.ts`, além do teste "cai e volta" (que agora deve passar na asserção depois da volta), acrescente
   um teste: o socket cai, o gateway aceita o HTTP mas recusa o handshake (ou o socket não volta), a carência
   vence e o agente sai do escritório (`office.get(id)?.status` vira `offline` ou o agente some, como no teste da
   carência que já existe). Se o falso do gateway não permitir recusar só o handshake, PARE e relate.

**Verificação**: `npm run typecheck` sai com 0; `npx vitest run server/sources/zeroclaw/source.test.ts` → todos
passam, incluindo os 2 novos e o reescrito.

### Passo 3: fila e entrega continuam certas

Nenhuma edição. Rode a suíte da fila ZeroClaw, que cobre queda de socket com mensagem na fila
(`server/messages/zeroclaw.test.ts:259-269` espera `failed` por perda de continuidade, `:707-718` espera
`canMessage` falso durante a queda e verdadeiro depois) e a rota HTTP com socket caído
(`server/messages/http.test.ts:480-497`, espera 409).

**Verificação**: `npx vitest run server/sources/zeroclaw server/messages/zeroclaw.test.ts server/messages/http.test.ts`
→ todos passam.

### Passo 4: CHANGELOG e suíte completa

Em `CHANGELOG.md`, seção `## [Não lançado]`, subseção `### Corrigido` (a primeira, hoje na linha 216), acrescente:

```markdown
- **ZeroClaw:** uma falha passageira do gateway (consulta lenta, reinício rápido, socket que cai e volta) não tira
  mais os agentes do escritório nem anuncia «encerrou a sessão», e as mensagens na fila esperam a reconexão em vez de
  falhar com «o agente saiu do escritório». A conversa só sai do escritório depois de 1 minuto sem reconectar.
```

**Verificação**: `npm run typecheck`, `npm test` e `npm run i18n:check -- --strict` saem com 0.

## Plano de testes

Em `server/sources/zeroclaw/source.test.ts` (modelo: os próprios testes do arquivo, com `startTestGateway`):

- Reescrito: falha HTTP (503 em `/api/sessions`) → fonte `ok: false`, sessão continua presente, `closeMain` não é
  chamado; HTTP volta → `ok` de novo.
- Novo: socket cai e reconecta → `closeMain` nunca chamado, status nunca `offline`.
- Novo: socket cai e não reconecta (`disconnectGraceMs: 0`, gateway em 503) → próximo `poll()` põe o agente
  `offline`.
- Sem mudança e precisam continuar passando: "replacement conserva handle" (troca não fecha), "transporta
  prompt..." (`closeSession` pedido põe `offline`), "equilibra boot".

## Critérios de conclusão

- [ ] `npm run typecheck` sai com 0
- [ ] `npm test` sai com 0, com os 2 testes novos e o reescrito passando
- [ ] `npm run i18n:check -- --strict` sai com 0
- [ ] `grep -n "closeMain" server/sources/zeroclaw/source.ts` mostra exatamente 3 chamadas: `stop()`,
  `expireLost()` e o fechamento pedido em `event()`
- [ ] `grep -n "DISCONNECT_GRACE_MS = 60_000" server/sources/zeroclaw/source.ts` encontra a constante
- [ ] `CHANGELOG.md` tem a linha nova em "Não lançado › Corrigido"
- [ ] `git status` mostra só os 3 arquivos do escopo

## Condições de PARADA

- Algum teste de `server/messages/zeroclaw.test.ts` ou `server/messages/http.test.ts` passar a falhar: a fila
  depende de presença de um jeito que este plano não previu; relate qual e por quê, não mude a fila.
- O conector emitir `session-close` com `intentional: false` em algum caminho que **não** seja queda de socket
  (confira `grep -n "intentional: false" server/sources/zeroclaw/connector.ts`; hoje só `disconnect`, `:291`).
- O teste da carência só passar com `sleep`/espera real de 60 s ou com relógio falso no gateway: o teste deve usar
  `disconnectGraceMs: 0`.
- Precisar mudar `office.ts`, `registry.ts` ou `connector.ts`.

## Notas de manutenção

- Durante a carência o agente aparece com o último status (pode ficar "trabalhando" se caiu no meio do turno); a
  continuidade perdida é resolvida pelo conector ao reconectar (`refreshTurnState`). Se o dono quiser ver "sem
  conexão" no personagem, é um status novo no escritório e nos clientes — fora deste plano.
- Quando a carência vence, o aviso continua "encerrou a sessão". Um texto próprio para "perdeu a conexão" exigiria
  `tr()` novo, traduções e os dois clientes Zaplaud; deixado de fora de propósito.
- O revisor deve conferir que `lostSince` só é definido para `t.present` e que toda volta (`enter`) e todo
  fechamento pedido o limpam; senão uma sessão reaberta poderia expirar sozinha.
- Plano 158 acrescenta `await this.opts.connector.start();` no início do `try` do `poll()`; com este plano, uma
  falha ali também só marca a fonte fora, sem tirar ninguém.
