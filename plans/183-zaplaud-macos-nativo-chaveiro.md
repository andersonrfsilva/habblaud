# 183 — Zaplaud nativo no macOS: sessão guardada no Chaveiro, sem perder o login ao reabrir

P1 · M · risco médio · bug · sem dependências · b717c551, 2026-12-15.

## Por quê

No Mac, `SecureSessionStorage` usa `java-keyring` (JNA sobre Security.framework), que não funciona no Native Image sem
metadados extensos; por isso o protótipo roda com `-Dzaplaud.keyring=memory`, e `docs/zaplaud-paridade.md:15-16` proíbe
isso fora de testes. No Linux o mesmo problema foi resolvido com `/usr/bin/secret-tool` lendo o segredo por stdin
(`SessionCookieStore.jvm.kt:22-34`).

## Estado atual

`android/shared/src/jvmMain/kotlin/br/com/xlinx/habblaud/data/SessionCookieStore.jvm.kt`: `read/write/clear` escolhem
`memoryOnly`, `linux` (secret-tool) ou `keyring` (java-keyring). SERVICE `br.com.xlinx.zaplaud.kotlin`, ACCOUNT `remote-session`.

## Passos

1. Só no executável nativo do macOS (`os.name` começa com "Mac" e `org.graalvm.nativeimage.imagecode` definido), usar
   `/usr/bin/security -i` com o comando escrito no stdin, nunca no argv: `find-generic-password -w`,
   `add-generic-password -U`, `delete-generic-password`. Gravar o valor em Base64 com prefixo para não depender de
   aspas; na leitura aceitar também o valor cru gravado antes pelo `java-keyring` do app JVM. O `Zaplaud.app` JVM continua
   no `java-keyring`.
2. Testes de host para o formato (codificar, decodificar, valor legado) em `android/shared/src/jvmTest`.
   **Verificar**: `./gradlew :shared:jvmTest --tests '*SessionCookie*'` verde.
3. No Mac, com serviço de teste, gravar, ler, sobrescrever e apagar um valor com `;`, `=`, espaço e aspas, e conferir
   que o valor não aparece em `ps`.

## Parar e relatar

Se `security -i` exigir TTY ou mostrar diálogo de permissão a cada leitura.
