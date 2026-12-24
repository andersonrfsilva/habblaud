# 182 — Zaplaud nativo no macOS: abrir sem exceções Java na thread do AppKit

P2 · S (diagnóstico) · risco baixo · bug · depende de 181 · b717c551, 2026-12-15.

## Por quê

Todas as 17 execuções do protótipo entre 14/12 e 15/12 registraram exatamente três `NSException` "Java Exception":
uma num observador do run loop e duas em `-[AWTWindow _deliverMoveResizeEvent]` vindas de
`CPlatformWindow.nativeSetNSWindowBounds`. A macro `CHECK_EXCEPTION` do JDK limpa a exceção Java e lança
`NSException`, que interrompe o `setFrame` do AppKit no meio: posição e tamanho iniciais podem ficar inconsistentes.
A exceção Java em si não aparece no log porque o stderr do app vai para lugar nenhum.

## Passos

1. Depois do 181, abrir o binário no Mac com `JNU_APPKIT_TRACE=1` (o JDK então chama `ExceptionDescribe`) e stderr num arquivo.
2. Se as exceções sumiram com os metadados do 181, registrar e encerrar.
3. Se não, corrigir na causa (metadado faltante ou código do app), sem silenciar `CHECK_EXCEPTION` (`JNU_NO_COCOA_EXCEPTION` proibido).
   **Verificar**: `log show` da abertura sem "Java Exception".

## Parar e relatar

Se a exceção vier de dentro do JDK sem metadado que a explique.
