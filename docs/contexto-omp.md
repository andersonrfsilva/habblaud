# Divisão do contexto do omp (`context.parts`)

Estado em 2026-12-18, omp 19.6.0 do fork xlinx, Habblaud `v2026.12.18.2`.

## O que é medido e o que é estimado

- `context.tokens`: total do omp (`getContextUsage`), o mesmo do rodapé.
- `parts.system`: soma das categorias fora de `messages` do `/context` do omp (`getContextBreakdown`). A extensão
  relê essa soma em segundo plano quando a sessão ou o prompt muda, ou a cada 5 minutos.
- Usuário, resposta, raciocínio e ferramentas: o resto do total, dividido na proporção dos caracteres do ramo do
  modelo (`getModelBranchView`, com o `/shake` aplicado). Não é contagem do provedor. "Ferramentas" inclui também o
  nome e os argumentos das chamadas.
- O resumo da última compactação e o texto dos quadros do snapcompact (`preserveData.snapcompact.totalChars`)
  entram na proporção e são somados a `system`.

## Armadilhas

- A extensão só é carregada quando o processo do omp inicia. Depois de um deploy, a sala aberta continua com a
  versão antiga até reiniciar: encerre o omp e reabra com `omp --resume <id>` no mesmo tmux `hb-<cast>` e com o
  mesmo ambiente (`HABBLAUD_CAST`, `HABBLAUD_PORT`, `PI_CODING_AGENT_DIR`).
- O transcrito (`getBranch`) guarda o original. O `/shake` só muda a visão do modelo, então uma divisão feita
  pelo transcrito ignora o shake.
- O snapcompact empilha: cada um redesenha o texto dos quadros do anterior mais as mensagens novas
  (`archiveSource` em `packages/snapcompact/src/snapcompact.ts`). O número de quadros tem um teto
  (`MAX_FRAMES_DEFAULT`). Na sessão do Bozo (`01a2871f`), foi de 37 para 52 entre dois snapcompacts.
- A compactação só resume o que veio depois da anterior. Na mesma sessão, um `/compact remote` feito logo depois do
  snapcompact respondeu "Nothing to compact (session too small)": o que tinha sobrado cabia em `keepRecentTokens`
  (40000). Com mais conversa depois disso, a compactação pode encontrar o que resumir; não verifiquei o que
  acontece com os quadros nesse caso.
- `/shake images` não mexe nos quadros do snapcompact. Para tirá-los, use `/clear` (mesma sessão, contexto zerado)
  ou `/new`, depois de pedir um resumo ao agente.
