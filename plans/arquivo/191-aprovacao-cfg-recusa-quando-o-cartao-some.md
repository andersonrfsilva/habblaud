# Plan 191: Aprovação de `cfg://` pelo Zaplaud recusa a mudança quando o cartão expira ou some, em vez de travar o turno

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 191 em `plans/README.md`.
>
> **Drift check (rode primeiro)**: `git -C ~/Desenvolvimento/agentes/habblaud diff --stat b9f1cbed..HEAD -- mod/habblaud-omp/habblaud.ts server/test/omp-extension.test.ts`
> Se mudou, compare com os trechos de "Estado atual"; divergência no bloco `cfg:approval` ou em `poll()` = STOP.

## Status

- **Priority**: P1
- **Effort**: S
- **Risk**: LOW
- **Depends on**: none
- **Category**: bug
- **Planned at**: commit `b9f1cbed`, 2026-12-17
- **Origem**: auditoria Codex 2026-12-10 a 16, achado GAP-1 (MED)

## Why this matters

Quando o agente do omp pede para mudar uma configuração (`cfg://`), o omp abre um diálogo no terminal e emite o
evento `cfg:approval`; a extensão do Habblaud registra um cartão de permissão que aparece no Zaplaud. Se ninguém
decide no Zaplaud, o cartão expira em 300 s (ou é solto pelo servidor) e a extensão simplesmente para de esperar,
sem chamar `respond()`. Como o `ask.timeout` do omp é 0 por padrão, o diálogo do terminal espera para sempre: o turno
fica preso num diálogo que o usuário remoto não vê, o mesmo sintoma que o recurso existia para resolver, só que 5
minutos depois. Com este plano, cartão expirado ou solto vira recusa (`respond(false)`), o turno segue e o agente pode
pedir de novo.

## Current state

- `mod/habblaud-omp/habblaud.ts` — extensão do omp carregada pelo Habblaud. Trechos (HEAD `b9f1cbed`):

```ts
// mod/habblaud-omp/habblaud.ts:79
export const DECISION_UI_MS = 300_000;

// :1014-1021  (tipo Outcome)
type Outcome =
  | { kind: 'habblaud'; allowed: boolean; message?: string }
  | { kind: 'answer'; answers: AskAnswer[] }
  | { kind: 'terminal'; allowed: boolean }
  | { kind: 'timeout' }
  /** O Habblaud largou o pedido (página fechada, pedido desconhecido). */
  | { kind: 'gone' };

// :1852-1881  poll(): devolve undefined só quando o sinal aborta; 404 → gone; released/expired → timeout;
//              released/outro motivo → gone; decided sem allow/deny/answer → gone.

// :1888-1913
  pi.events?.on('cfg:approval', async (data) => {
    const { sessionId, cwd, request: change, timeout, signal, respond } = data as { ... };
    if (signal.aborted || sessionId !== deps.shared.mainSessionId) return;
    ...
    }, cwd, timeout ?? DECISION_UI_MS))?.id;
    if (!id) return;
    try {
      const outcome = await poll(id, signal);
      if (outcome?.kind === 'habblaud') respond(outcome.allowed);
    } finally {
      if (signal.aborted) await withdraw(id);
    }
  });
```

- Lado do omp (fork em `~/Desenvolvimento/oss/oh-my-pi`, só leitura para este plano):
  `packages/coding-agent/src/modes/interactive-mode.ts` (`#promptCfgChange`, ~linhas 6657-6708). O `respond` só tem
  efeito se o diálogo ainda está aberto:

```ts
respond: (allowed: boolean) => {
    if (!approvalSignal.aborted && !timedOut) remote.resolve(allowed === true ? CFG_APPROVE_ONCE : CFG_DENY);
},
```

  Quando o terminal responde primeiro, `pending.abort()` aborta `approvalSignal`; então chamar `respond(false)` depois
  é inofensivo (não muda a decisão do terminal). "Dismissal, a turn abort or a stop denies" (comentário do método):
  recusar é o comportamento seguro do próprio omp.
- Motivos de soltura no servidor: `server/permissions/registry.ts:101`
  `'terminal' | 'answered' | 'expired' | 'orphan' | 'gone' | 'unwatched' | 'shutdown'`.
- Teste existente que serve de molde: `server/test/omp-extension.test.ts:1077-1097`
  (`it.each(['allow', 'deny'])('encaminha aprovação de cfg:// e devolve %s sem o modo de decisão', ...)`), que usa
  `setup({ home, shared: { mainSessionId: 'sess-1' }, pi: { events: { on } }, answer })` e captura `respond` num array.
- Convenções: comentários em português, curtos; mudança visível entra em `CHANGELOG.md` → "## [Não lançado]".

## Commands you will need

| Purpose | Command (na raiz do repo) | Expected on success |
|---|---|---|
| Testes do arquivo | `npx vitest run server/test/omp-extension.test.ts` | todos passam |
| Typecheck | `npm run typecheck` | exit 0 |
| Suíte Node | `npm test` | exit 0 |

## Scope

**In scope**:
- `mod/habblaud-omp/habblaud.ts` (só o handler `cfg:approval`)
- `server/test/omp-extension.test.ts` (testes novos ao lado do teste de cfg existente)
- `CHANGELOG.md` (uma linha em "Corrigido")
- `plans/README.md` (só a linha do 191)

**Out of scope**:
- `~/Desenvolvimento/oss/oh-my-pi/**` — o default `ask.timeout = 0` e o teste do lado do omp (achado GAP-2) são de
  outro repositório.
- `decide()` e o modo de decisão de ferramentas (mesmo arquivo): lá, `gone` com UI deixa a decisão com o terminal de
  propósito, porque o diálogo é o da própria extensão.
- O caso "Habblaud fora do ar no registro" (`if (!id) return;`): sem cartão remoto, o usuário remoto nunca soube do
  pedido; mudar isso é decisão de produto, não deste plano.
- Arquivos não commitados de outros agentes em `git status` (ex.: notas, SSE): não edite nem inclua no commit.

## Git workflow

- Único checkout `~/Desenvolvimento/agentes/habblaud`, único branch `main`. Proibido: branch, worktree, `git stash`,
  `isolated`, `push --force`, `reset --hard`.
- `git status --short` antes de começar; arquivos sujos que não são seus ficam intactos.
- Commit pelo namespace `commit` do eval, só os seus arquivos:
  `d = await commit.draft(); await d.only("mod/habblaud-omp/habblaud.ts", "server/test/omp-extension.test.ts", "CHANGELOG.md", "plans/README.md"); await d.commit("fix(omp): cartão de cfg:// expirado recusa em vez de travar o diálogo", ["- respond(false) quando o pedido expira ou some no Habblaud (GAP-1)"])`.
- Sem push, tag ou deploy fora do Passo 4.

## Steps

### Step 1: Teste que falha hoje

Em `server/test/omp-extension.test.ts`, logo depois do `it.each(['allow', 'deny'])` de cfg (linha ~1097), acrescente
um `it.each` com as respostas do `/wait` que hoje não chamam `respond`:

- `{ status: 'released', reason: 'expired' }` (vira `timeout`)
- `{ status: 'released', reason: 'gone' }` (vira `gone`)
- resposta HTTP 404 no `/wait` (vira `gone`)

Para cada caso, espere `decisions` igual a `[false]`. Use o mesmo `setup` do teste vizinho (copie a forma de
`answer`; para o 404, devolva `{ status: 404, json: {} }` — confira o formato aceito por `fakeHabblaud` no topo do
arquivo, função usada em `setup`, linha ~64). Acrescente um caso de controle: com `signal` já abortado depois do
registro (crie um `AbortController`, faça o `/wait` responder `'hang'` e aborte), `decisions` fica `[]`.

**Verify**: `npx vitest run server/test/omp-extension.test.ts -t "cfg"` → os 3 casos novos falham (recebem `[]`), o
de controle e os antigos passam.

### Step 2: Recusar quando não houve decisão

No handler `cfg:approval` (`habblaud.ts:1907-1909`), troque

```ts
      const outcome = await poll(id, signal);
      if (outcome?.kind === 'habblaud') respond(outcome.allowed);
```

por

```ts
      const outcome = await poll(id, signal);
      // Cartão expirado ou solto sem decisão: recusa, senão o diálogo do terminal (ask.timeout 0) espera para sempre.
      if (outcome) respond(outcome.kind === 'habblaud' && outcome.allowed);
```

`outcome` só é `undefined` quando o `signal` abortou (o terminal respondeu ou o turno parou); aí não há o que
responder. `answer` (resposta de pergunta num pedido que não é pergunta) também vira recusa.

**Verify**: `npx vitest run server/test/omp-extension.test.ts` → todos passam.

### Step 3: Typecheck, suíte, CHANGELOG, commit

Em `CHANGELOG.md` → "## [Não lançado]" → "### Corrigido" (crie no formato das vizinhas se faltar): "Mudança de
configuração do omp pedida pelo agente não trava mais o turno quando o cartão de aprovação expira no Zaplaud: a mudança
é recusada e o agente pode pedir de novo."

**Verify**: `npm run typecheck` → exit 0; `npm test` → exit 0; `git show --stat HEAD` → só os arquivos do escopo.

### Step 4: Publicar (ação de produção) — STOP: peça autorização ao dono antes de rodar

A extensão em uso vem do snapshot publicado (`~/.local/share/habblaud/current/mod/habblaud-omp/habblaud.ts`). Só com
autorização expressa do dono:

```bash
cd ~/Desenvolvimento/agentes/habblaud
git push origin main
tag=$(~/Desenvolvimento/_geral/release.sh tag "$PWD" "cfg:// recusa quando o cartão expira (GAP-1)")
git push origin "$tag"
prev=$(readlink ~/.local/share/habblaud/current); prev=${prev#releases/}
deploy/podman/deploy.sh "$tag"
```

Rollback: `deploy/podman/deploy.sh "$prev"`. Salas do omp abertas só pegam a extensão nova ao reiniciar (`/restart`);
reiniciar sessões do dono também exige autorização.

**Verify**: `curl -fsS http://127.0.0.1:4747/api/health` → ok;
`grep -c "if (outcome) respond(outcome.kind === 'habblaud' && outcome.allowed)" ~/.local/share/habblaud/current/mod/habblaud-omp/habblaud.ts` → `1`.

## Test plan

- Novos, em `server/test/omp-extension.test.ts`, modelados no teste de cfg em `:1077-1097`:
  1. `released/expired` → `respond(false)`;
  2. `released/gone` → `respond(false)`;
  3. `/wait` 404 → `respond(false)`;
  4. controle: sinal abortado → `respond` não é chamado.
- Os dois casos antigos (`allow` → `[true]`, `deny` → `[false]`) continuam passando.
- Verificação: `npx vitest run server/test/omp-extension.test.ts` → todos passam, com 4 testes novos.

## Done criteria

- [ ] `npm run typecheck` exit 0
- [ ] `npm test` exit 0; os 4 testes novos existem e passam
- [ ] `grep -n "if (outcome?.kind === 'habblaud') respond(outcome.allowed);" mod/habblaud-omp/habblaud.ts` → sem resultado
- [ ] Nenhum arquivo fora do escopo modificado por você (`git status --short` igual ao do início, mais os seus)
- [ ] Linha do 191 em `plans/README.md` atualizada

## STOP conditions

- O bloco `cfg:approval` ou `poll()` não bate com os excertos (drift).
- O `respond` do omp, relido em `interactive-mode.ts`, não tem mais a guarda `!approvalSignal.aborted && !timedOut`
  (então `respond(false)` tardio poderia sobrescrever a decisão do terminal).
- Algum teste antigo de `omp-extension.test.ts` passa a falhar depois do Passo 2.

## Maintenance notes

- Se o omp passar a ter `ask.timeout` diferente de 0 por padrão, o prazo do cartão continua `timeout ?? DECISION_UI_MS`;
  o omp então recusa por conta própria, e o `respond(false)` vira redundante, não errado.
- Um reinício do servidor do Habblaud com o cartão aberto (404 no `/wait`) agora recusa a mudança. É o lado seguro;
  se o dono preferir que o terminal continue decidindo nesse caso, trate `gone` por motivo (`shutdown`) aqui.
- Achado relacionado não coberto: GAP-2 (teste do caminho `cfg:approval` no repositório do omp).
