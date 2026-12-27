# Plano 231: O Zaplaud Android se atualiza sozinho pelo Updater

> **Executor:** siga passo a passo, rode cada verificação e confirme o resultado antes de avançar. Se ocorrer algo de
> "PARADA", pare e relate; não improvise. Quem despachou mantém `plans/README.md`: não o altere.
> **Desvio (rode primeiro):** comandos de "Estado auditado". Hash diferente: compare os trechos citados com o código;
> se não baterem, PARADA.

## Status
- **Prioridade**: P1 · **Esforço**: M · **Risco**: MED · **Depende de**: nenhum · **Categoria**: direction
- **Cobre**: pedido do dono em 2026-12-27; substitui a decisão "sem canal de atualização" do plano 110
- **Planejado em**: `0f8b8124`, 2026-12-27 (só referência)

## Por que importa
Hoje cada APK chega ao M35 por ADB e ao M54 por Taildrop, à mão, e um aparelho fica para trás sem ninguém ver. O app
passa a descobrir a versão nova no Updater da casa (`https://updater.xlinx.com.br`), baixar, conferir e abrir o
instalador do Android. O dono publica com um comando. O Android sempre pede a confirmação do usuário.

## Estado atual
Caminhos relativos a `~/Desenvolvimento/agentes/habblaud`. `K/` = `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/`,
`D/` = `android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/`.

- `android/app/build.gradle.kts`: `applicationId = "br.com.xlinx.habblaud"`, minSdk 26, `versionCode = 48`,
  `versionName = "1.18.28"`. O release assina com quatro propriedades `HABBLAUD_*` (já em `~/.gradle/gradle.properties`;
  nunca leia nem imprima os valores). Debug tem o mesmo `applicationId` e outra chave.
- `android/app/src/main/AndroidManifest.xml`: sem `REQUEST_INSTALL_PACKAGES`; `FileProvider` com autoridade
  `${applicationId}.downloads`; `res/xml/download_paths.xml` só tem `<external-path name="downloads" path="Download/" />`.
  `BootReceiver` já religa os avisos em `MY_PACKAGE_REPLACED`: não mexa.
- `K/SettingsScreen.kt` (~576): `val version = appVersion()` e
  `if (version.isNotEmpty()) Hint(stringResource(Res.string.settings_version, version))`. No Android `appVersion()` dá
  `"1.18.28 (48)"`: **não** serve para comparar nem para enviar.
- `K/ZaplaudApp.kt`: dentro do `MaterialTheme` há `DisposableEffect(Unit) { onDispose { apis.values.forEach { it.close() } } }`.
- `K/data/HabblaudApi.kt`: `internal expect fun httpClient()` (sem cookies, sem redirect, `expectSuccess = false`),
  `parseJsonObject(body)` (corpo inválido vira `IOException`), `apiError(status, retryAfter, body)`,
  `class ApiException(status, retryAfter, …)`. `JsonObject.string(nome)` em `K/data/ApiModels.kt`.
- `K/data/Files.kt`: `streamFileDownload(response, write, progress)` grava em blocos de 64 KB, confere `Content-Length`
  e transforma erro HTTP em `ApiException`; não limita o tamanho.
- `K/FilesSheet.kt`: `LocalArtifactPreview = staticCompositionLocalOf<…?> { null }`, fornecido só pelos hosts que têm a
  função. É o padrão a copiar: iPad e desktop ficam com `null` e não mudam. `fileSize(bytes)` formata tamanho.
- `D/data/LocalStateStore.android.kt`: `storageContext` é o contexto da aplicação, definido em `initializeStorage`.
- `K/LiveControls.kt`: `LiveCall.current` (estado Compose) não é nulo durante uma ligação do Live.
- `MainActivity.kt`: `CompositionLocalProvider(... LocalArtifactPreview provides androidArtifactPreview, ...)` e `onStart()`.

### Contrato do Updater (já em produção; o servidor não muda)
- `GET /api/check?app=zaplaud&versao=<versionName>` → 200 `{app, latest, update_available, url, sha256, size, filename}`;
  404 sem versão publicada; 403 app privado; 429 com `Retry-After`.
- `update_available` é só `versao != latest`, e `latest` é a **última publicada**, não a maior: o cliente compara números.
- `GET /api/download/zaplaud/<versao>` → o arquivo. Limite de 5 por IP a cada 5 min: **sem nova tentativa automática**.
- O token que lê app privado também publica: **nunca** ponha token no app. O app será público no Updater.

## Estado auditado
```bash
sha256sum -c <<'EOF'
6d60d6f842c1170369e9f924041bac638754b3555d99ab0324edc90bde827185  android/app/src/main/AndroidManifest.xml
9f1f896f2aaffd005bc425d9a853fdce319d77d6295c067f776c9a0bf5926d8f  android/app/src/main/res/xml/download_paths.xml
19e0e1999c3cd2ea2d9154e80589840df6d9ddff9502ae9d3951af0fdb765c12  android/app/src/main/java/br/com/xlinx/habblaud/MainActivity.kt
8083d136be42451eb1b6aa2a06a3df101ee537b8827a6c240f4a4edcbb18da24  android/app/build.gradle.kts
0f979c29a4caf45ea59e99666d523613d94edd0c6e19ce6bbed75dade043f011  android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/SettingsScreen.kt
13fdcf15944d3bedc90ec98cc7fb76412286bf20d945c6069d3cdac1b7c35fe8  android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/UiPlatform.kt
f91d9f14043a4ce74776bd06a962320f52e9cfcf6b78a82c483dfa1059fe654e  android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ZaplaudApp.kt
ef963508719d8e11cb38dae5b033aa12a8640dac0d6aecdce20ff702f50730b9  android/shared/src/commonMain/composeResources/values/strings.xml
f70d9708ef1ad2159426b8ce8d01f549b59406cecf07e1cefc0702f6a903a83e  CHANGELOG.md
32c5c4b34777d060c43b7f7505e50c7360d5d767356db9c9f4963edc324f82fd  README.pt-BR.md
cc723f4b335252a51a3c63b0cfa8330f2d92434bd81d3d070c5caf0358aeb783  docs/zaplaud-paridade.md
EOF
for f in android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/AppUpdate.android.kt \
  android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/AppUpdateUi.android.kt \
  android/shared/src/androidHostTest/kotlin/br/com/xlinx/habblaud/AppUpdateTest.kt \
  scripts/publicar-zaplaud.sh; do test ! -e "$f" && echo "absent OK"; done
```

## Escopo
**Dentro:** os onze arquivos e os quatro novos listados acima.
**Fora:** `server/`, `client/`, `zaplaud-rs/`, `ios/`, `android/desktop/`, `clientes/updater`, `BootReceiver`,
`NotificationService`, `DownloadCenter`. Desktop e iPad ficam fora porque: o Linux não tem versão própria e o `launch` do
andersonix não está no repo; o macOS é assinado ad hoc; o iPad depende do SideStore, ainda não provado no aparelho.
**Proibido:** emulador, aparelho, `adb`; `POST` no Updater; criar tag; `git push`; ler ou imprimir credenciais;
dependência nova.

## Git
Um checkout, branch `main`, sem worktree nem stash. Commite só as suas linhas (namespace `commit` do eval, ou `git add`
de caminhos explícitos; nunca `-A`). Mensagens no estilo do repo: `feat(zaplaud): …`, `chore(zaplaud): 1.18.29`.

## Passos

### 1. Lógica (`D/AppUpdate.android.kt`)
```kotlin
internal const val UPDATER_ORIGIN = "https://updater.xlinx.com.br"
internal data class AppRelease(val version: String, val sha256: String, val size: Long)
internal fun isNewerVersion(candidate: String, installed: String): Boolean
internal fun parseAppRelease(body: String, installed: String): AppRelease?
internal suspend fun HttpClient.checkAppRelease(installed: String, origin: String = UPDATER_ORIGIN): AppRelease?
internal suspend fun HttpClient.downloadAppRelease(
    release: AppRelease, directory: File, origin: String = UPDATER_ORIGIN, progress: (Long) -> Unit = {},
): File
```
- Versão: `^\d{1,9}(\.\d{1,9}){1,3}$`; compara parte a parte como número, com parte ausente = 0. Fora do formato, em
  qualquer dos lados, `isNewerVersion` devolve `false`.
- `parseAppRelease`: `null` se `latest` não for mais nova. Se for, exige `sha256` com 64 hexadecimais (guarde em
  minúsculas) e `size` entre 1 e 200 MiB; senão `IOException`. **Ignore `url` e `filename`** da resposta: a URL é
  montada com `origin` + `/api/download/zaplaud/<versão>`; a versão já validada não carrega caminho.
- `checkAppRelease`: 404 → `null`; outro erro → `apiError(...)`; corpo limitado a 64 KiB. Só envia `app` e `versao`.
- `downloadAppRelease`: em `Dispatchers.IO`. Se `directory/zaplaud-<versão>.apk` já existe com tamanho e SHA-256 certos,
  devolve sem rede. Senão apaga o que houver na pasta, grava em `.part` por `streamFileDownload`, calcula o SHA-256 no
  próprio `write`, aborta assim que passar de `size`, confere tamanho e hash e só então renomeia. Qualquer falha ou
  cancelamento apaga o `.part`.
- `internal fun checkAppPackage(context, file, release)`: `getPackageArchiveInfo(path, 0)`; exige mesmo `packageName`,
  `versionName == release.version` e `PackageInfoCompat.getLongVersionCode` maior que o instalado; senão apaga o arquivo
  e lança `IOException`. A assinatura quem garante é o Android, que recusa chave diferente: registre isso em um comentário
  de uma linha.

**Verificação:** passo 5 (os testes são escritos junto).

### 2. Estado e tela (`D/AppUpdateUi.android.kt`, `K/UiPlatform.kt`, `K/SettingsScreen.kt`, `K/ZaplaudApp.kt`, `strings.xml`)
- Em `K/UiPlatform.kt`: `class AppUpdateUi(val settings: @Composable () -> Unit, val prompt: @Composable () -> Unit)` e
  `val LocalAppUpdateUi = staticCompositionLocalOf<AppUpdateUi?> { null }`.
- `SettingsScreen`: logo após a linha da versão, `LocalAppUpdateUi.current?.settings?.invoke()`.
- `ZaplaudApp`: `LocalAppUpdateUi.current?.prompt?.invoke()` logo antes do `DisposableEffect(Unit)` citado, para valer
  também na tela de login e herdar o tema.
- Em `AppUpdateUi.android.kt`, um objeto de processo (`SupervisorJob() + Dispatchers.Main.immediate`, como
  `downloadRegistry` em `K/DownloadCenter.kt`) para o download sobreviver à rotação, com estados: parado, verificando,
  atualizado, disponível, baixando (bytes), pronto, falhou. Um só trabalho por vez.
- `fun checkAppUpdateOnStart()`, pública: no máximo uma consulta a cada 6 h por processo, falha silenciosa e **nada** em
  build debuggable (`ApplicationInfo.FLAG_DEBUGGABLE`), que não aceita o APK release. Uma falha não consome as 6 h.
- `prompt`: `AlertDialog` "Zaplaud X disponível" com tamanho, botões "Atualizar" e "Depois". "Depois" grava a versão em
  `SharedPreferences` próprio, e a verificação automática não insiste nela; a manual mostra de novo. Baixando: barra
  determinada, `fileSize` recebido/total e "Cancelar"; toque fora não fecha. Pronto: abre o instalador uma vez e deixa
  "Instalar" para quem voltar sem concluir. Falha: mensagem e "Tentar de novo".
- `settings`: botão "Procurar atualização" (travado enquanto verifica ou baixa) e o resultado em texto com
  `liveRegion = Polite`: verificando, atualizado, falha.
- Instalar: `checkAppPackage` em `Dispatchers.IO`, depois `ACTION_VIEW` com `FileProvider.getUriForFile`, tipo
  `application/vnd.android.package-archive`, `FLAG_GRANT_READ_URI_PERMISSION` e `FLAG_ACTIVITY_NEW_TASK`. O próprio
  instalador pede "instalar apps desconhecidos". `ActivityNotFoundException`/`SecurityException` viram falha visível.
  Com `LiveCall.current != null`, "Instalar" fica travado com o motivo, e o instalador não abre sozinho.
- Pasta: `File(storageContext.cacheDir, "updates")`; apague-a quando a verificação disser que não há versão nova.
- Erros: 429 → `Res.string.rate_limited`; outro HTTP → `http_error`; arquivo que não confere → texto novo; resto →
  `network_error`. Todo `catch` relança `CancellationException` antes. Textos novos em `strings.xml`, prefixo `update_`.

### 3. Android (`AndroidManifest.xml`, `download_paths.xml`, `MainActivity.kt`)
- Permissão `android.permission.REQUEST_INSTALL_PACKAGES`.
- `<cache-path name="updates" path="updates/" />`, e nada mais amplo.
- `MainActivity`: `LocalAppUpdateUi provides androidAppUpdateUi` e `checkAppUpdateOnStart()` em `onStart`.

### 4. Publicação (`scripts/publicar-zaplaud.sh`, executável)
Uso: `PUBLISH_TOKEN=… scripts/publicar-zaplaud.sh <tag anotada> [--build-only] [notas]`. Modelo:
`~/Desenvolvimento/clientes/cargabalanca/publish.sh`. `UPDATER_BASE` opcional, padrão `https://updater.xlinx.com.br`.
1. `set -euo pipefail`; sem `--build-only`, exige `PUBLISH_TOKEN` **antes** de compilar.
2. Exporta com `../../_geral/release.sh export <repo> <tag>`; `trap` remove a pasta. Copia `android/local.properties`.
3. Destino: `dados/entregas/zaplaud-<versionName>-<tag>.apk`, versões lidas do `build.gradle.kts` **exportado**. Se já
   existe, reaproveita (é o mesmo APK testado no aparelho); senão roda `:app:assembleRelease` no export e copia.
4. Confere o destino com `apksigner` e `aapt2` do build-tools mais novo em `sdk.dir`: pacote `br.com.xlinx.habblaud`,
   `versionName`/`versionCode` iguais aos do export, sem `application-debuggable`, e certificado SHA-256
   `82de0034cceeab999e300600bf4841fdb69e67d8cb4f8aa1f912f375e0e3a7eb` (impressão pública do APK 1.18.26 já distribuído).
5. `--build-only` termina aqui, com o caminho e o SHA-256.
6. `POST $BASE/api/apps/zaplaud/versions` com `version`, `file` e `notes` (notas mais a tag). Token por stdin
   (`-H @-`), nunca em argumento. Compara o `sha256` devolvido com o local.
7. Consulta anônima a `/api/check?app=zaplaud&versao=0`: 403 → avisa que o app nasceu privado e que o admin precisa
   marcá-lo público no painel; 200 → confirma `latest`.

**Verificação:** `shellcheck scripts/publicar-zaplaud.sh` sem avisos; sem token → erro antes de compilar;
`scripts/publicar-zaplaud.sh v2026.12.27.2 --build-only` → APK 1.18.28 conferido. Rode de novo → reaproveita o arquivo.

### 5. Testes (`AppUpdateTest.kt` em `androidHostTest`, modelo `FilesApiTest.kt` com MockWebServer)
Versão: `1.18.29 > 1.18.28`, `1.18.10 > 1.18.9`, igual, menor, `1.19 = 1.19.0`, texto inválido e com `/`.
Consulta: nova; downgrade com `update_available: true` → `null`; 404 → `null`; 403 e 429 (com `retryAfter`) →
`ApiException`; JSON inválido, hash ausente, tamanho 0 → `IOException`; caminho pedido traz `app=zaplaud` e `versao`;
`url` de outro host na resposta é ignorada.
Download: bytes exatos e nome final; hash errado, corpo maior que `size`, corpo menor e cancelamento não deixam arquivo;
segunda chamada não faz requisição; APK de versão antiga é apagado.

```bash
cd android && ./gradlew :shared:testAndroidHostTest --tests '*AppUpdateTest*'   # BUILD SUCCESSFUL
```

### 6. Versão e documentos
- `versionCode = 49`, `versionName = "1.18.29"`, em commit próprio.
- `CHANGELOG.md`, "Não lançado" → "Adicionado", primeiro item: Zaplaud 1.18.29, atualização pelo app no Android.
- `README.pt-BR.md`: corrija a frase "O aplicativo não oferece … atualização automática" (agora: o Android procura, baixa
  e abre o instalador; iPad e desktop não); perto do release, o fluxo `--build-only` → testar no aparelho → publicar →
  tornar público na primeira vez; diga que o Updater registra IP e versão consultada; voltar atrás = publicar o código
  antigo com número **maior**.
- `docs/zaplaud-paridade.md`: linha na tabela de recursos (Android sim; iPad e desktop não, com o motivo) e, em
  "Conferência manual pendente", instalar a 1.18.29 à mão e provar 1.18.29 → próxima no M35.

## Verificação final (depois da última edição)
```bash
cd android && ./gradlew :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest :app:lintDebug :app:assembleRelease :desktop:compileKotlin
```
## Pronto quando
- [ ] Comando acima com `BUILD SUCCESSFUL` e `AppUpdateTest` executado
- [ ] `aapt2 dump permissions` do release mostra `REQUEST_INSTALL_PACKAGES`; `aapt2 dump badging` mostra 1.18.29 (49)
- [ ] As quatro verificações do passo 4 passam
- [ ] `git diff --name-only 0f8b8124 HEAD` só lista o escopo e `plans/`; nenhum token ou segredo no diff

## PARADA
- Trechos do estado atual não batem; uma verificação falha duas vezes após correção razoável.
- Certificado do APK gerado difere do informado: não troque a impressão no script.
- Algo exige arquivo fora do escopo, dependência, aparelho ou publicação real.

## Manutenção
- `versionName` precisa seguir numérico com pontos e sempre subir; versão publicada nunca se repete.
- O SHA-256 vem do mesmo servidor do APK: prova integridade. A origem é provada pela chave de assinatura no Android.
- Desktop: antes, dar versão própria e versionar o `launch`; use outro `app_id`, pois `latest` é um por app.
