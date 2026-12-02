# Plano 174: o Zaplaud (Android/iPad e desktop) mostra os agentes do Command Code, manda mensagens a eles e abre um novo

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. Ao terminar, atualize a
> linha deste plano em `plans/README.md`, a menos que um revisor tenha dito que cuida do índice.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat 56d36e53..HEAD -- android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/CastActions.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/Roles.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/MessageController.kt zaplaud-rs/crates/zaplaud-core/src/rules/composer.rs zaplaud-rs/crates/zaplaud-core/src/api/routes.rs zaplaud-rs/crates/zaplaud-ui/src/cast.rs docs/zaplaud-paridade.md android/shared/src/commonMain/composeResources/values/strings.xml`
> O dono mexe com frequência no Zaplaud: se algum desses arquivos mudou, compare com os trechos abaixo; se não
> baterem, é PARADA.

## Status

- **Prioridade**: P2 · **Esforço**: M · **Risco**: MED
- **Depende de**: `plans/171-…` e `plans/173-…` (DONE; o servidor já aceita `runtime: 'commandcode'` em
  `POST /api/cast/new` e informa `canMessage` dos agentes do Command Code)
- **Categoria**: direction (recurso novo)
- **Planejado em**: commit `56d36e53`, 2026-12-02

## Por que isto importa

O dono usa o Zaplaud no celular e no desktop para acompanhar e mandar mensagens aos agentes. Depois dos planos
171–173, o servidor já mostra os agentes do Command Code, entrega mensagens aos que ele abriu e abre um `cmd` novo.
Este plano faz os dois clientes Zaplaud aproveitarem isso. A regra do repo exige os dois juntos: "uma mudança de
comportamento em um cliente Zaplaud entra no outro na mesma entrega. Se não der, a pendência vai para a tabela
abaixo, com o motivo" (`docs/zaplaud-paridade.md:11-12`).

## Estado atual

Kotlin (Android e iPad), pasta `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/`:
- `data/Roles.kt:51-54` — rótulo de provedor; desconhecido mostra o id cru:
  ```kotlin
  fun providerLabel(id: String): String =
      if ('/' in id) "${providerLabel(id.substringBefore('/'))} · ${providerLabel(id.substringAfter('/'))}"
      else PROVIDER_LABELS[id] ?: id
  ```
  `PROVIDER_LABELS` é o mapa logo acima (termina em `"xiaomi" to "Xiaomi",` na linha 48).
- `data/MessageController.kt:25` — controles de sessão só para omp/ZeroClaw (deve continuar assim):
  `internal fun supportsSessionControl(provider: String?) = provider == "omp" || provider == "zeroclaw"`.
  O envio normal não manda `deliverAs` para provedor desconhecido e segue o `canMessage` do servidor (confirme no
  arquivo).
- `CastActions.kt:46,58-61,181` — o "Novo" usa o catálogo do elenco (só `omp`/`zeroclaw`) e monta o corpo:
  ```kotlin
  internal fun newCastBody(catalog: CastModelCatalog, character: Boolean, model: String? = null): JsonObject = buildJsonObject {
      if (character) put("mode", "new")
      if (catalog.canChoose && model != null && catalog.models.any { it.alias == model }) put("model", model)
  }
  …
  submit(if (member == null) "/api/cast/new" else "/api/cast/${member.id.encodeURLPathPart()}/start", newCastBody(catalog, member != null, model), followStart = true)
  ```
- Textos: `android/shared/src/commonMain/composeResources/values/strings.xml` (o Rust gera os dele deste arquivo).

Rust (desktop), pasta `zaplaud-rs/crates/`:
- `zaplaud-core/src/rules/composer.rs:207-225` — `provider_label(id)`, `match` com os nomes (`"deepseek" => "DeepSeek"`,
  …); `:7` e `:17` — listas de quem tem controles e contexto (`matches!(provider, "omp" | "zeroclaw")`,
  `matches!(provider, "omp" | "claude" | "codex")`): não mudam.
- `zaplaud-core/src/api/routes.rs:225-238` — `new_cast(resume, model)` monta `{room, session, account}` ou `{model}` e
  chama `submit_cast("/api/cast/new", body)`.
- `zaplaud-ui/src/cast.rs` (~579, `state.runtime = Some("omp".into())`) — a tela do elenco/"Novo" do desktop.

Regras do repo que valem aqui (`AGENTS.md`): "Testes em emulador, simulador, Xvfb ou nos aparelhos do dono só com
autorização expressa dele." Não rode nada disso. Gradle de teste de host e `cargo test` do `zaplaud-core` são
permitidos.

## Comandos que você vai usar

| Propósito | Comando | Esperado |
|---|---|---|
| Kotlin | `android/gradlew -p android :shared:testAndroidHostTest :app:testDebugUnitTest :app:lintDebug` | `BUILD SUCCESSFUL` |
| Rust core | `cd zaplaud-rs && cargo test -p zaplaud-core --locked` | todos passam |
| Rust UI (só compila) | `cd zaplaud-rs && cargo build --locked -p zaplaud-ui --bin zaplaud` | sai 0 |
| Formato Rust | `cd zaplaud-rs && cargo fmt --check -p zaplaud-core -p zaplaud-ui` | sai 0 só nos arquivos tocados (o `producao` já tinha falhas de fmt fora do escopo: anote, não corrija) |

## Escopo

**Pode mudar**: `data/Roles.kt`, `CastActions.kt` e a tela que mostra o "Novo" no Kotlin (ache por `newCastBody`),
`strings.xml`; `zaplaud-core/src/rules/composer.rs`, `zaplaud-core/src/api/routes.rs`, `zaplaud-ui/src/cast.rs`;
testes vizinhos (`android/shared/src/commonTest/kotlin/br/com/xlinx/habblaud/`, `#[cfg(test)]` dos arquivos Rust);
`docs/zaplaud-paridade.md`; `CHANGELOG.md`.

**Fora do escopo**: controles de sessão (modelo, raciocínio, parar, modos de entrega, aside) para o Command Code;
iOS build/simulador; servidor e página; qualquer correção de `fmt`/`clippy` fora dos arquivos tocados.

## Git

- Worktree `/tmp/habblaud-174`, branch `advisor/174-commandcode-zaplaud`, empilhado sobre o do 173 se não mesclado.
  Commits `feat(zaplaud): …`. Sem push.

## Passos

### Passo 1: rótulo

Acrescente `"commandcode" to "Command Code"` em `PROVIDER_LABELS` (Kotlin) e `"commandcode" => "Command Code"` em
`provider_label` (Rust). Teste nos dois: `providerLabel("commandcode") == "Command Code"`.

**Verificar**: comandos Kotlin e Rust core da tabela → passam.

### Passo 2: mensagens (só se o 173 entregou mensagens)

Leia a linha do 173 no índice. Se ela diz "mensagens: não, sem prova de entrega segura", pule este passo e escreva
na linha de paridade "mensagens: não" (o servidor nunca manda `canMessage: true` para esse provedor). Senão:
confirme, com um teste em cada cliente, que um agente principal com `provider: "commandcode"` e `canMessage: true`
no snapshot habilita o envio normal **sem** `deliverAs`, e que `supportsSessionControl("commandcode")` (Kotlin) e as
funções equivalentes do Rust (`composer.rs:7,17`) continuam falsas. Se o envio não habilitar, ache a lista que filtra
o provedor e acrescente `commandcode` **só** para o envio normal.

**Verificar**: comandos Kotlin e Rust core → passam, com os testes novos.

### Passo 3: "Novo Command Code"

Quando o snapshot do servidor tiver ao menos uma conta com `provider: "commandcode"`, o "Novo" oferece "Command Code"
ao lado do runtime atual. Escolhido, manda `POST /api/cast/new` com `{"runtime":"commandcode"}` (e `prompt` se a
tela tiver campo), sem `model` nem `account`. Kotlin: nova função `newCommandCodeCastBody()` ao lado de
`newCastBody`, e a opção na tela; Rust: parâmetro/variante em `new_cast` (`routes.rs`) e a opção em `cast.rs`. Texto
novo (ex.: `new_commandcode` = "Novo Command Code") no `strings.xml`, usado pelos dois.

**Verificar**: testes do corpo nos dois clientes (`{"runtime":"commandcode"}` exato); comandos da tabela → passam;
`cargo build -p zaplaud-ui` → sai 0.

### Passo 4: paridade e changelog

Acrescente em `docs/zaplaud-paridade.md` uma linha na tabela de recursos: "Command Code: rótulo, mensagens aos
abertos pelo Habblaud, Novo Command Code | sim | sim |" com a observação "sem controles de sessão". `CHANGELOG.md`
(Não lançado): uma linha.

**Verificar**: `grep -n "Command Code" docs/zaplaud-paridade.md CHANGELOG.md` → as duas linhas.

## Plano de testes

Kotlin: em `android/shared/src/commonTest/kotlin/br/com/xlinx/habblaud/` (molde: os testes existentes de
`CastActions` e `MessageController`) — rótulo, envio habilitado sem `deliverAs`, controles desligados, corpo do
"Novo". Rust: `#[cfg(test)]` em `composer.rs` e `routes.rs` (molde: os testes do mesmo arquivo) — os mesmos casos.

## Critérios de pronto

- [ ] Gradle `:shared:testAndroidHostTest :app:testDebugUnitTest :app:lintDebug` → `BUILD SUCCESSFUL`
- [ ] `cargo test -p zaplaud-core --locked` e `cargo build --locked -p zaplaud-ui --bin zaplaud` → saem 0
- [ ] `grep -rn '"commandcode"' android/shared/src/commonMain zaplaud-rs/crates` → rótulo e "Novo" nos dois clientes
- [ ] Linha nova em `docs/zaplaud-paridade.md`
- [ ] Nenhum emulador, simulador, Xvfb ou aparelho usado
- [ ] Linha do 174 atualizada em `plans/README.md`

## Condições de PARADA

- 171 ou 173 não estão DONE.
- Um dos dois clientes não consegue receber a mudança: registre a pendência em `docs/zaplaud-paridade.md` com o
  motivo e PARE antes de mexer só no outro.
- O teste só roda em emulador, simulador ou Xvfb.
- Uma verificação falha duas vezes depois de uma tentativa razoável de correção.

## Notas de manutenção

- Se o Command Code ganhar controles (ex.: trocar modelo), as listas `supportsSessionControl` (Kotlin) e
  `composer.rs:7,17` (Rust) são o lugar; mude as duas juntas.
- O iPad compila do mesmo `commonMain`; ninguém compilou o iOS neste plano. Anote na linha do índice.
