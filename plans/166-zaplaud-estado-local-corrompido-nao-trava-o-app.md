# Plano 166: Zaplaud: dados locais danificados não fecham nem travam o app; ele recomeça e avisa

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. O revisor cuida de
> `plans/README.md`.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat c8fd8c83..HEAD -- zaplaud-rs/crates/zaplaud-store/src/state.rs zaplaud-rs/crates/zaplaud-store/tests/persistence.rs zaplaud-rs/crates/zaplaud-ui/src/main.rs android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/data/LocalStateStore.android.kt android/shared/src/iosMain/kotlin/br/com/xlinx/habblaud/data/LocalStateStore.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/LocalStateStore.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ZaplaudApp.kt android/shared/src/commonMain/composeResources/values/strings.xml docs/zaplaud-paridade.md`
> Se algum mudou desde `c8fd8c83`, compare os trechos de "Estado atual" com o código vivo; se não baterem, é PARADA.

## Status

- **Prioridade**: P1 · **Esforço**: M · **Risco**: MED (mexe na abertura do armazenamento dos três alvos; muda de
  propósito um contrato testado)
- **Depende de**: nenhum · **Categoria**: bug
- **Planejado em**: commit `c8fd8c83`, 2026-11-26 (auditoria de lançamento comercial)

## Por que importa

Um arquivo de estado local ilegível (queda de energia, disco cheio, edição manual, versão futura que gravou outro
formato) deixa o Zaplaud inutilizável sem saída para o cliente:

- **Desktop (Rust)**: `settings.json` inválido faz a janela abrir e sumir na hora, com o motivo só no terminal;
  `local_state.json` inválido deixa o app aberto, mas toda ação falha com "Não foi possível acessar o armazenamento
  seguro.", texto que aponta para o chaveiro e não para o arquivo. Não há botão para recomeçar.
- **Android**: os três DataStore não têm tratador de corrupção; o `theme` lido na composição lança
  `CorruptionException` e o app fecha ao abrir, em laço.
- **iPad**: `local_state.json` inválido faz o objeto `StateDisk` falhar ao iniciar; toda operação de estado lança.

Para um produto vendido, isso vira chamado de suporte com "reinstale o app". Depois deste plano, ao abrir, cada
cliente põe de lado o arquivo ilegível (desktop e iPad guardam a cópia como `<nome>.corrupt-<milissegundos>`),
recomeça com ele vazio e mostra uma vez: "Alguns dados locais do Zaplaud estavam danificados e foram recomeçados.
Confira as configurações e os servidores."

## Estado atual

### Rust (`zaplaud-rs/crates/zaplaud-store/src/state.rs`)

- Leitura de JSON (`:173-179`): erro de parse sobe como `StoreError::Json`.

```rust
fn read_object(path: &Path) -> Result<Map<String, Value>> {
    match fs::read(path) {
        Ok(bytes) => Ok(serde_json::from_slice(&bytes)?),
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(Map::new()),
        Err(e) => Err(e.into()),
    }
}
```

- `StoreError` (`:16-24`): `Io`, `Json`, `ConnectionChanged`.
- `with_dirs` (`:285-308`): cria `data` e `cache`; sob `self.locked`, se `settings.json` **não existe**, importa as
  preferências antigas do Java (`~/.java/.userPrefs/br/com/xlinx/zaplaud/prefs.xml`, fora do Android) e grava o
  arquivo. Não lê `local_state.json`.
- `state()` (`:317-372`) e `settings()` (`:616-630`) chamam `read_object` em **toda** operação, sob o lock consultivo
  `locked()` (`:312-316`, arquivo `.state.lock`). Gravação sempre por `atomic_write` (`:196-212`: `.tmp` + `sync_all` +
  `rename`).
- `LocalStateStore::new()` é chamado em vários pontos do desktop, às vezes em paralelo na abertura:
  `zaplaud-ui/src/main.rs:298` (worker de rede), `window_state.rs:115` (`spawn_blocking` no `setup`), `alerts.rs:185`,
  `settings.rs:804`, `conversation_view.rs:1007`, `composer.rs:349`.
- Worker de rede (`zaplaud-ui/src/main.rs:296-322`):

```rust
                let store =
                    zaplaud_store::LocalStateStore::new().map_err(|error| error.to_string())?;
                ...
                let theme = std::env::var("ZAPLAUD_THEME")
                    .or_else(|_| store.theme().map_err(|error| error.to_string()))?;
                ...
            if result.is_err() {
                let _ = slint::invoke_from_event_loop(|| {
                    let _ = slint::quit_event_loop();
                });
            }
```

  Um `settings.json` inválido faz `store.theme()` falhar, o worker sai com erro e fecha a janela; o erro só aparece
  no `stderr` quando `main` devolve `Err`.
- Na abertura, `app.rs:226-260` lê `store.servers()`; erro vira `LoginState.set_message(strings::STORAGE_ERROR)`
  (`:256-259`). `STORAGE_ERROR` = `storage_error` em `strings.xml:37`: "Não foi possível acessar o armazenamento
  seguro."
- Contrato testado hoje, em `zaplaud-store/tests/persistence.rs:278-303`
  (`corrupt_state_errors_without_overwrite_but_corrupt_cache_is_ignored`): com a loja **já aberta**, escrever
  `{"servers":` em `local_state.json` faz `add_server` falhar e o arquivo continua byte a byte igual. O mesmo vale em
  `failed_marks_write_keeps_existing_state` (`:134-153`) e nos testes de `zaplaud-ui/src/app.rs` perto das linhas 1048
  e 1105, que escrevem `malformed` depois de abrir a loja.

### Kotlin

- Android (`android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/data/LocalStateStore.android.kt:22-25`):

```kotlin
internal val Context.localState by preferencesDataStore(name = "local_state")
private val Context.rateState by preferencesDataStore(name = "login_rate")
/** Configurações do aparelho: sobrevivem a sair da conta e a trocar de servidor (local_state é apagado nesses casos). */
private val Context.appSettings by preferencesDataStore(name = "settings")
```

  Sem `corruptionHandler`, um arquivo `.preferences_pb` ilegível faz toda leitura lançar `CorruptionException`. O tema
  é lido na composição em `android/app/src/main/java/br/com/xlinx/habblaud/MainActivity.kt:38` e
  `ZaplaudApp.kt:40` (`store.theme.collectAsState(initial = "system")`): exceção ali fecha o app. DataStore 1.1.7
  (`android/gradle/libs.versions.toml:8`) tem `androidx.datastore.core.handlers.ReplaceFileCorruptionHandler` e o
  parâmetro `corruptionHandler` em `preferencesDataStore` (conferido no AAR do cache do Gradle).
- iPad (`android/shared/src/iosMain/kotlin/br/com/xlinx/habblaud/data/LocalStateStore.kt:61`), dentro de
  `private object StateDisk`, cujo `init` (`:63-67`) chama `read()`:

```kotlin
    fun read(): MutableMap<String, JsonElement> = privateRead("$privateDirectory/local_state.json")?.let { wireJson.parseToJsonElement(it).jsonObject.toMutableMap() } ?: mutableMapOf()
```

  As configurações do iPad ficam em `NSUserDefaults` (`:58-60`), que não corrompem desse jeito: não mudam.
- `commonMain` (`android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/LocalStateStore.kt:92-136`) declara
  `expect class LocalStateStore()` e não decodifica o arquivo principal; só o cache de conversa, que já ignora erro
  (`runCatching { decodeConversation(...) }.getOrNull()` em androidMain `:171` e iosMain `:129`).
- `ZaplaudApp.kt:120-133`: `LaunchedEffect(Unit)` lê `store.servers()`; erro vira `message = strings(Res.string.storage_error)`.
  `message` aparece num diálogo (`ZaplaudApp.kt:230-235`).

## Decisão (muda um contrato de propósito)

1. **Só na abertura**: `LocalStateStore::with_dirs` (Rust) e a primeira leitura de cada arquivo (Kotlin) põem de lado
   um arquivo **ilegível** e seguem com ele vazio. Ilegível = JSON que não é objeto (Rust e iPad) ou protobuf inválido
   (Android). Erro de E/S (permissão, disco) **não** é ilegível: continua como hoje.
2. **Durante o uso nada muda**: uma operação que encontra o arquivo ilegível com a loja já aberta continua falhando sem
   sobrescrever. Os testes `corrupt_state_errors_without_overwrite_but_corrupt_cache_is_ignored` e
   `failed_marks_write_keeps_existing_state` continuam valendo sem mudança; o teste novo documenta o contrato novo de
   abertura. Por que mudar: o "nunca sobrescreve" existia para não perder dados do usuário; com o arquivo **renomeado**
   (não apagado) o original fica no disco, e o app volta a funcionar sem o cliente apagar a pasta à mão.
3. **Android descarta**: `ReplaceFileCorruptionHandler` troca o conteúdo; o protobuf ilegível não é legível pelo
   usuário nem acessível fora do app, então guardar cópia não ajuda. O tratador vale em qualquer leitura (é como a API
   do DataStore funciona), mas o DataStore só lê o disco na primeira vez e depois das próprias gravações: na prática é
   a abertura. Fica registrado.
4. **Aviso uma vez** (`local_state_reset`), lido logo depois da abertura.

## Regras do repositório (valem para este plano)

- Textos visíveis do Zaplaud ficam em `android/shared/src/commonMain/composeResources/values/strings.xml`; o Rust gera
  `strings::NOME_EM_MAIUSCULAS` desse arquivo na compilação. Textos do Habblaud web passam por `tr('texto em PT')` com
  traduções em `shared/locales/` (`npm run i18n:check -- --strict`); este plano não muda a página.
- Toda mudança visível entra em "Não lançado" no `CHANGELOG.md`.
- Mudança de comportamento num cliente Zaplaud entra no outro na mesma entrega, ou vira pendência em
  `docs/zaplaud-paridade.md`.
- Verificação só por compilação e testes de host. Emulador, simulador, Xvfb e aparelhos do dono só com autorização
  expressa dele: não use. O código `iosMain` não compila no Linux: escreva-o com cuidado e registre como não compilado.
- Nada de conteúdo do estado (rascunhos, servidores) em log ou mensagem.

## Comandos

Na worktree (veja "Fluxo git"); `npm ci` uma vez antes (os testes de contrato do `zaplaud-core` sobem o servidor Node).

| Para quê | Comando (de onde) | Esperado |
|---|---|---|
| Teste focado | `ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-store --test persistence` (de `zaplaud-rs/`) | todos passam |
| Formatação Rust | `cargo fmt --check` (de `zaplaud-rs/`) | saída 0 |
| Clippy | `cargo clippy --locked --workspace --all-targets -- -D warnings` (de `zaplaud-rs/`) | saída 0 |
| Testes Rust sem tela | `ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-core -p zaplaud-store` e `ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-ui --lib --bin zaplaud` (de `zaplaud-rs/`) | todos passam |
| Kotlin | `ANDROID_HOME=/home/anderson/Android/Sdk ./gradlew :shared:testAndroidHostTest :app:testDebugUnitTest :app:lintDebug --max-workers=3` (de `android/`) | BUILD SUCCESSFUL |
| Habblaud | `npm run typecheck`, `npm test`, `npm run i18n:check -- --strict` (da raiz) | saída 0; `npm test` mantém 206 arquivos, 2972 passados, 7 pulados |

Os alvos Rust acima não precisam de tela (testes Slint usam plataforma headless). Não rode `xvfb-run` nem
`cargo test --workspace` sem alvos. Use `CARGO_TARGET_DIR=/tmp/zaplaud-rs-target-166`.

## Escopo

**Dentro:** `zaplaud-rs/crates/zaplaud-store/src/state.rs`, `zaplaud-rs/crates/zaplaud-store/tests/persistence.rs`,
`zaplaud-rs/crates/zaplaud-ui/src/main.rs`,
`android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/data/LocalStateStore.android.kt`,
`android/shared/src/iosMain/kotlin/br/com/xlinx/habblaud/data/LocalStateStore.kt`,
`android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/LocalStateStore.kt` (só a declaração nova),
`android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ZaplaudApp.kt`,
`android/shared/src/androidHostTest/kotlin/br/com/xlinx/habblaud/LocalStateRecoveryTest.kt` (criar),
`android/shared/src/commonMain/composeResources/values/strings.xml`, `CHANGELOG.md`, `docs/zaplaud-paridade.md`.

**Fora:**
- Recuperar durante o uso (dentro de `state()`/`settings()`): não; veja a decisão 2.
- `window.json` (`window_state.rs`), cache de avatares e cache de conversa: já ignoram arquivo ruim ou são cache.
- O texto de `storage_error`: continua para erros de E/S de verdade.
- Botão "apagar dados locais" em Configurações: ninguém pediu; o rename já resolve.
- Falha de `LocalStateStore::new()` por E/S (pasta sem permissão) no worker: continua fechando a janela; fica como nota.

## Fluxo git

- Do clone de desenvolvimento: `git worktree add /tmp/habblaud-166 -b advisor/166-zaplaud-estado-local-corrompido-nao-trava-o-app producao`.
  Nunca trabalhe em `~/apps/habblaud` (produção).
- Commits em português no estilo convencional, por exemplo
  `fix(zaplaud): dados locais danificados não fecham o app; ele recomeça e avisa`.
- Sem push, sem merge, sem deploy.

## Passos

### Passo 1: Rust põe de lado o arquivo ilegível ao abrir (teste primeiro)

1. Em `zaplaud-store/tests/persistence.rs`, escreva os testes 1 e 2 do "Plano de testes" (vão falhar: `take_recovered`
   não existe).
2. Em `state.rs`:
   - Um registro do processo, por pasta de dados, ao lado de `ORDERING` (`:77`):
     `static RECOVERED: LazyLock<Mutex<std::collections::HashSet<PathBuf>>> = LazyLock::new(Default::default);`
     É por pasta porque os testes rodam em paralelo com pastas temporárias diferentes, e por processo porque várias
     partes do desktop abrem a loja ao mesmo tempo na abertura (quem abre primeiro renomeia; quem pergunta depois
     ainda vê o aviso).
   - Função:

```rust
/// Arquivo que não é um objeto JSON vira `<nome>.corrupt-<ms>` e o app segue com ele vazio. Erro de E/S não conta:
/// fica para a operação seguinte informar, como antes.
fn set_aside_if_corrupt(path: &Path) -> Result<bool> {
    if !matches!(read_object(path), Err(StoreError::Json(_))) {
        return Ok(false);
    }
    let millis = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map_or(0, |elapsed| elapsed.as_millis());
    let name = path.file_name().unwrap_or_default().to_string_lossy();
    fs::rename(path, path.with_file_name(format!("{name}.corrupt-{millis}")))?;
    Ok(true)
}
```

   - Em `with_dirs`, **dentro** do `store.locked(|| { ... })` e **antes** do `if !path.exists()` de `settings.json`:

```rust
            let mut recovered = false;
            for name in ["settings.json", "local_state.json"] {
                recovered |= set_aside_if_corrupt(&store.dirs.data.join(name))?;
            }
            if recovered {
                RECOVERED.lock().unwrap_or_else(|e| e.into_inner()).insert(store.dirs.data.clone());
            }
```

     Com `settings.json` renomeado, o bloco existente recria o arquivo (e reimporta as preferências Java, se houver).
   - Método público, com doc:

```rust
    /// `true` uma vez depois que alguma abertura da loja nesta pasta pôs de lado um arquivo ilegível.
    pub fn take_recovered(&self) -> bool {
        RECOVERED.lock().unwrap_or_else(|e| e.into_inner()).remove(&self.dirs.data)
    }
```

3. Os nomes `*.corrupt-*` não casam com `delete_files` (prefixos `conversation-`/`attachment-`) nem com
   `trim_conversation_cache`: confira lendo `state.rs:84-118` e `:364-372`; não mude esses filtros.

**Verificação**: `ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-store --test persistence` passa, inclusive os
dois testes novos e `corrupt_state_errors_without_overwrite_but_corrupt_cache_is_ignored` **sem alteração**.

### Passo 2: Rust não fecha a janela por causa do tema e mostra o aviso

1. `strings.xml`, perto de `storage_error` (linha 37):
   `<string name="local_state_reset">Alguns dados locais do Zaplaud estavam danificados e foram recomeçados. Confira as configurações e os servidores.</string>`
2. `zaplaud-ui/src/main.rs`, no worker (`:297-305`):

```rust
                let recovered = store.take_recovered();
                // Tema ilegível não pode fechar a janela: cai no do sistema.
                let theme = std::env::var("ZAPLAUD_THEME")
                    .ok()
                    .or_else(|| store.theme().ok())
                    .unwrap_or_else(|| "system".into());
                update_ui(&weak, move |window| {
                    window.global::<Theme>().set_dark(theme == "dark")
                });
                if recovered {
                    update_ui(&weak, |window| {
                        window
                            .global::<ShellState>()
                            .set_message(strings::LOCAL_STATE_RESET.into())
                    });
                }
```

   O diálogo de `ShellState.message` fica na raiz da janela (`ui/app.slint:157-159`), visível também com a tela de
   login aberta.

**Verificação**: `cargo fmt --check`, clippy `-D warnings` e
`ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-ui --lib --bin zaplaud` saem com 0.

### Passo 3: Android recomeça o DataStore ilegível (teste primeiro)

1. Crie `LocalStateRecoveryTest.kt` (teste 3 do "Plano de testes").
2. Em `LocalStateStore.android.kt`, antes das linhas 22-25:

```kotlin
private val recoveredState = java.util.concurrent.atomic.AtomicBoolean(false)
/** Arquivo do DataStore ilegível recomeça vazio em vez de fechar o app; a tela avisa uma vez. */
internal fun resetOnCorruption() = ReplaceFileCorruptionHandler { recoveredState.set(true); emptyPreferences() }
internal fun takeRecoveredState(): Boolean = recoveredState.getAndSet(false)
```

   e passe `corruptionHandler = resetOnCorruption()` aos três `preferencesDataStore(...)`. Imports:
   `androidx.datastore.core.handlers.ReplaceFileCorruptionHandler`, `androidx.datastore.preferences.core.emptyPreferences`.
3. `commonMain/.../data/LocalStateStore.kt`, dentro de `expect class LocalStateStore()` (antes de `suspend fun clear()`,
   linha 135): `/** `true` uma vez se um arquivo de estado ilegível foi recomeçado ao abrir. */ fun takeRecovered(): Boolean`.
   No Android: `actual fun takeRecovered(): Boolean = takeRecoveredState()`.

**Verificação**: de `android/`, `ANDROID_HOME=/home/anderson/Android/Sdk ./gradlew :shared:testAndroidHostTest --max-workers=3`
→ BUILD SUCCESSFUL, com `LocalStateRecoveryTest` entre os testes executados
(`ls shared/build/test-results/*/TEST-br.com.xlinx.habblaud.LocalStateRecoveryTest.xml` acha o arquivo).

### Passo 4: iPad põe de lado `local_state.json` ilegível (não compilado)

Em `iosMain/.../data/LocalStateStore.kt`, dentro de `private object StateDisk` (`:47-69`). `read()` (`:61`) roda em
**toda** operação; para manter a decisão 2 (só na abertura), **não** mexa nele: ponha a recuperação no `init`
(`:63-67`), que roda uma vez quando o objeto nasce, antes do `read()` que já está lá:

```kotlin
    var recovered = false
    /** Arquivo que não é um objeto JSON vira `local_state.json.corrupt-<ms>`; o app segue com ele vazio. */
    private fun setAsideIfCorrupt() {
        val path = "$privateDirectory/local_state.json"
        val text = privateRead(path) ?: return
        try {
            wireJson.parseToJsonElement(text).jsonObject
        } catch (_: IllegalArgumentException) {
            // SerializationException e o `jsonObject` de JSON que não é objeto são IllegalArgumentException.
            val aside = "$path.corrupt-${(NSDate().timeIntervalSince1970 * 1000).toLong()}"
            check(NSFileManager.defaultManager.moveItemAtPath(path, aside, null)) { "Could not set aside local state" }
            recovered = true
        }
    }
```

e a primeira linha do `init` passa a ser `setAsideIfCorrupt()`. Declare `recovered` e a função **antes** do `init`
(inicialização de propriedades em Kotlin segue a ordem do arquivo). Em `actual class LocalStateStore`:
`actual fun takeRecovered(): Boolean = StateDisk.recovered.also { StateDisk.recovered = false }`. `platform.Foundation.*`
já está importado (`:12`).

**Verificação**: não há compilação iOS no Linux. Confira por leitura que `read()` ficou igual
(`git diff -- android/shared/src/iosMain` não mostra a linha 61 mudada) e que
`grep -rn "actual fun takeRecovered" android/shared/src/iosMain android/shared/src/androidMain` acha as duas
implementações.

### Passo 5: aviso no Kotlin

`ZaplaudApp.kt:120-133`, logo depois de `servers = store.servers()` (dentro do `try`):
`if (store.takeRecovered()) message = strings(Res.string.local_state_reset)`.

**Verificação**: de `android/`, `ANDROID_HOME=/home/anderson/Android/Sdk ./gradlew :shared:testAndroidHostTest :app:testDebugUnitTest :app:lintDebug --max-workers=3`
→ BUILD SUCCESSFUL.

### Passo 6: documentação

- `CHANGELOG.md`, "Não lançado", `### Corrigido` (crie-a depois de `### Alterado` se faltar): `- **Zaplaud:** dados
  locais danificados não fecham nem travam mais o app: ele recomeça com eles vazios e avisa. No desktop e no iPad a
  cópia danificada fica ao lado, como `<arquivo>.corrupt-<data>`.`
- `docs/zaplaud-paridade.md`, tabela "Recursos": `| Dados locais danificados recomeçam com aviso | Android: sim (descarta o arquivo); iPad: escrito, não compilado | sim | Desktop e iPad guardam a cópia como `<nome>.corrupt-<ms>` na pasta de dados. Só na abertura; durante o uso, um arquivo que ficou ilegível continua dando erro sem ser sobrescrito. |`

**Verificação**: `npm run typecheck`, `npm test`, `npm run i18n:check -- --strict` saem com 0; `git status` só com
arquivos do escopo.

## Plano de testes

Rust, `zaplaud-store/tests/persistence.rs` (padrão: `corrupt_state_errors_without_overwrite_but_corrupt_cache_is_ignored`
no mesmo arquivo; use o helper `store(root)`):

1. `unreadable_files_are_set_aside_when_the_store_opens`: crie `root/data` com `fs::create_dir_all`; escreva
   `local_state.json` = `{"servers":` e `settings.json` = `[1]` (JSON válido que não é objeto). `let s = store(root)`
   não falha; `s.take_recovered()` é `true` e, de novo, `false`; `s.servers()?` está vazio; `s.theme()` é `Ok` (não
   compare o valor: o import das preferências Java lê o `HOME` real, como nos outros testes); `s.add_server("https://one.invalid")`
   funciona. Na pasta `data` há exatamente um `local_state.json.corrupt-*` com os bytes `{"servers":` e um
   `settings.json.corrupt-*` com `[1]`.
2. `readable_files_are_not_set_aside`: loja nova, `add_server`, reabrir com `store(root)`: `take_recovered()` é `false`
   e nenhum nome em `data` contém `.corrupt-`.
3. Kotlin, `android/shared/src/androidHostTest/kotlin/br/com/xlinx/habblaud/LocalStateRecoveryTest.kt` (padrão de
   estrutura: `MermaidResponseLimitTest.kt` na mesma pasta; `kotlin.test`, `runBlocking`):
   `corruptPreferencesStartEmptyAndReportOnce`: arquivo temporário `x.preferences_pb` (a extensão é exigida) com os
   bytes `0xFF 0xFF 0xFF`; `PreferenceDataStoreFactory.create(corruptionHandler = resetOnCorruption(), scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { file }`;
   `data.first()` é vazio; `takeRecoveredState()` é `true` e depois `false`. Cancele o `scope` no fim.

Os testes existentes que escrevem lixo com a loja aberta (`persistence.rs:134-153`, `:278-303`; `app.rs` perto de
1048 e 1105) **não mudam** e precisam continuar passando.

## Critérios de conclusão

- [ ] `grep -n "fn set_aside_if_corrupt\|pub fn take_recovered" zaplaud-rs/crates/zaplaud-store/src/state.rs` acha as duas
- [ ] `grep -c "corruptionHandler = resetOnCorruption()" android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/data/LocalStateStore.android.kt` dá 3
- [ ] `grep -n 'name="local_state_reset"' android/shared/src/commonMain/composeResources/values/strings.xml` acha 1 linha
- [ ] `grep -n "store.theme().map_err" zaplaud-rs/crates/zaplaud-ui/src/main.rs` não acha nada
- [ ] Testes 1, 2 e 3 existem e passam; `git diff c8fd8c83 -- zaplaud-rs/crates/zaplaud-store/tests/persistence.rs` só **acrescenta** linhas
- [ ] `cargo fmt --check`, clippy, os dois `cargo test` sem tela, o Gradle e os três comandos npm saem com 0
- [ ] `CHANGELOG.md` e `docs/zaplaud-paridade.md` com as linhas do passo 6
- [ ] `git status` só com arquivos do escopo

## Condições de PARADA

- Algum teste existente que escreve lixo com a loja aberta passar a falhar: a recuperação vazou para o uso; não ajuste
  o teste.
- `set_aside_if_corrupt` precisar rodar fora do `locked()` para funcionar.
- O teste 3 não disparar o tratador (o DataStore aceitar os bytes `FF FF FF` ou falhar com outro erro), ou o teste de
  host do DataStore falhar com "Method ... not mocked" do `android.jar`: pare e relate; não adicione Robolectric.
- Precisar de `expect`/`actual` além de `takeRecovered` em `LocalStateStore`.
- `preferencesDataStore` não aceitar `corruptionHandler` na versão do catálogo.

## Notas de manutenção

- **Porte Rust do proxy de cota (omp-tenant 046)**: sem relação; nada a espelhar.
- As cópias `*.corrupt-*` não são apagadas pelo app. Cada uma só nasce quando um arquivo fica ilegível, então não
  crescem sozinhas; se o suporte pedir, o cliente manda a cópia (contém rascunhos e endereços de servidores: trate como
  dado pessoal).
- O desktop ainda fecha a janela se `LocalStateStore::new()` falhar por E/S (pasta sem permissão, disco cheio). O
  plano 165 (registro local de falhas) não cobre esse caso porque não é pânico; se virar chamado, trate num plano
  próprio mostrando a mensagem em vez de sair.
- O iPad só se confirma compilando no Mac: na próxima rodada de iPad, rode a compilação `iosMain` e o teste
  `iosTest`; até lá a linha de paridade diz "escrito, não compilado".
- Revisor: confira que a recuperação está só em `with_dirs` (Rust) e na leitura de abertura (iPad), e que nenhum
  caminho apaga o arquivo original no desktop/iPad.
