# Plano 165: Zaplaud: quando o app fecha por erro interno, fica um registro local que o cliente copia para o suporte

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. O revisor cuida de
> `plans/README.md`.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat c8fd8c83..HEAD -- zaplaud-rs/Cargo.toml zaplaud-rs/crates/zaplaud-store/src/lib.rs zaplaud-rs/crates/zaplaud-ui/src/main.rs zaplaud-rs/crates/zaplaud-ui/src/settings.rs android/app/src/main/java/br/com/xlinx/habblaud/MainActivity.kt android/app/src/main/java/br/com/xlinx/habblaud/NotificationService.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/UiPlatform.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/SettingsScreen.kt android/shared/src/commonMain/composeResources/values/strings.xml docs/zaplaud-paridade.md`
> Se algum mudou desde `c8fd8c83`, compare os trechos de "Estado atual" com o código vivo; se não baterem, é PARADA.

## Status

- **Prioridade**: P2 · **Esforço**: M · **Risco**: LOW (só acrescenta; o caminho de falha já termina o processo)
- **Depende de**: nenhum (se o 166 entrar antes, os dois mexem no worker de `main.rs` em linhas diferentes) ·
  **Categoria**: dx / suporte
- **Planejado em**: commit `c8fd8c83`, 2026-11-26 (auditoria de lançamento comercial)

## Por que importa

Hoje, quando o Zaplaud fecha por um erro interno, não sobra nada que o cliente possa mandar ao suporte. No desktop o
binário de release é compilado com `panic = "abort"` e `strip = true`; um pânico (por exemplo, no renderizador Mermaid
de terceiros, que recebe texto do agente) fecha a janela e a mensagem vai só para o `stderr`, que ninguém vê num app
aberto pelo menu. No Android não há tratador de exceção não capturada; o rastro fica no logcat, que o cliente não sabe
abrir. Para um produto vendido, "fechou sozinho" sem rastro é um chamado sem diagnóstico. Depois deste plano, cada
cliente grava um registro curto e privado na própria pasta de dados (hora, versão, thread, local do erro, pilha;
nunca conteúdo de conversa, endereço de servidor, cookie ou nome de usuário), guarda no máximo 5 de até 64 KiB cada,
e Configurações ganha «Copiar registro de falha» para o cliente colar na conversa com o suporte. Nada vai para a rede;
nenhum SDK de terceiros.

## Estado atual

### Rust (desktop Linux/macOS; a sonda Android em Rust usa o mesmo `main`)

- `zaplaud-rs/Cargo.toml:30-35`:

```toml
[profile.release]
strip = true
opt-level = "s"
lto = "fat"
codegen-units = 1
panic = "abort"
```

  Com `panic = "abort"`, o gancho de `std::panic::set_hook` **roda** antes do aborto (a ordem é: gancho, depois abort);
  só `catch_unwind` deixa de funcionar. Não mude o perfil.
- Nenhum `set_hook`/`catch_unwind` no workspace (`grep -rn "set_hook\|catch_unwind" zaplaud-rs/crates` vazio).
- Erros só no `stderr`: `zaplaud-ui/src/main.rs:126` (`eprintln!("renderer {renderer}: {error}; reiniciando com software")`),
  `main.rs:230`, `main.rs:371` e `tray.rs:64` (`eprintln!("bandeja indisponível: {error}")`). Não são pânicos e
  ficam como estão.
- Texto do agente chega a código de terceiros em `zaplaud-ui/src/markdown/mod.rs:216`:
  `"mermaid" => mermaid_rs_renderer::render(source).ok(),` (crate `mermaid-rs-renderer` 0.3.1).
- `main()` começa em `zaplaud-ui/src/main.rs:139`; a sonda Android chama `main()` depois de
  `zaplaud_store::set_android_data_dir(root)` (`main.rs:361-368`).
- Pasta de dados: `zaplaud_store::DesktopDirs::resolve()` (`zaplaud-store/src/lib.rs:57-76`) devolve
  `DesktopDirs { data, cache }` e cria as pastas com modo 0700 (`create_private`, `lib.rs:110-122`). Linux:
  `$XDG_DATA_HOME/zaplaud` ou `~/.local/share/zaplaud`; macOS: `~/Library/Application Support/Zaplaud`;
  `ZAPLAUD_DATA_DIR/data` se definido.
- Gravação privada existente: `pub(crate) fn private_open(path)` em `zaplaud-store/src/state.rs:180-195` (abre com
  modo 0600). Reuse; não escreva outra.
- Versão: o workspace tem `version = "0.1.0"` (`Cargo.toml:6`), a mesma que `packaging/bundle-macos.sh:13` põe no
  bundle; use `env!("CARGO_PKG_VERSION")`. `httpdate` já é dependência de `zaplaud-ui` (`Cargo.toml` do crate) e
  formata a hora (`httpdate::fmt_http_date(SystemTime)`).
- Copiar texto: a janela já tem `invoke_copy_conversation(text)` (`ui/app.slint:66`), usado em `aside.rs:55-58` e
  `conversation_view.rs:1406-1410`. Mensagem de confirmação: `ShellState.set_message(...)` abre um diálogo na raiz
  (`ui/app.slint:157-159`).
- Configurações (`zaplaud-ui/src/settings.rs`): linhas montadas por `State::rows()` (`:285-573`) com
  `row(kind, key, text)` (`:119-127`); a última é `rows.push(row("button", "add", strings::ADD_SERVER));` (`:571`).
  Botões caem em `ui.on_activate` (`:749-766`), que trata `"logout"`, `"add"`, `"relogin"` antes do `_`. O laço da
  tarefa tem `store: LocalStateStore` (`:804`) e trata `Some(Command::Open)` em `:863-871`. `State` deriva `Default`
  (`:96-118`); testes de linhas em `:1096-1186` (padrão: `summary_requires_tiny_and_notification_events_require_enabled`).

### O que uma pilha de release mostra

Com `strip = true`, o binário de release não tem tabela de símbolos nem debuginfo: `Backtrace::force_capture()` deve
sair com quadros sem nome (`<unknown>`) e endereços (inferência a partir de como a `std` simboliza; não confirmado
com um binário de release nesta auditoria). O que identifica o ponto do pânico num release é a linha
`Local: arquivo:linha:coluna` (`PanicHookInfo::location()`), que o compilador grava como dado e sobrevive ao `strip`,
junto da versão. Em build de debug a pilha sai completa. O plano grava a pilha mesmo assim e diz isso no próprio
registro; não mude `strip`.

### Kotlin

- Nenhum `Thread.setDefaultUncaughtExceptionHandler` em `android/app` nem `android/shared/src/*Main`.
- Só logs: `Log.w` em `android/app/src/main/java/br/com/xlinx/habblaud/MainActivity.kt:66,93` e
  `NotificationService.kt:68,194,205`; `println` em `MermaidCodeFence.kt:112` e `HabblaudApi.kt:143`. Ficam como estão.
- Pontos de entrada do processo: `MainActivity.onCreate` (`MainActivity.kt:28-31`, chama
  `initializeStorage(applicationContext)`) e `NotificationService.onCreate` (`NotificationService.kt:41-44`, idem).
  Não há subclasse de `Application`. `initializeStorage` está em
  `android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/data/LocalStateStore.android.kt:384`.
- O app usa OkHttp (`HttpTransport.android.kt:4-8`); threads do OkHttp têm o **endereço** no nome
  (`OkHttp http://servidor/...`): o nome da thread precisa ser cortado.
- Mensagens de exceção no Kotlin carregam dados com frequência (a `SerializationException` do kotlinx inclui trecho
  do JSON de entrada; erros de rede incluem host e porta). Por isso o registro Kotlin **não** grava mensagens: só nomes
  de classe e quadros da pilha (`StackTraceElement.toString()` = classe, método, arquivo:linha).
- Versão do app: mesmo cálculo de `appVersion()` em
  `android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/UiPlatform.android.kt:41-52`
  (`versionName (versionCode)` via `PackageInfoCompat`). `minSdk = 26`, então `java.time` está disponível.
- Composição: `UiPlatform.kt:21-23` tem `LocalNotificationPlatform` (`staticCompositionLocalOf`), fornecido em
  `MainActivity.kt:79` com `CompositionLocalProvider(LocalNotificationPlatform provides notifications)`. Siga esse
  padrão para não precisar de `expect`/`actual` (o iPad não fornece e cai no padrão).
- Copiar: `AsideSheet.kt:138-147` usa `LocalClipboardManager.current` e `clipboard.setText(AnnotatedString(...))`.
- Configurações Kotlin: `SettingsScreen.kt:350-359`: seção «Servidores», botão `add_server` e, no fim, a versão
  (`Hint(stringResource(Res.string.settings_version, version))`). `Section(label)` em `:363-364`.
- iPad: o alvo iOS compartilha `commonMain`; o tratador de exceções seria `setUnhandledExceptionHook` do
  Kotlin/Native, em `iosMain`, que não compila no Linux. Exceções do Swift/UIKit nem passam por ele; o iPadOS já
  guarda esses relatórios (Ajustes > Privacidade e Segurança > Análises e Melhorias > Dados de Análise). Este plano
  deixa o iPad como **pendência registrada**: sem `LocalCrashRecord` fornecido, o botão não aparece lá.

## Regras do repositório (valem para este plano)

- Textos visíveis do Zaplaud ficam em `android/shared/src/commonMain/composeResources/values/strings.xml`; o Rust gera
  `strings::NOME_EM_MAIUSCULAS` desse arquivo na compilação. Textos do Habblaud web passam por `tr('texto em PT')` com
  traduções em `shared/locales/` (`npm run i18n:check -- --strict`); este plano não muda a página.
- Toda mudança visível entra em "Não lançado" no `CHANGELOG.md`.
- Mudança de comportamento num cliente Zaplaud entra no outro na mesma entrega, ou vira pendência em
  `docs/zaplaud-paridade.md`.
- Verificação só por compilação e testes de host. Emulador, simulador, Xvfb e aparelhos do dono só com autorização
  expressa dele: não use. Não provoque pânico no app de verdade para testar.
- O registro **nunca** contém conteúdo de conversa, endereço de servidor, cookie ou nome de usuário, e nunca sai do
  aparelho por conta própria. O servidor não muda.

## Comandos

Na worktree (veja "Fluxo git"); `npm ci` uma vez antes (os testes de contrato do `zaplaud-core` sobem o servidor Node).

| Para quê | Comando (de onde) | Esperado |
|---|---|---|
| Testes focados Rust | `ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-store crash` (de `zaplaud-rs/`) | os testes novos passam |
| Formatação Rust | `cargo fmt --check` (de `zaplaud-rs/`) | saída 0 |
| Clippy | `cargo clippy --locked --workspace --all-targets -- -D warnings` (de `zaplaud-rs/`) | saída 0 |
| Testes Rust sem tela | `ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-core -p zaplaud-store` e `ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-ui --lib --bin zaplaud` (de `zaplaud-rs/`) | todos passam |
| Kotlin | `ANDROID_HOME=/home/anderson/Android/Sdk ./gradlew :shared:testAndroidHostTest :app:testDebugUnitTest :app:lintDebug --max-workers=3` (de `android/`) | BUILD SUCCESSFUL |
| Habblaud | `npm run typecheck`, `npm test`, `npm run i18n:check -- --strict` (da raiz) | saída 0; `npm test` mantém 206 arquivos, 2972 passados, 7 pulados |

Os alvos Rust acima não precisam de tela. Não rode `xvfb-run` nem `cargo test --workspace` sem alvos. Use
`CARGO_TARGET_DIR=/tmp/zaplaud-rs-target-165`.

## Escopo

**Dentro:** `zaplaud-rs/crates/zaplaud-store/src/crash.rs` (criar), `zaplaud-rs/crates/zaplaud-store/src/lib.rs`,
`zaplaud-rs/crates/zaplaud-ui/src/main.rs`, `zaplaud-rs/crates/zaplaud-ui/src/settings.rs`,
`android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/CrashRecords.kt` (criar),
`android/shared/src/androidHostTest/kotlin/br/com/xlinx/habblaud/CrashRecordsTest.kt` (criar),
`android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/UiPlatform.kt`,
`android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/SettingsScreen.kt`,
`android/app/src/main/java/br/com/xlinx/habblaud/MainActivity.kt`,
`android/app/src/main/java/br/com/xlinx/habblaud/NotificationService.kt`,
`android/shared/src/commonMain/composeResources/values/strings.xml`, `CHANGELOG.md`, `docs/zaplaud-paridade.md`.

**Fora:**
- `[profile.release]` (`strip`, `panic`): não mude.
- Envio automático, upload, e-mail, SDK de relatório (Sentry, Crashlytics etc.): não.
- Trocar `eprintln!`/`Log.w`/`println` existentes por gravação em arquivo: não (não são falhas fatais).
- Proteger o Mermaid contra pânico: `catch_unwind` não funciona com `panic = "abort"`; é outro plano.
- `iosMain` e `MainViewController.kt`: não toque (pendência de paridade).
- Erros que `main()` devolve sem pânico (por exemplo, falha de E/S ao abrir a loja): fora; veja as notas.

## Fluxo git

- Do clone de desenvolvimento: `git worktree add /tmp/habblaud-165 -b advisor/165-zaplaud-registro-local-de-falhas producao`.
  Nunca trabalhe em `~/apps/habblaud` (produção).
- Commits em português no estilo convencional, por exemplo
  `feat(zaplaud): registro local de falhas, copiável em Configurações`.
- Sem push, sem merge, sem deploy.

## Passos

### Passo 1: módulo de registros no `zaplaud-store` (testes primeiro)

Crie `zaplaud-rs/crates/zaplaud-store/src/crash.rs` com doc de módulo
`//! Registros locais de falha: ficam na pasta de dados para o usuário copiar ao suporte; nada sai do aparelho.`
e estas funções públicas:

```rust
const KEEP: usize = 5;
const MAX_BYTES: usize = 64 * 1024;

pub fn crash_dir(dirs: &DesktopDirs) -> PathBuf {
    dirs.data.join("crashes")
}

/// Grava `crash-<ms>.txt` (até 64 KiB, modo 0600) e apaga os mais antigos além de 5.
pub fn write_crash_record(dir: &Path, millis: u128, text: &str) -> io::Result<PathBuf> { ... }

/// Texto do registro mais recente, se houver.
pub fn latest_crash_record(dir: &Path) -> Option<String> { ... }

/// Parte da mensagem de pânico que vai ao registro: até o primeiro ": ", "; " ou quebra de linha, no máximo 200 bytes.
/// O que vem depois costuma ser dado (o valor de um `Err`, o trecho de texto de um corte de string).
pub fn panic_summary(message: &str) -> &str { ... }
```

Regras de implementação:
- `write_crash_record`: `crate::create_private(dir)?`; nome `format!("crash-{millis:013}.txt")` (largura fixa: ordem
  alfabética = ordem de tempo); corte o texto em `MAX_BYTES` recuando até `text.is_char_boundary(end)`; abra com
  `crate::state::private_open(&path)?`, `set_len(0)`, `write_all`; depois liste `crash-*.txt`, ordene e remova os
  mais antigos até sobrarem `KEEP` (erro ao remover é ignorado).
- `latest_crash_record`: lista igual, pega o último, `fs::read_to_string(...).ok()`.
- `panic_summary`: menor índice entre `find(": ")`, `find("; ")`, `find('\n')`, senão o tamanho; limite 200; recue até
  fronteira de caractere.
- Em `lib.rs`: `mod crash;` e `pub use crash::{crash_dir, latest_crash_record, panic_summary, write_crash_record};`.
- Testes no próprio `crash.rs` (`#[cfg(test)] mod tests`, `tempfile` já é dev-dependency); veja "Plano de testes".

**Verificação**: `ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-store crash` → os 4 testes novos passam.

### Passo 2: gancho de pânico no desktop

Em `zaplaud-ui/src/main.rs`, crie a função e chame-a na **primeira linha** de `main()` (`:139`), antes do
`Instance::acquire`:

```rust
/// Pânico vira um registro local, sem conteúdo de conversa, que o usuário copia em Configurações para o suporte.
/// Com `panic = "abort"` no release, o gancho roda antes do aborto.
fn install_crash_recorder() {
    let Ok(dirs) = zaplaud_store::DesktopDirs::resolve() else {
        return;
    };
    let dir = zaplaud_store::crash_dir(&dirs);
    let previous = std::panic::take_hook();
    std::panic::set_hook(Box::new(move |info| {
        let now = std::time::SystemTime::now();
        let millis = now
            .duration_since(std::time::UNIX_EPOCH)
            .map_or(0, |elapsed| elapsed.as_millis());
        let location = info.location().map_or_else(
            || "?".to_owned(),
            |at| format!("{}:{}:{}", at.file(), at.line(), at.column()),
        );
        let report = format!(
            "Zaplaud {} ({}/{})\nQuando: {}\nThread: {}\nLocal: {location}\nMensagem: {}\n\n\
             Pilha (num build de release os nomes não aparecem; o Local acima identifica o ponto):\n{}\n",
            env!("CARGO_PKG_VERSION"),
            std::env::consts::OS,
            std::env::consts::ARCH,
            httpdate::fmt_http_date(now),
            std::thread::current().name().unwrap_or("sem nome"),
            zaplaud_store::panic_summary(info.payload_as_str().unwrap_or("")),
            std::backtrace::Backtrace::force_capture(),
        );
        let _ = zaplaud_store::write_crash_record(&dir, millis, &report);
        previous(info);
    }));
}
```

`PanicHookInfo::payload_as_str` existe no toolchain fixado (1.96.1). Se o compilador recusar, use
`info.payload().downcast_ref::<&str>().copied().or_else(|| info.payload().downcast_ref::<String>().map(String::as_str))`.
Não registre nada além do que está acima (nada de variáveis de ambiente, argumentos ou caminhos do usuário).

**Emenda do revisor (2026-11-26): a mensagem do pânico não entra no registro.** Cortar no primeiro `": "`, `"; "`
ou quebra de linha não garante que o começo esteja livre de dados: um `panic!` com valor interpolado e sem esses
separadores passaria inteiro. O `Local: arquivo:linha:coluna` já identifica o ponto. Portanto:
- tire a linha `Mensagem: {}` do `format!` e o argumento `panic_summary(info.payload_as_str()...)`;
- apague `panic_summary` de `zaplaud-store/src/crash.rs`, o teste `panic_summary_keeps_only_the_kind` e o nome dela
  no `pub use` de `lib.rs`;
- extraia a montagem do texto para uma função pura em `main.rs` (versão, sistema, quando, thread, local e pilha
  como parâmetros, sem parâmetro de mensagem) e teste-a: o texto contém o `Local` informado e não tem linha
  `Mensagem`.

**Verificação**: `cargo fmt --check`, clippy `-D warnings` e
`ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-ui --lib --bin zaplaud` saem com 0;
`grep -n "install_crash_recorder()" crates/zaplaud-ui/src/main.rs` acha a definição e a chamada em `main`.

### Passo 3: «Copiar registro de falha» nas Configurações do desktop

1. `strings.xml`, perto de `settings_version` (linha 273):

```xml
    <string name="settings_support">Suporte</string>
    <string name="crash_record_copy">Copiar registro de falha</string>
    <string name="crash_record_copied">Registro de falha copiado. Cole na mensagem para o suporte.</string>
```

2. `settings.rs`: campo `crash_record: bool` em `State` (`:96-118`); em `Some(Command::Open)` (`:863-871`):
   `state.crash_record = zaplaud_store::latest_crash_record(&zaplaud_store::crash_dir(store.directories())).is_some();`
   Em `rows()`, logo depois de `rows.push(row("button", "add", strings::ADD_SERVER));` (`:571`):

```rust
        if self.crash_record {
            rows.push(row("section", "", strings::SETTINGS_SUPPORT));
            rows.push(row("button", "crash-copy", strings::CRASH_RECORD_COPY));
        }
```

3. Em `ui.on_activate` (`:749-766`), antes do `_`:

```rust
                "crash-copy" => {
                    if let Some(text) = zaplaud_store::DesktopDirs::resolve()
                        .ok()
                        .and_then(|dirs| zaplaud_store::latest_crash_record(&zaplaud_store::crash_dir(&dirs)))
                    {
                        w.invoke_copy_conversation(text.into());
                        w.global::<crate::ShellState>()
                            .set_message(strings::CRASH_RECORD_COPIED.into());
                    }
                }
```

**Verificação**: `cargo fmt --check`, clippy e `ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-ui --lib --bin zaplaud`
saem com 0, com o teste 5 do "Plano de testes".

### Passo 4: tratador de exceções no Android (testes primeiro)

1. Crie `CrashRecordsTest.kt` (testes 6 a 8).
2. Crie `android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/CrashRecords.kt` (pacote
   `br.com.xlinx.habblaud`):
   - `internal fun crashRecord(threadName: String, error: Throwable, version: String, now: Long): String`: linhas
     `Zaplaud Android $version`, `Quando: ${java.time.Instant.ofEpochMilli(now)}`,
     `Thread: ${threadName.substringBefore(' ').take(40)}`, e para `error` e cada `cause` (no máximo 8, parando se
     repetir): o nome da classe (`javaClass.name`; a partir da segunda, prefixo `Causa: `) e até 60 quadros
     `\tat $element`. **Nunca** `message`, `localizedMessage` nem `stackTraceToString()` (incluem a mensagem).
   - `internal fun writeCrashRecord(dir: File, now: Long, text: String)`: `dir.mkdirs()`; arquivo
     `crash-${now.toString().padStart(13, '0')}.txt` com `text.take(64 * 1024)`; apaga os mais antigos além de 5
     (mesmas regras do Rust).
   - `internal fun latestCrashRecord(dir: File): String?` e o público `fun latestCrashRecord(context: Context): String?`
     (pasta `context.filesDir.resolve("crashes")`).
   - Público `fun installCrashRecorder(context: Context)`, idempotente por um `AtomicBoolean`: calcula a versão como
     `appVersion()` (`versionName (versionCode)`) mais ` API ${Build.VERSION.SDK_INT}`, guarda o tratador anterior
     (`Thread.getDefaultUncaughtExceptionHandler()`) e instala um que grava (dentro de `try { } catch (_: Throwable) { }`,
     para nunca impedir o encerramento) e depois chama `previous?.uncaughtException(thread, error)`. No Android o
     anterior é sempre o do runtime, que encerra o processo.
3. `MainActivity.kt:30` e `NotificationService.kt:44`: logo depois de `initializeStorage(applicationContext)`, chame
   `installCrashRecorder(applicationContext)`.

**Verificação**: de `android/`, `ANDROID_HOME=/home/anderson/Android/Sdk ./gradlew :shared:testAndroidHostTest --max-workers=3`
→ BUILD SUCCESSFUL e `ls shared/build/test-results/*/TEST-br.com.xlinx.habblaud.CrashRecordsTest.xml` acha o arquivo.

### Passo 5: botão no Kotlin

1. `UiPlatform.kt`, depois de `LocalNotificationPlatform` (`:21-23`):

```kotlin
/** Lê o último registro local de falha; quem não fornece (iPad) não mostra o botão. */
val LocalCrashRecord = staticCompositionLocalOf<() -> String?> { { null } }
```

2. `MainActivity.kt:79`: `CompositionLocalProvider(LocalNotificationPlatform provides notifications, LocalCrashRecord provides { latestCrashRecord(applicationContext) })`.
3. `SettingsScreen.kt`, depois do `TextButton` de `add_server` (`:356`) e antes da versão:

```kotlin
            val readCrashRecord = LocalCrashRecord.current
            val crashRecord by produceState<String?>(null) { value = withContext(Dispatchers.IO) { readCrashRecord() } }
            crashRecord?.let { record ->
                Section(Res.string.settings_support)
                val clipboard = LocalClipboardManager.current
                var copied by remember { mutableStateOf(false) }
                TextButton(onClick = { clipboard.setText(AnnotatedString(record)); copied = true }, Modifier.padding(horizontal = 8.dp)) {
                    Text(stringResource(if (copied) Res.string.crash_record_copied else Res.string.crash_record_copy))
                }
            }
```

   Imports como em `AsideSheet.kt` (`LocalClipboardManager`, `AnnotatedString`) e `ZaplaudApp.kt`
   (`kotlinx.coroutines.Dispatchers`, `kotlinx.coroutines.IO`, `kotlinx.coroutines.withContext`).

**Verificação**: de `android/`, `ANDROID_HOME=/home/anderson/Android/Sdk ./gradlew :shared:testAndroidHostTest :app:testDebugUnitTest :app:lintDebug --max-workers=3`
→ BUILD SUCCESSFUL.

### Passo 6: documentação

- `CHANGELOG.md`, "Não lançado", `### Adicionado`: `- **Zaplaud (desktop e Android):** quando o app fecha por um erro
  interno, fica um registro local (hora, versão e onde falhou; sem conversas, servidores ou senhas). Em Configurações >
  Suporte, «Copiar registro de falha» copia o último para mandar ao suporte. Nada é enviado pela rede.`
- `docs/zaplaud-paridade.md`, tabela "Recursos": `| Registro local de falhas, copiável em Configurações | Android: sim; iPad: **pendente** | sim | Até 5 registros de 64 KiB na pasta de dados (`crashes/`). Rust: local, mensagem cortada e pilha (sem nomes no release, por `strip`). Android: classes e pilha, sem mensagens. iPad: falta `setUnhandledExceptionHook` em `iosMain` (não compila no Linux); falhas nativas ficam nos Dados de Análise do iPadOS. |`

**Verificação**: `npm run typecheck`, `npm test`, `npm run i18n:check -- --strict` saem com 0; `git status` só com
arquivos do escopo.

## Plano de testes

Rust, `zaplaud-store/src/crash.rs` `mod tests` (padrão de pasta temporária: `zaplaud-store/tests/persistence.rs`,
helper `store`):

1. `keeps_the_five_newest_records`: 7 gravações com `millis` 1..=7; restam `crash-0000000000003.txt` a `...7.txt`;
   `latest_crash_record` devolve o texto da 7.
2. `truncates_at_a_character_boundary`: texto de `"é".repeat(40_000)` (80 000 bytes); o arquivo tem no máximo 65 536
   bytes e é UTF-8 válido.
3. `records_are_private` (`#[cfg(unix)]`): modo do arquivo `0o600` e da pasta `0o700` (padrão: `permissions_are_private`
   em `persistence.rs:378-393`).
4. `panic_summary_keeps_only_the_kind`:

```rust
assert_eq!(
    panic_summary("called `Result::unwrap()` on an `Err` value: Error { url: \"https://servidor.invalid\" }"),
    "called `Result::unwrap()` on an `Err` value"
);
assert_eq!(
    panic_summary("byte index 5 is not a char boundary; it is inside 'é' (bytes 4..6) of `segredo`"),
    "byte index 5 is not a char boundary"
);
assert_eq!(panic_summary("linha1\nlinha2"), "linha1");
let long = "é".repeat(300);
assert!(panic_summary(&long).len() <= 200 && long.starts_with(panic_summary(&long)));
```

Rust, `zaplaud-ui/src/settings.rs` `mod tests` (padrão: `summary_requires_tiny_and_notification_events_require_enabled`):

5. `crash_copy_appears_only_with_a_record`: `State::default().rows()` não tem `key == "crash-copy"`; com
   `crash_record: true`, tem, depois da linha `"add"`.

Kotlin, `android/shared/src/androidHostTest/kotlin/br/com/xlinx/habblaud/CrashRecordsTest.kt` (estrutura:
`MermaidResponseLimitTest.kt` na mesma pasta; `org.junit.Test`, `kotlin.test`):

6. `recordHasClassesAndFramesButNoMessages`: `IllegalStateException("segredo https://servidor.invalid", IOException("conteúdo da conversa"))`;
   o texto contém `java.lang.IllegalStateException`, `Causa: java.io.IOException` e `\tat `; não contém `segredo`,
   `servidor.invalid` nem `conteúdo`.
7. `threadNameLosesTheAddress`: nome `OkHttp https://servidor.invalid/api` → linha `Thread: OkHttp`.
8. `keepsFiveNewestAndReadsTheLatest`: pasta de `kotlin.io.path.createTempDirectory()`; 7 gravações; sobram 5;
   `latestCrashRecord(dir)` devolve o texto da última; texto de 70 000 caracteres fica com 65 536.

## Critérios de conclusão

- [ ] `grep -rn "set_hook" zaplaud-rs/crates/zaplaud-ui/src/main.rs` acha 1 linha
- [ ] `grep -rn "setDefaultUncaughtExceptionHandler" android/shared/src/androidMain` acha 1 linha
- [ ] `grep -c "installCrashRecorder(applicationContext)" android/app/src/main/java/br/com/xlinx/habblaud/MainActivity.kt android/app/src/main/java/br/com/xlinx/habblaud/NotificationService.kt` dá 1 em cada
- [ ] `grep -n 'name="crash_record_copy"' android/shared/src/commonMain/composeResources/values/strings.xml` acha 1 linha
- [ ] `grep -rn "\.message\|localizedMessage\|stackTraceToString" android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/CrashRecords.kt` não acha nada
- [ ] `git diff c8fd8c83 -- zaplaud-rs/Cargo.toml` vazio (perfil de release intacto)
- [ ] Os 8 testes novos existem e passam; `cargo fmt --check`, clippy, os dois `cargo test` sem tela, o Gradle e os três
      comandos npm saem com 0
- [ ] `CHANGELOG.md` e `docs/zaplaud-paridade.md` com as linhas do passo 6
- [ ] `git status` só com arquivos do escopo

## Condições de PARADA

- Precisar mudar `[profile.release]` (por exemplo, `strip`) para algo compilar ou passar: não mude; relate.
- O gancho exigir travar algo da loja (`LocalStateStore`, `.state.lock`): ele não pode depender de lock, porque o
  pânico pode acontecer com o lock na mão.
- Algum teste de privacidade (4, 6, 7) só passar enfraquecendo a asserção.
- Precisar de `expect`/`actual` novo ou de editar `iosMain`/`MainViewController.kt`.
- O lint do Android acusar o `produceState`/`LocalClipboardManager` como erro (não aviso): relate em vez de suprimir.
- Qualquer caminho novo enviar o registro pela rede ou gravá-lo fora da pasta privada do app.

## Notas de manutenção

- **Porte Rust do proxy de cota (omp-tenant 046)**: sem relação; nada a espelhar.
- O caminho `Local:` de um pânico dentro de uma dependência é absoluto na máquina que compilou o release
  (`/home/<quem compilou>/.cargo/registry/...`): é o nome de quem compila, não do cliente; já está no binário hoje.
- Para ler uma pilha de release com nomes, seria preciso guardar o binário sem `strip` de cada versão publicada e
  simbolizar endereços; fica para quando houver volume de chamados.
- Fora deste plano, e merecem plano próprio: o renderizador Mermaid de terceiros (`markdown/mod.rs:216`) pode derrubar o
  desktop com texto do agente e `catch_unwind` não ajuda com `panic = "abort"` (opções: limitar entrada ou rodar sem
  `abort` só nessa chamada); e `main()` que devolve `Err` sem pânico (por exemplo, `LocalStateStore::new()` falhando
  por E/S) ainda só escreve no `stderr`.
- iPad: na próxima rodada no Mac, instalar `setUnhandledExceptionHook` em `iosMain` gravando com a mesma forma e
  fornecer `LocalCrashRecord` em `MainViewController.kt`; então trocar "pendente" por "sim" na paridade.
- Revisor: leia o formato dos dois registros procurando qualquer campo que possa carregar texto do usuário.
