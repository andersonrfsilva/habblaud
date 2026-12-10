# 178 — Mostrar o projeto vinculado pelo OMP sem mudar a retomada

P1 · M · risco médio · planejado em `4c04aa8d7c7325856ea0e538341022acf11df9c4` · 2026-12-06. Depende do contrato do OMP 011 (`oss/oh-my-pi/plans/011-projeto-de-trabalho-e-mnemopi.md`). Status no índice.

## Verificação antes de começar

- `git rev-parse HEAD` igual ao SHA acima, ou revise as âncoras abaixo. A árvore deve estar limpa.
- No OMP usado nas provas, existir um transcript novo com `projectBinding` no cabeçalho e `getProjectBinding()` (nome final do 011) no session manager. Sem isso, pare: não reimplemente detecção no Habblaud.
- Contrato do 011: ausente = legado; `{state:"pending"}`; `{state:"bound",root}`; `{state:"ambiguous"}`. Só `bound` muda o rótulo de projeto. `root` é absoluto; não é autorização de arquivos.
- OMP detecta sozinho. Não altere `ask`, permissões, launcher, bridge ou UI para confirmar/escolher projeto.

## Problema

A sessão nova do elenco abre em `HABBLAUD_CAST_FOLDER` (`server/cast/launcher.ts:start/startNew`). Em produção é o agregador `~/Desenvolvimento`. O escritório só tenta outra sala quando `roomByProject` está ligado (`server/sources/omp/source.ts:cwdOf`, `parser.ts:projectDir`) e usa caminhos citados por ferramentas. Recentes usa `header.cwd` (`server/sources/omp/history.ts:list`). Kotlin (`SessionRepository.kt:145`) e Rust (`model.rs:803`) ligam o item vivo ao `rooms[roomId]`. Resultado: memória, sala e Recentes podem discordar.

## Mudanças

1. **Contrato.** Em `shared/omp-events.ts`, aceite `projectBinding` opcional e valide estado, caminho absoluto e tamanho como `cwd`. Em `shared/types.ts`, acrescente o mesmo opcional nos tipos de agente/snapshot e em `RecentSession`. Preserve `cwd` e `project` atuais para clientes antigos.
2. **Mod.** Em `mod/habblaud-omp/habblaud.ts`, inclua o estado atual em `location()` para `session_start`, `session_switch` e heartbeat. Teste uma troca de sessão no mesmo processo: o vínculo novo substitui o antigo.
3. **Servidor ao vivo.** Em `server/sources/omp/{parser,source}.ts`, leia cabeçalho e eventos. `bound.root` dá a sala; `pending` e `ambiguous` ficam no cwd, sem `roomByProject`. Só o legado mantém a heurística atual. Um evento obsoleto não restaura vínculo anterior. Preserve conta, sessão, `cwd`, raízes de acesso, aprovações e retomada.
   - `server/index.ts:browseRoots` usa o caminho de todas as salas para `/api/files` e links locais. Separe raízes de acesso do agrupamento de projeto antes de mover a sala; não conceda acesso novo. Confira também `spawnFolders`. Prove a contenção com uma raiz de exibição diferente do cwd.
4. **Recentes.** Em `server/sources/omp/history.ts`, copie o vínculo do cabeçalho para `projectBinding`. Não reescreva `project`: hoje ele é o `cwd` da retomada. Em `client/src/ui/recent-sessions.ts` e telas de histórico, exiba/filtre por `bound.root` quando existir; retome sempre por conta e `sessionId`.
5. **Zaplaud.** Kotlin `SessionRepository.kt` e iOS compartilhado; Rust `zaplaud-core/src/model.rs`. Aceite o campo novo opcional, prefira `bound.root` só para agrupar/rotular, e nunca use sala ou projeto como pasta de retomada. Em `CastActions.kt` e `controller/cast.rs`, mantenha corpos e alvos atuais.
   - Sessões OMP offline podem conservar a linha do snapshot, cujo `project` hoje deriva da sala; web `client/src/ui/favorites.ts` também sintetiza a linha de Recentes a partir da sala. Para retomar, use cwd autoritativo do snapshot ou da entrada histórica exata `(origem, provedor, conta, sessão)`. Sem cwd validado, não lance na pasta de exibição. Preserve os demais provedores e os fluxos legados já verificados.

## Testes e comandos

- Ingestão: `shared/omp-events.test.ts`, `server/test/omp-extension.test.ts`, `server/sources/omp/{parser,source,history}.test.ts`. Cobrir `pending → bound → ambiguous`, legado, estado inválido, heartbeat atrasado, troca de sessão e separação de contas/origens.
- Prova central: cwd A, projeto detectado B → mesma sala em web e Zaplaud; em conflito, volta à sala de A; nenhum pedido de confirmação. Em sessão que encerra vinculada a B, Recentes mostra B e o POST de retomada mantém cwd A e conta/UUID originais. `/api/files` não passa a servir B só por ser a sala.
- Clientes: web `client/src/ui/history.test.ts`; Kotlin `SessionIdentityTest`/`CastActionsTest`; Rust `controller/cast.rs` e `tests/{transport,rules_reducers}.rs`.
- Rode: `npm run typecheck`; `npx vitest run shared/omp-events.test.ts server/test/omp-extension.test.ts server/sources/omp client/src/ui/history.test.ts`; `android/gradlew -p android :shared:testAndroidHostTest :app:testDebugUnitTest :app:lintDebug`; `cd zaplaud-rs && cargo test -p zaplaud-core --locked --test rules_reducers --test transport` → todos exit 0.

## Limites

- Não importar Mnemopi nem abrir SQLite para descobrir projeto. Não varrer o JSONL inteiro em Recentes.
- Não criar segundo detector por caminhos de ferramenta. Ele continua só para sessões legadas e apenas sob `roomByProject`.
- Não reiniciar Habblaud, não instalar no M54/iPad e não fazer deploy. Quando todos os gates passarem, atualize o índice; o dono decide a publicação.
