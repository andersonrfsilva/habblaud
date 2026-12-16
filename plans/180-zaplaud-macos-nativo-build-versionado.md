# 180 — Zaplaud nativo no macOS: build e pacote saem do repositório

P1 · M · risco baixo · dx · sem dependências · b717c551, 2026-12-15.
Antes de executar: `git diff --stat b717c551..HEAD -- android/desktop docs/zaplaud-paridade.md`. Mesmo checkout, commit direto em `main` só das próprias linhas.

## Por quê

O protótipo "Zaplaud Nativo.app" do macmira (`mira@100.94.162.61`, macOS 15.7.9 arm64, 8 GiB) foi montado à mão em
`/tmp/zap-graal.KhIKhA`: `MacMain.java`, `build.sh`, `inputs.py`, metadados de rastreio, lançador e `Info.plist` só existem
lá. O macOS apaga `/private/tmp` no reinício, e nenhuma tag reproduz o binário instalado. O lançador atual também
força `-Dzaplaud.keyring=memory` (perde o login), troca `-Duser.home` (downloads vão para
`~/Library/Application Support/Zaplaud Nativo/Downloads`), não declara `NSMicrophoneUsageDescription` (Live sem
microfone) e o build usa `-Ob` (otimização de depuração), enquanto o Linux usa `-O3` (`android/desktop/native-linux.sh:13`).

## Estado atual

- `android/desktop/native-linux.sh` — único script nativo; modelo de estilo (bash, `set -euo pipefail`, `GRAALVM_HOME`,
  `packageUberJarForCurrentOS`, remoção das assinaturas `META-INF/*.SF|RSA|DSA`).
- `MacMain.java` do protótipo: carrega `sun.lwawt.macosx.LWCToolkit`, roda `MainKt.main()` numa thread e deixa a
  principal em `doAWTRunLoop`, que dispara `+[NSApplicationAWT runAWTLoopWithApp:]` → `[NSApplication run]`.
  Contorno de oracle/graal#13994 (o Native Image não estaciona a thread principal no AppKit como o `libjli`).
- Build do protótipo: `native-image --no-fallback -Ob -H:+UnlockExperimentalVMOptions
  --add-opens=java.desktop/sun.lwawt.macosx=ALL-UNNAMED -H:ConfigurationFileDirectories=trace
  -Djava.awt.headless=false '-H:IncludeResources=(composeResources/.*|.*skiko.*dylib.*|META-INF/services/.*|.*/native/darwin-aarch64/.*)'
  -cp classes:app.jar MacMain bin/zaptest`, com GraalVM CE 25.7.0-dev+2.1 em `/tmp/zap-graal.KhIKhA/graal`.
- `runtime/` instalado: binário, `lib*.dylib` gerados pelo build e `lib/{libjawt.dylib,fontconfig.bfc,fontconfig.properties.src,psfontj2d.properties}`.
- `android/desktop/build.gradle.kts:38-40` põe `NSMicrophoneUsageDescription` só no `.dmg` JVM.
- `SessionCookieStore.jvm.kt:16` honra `zaplaud.keyring=memory`; `DesktopDirs.kt:9-12` honra `zaplaud.dataDir`;
  `FileDownloads.jvm.kt:21-30` usa `user.home/Downloads`.

## Passos

1. `android/desktop/src/main/kotlin/br/com/xlinx/habblaud/desktop/MacMain.kt`: `object MacMain { @JvmStatic fun main(args) }`
   com o mesmo laço do protótipo (thread de plataforma comum, sem `Thread.ofPlatform`, pois o Gradle do Mac usa JDK 17).
   **Verificar**: `./gradlew :desktop:compileKotlin` → BUILD SUCCESSFUL.
2. `android/desktop/native-macos.sh`, irmão do Linux: exige `GRAALVM_HOME`, `JAVA_HOME` e `ZAPLAUD_VERSION`; gera o uberjar,
   compila com `-O3` (sobrescrevível por argumento), classe principal `br.com.xlinx.habblaud.desktop.MacMain`,
   `-H:ConfigurationFileDirectories=desktop/native-macos` (plano 181) e monta `desktop/build/native-macos/Zaplaud Nativo.app`:
   lançador sem `keyring=memory` e sem `user.home`, com `zaplaud.dataDir` e `zaplaud.prefsNode` próprios; `Info.plist`
   com `CFBundleVersion`, `NSMicrophoneUsageDescription`, `NSHighResolutionCapable`; ícone `.icns` gerado de
   `icons/zaplaud.png` com `sips` + `iconutil`; assinatura ad hoc.
   **Verificar** (no Mac, sobre `git archive` do commit): script termina com exit 0; `plutil -lint` ok;
   `codesign --verify --deep` ok; `grep -c keyring=memory` no lançador → 0.
3. `docs/zaplaud-paridade.md`: parágrafo do executável macOS ao lado do Linux.

## Fora de escopo

`native-linux.sh`, `build.gradle.kts` (dmg JVM), `zaplaud-rs/`, o `Zaplaud.app` JVM instalado no macmira.

## Parar e relatar

Se o Gradle no Mac não gerar `Zaplaud-macos-*.jar`, se o `native-image` faltar memória com `-O3` (8 GiB; usar `-O2` e
registrar) ou se o bundle não abrir.
