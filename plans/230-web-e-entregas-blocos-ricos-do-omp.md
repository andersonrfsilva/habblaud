# Plano 230: Página web e Entregas sem as marcas `:::` do omp

> **Executor**: siga passo a passo, rode cada verificação e pare nas condições de PARADA. Mexa só nos arquivos do escopo.
> Um checkout e um branch (`main`), sem worktree, stash, push, tag ou deploy. Não reverta o que não é seu. Commit só das
> suas linhas com o objeto `commit` do eval (`d = await commit.draft("self", repo="agentes/habblaud")`,
> `await d.only(...)`, `await d.commit("...")`), nunca `git add`. Ao terminar, atualize a linha deste plano em
> `plans/README.md`. Todos os comandos partem da raiz `~/Desenvolvimento/agentes/habblaud`, em bash.

## Status
- **Prioridade**: P2 · **Esforço**: S · **Risco**: LOW
- **Depende de**: nada (independente do 229) · **Categoria**: bug
- **Cobre**: marcas cruas no terminal, no bate-papo paralelo e nas Entregas da web; marcas na manchete, no resumo e no trecho dos avisos, que o servidor gera
- **Planejado em**: `6f6a4122`, 2026-12-27 (referência; o desvio é conferido por hash)

## Por que importa
Desde o omp 19.6.1 (2026-12-14) as respostas trazem blocos `:::warning Título` … `:::`. A página web mostra as marcas como
texto. O servidor também as deixa na manchete das Entregas e no trecho dos avisos, e o plano 229 não alcança isso.

## Estado atual
- `client/src/ui/markdown.ts`: `tokenizeBlocks` (puro) e `renderMarkdown` (DOM só com `createElement`/`textContent`). Usado por `terminal.ts:562`, `aside.ts:360` e `deliveries.ts:349`. Não conhece `:::`.
- `server/deliveries/deliveries.ts`: `paragraphs()` alimenta `headlineOf`, `excerptOf` (usado em `server/model/office.ts:543`) e `summaryOf`; só remove cercas de código.
- Todo texto visível passa por `tr('texto em PT')`, com traduções em `shared/locales/{en,es,fr}.ts`.

## Decisão de desenho
- `shared/directives.ts` guarda nomes, abertura e fechamento; cliente e servidor usam o mesmo arquivo.
- Aviso vira caixa colorida; `details` vira `<details>` nativo; abas e colunas ficam empilhadas; `steps`, `stats` e `tree` viram lista com título.
- Nada passa por `innerHTML`. Níveis além do oitavo ficam como texto. Sem fechamento, o bloco vai até o fim.
- Na prévia, o título do bloco vira um parágrafo próprio e pode ser a manchete.

O patch `plans/230-web-e-entregas-blocos-ricos-do-omp.patch` contém código, traduções e testes. Em cópia em `/tmp`, tipos,
traduções e a suíte Node inteira passaram, e o resultado foi visto numa página isolada, não na página real.

## Estado auditado
```bash
sha256sum -c <<'EOF'
74043c71754c9bc5cd511dd2567024fafe31135525f31f89256be008fa449ba7  client/src/ui/markdown.test.ts
5adaee7e3eeddf67f6584984ef7c7b86a9f04b8e03ecd1e22b591395e52b2423  client/src/ui/markdown.ts
f8b53795d976622e61b70e0b7789541157a06ca54993d006a5d6017a67c1e0a0  client/src/ui/styles.css
962e3dffef1c83af2c368a1a031a0f0f09844f75b06a095d85739b122b4b2ffd  server/deliveries/deliveries.test.ts
b55ea020f061ba8d4d657c30ac3878c355c324ecaa82f08c163394878aca89c4  server/deliveries/deliveries.ts
8e617b92638eda01ea163659d20fc84c6a5b41fbb0ff47541a915bd1509379db  shared/locales/en.ts
1d8ed5f4b537fe12ab5180a8db6511fe8160284216771ecf4b23d3eee27c7d57  shared/locales/es.ts
1ba24afb367e7ae3caf9c49f47dfb6c930fe63db5a0842bc1fdc731ff2c77b74  shared/locales/fr.ts
905f36849bafdc560f51957f27572deaa75deda367c3a6c8b2a620bb8ee5809a  plans/230-web-e-entregas-blocos-ricos-do-omp.patch
EOF
test ! -e shared/directives.ts && echo "ausente OK"
```
Esperado: todos os hashes conferem e `ausente OK`. Se um hash de fonte diferir, o `git apply --check` do passo 1 decide:
passou, siga; falhou, PARADA. Hash do patch diferente ou arquivo já existente: PARADA.

## Escopo
**Dentro**: os arquivos listados acima (o patch só é lido), `shared/directives.ts` (criar), `CHANGELOG.md` e a linha 230 de `plans/README.md`.

**Fora**: `android/` (plano 229); `shared/world/` e `server/world/`; `server/summaries/` (o modelo recebe o texto original); Mermaid e SVG na web.

## Passos

### Passo 1: aplicar o patch
```bash
git apply --check plans/230-web-e-entregas-blocos-ricos-do-omp.patch && git apply plans/230-web-e-entregas-blocos-ricos-do-omp.patch
```
**Verifique**: `grep -c stripDirectives server/deliveries/deliveries.ts` → `2`.

### Passo 2: registrar em `CHANGELOG.md`
Em `## [Não lançado]` → `### Adicionado`: «**Página web e Entregas:** avisos e blocos recolhíveis das respostas do omp aparecem formatados; manchetes e avisos não trazem mais as marcas `:::`.»

**Verifique**: `grep -c 'Página web e Entregas:' CHANGELOG.md` → ≥ 1.

### Passo 3: verificar
```bash
npm run typecheck && npx vitest run client/src/ui/markdown.test.ts server/deliveries/deliveries.test.ts && npm run i18n:check
```
**Verifique**: tipos sem erro, 42 testes passando e as três línguas completas.

### Passo 4: suíte inteira
`npm test` → tudo passa. Falha que já existia antes do patch: relate, não conserte.

### Passo 5: commit
`feat(web): blocos ::: do omp na conversa e nas entregas`, só com os arquivos do escopo.

## Critérios de conclusão
- [ ] Passos 3 e 4 passam, incluindo os 3 testes novos (dois em `markdown.test.ts`, um em `deliveries.test.ts`)
- [ ] `grep -n innerHTML client/src/ui/markdown.ts` só mostra o comentário do topo
- [ ] `git status --short` sem arquivo novo fora do escopo em relação ao início
- [ ] Linha 230 de `plans/README.md` atualizada

## PARADA
- `git apply --check` falha.
- Um teste existente de `markdown.test.ts` ou `deliveries.test.ts` precisaria mudar para passar.
- Uma verificação falha duas vezes depois de uma correção razoável.

## Manutenção
- Bloco novo no omp: `KINDS` em `shared/directives.ts` e `kinds` em `MarkdownDirectives.kt`.
- Falta ver na página real: espaçamento das caixas no terminal e nas Entregas.
