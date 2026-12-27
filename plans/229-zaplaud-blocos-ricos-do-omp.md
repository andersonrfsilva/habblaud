# Plano 229: Zaplaud desenha os blocos `:::` do omp em vez de mostrar as marcas

> **Executor**: siga passo a passo, rode cada verificação e pare nas condições de PARADA. Mexa só nos arquivos do escopo.
> Um checkout e um branch (`main`), sem worktree, stash, push, tag ou deploy. Não reverta o que não é seu. Commit só das
> suas linhas com o objeto `commit` do eval (`d = await commit.draft("self", repo="agentes/habblaud")`,
> `await d.only(...)`, `await d.commit("...")`), nunca `git add`. Ao terminar, atualize a linha deste plano em
> `plans/README.md`. Todos os comandos partem da raiz `~/Desenvolvimento/agentes/habblaud`, em bash.

## Status
- **Prioridade**: P1 · **Esforço**: M · **Risco**: MED (troca o parser de toda mensagem)
- **Depende de**: nada · **Categoria**: bug
- **Cobre**: marcas `:::` cruas na conversa, no bate-papo paralelo, na prévia de `.md`, na voz (Live), na busca e no resumo sem modelo
- **Planejado em**: `6f6a4122`, 2026-12-27 (referência; o desvio é conferido por hash)

## Por que importa
Desde o omp 19.6.1 (2026-12-14) os agentes escrevem blocos `:::nome Título` … `:::`. O terminal do omp os desenha; o
Zaplaud mostra as marcas como texto. Nos 14 dias até 2026-12-27 houve 41 blocos: 38 `warning`, 2 `note` e 1 `details`,
todos fora de listas, com três `:`; 13 com lista dentro, 1 com tabela, 1 com cerca de código. Depois do plano, avisos
viram caixa com cor e ícone, `details` abre no toque, e as marcas somem também da voz, da busca e do resumo.

## Estado atual
`K` = `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud`.

- `K/ReadingScreen.kt:1019`: `rememberMarkdownState(remember(entry.text) { chatMarkdown(entry.text) }, retainState = true)`, com o GFM padrão da biblioteca. `replyBrief` (l.880) lê `val line = raw.trim()`.
- `K/AsideSheet.kt:199` (bate-papo paralelo) e `K/ArtifactPreviewContent.kt:131` (prévia de `.md`) chamam `Markdown(texto, ...)`.
- `K/ConversationFindContent.kt:117-145`: `conversationMarkdownComponents`, sem `custom`.
- `K/data/ConversationFind.kt:117`: a busca analisa o mesmo texto e identifica cada bloco pelo **deslocamento do nó** (`node.startOffset`). Tela e busca precisam da mesma árvore.
- `K/LiveReply.kt:83`: a voz também percorre a árvore do GFM.
- Bibliotecas: `multiplatform-markdown-renderer` 0.38.0 e `org.jetbrains:markdown` 0.7.3.

## Decisão de desenho
Um *flavour* próprio (`chatFlavour`) acrescenta os blocos à árvore do GFM; o componente `custom` os desenha.

- **Uma árvore só**: o conteúdo mantém os deslocamentos, e busca, seleção, links, tabelas, Mermaid e cópia de código seguem iguais.
- `GFMMarkerProcessor` é `final`: o novo processador estende `CommonMarkMarkerProcessor` e repete dele as tabelas e as caixas de marcar. O teste `markdownSemBlocosTemAMesmaArvoreDoGfm` trava a igualdade.
- Com `custom`, a biblioteca deixa de descer nos filhos de tipos desconhecidos; o `else` de `DirectiveOrChildren` faz isso. Não remova.
- `MarkerBlock.ProcessingResult` tem construtor interno; por isso a linha de fechamento é um nó irmão do bloco, não filho.
- Sem fechamento (resposta ainda sendo escrita), o bloco vai até o fim. Nome desconhecido e níveis além do oitavo ficam como texto.
- `tabs`, `columns` e `cards` viram painéis empilhados; `steps`, `stats` e `tree`, lista com título. Uso medido: zero.
- `details` nasce recolhido; a busca com resultado dentro dele o abre.

Rejeitados: converter para citação `>` (o prefixo entra no conteúdo e muda os deslocamentos); dividir a mensagem em vários
`Markdown` (quebra as chaves da busca e as referências de link).

O patch `plans/229-zaplaud-blocos-ricos-do-omp.patch` contém código e testes. Em cópia em `/tmp`, `:shared:jvmTest`,
`:shared:testAndroidHostTest`, `:app:testDebugUnitTest` e `:shared:compileKotlinIosArm64` passaram, com imagens
conferidas nos temas claro e escuro.

## Estado auditado
```bash
sha256sum -c <<'EOF'
da2de95b6d797c8b590ea52667d698fd5a6f56a6a9c67ddc395288b457fa1639  android/shared/src/commonMain/composeResources/values/strings.xml
5b5ae33d754ccc5a0a338e6d666860b63d4ff6b8cf5c176701a9c43f48fe76ec  android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ArtifactPreviewContent.kt
e48e62d04eacb0c93a51c03cf5f214c3524603c48101b552db624a6dab1826a4  android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/AsideSheet.kt
3d2bcafe9d5c583bab21c25dd58aaaad7c3ee684c40438f58540834060cc9f07  android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ConversationFindContent.kt
97119d06ba2338904083999ab6cfdf1338325c1a06e152312a0b3877475f7040  android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/LiveReply.kt
47b5e81bb7b724c75bd233ecaefc222b43397ba5e7d330045b44561ca66f76fb  android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ReadingScreen.kt
5e56a70e9a886509faac248f853f6f05dd44e4f3152be06950610ae0ad72a87a  android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/ConversationFind.kt
63f5c168b260f611c09986e9784011a98557e1f2734cae364663782f8f0955e9  plans/229-zaplaud-blocos-ricos-do-omp.patch
EOF
T=android/shared/src
for f in $T/commonMain/kotlin/br/com/xlinx/habblaud/{MarkdownDirectiveBlock,data/MarkdownDirectives}.kt \
  $T/commonTest/kotlin/br/com/xlinx/habblaud/MarkdownDirectivesTest.kt \
  $T/jvmTest/kotlin/br/com/xlinx/habblaud/MarkdownDirectiveBlockTest.kt; do test ! -e $f && echo "ausente OK"; done
```
Esperado: todos os hashes conferem e quatro `ausente OK`. Se um hash de fonte diferir, o `git apply --check` do passo 1
decide: passou, siga; falhou, PARADA. Hash do patch diferente ou arquivo já existente: PARADA.

## Escopo
**Dentro**: os arquivos listados acima (o patch só é lido), `CHANGELOG.md`, `docs/zaplaud-paridade.md` e a linha 229 de `plans/README.md`.

**Fora**: `client/`, `server/` e `shared/` da raiz (plano 230); `zaplaud-rs/` (bloqueado pelo dono); versão do app;
`chatMarkdown` e `markdownTableBreaks`; `> [!NOTE]` e `<details>` em HTML (zero usos em 14 dias); `[INFERENCE]` (já legível).

## Passos

### Passo 1: aplicar o patch
```bash
git apply --check plans/229-zaplaud-blocos-ricos-do-omp.patch && git apply plans/229-zaplaud-blocos-ricos-do-omp.patch
```
**Verifique**: `grep -c chatFlavour android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/{ReadingScreen,AsideSheet,ArtifactPreviewContent,LiveReply,data/ConversationFind}.kt` → todos ≥ 1.

### Passo 2: documentar
- `CHANGELOG.md`, em `## [Não lançado]` → `### Adicionado`: «**Zaplaud:** avisos e blocos recolhíveis das respostas do omp aparecem formatados, em vez das marcas `:::`; a leitura em voz alta e a busca também ignoram as marcas.»
- `docs/zaplaud-paridade.md`, abaixo de «Diagrama Mermaid em tela cheia», no formato das linhas vizinhas: «Blocos `:::` do omp», Kotlin sim, Rust não; nota: gramática em `data/MarkdownDirectives.kt`, só fora de listas e citações, abas e colunas empilhadas.

**Verifique**: `grep -c ':::' docs/zaplaud-paridade.md` → ≥ 1.

### Passo 3: testar em cópia temporária
```bash
W=$(mktemp -d /tmp/zap229.XXXX) && rsync -a --exclude build --exclude .gradle android/ "$W/android/" &&
(cd "$W/android" && ZAP_DIRECTIVE_SHOTS=$W/shots ./gradlew --max-workers=2 :shared:jvmTest :shared:testAndroidHostTest :app:testDebugUnitTest :shared:compileKotlinIosArm64); ls "$W/shots"
```
**Verifique**: `BUILD SUCCESSFUL` e `busca.png`, `claro.png`, `escuro.png`. Abra as três: nenhuma mostra `:::`; em
`busca.png` o bloco «Os 91 nomes» está aberto, com «escondido» realçado.

### Passo 4: commit
`feat(zaplaud): blocos ::: do omp desenhados na conversa`, só com os arquivos do escopo.

## Critérios de conclusão
- [ ] Passo 3 com `BUILD SUCCESSFUL`, incluindo `MarkdownDirectivesTest` (5 testes) e `MarkdownDirectiveBlockTest` (2 testes)
- [ ] Voz, busca e resumo: `buscaVozEPreviaNaoTrazemAMarca` passa
- [ ] `git status --short` sem arquivo novo fora do escopo em relação ao início
- [ ] Linha 229 de `plans/README.md` atualizada

## PARADA
- `git apply --check` falha.
- `markdownSemBlocosTemAMesmaArvoreDoGfm` falha: a biblioteca mudou; não ajuste o teste.
- Uma verificação falha duas vezes depois de uma correção razoável.
- Emulador, aparelho, simulador ou instalação: só com autorização expressa do dono.

## Manutenção
- Ao atualizar o renderizador (0.38) ou o parser (0.7.3), compare `DirectiveMarkerProcessor` com `GFMMarkerProcessor`, de que ele repete código.
- Bloco novo no omp: acrescente o nome em `kinds` aqui e em `shared/directives.ts` (plano 230).
- Falta ver em aparelho: abrir e fechar `details` no meio de uma conversa longa sem a lista pular (`LocalKeepPlace`), e o TalkBack lendo o tipo do aviso.
