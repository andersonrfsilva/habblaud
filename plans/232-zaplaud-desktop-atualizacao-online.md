# Plano 232: O Zaplaud no Linux e no macOS se atualiza pelo Updater

> **Executor:** siga passo a passo e rode cada verificação. Em caso de "PARADA", pare e relate. Quem despachou mantém
> `plans/`: não altere. **Desvio (rode primeiro):** "Estado auditado"; hash diferente exige comparar os trechos citados.

## Status
- **Prioridade**: P1 · **Esforço**: L · **Risco**: HIGH (troca o próprio binário) · **Depende de**: 231 (DONE)
- **Categoria**: direction · **Cobre**: pedido do dono em 2026-12-27, "atualizador online no linux e no macos"
- **Planejado em**: `cb2759f3`, 2026-12-27 (só referência)

## Por que importa
O plano 231 deu ao Android a atualização pelo Updater (`https://updater.xlinx.com.br`). O nativo do Linux (andersonix) e o
`Zaplaud Nativo.app` do Mac ainda dependem de script manual com a máquina ligada na hora. Eles passam a descobrir, baixar,
conferir e trocar a própria versão, com um clique para reiniciar.

## Estado atual
Repo `~/Desenvolvimento/agentes/habblaud`; caminhos relativos a ele. `S/` = `android/shared/src/`.
- `S/androidMain/kotlin/br/com/xlinx/habblaud/AppUpdate.android.kt`: rede e conferência (`isNewerVersion`,
  `parseAppRelease`, `checkAppRelease`, `downloadAppRelease`, app `zaplaud` e extensão `.apk` fixos) e `checkAppPackage`.
- `S/androidMain/…/AppUpdateUi.android.kt`: estado de processo e diálogo; usa `SystemClock`, `SharedPreferences`, `Intent`.
- `S/androidJvmMain/kotlin` é compilado tanto no Android quanto no JVM (`srcDir` em `android/shared/build.gradle.kts`).
- `K/UiPlatform.kt` (`S/commonMain/…`): `AppUpdateUi(settings, prompt)` e `LocalAppUpdateUi`, `null` no desktop.
- `S/jvmMain/…/UiPlatform.jvm.kt`: `appVersion()` devolve `""`. `S/jvmMain/…/data/DesktopDirs.kt`: `dataDir`, `settingsNode`.
- `android/desktop/src/main/kotlin/br/com/xlinx/habblaud/desktop/Main.kt`: trava exclusiva `instance.lock` (a segunda
  instância só mostra "já está aberto"); `DesktopApp` fornece os `Local…` e sai por `exitApplication()`. `MacMain.kt` encerra
  o processo quando `main()` retorna.
- `android/desktop/native-linux.sh` gera em `desktop/build/native-linux/`: `zaplaud`, `*.so`, `lib/libjawt.so`. Abre com
  `LD_LIBRARY_PATH="$PWD" ./zaplaud -Djava.home="$PWD"`.
- `android/desktop/install-andersonix.sh`: gera da tag e copia por SSH para `~/.local/opt/zaplaud-kotlin` (plano, sem
  versões), aberto por um `launch` que **não está no repo**; copia `.so` por cima do app aberto e reabre por `systemd-run --user`.
- `android/desktop/native-macos.sh` (roda no Mac): monta `Zaplaud Nativo.app` com lançador `sh`, assinatura ad hoc,
  `CFBundleShortVersionString` fixo em 1.0.0. Instalado em `~/Applications/Zaplaud Nativo.app`; anterior em `.Zaplaud Nativo.previous.app`.
- `scripts/publicar-zaplaud.sh`: modelo do publicador (token por stdin, reaproveita arquivo, consulta anônima).
- Updater: `latest` é um por app; por isso um `app_id` por plataforma. Resposta sem campo livre para assinatura.
  5 downloads por IP a cada 5 min: sem nova tentativa automática. Nunca ponha token no app.
- Native Image: só entram recursos de `composeResources/`; **não** use arquivo de versão no classpath.

## Estado auditado
```bash
sha256sum -c <<'EOF'
800fedd3ab8362e3735879526af1bd8020695abccee48f84270b18beb25cbbed  android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/AppUpdate.android.kt
8fa3c347f2373f63bfcfe7f76e59db9ef286999f0df58f92c9bd2d91f54c63fe  android/shared/src/androidMain/kotlin/br/com/xlinx/habblaud/AppUpdateUi.android.kt
dc3e67aa9735548bdd4fb9b810f81f5cd0765b2c7596d055bde9e47221fb8ba9  android/shared/src/androidHostTest/kotlin/br/com/xlinx/habblaud/AppUpdateTest.kt
8cd2d1355b7f57808a07dcf24c99ac5212d360f8aacdf6615148083a4c1ded1a  android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/UiPlatform.kt
04976b59c6faca6f1fdbcf41a9bf14d42d9b7b6c4b2bb27f6b22e5a1d881831c  android/shared/src/commonMain/composeResources/values/strings.xml
1631ec3912dc20871506933fde0b0ea0e508e80e8520040a75b97855eda5e25a  android/shared/src/jvmMain/kotlin/br/com/xlinx/habblaud/UiPlatform.jvm.kt
c4bcddecf292d944117d681b1b8802c652f047f3c0efab0c6d755f42cc1111ff  android/shared/src/jvmMain/kotlin/br/com/xlinx/habblaud/data/DesktopDirs.kt
4d4452241d6a6f2f9851867dcf312f02f4f93a118371ad0d6e5cdf9a10690601  android/app/src/main/java/br/com/xlinx/habblaud/MainActivity.kt
b482cc2e61140f4fe5d9f0f8562e42fbc5dedd3eaafc945830d08d967465a654  android/app/build.gradle.kts
3c3220fe7cd81bfa8a8a9d553f75041c1d117393adad797d2283729e5f9ad803  android/desktop/src/main/kotlin/br/com/xlinx/habblaud/desktop/Main.kt
9f6128c5f2b745265a7dd88ad799bb42ddea2ee367575d6f3777078c24bda64f  android/desktop/native-linux.sh
120264fe4c8902714d426276b146815fea24631c6c5859a25e6096b1caf480c9  android/desktop/native-macos.sh
9fbd290d008c5e2724dcaaac35cbef8c74cf06b9a5b044dca6306b77ad77ec76  android/desktop/install-andersonix.sh
116efeca06984e0fbb6a677df40acca37d426f69116ebd88cd1a2ea00beab09a  scripts/publicar-zaplaud.sh
9dc56e4aa599ba7dfe54db2b042685231e26bb2879930418f9a54878dfbe2670  CHANGELOG.md
dcbd16a45e971af62747dfc5a63435d2b4242bfd8532de11eba6977b63203deb  README.pt-BR.md
b2aa9773e4f13010022114b85bd60d8b55ff776c8d661d87c2b09e0975e19b9a  docs/zaplaud-paridade.md
ff29a41dd8a0b533947a5e412d15d354420dd2efe87d2130bdeb954bff984f9a  android/desktop/src/main/resources/META-INF/native-image/br.com.xlinx/zaplaud/reachability-metadata.json
EOF
for f in android/desktop/install-linux.sh scripts/publicar-zaplaud-desktop.sh; do test ! -e "$f" && echo "absent OK"; done
```

## Decisões (não reabrir)
1. **Versão única:** `versionName` de `android/app/build.gradle.kts`. O lançador empacotado passa `-Dzaplaud.version=<v>` e
   `-Dzaplaud.install=<caminho>`. Sem as duas propriedades (`:desktop:run`), `LocalAppUpdateUi` fica `null`.
2. **app_id:** `zaplaud-linux-x64` (arquivo `.tar.gz`) e `zaplaud-macos-arm64` (`.zip` do `ditto`).
3. **Assinatura Ed25519 obrigatória no desktop.** Aqui nenhum sistema recusa um binário de outra origem, e o SHA-256 vem do
   mesmo servidor do arquivo. O arquivo publicado é o pacote seguido de **64 bytes** de assinatura da mensagem UTF-8
   `"<app_id>\n<versão>\n<sha256 hex do pacote sem a assinatura>\n"`. Chave pública no código; privada só no homex, em
   `~/.config/habblaud/zaplaud-desktop.pem` (600), ao lado de `zaplaud-release.jks`.
4. **Reinício só com clique.** O download não fecha o app; "Reiniciar e atualizar" troca a versão e reabre.

## Escopo
**Dentro:** os arquivos do Estado auditado; os dois scripts novos; arquivos novos `AppUpdate*.kt` em `S/androidJvmMain` e
`S/jvmMain`; `DesktopUpdateTest.kt` em `S/jvmTest`; `~/Desenvolvimento/README.md` (só o caminho da chave nova).
**Fora:** `server/`, `client/`, `zaplaud-rs/`, `ios/`, `clientes/updater`, metadados de `native-macos/`.
**Proibido:** SSH, aparelho, emulador, Xvfb, abrir o app; `POST` no Updater; tag; push; imprimir chave ou credencial;
dependência nova. Os roteiros que tocam andersonix ou macmira são escritos, **não executados**.

## Git
`main`, sem worktree nem stash; commite só as suas linhas, nunca `git add -A`. `~/Desenvolvimento` não é repositório.

## Passos

### 1. Compartilhar o que já existe
- Mova rede, versão, download e a tela/estado para `S/androidJvmMain` (`AppUpdate.kt`, `AppUpdateUi.kt`). As funções
  recebem `app` e a extensão. O estado recebe uma `internal interface AppUpdateHost`: app, extensão, pasta, versão
  instalada, versão adiada (ler/gravar), `check(file, release)`, `install(file, release)`, se instala sozinho após
  baixar (Android sim, desktop não) e o texto do botão/estado pronto. Relógio: `System.nanoTime()`.
- `S/androidMain` fica só com o host Android. **O comportamento do Android não muda**; `AppUpdateTest` só ganha o parâmetro.

### 2. Host do desktop (`S/jvmMain/…/AppUpdate.jvm.kt`)
- `appVersion()` devolve a propriedade `zaplaud.version` ou `""`. Pasta de download: `dataDir/updates`. Versão adiada: `settingsNode`.
- `check`: separa os 64 bytes finais, calcula o SHA-256 do resto, verifica a assinatura
  (`Signature.getInstance("Ed25519")`, `X509EncodedKeySpec`), grava o pacote sem a assinatura, extrai e exige que o
  arquivo `VERSION` interno seja igual a `release.version`. Falhou: apaga tudo e lança `AppReleaseMismatch`.
  Verifique a assinatura **antes** de extrair.
- **Linux:** instalação em `<install>/versions/<v>/`, com `<install>/current` como link relativo. Extrai com `tar -xzf` para
  `versions/.novo-<v>`, confere `zaplaud` e `launch` executáveis e renomeia. `install` cria o link novo com nome temporário
  e o move com `ATOMIC_MOVE` sobre `current`. Mantém a versão em uso e a nova; apaga as mais antigas.
- **macOS:** extrai com `/usr/bin/ditto -x -k` para uma pasta oculta ao lado do `.app` (mesma partição), confere com
  `/usr/bin/codesign --verify --deep`. `install`: atual → `.Zaplaud Nativo.previous.app`, novo → lugar do atual; se a segunda
  troca falhar, desfaz a primeira. Pasta sem escrita ou caminho com `AppTranslocation`: erro visível.
- **Reabrir:** um `sh -c` auxiliar, com caminhos como argumentos posicionais (nunca interpolados), espera o PID atual sair
  (até 60 s) e abre. Linux: sob `systemd-run --user --scope --collect --quiet` quando existir, senão `setsid`, porque um app
  aberto por unidade do systemd leva os filhos junto ao sair. Se a versão nova sair com código ≠ 0 em menos de 10 s, o
  auxiliar volta `current` para a anterior e a abre. macOS: `open -n <app>`, sem volta automática. Depois de lançar o
  auxiliar, o host chama o `quit` recebido de `DesktopApp` (`exitApplication`). Se o auxiliar não puder ser lançado, desfaça
  a troca e mostre o erro. Ligação do Live em curso trava o botão, como no Android.
- Verificação automática ao abrir e a cada 6 h enquanto aberto (`LaunchedEffect` no `prompt` do desktop).
- `Main.kt` fornece `LocalAppUpdateUi`. Textos novos em `strings.xml` com prefixo `update_`.
- O código de troca recebe pastas e comandos por parâmetro, para ser testado sem abrir nada.

### 3. Pacotes
- Gere a chave **só se não existir** (`umask 077; openssl genpkey -algorithm ed25519`), sem imprimi-la. Ponha a pública no
  código. Registre o caminho em `~/Desenvolvimento/README.md`, na frase que já cita `habblaud/zaplaud-release.jks`.
- `native-linux.sh`: depois do binário, grava `VERSION` e `launch` (resolve a própria pasta com `readlink -f`; passa
  `LD_LIBRARY_PATH`, `java.home` e as duas propriedades; repassa argumentos) e gera `zaplaud-linux-x64.tar.gz` só com o
  necessário (sem `app.jar` nem `pgo.sha256`). `launch` fica com `exec`.
- `android/desktop/install-linux.sh <tar.gz> [destino]`: instala na estrutura do passo 2, troca `current` e grava
  `<destino>/launch`, que só faz `exec` de `current/launch`; um `launch` antigo e diferente vai para `launch.anterior`.
  Não fecha nem abre app. Serve a primeira instalação de qualquer Linux.
- `install-andersonix.sh`: mantém trava, tag e build; envia o tar.gz e o `install-linux.sh`, para o app aberto (formato antigo
  **e** novo do caminho do processo), instala e reabre. Nada mais de copiar `.so` por cima.
- `native-macos.sh`: `CFBundleShortVersionString` = `versionName`; `VERSION` em `Contents/Resources`; o lançador passa as duas
  propriedades (`zaplaud.install` = caminho do `.app`); no fim gera o `.zip` com `ditto -c -k --keepParent`, **depois** do `codesign`.

### 4. Publicação (`scripts/publicar-zaplaud-desktop.sh <tag> linux|macos [--build-only] [--arquivo <pacote>] [notas]`)
Segue `publicar-zaplaud.sh`. Linux: compila do export da tag, com `-O3`. macOS: exige `--arquivo` com o `.zip` gerado no Mac
pela mesma tag (documente os comandos em `docs/zaplaud-paridade.md`); este script não faz SSH. Confere que o `VERSION`
interno é o da tag, assina, grava em `dados/entregas/zaplaud-<v>-<tag>-<plataforma>.<ext>` só depois de reconferir a
assinatura com a chave pública, e publica no `app_id` da plataforma. A chave privada nunca sai em argumento com conteúdo nem em log.

### 5. Testes (`DesktopUpdateTest.kt`, chave gerada no teste; o código aceita a chave pública por parâmetro)
Assinatura certa; byte alterado; assinatura de outra chave, de outro `app_id` e de outra versão; arquivo menor que 64 bytes;
`VERSION` divergente; troca do `current` com a anterior preservada; falha na troca volta ao estado inicial; limpeza das antigas;
auxiliar Linux com scripts falsos: espera o PID sair, abre a nova, e volta à anterior quando a nova sai com erro. Troca do
`.app` com pastas falsas e comandos injetados. Além disso, num temporário e com `HOME` falso: `install-linux.sh` duas vezes seguidas
e por cima de uma instalação plana antiga.

**Prova de Native Image:** programa mínimo descartável em `/tmp`, compilado com o GraalVM de
`bash android/desktop/graalvm.sh`, que verifica uma assinatura Ed25519 pela mesma função. Se precisar de metadado, ponha-o
no `reachability-metadata.json` do Linux e relate o que o macOS precisaria.

### 6. Versão e documentos
- 1.18.30 (50), commit próprio `chore(zaplaud): 1.18.30`.
- `CHANGELOG.md`, `README.pt-BR.md` (seção Atualização e publicação do desktop) e `docs/zaplaud-paridade.md` (tabela, seção do
  desktop). Em "Conferência manual pendente", registre também: 2026-12-27, APK 1.18.29 (`v2026.12.27.3`) instalado no M35 por
  ADB sobre a 1.18.28, SHA-256 conferido, não conferido na tela. Diga que perder a chave exige reinstalar o desktop à mão, que
  ela precisa de backup, e que a assinatura ad hoc pode fazer o macOS pedir o microfone de novo.

## Verificação final (depois da última edição)
```bash
(cd android && ./gradlew :shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest :app:lintDebug :app:assembleRelease :desktop:compileKotlin)
shellcheck android/desktop/*.sh scripts/publicar-zaplaud*.sh
(cd android && ZAPLAUD_RAPIDO=1 bash desktop/native-linux.sh)
```
## Pronto quando
- [ ] Os três comandos passam (aviso antigo do shellcheck: relate, não corrija) e `DesktopUpdateTest` roda
- [ ] O tar.gz real passa por `install-linux.sh` num `HOME` temporário, com `current/VERSION` = 1.18.30
- [ ] O pacote real assinado passa pela função de conferência do app; com um byte trocado, falha
- [ ] Prova de Native Image do Ed25519 passou
- [ ] Diff só no escopo; `git grep -n 'PRIVATE KEY'` sem ocorrência nova

## PARADA
- Verificação falha duas vezes após correção razoável; algo exige sair do escopo ou executar o que é proibido.
- Já existe uma `zaplaud-desktop.pem`: não sobrescreva; relate.

## Manutenção
- Trocar a chave: publique uma versão assinada com a antiga que já traga a nova pública.
- `versionName` serve às três plataformas; publicar só uma é permitido, porque cada `app_id` tem a sua última versão.
