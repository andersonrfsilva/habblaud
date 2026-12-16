# 187 — Zaplaud no macOS: fechar a janela sem encerrar o app

P1 · M · risco médio · perf · 7790ec3f, 2026-12-16.

## Por quê
A janela guarda 180–230 MB de superfícies e memória de GPU enquanto existe, mesmo atrás de outras janelas.
Hoje fechar encerra o app (`desktop/.../Main.kt:104`, `onCloseRequest = ::quit`). No Mac o padrão é ⌘W/botão
vermelho fecharem a janela e o app seguir no Dock; com a janela fora da composição, o Skiko solta camada e contexto.

## Mudança
- macOS: fechar a janela retira o `Window` da composição (`if (windowOpen) Window(...)`), o app continua vivo.
  Reabrir: clique no Dock (`java.awt.Desktop.addAppEventListener(AppReopenedListener)`), item "Abrir" da bandeja,
  e clique em notificação. ⌘Q e "Sair" da bandeja encerram. Linux e Windows: comportamento atual (fechar sai).
- `DesktopAlerts` sobe para o escopo da aplicação (fora do `Window`); `focused()` é falso com a janela fechada;
  `bringToFront` reabre a janela. Alertas continuam chegando com a janela fechada.
- Ao reabrir, `ZaplaudApp` reinicia a partir do `LocalStateStore` (sessão no Chaveiro; sem novo login).
- Metadados do Native Image: incluir o que o `AppReopenedListener` exigir (`com.apple.eawt._AppEventHandler`).

## Aceite
`./gradlew :desktop:compileKotlin` e testes do desktop verdes; no Mac (build nativo): fechar e reabrir 3×, footprint
com janela fechada < 90 MB, notificação chega com a janela fechada, ⌘Q encerra.
