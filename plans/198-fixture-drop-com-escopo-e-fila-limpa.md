# Plan 198: `drop-next-response` só derruba o POST que o teste pediu, e `uncertainSendAsksBeforeResending` começa com a fila do agente vazia

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 198 em `plans/README.md`.
>
> **Drift check (rode primeiro)**: `git -C ~/Desenvolvimento/agentes/habblaud diff --stat 27b7c6f7..HEAD -- server/test/android-fixture.ts server/test/android-fixture.test.ts android/app/src/androidTest/java/br/com/xlinx/habblaud/FixtureUiInstrumentedTest.kt server/messages/registry.ts`
> Se mudou, compare com "Estado atual"; divergência = STOP.

## Status

- **Priority**: P3
- **Effort**: S
- **Risk**: LOW (só fixture de teste e um teste instrumentado; nada de produto)
- **Depends on**: none. **Os passos 1 e 6 rodam no emulador e exigem autorização expressa do dono.** Os passos 2-5
  rodam sem aparelho.
- **Category**: tests
- **Planned at**: commit `27b7c6f7`, 2026-12-17
- **Origem**: execução do plano 197 em 2026-12-17 (laço de 50 rodadas do par
  `uncertainSendAsksBeforeResending` + `systemBackReturnsToSessionsThenExits` com a mesma fixture)

## Why this matters

`uncertainSendAsksBeforeResending` arma o comando de fixture `drop-next-response` e depois toca em enviar. O comando
vale para **o próximo POST com resposta 2xx, de qualquer rota**, e só é consumido quando um POST desses termina.
Quando o envio da mensagem não acontece, ou volta com erro, o comando fica armado. O próximo POST bem-sucedido perde
a resposta, e esse POST costuma ser o login do `@Before prepare()` do teste seguinte. Resultado: um teste falha e leva
o seguinte junto, com uma mensagem enganosa ("Fixture indisponível ou login falhou"). No laço do plano 197 isso
aconteceu em 13 de 50 rodadas. A causa provável da falha inicial é a fila de mensagens do agente cheia (limite de 5,
explicado abaixo), e ela só aparece com a fixture reaproveitada. Na suíte completa não apareceu, mas qualquer teste
novo que dependa de POST vira alvo do mesmo vazamento. Com este plano, o comando só pega a rota pedida e vale para
uma única requisição, e o teste começa com a fila do agente vazia.

## Current state

### Evidência (saídas em `dados/hb-trava/`, ignorado pelo git)

O laço rodou 50 vezes
`adb shell am instrument -w -r -e fixture true -e fixtureLocalPort $PORT -e class "$T#uncertainSendAsksBeforeResending,$T#systemBackReturnsToSessionsThenExits" br.com.xlinx.habblaud.test/androidx.test.runner.AndroidJUnitRunner`,
com uma única fixture `android-smoke` de pé o tempo todo (`dados/hb-trava/run-N.txt`, rodadas de 8-22 s):

| Resultado | Rodadas | Quantas |
|---|---|---|
| `OK (2 tests)` | 1, 2, 6, 14, 17, 22, 25, 31, 33, 36, 38, 41, 43, 49 | 14 |
| `uncertainSend…` falha em `:833` **e** `systemBack…` falha no `prepare` (`:175`) com `IOException: unexpected end of stream` | 4, 8, 15, 19, 23, 26, 32, 34, 37, 39, 42, 44, 50 | 13 |
| só `systemBack…` falha em `:395` (`ComposeTimeoutException`) | as outras 23 | 23 |

A terceira linha é outro defeito e fica fora deste plano (ver "Out of scope"). Trecho de `dados/hb-trava/run-4.txt`:

```
1) uncertainSendAsksBeforeResending(br.com.xlinx.habblaud.FixtureUiInstrumentedTest)
androidx.compose.ui.test.ComposeTimeoutException: Condition still not satisfied after 15000 ms
	at br.com.xlinx.habblaud.FixtureUiInstrumentedTest.uncertainSendAsksBeforeResending(FixtureUiInstrumentedTest.kt:833)
2) systemBackReturnsToSessionsThenExits(br.com.xlinx.habblaud.FixtureUiInstrumentedTest)
java.lang.AssertionError: Fixture indisponível ou login falhou; inicie android-smoke e configure adb reverse tcp:14748 tcp:14748.
	at br.com.xlinx.habblaud.FixtureUiInstrumentedTest$prepare$2.invokeSuspend(FixtureUiInstrumentedTest.kt:175)
Caused by: java.io.IOException: unexpected end of stream on http://127.0.0.1:14748/...
```

### O comando na fixture

`server/test/android-fixture.ts` (fixture Node que `scripts/android-smoke.ts` sobe; porta remota 14748 com login, e
uma porta local sem login para `/api/fixture/stats` e `/api/fixture/command`):

```ts
// :336
  let drop = false;
// :359-368 — no handler da porta remota, embrulha TODO POST
    if (req.method === 'POST') {
      const end = res.end.bind(res);
      res.end = ((...args: Parameters<typeof res.end>) => {
        if (drop && res.statusCode >= 200 && res.statusCode < 300) {
          drop = false;
          res.destroy();
          return res;
        }
        return end(...args);
      }) as typeof res.end;
    }
// :622 — comandos chegam por stdin ou POST /api/fixture/command na porta local
      else if (command === 'drop-next-response') { drop = true; result = { ok: true }; }
```

- `fixtureCommand` (linha 487) divide a linha em `const [command, agentId, kind] = line.trim().split(/\s+/)`. O
  segundo token chega como `agentId`.
- `/api/fixture/command` é atendido pelo servidor local (linhas 450-465), que não passa pelo embrulho. O POST do
  próprio comando nunca é derrubado.
- Gravação das requisições (linhas 343-357): `messageRequests` registra `status` no evento `finish` da resposta. Uma
  resposta destruída não emite `finish`, então o POST derrubado só aparece no contador `posts['/api/messages']`.
- Contrato documentado em outro diretório (fora do escopo, só para não quebrar):
  `zaplaud-rs/docs/contrato/03-telas-e-fixture.md:445` descreve o comando sem argumento ("próximo POST 2xx; um POST
  não-2xx não consome"). Por isso o comando **sem argumento continua igual** e o escopo entra por um argumento novo.
- Comando existente que esvazia a fila de um agente, `server/test/android-fixture.ts:667-672`:

```ts
      } else if (command === 'deliver' || command === 'fail') {
        const agent = office.get(agentId);
        if (!agent) throw new Error('Unknown agent');
        const inbox = messages.inbox({ session: agent.sessionId, account: agent.account });
        messages.ack({ session: agent.sessionId, results: inbox.map(item => ({ id: item.id, ok: command === 'deliver', ... })) });
```

- O agente do teste é `fixture:claude`, sessão `00000000-0000-4000-8000-000000000001` (linha 46), a mesma `key` do
  `FixtureUiInstrumentedTest` (linha 82).

### Por que o envio falha no laço (hipótese principal, a confirmar no Passo 1)

`server/messages/registry.ts`:

```ts
// :37
export const QUEUED_TIMEOUT_MS = 60_000;
// :46
export const MAX_OPEN = 5;
// :385 (send)
    if (this.openCount(agentId) >= MAX_OPEN) return { error: 'too-many' };
```

`server/messages/http.ts:72-73` transforma `too-many` em **HTTP 429**. Na fixture ninguém busca a fila do
`fixture:claude`, então cada mensagem fica aberta até expirar em 60 s. Cada rodada do teste deixa 2 mensagens abertas:
a do envio "perdido", que o servidor aceitou, e "Uma mensagem nova". Com rodadas de 8-22 s, a fila chega a 5 a cada
2-3 rodadas. Aí o envio volta 429: o app não mostra "envio incerto" (`:833` estoura), o 429 não consome o
`drop`, e o login seguinte perde a resposta. Depois que as mais antigas expiram, a fila esvazia e o ciclo recomeça. A
periodicidade da tabela acima bate com isso, mas nada foi medido: é [INFERÊNCIA] até o Passo 1.

### O teste

`android/app/src/androidTest/java/br/com/xlinx/habblaud/FixtureUiInstrumentedTest.kt:820-849`:

```kotlin
    @Test fun uncertainSendAsksBeforeResending() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
        compose.onNodeWithTag("message-input").performTextInput("Pedido fictício com resposta perdida")
        val send = compose.onNodeWithTag("message-send")
        val enabledSend = hasTestTag("message-send") and isEnabled()
        compose.waitUntil(15_000) { compose.onAllNodes(enabledSend).fetchSemanticsNodes().isNotEmpty() }
        fun messagePosts() = fixture("/api/fixture/stats").getJSONObject("posts").getInt("/api/messages")
        val before = messagePosts()
        fixtureCommand("drop-next-response")
        send.performClick()

        val unknown = hasTestTag("message-status-unknown")
        compose.waitUntil(15_000) {                                   // :832-835, a falha inicial é aqui (:833)
            compose.onAllNodes(unknown).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodes(enabledSend).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(before + 1, messagePosts())
        ...
        send.performClick()
        compose.waitUntil(15_000) { messagePosts() == before + 2 }
        compose.onNodeWithText(warning).assertDoesNotExist()
    }
```

`fixtureCommand(command)` (linha 102) faz POST em `/api/fixture/command` na porta local. É o único uso de
`drop-next-response` no repositório fora da doc do `zaplaud-rs` (`rg -n drop-next-response --glob '!**/build/**'`).

### Teste da fixture (sem aparelho)

`server/test/android-fixture.test.ts` sobe a fixture de verdade (`laboratory`, linhas 19-69). Os comandos vão por
`command(line)` (stdin), as requisições por `fetch` em `base` (a porta local; ela repassa ao handler da porta remota
sem login, linhas 466-468). Molde: o teste `http-summaries` nas linhas 112-133.

## Commands you will need

| Purpose | Command (na raiz do repo) | Expected on success |
|---|---|---|
| Teste da fixture | `npx vitest run server/test/android-fixture.test.ts` | todos passam |
| Tipos | `npm run typecheck` | exit 0 |
| Compilar o teste Android | `cd android && ./gradlew :app:compileDebugAndroidTestKotlin` | `BUILD SUCCESSFUL` |
| Instalar (emulador, autorizado) | `cd android && ./gradlew :app:installDebug :app:installDebugAndroidTest` | `BUILD SUCCESSFUL` |

## Scope

**In scope**:
- `server/test/android-fixture.ts` (comando `drop-next-response <rota>|off` e o embrulho)
- `server/test/android-fixture.test.ts` (casos novos)
- `android/app/src/androidTest/java/br/com/xlinx/habblaud/FixtureUiInstrumentedTest.kt` (só
  `uncertainSendAsksBeforeResending`)
- `dados/hb-198/` (ignorado pelo git): saídas dos passos 1 e 6
- `plans/README.md` (só a linha do 198)

**Out of scope**:
- `server/messages/**` (produto). O limite de 5 e o prazo de 60 s são regra do produto; o teste se adapta.
- `zaplaud-rs/**`, inclusive a doc do contrato (bloqueado pelo dono). O comando sem argumento não muda, para a doc
  continuar certa.
- A falha em `:395` de `systemBackReturnsToSessionsThenExits` (23 de 50 rodadas: a Activity não chega a `DESTROYED`
  em 15 s depois do segundo voltar). É outro defeito, sem relação com o `drop`; fica anotado na linha do 198 para o
  dono decidir se vira plano.
- `@Before`/`@After` com reset global da fixture. Com o escopo por rota e o consumo por requisição, o vazamento some
  sem estado novo; um reset geral seria código a mais.
- Qualquer aparelho físico (o tablet `10.10.10.181:5555` está no `adb` do homex). Só o emulador `habblaud034`.

## Git workflow

- Único checkout `~/Desenvolvimento/agentes/habblaud`, único branch `main`. Proibido: branch, worktree, `git stash`,
  `isolated`, `push --force`, `reset --hard`.
- `git status --short` antes de começar; arquivos sujos que não são seus ficam intactos.
- Commit pelo namespace `commit` do eval, só as suas linhas:
  `d = await commit.draft(repo="/home/anderson/Desenvolvimento/agentes/habblaud"); await d.only("server/test/android-fixture.ts", "server/test/android-fixture.test.ts", "android/app/src/androidTest/java/br/com/xlinx/habblaud/FixtureUiInstrumentedTest.kt", "plans/README.md"); print(d); await d.commit("test(android): drop-next-response por rota e fila do agente vazia no envio incerto", ["- o drop não vaza para o login do teste seguinte; 429 da fila cheia some no laço"])`.
- Sem push, tag ou deploy.
- Nunca imprima segredos. As credenciais `android-test` da fixture são fictícias; não leia `~/.habblaud`.

## Steps

### Step 1 (STOP sem autorização): confirmar a hipótese do 429 com o código atual

**Só com autorização expressa do dono nesta sessão** para usar o emulador. Sem ela, pule para o Passo 2 e anote
"hipótese do 429 não confirmada no aparelho" na linha do 198.

Antes de editar qualquer arquivo, use o laço do plano 197 (`plans/197-instrumentado-que-trava-no-before.md`, Passo
2, itens 1-5). Não precisa de `adb root`. Saídas vão em `dados/hb-198/` em vez de `dados/hb-trava/`. Rode até 15
rodadas e pare na primeira com `FixtureUiInstrumentedTest.kt:833` no arquivo. Logo depois, sem reiniciar a fixture:

```bash
curl -s "http://127.0.0.1:$PORT/api/fixture/stats" | jq '{posts: .posts["/api/messages"], status: [.messageRequests[-6:][].status]}' | tee dados/hb-198/stats-833.json
```

**Verify**: `status` contém `429`, o que confirma a hipótese. Se não contém, anote os status vistos e **STOP**: a
causa da `:833` é outra, e o Passo 4 (esvaziar a fila) não se justifica. Os passos 2-3 continuam válidos; relate antes
de seguir. Ao terminar, feche a fixture, `adb reverse --remove-all`, e deixe o emulador de pé só se for para o Passo 6.

### Step 2: comando com rota e consumo por requisição

Em `server/test/android-fixture.ts`:

1. Linha 336: troque `let drop = false;` por

```ts
  // true: próximo POST 2xx de qualquer rota (contrato antigo); string: só a próxima requisição POST dessa rota.
  let drop: boolean | string = false;
```

2. Linhas 359-368: o embrulho passa a decidir **na chegada** da requisição quando o comando tem rota:

```ts
    if (req.method === 'POST' && (drop === true || drop === url.pathname)) {
      // Com rota, o comando vale para esta requisição só, mesmo que ela não termine em 2xx.
      const scoped = drop !== true;
      if (scoped) drop = false;
      const end = res.end.bind(res);
      res.end = ((...args: Parameters<typeof res.end>) => {
        if ((scoped || drop === true) && res.statusCode >= 200 && res.statusCode < 300) {
          if (!scoped) drop = false;
          res.destroy();
          return res;
        }
        return end(...args);
      }) as typeof res.end;
    }
```

   Leia com cuidado. Com `drop === true` (sem rota), o comportamento antigo fica igual: consome no primeiro POST 2xx
   que terminar, e um não-2xx deixa armado. Se dois POSTs estiverem em andamento, só o primeiro 2xx a terminar é
   derrubado, porque o segundo vê `drop` já `false`. Com rota, a requisição que casa desarma na chegada (`scoped`) e
   é derrubada só se terminar em 2xx; uma 429 passa e não deixa nada armado. Mantenha a forma acima.

   Atenção: o embrulho antigo envolvia **todo** POST e checava `drop` só no `end`. Com a forma nova, um comando sem
   rota armado **durante** um POST já em andamento não pega esse POST. Nenhum teste depende disso (o único uso arma
   antes do clique).

3. Linha 622:

```ts
      else if (command === 'drop-next-response') {
        if (kind || (agentId && agentId !== 'off' && !agentId.startsWith('/api/'))) throw new Error('Expected drop-next-response [/api/<rota>|off]');
        drop = agentId === 'off' ? false : agentId ?? true;
        result = { ok: true };
      }
```

**Verify**: `npm run typecheck` → exit 0.

### Step 3: teste da fixture

Em `server/test/android-fixture.test.ts`, um `describe('fixture Android: drop-next-response', ...)` novo no fim,
usando `laboratory`. Helper local:

```ts
const send = (base: string, agentId = 'fixture:claude') => fetch(`${base}/api/messages`, {
  method: 'POST', headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ agentId, text: 'Mensagem fictícia' }), signal: AbortSignal.timeout(20_000),
});
```

Casos, cada um com `60_000` de prazo como os vizinhos:

1. **Com rota, outra rota passa**: `command('http-summaries on')`, `command('drop-next-response /api/messages')`,
   `summarize(base)` → 200; `send(base)` rejeita (`await expect(send(base)).rejects.toThrow()`); `send(base)` → 201.
2. **Com rota, resposta não-2xx consome**: `command('drop-next-response /api/messages')`;
   `send(base, 'fixture:inexistente')` → status ≥ 400 (404 esperado; 400 também serve); `send(base)` → 201.
3. **`off` desarma**: `command('drop-next-response /api/messages')`, `command('drop-next-response off')`,
   `send(base)` → 201.
4. **Sem rota, contrato antigo**: `command('drop-next-response')`; `send(base, 'fixture:inexistente')` → status
   ≥ 400 (não consome); `send(base)` rejeita.

No caso 1, se `summarize(base)` não der 200 com o runtime padrão, comece com `command('runtime omp')`, como faz o
teste `http-summaries`. Se `send(base)` então deixar de dar 201, use para a "outra rota" qualquer POST 2xx que a
fixture já aceite e anote qual no commit.
Nos casos 1-4 não mande mais de 5 mensagens válidas para `fixture:claude` no mesmo `laboratory`, senão vem 429.

**Verify**: `npx vitest run server/test/android-fixture.test.ts` → todos passam, incluindo os 4 novos.

### Step 4: o teste instrumentado usa a rota e começa com a fila vazia

Em `FixtureUiInstrumentedTest.kt`, `uncertainSendAsksBeforeResending`:

1. Primeira linha do corpo, antes de `ActivityScenario.launch`:

```kotlin
        // Fixture reaproveitada: mensagens abertas de rodadas anteriores (limite 5 por agente) dariam 429 aqui.
        fixtureCommand("deliver fixture:claude")
```

2. Troque `fixtureCommand("drop-next-response")` por `fixtureCommand("drop-next-response /api/messages")`.

Nada mais muda no teste.

**Verify**: `cd android && ./gradlew :app:compileDebugAndroidTestKotlin` → `BUILD SUCCESSFUL`;
`rg -n 'drop-next-response' android/app/src/androidTest` → uma linha, com `/api/messages`.

### Step 5: suíte Node

**Verify**: `npm test` → exit 0 (o vitest roda `server/test/android-fixture.test.ts` junto com o resto).

### Step 6 (STOP sem autorização): prova no emulador

Só com autorização expressa do dono para o emulador. Sem ela, anote "Passo 6 não rodado (sem autorização)" na linha
do 198 e termine.

Com autorização, repita o laço do Passo 1 com o código novo: reinstale (`./gradlew :app:installDebug
:app:installDebugAndroidTest`), suba **uma** fixture nova e mantenha-a nas 50 rodadas. Use `ANDROID_SERIAL` do
emulador `habblaud034`; nunca o do tablet. Depois:
`for p in br.com.xlinx.habblaud br.com.xlinx.habblaud.test; do adb shell am force-stop $p; done`, feche a fixture,
`adb reverse --remove-all`, `adb emu kill`.

**Verify**:
`grep -l 'FixtureUiInstrumentedTest.kt:833\|login falhou' dados/hb-198/run-*.txt | wc -l` → `0`. Falhas em `:395`
podem continuar (fora do escopo); conte-as e anote. Antes eram 23/50.

## Test plan

- 4 casos novos em `server/test/android-fixture.test.ts` (Passo 3): rota isolada, consumo por não-2xx com rota, `off`
  e o contrato antigo sem rota. Molde: o teste `http-summaries` (linhas 112-133).
- O instrumentado existente prova o resto no laço do Passo 6: 0 falhas em `:833` e 0 logins derrubados em 50
  rodadas, contra 13/50 antes.

## Done criteria

- [ ] `npm run typecheck` e `npm test` exit 0; 4 testes novos de `drop-next-response` passam
- [ ] `:app:compileDebugAndroidTestKotlin` verde
- [ ] `rg -n 'drop-next-response' android/app/src/androidTest` mostra só a forma com `/api/messages`
- [ ] Nenhum arquivo em `server/messages/**`, `android/shared/src/**`, `android/app/src/main/**` ou `zaplaud-rs/**`
  alterado
- [ ] Linha do 198 em `plans/README.md` atualizada: resultado do Passo 1 (429 confirmado ou não rodado), do Passo 6
  (N/50 sem `:833`, contagem de `:395`) ou "não rodado"

## STOP conditions

- Os trechos das linhas 336, 359-368, 622 ou 820-849 não batem (drift).
- No Passo 1, a rodada com `:833` não mostra `429` nos status: a causa é outra; relate os status.
- No Passo 3, `send(base)` válido volta 409 com a mensagem "mensagens pelo escritório desligadas". A porta local da
  fixture não aceita mensagens, e os casos precisam de outra rota; relate em vez de mexer no servidor.
- Algum outro teste (Node ou instrumentado) passar a falhar por causa do novo embrulho.
- No Passo 6, `login falhou` ainda aparece: há outro POST derrubado; relate com o `run-N.txt`.
- `adb devices` sem o emulador `habblaud034`, ou só com aparelho físico.

## Maintenance notes

- Teste novo que precise derrubar uma resposta deve usar a forma com rota. A forma sem rota existe só pelo contrato do
  `zaplaud-rs`. Quando aquele contrato for revisto, vale passá-lo para a forma com rota e apagar o ramo `drop === true`.
- Se o produto mudar `MAX_OPEN` ou `QUEUED_TIMEOUT_MS`, a linha `deliver fixture:claude` continua certa: ela esvazia a
  fila seja qual for o limite.
- A falha em `:395` (`systemBackReturnsToSessionsThenExits`, 23/50 no laço) continua sem causa; ela não aparece na
  suíte completa (3/3 verdes no 197).
