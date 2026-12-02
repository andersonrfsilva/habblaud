# Plano 160: servidor: mensagem em aberto num reinício ou numa queda recebe resposta definitiva, não 404

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. O revisor cuida de
> `plans/README.md`.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat c8fd8c83..HEAD -- server/messages/registry.ts server/messages/registry.test.ts server/messages/http.ts server/index.ts server/asides/store.ts shared/locales client/src/ui/composer.ts client/src/ui/composer-model.ts android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/MessageController.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ReadingScreen.kt zaplaud-rs/crates/zaplaud-core/src/rules/composer.rs zaplaud-rs/crates/zaplaud-ui/src/composer.rs`
> Se algum mudou desde `c8fd8c83`, compare os trechos de "Estado atual" com o código vivo; se não baterem, é PARADA.

## Status

- **Prioridade**: P2 · **Esforço**: M · **Risco**: MED (grava em disco a situação de cada mensagem; erro de leitura no boot pode mudar o que os clientes mostram)
- **Depende de**: nenhum · **Categoria**: bug
- **Planejado em**: commit `c8fd8c83`, 2026-11-26 (auditoria de lançamento comercial)

## Por que importa

A fila de mensagens pelo escritório vive só na memória. Quando o servidor reinicia, seja por release, atualização,
queda ou falta de memória, toda mensagem some. O cliente que acompanha a entrega recebe 404:

- o Zaplaud Android/iPad e o desktop mostram "Envio não confirmado; confira a conversa antes de reenviar.";
- a página mostra "o Habblaud não conhece mais esta mensagem (ele reiniciou?)".

Isso vale também para mensagens que **com certeza** não foram entregues, porque a sessão nem chegou a buscá-las. O
usuário fica sem saber e precisa conferir a conversa à mão.

Com este plano, o servidor grava em disco um **recibo** de cada mensagem: só id, situação e horários, **nunca o
texto**. No boot, o servidor lê os recibos:

- mensagem que estava na fila sem ter sido buscada vira "falhou: o Habblaud reiniciou antes de a sessão buscar";
- mensagem já resolvida continua respondendo como antes;
- mensagem que a sessão já tinha buscado, mas não confirmou, continua "desconhecida", porque pode ter entrado.

Os três clientes já mostram essas situações; nenhum cliente muda.

## Estado atual

### Servidor

- `server/messages/registry.ts` — a fila, só em memória (`:259`):
  ```ts
  export class MessageRegistry {
    private messages = new Map<string, Entry>();
  ```
  - Estados: `queued → sent → delivered/failed` (`:7`).
  - `isFinal` (`:177`).
  - `KEEP_MS = 10 * 60_000` (`:40`): a mensagem resolvida fica 10 min para consulta. O `tick` apaga o que passou
    desse prazo (`:611-616`):
    ```ts
    tick(): void {
      const now = this.now();
      for (const [id, e] of this.messages) {
        if (isFinal(e)) {
          if (now - e.msg.updatedAt >= this.keepMs) this.messages.delete(id);
          continue;
        }
    ```
  - O relógio roda a cada 500 ms (`start()`, `:293-303`, `tickMs ?? 500`).
  - `stop()` (`:305-310`) só para o relógio e a assinatura do ZeroClaw.
  - A passagem para `sent` (a mensagem sai para quem entrega) acontece sempre por `setStatus(e, 'sent', …)`
    (`:762-766`), em quatro pontos:
    - `inbox` (`:532`), o plugin/extensão;
    - `codexPoll` (`:584`), o auxiliar do Codex;
    - `pumpZeroClaw` (`:692`);
    - `pumpCodex` (`:742`).
  - Entradas novas: `this.messages.set` em `:371` (`send`), `:438` e `:448` (`control`), `:468` (`aside`).
  - Retirada antes de resolver: `discard` (`:480`).
  - Os motivos são constantes `ERR_*` com `tr()` (`:47-61`). O texto de erro é cortado em `ERROR_MAX = 300` (`:63`).
  - `OutboxMessage` (`shared/types.ts:886-897`) tem `id`, `agentId`, `status`, `deliverAs?`, `error?`, `createdAt` e
    `updatedAt`. **Não** tem o texto; é exatamente o que `GET /api/messages/:id` devolve (`get`, `:496-500`).
- `server/messages/http.ts:96-98` — a consulta:
  ```ts
  const msg = registry.get(id);
  if (msg) sendJson(res, 200, msg);
  else sendJson(res, 404, { error: tr('mensagem desconhecida: ela já foi resolvida há mais de 10 min ou o Habblaud reiniciou') });
  ```
- `server/index.ts:372-386` — o servidor cria a fila com `new MessageRegistry({ office, …, onSettled })`.
  - Os arquivos de dados ficam em `config.dataDir`: `names.json` (`:96`), `cast.json` (`:98`), `rooms.json` (`:101`).
  - No tenant, `HABBLAUD_DATA_DIR={t}/habblaud-dados` é persistente (`omp-tenant/bin/omp-tenant:349`, só referência).
  - O encerramento (`:704-742`) já chama `messages?.stop()` (`:719`) e sai em até 1,5 s.
- **Exemplar de gravação atômica**, `server/asides/store.ts:355-368`: `.tmp` com o pid, depois `rename`; uma falha
  só vira aviso.
  ```ts
  /** Grava a sessão: .tmp + rename. Falha só vira aviso: o estado em memória continua valendo. */
  private save(sessionId: string): void {
    …
    try {
      mkdirSync(this.opts.dir, { recursive: true, mode: 0o700 });
      const tmp = `${file}.${process.pid}.tmp`;
      writeFileSync(tmp, JSON.stringify({ version: 1, topics }), { mode: 0o600 });
      renameSync(tmp, file);
    } catch (err) {
      log.warnOnce(`asides-write:${file}`, tr('Não consegui gravar {0}: {1}', [file, errMsg(err)]));
    }
  }
  ```
  A leitura no mesmo arquivo (`:314-340`) segue este padrão:
  - `ENOENT` é silencioso; outro erro de leitura vira `warnOnce`;
  - JSON ilegível é guardado como `.corrupt` e o estado recomeça vazio.

  O mesmo arquivo trata a pergunta interrompida pelo reinício (`:342-348`, "interrompida: o Habblaud reiniciou");
  este plano segue o mesmo raciocínio.

### Clientes (nenhum muda; conferido)

- **Kotlin** (Android/iPad):
  - A consulta fica em `MessageController.kt:379-405`, uma vez a cada 2 s.
  - `failed`, `delivered` e `unknown` encerram a consulta. 404 vira `"unknown"` (`:397-401`).
  - Erro de rede não para o laço; a consulta tenta de novo.
  - A operação é gravada no aparelho (`LocalStateStore.kt:9`, `MessageOperation`). A consulta volta ao reabrir a
    conversa (`:111`).
  - Os textos ficam em `ReadingScreen.kt:974-979` e `composeResources/values/strings.xml:99-100`:
    - `failed` → "A entrega falhou.";
    - `unknown` → "Envio não confirmado; confira a conversa antes de reenviar.".
  - Reenviar só pede confirmação quando a situação é `unknown` (`MessageController.kt:181`).
  - O campo `error` da consulta de mensagem não é exibido.
- **Rust** (desktop):
  - `zaplaud-core/src/rules/composer.rs:1478-1487`: 404 vira `"unknown"`, como no Kotlin.
  - Erro de rede volta a consultar (`:1505-1513`).
  - A operação é gravada (`Effect::Save`) e a consulta volta ao reabrir (`poll`, `:833-844`, chamado em `:1000`,
    `:1019`).
  - Reenviar só pede confirmação com `unknown` (`:1175-1182`).
  - Textos: `zaplaud-ui/src/composer.rs:801-806`, `MESSAGE_FAILED`/`MESSAGE_UNKNOWN`, gerados do `strings.xml`.
- **Página**:
  - A consulta fica em `client/src/ui/composer.ts:392-410`.
  - `failed` aparece com o `error` do servidor (`:405`); 404 aparece como `LOST_ERROR` (`composer-model.ts:136`).
  - Erro de rede tenta de novo até `POLL_LIMIT_MS = 120_000` contados do envio (`composer-model.ts:127`). Depois
    disso aparece o erro de prazo.
  - A situação fica só na memória da aba; recarregar a página a perde.

### Por que não basta falhar as mensagens no encerramento

Os clientes só sabem a situação de uma mensagem consultando a rota; não há evento de stream para isso. O processo sai
em até 1,5 s, menos que o intervalo de consulta (2 s no Zaplaud e até 3 s na página). Depois do reinício, o mapa
vazio responde 404. Falhar as mensagens dentro do `shutdown` não cobriria queda nem app em segundo plano. Um dreno
de 3,5 s antes de sair só ajudaria quem consulta exatamente naquela janela. O recibo responde certo depois do
reinício, com ou sem dreno. Por isso o plano **não** mexe na ordem do encerramento.

## Desenho

1. **Arquivo**: `<dataDir>/messages.json` = `{ "version": 1, "messages": OutboxMessage[] }`.
   - Contém um item por entrada do mapa, com os campos de `OutboxMessage` e nada mais.
   - Nunca grava texto, anexos, `target`, `session`, controle ou pergunta paralela. Não há reentrega.
2. **Regra (invariante)**: uma mensagem só sai para uma sessão quando o disco não puder depois dizer que ela ainda
   estava `queued`.

   Isso vale em exatamente dois casos:
   - (a) a situação `sent` foi gravada com sucesso antes da saída;
   - (b) o arquivo de recibos não existe. Isso acontece quando a gravação falhou e o arquivo já não existia ou foi
     apagado com sucesso. `ENOENT` ou `ENOTDIR` no `unlink` contam como sucesso: com `ENOTDIR`, um componente do
     caminho não é pasta, então o arquivo não pode existir. A fila segue só em memória, como hoje, e o boot não acha
     nada.

   Se a gravação falhar **e** o arquivo antigo não puder ser apagado:
   - a mensagem **não sai** nesta rodada e continua `queued`;
   - a próxima rodada tenta de novo;
   - o prazo de fila de sempre (`QUEUED_TIMEOUT_MS`, 60 s) a transforma numa falha normal e definitiva, verdadeira
     porque ela nunca saiu;
   - o servidor registra isso uma vez com `log.warnOnce`.
3. **Ponto único da saída.** As quatro saídas trocam `this.setStatus(e, 'sent', …)` por
   `if (!this.markSent(e, now)) break;`. Todas são síncronas e seguidas imediatamente da entrega:
   - `inbox` (`:532`): o lote volta na própria resposta HTTP do plugin ou da extensão;
   - `codexPoll` (`:584`): o lote volta na resposta ao auxiliar;
   - `pumpZeroClaw` (`:692`): `delivery.sendMessage`/`stopSession`/`newSession` logo em seguida;
   - `pumpCodex` (`:742`): `run(...)` logo em seguida.

   Não há outra passagem para `sent`: `grep -n "'sent'" server/messages/registry.ts` mostra só essas quatro
   atribuições, mais comparações. O `break` (e não `continue`) mantém a ordem: nada passa à frente da mensagem que
   não saiu.
4. **`markSent(e, now): boolean`**, privado:
   1. Guarde o `updatedAt` anterior e faça `setStatus(e, 'sent', now)`.
   2. Se `saveReceipts()` devolver `true`, devolva `true` (caso a).
   3. Senão, se `removeReceipts()` devolver `true` (caso b), devolva `true`.
   4. Senão, volte `e.msg.status = 'queued'` e o `updatedAt` anterior. Registre
      `log.warnOnce(\`messages-receipts-blocked:${file}\`, …)` e devolva `false`.

   O texto do aviso diz que as mensagens estão retidas porque o arquivo de recibos não grava nem pode ser apagado.
   Sem `receiptsFile`, `markSent` só faz o `setStatus` e devolve `true`.
   - `saveReceipts(): boolean` devolve `true` se gravou ou se não havia mudança. Na falha, tenta apagar o `.tmp`
     (sem tratar erro) e devolve `false`.
   - `removeReceipts(): boolean` faz `unlinkSync(file)`; `ENOENT` e `ENOTDIR` contam como sucesso. No sucesso, zera
     `savedReceipts` para o `tick` seguinte tentar gravar de novo.
5. **Custo da gravação síncrona na saída.** Ela roda dentro do pedido do `inbox`. O plugin e a extensão esperam
   2 s por qualquer rota:
   - `FETCH_TIMEOUT_MS = 2_000` em `mod/habblaud-omp/habblaud.ts:62`;
   - o mesmo valor em `mod/habblaud-mensagens/hooks/register.ts:43`.

   O arquivo é pequeno:
   - cada item tem cerca de 200 bytes;
   - o mapa tem no máximo 5 abertas por agente (`MAX_OPEN`) mais as resolvidas dos últimos 10 min;
   - com 50 agentes e 500 resolvidas, são cerca de 150 KB; o normal é alguns KB.

   Escrever, renomear e serializar isso leva milissegundos num disco local, muito abaixo dos 2 s. O lote do `inbox`
   tem no máximo 5 mensagens (`INBOX_BATCH`), então são no máximo 5 gravações por pedido. Um pedido sem mensagem a
   entregar não grava nada.
6. **As outras gravações** são preguiçosas e falham sem consequência além do aviso:
   - **no `tick`** (a cada 500 ms, fora de pedido HTTP), só se o JSON mudou; a comparação é com a string gravada;
   - **em `stop()`**, no encerramento normal.

   O `send` nunca grava, então enfileirar nunca falha por causa do recibo. Se uma gravação preguiçosa falhar, o disco
   pode ficar com um estado anterior. Isso nunca viola a regra, porque toda saída grava ou apaga antes de acontecer.
   - Um `delivered` perdido no disco volta como `sent` e é descartado: "desconhecida".
   - Um `queued` recém-criado e ausente do disco dá 404.

   Os dois casos ficam do lado seguro.
7. **No boot**, o construtor lê o arquivo se `opts.receiptsFile` estiver definido. Cada item válido vira uma entrada
   só de recibo: `text: ''`, `target: ''`, sem mais nada.
   - `queued` vira `failed`, com `error = ERR_RESTARTED` e `updatedAt = now`. Ninguém mais vai buscá-la, porque a fila
     se perdeu. "Falhou" é a verdade, e o Zaplaud deixa reenviar sem pedir confirmação.
   - `sent` é **descartado** e continua respondendo 404 → "desconhecida". A sessão já tinha a mensagem e pode tê-la
     colocado na conversa. "Falhou" levaria o Zaplaud a reenviar sem confirmação e a duplicar a mensagem.
   - `delivered` e `failed` voltam como estavam e somem pelo `tick` de sempre, `KEEP_MS` depois de `updatedAt`.
8. **Limites**:
   - **Tempo**: `KEEP_MS` (10 min) a partir da resolução; para as que falharam no boot, a partir do boot.
     - É a mesma regra da memória. Com ou sem reinício, a consulta responde igual: a mensagem resolvida some depois
       de 10 min.
     - Este plano não aumenta esse prazo.
   - **Quantidade**: no boot, leia no máximo `RECEIPTS_MAX = 1_000` itens, os de `updatedAt` mais recente.
     - Na operação normal, o mapa já é limitado: `MAX_OPEN = 5` abertas por agente, mais as resolvidas dos últimos
       10 min.
     - O teto só protege contra um arquivo anômalo e mantém a leitura do boot em milissegundos.
   - **Validação**: item sem `id`/`agentId` texto de até `ID_MAX`, `status` fora dos quatro, horário não numérico ou
     `error` acima de `ERROR_MAX` é ignorado.
   - JSON ilegível segue o padrão `.corrupt` do exemplar.

## Regras do repositório (valem para este plano)

- Texto visível passa por `tr('texto em PT')`, com tradução em `shared/locales/en.ts`, `es.ts` e `fr.ts`. Confira
  com `npm run i18n:check -- --strict`.
- Toda mudança visível ganha uma linha em "Não lançado" no `CHANGELOG.md`.
- Mudança de comportamento num cliente Zaplaud (Kotlin em `android/`, Rust em `zaplaud-rs/`) entra no outro na mesma
  entrega ou vira pendência em `docs/zaplaud-paridade.md`. Os textos do Zaplaud ficam no `strings.xml` do Kotlin.
  Este plano não muda cliente, então não há entrada de paridade.
- O servidor nunca registra conteúdo de conversa: o texto das mensagens não vai a log nem ao arquivo de recibos.
- A verificação é só por compilação e testes de host. Nada de emulador, simulador, Xvfb ou aparelho.

## Comandos

| Para quê | Comando | Esperado |
|---|---|---|
| Tipos | `npm run typecheck` | sai com 0 |
| Testes da fila | `npx vitest run server/messages/registry.test.ts server/messages/http.test.ts server/messages/zeroclaw.test.ts` | todos passam |
| Todos os testes | `npm test` | sai com 0 (base hoje: 206 arquivos, 2972 passam, 7 pulados; mais os novos) |
| Traduções | `npm run i18n:check -- --strict` | sai com 0 |

## Escopo

**Dentro:**

- `server/messages/registry.ts`, `server/messages/registry.test.ts`;
- `server/messages/http.test.ts` (só um teste novo);
- `server/index.ts` (só a opção `receiptsFile` em `:372-386`);
- `shared/locales/{en,es,fr}.ts`;
- `CHANGELOG.md`.

**Fora:**

- **Reentregar a mensagem depois do reinício.** Exigiria gravar o texto e os anexos em disco, e o servidor não guarda
  conteúdo de conversa. A cobertura deste plano é **parcial nesse ponto**: o usuário recebe uma resposta definitiva
  e decide se reenvia, como hoje.
- Aumentar `KEEP_MS`. Mudaria o prazo também sem reinício; a cobertura é parcial para app em segundo plano por mais
  de 10 min (veja as notas).
- A ordem do `shutdown` em `server/index.ts`, e qualquer dreno.
- Clientes (página, Kotlin, Rust).
- O texto do 404 em `server/messages/http.ts:98`, que continua certo.
- `AsideStore`, que já trata a pergunta interrompida com o próprio arquivo.

## Fluxo git

- Rode, a partir do clone de desenvolvimento (`/home/anderson/Desenvolvimento/agentes/habblaud`):
  `git worktree add /tmp/habblaud-160 -b advisor/160-recibo-das-mensagens producao`.
- Nunca trabalhe em `~/apps/habblaud`, que é a produção.
- Use commits convencionais em português, por exemplo:
  `fix(mensagens): reinício ou queda dá resposta definitiva às mensagens em aberto`.
- Sem push, merge nem deploy. Publicar nos tenants é trabalho do operador.

## Passos

### Passo 1: testes primeiro

Escreva os testes de "Plano de testes" (1 a 10). Eles falham porque `receiptsFile`, `ERR_RESTARTED`, `RECEIPTS_MAX`
e `markSent` ainda não existem.

**Verificação**: `npx vitest run server/messages/registry.test.ts` falha só nos testes novos.

### Passo 2: recibos na fila

Em `server/messages/registry.ts`:

1. Constantes, junto das outras:
   ```ts
   /** Recibos lidos no boot, no máximo (os mais recentes): proteção contra um arquivo anômalo. */
   export const RECEIPTS_MAX = 1_000;
   export const ERR_RESTARTED = tr('o Habblaud reiniciou antes de a sessão buscar a mensagem: ela não foi entregue');
   ```
   Traduza a chave em `en.ts`, `es.ts` e `fr.ts`.
2. Em `MessageRegistryOptions`, acrescente
   `/** Arquivo dos recibos (situação sem texto); ausente = só memória (testes). */ receiptsFile?: string;`.
3. Campo `private savedReceipts?: string;`. Método privado `saveReceipts(): boolean` no padrão de
   `asides/store.ts:355-368`:
   - monte `JSON.stringify({ version: 1, messages: [...this.messages.values()].map((e) => e.msg) })`;
   - se for igual a `savedReceipts`, devolva `true` sem gravar;
   - senão, crie a pasta com `mkdirSync(dirname(file), { recursive: true, mode: 0o700 })`. Importe `mkdirSync`,
     `readFileSync`, `renameSync`, `unlinkSync` e `writeFileSync` de `node:fs`, e `dirname` de `node:path`; o arquivo
     ainda não importa nenhum dos dois;
   - grave `${file}.${process.pid}.tmp` com `mode: 0o600`, faça `renameSync`, guarde a string e devolva `true`;
   - no `catch`, tente apagar o `.tmp` ignorando erro e registre
     `log.warnOnce(\`messages-receipts:${file}\`, tr('Não consegui gravar {0}: {1}', [file, errMsg(err)]))`. Essa
     chave de tradução já existe. Devolva `false`.

   Método privado `removeReceipts(): boolean`: faça `unlinkSync(file)`; sucesso, `ENOENT` ou `ENOTDIR` zeram
   `savedReceipts` e devolvem `true`; outro erro devolve `false`.

   Método privado `markSent(e: Entry, now: number): boolean`, exatamente como em "Desenho" 4. O aviso de retenção é
   uma chave nova com `tr()`, por exemplo `'Mensagens retidas: não consigo gravar nem apagar {0}; elas falham pelo
   prazo da fila.'`, traduzida nos três idiomas.
4. Método privado `loadReceipts()`, chamado no fim do construtor quando há `receiptsFile`. Leitura, `ENOENT` e
   `.corrupt` seguem `asides/store.ts:314-340`. Para cada item:
   - descarte o que não for válido (veja "Desenho" 8);
   - ordene por `updatedAt` decrescente e fique com os `RECEIPTS_MAX` primeiros;
   - descarte `sent`;
   - `queued` vira `{ ...msg, status: 'failed', error: ERR_RESTARTED, updatedAt: now }`;
   - os demais ficam como estão;
   - coloque no mapa `{ msg, text: '', target: '' }`.

   O texto de "não consegui ler" e o de `.corrupt` devem ser novos (com `tr()`) e falar de mensagens, não de
   conversas.
5. Troque as quatro `this.setStatus(e, 'sent', …)` (`:532`, `:584`, `:692`, `:742`) por
   `if (!this.markSent(e, now)) break;`. Nos dois `pump`, use o `now` local ou `this.now()`, como cada um já faz.
   Chame `saveReceipts()` também:
   - no fim do `tick`, depois dos laços;
   - em `stop()`.

   **Nenhuma outra chamada**: o `send` não grava, e `setStatus` continua sem gravar.
6. No comentário do topo (`:1-19`), acrescente uma linha dizendo que a situação, sem texto, fica em `receiptsFile`.
   No boot, a que estava na fila falha com `ERR_RESTARTED`; a que tinha sido buscada fica desconhecida.

**Verificação**: `npx vitest run server/messages/registry.test.ts` → todos passam. `npm run typecheck` e
`npm run i18n:check -- --strict` saem com 0.

### Passo 3: ligar no servidor

Em `server/index.ts:372-386`, acrescente às opções `receiptsFile: join(config.dataDir, 'messages.json')`. O `join`
já é importado. Não mexa no `shutdown`: o `messages?.stop()` existente (`:719`) já grava a última situação.

**Verificação**: `npm run typecheck` sai com 0. `grep -n "receiptsFile" server/index.ts` mostra uma linha.
`git diff server/index.ts` não toca em `function shutdown`.

### Passo 4: CHANGELOG e suíte completa

Em `CHANGELOG.md`, seção `## [Não lançado]`, subseção `### Corrigido` (`:216`), acrescente:

"- **Mensagens:** depois de um reinício ou de uma queda do Habblaud, a mensagem que ainda estava na fila aparece como
falha (\"o Habblaud reiniciou antes de a sessão buscar a mensagem\") na página e no Zaplaud, em vez de \"situação
desconhecida\". A que a sessão já tinha recebido continua pedindo que você confira a conversa. O texto das mensagens
nunca é gravado em disco."

**Verificação**: `npm run typecheck`, `npm test` e `npm run i18n:check -- --strict` saem com 0.

## Plano de testes

Os testes 1 a 7 vão em `server/messages/registry.test.ts`, num novo `describe('MessageRegistry: recibos')`. Siga o
padrão do arquivo:

- `setup(extra)` em `:36-61`, com relógio injetado; `sent()`;
- o teste de `:292-304` para o prazo;
- `tempDir()` de `../test/fixtures`, já importado; passe `receiptsFile: join(tmp.dir, 'messages.json')` no `extra`;
- para o "segundo boot", crie outro `MessageRegistry` com o mesmo `office`, o mesmo relógio e o mesmo arquivo.

1. **Reinício normal.** Siga esta ordem, porque o `inbox` busca todas as `queued`:
   1. Marque a presença com `inbox`.
   2. Mande C, rode `inbox` e `ack` com `ok: true`: C fica `delivered`.
   3. Mande A e rode `inbox`: A fica `sent`.
   4. Mande B: B fica `queued`.
   5. Rode `registry.stop()`.

   No segundo boot:
   - B volta `failed`, com `error === ERR_RESTARTED` e `updatedAt` igual ao relógio do boot;
   - `get(A)` é `undefined`;
   - C volta `delivered`.
2. **Queda.** Mande A, rode `tick()` (A grava como `queued`) e `inbox` (A vira `sent`). Sem `stop()` e sem novo
   `tick`, faça o segundo boot: `get(A)` é `undefined`, e não `failed`. Isso prova que a saída grava antes.
3. **O texto nunca vai ao arquivo.** Mande `text: 'segredo-da-conversa'` com `deliverAs` e rode `tick()`. O conteúdo
   do arquivo não contém `segredo-da-conversa`, e cada item tem só as chaves de `OutboxMessage`.
4. **Resolvida some do recibo.** Depois do `delivered` de C, avance `KEEP_MS` e rode `tick()`. O arquivo não tem mais
   C, e o segundo boot não a conhece. B, que falhou no boot, também some `KEEP_MS` depois do boot.
5. **A sequência do furo: gravação falha depois de um sucesso, e o arquivo é apagado.**
   1. Mande M e rode `tick()`: o arquivo diz `queued`.
   2. Crie uma **pasta** no caminho `${receiptsFile}.${process.pid}.tmp`, para que a próxima gravação falhe com
      `EISDIR`.
   3. Rode `inbox`: M sai, e o lote contém M.
   4. Confira que `existsSync(receiptsFile)` é `false`.
   5. Sem `stop()`, faça o segundo boot.

   `get(M)` é `undefined`: 404, "desconhecida", com reenvio só depois de confirmar. M **nunca** volta como `queued`
   nem como `failed`.
6. **Gravação falha e o arquivo não pode ser apagado.** Crie, antes do `setup`, uma pasta no lugar de
   `messages.json`, com um arquivo dentro. O `rename` falha com `EISDIR` e o `unlink` falha sem `ENOENT`.
   - `send` devolve `message`.
   - `inbox` devolve `[]` várias vezes, e `get(M).status` continua `queued`.
   - Avance `QUEUED_TIMEOUT_MS` e rode `tick()`: M fica `failed` com `ERR_NOT_FETCHED`.
   - Com `setQuiet(false)` e `vi.spyOn(console, 'warn')`, o aviso de retenção aparece exatamente uma vez.
7. **Gravação falha sem arquivo presente.** Use `receiptsFile = join(tmp.dir, 'arquivo.txt', 'messages.json')`, com
   `arquivo.txt` sendo um arquivo comum. A gravação e o `unlink` falham com `ENOTDIR`. Não use `chmod`, que não vale
   como root.
   - `send` devolve `message`.
   - `inbox` entrega M, e `tick()` não lança.
   - O segundo boot não restaura nada: `get(M)` é `undefined`.
   - O aviso de gravação aparece uma vez só.
8. **Limites e arquivo ruim.**
   - Um arquivo escrito à mão com `RECEIPTS_MAX + 10` itens `failed` válidos carrega só `RECEIPTS_MAX`: os mais
     recentes ficam e o mais antigo é `undefined`.
   - Itens com `status: 'x'`, `id` numérico ou `error` acima de 300 caracteres são ignorados.
   - JSON ilegível vira `messages.json.corrupt` e a fila começa vazia, sem lançar.
9. **Sem `receiptsFile`**, o comportamento é o de hoje: nenhum arquivo é criado em `tmp.dir`.

Em `server/messages/http.test.ts`, no `describe('rotas')`, siga o padrão de `serveMessages()`; a função aceita
`registry: Partial<MessageRegistryOptions>`.

10. Passe `registry: { receiptsFile }` e mande uma mensagem (fica `queued`). Feche a fila com
   `srv.registry!.stop()`. Monte um segundo `serveMessages` com o mesmo `receiptsFile`.
   `GET /api/messages/<id>` responde 200 com `{ status: 'failed', error: ERR_RESTARTED }`, e não 404.

Os testes existentes de `registry.test.ts`, `http.test.ts` e `zeroclaw.test.ts` passam sem mudança, porque não usam
`receiptsFile`.

## Critérios de conclusão

- [ ] `grep -n "receiptsFile" server/messages/registry.ts server/index.ts` encontra a opção e a ligação.
- [ ] `grep -n "setStatus(e, 'sent'" server/messages/registry.ts` não devolve nada.
      `grep -c "this.markSent(e," server/messages/registry.ts` devolve `4`.
- [ ] `grep -n "saveReceipts()" server/messages/registry.ts` mostra só as chamadas em `markSent`, `tick` e `stop`.
      Nenhuma está em `send`, `control`, `aside` ou `setStatus`.
- [ ] Os 10 testes novos passam, incluindo a sequência do furo (5), o arquivo que não pode ser apagado (6) e a
      gravação sem arquivo (7). `npm test` sai com 0.
- [ ] `npm run typecheck` e `npm run i18n:check -- --strict` saem com 0.
- [ ] `git diff server/index.ts` não toca em `function shutdown`.
- [ ] `CHANGELOG.md` tem a linha em "Não lançado".
- [ ] `git status` só mostra arquivos da lista "Dentro". Nada mudou em `android/`, `zaplaud-rs/` nem `client/`.

## Condições de PARADA

- Achar uma passagem para `sent`, ou qualquer entrega a uma sessão, que não passe por `markSent`. Sem isso, a regra
  da invariante não vale.
- O teste 5 restaurar M como `queued` ou `failed`.
- Alguma saída depender de código assíncrono entre o `markSent` e a entrega. A regra exige gravar antes, de forma
  síncrona.
- Algum cliente tratar `failed` como não final, ou exibir algo diferente do descrito em "Clientes". Releia as linhas
  citadas; se um cliente precisar mudar, entra a regra de paridade e o plano cresce.
- O teste 3 achar o texto, ou qualquer campo além dos de `OutboxMessage`, no arquivo.
- O `tick` ou o `send` lançarem com o disco sem gravação (testes 6 e 7).
- A gravação síncrona no `markSent` deixar visivelmente lenta a suíte de `http.test.ts` ou `zeroclaw.test.ts`. Seria
  sinal de que o arquivo cresceu além do limite previsto em "Desenho" 5; relate antes de otimizar.
- Achar outro arquivo em `config.dataDir` já chamado `messages.json`.
- Precisar de qualquer mudança no `shutdown` ou em `AsideStore`.

## Notas de manutenção

**O que o usuário vê depois do merge e da publicação.** Vale a partir do reinício seguinte ao da publicação.

- **Reinício normal, com a conversa aberta.**
  - Enquanto o servidor está fora, o Kotlin e o Rust seguem consultando, porque o erro de rede não para o laço. A
    página também segue, até 120 s contados do envio.
  - Na volta, a mensagem que estava na fila aparece como "A entrega falhou." no Kotlin e no Rust, que reenviam sem
    pedir confirmação. Na página aparece a falha com o motivo `ERR_RESTARTED`.
  - A mensagem que a sessão já tinha buscado continua "Envio não confirmado; confira a conversa antes de reenviar."
    no Kotlin e no Rust, e `LOST_ERROR` na página.
  - A mensagem já resolvida continua como estava.
- **Queda (`uncaughtException`, `SIGKILL`, OOM).** O resultado é o mesmo do reinício normal, com uma exceção:
  mudanças dos últimos ≤500 ms podem faltar no arquivo. Uma mensagem enfileirada nesse intervalo responde 404 →
  "desconhecida", que é o lado seguro. Nenhuma mensagem que saiu para a sessão volta como "falhou": antes de sair, ou
  `sent` foi gravado, ou o arquivo deixou de existir.
- **App em segundo plano durante o reinício.**
  - O Kotlin e o Rust guardam a operação e voltam a consultar ao reabrir a conversa. Se isso acontecer até 10 min
    depois do boot, aparece "A entrega falhou." para a que estava na fila; depois disso, aparece "desconhecida", como
    hoje sem reinício.
  - Na página, a aba em segundo plano segue consultando até 120 s do envio. Recarregar a página perde a linha de
    situação; isso já acontece hoje e não muda.

**Limites e manutenção:**

- **Limite deste plano**: não há reentrega depois do reinício (exigiria guardar conteúdo). Para app em segundo plano
  por mais de 10 min, a resposta continua "desconhecida", porque `KEEP_MS` vale igual com e sem reinício. Aumentar
  `KEEP_MS` resolveria isso para todos os casos, ao custo de mais entradas em memória e no arquivo.
- Um estado novo em `OutboxStatus` precisa entrar na validação do `loadReceipts` e na decisão do boot (falha ou
  descarta).
- Toda saída nova para uma sessão tem de passar por `markSent`, que grava antes de entregar.
- Disco cheio ou somente leitura no tenant:
  - se o arquivo puder ser apagado, o servidor segue só em memória, com um aviso, e uma queda volta ao comportamento
    de hoje;
  - se não puder, as mensagens ficam retidas e falham pelo prazo de 60 s, com o aviso de retenção no log. Isso é
    perceptível para o usuário ("a sessão não buscou a mensagem…"), mas não duplica nada.
- Sem `fsync`, como os outros arquivos de dados: a regra cobre a morte do processo (o kernel mantém o `rename`), mas
  não a queda de energia do host, quando o disco pode voltar com um arquivo anterior.
- O revisor deve conferir no diff que `saveReceipts` serializa só `e.msg`.
