# 188 — Imagens e Mermaid do chat no tamanho exibido

P2 · M · risco médio · perf · 7790ec3f, 2026-12-16.

## Por quê
`decodeChatImage` (`commonMain/.../MarkdownImages.kt:63-71`) decodifica no tamanho original até 4096² (64 MiB de
RGBA por imagem), e o bitmap vai para a GPU. `renderTextSvg` (`jvmMain/.../MermaidPainter.jvm.kt:30-43`) rasteriza
SVG com texto até 3072 px (36 MiB). O cache de Mermaid guarda 32 SVGs de até 2 MiB sem orçamento total
(`MermaidCodeFence.kt:51`).

## Mudança
- Raster: decodificar com lado maior limitado (2048 px físicos na conversa); o zoom/visualização ampliada decodifica
  o original sob demanda e solta ao fechar. GIF animado mantém o caminho atual.
- Mermaid com texto: teto de 2048 px; cache de SVG com orçamento total de 16 MiB (LRU por bytes, como o de imagens).

## Aceite
Testes JVM do módulo `shared` cobrindo o teto de decodificação e o orçamento do cache; Android compila.
