# 184 — Zaplaud nativo no macOS: roteiro de aceite que cobre o uso real

P2 · M · risco baixo · tests · depende de 180–183 · b717c551, 2026-12-15.

## Por quê

A prova do protótipo (`keys/Focused.m`, `typed.py`) injeta uma dylib com `DYLD_INSERT_LIBRARIES`, força
`makeKeyAndOrderFront` e manda `NSEvent` sintéticos direto para a janela. Não exercita ativação pelo Finder,
tela cheia, zoom, redimensionar, colar, acentos por tecla morta nem microfone; por isso a trava de tela cheia passou.

## Passos

1. `android/desktop/macos-smoke/`: dylib de teste (só com `ZAPLAUD_SMOKE=1`) que, com a janela aberta, entra e sai da tela
   cheia, faz zoom, redimensiona, digita no campo, insere texto acentuado por `insertText:` e cola da área de transferência;
   e script que abre o app, coleta `log show` e falha com `Bad JNI lookup`, `Java Exception`, `JNI Lookup Exception` ou app parado.
   **Verificar**: script termina com exit 0 sobre o build do 180–183.
2. Checklist manual para o dono em `docs/zaplaud-paridade.md`: abrir pelo Finder, digitar com teclado real
   (´ ~ ç), ⌘C/⌘V, botão verde, login após reabrir, Live com SoX.

## Parar e relatar

Se a ação de tela cheia não puder ser disparada sem permissão de Acessibilidade.
