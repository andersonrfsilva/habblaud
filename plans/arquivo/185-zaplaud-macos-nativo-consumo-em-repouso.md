# 185 — Zaplaud nativo no macOS: menos memória e menos acordadas em repouso

P1 · M · risco médio · perf · depende de 180 · 127855a4, 2026-12-16.
Objetivo do dono: aposentar o Zaplaud Rust também no Mac. Referência em `docs/zaplaud-paridade.md`: 100 MiB e 300 ms.

## Medição de partida (macmira, 2026-12-16, app 2026.12.16.1, janela 1100×760 Retina, dono usando)

- Footprint 331 MB (pico 413): `IOAccelerator` 124 MB + `IOSurface` 99 MB (GPU), `untagged` 51 MB (heap SVM),
  `MALLOC_*` 31 MB, resto ~26 MB.
- CPU 4,8 s em 60 s; ~200 acordadas/s constantes (`top -stats idlew`).
- `sample`: thread `CVDisplayLink` chamando `-[DisplayLinkThrottler onVSync]` (libskiko) o tempo todo; `Queue Flusher`
  do Java2D acordando por tempo.

## Causas lidas no código (Skiko 0.150.2, o que o Compose 1.12.2 usa; 0.158.0 igual)

- `DisplayLinkThrottler.mm`: o `CVDisplayLink` é criado com a janela e só para no sono do sistema
  (`systemWillSleep`). Fica a 60 Hz com a janela parada, minimizada ou em segundo plano.
- `MetalRedrawer.kt:63`: `skiko.vsync.enabled=false` não cria o `MetalVSyncer` (sem display link) e desliga
  `displaySyncEnabled`. Risco: animação sem limite de quadros.
- `MetalRedrawer.mm:137-138`: `skiko.buffering=DOUBLE` põe `maximumDrawableCount = 2` (padrão do sistema: 3);
  cada drawable da janela Retina 1100×760 ocupa ~13 MB.
- `JvmContextHandler.kt:12-14`: `skiko.gpu.resourceCacheLimit` (ex.: `48M`) limita o cache de texturas do Skia.
- `native-linux.sh:13` compila com `-R:MaxNewSize=16m`; `native-macos.sh` não. No SVM, `-Xmn16m` vale em execução.

## Passos

1. `android/desktop/macos-smoke/consumo.sh "<app>" [flags...]`: abre o binário com perfil temporário e as flags,
   espera 20 s, mede 60 s parado (CPU por `ps -o time`, `idlew` por `top`, `footprint`), minimiza, mede 30 s, fecha.
   Imprime uma linha por cenário. Rodar só com o Mac na tomada e sem uso (pedir ao dono).
2. Matriz, só flags no lançador (sem recompilar): base; `-Xmn16m`; `-Dskiko.gpu.resourceCacheLimit=48M`;
   `-Dskiko.buffering=DOUBLE`; `-Dskiko.vsync.enabled=false`; combinação das que ajudarem. Repetir 3×, mediana.
   Com `vsync.enabled=false`, medir também CPU rolando uma conversa longa e com streaming; rejeitar se passar da base.
3. Comparar com o `Zaplaud.app` JVM (mesmo perfil temporário, `JAVA_TOOL_OPTIONS` com as mesmas `-D`) e com o
   Rust, se ainda instalado.
4. Aplicar as flags vencedoras no lançador de `native-macos.sh` (e `-R:MaxNewSize=16m` no build) e registrar os
   números em `docs/zaplaud-paridade.md`.
5. Se o display link continuar a 60 Hz e `vsync.enabled=false` for rejeitado: spike de parar o `CVDisplayLink`
   quando não há quadro pendente (patch no `DisplayLinkThrottler`: `CVDisplayLinkStart` em `waitVSync`,
   `CVDisplayLinkStop` após N vsyncs sem espera), primeiro como PR no JetBrains/skiko; fork só com decisão do dono.

## Parar e relatar

Se nenhuma combinação baixar o footprint em repouso abaixo de ~200 MB: o piso é GPU e janela, e a meta de 100 MiB
precisa ser revista pelo dono antes de mais esforço.
