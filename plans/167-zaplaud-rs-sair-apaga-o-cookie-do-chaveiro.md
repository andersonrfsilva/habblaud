# Plano 167: Zaplaud Rust: «Sair» apaga o cookie do chaveiro mesmo depois de uma falha, ou avisa que ele ficou

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. O revisor cuida de
> `plans/README.md`.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat c8fd8c83..HEAD -- zaplaud-rs/crates/zaplaud-store/src/cookies.rs zaplaud-rs/crates/zaplaud-store/src/android_cookies.rs zaplaud-rs/crates/zaplaud-core/src/api.rs zaplaud-rs/crates/zaplaud-core/src/error.rs zaplaud-rs/crates/zaplaud-core/tests/transport.rs zaplaud-rs/crates/zaplaud-ui/src/app.rs zaplaud-rs/crates/zaplaud-ui/src/state.rs android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/HabblaudApi.kt android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ZaplaudApp.kt android/shared/src/commonTest/kotlin/br/com/xlinx/habblaud/LogoutErrorTest.kt android/shared/src/commonMain/composeResources/values/strings.xml docs/zaplaud-paridade.md`
> Se algum mudou desde `c8fd8c83`, compare os trechos de "Estado atual" com o código vivo; se não baterem, é PARADA.

## Status

- **Prioridade**: P1 · **Esforço**: M · **Risco**: MED (cookie de sessão; contrato `SessionPersistence` usado pelo
  núcleo e por três implementações)
- **Depende de**: nenhum · **Categoria**: security / bug
- **Planejado em**: commit `c8fd8c83`, 2026-11-26 (auditoria de lançamento comercial)

## Por que importa

No desktop (Linux e macOS), basta **uma** falha momentânea do chaveiro (Secret Service travado, D-Bus reiniciando,
Keychain negando acesso uma vez) para o Zaplaud parar de falar com o chaveiro até fechar o app. Se o usuário então
toca em «Sair», o cookie da sessão continua guardado no chaveiro, o app diz que saiu, e na próxima abertura o servidor
entra sozinho de novo. Em computador compartilhado ou devolvido, isso é uma sessão que o dono acha que encerrou. Depois
deste plano, «Sair» sempre tenta apagar o cookie do chaveiro; se não conseguir, o usuário lê que a sessão guardada
ficou e pode tentar de novo. O cliente Kotlin não tem a trava, mas mostra uma mensagem falsa no mesmo caso («Sessão
local apagada») e é corrigido junto.

## Estado atual

### Rust: a trava `UNAVAILABLE`

`zaplaud-rs/crates/zaplaud-store/src/cookies.rs` guarda os cookies (um JSON `{"v":2,"cookies":{origem: cookie}}`) numa
entrada só do chaveiro (`keyring` 3.6.3, conferido no `Cargo.lock`), com reserva em memória:

```rust
// cookies.rs:11-13
static MEMORY: LazyLock<Mutex<BTreeMap<String, String>>> = LazyLock::new(Default::default);
static KEYRING_LOCK: Mutex<()> = Mutex::new(());
static UNAVAILABLE: AtomicBool = AtomicBool::new(false);
```

- `entry()` (`:97-118`) devolve `None` para sempre quando `UNAVAILABLE` está ligada (`:98`), e a liga se
  `keyring::Entry::new*` falhar (`:113`).
- `read()` (`:119-130`) liga `UNAVAILABLE` em qualquer erro de leitura que não seja `NoEntry` (`:124-126`) e devolve
  `MEMORY`.
- `write()` (`:131-143`) liga `UNAVAILABLE` se gravar/apagar falhar (`:138-140`) e grava `MEMORY`.
- Nada desliga `UNAVAILABLE`. `clear()` (`:156-164`) então só mexe em `MEMORY`:

```rust
// cookies.rs:156-164
    pub fn clear(&self, origin: &str) {
        let _lock = KEYRING_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let Ok(mut cookies) = self.read() else {
            return;
        };
        if cookies.remove(origin).is_some() {
            self.write(cookies);
        }
    }
```

A trava também protege outra coisa, que este plano **não pode perder**: quando a leitura do chaveiro falha, `read()`
devolve só `MEMORY`; sem a trava, o `write()` seguinte gravaria esse subconjunto no chaveiro e apagaria os cookies de
outros servidores. O README (`zaplaud-rs/README.md:32`) promete: "Entradas existentes malformadas ou de versão
desconhecida no chaveiro impedem gravações, sem apagar cookies de outras origens." O teste
`malformed_or_unknown_keyring_entries_refuse_mutation` (`cookies.rs:194-206`) cobre a decodificação.

O servidor só manda `Set-Cookie` no login e no logout (`server/http/remote.ts:649,665`), então `save` e `clear` são
raros: tentar o chaveiro em toda operação não custa nada perceptível.

### Rust: núcleo e interface

- Contrato (`zaplaud-rs/crates/zaplaud-core/src/api.rs:80-84`):

```rust
pub trait SessionPersistence: Send + Sync {
    fn load(&self, origin: &str) -> Option<String>;
    fn save(&self, origin: &str, cookie: &str);
    fn clear(&self, origin: &str);
}
```

  Implementações: `cookies.rs:166-176` (desktop), `zaplaud-store/src/android_cookies.rs:57-67` (sonda Android em
  Rust, arquivo `probe-cookies.json`), `BlockingPersistence` no teste `api.rs:592-614` e `Persistence` em
  `zaplaud-core/tests/transport.rs:446-458`.
- `clear_session()` (`api.rs:187-196`) zera o pote em memória e chama `persist(order, None)`; `persist`
  (`api.rs:197-211`) roda `persistence.clear(&origin)` em `spawn_blocking` e descarta o resultado (`let _ = ...`).
- `logout()` (`api.rs:424-429`):

```rust
    /// Apaga a sessão local mesmo quando o servidor não confirma o logout.
    pub async fn logout(&self) -> Result<(), Error> {
        let result = self.request("/api/remote/logout", Some(&json!({}))).await;
        self.clear_session().await;
        result.map(|_| ())
    }
```

- Na próxima abertura, `with_persistence` (`api.rs:132-149`) chama `persistence.load(&api.origin)` (`:139`) e põe o
  cookie de volta no pote: o servidor "entra sozinho".
- Interface (`zaplaud-rs/crates/zaplaud-ui/src/app.rs:681-706`): `Event::Logout` chama
  `let revoked = api.logout().await.is_ok();` (`:686`) e manda `Event::LogoutFinished { origin, revoked }`; o
  tratador mostra `strings::STORAGE_ERROR` se `remove_logged_out` falhou, senão `strings::LOGOUT_UNCONFIRMED` se
  `!revoked`. A variante está em `zaplaud-ui/src/state.rs:177-180`.
- `zaplaud_core::Error` (`zaplaud-core/src/error.rs`) é um enum `thiserror`; os `match` sobre ele em
  `zaplaud-ui/src/main.rs:66-83` e `app.rs:23-30` têm braço `_`, então uma variante nova compila sem mexer neles.

### Kotlin: sem trava, mas com mensagem falsa

- `SessionCookieStore.clear()` (`android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/SessionCookieStore.kt:105-114`)
  tenta o armazenamento **toda vez**; não existe flag equivalente a `UNAVAILABLE`. As implementações lançam exceção
  quando não conseguem apagar: Android `SessionCookieStore.kt` (androidMain) `:88-91`
  (`check(!file.exists()) { "Could not clear session" }`), iPad (iosMain) `:59-62`
  (`check(status == errSecSuccess || status == errSecItemNotFound)`).
- `HabblaudApi.logout()` (`android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/HabblaudApi.kt:146`):

```kotlin
    suspend fun logout(): Boolean = try { request("/api/remote/logout", buildJsonObject {}); true } catch (_: IOException) { false } finally { cancelCalls(); cookies.clear() }
```

  Se `cookies.clear()` lança no `finally`, a exceção sobe; `ZaplaudApp.kt:167`
  (`val revoked = try { api?.logout() ?: false } catch (_: Exception) { false }`) a transforma em `revoked = false`,
  e `logoutError` (`ZaplaudApp.kt:26-30`) mostra `logout_unconfirmed` = "Sessão local apagada. Não foi possível
  confirmar a revogação no servidor." — **falso**: a sessão local ficou.
- `logoutError` tem teste em `android/shared/src/commonTest/kotlin/br/com/xlinx/habblaud/LogoutErrorTest.kt`.

### Como simular o chaveiro falhando num teste de host

`keyring` 3.6.3 traz `keyring::mock` sem feature extra (`pub mod mock;` incondicional em `lib.rs:190` do crate).
`MockCredential` implementa `Default` e tem `set_error(&self, err: keyring::Error)`: **a próxima** chamada da entrada
falha com esse erro e o erro é limpo em seguida. O mock só guarda o segredo dentro da própria `Entry`, então o teste
cria **uma** entrada e a reaproveita:

```rust
let entry = keyring::Entry::new_with_credential(Box::new(keyring::mock::MockCredential::default()));
let mock: &keyring::mock::MockCredential = entry.get_credential().downcast_ref().unwrap();
mock.set_error(keyring::Error::NoStorageAccess("teste".into()));
```

**Não** use `keyring::set_default_credential_builder`: é global ao processo e afetaria os outros testes paralelos.
Por isso o passo 1 separa a parte que fala com o chaveiro em funções que recebem `&keyring::Entry`.

## Regras do repositório (valem para este plano)

- Textos visíveis do Zaplaud ficam em `android/shared/src/commonMain/composeResources/values/strings.xml`; o Rust gera
  as constantes `strings::NOME_EM_MAIUSCULAS` desse arquivo na compilação (`zaplaud-ui/resource_gen.rs`). Nunca
  escreva texto visível direto no Rust. Textos do Habblaud web passam por `tr('texto em PT')` com traduções em
  `shared/locales/` (`npm run i18n:check -- --strict`); este plano não muda a página.
- Toda mudança visível entra em "Não lançado" no `CHANGELOG.md`.
- Mudança de comportamento num cliente Zaplaud (Kotlin em `android/`, Rust em `zaplaud-rs/`) entra no outro na mesma
  entrega, ou vira pendência em `docs/zaplaud-paridade.md`.
- Verificação só por compilação e testes de host. Emulador, simulador, Xvfb e aparelhos do dono só com autorização
  expressa dele: não use.
- Nunca registre (log, `eprintln!`, mensagem) valor de cookie. O servidor nunca registra conteúdo de conversa.

## Comandos

Rode na worktree (veja "Fluxo git"). `npm ci` uma vez antes: os testes de contrato do `zaplaud-core` sobem o servidor
Node e falham sem as dependências.

| Para quê | Comando (de onde) | Esperado |
|---|---|---|
| Formatação Rust | `cargo fmt --check` (de `zaplaud-rs/`) | saída 0 |
| Clippy | `cargo clippy --locked --workspace --all-targets -- -D warnings` (de `zaplaud-rs/`) | saída 0 |
| Testes Rust sem tela | `ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-core -p zaplaud-store` e `ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-ui --lib --bin zaplaud` (de `zaplaud-rs/`) | todos passam |
| Kotlin | `ANDROID_HOME=/home/anderson/Android/Sdk ./gradlew :shared:testAndroidHostTest :app:testDebugUnitTest :app:lintDebug --max-workers=3` (de `android/`) | BUILD SUCCESSFUL |
| Habblaud | `npm run typecheck`, `npm test`, `npm run i18n:check -- --strict` (da raiz) | saída 0; `npm test` mantém 206 arquivos, 2972 passados, 7 pulados |

Os alvos Rust acima não precisam de tela: os testes de `zaplaud-ui` que usam Slint instalam uma plataforma headless
(`conversation_view.rs:1520-1531`). Não rode `cargo test --workspace` sem `-p`/alvos, nem `xvfb-run`. Use
`CARGO_TARGET_DIR=/tmp/zaplaud-rs-target-167` para não disputar o `target/` do clone.

## Escopo

**Dentro:** `zaplaud-rs/crates/zaplaud-store/src/cookies.rs`, `zaplaud-rs/crates/zaplaud-store/src/android_cookies.rs`,
`zaplaud-rs/crates/zaplaud-core/src/api.rs`, `zaplaud-rs/crates/zaplaud-core/src/error.rs`,
`zaplaud-rs/crates/zaplaud-core/tests/transport.rs`, `zaplaud-rs/crates/zaplaud-ui/src/app.rs`,
`zaplaud-rs/crates/zaplaud-ui/src/state.rs`, `zaplaud-rs/README.md` (só a frase da linha 32),
`android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/HabblaudApi.kt`,
`android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ZaplaudApp.kt`,
`android/shared/src/commonTest/kotlin/br/com/xlinx/habblaud/LogoutErrorTest.kt`,
`android/shared/src/commonMain/composeResources/values/strings.xml`, `CHANGELOG.md`, `docs/zaplaud-paridade.md`.

**Fora:**
- `SessionCookieStore.kt` (commonMain, androidMain, iosMain): o Kotlin não tem a trava. (No Android, uma leitura que
  falha devolve `null` e `clear()` apaga o arquivo inteiro: apaga demais, não de menos. Fica como nota.)
- Escolha da coleção do Secret Service (`keyring_target`, `choose_unlocked`): não mude.
- Revogação no servidor (`server/http/remote.ts`): não muda.
- Login, `save` com sucesso e formato do JSON no chaveiro: não mudam.

## Fluxo git

- Do clone de desenvolvimento: `git worktree add /tmp/habblaud-167 -b advisor/167-zaplaud-rs-sair-apaga-o-cookie-do-chaveiro producao`.
  Nunca trabalhe em `~/apps/habblaud` (produção).
- Commits em português no estilo convencional, por exemplo
  `fix(zaplaud): sair apaga o cookie do chaveiro mesmo depois de uma falha`.
- Sem push, sem merge, sem deploy: publicar é tarefa do operador.

## Passos

### Passo 1: `cookies.rs` sem trava, com funções que recebem a entrada (testes primeiro)

Em `zaplaud-rs/crates/zaplaud-store/src/cookies.rs`:

1. Apague `static UNAVAILABLE` e o import `atomic::{AtomicBool, Ordering}`.
2. `entry()` passa a ser só: `None` se `memory_only`; senão a mesma escolha de `new_with_target`/`new` de hoje com
   `.ok()` no fim (sem ligar nada).
3. Troque `read()`/`write()` por três funções livres que recebem a entrada (é o que os testes conseguem exercitar com
   o mock):

```rust
/// Cookies guardados no chaveiro. `Err` quando ele falhou ou guarda um formato desconhecido: nunca regrave nesse caso,
/// ou os cookies das outras origens se perdem.
fn stored(entry: &keyring::Entry) -> Result<BTreeMap<String, String>, ()> {
    match entry.get_password() {
        Ok(value) => decode_cookies(&value),
        Err(keyring::Error::NoEntry) => Ok(BTreeMap::new()),
        Err(_) => Err(()),
    }
}
fn put(entry: &keyring::Entry, cookies: &BTreeMap<String, String>) -> bool {
    let result = if cookies.is_empty() {
        entry.delete_credential()
    } else {
        entry.set_password(&json!({"v":2,"cookies":cookies}).to_string())
    };
    matches!(result, Ok(()) | Err(keyring::Error::NoEntry))
}
/// Tira a origem do chaveiro; `false` quando o cookie pode ter ficado lá.
fn remove_stored(entry: &keyring::Entry, origin: &str) -> bool {
    match stored(entry) {
        Ok(mut cookies) => cookies.remove(origin).is_none() || put(entry, &cookies),
        Err(()) => false,
    }
}
```

4. Os métodos públicos ficam assim (`MEMORY` passa a ser a verdade do processo; o chaveiro é tentado em toda operação):
   - `load`: se `MEMORY` tem a origem, devolve; senão `self.entry()` e `stored(&entry).ok()?.remove(origin)`.
   - `save`: grava em `MEMORY`; depois, se há entrada **e** `stored(&entry)` deu `Ok`, insere e chama `put` (resultado
     ignorado: a sessão segue em memória, como hoje). Se `stored` deu `Err`, não grava no chaveiro.
   - `clear(&self, origin: &str) -> bool`: tira de `MEMORY`; devolve
     `self.entry().map_or(self.memory_only, |entry| remove_stored(&entry, origin))`. Ou seja: só memória → `true`;
     chaveiro inacessível nesta chamada → `false`.
   Todos continuam pegando `KEYRING_LOCK` primeiro.
5. Escreva os testes do "Plano de testes" no `mod tests` do próprio arquivo antes de terminar o passo; rode-os.

O `impl SessionPersistence for SecureSessionStorage` (`:166-176`) ainda não compila até o passo 2; faça os passos 1 e
2 juntos antes de verificar.

**Verificação**: depois do passo 2.

### Passo 2: `SessionPersistence::clear` devolve `bool`, e o logout avisa quando o cookie ficou

1. `zaplaud-core/src/api.rs:80-84`: `fn clear(&self, origin: &str) -> bool;` com a doc
   `/// `false` quando o cookie pode ter ficado guardado (o usuário precisa saber).`
2. Atualize as quatro implementações: `cookies.rs` (repassa o `bool`), `android_cookies.rs` (faça `write` devolver
   `result.is_ok()` mantendo o `eprintln!` atual, e `clear` devolver esse valor; `save` ignora), `BlockingPersistence`
   em `api.rs:607-611` e `Persistence` em `tests/transport.rs:454-456` (ambas devolvem `true`).
3. `persist` (`api.rs:197-211`) devolve `bool`: `true` sem persistência configurada e depois de `save`; o valor de
   `clear` no caso `None`; `false` se a tarefa `spawn_blocking` falhar (`.await.unwrap_or(false)`). Mantenha o
   comentário "O lock acompanha a tarefa mesmo se o chamador cancelar a espera." As duas chamadas em `send`
   (`api.rs` perto das linhas 320-326) continuam ignorando o resultado.
4. `clear_session()` devolve o `bool` de `persist`.
5. `zaplaud-core/src/error.rs`: variante nova no fim do enum:

```rust
    #[error("Sessão guardada não foi apagada")]
    SessionKept,
```

6. `logout()`:

```rust
    /// Apaga a sessão local mesmo quando o servidor não confirma o logout.
    /// `Error::SessionKept` quando o cookie pode ter ficado guardado; tem precedência sobre o erro do servidor.
    pub async fn logout(&self) -> Result<(), Error> {
        let result = self.request("/api/remote/logout", Some(&json!({}))).await;
        if !self.clear_session().await {
            return Err(Error::SessionKept);
        }
        result.map(|_| ())
    }
```

**Verificação**: de `zaplaud-rs/`, `cargo fmt --check`, clippy `-D warnings` e
`ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-core -p zaplaud-store` saem com 0, incluindo os testes novos
dos passos 1 e 2. `grep -n UNAVAILABLE crates/zaplaud-store/src/cookies.rs` não encontra nada.

### Passo 3: interface Rust mostra a mensagem certa

1. `strings.xml` (Kotlin), perto de `logout_unconfirmed` (linha 41):
   `<string name="logout_session_kept">Não foi possível apagar a sessão guardada neste aparelho. Ao abrir o Zaplaud de novo, este servidor pode entrar sozinho. Tente sair outra vez.</string>`
2. `zaplaud-ui/src/state.rs:177-180`: `LogoutFinished { origin: String, revoked: bool, kept: bool }`.
3. `app.rs:686-687`:

```rust
                        let result = api.logout().await;
                        let kept = matches!(result, Err(zaplaud_core::Error::SessionKept));
                        let _ = send.send(Event::LogoutFinished { origin, revoked: result.is_ok(), kept });
```

4. Crie em `app.rs` a função pura que espelha `logoutError` do Kotlin e use-a no tratador `LogoutFinished`
   (`app.rs:691-706`), no lugar do `if !stored ... else if !revoked`:

```rust
/// Mesma precedência de `logoutError` no Kotlin: sessão que ficou guardada é o aviso mais grave.
fn logout_message(stored: bool, revoked: bool, kept: bool) -> Option<&'static str> {
    if kept {
        Some(strings::LOGOUT_SESSION_KEPT)
    } else if !stored {
        Some(strings::STORAGE_ERROR)
    } else if !revoked {
        Some(strings::LOGOUT_UNCONFIRMED)
    } else {
        None
    }
}
```

   O servidor continua saindo da lista (como hoje): o usuário pode entrar e sair de novo para tentar apagar.

**Verificação**: `cargo fmt --check`, clippy e `ZAPLAUD_KEYRING=memory cargo test --locked -p zaplaud-ui --lib --bin zaplaud`
saem com 0; `grep -rn "LogoutFinished {" crates/zaplaud-ui/src` mostra só a definição, o envio e o tratador com `kept`.

### Passo 4: Kotlin diz a verdade quando não apaga a sessão

1. `HabblaudApi.kt:146` vira (padrão de `catch` + `ensureActive()` já usado em `mermaid()`, `HabblaudApi.kt:127-145`):

```kotlin
    /** `true` quando o servidor confirmou. Lança exceção só quando o cookie guardado não pôde ser apagado. */
    suspend fun logout(): Boolean {
        var revoked = false
        try {
            request("/api/remote/logout", buildJsonObject {})
            revoked = true
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
        } finally {
            cancelCalls()
            cookies.clear()
        }
        return revoked
    }
```

   (Hoje só `IOException` é engolida e qualquer outra exceção do servidor sobe; o chamador único, `ZaplaudApp.kt:167`,
   já tratava as duas como `revoked = false`. Confirme com `grep -rn "\.logout()" android/shared/src android/app/src`
   que não há outro chamador.)
2. `ZaplaudApp.kt:26-30`: `internal fun logoutError(cleaned: Boolean, revoked: Boolean, kept: Boolean = false)` com
   `kept -> Res.string.logout_session_kept` como **primeiro** ramo do `when`.
3. `ZaplaudApp.kt:167`: `var kept = false` antes; `catch (_: Exception) { kept = true; false }`; e em `:173`
   `logoutError(cleaned, revoked, kept)`.
4. Estenda `LogoutErrorTest.kt` com `assertEquals(Res.string.logout_session_kept, logoutError(cleaned = true, revoked = true, kept = true))`
   e o mesmo com `cleaned = false, revoked = false`.

**Verificação**: de `android/`, `ANDROID_HOME=/home/anderson/Android/Sdk ./gradlew :shared:testAndroidHostTest :app:testDebugUnitTest :app:lintDebug --max-workers=3`
→ BUILD SUCCESSFUL.

### Passo 5: documentação

- `CHANGELOG.md`, "Não lançado", seção `### Corrigido` (crie-a logo depois de `### Alterado` se não existir dentro de
  "Não lançado"): `- **Zaplaud:** «Sair» apaga o cookie guardado no chaveiro do desktop mesmo depois de uma falha
  momentânea do chaveiro; se não conseguir, os dois clientes avisam que a sessão guardada ficou, em vez de dizer que
  ela foi apagada.`
- `docs/zaplaud-paridade.md`, tabela "Recursos": linha `| Sair avisa quando a sessão guardada não foi apagada | sim | sim | Desktop: o chaveiro é tentado em toda operação, sem trava depois de uma falha. iPad: compartilha o código, não compilado. |`
- `zaplaud-rs/README.md:32`: troque "com fallback em memória quando indisponível" por "com fallback em memória na
  operação em que ele falha (a próxima tenta o chaveiro de novo)"; mantenha a frase sobre entradas malformadas.

**Verificação**: `npm run typecheck`, `npm test` e `npm run i18n:check -- --strict` saem com 0; `git status` só lista
arquivos do escopo.

## Plano de testes

Rust, no `mod tests` de `cookies.rs` (padrão: `malformed_or_unknown_keyring_entries_refuse_mutation` e
`memory_is_shared_and_isolated_by_origin` no mesmo arquivo), cada teste com uma `Entry` mock própria criada como em
"Como simular o chaveiro falhando":

1. `remove_stored_keeps_other_origins`: grave `{"v":2,"cookies":{"a":"1","b":"2"}}` com `set_password`;
   `remove_stored(&entry, "a")` é `true`; `stored(&entry)` tem só `b`.
2. `remove_stored_deletes_the_last_origin`: só `a`; depois de `remove_stored`, `entry.get_password()` dá
   `Err(keyring::Error::NoEntry)`.
3. `failed_read_reports_kept_and_does_not_latch` (a regressão deste plano): grave `a`; `set_error(NoStorageAccess)`;
   `remove_stored(&entry, "a")` é `false` e o valor continua no mock; chame de novo **sem** erro: `true` e `NoEntry`.
4. `failed_read_never_rewrites_other_origins`: grave `a` e `b`; `set_error`; `remove_stored(&entry, "a")` é `false`;
   `stored(&entry)` ainda tem `a` e `b`.
5. `unknown_format_is_kept`: grave `{"v":3}`; `remove_stored` é `false` e o texto gravado não mudou.
6. `put_reports_failure`: `set_error`, `put(&entry, &{"a":"1"})` é `false`; `put` com mapa vazio numa entrada vazia é
   `true` (`NoEntry` conta como apagado).

Rust, `zaplaud-core/tests/transport.rs` (padrão: `persistence_cookie_scope_and_redaction`, `:459-485`):

7. `logout_reports_cookie_kept_in_storage`: persistência de teste cujo `clear` devolve `false`; servidor
   `server(vec![response(200, "", "{}")])`; `api.logout().await` casa `Err(Error::SessionKept)`.

Rust, `zaplaud-ui/src/app.rs` `mod tests`:

8. `logout_message_matches_kotlin_precedence`: os mesmos casos de `LogoutErrorTest.kt` mais `kept`.

Kotlin: os dois `assertEquals` novos em `LogoutErrorTest.kt`.

## Critérios de conclusão

- [ ] `grep -n "UNAVAILABLE" zaplaud-rs/crates/zaplaud-store/src/cookies.rs` não acha nada
- [ ] `grep -n "fn clear(&self, origin: &str) -> bool" zaplaud-rs/crates/zaplaud-core/src/api.rs` acha a linha do trait
- [ ] `grep -n "SessionKept" zaplaud-rs/crates/zaplaud-core/src/error.rs zaplaud-rs/crates/zaplaud-core/src/api.rs zaplaud-rs/crates/zaplaud-ui/src/app.rs` acha as três
- [ ] `grep -n 'name="logout_session_kept"' android/shared/src/commonMain/composeResources/values/strings.xml` acha 1 linha
- [ ] Os 8 testes Rust novos e os 2 `assertEquals` Kotlin existem e passam
- [ ] `cargo fmt --check`, clippy `-D warnings`, os dois `cargo test` sem tela, o Gradle e os três comandos npm saem com 0
- [ ] `CHANGELOG.md` e `docs/zaplaud-paridade.md` com as linhas do passo 5
- [ ] `git status` só com arquivos do escopo

## Condições de PARADA

- `keyring::mock::MockCredential` não existir, não implementar `Default` ou não ter `set_error` na versão do
  `Cargo.lock` (planejado com 3.6.3): pare; não troque a versão do crate nem use o construtor global.
- Algum teste existente de `cookies.rs`, `api.rs` ou `transport.rs` precisar mudar de expectativa (fora trocar `clear`
  para devolver `true`): pare; o comportamento de login e de `save` não deve mudar.
- Clippy ou o compilador exigirem mudança em arquivo fora do escopo (por exemplo, um `match` exaustivo sobre `Error`
  que não existia no planejamento).
- O mock não conseguir fazer a **leitura** falhar sem afetar outro teste paralelo.
- Qualquer caminho novo registrar valor de cookie (procure `eprintln!`/`println!` nos arquivos tocados).

## Notas de manutenção

- **Porte Rust do proxy de cota (omp-tenant 046)**: sem relação; nada a espelhar.
- O que muda de contrato: `SessionPersistence::clear` agora diz se apagou. Implementação nova (por exemplo, um
  armazenamento Windows) precisa devolver `false` quando não tem certeza.
- `MEMORY` virou a verdade do processo: um `save` que falhou no chaveiro continua valendo até fechar o app, como antes;
  a diferença é que a próxima operação tenta o chaveiro de novo.
- Revisor: confira que nenhum caminho com leitura falha grava no chaveiro (testes 4 e 5) e que o `false` sobe até a
  mensagem (testes 7 e 8).
- Fica de fora, para outro plano se o dono quiser: no Android, `SecureSessionStorage.read()` (androidMain
  `SessionCookieStore.kt:33-39`) devolve `null` numa falha passageira e o `clear()` seguinte apaga o arquivo com os
  cookies de **todos** os servidores (o comentário `shortcut:` da linha 37 já admite um caso parecido na gravação).
- Rollout: só o desktop muda de comportamento real; o operador publica o binário e o APK como de costume.
