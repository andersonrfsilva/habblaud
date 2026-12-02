# Plano 168: o Zaplaud não dá instruções de operador ao cliente

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. O revisor cuida de
> `plans/README.md`.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat c8fd8c83..HEAD -- android/shared/src/commonMain/composeResources/values/strings.xml android/app/src/main/res/values/strings.xml android/app/src/androidTest/java/br/com/xlinx/habblaud/NotificationPrivacyInstrumentedTest.kt zaplaud-rs/crates/zaplaud-ui/ui/native-strings.xml zaplaud-rs/crates/zaplaud-ui/tests/resource_generation.rs zaplaud-rs/README.md docs/zaplaud-paridade.md CHANGELOG.md`
> Se algum arquivo mudou desde `c8fd8c83`, compare os trechos de "Estado atual" com o arquivo vivo. Se não
> baterem, é PARADA.

## Status

- **Prioridade**: P2 · **Esforço**: S · **Risco**: LOW (só texto; nenhuma chave muda de nome, nenhuma regra muda)
- **Depende de**: nenhum. É o lado Zaplaud do plano 164, que trata a página web · **Categoria**: bug
- **Planejado em**: commit `c8fd8c83`, 2026-11-26 (auditoria de lançamento comercial do Habblaud/Zaplaud)

## Por que importa

O cliente do serviço hospedado usa o Zaplaud (Android, iPad, desktop Linux/macOS) contra o Habblaud do tenant.
Em Configurações › Acesso neste servidor, um recurso bloqueado mostra este aviso: "Peça ao operador do servidor
para conferir a lista HABBLAUD_REMOTE_ALLOW e se o recurso está ligado." O aviso de arquivos fala em "permissão
terminal" e "servidor fora do Docker". Um pedido expirado manda "Responda no terminal". A notificação de espera diz
"Espera sua resposta no terminal". O cliente pagante não tem terminal nem acesso à configuração do servidor.

Quando o plano estiver pronto, os quatro textos dizem o que acontece sem citar variável, Docker nem terminal. Quando
há algo a pedir, mandam falar com quem administra o servidor. A mesma redação vale para o dono que hospeda o próprio
servidor: ele é "quem administra este servidor".

## Estado atual

### O Zaplaud não tem como distinguir o cliente hospedado (por isso, uma redação só para todos)

- O Zaplaud sempre fala com a porta remota. Não existe acesso local nele.
- O servidor publica `semMarca` em `/api/health` (`server/http/app.ts:477-478`), mas nenhum dos dois clientes lê esse
  campo:
  - Kotlin chama `/api/health` só para `summaryHttp`
    (`android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/SettingsScreen.kt:165`).
  - Rust também (`zaplaud-rs/crates/zaplaud-core/src/api/routes.rs:197`).
  - `rg -n semMarca android zaplaud-rs` não acha nada.
- O `"brand neutral"` da fixture (`zaplaud-rs/crates/zaplaud-core/tests/contract.rs:534`) só afeta
  `cast_runtime()`.
- **Decisão**: não condicione nada e não leia `semMarca`. Use uma redação neutra que sirva ao dono e ao cliente
  hospedado. Isso evita código novo nos dois clientes.

### Onde ficam os textos e como o Rust os recebe

- **Kotlin** (Android e iPad): `android/shared/src/commonMain/composeResources/values/strings.xml` é o único
  idioma, porque não há `values-xx`.
- **Rust** (desktop): `zaplaud-rs/crates/zaplaud-ui/build.rs` chama `resource_gen.rs`. Esse gerador lê o mesmo
  `strings.xml` (`resource_gen.rs:12`) e gera `strings.rs` no `OUT_DIR`, com uma constante por chave
  (`ACCESS_ALLOW_HINT`, `PERMISSION_EXPIRED`…) e `ALL: &[(&str, &str)]` (`resource_gen.rs:46`).
  - O `cargo:rerun-if-changed` (`build.rs:18-21`) faz o próximo `cargo build`/`cargo test` pegar a mudança.
  - **O executor não edita nenhum arquivo Rust de texto.**
  - `docs/zaplaud-paridade.md:13-15` registra a mesma regra.
- `zaplaud-rs/crates/zaplaud-ui/ui/native-strings.xml` só tem textos do desktop. Ele tem três chaves:
  `picker_paths`, `picker_paths_hint` e `permission_more_lines`. Nenhuma está em escopo.
- `android/app/src/main/res/values/strings.xml` tem 67 linhas, com textos do app Android (endereço, rede,
  entregas, resumo). Nenhum cita variável, comando, `localhost`, Docker ou terminal. Nada muda nesse arquivo.

### Inventário: textos que mudam (os 4 estão em `android/shared/src/commonMain/composeResources/values/strings.xml`)

| # | Linha | Chave | Texto de hoje | Onde aparece | Texto novo |
|---|---|---|---|---|---|
| 1 | 270 | `access_allow_hint` | Peça ao operador do servidor para conferir a lista HABBLAUD_REMOTE_ALLOW e se o recurso está ligado. | Configurações › Acesso neste servidor, quando algum recurso está bloqueado. Kotlin: `SettingsScreen.kt:385-387`. Rust: `zaplaud-ui/src/settings.rs:278-280`. | Para liberar um recurso bloqueado, fale com quem administra este servidor. |
| 2 | 271 | `access_files_hint` | Arquivos exigem a permissão terminal e um servidor fora do Docker. | Mesma tela, com arquivos bloqueados e conversas liberadas. Kotlin: `SettingsScreen.kt:388`. Rust: `settings.rs:281-283`. | Este servidor não oferece o navegador de arquivos. |
| 3 | 117 | `permission_expired` | Pedido expirado. Responda no terminal. | Folha de aprovação/pergunta depois do prazo. Kotlin: `PermissionSheet.kt:189`. Rust: `zaplaud-ui/src/permission.rs:304`. | Pedido expirado. Não dá mais para responder por aqui. |
| 4 | 179 | `notify_waiting` | Espera sua resposta no terminal | Notificação de agente "esperando" sem pedido respondível (`WaitKind.Terminal`). Kotlin: `data/AlertWatcher.kt:111` (o corpo vira `"$label: $motivo"`, `AlertWatcher.kt:116-122`). Rust: `zaplaud-core/src/rules/alerts.rs:129`. | Espera sua resposta |

### Inventário: textos que ficam (não mexa)

| Linha | Chave | Texto | Por que fica |
|---|---|---|---|
| 9, 291 | `role_tiny`, `settings_summarize_needs_tiny` | "Tiny (resumos)", "Para ligar os resumos, escolha um modelo para o papel Tiny abaixo." | O ajuste está no próprio app (seção Papéis, logo abaixo), não no servidor. O texto só aparece com runtime omp (`SettingsScreen.kt:262`, `ompTools` em `ReadingScreen.kt:135`), e o tenant é ZeroClaw. |
| 292 | `settings_summarize_unavailable` | "O servidor não informou um resumidor disponível." | Só informa. Não manda operar nada. |
| 10, 17, 18, 20, 21 | `role_default`, `role_no_models`, `roles_saving`, `roles_hint`, `roles_load_error` | textos dos papéis do omp | A seção Papéis só aparece com runtime omp (`SettingsScreen.kt:264`). Nenhum deles é instrução de operação. |
| 229 | `aside_queued` | "esperando o omp buscar…" | Só omp. |
| 93 | `message_guard_required` | "O servidor precisa ser atualizado para enviar mensagens." | Só aparece com servidor antigo. O tenant recebe o Habblaud atual a cada release. Diz o que falta, sem comando. |
| 125 | `permission_terminal` | "Terminal" (botão de devolver o pedido ao terminal) | Decisão `terminal` do Claude Code/omp. O ZeroClaw do tenant não tem folha de aprovação. Para o dono, a opção é real. |
| 162, 163, 76, 92, 111, 320 | `cast_unavailable`, `cast_forbidden`, `terminal_blocked`, `messages_blocked`, `permissions_blocked`, `deliveries_blocked` | "… bloqueado(s) pelo servidor", "O auxiliar do servidor não está disponível." | Dizem o que está indisponível, sem mandar operar o servidor. |

## Comandos

| Propósito | Comando (diretório) | Esperado |
|---|---|---|
| Dependências Node (contrato Rust) | `npm ci` (raiz da worktree) | sai com 0 |
| Kotlin host + lint | `ANDROID_HOME=/home/anderson/Android/Sdk ./gradlew :shared:testAndroidHostTest :app:testDebugUnitTest :app:lintDebug --max-workers=3` (`android/`) | `BUILD SUCCESSFUL` |
| Compilar o teste instrumentado editado (sem rodar) | `ANDROID_HOME=/home/anderson/Android/Sdk ./gradlew :app:compileDebugAndroidTestKotlin --max-workers=3` (`android/`) | `BUILD SUCCESSFUL` |
| Formato Rust | `cargo fmt --check` (`zaplaud-rs/`) | sai com 0 |
| Clippy | `cargo clippy --locked --workspace --all-targets -- -D warnings` (`zaplaud-rs/`) | sai com 0 |
| Testes Rust sem tela | `ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-core -p zaplaud-store` e `ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-ui --test resource_generation --test emoji_fonts` e `ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-ui --lib settings::tests` (`zaplaud-rs/`) | todos passam |
| Changelog do Habblaud | `npm run i18n:check -- --strict` (raiz) | sai com 0 (nada de i18n muda aqui; confirma que nada quebrou) |

Por que só esses alvos Rust:

- `resource_generation` lê arquivos.
- `emoji_fonts` diz no `zaplaud-rs/README.md:365-366` que não precisa de display.
- Os testes de `settings.rs` montam só o estado (`settings.rs:995` em diante).
- `reading_parity` e os testes de janela de `zaplaud-ui` (`alerts.rs`, `conversation_view.rs`, `window_state.rs`)
  abrem janelas Slint e precisam de display. **Não os rode**: Xvfb e display exigem autorização do dono.
- O teste de contrato de `zaplaud-core` sobe `scripts/android-smoke.ts` e precisa do `npm ci`. Ele não precisa de
  tela.

## Escopo

**Dentro (só estes arquivos):**
- `android/shared/src/commonMain/composeResources/values/strings.xml`: as 4 linhas do inventário.
- `android/app/src/androidTest/java/br/com/xlinx/habblaud/NotificationPrivacyInstrumentedTest.kt:36`: o literal
  esperado da notificação.
- `zaplaud-rs/crates/zaplaud-ui/tests/resource_generation.rs`: teste novo.
- `zaplaud-rs/README.md:254-256`: o parágrafo que repete a instrução.
- `docs/zaplaud-paridade.md:42`: observação da linha "Acesso por servidor em Configurações".
- `CHANGELOG.md`.

**Fora:**
- Qualquer `.kt`/`.rs` de produção. Nenhuma lógica muda e nenhum cliente passa a ler `semMarca`.
- `zaplaud-ui/ui/native-strings.xml` e `android/app/src/main/res/values/strings.xml`: não têm texto em escopo.
- Nomes de chave.
- A página web (plano 164).
- O servidor.
- O `README.md` da raiz, que é documentação do operador e deve citar `HABBLAUD_REMOTE_ALLOW`.

## Fluxo git

- No clone de desenvolvimento (`/home/anderson/Desenvolvimento/agentes/habblaud`), rode
  `git worktree add /tmp/habblaud-168 -b advisor/168-zaplaud-sem-instrucoes-de-operador producao`. Trabalhe só em
  `/tmp/habblaud-168`. Nunca trabalhe em `~/apps/habblaud`, que é produção.
- Use conventional commits em português, por exemplo
  `fix(zaplaud): avisos de acesso e de espera sem instruções de operador`.
- Não faça push, merge nem deploy. Instalar APK e desktop e publicar a release é tarefa do operador.
- Nunca rode emulador, simulador, Xvfb nem aparelho. Isso exige autorização explícita do dono.

## Passos

### Passo 1: teste-guarda primeiro (Rust lê o mesmo `strings.xml`)

Em `zaplaud-rs/crates/zaplaud-ui/tests/resource_generation.rs`, depois de `every_kotlin_string_and_plural_is_generated`
(termina na linha 90), acrescente:

```rust
/// O cliente do serviço hospedado não opera o servidor: nenhum texto do Zaplaud cita variável, comando, endereço
/// local ou Docker, e os avisos de espera não mandam ao terminal.
#[test]
fn no_string_tells_the_user_to_operate_the_server() {
    for (name, text) in strings::ALL {
        for forbidden in ["HABBLAUD_", "npm run", "localhost", "127.0.0.1", "Docker"] {
            assert!(!text.contains(forbidden), "{name} cita {forbidden}: {text}");
        }
    }
    for text in [strings::PERMISSION_EXPIRED, strings::NOTIFY_WAITING] {
        assert!(!text.contains("terminal"), "{text}");
    }
}
```

**Verificação**: em `zaplaud-rs/`, `ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-ui --test resource_generation`
→ o teste novo **falha** e cita `access_allow_hint`. Os demais passam. Se o teste novo passar agora, é PARADA: o
arquivo mudou.

### Passo 2: os 4 textos no `strings.xml` do Kotlin

Em `android/shared/src/commonMain/composeResources/values/strings.xml`, troque só o conteúdo das 4 tags. Mantenha
o `name` e a posição de cada uma:

```xml
    <string name="permission_expired">Pedido expirado. Não dá mais para responder por aqui.</string>
    <string name="notify_waiting">Espera sua resposta</string>
    <string name="access_allow_hint">Para liberar um recurso bloqueado, fale com quem administra este servidor.</string>
    <string name="access_files_hint">Este servidor não oferece o navegador de arquivos.</string>
```

Em `android/app/src/androidTest/java/br/com/xlinx/habblaud/NotificationPrivacyInstrumentedTest.kt:36`, troque
`"Espera sua resposta no terminal: Comando secreto"` por `"Espera sua resposta: Comando secreto"`. Esse teste é
instrumentado. Ele só é compilado aqui, nunca rodado.

**Verificação**:
- Em `zaplaud-rs/`: `ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-ui --test resource_generation` → todos
  passam, inclusive o do Passo 1. O build regenerou `strings.rs` pelo `rerun-if-changed`.
- `rg -n "HABBLAUD_|Docker|no terminal" android/shared/src/commonMain/composeResources/values/strings.xml` →
  nenhuma linha.
- `rg -n "Responda no terminal" android/shared/src/commonMain/composeResources/values/strings.xml` → nenhuma linha.

### Passo 3: compilação e testes dos dois clientes

Rode todos os comandos da tabela "Comandos", nesta ordem:
1. `npm ci`.
2. Gradle host + lint.
3. Compilar o teste instrumentado.
4. `cargo fmt --check`.
5. Clippy.
6. Os três `cargo test` sem tela.

Os testes que tocam esses textos são:
- `NotificationTextTest.kt:19`, que compara o recurso `Res.string.notify_waiting`, não o texto, e continua igual.
- `zaplaud-ui/src/settings.rs:1115`, que compara com a constante gerada, não com o texto.
- O teste novo do Passo 1.
- O literal de `NotificationPrivacyInstrumentedTest.kt:36`, já ajustado.

**Verificação**: cada comando sai como a tabela indica.

### Passo 4: documentação

1. `zaplaud-rs/README.md:254-256`: troque
   "Se estiver bloqueado,\npeça ao operador que confira `HABBLAUD_REMOTE_ALLOW` e se o recurso está ativo." por
   "Se estiver bloqueado, o\naplicativo pede para falar com quem administra o servidor (no Habblaud, a lista
   `HABBLAUD_REMOTE_ALLOW`).".
   - O README é para quem compila e opera, então o nome da variável fica nele.
   - Mantenha a quebra de linha perto da coluna 120, como no resto do arquivo.
2. `docs/zaplaud-paridade.md:42`: no fim da coluna Observação, acrescente
   " O aviso de recurso bloqueado manda falar com quem administra o servidor, sem citar variável."
   - As duas colunas continuam `sim | sim`.
   - Não crie pendência: o mesmo `strings.xml` alimenta os dois clientes na mesma entrega.
3. `CHANGELOG.md`: em `## [Não lançado]` › `### Corrigido` (hoje na linha 216), acrescente:

```markdown
- **Zaplaud (Android/iPad/desktop):** os avisos de Configurações › Acesso, o pedido expirado e a notificação de
  espera não citam mais variável do servidor, Docker nem terminal; um recurso bloqueado manda falar com quem
  administra o servidor.
```

**Verificação**:
- `rg -n "operador que confira" zaplaud-rs/README.md` → nenhuma linha.
- `rg -c "sem citar variável" docs/zaplaud-paridade.md` → `1`.
- `npm run i18n:check -- --strict` → sai com 0.

## Plano de testes

- **Novo**: `no_string_tells_the_user_to_operate_the_server` em
  `zaplaud-rs/crates/zaplaud-ui/tests/resource_generation.rs`. Segue o modelo de
  `every_kotlin_string_and_plural_is_generated` (linhas 41-90), que lê o mesmo `strings.xml` gerado.
  - Cobre os dois clientes, porque o Kotlin usa o mesmo arquivo.
  - Falha antes do Passo 2 e passa depois.
  - Também impede um texto novo com `HABBLAUD_`, `npm run`, `localhost`, `127.0.0.1` ou `Docker`.
- **Ajustado**: `NotificationPrivacyInstrumentedTest.kt:36`, que só compila (`:app:compileDebugAndroidTestKotlin`).
- **Sem mudança**: `NotificationTextTest.kt` e os testes de `settings.rs` comparam recurso ou constante.
- **Rode**: os comandos do Passo 3. Tudo passa, com um teste a mais em `resource_generation`.

## Critérios de conclusão

- [ ] `rg -n "HABBLAUD_|npm run|localhost|127\.0\.0\.1|Docker" android/shared/src/commonMain/composeResources/values/strings.xml`
      → nenhuma linha.
- [ ] `rg -n 'name="(permission_expired|notify_waiting)">[^<]*terminal' android/shared/src/commonMain/composeResources/values/strings.xml`
      → nenhuma linha.
- [ ] `ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-ui --test resource_generation` passa, com
      `no_string_tells_the_user_to_operate_the_server`.
- [ ] Gradle `:shared:testAndroidHostTest :app:testDebugUnitTest :app:lintDebug :app:compileDebugAndroidTestKotlin`
      → `BUILD SUCCESSFUL`.
- [ ] `cargo fmt --check`, clippy com `-D warnings` e os `cargo test` sem tela → todos saem com 0.
- [ ] `git diff --stat` só lista os 6 arquivos de "Dentro", e o `strings.xml` tem 4 linhas trocadas.
- [ ] `CHANGELOG.md` tem a linha do Zaplaud em `## [Não lançado]`.

## Condições de PARADA

- O teste do Passo 1 passa antes do Passo 2. O `strings.xml` mudou, e o inventário precisa ser refeito.
- O Rust não pega o texto novo depois do Passo 2: o teste continua falhando com o texto antigo. Isso indicaria um
  `rerun-if-changed` quebrado. Não edite `strings.rs` gerado nem copie textos para o Rust.
- Algum teste de host Kotlin ou Rust compara o texto literal de uma das 4 chaves e não foi listado aqui.
  - Ajuste só se for comparação de texto puro.
  - Se o teste depender da palavra "terminal" para alguma regra, pare.
- Um comando Rust da lista falha por falta de display. Não rode Xvfb. Relate qual alvo pediu display.
- A mudança parecer exigir que um cliente leia `semMarca` ou ganhe lógica nova.
- Uma verificação falha duas vezes depois de uma correção razoável.

## Notas de manutenção

- Textos do Zaplaud que o cliente vê não citam variável, comando, endereço local nem Docker. O teste-guarda do
  Passo 1 cobra isso nos dois clientes. Instruções de operador vão para `zaplaud-rs/README.md` ou o `README.md` do
  Habblaud, nunca para `strings.xml`.
- Se um dia o Zaplaud precisar falar diferente com o dono e com o cliente hospedado, o servidor já publica
  `semMarca` em `/api/health`. Os dois clientes precisariam lê-lo na mesma entrega e registrar isso em
  `docs/zaplaud-paridade.md`.
- `notify_waiting` cobre o agente "esperando" sem pedido respondível. No tenant ZeroClaw isso quase não ocorre,
  porque o perfil é `full`, sem aprovações. Um fluxo de aprovação do ZeroClaw pelo Zaplaud seria um plano próprio.
- Depois do merge, o operador instala o APK, o iPad e o desktop. O texto do desktop só muda numa versão nova do
  binário, porque é compilado nele.
