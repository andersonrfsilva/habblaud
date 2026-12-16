# 186 — Zaplaud nativo no macOS: matriz de flags gráficas

P1 · S · risco baixo · perf · depende de 185 · 7790ec3f, 2026-12-16. Substitui os passos 1–4 do 185.

## Contexto
Medição (macmira, perfil real, app 2026.12.16.2): 260 MB em 1100×760, 409 MB em tela cheia; 5 IOSurfaces do tamanho
da janela (2 do Skiko com `skiko.buffering=DOUBLE`, o resto da camada Java2D). O JDK 25 cria um `MTLLayer` próprio
na janela sem `maximumDrawableCount` (padrão 3) e com textura intermediária (`MTLLayer.m:98-188`).

## Variantes (só flags, sem recompilar)
- V0: lançador atual (`vsync=false`, `DOUBLE`, cache 48M).
- V1: V0 + `-Dsun.java2d.metal=false -Dsun.java2d.opengl=true`.
- V2: V0 + `-Dskiko.gpu.resourceCacheLimit=24M`.
- V3: V0 + `-Dskiko.renderApi=SOFTWARE_COMPAT`.
- V4: combinação das que ganharem.

## Método
Script `android/desktop/macos-smoke/consumo.sh`: fecha o Zaplaud Nativo, sobe cada variante com o perfil real
via launchd (sessão gráfica, para o Chaveiro), e uma dylib injetada (`Scroll.m`) que rola a lista por 20 s e minimiza.
Por variante: CPU e acordadas/s em repouso (60 s), CPU na rolagem, footprint/IOSurface/IOAccelerator em repouso,
após rolar e minimizado. Reabre o app normal no fim.

## Aceite
Tabela em `docs/zaplaud-paridade.md`; flags vencedoras no lançador de `native-macos.sh`. Rejeitar variante que suba
CPU na rolagem acima de 1,5× V0 ou que quebre menu, popup, redimensionar ou tela cheia (`smoke.sh`).
