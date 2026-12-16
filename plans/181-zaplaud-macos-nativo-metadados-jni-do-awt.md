# 181 — Zaplaud nativo no macOS: tela cheia e demais callbacks do AppKit não lançam exceção

P1 · S/M · risco médio · bug · depende de 180 · b717c551, 2026-12-15.

## Por quê

Maximizar (botão verde = tela cheia) trava o app. Log do macmira, execução de 15/12 23:43 (pid 61243):
`Bad JNI lookup com/apple/eawt/FullScreenHandler` em `-[AWTWindow _notifyFullScreenOp:withEnv:]`, seguido de
`NSException` "JNI Lookup Exception" dentro de `-[_NSEnterFullScreenTransitionController start]`; 28 s depois
`AppleEvent activation suspension timed out` e o processo sai. No JDK 25 (`AWTWindow.m:924-931`),
`_notifyFullScreenOp` faz `FindClass("com/apple/eawt/FullScreenHandler")`, `GetStaticMethodID(handleFullScreenEventFromNative)`
e `GetFieldID(CPlatformWindow, "target")`; o Native Image só responde a buscas JNI registradas.

Os metadados do protótipo vieram do agente de rastreio num roteiro de login e digitação. Das 75 classes Java que
`libawt_lwawt`, `libosxapp`, `libosxui` e `libosx` citam, 50 não estão liberadas para JNI: `GestureHandler` (gestos do
trackpad), `CClipboard`/`DataTransferer` (copiar e colar), `CDropTargetContextPeer` (arrastar arquivo), `CFileDialog`
(anexos), `CAccessibility`/`CAccessible`/`CAccessibleText` (VoiceOver e serviços de texto do sistema), entre outras.
Cada uma falha do mesmo jeito quando o AppKit chama de volta.

## Passos

1. Trazer `current.7cg4Bx/trace/reachability-metadata.json` do macmira para `android/desktop/native-macos/reachability-metadata.json`
   (usado só por `native-macos.sh`; o Linux não lê esse diretório).
2. Para cada classe citada pelas dylibs do AWT do macOS (`strings` filtrado por `^(sun|java|javax|com/apple|jdk)/`),
   garantir uma entrada com `"jniAccessible": true` e `allDeclaredConstructors/Methods/Fields`, fundindo com a entrada
   existente. Incluir explicitamente `com.apple.eawt.FullScreenHandler`, `com.apple.eawt.event.GestureHandler` e o campo
   `target` de `sun.lwawt.macosx.CPlatformWindow`.
   **Verificar**: `python3 -m json.tool` ok; as três entradas presentes.
3. Recompilar pelo 180 e repetir a tela cheia (botão verde) por ação programática no Mac.
   **Verificar**: `log show --predicate 'process == "zaplaud"'` sem `Bad JNI lookup` nem `JNI Lookup Exception`;
   janela entra e sai da tela cheia e o app continua respondendo.

## Parar e relatar

Se o `native-image` recusar o arquivo ou se uma classe da lista não existir no JDK do GraalVM (remover só essa e registrar).
