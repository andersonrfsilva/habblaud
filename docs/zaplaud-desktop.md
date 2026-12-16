# Zaplaud desktop (Linux e macOS)

O cliente atual usa Kotlin Compose. Na pasta `android/`, rode `./gradlew :desktop:run` para iniciar na JVM.
Para gerar o executável nativo com GraalVM 25, veja os [requisitos e comandos para Linux e macOS](zaplaud-paridade.md#desktop-kotlin-em-teste).
No Linux, `desktop/native-linux.sh --pgo=/caminho/perfil.iprof` registra o SHA-256 do perfil em `desktop/build/native-linux/pgo.sha256`.

O [cliente Rust](../zaplaud-rs/README.md) está bloqueado desde 2026-12-16: só o código-fonte fica no repositório, para consulta.
