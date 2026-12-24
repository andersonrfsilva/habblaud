# Plano 176: o Zaplaud (Android/iPad e desktop) manda mensagens e controles ao Command Code

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. Ao terminar, atualize a
> linha deste plano em `plans/README.md`, a menos que um revisor tenha dito que cuida do índice.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat <SHA final do 175>..HEAD -- android/shared/src/commonMain zaplaud-rs/crates docs/zaplaud-paridade.md`
> Se algum arquivo citado em "Estado atual" mudou, compare os trechos; se não baterem, é PARADA.

## Status

- **Prioridade**: P1 · **Esforço**: M · **Risco**: MED
- **Depende de**: `plans/arquivo/175-commandcode-mod-mensagens-e-controles.md` (DONE; o servidor entrega mensagens e
  controles ao Command Code e informa `canMessage`)
- **Categoria**: direction · **Planejado em**: commit `ba12db79` + plano 175, 2026-12-02

## Por que isto importa

Depois do 175 o servidor e a página mandam mensagens, trocam modelo e raciocínio, compactam, abrem conversa nova e
param o Command Code depois da etapa atual. O Zaplaud ainda trata o provedor `commandcode` como só leitura. A regra do
repo: "uma mudança de comportamento em um cliente Zaplaud entra no outro na mesma entrega"
(`docs/zaplaud-paridade.md:11-12`).

## Antes de tudo

Leia no branch do 175: `CHANGELOG.md` (linha do Command Code), `server/README.md` (seção do mod) e
`shared/commandcode-events.ts`. Anote exatamente quais controles o 175 entregou (`stop`, `model`, `thinking`,
`command: new`, `command: compact`) e quais modos de entrega (`steer`, `followUp`; nunca `aside`). Este plano só liga o
que o servidor aceita.

## Estado atual (no branch 174; confira no 175)

Kotlin, `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/`:
- `data/MessageController.kt:25` — `internal fun supportsSessionControl(provider: String?) = provider == "omp" || provider == "zeroclaw"`;
  `:27` modos por provedor (`"omp" -> preference`); `:330` só o omp pede controles.
- `ReadingScreen.kt:142` `ompTools` (deve continuar só omp), `:144` uso de contexto
  (`provider == "omp" || provider == "claude" || provider == "codex"`), `:146` modos de entrega
  (`"omp" -> listOf("aside", "followUp", "steer")`), `:399` e `:994` botões do omp.
- `data/SessionRepository.kt:12` — sessões com controle (`omp`/`zeroclaw`).
Rust, `zaplaud-rs/crates/`:
- `zaplaud-core/src/rules/composer.rs:7` (controles: `"omp" | "zeroclaw"`), `:11` (modos: `"omp" => &["aside","followUp","steer"]`),
  `:17` (contexto: `"omp" | "claude" | "codex"`), `:24`.
- `zaplaud-core/src/model.rs:801`, `:1602` — listas `omp | zeroclaw`.
- `zaplaud-ui/src/composer.rs:472`, `:763` (`let can_control = enabled && provider == "omp";`), `:864`;
  `zaplaud-ui/src/aside.rs:98` (aside: deve continuar só omp).

## Comandos

| Propósito | Comando | Esperado |
|---|---|---|
| Kotlin | `android/gradlew -p android :shared:testAndroidHostTest :app:testDebugUnitTest :app:lintDebug` | `BUILD SUCCESSFUL` |
| Rust core | `cd zaplaud-rs && cargo test -p zaplaud-core --locked` | passa |
| Rust UI | `cd zaplaud-rs && cargo build --locked -p zaplaud-ui --bin zaplaud` | sai 0 |
| Formato | `rustfmt --check` nos arquivos Rust tocados | sai 0 |

Proibido sem autorização do dono: emulador, simulador, Xvfb, aparelhos.

## Escopo

**Pode mudar**: os arquivos citados acima e os testes vizinhos (`android/shared/src/commonTest/…`, `#[cfg(test)]`),
`android/shared/src/commonMain/composeResources/values/strings.xml`, `docs/zaplaud-paridade.md`, `CHANGELOG.md`.
**Fora**: servidor, página, mod; aside e ferramentas do omp (`ompTools`, `aside.rs`) continuam só omp.

## Git

`git worktree add /tmp/habblaud-176 -b advisor/176-commandcode-zaplaud-mensagens advisor/175-commandcode-mod`.
Commits `feat(zaplaud): …`. Sem push.

## Passos

### Passo 1: modos de entrega e envio

Nos dois clientes, `commandcode` ganha os modos `followUp` e `steer` (sem `aside`), com o mesmo padrão do omp
(`followUp`). Teste: com `provider: "commandcode"` e `canMessage: true` no snapshot, o envio sai com `deliverAs` do modo
escolhido; `aside` não aparece.

**Verificar**: Kotlin e Rust core → passam.

### Passo 2: controles

Acrescente `commandcode` às listas de controle (`supportsSessionControl`, `SessionRepository.kt:12`,
`composer.rs:7`, `model.rs:801/1602`, `composer.rs:763` da UI), mostrando **só** os controles que o 175 entregou. O
botão de parar do Command Code usa o texto novo `stop_after_step` = "Parar depois da etapa atual" (Kotlin
`strings.xml`; o Rust gera os textos dele). Teste por cliente: cada controle entregue monta o corpo de
`/api/messages/control` igual ao da página; os não entregues não aparecem.

**Verificar**: Kotlin e Rust core → passam; `cargo build -p zaplaud-ui` → sai 0.

### Passo 3: uso de contexto

Acrescente `commandcode` à condição de uso de contexto (`ReadingScreen.kt:144`, `composer.rs:17`). Teste com um
snapshot que traz `context` para um agente `commandcode`.

**Verificar**: Kotlin e Rust core → passam.

### Passo 4: paridade e changelog

Atualize a linha do Command Code em `docs/zaplaud-paridade.md` (de "mensagens: não" para os recursos entregues, nos
dois clientes). `CHANGELOG.md` (Não lançado): uma linha.

**Verificar**: `grep -n "Command Code" docs/zaplaud-paridade.md CHANGELOG.md` → as linhas novas.

## Critérios de pronto

- [ ] Gradle `BUILD SUCCESSFUL`; `cargo test -p zaplaud-core` e `cargo build -p zaplaud-ui` saem 0
- [ ] `ompTools` e `aside.rs` continuam só omp (`grep -n '"commandcode"' …/ReadingScreen.kt zaplaud-rs/crates/zaplaud-ui/src/aside.rs` não acha nas linhas do aside/ferramentas)
- [ ] Nenhum emulador, simulador, Xvfb ou aparelho usado
- [ ] Linha do 176 em `plans/README.md`

## Condições de PARADA

- O 175 não está DONE, ou entregou controles diferentes dos que este plano supõe e não dá para ver quais.
- Um dos clientes não recebe a mudança: registre a pendência em `docs/zaplaud-paridade.md` e PARE antes de mexer só
  no outro.
- O teste só roda em emulador, simulador ou Xvfb.

## Notas de manutenção

- Se o Command Code ganhar `abort` na API de mods, o texto "Parar depois da etapa atual" volta a "Parar" nos três
  clientes juntos.
