# Implementation Plans

## Regras para o executor

- Ler o plano inteiro, respeitar as STOP conditions e atualizar a própria linha ao terminar.
- Um checkout e um branch (`main`) em `~/Desenvolvimento/agentes/habblaud`, sem worktree nem stash; commit só das próprias linhas (namespace `commit`); mudanças não commitadas de outro agente não se tocam. Caminhos antigos (`~/Desenvolvimento/habblaud`) valem com `agentes/` no meio.
- Publicar só por tag anotada (`_geral/release.sh tag`) e `deploy/podman/deploy.sh`; tenants (`omp-tenant release` + `sync`) são do operador.
- Emulador, simulador, Xvfb, aparelho, máquina do dono e produção: parar e pedir autorização.
- CI do GitHub desativado por decisão do dono (2026-11-20): fechar com verificação local. Religar: `gh workflow enable <nome> --repo andersonrfsilva/habblaud`.
- Rust (`zaplaud-rs`) bloqueado pelo dono em 2026-12-16 (`8e5f1775`, `AGENTS.md`).
- **Antigravity removido (2026-11-15, ordem do dono):** não executar, reintroduzir, propor nem testar `agy`, o OAuth do Antigravity ou modelos `google-antigravity/*`.

Narrativa de execução, medições, auditorias e achados rejeitados retirados deste índice: [arquivo/2026-12-23-notas-do-indice.md](arquivo/2026-12-23-notas-do-indice.md) (ler antes de reauditar).

## Execution order & status

| Plan | Title | Priority | Effort | Depends on | Status |
|------|-------|----------|--------|------------|--------|
| 001 | Trocar modelo e reasoning de um agente omp pela gaveta | P2 | M | — | DONE (commit a2d25fd) |
| 002 | Guard de borda só aceita Origin da mesma origem | P1 | S | — | DONE (merge 1cc3e74) |
| 003 | Extensão do omp não entrega na sessão nova o que buscou para a anterior | P1 | S | — | DONE (merge 5f22b5a) |
| 004 | Revogação remota falha fechada; verificador de versão não derruba o servidor | P3 | S | — | DONE (merge fba172b) |
| 005 | Traduções completas e `i18n:check --strict` no CI | P3 | S | — | DONE (merge 69828b3) |
| 006 | [Privacidade: chamadas externas, tokens configurados e fluxo de dados do fork](006-readme-chamadas-externas.md) | P1 | M | — | TODO (reescrito em 2026-11-14, base `8e52027`; a redação de `4931abc` está substituída, não executar) |
| 007 | Escritório parado a 30 qps (15 sem foco); 60 só com câmera em movimento ou entrada | P1 | S | — | DONE (merge f0e2e60) |
| 008 | Opção "Economia de energia": escritório desenhado em 1× (pixelated) | P2 | M | — | DONE (merge 994d2c4) |
| 009 | Telas, janelas e relógios repintados só quando mudam (cache por item) | P3 | M | — | SUPERSEDED por 012 |
| 010 | "Economia de energia" a 10 qps parado (5 sem foco), laço dormindo num timer | P1 | S | — | DONE (merge 9c4d4d0, em produção) |
| 011 | 30 qps só quando algo anda na tela; sem movimento, 10 (5 sem foco) | P1 | M | 010 | DONE (merge 9c4d4d0, em produção) |
| 012 | Telas, janelas e relógios em cache (refeito do 009, medido com GPU) | P2 | M | — | REJECTED (2026-10-25: ganho dentro do ruído) |
| 013 | Spike: móveis e props desenhados em lote (atlas, camadas) | P3 | L | — | DONE (2026-10-25; `013-resultado.md`; virou o 015) |
| 014 | Bate-papo paralelo com um agente do omp numa janela lateral do terminal, com histórico em disco | P2 | L | — | DONE (merge 47aae29) |
| 015 | Móveis do prédio numa camada única e props estáticos em duas camadas (B + C do 013) | P3 | L | 013 | DONE (`fbf77db`) |
| 016 | Pergunta paralela cancelada na fila não roda; confirmação de entrega repetida | P1 | S | — | DONE (`1da57cc`) |
| 017 | Erro ao montar o snapshot não derruba o servidor; desligamento sempre termina | P1 | S | — | DONE (merge 799cefd, em produção e nos usuários) |
| 018 | Teclas do terminal interativo sempre no pty certo ao trocar de agente | P2 | S | — | DONE (merge 015f259); verificação manual com dois agentes não feita |
| 019 | Título da sessão do omp reescrito não duplica o histórico (medido: ≤ 120 ms de releitura) | P3 | M | — | DONE (merge a625399; só a Parte A) |
| 020 | Login remoto: freio por origem (proxy confiável) e cookie `Secure` atrás de HTTPS | P1 | M | — | DONE (merge 799cefd). O pod vê o Traefik como `10.89.0.2` (contêiner `cockpit-traefik`), não o IP do host: o passo 8 do plano, que mede com `curl` do host, dá valor errado |
| 021 | Content-Security-Policy na página | P2 | S | — | DONE (`b580ba9`) |
| 022 | Docs: rotas da API nos READMEs e no `server/README.md`; AGENTS.md cita o omp | P3 | S | — | DONE (merge b0170b2) |
| 023 | Ver e baixar os arquivos da pasta de trabalho pelo botão "Arquivos" da gaveta (salas + `~/projetos`) | P2 | L | — | DONE (merge 5205df7 + 0c72d86; a janela fecha só por X ou Esc) |
| 024 | Estrela para favoritar sessões no Histórico e na gaveta (agente e sala), fixadas no topo do Histórico (só cliente, `localStorage`) | P3 | S | — | DONE (`592f170`) |
| 025 | Olho em pixel art na faixa do terminal liga e desliga o advisor do omp (`/advisor on` / `off`; estado = último comando confirmado, só cliente) | P3 | S | — | DONE (no `main`: `450e635b`, `635705f0`) |
| 026 | Timelapse e janela do Habblaud World baixados só quando abertos (issue upstream #73, seção 4) | P3 | M | — | DONE (merge 7b21203f) |
| 027 | Cache de sprites descarta a quarta parte mais antiga ao encher, em vez de zerar (issue upstream #73, seção 3) | P3 | S | — | DONE (merge 9930ef0f) |
| 028 | Botão no canto inferior direito pausa e retoma as animações do escritório (não salvo; some no timelapse e na cidade) | P3 | S | — | DONE (merge 5613bf2d) |
| 029 | Anexos no prompt: seletor, colar e arrastar, armazenamento centralizado por instalação e mounts isolados por tenant | P2 | L | 030 | DONE (`7e164a5`) |
| 030 | Upload binário por stream para disco, orçamento compartilhado e auxiliar sem base64 | P1 | L | — (base obrigatória: candidata 029 `c19afb0`) | DONE (`0697614`) |
| 031 | Elenco de personagens fixos (principais, advisor, subagentes por tipo) com salas permitidas; ocupado = sorteio; salas só organizam | P2 | L | — | DONE (em `producao` desde 2026-10-31) |
| 032 | Chamar (Continuar/Nova) e dispensar personagens do elenco: omp no host via auxiliar + tmux `hb-<id>`, perfil (modelo, instruções), ociosidade; reserva apagada no lounge | P2 | L | 031 | DONE (em `producao` desde 2026-10-31; `deploy/podman/habblaud-bridge.service` não ativada no aceite) |
| 033 | Modos de envio OMP: Acrescentar agora (padrão), Enfileirar e Mudar direção nas caixas da gaveta e do terminal | P2 | M | — | DONE (2026-12-17, `484ac823`) |
| 034 | Cliente Android nativo produtivo: sessões, conversa, mensagens/anexos, aprovações e interrupção OMP, sem escritório/WebView | P2 | L | Proteção de destinatário no próprio plano; limite do 033 preservado | DONE (`f9a5fad8`; app Android superado pelo Zaplaud) |
| 035 | Investigar gravação tardia do cache após limpeza | P1 | M | — | DONE (`ef13ee5`) |
| 036 | Executar testes instrumentados Android no CI | P1 | M | — | DONE; execução no GitHub Actions adiada |
| 037 | Confirmar login HTTP sem proibir LAN/VPN | P1 | M | — | DONE; falta validar no celular (2 testes falharam em viewport pequeno) |
| 038 | Investigar ordenação da última sessão Android | P2 | M | 035 | DONE (`ef13ee5`) |
| 039 | Ocultar detalhes de notificações na tela bloqueada | P1 | M | — | DONE; falta validação visual no celular |
| 040 | Monitorar dependências Gradle no Dependabot | P2 | S | — | DONE (`4150994`); serviço remoto não validado |
| 041 | [Zaplaud no iPadOS com Kotlin Multiplatform e instalação pelo SideStore](041-zaplaud-ipados-kotlin.md) | P2 | L | Base Android atual; sem dependência de concluir 033 | BLOCKED (`2aa8847`): iPad pareado, aguarda Modo de Desenvolvedor e instalação física; ver [041-resultado.md](041-resultado.md) |
| 042 | [Zaplaud conectado a vários servidores ao mesmo tempo: lista única com filtro, login/saída por servidor, notificações de todos](arquivo/042-zaplaud-multiplos-servidores.md) | P2 | L | — | DONE (`ccf58f7`..`fcd2649`, base do 043 em diante); `ios-smoke` instável já antes do plano |
| 043 | [Zaplaud: impedir crashes de avatares, corrigir URL e retirar cache da thread da interface](043-zaplaud-estabilidade-avatares.md) | P1 | M | Base 041/042 já integrada | BLOCKED (`76b6e584`): faltam testes iOS (Mac offline) |
| 044 | [Zaplaud: indicadores de "trabalhando" sem CPU ociosa nem com tela bloqueada](044-zaplaud-indicadores-sem-consumo-ocioso.md) | P1 | M | Base 043 (`778466839`) | DONE (`3a334a9`, `32eaaa7`; depois `ffed6ac` tirou a animação de "digitando"); iOS pendente |
| 046 | [Zaplaud: release assinado com a chave atual no celular pessoal (R8 opcional)](arquivo/046-zaplaud-release-na-distribuicao-pessoal.md) | P1 | S | — | DONE (`d2c691d`) |
| 047 | [Zaplaud: teste de interrupção espera a operação real (fecha gate da 043)](arquivo/047-zaplaud-teste-interrupcao-sincronizado.md) | P1 | S | Branch 043 | DONE (20/20, `3b62041`) |
| 048 | [Zaplaud: servidor offline não bloqueia ações de outro servidor](arquivo/048-zaplaud-acoes-por-servidor-isoladas.md) | P2 | S | — | DONE (`c7c4148`) |
| 049 | [Zaplaud: falha ao gravar estado local não derruba o app](049-zaplaud-falha-de-gravacao-local-nao-derruba.md) | P2 | S | — | DONE (`a85c7f5`); iOS pendente |
| 053 | [Zaplaud: armazenamento iOS fora da thread da UI](053-zaplaud-ios-armazenamento-fora-da-ui.md) | P2 | M | Mac acessível | DONE (`873e2fc4`); sem medição antes/depois |
| 045 | [Zaplaud: árvore de acessibilidade menor e estável](arquivo/045-zaplaud-semantica-acessibilidade-estavel.md) | P3 | M | 044 | REJECTED (sem ganho medido; TalkBack não validou a mesclagem) |
| 050 | [Zaplaud: medir e, se valer, tirar parse do snapshot da UI](arquivo/050-zaplaud-snapshot-fora-da-thread-da-ui.md) | P3 | S–M | 044 | REJECTED (parse de 0,6 ms, abaixo do limite) |
| 051 | [Zaplaud: remover gate VPN vazio do CI e corrigir README do app](arquivo/051-zaplaud-gate-ci-e-readme-movel.md) | P3 | S | — | DONE (`e40e4c2`) |
| 052 | [Zaplaud: agrupamento linear de pensamentos e ferramentas](arquivo/052-zaplaud-agrupamento-linear.md) | P3 | S | — | DONE (11/11, `0c52efa`) |
| 054 | [Zaplaud: roteiro de capturas confirma login HTTP e usa rótulos atuais](arquivo/054-zaplaud-roteiro-de-capturas-funcionando.md) | P2 | S | — | DONE (2026-11-18) |
| 055 | [Zaplaud: ícones Material no lugar de caracteres de texto](arquivo/055-zaplaud-icones-material.md) | P2 | S | 054 | DONE (2026-11-18) |
| 056 | [Zaplaud: ferramentas e pensamentos em linhas compactas com seta](arquivo/056-zaplaud-ferramentas-e-pensamentos-compactos.md) | P2 | S | 055 | DONE (2026-11-18) |
| 057 | [Zaplaud: "Abertas" e "Recentes" em botão segmentado](arquivo/057-zaplaud-abertas-recentes-segmentado.md) | P3 | S | — | DONE (2026-11-18) |
| 058 | [Zaplaud: cores de conexão, contexto e cota vêm do tema](arquivo/058-zaplaud-cores-de-status-do-tema.md) | P3 | S | — | DONE (`d4ad8cc`) |
| 059 | [Zaplaud: busca oculta, revelada por puxada longa, fixa no topo e com "Limpar busca"](arquivo/059-zaplaud-busca-oculta-e-fixa.md) | P2 | M | 054, 055, 057 | DONE (`00583e7`) |
| 060 | [Zaplaud: título da sessão na lista em até duas linhas](arquivo/060-zaplaud-titulo-da-sessao-em-duas-linhas.md) | P3 | S | — | DONE (`f0222de`) |
| 061 | [Zaplaud: anexo e uso de contexto dentro do campo de mensagem](arquivo/061-zaplaud-campo-de-mensagem-integrado.md) | P3 | S | 055, 058, 059 | DONE (`3e91278`) |
| 062 | [Zaplaud: título grande na lista que encolhe ao rolar (opcional)](arquivo/062-zaplaud-barra-superior-que-encolhe.md) | P3 | M | 059 | REJECTED (revertido a pedido do dono) |
| 063 | [Zaplaud desktop: alvo JVM do Compose, janela no Linux e no macOS com as telas do celular](063-zaplaud-desktop-alvo-jvm.md) | P2 | L | — | DONE (`e214452`); macOS e Secret Service não testados |
| 064 | [Zaplaud: lista e conversa lado a lado em tela larga (desktop, iPad, tablet), estilo Telegram Desktop](064-zaplaud-duas-colunas-em-tela-larga.md) | P2 | M | 063 | DONE (`e214452`); iPad não testado |
| 065 | [Zaplaud desktop: avisos de aprovação, pergunta e fim de turno com a janela em segundo plano (sem bandeja)](065-zaplaud-desktop-notificacoes.md) | P2 | M | 063 | DONE (`e214452`); avisos só com `notify-send` simulado |
| 066 | [Zaplaud desktop: pacotes deb/rpm/dmg, instalação no Arch, flags da JVM e CI](066-zaplaud-desktop-pacotes-e-ci.md) | P3 | M | 063 (melhor depois de 064 e 065) | DONE (`e214452`); `.deb`/`.rpm`/`.dmg` não gerados |
| 067 | [Zaplaud desktop: medir o app real e decidir se vale Rust + Slint](arquivo/067-zaplaud-desktop-medir-e-decidir-rust.md) | P3 | S (+L condicional) | 066 + uso real | DONE ([067-resultado.md](arquivo/067-resultado.md): recomendado não reescrever) |
| 068 | [Resumo por HTTP (Anthropic Messages), sem processos `omp --mode rpc` quando configurado](068-resumo-sem-processo-omp.md) | P1 | M | — (tenants: omp-tenant 039) | DONE (`e08c52b`); configurar o servidor pessoal é passo do operador |
| 069 | [Fonte ZeroClaw: sessões do gateway no escritório, transcript espelhado em JSONL](arquivo/069-fonte-zeroclaw.md) | P1 | L | — (tenants: omp-tenant 040) | DONE (`e08c52b`) |
| 070 | [ZeroClaw: mensagens (parado, steer, followUp) e controles (STOP, /new) pelo gateway](arquivo/070-zeroclaw-mensagens-e-controles.md) | P1 | L | 069 | DONE (`e08c52b`) |
| 071 | [Elenco com ZeroClaw: chamar e dispensar personagens pelo gateway, sem auxiliar nem tmux](arquivo/071-elenco-com-zeroclaw.md) | P1 | L | 069, 070 | DONE (`e08c52b`) |
| 072 | [ZeroClaw no cliente web e no Android: rótulos, controles permitidos, sem barra de contexto não confiável](072-zeroclaw-no-cliente-web-e-android.md) | P1 | L | 070, 071 (e 068 para o interruptor de resumo no Android) | DONE (`e08c52b`); iOS não compilado |
| 073 | [Cartão de uso lido do `GET /v1/cota`, sem `omp usage`](arquivo/073-cartao-de-uso-pela-cota.md) | P1 | M | — | DONE (`e08c52b`) |
| 074 | [Zaplaud desktop em Rust + Slint: roteiro por fases (27 capacidades, portões, harmonia gerada do Kotlin)](arquivo/074-zaplaud-cliente-rust-slint.md) | P3 | L | ordem do dono em 2026-11-10 (Compose no miranote: 418–490 MiB, "inaceitável") | SUPERSEDED: Rust bloqueado pelo dono em 2026-12-16 (`8e5f1775`) |
| — | **ANTIGRAVITY REMOVIDO (2026-11-15, ordem do dono).** Os planos 075 a 085 abaixo descrevem uma integração com o Antigravity CLI (`agy`) que foi **apagada** do código, do servidor e dos aparelhos por decisão do dono, para não expor a conta Google dele a risco. Os status "DONE" abaixo são histórico; nada disso existe mais. **Nenhum agente deve executar, reintroduzir, propor ou testar integração com `agy`, com o OAuth do Antigravity ou com modelos `google-antigravity/*`.** | — | — | — | REMOVED |
| 075 | [Spike: contrato dos hooks do `agy` 1.5.9 medido (hook mudo é neutro?), com o dono digitando no `agy`](arquivo/075-spike-contrato-dos-hooks-do-agy.md) | P1 | S | — | REJECTED (2026-11-14) |
| 076 | [Antigravity CLI (`agy`) no escritório, só por observação: porta os commits próprios do PR #80 do upstream](arquivo/076-antigravity-no-escritorio-so-observacao.md) | P2 | M | — | REJECTED (2026-11-14) |
| 077 | [Spike: o que o `agy acp` 1.5.9 entrega a um cliente ACP (sessão, avisos, permissão, cancelar, lista e retomada, processo e memória)](arquivo/077-spike-agy-pelo-acp.md) | P1 | S | login e autorização do dono | DONE (2026-11-14) |
| 078 | [Antigravity pelo ACP: "Novo agente" abre o `agy acp`, mensagens, aprovar/negar, STOP, conversa nova, Dispensar; relé no host para o Habblaud em contêiner; `--dangerously-skip-permissions` atrás de `HABBLAUD_ANTIGRAVITY_SKIP_PERMISSIONS`](arquivo/078-antigravity-pelo-acp.md) | P2 | L | 077; `omp-tenant` 054 antes do release nos tenants | DONE (`ecf3b94`), depois REMOVIDO (ver linha ANTIGRAVITY) |
| 079 | [Elenco com Antigravity no servidor: modelo `agy/…` decide o runtime (personagem, "Novo", chamar, retomar), convivendo com o omp; instruções junto da primeira mensagem; catálogo aprendido; `agyModels` em `/api/cast/models`](arquivo/079-elenco-com-antigravity.md) | P1 | L | 078 | DONE (`3fc662a`) |
| 083 | [Trocar o modelo de um agente aberto troca de ferramenta (omp ⇄ Antigravity); a conversa anterior vai num arquivo anexado à próxima mensagem, sem turno automático](arquivo/083-troca-de-ferramenta-com-contexto.md) | P1 | L | 079 | DONE (`8670de8`) |
| 080 | [Página: modelos `agy/…` no editor de personagem e na gaveta, aviso antes de trocar de ferramenta, linha do contexto pendente, cartão de uso sem botão morto](arquivo/080-antigravity-na-pagina.md) | P1 | M | 079, 083 | DONE (`9dac4f0`) |
| 081 | [Zaplaud Kotlin (Android/iOS): menu de modelo com `agy/…`, aviso de troca, contexto pendente, STOP e conversa nova; só compilação e testes no host](arquivo/081-antigravity-no-zaplaud-kotlin.md) | P1 | M | 079, 083 | DONE (`fb57138`) |
| 082 | [Zaplaud desktop Rust: o mesmo do 081; só clippy, build e testes sem tela](arquivo/082-antigravity-no-zaplaud-rust.md) | P1 | M | 079, 083, 081 (chaves de texto) | DONE (`020e1de`) |
| 084 | [Servidor: "Novo" mantém id, nome e visual na troca de ferramenta e na conversa nova; conversa nova do Antigravity abre vazia; cartão de permissão com o arquivo; fala da pessoa sem texto injetado; contexto lido sem pedir permissão (`additionalDirectories`)](arquivo/084-antigravity-identidade-e-conversa-consistentes.md) | P1 | M | — | DONE (2026-11-14, `17fb472`) |
| 085 | [Página, Zaplaud Kotlin e Zaplaud Rust selecionam sozinhos o contato reaberto depois da troca de ferramenta (mesmo `cast`, prazo de 90 s)](arquivo/085-clientes-acompanham-a-troca-de-ferramenta.md) | P1 | M | contrato do 084 | DONE (2026-11-14, `80afa74`) |
| 086 | [Entrada do fork: clone correto, créditos, contribuição e instalação desktop atual](086-documentar-entrada-e-instalacao-do-fork.md) | P1 | M | 006 | TODO |
| 087 | [Configuração e contratos: ZeroClaw/resumo/cota, modelos Antigravity, capacidades e limites](arquivo/087-reconciliar-configuracao-e-contratos.md) | P2 | M | 086 | SUPERSEDED pelo 132 |
| 088 | [Idiomas e notas: traduzir o contrato final, consolidar Não lançado e delimitar a verificação](arquivo/088-alinhar-idiomas-e-notas-da-entrega.md) | P2 | M | 006, 086, 087 | SUPERSEDED pelo 133 |
| 089 | [Cliente Rust (Zaplaud desktop) no Android: sonda concluída e medida no M54; código opcional em `producao`](arquivo/089-zaplaud-rust-no-android-sonda.md) | P3 | L | decisão do dono | SUPERSEDED: Rust bloqueado pelo dono em 2026-12-16 (`8e5f1775`) |
| 090 | [Zaplaud: o CI móvel roda no branch `producao`, valida os testes que diz validar e compila o APK release com R8](arquivo/090-zaplaud-ci-no-branch-que-entrega.md) | P1 | S–M | nenhum | DONE (2026-11-18, `b6519da`) |
| 091 | [Zaplaud: imagens do markdown com memória limitada, sem redirecionamento e com falha visível](091-zaplaud-imagens-do-markdown-com-limites.md) | P1 | M | 090 (gate); precisa do trabalho de imagens commitado | DONE (`ee7bb0f`); iOS não compilado |
| 092 | [Zaplaud Android: SVG da conversa sem entidades internas, resposta do Mermaid com limite e log sem conteúdo](arquivo/092-zaplaud-svg-e-mermaid-sem-entrada-ilimitada.md) | P1 | S | 090 (gate) | DONE (2026-11-18, `ee7bb0f`) |
| 093 | [Zaplaud: o bate-papo paralelo não perde a pergunta, sobrevive a sair e voltar do app e retoma depois de falha de rede](093-zaplaud-bate-papo-paralelo-nao-perde-a-pergunta.md) | P1 | S–M | 090 (gate) | DONE (2026-11-18, `b6519da`) |
| 094 | [Zaplaud: a consulta de uma mensagem antiga não libera reenvio sem confirmação nem fecha outra conversa](arquivo/094-zaplaud-reenvio-so-com-confirmacao.md) | P1 | S | 090 (gate) | DONE (2026-11-18, `b6519da`) |
| 095 | [Zaplaud Android: o arquivo de sessão é gravado de forma atômica e só é apagado quando está de fato corrompido](095-zaplaud-cookie-de-sessao-gravacao-atomica.md) | P2 | S | 090 (gate) | DONE (`b6519da`); falta reteste do dono (instalar por cima mantém login) |
| 096 | [Zaplaud Android: o interruptor de avisos mostra se o aviso chega de verdade, o serviço não cai com "erro de armazenamento" e reiniciar não perde eventos](096-zaplaud-alertas-android-estado-real.md) | P1 | M | 090 (gate) | DONE (`b6519da`); nada verificado em aparelho (roteiro do dono no M35 pendente) |
| 097 | [Zaplaud: o toque na notificação abre a conversa tocada, mesmo com a última conversa em outro servidor](097-zaplaud-toque-na-notificacao-abre-a-conversa-certa.md) | P2 | S | 090 (gate) | DONE (`b6519da`); falta reteste do dono |
| 098 | [Zaplaud: a sessão que termina com o app aberto continua em Recentes](arquivo/098-zaplaud-recentes-acompanha-sessao-encerrada.md) | P2 | M | 090 (gate) | DONE (2026-11-18, `b6519da`) |
| 099 | [Zaplaud: confirmações de elenco fecham quando a conversa muda e a decisão de permissão não é cancelada ao fechar a folha](099-zaplaud-confirmacoes-presas-ao-alvo.md) | P2 | S–M | 090 (gate) | DONE (`b6519da`); falta reteste do dono |
| 100 | [Zaplaud: cada APK distribuído tem número de versão próprio, visível em Configurações, e o ícone é adaptativo](100-zaplaud-versao-por-release-e-icone-adaptativo.md) | P2 | S | nenhum | DONE (2026-11-18, `ee7bb0f`) |
| 101 | [Zaplaud: o roteiro de capturas retoma uma conversa elegível e termina nos dois temas (fecha 054 e destrava 055–061)](arquivo/101-zaplaud-roteiro-de-capturas-ate-o-fim.md) | P2 | S | autorização do dono para usar o emulador `habblaud034` | DONE (2026-11-18, `cd8ed92`) |
| 102 | [Documentação do Zaplaud Kotlin descreve o app atual: imagens, bate-papo paralelo, alvos por plataforma e limites dos avisos](arquivo/102-zaplaud-documentacao-do-app-como-ele-e.md) | P2 | S–M | melhor depois de 091 e 096 (para descrever o comportamento final) | DONE (2026-11-18, `b6519da`) |
| 103 | [Zaplaud iPad: escolher arquivos demais não derruba o app, trocar de app não apaga a tela e o projeto adota UIScene](103-zaplaud-ipad-seletor-segundo-plano-e-uiscene.md) | P2 | L | Mac acessível (`macbook-air-de-mira`) e autorização do dono para simulador; mesma dependência dos planos 041 e 053 | DONE em parte (2026-11-19): UIScene saiu no 140; faltam testes num iPad físico |
| 104 | [Zaplaud: a lista abre sem esperar a resposta de cada servidor](arquivo/104-zaplaud-abertura-sem-esperar-todos-os-servidores.md) | P3 | M | 090 (gate) | DONE (2026-11-18, `ee7bb0f`) |
| 105 | [Zaplaud: o seletor de modelo não reordena o catálogo a cada recomposição](arquivo/105-zaplaud-seletor-de-modelo-sem-recalculo.md) | P3 | S | 090 (gate) | DONE (2026-11-18, `b6519da`) |
| 106 | [Zaplaud Android: o cache de conversas no aparelho tem teto de espaço](106-zaplaud-cache-de-conversas-com-teto.md) | P3 | M | 090 (gate) | DONE (`ee7bb0f`). **Decisão do dono pendente**: reabrir conversa logo após rolar espera 63 ms (limite 50 ms); pede plano próprio |
| 107 | [Zaplaud: o CI móvel não empacota o desktop obsoleto e os textos nativos do Android não divergem dos compartilhados](arquivo/107-zaplaud-sem-pacote-desktop-no-ci-e-sem-textos-orfaos.md) | P3 | S | 090 (mexe no mesmo workflow; faça depois) | DONE (`b6519da`) |
| 108 | [Zaplaud: testes para a vigilância de avisos, o login refeito e a confirmação de envio incerto na tela](arquivo/108-zaplaud-testes-dos-caminhos-sem-cobertura.md) | P3 | M | 093, 094 e 096 mesclados; autorização do dono para emulador | DONE (2026-11-18, `0370af7`) |
| 109 | [Servidor: streams remotos fecham quando a sessão é encerrada ou vence, e quem só pode escrever no bate-papo paralelo não recebe o histórico](arquivo/109-servidor-stream-encerra-com-a-sessao.md) | P3 | M | nenhum | DONE (`ee7bb0f`); vale em produção após publicar o servidor |
| 110 | [Spike: como o Zaplaud Android chega atualizado ao aparelho sem `adb` (canal assinado e versionado)](arquivo/110-spike-canal-de-atualizacao-assinado.md) | P3 | S | 100 (versão por release) | DONE ([110-resultado.md](arquivo/110-resultado.md)); dono: sem canal de atualização |
| 111 | [Spike: tela de diagnóstico depois do login (o que esta conta pode fazer neste servidor)](arquivo/111-spike-diagnostico-depois-do-login.md) | P3 | S | nenhum | DONE ([111-resultado.md](arquivo/111-resultado.md)); opção A → 115 |
| 112 | [Spike: entregas concluídas (resultado e arquivos de um turno) no Zaplaud](arquivo/112-spike-entregas-no-zaplaud.md) | P3 | S | nenhum | DONE ([112-resultado.md](arquivo/112-resultado.md)); opção A → 117 |
| 113 | [Spike: avisos que chegam com o app fechado, depois de reiniciar o celular e no iPad (push ou alternativa)](arquivo/113-spike-avisos-sem-conexao-permanente.md) | P3 | M | 096 (estado real dos avisos) | DONE ([113-resultado.md](arquivo/113-resultado.md)); opção A → 131; aviso nativo no iPad fora |
| 114 | [Spike: Zaplaud em inglês, espanhol e francês (o que traduzir primeiro e como manter)](arquivo/114-spike-zaplaud-em-outros-idiomas.md) | P3 | S | nenhum | DONE ([114-resultado.md](arquivo/114-resultado.md)); dono: sem tradução do Zaplaud |
| 115 | [Zaplaud: Configurações mostra, por servidor, o que esta conexão pode fazer (opção A do spike 111)](arquivo/115-zaplaud-acesso-por-servidor-em-configuracoes.md) | P2 | S | 100 (mesmo arquivo) | DONE (2026-11-18, `ee7bb0f`) |
| 116 | [Zaplaud: achar a causa dos dois testes instrumentados que falham desde antes de 2026-11-18 e consertar o que estiver errado](116-zaplaud-dois-instrumentados-que-ja-falhavam.md) | P2 | S–M | emulador autorizado | DONE (`cd8ed92`); abertos sem plano: erro interno intermitente do Compose em `zeroClawControlsSendStopAndNewKeepSessionDraftsSeparate`; "Limpar busca" atrás do teclado em 320×640 |
| 117 | [Zaplaud Kotlin: lista de entregas da sessão com download dos arquivos (opção A do spike 112)](117-zaplaud-entregas-da-sessao.md) | P2 | M | — | DONE (`7bc5319`); não verificado com dados reais nem iOS |
| 118 | [Zaplaud Rust: aplicar no desktop as correções de comportamento feitas no Kotlin em 2026-11-18](118-zaplaud-rust-paridade-das-correcoes-de-2026-11-18.md) | P2 | L | — | DONE (`62084ed`); falta conferência manual da janela pelo dono |
| 119 | [Zaplaud Rust: lista de entregas da sessão com download, como no Kotlin (plano 117)](119-zaplaud-rust-entregas-da-sessao.md) | P2 | M | 117, 118 | DONE (`fb74f2c`); falta conferência manual do dono |
| 120 | [Remover o desktop Compose obsoleto: módulo `:desktop`, alvo JVM do `shared`, testes JVM e o que só existe por causa deles](120-remover-o-desktop-compose-obsoleto.md) | P3 | M | — | DONE (`fb74f2c`); suíte instrumentada ficou instável (ver 122) |
| 121 | [Zaplaud Rust: documentos e comentários deixam de citar arquivos do desktop Compose removido](arquivo/121-zaplaud-rs-documentos-sem-o-desktop-compose.md) | P3 | S | 120 | DONE (2026-11-18, `02481d6`) |
| 122 | [Zaplaud: suíte instrumentada do app passa no emulador do CI (API 35) e deixa de falhar por tempo no emulador local](arquivo/122-zaplaud-suite-instrumentada-estavel-no-ci-e-local.md) | P1 | M | — | DONE (2026-11-18, `02481d6`) |
| 123 | [Servidor: os dois testes de `http.test.ts` de agentes fixos deixam de falhar](arquivo/123-servidor-testes-http-de-agentes-fixos-estaveis.md) | P1 | S | — | DONE (2026-11-18, `02481d6`) |
| 124 | [Zaplaud Rust: o roteiro `conversation-smoke.py` do CI volta a achar o cache de conversas](arquivo/124-zaplaud-rs-roteiro-de-conversa-do-ci.md) | P1 | S | 118 | DONE (`02481d6`); não resolveu o CI, segue no 125 |
| 125 | [Zaplaud Rust: os três roteiros gráficos do CI (conversa, teclado, acessibilidade) passam nos dois temas](arquivo/125-zaplaud-rs-roteiros-graficos-do-ci-verdes.md) | P1 | M | 124 | DONE (2026-11-19, `ac02f6f`) |
| 126 | [Zaplaud Rust: conversa longa recém-carregada chega de fato ao fim (falha no CI com a fonte DejaVu)](arquivo/126-zaplaud-rs-conversa-longa-chega-ao-fim-com-a-fonte-do-ci.md) | P1 | M | 125 | DONE (2026-11-19, `f161d09`) |
| 127 | [Zaplaud Rust: o temporizador de assentamento da roda é cancelado ao trocar de conversa](arquivo/127-zaplaud-rs-temporizador-da-roda-nao-atravessa-a-troca-de-conversa.md) | P1 | S | 126 | DONE (2026-11-19, `0f3ffa2`) |
| 128 | [Servidor: três testes que falham por tempo sob carga deixam de depender de sorte](arquivo/128-servidor-tres-testes-sensiveis-a-tempo.md) | P1 | S | — | DONE (2026-11-19, `c9d4cfb`) |
| 129 | [Zaplaud Kotlin: o estado do `ReadingController` é atualizado de forma atômica](arquivo/129-zaplaud-readingcontroller-atualizacao-atomica-do-estado.md) | P2 | S | 122 | DONE (`bf65240`) |
| 130 | [Zaplaud Kotlin: a conversa aberta deixa de regravar o arquivo de cache a cada evento](arquivo/130-zaplaud-cache-de-conversa-menos-regravacoes.md) | P3 | M | 129 | DONE (2026-11-19, `b8957f6`) |
| 131 | [Zaplaud Android: os avisos voltam sozinhos depois de reiniciar o aparelho](131-zaplaud-android-avisos-voltam-depois-de-reiniciar-o-aparelho.md) | P2 | S | 096 | DONE (2026-11-19, `2300618`) |
| 132 | [Documentação: configuração e contratos do servidor como estão hoje (substitui o 087)](arquivo/132-documentacao-configuracao-e-contratos-atuais.md) | P2 | M | — | DONE (2026-11-19, `82e1a07`) |
| 133 | [Documentação: notas de "Não lançado" consolidadas, guias do Zaplaud atualizados e ES/FR sem afirmações falsas (substitui o 088)](arquivo/133-documentacao-notas-idiomas-e-guias-atuais.md) | P2 | M | 132 | DONE (2026-11-19, `bf29769`) |
| 134 | [Zaplaud Rust: a posição de leitura só é gravada na conversa em que foi capturada, e o roteiro do CI volta a passar](arquivo/134-zaplaud-rs-posicao-de-leitura-presa-a-conversa-de-origem.md) | P1 | M | 127 | DONE (2026-11-19, `4003956`) |
| 135 | [Zaplaud Kotlin: `ConversationStreamTest` deixa de falhar por tempo no runner macOS](arquivo/135-zaplaud-testes-de-host-estaveis-no-runner-macos.md) | P1 | S | 129 | STOPPED → 136 |
| 136 | [Zaplaud Kotlin: o stream não perde o status HTTP quando a conexão cai depois dos cabeçalhos](arquivo/136-zaplaud-stream-nao-perde-o-status-http.md) | P1 | M | 135 | DONE (2026-11-19, `040b38e`) |
| 137 | [Zaplaud Rust: 403, 404 e 500 não viram falha de rede quando o corpo da resposta de erro é cortado](arquivo/137-zaplaud-rs-status-http-sobrevive-a-corpo-truncado.md) | P2 | S | 136 | DONE (2026-11-19, `7636fb8`) |
| 138 | [Zaplaud Android: os testes do receptor de boot deixam de derrubar o teste seguinte e a suíte instrumentada do CI volta a terminar](arquivo/138-zaplaud-instrumentados-estaveis-depois-do-receptor-de-boot.md) | P1 | S | 131 | DONE (2026-11-19, `40c122d`) |
| 139 | [omp: as perguntas feitas em formulário voltam a chegar ao Zaplaud](139-omp-perguntas-em-formulario-chegam-ao-zaplaud.md) | P1 | M | — | DONE (2026-11-19) |
| 140 | [Zaplaud iPad: o app adota o ciclo de vida por cenas (UIScene), validado pelo CI](arquivo/140-zaplaud-ipad-ciclo-de-vida-por-cenas.md) | P2 | S | 103 | DONE (2026-11-20, `8adfe7e`) |
| 141 | [Zaplaud Rust: a conversa aberta é gravada no cache com prazo fixo, mesmo com o agente escrevendo sem parar](arquivo/141-zaplaud-rs-cache-de-conversa-com-prazo-fixo.md) | P3 | S | 130 | DONE (2026-11-19, `85310fa`) |
| 142 | [omp: a lista de tarefas da ferramenta `todo` chega ao snapshot, à conversa e à página](arquivo/142-omp-lista-de-tarefas-do-todo-chega-ao-snapshot.md) | P2 | M | — | DONE (2026-11-19, `3f43a34`) |
| 143 | [Zaplaud Kotlin: a lista de tarefas do agente aparece na folha da sessão e o progresso acima do compositor](arquivo/143-zaplaud-kotlin-lista-de-tarefas-do-agente.md) | P2 | M | 142 | DONE (2026-11-19, `7b6ec46`) |
| 144 | [Zaplaud Rust: a lista de tarefas do agente aparece na folha da sessão e o progresso acima do compositor](arquivo/144-zaplaud-rs-lista-de-tarefas-do-agente.md) | P2 | M | 142, 143 | DONE (2026-11-20, `cb38b5d`) |
| 145 | [omp: formulários com rótulos longos e mais de quatro perguntas também chegam ao Zaplaud](145-omp-formularios-com-mais-de-quatro-perguntas.md) | P1 | M | 139 | DONE (`b70aa4b`); falta prova com sessão nova do omp |
| 146 | [Zaplaud Rust: blocos `svg` e `mermaid` de tamanho real são desenhados, em vez de aparecerem como código](arquivo/146-zaplaud-rs-desenhos-svg-e-mermaid-nao-sao-partidos.md) | P1 | M | — | DONE (2026-11-20, `7f24b00`) |
| 147 | [Links para arquivos do projeto (caminho relativo) abrem no Zaplaud: imagens desenhadas, outros arquivos baixáveis](arquivo/147-links-relativos-de-arquivo-abrem-no-zaplaud.md) | P1 | M | — | DONE (2026-11-20, `203929c`) |
| 148 | [Imagens que o agente mostra com `<img src="…">` aparecem no Zaplaud](arquivo/148-imagens-em-tag-html-aparecem-no-zaplaud.md) | P1 | S | 147 | DONE (2026-11-20, `c31c315`) |
| 149 | [Zaplaud Android: GIF animado toca na conversa](arquivo/149-zaplaud-android-gif-animado.md) | P2 | M | — | DONE (2026-11-20, `b83da94`) |
| 150 | [Zaplaud Rust: GIF animado toca na conversa](arquivo/150-zaplaud-rs-gif-animado.md) | P2 | M | — | DONE (2026-11-20, `b83da94`) |
| 150b | Correção do 150: pico de memória com vários GIFs no desktop (achado da revisão depois do merge) | P2 | S | 150 | DONE (`f8edee5`) |
| 151 | [omp: toda pergunta em formulário chega ao Zaplaud (listas, e texto livre para o que não couber)](151-omp-toda-pergunta-chega-ao-zaplaud.md) | P1 | M | 139, 145 | DONE (`34ebcee`); sem prova com pergunta real; iPad não compilado |
| 152 | [Zaplaud Rust: ao trocar de conversa, o conteúdo aparece sobreposto por alguns segundos](152-zaplaud-rs-texto-sobreposto-ao-trocar-de-conversa.md) | P1 | M | — | DONE em parte (`31b407f`): sobreposição não reproduzida no Linux; depende de o dono conferir no Mac |
| 153 | [Zaplaud Rust: selecionar e copiar parte do texto de uma mensagem sem precisar do menu escondido](153-zaplaud-rs-selecionar-texto-da-mensagem.md) | P2 | S/M | — | DONE (`2a90b75`); macOS não verificado |
| 154 | [Zaplaud Rust: Slint 1.19 — texto das mensagens selecionável arrastando, sem modo de seleção](154-zaplaud-rs-slint-1-19-texto-selecionavel-direto.md) | P1 | M | 153 | DONE (`508c717`); macOS não verificado |
| 155 | [Zaplaud Rust: rolagem estranha depois do Slint 1.19 (salta, volta, velocidade diferente)](155-zaplaud-rs-rolagem-no-slint-1-19.md) | P1 | M | 154 | DONE (`f205d21`); Mac não verificado |
| 156 | [ZeroClaw: uma falha passageira do gateway não tira os agentes do escritório](156-zeroclaw-falha-passageira-nao-encerra-agentes.md) | P1 | S | — | DONE, não mesclado (`advisor/156-zeroclaw-falha-passageira`, `10671738`) |
| 157 | [Servidor: todo erro 500 deixa rastro no log, e o `/api/health` diz o que está degradado](157-servidor-erros-500-no-log-e-saude-real.md) | P2 | S | — | DONE, não mesclado (`advisor/157-erros-500-no-log-e-saude-real`, `736e9181`, sobre o 163) |
| 158 | [ZeroClaw: arquivo de estado corrompido não derruba o servidor nem trava conversas](158-zeroclaw-estado-corrompido-nao-derruba-o-servidor.md) | P1 | S | — | DONE, não mesclado (`advisor/158-zeroclaw-estado-corrompido`, `393e9859`) |
| 159 | [ZeroClaw: o índice do espelho só vai ao disco quando muda, e no máximo uma vez por segundo](159-zeroclaw-indice-do-espelho-sem-regravar-tudo.md) | P2 | M | 158 | DONE, não mesclado (`advisor/159-zeroclaw-indice-do-espelho`, `d3e9a6ca`, sobre o 158) |
| 160 | [Servidor: mensagem em aberto num reinício ou numa queda recebe resposta definitiva, não 404](160-servidor-reinicio-encerra-mensagens-na-fila-com-estado-final.md) | P2 | M | — | DONE, não mesclado (`advisor/160-mensagens-na-fila-com-estado-final`, `1806a01b`, sobre o 157; sem reentrega) |
| 161 | [Login remoto: o teto global de senhas erradas não tranca quem já entrou por aquele endereço](161-login-remoto-freio-global-nao-trava-todos.md) | P1 | S | — | DONE, não mesclado (`advisor/161-login-remoto-freio-global`, `2744dfc2`; cobertura parcial: origem nova ou IP trocado seguem travados) |
| 162 | [Servidor: trilha de auditoria do acesso remoto (login, saída e cada ação pela porta remota)](162-servidor-trilha-de-auditoria.md) | P2 | S | 161 | DONE, não mesclado (`advisor/162-servidor-trilha-de-auditoria`, `5055b18b`, sobre o 161) |
| 163 | [Login remoto: trocar a senha e "Sair de todos os aparelhos" pela página](163-login-remoto-trocar-senha-e-sair-de-todos-os-aparelhos.md) | P1 | M | 161, 162 | DONE, não mesclado (`advisor/163-trocar-senha-e-sair-de-todos`, `a960850c`, sobre o 162); troca pelo Zaplaud pendente na paridade |
| 164 | [A página aberta de fora do computador não dá instruções de operador ao cliente](164-interface-remota-sem-instrucoes-de-operador.md) | P1 | M | — | DONE, não mesclado (`advisor/164-interface-remota-sem-instrucoes-de-operador`, `634de665`, sobre o 160) |
| 165 | [Zaplaud: quando o app fecha por erro interno, fica um registro local que o cliente copia para o suporte](165-zaplaud-registro-local-de-falhas.md) | P2 | M | — | DONE, não mesclado (`advisor/165-zaplaud-registro-local-de-falhas`, `ac4b1dd6`, sobre o 166); iPad pendente |
| 166 | [Zaplaud: dados locais danificados não fecham nem travam o app; ele recomeça e avisa](166-zaplaud-estado-local-corrompido-nao-trava-o-app.md) | P1 | M | — | DONE, não mesclado (`advisor/166-zaplaud-estado-local-corrompido-nao-trava-o-app`, `b5d9cd4b`); iPad não compilado |
| 167 | [Zaplaud Rust: «Sair» apaga o cookie do chaveiro mesmo depois de uma falha, ou avisa que ele ficou](167-zaplaud-rs-sair-apaga-o-cookie-do-chaveiro.md) | P1 | M | — | DONE, não mesclado (`advisor/167-zaplaud-rs-sair-apaga-o-cookie-do-chaveiro`, `79f4297f`) |
| 168 | [O Zaplaud não dá instruções de operador ao cliente](168-zaplaud-sem-instrucoes-de-operador.md) | P2 | S | — | DONE, não mesclado (`advisor/168-zaplaud-sem-instrucoes-de-operador`, `a83f446d`) |
| 169 | [Resumo e cota por HTTP só aceitam `http://` para destino local; externo exige `https://`](169-resumo-e-cota-http-sem-tls-so-para-destino-local.md) | P2 | S | — | DONE, não mesclado (`advisor/169-http-local`, `d8917d82`) |
| 170 | [Command Code: formato das sessões e dos hooks registrado com amostras reais; canal de mensagens decidido](arquivo/170-commandcode-spike-formato-e-canal-de-mensagens.md) | P1 | S | — (precisa do dono: instalar o `cmd`, login, pasta descartável) | DONE (2026-12-02): tmux sem entrega segura; mensagens vieram pelo mod (175) |
| 171 | [Command Code: sessões abertas no escritório, com terminal e histórico, só por leitura dos arquivos](arquivo/171-commandcode-fonte-de-sessoes-somente-leitura.md) | P1 | L | 170 | DONE, em produção (2026-12-02, `515d1114`). Bifurcações aparecem intercaladas no terminal; terminal aberto segue link simbólico trocado depois (todos os provedores) |
| 172 | [Command Code: hooks mandam início, ferramentas e fim de turno na hora](arquivo/172-commandcode-hooks-ao-vivo.md) | P2 | M | 171 | DONE, em produção (2026-12-02; hooks substituídos pelo mod do 175) |
| 173 | [Command Code: o escritório abre um `cmd` no host e, se o 170 provar entrega segura, manda mensagens a ele (tmux)](173-commandcode-novo-agente-e-mensagens.md) | P2 | L | 170 (decisão B com as provas 1–4; sem elas, só "Novo agente"), 171, 172 | DONE parcial (`efef78fb`): "Novo agente"; mensagens vieram no 175 |
| 174 | [Command Code no Zaplaud: rótulo, mensagens (se o 173 entregou) e "Novo Command Code" no Kotlin e no Rust](174-commandcode-no-zaplaud.md) | P2 | M | 171, 173 | DONE, em produção (2026-12-02, `ba12db79`); iOS não compilado |
| 175 | [Command Code: mod do Habblaud entrega mensagens, aplica controles e responde permissões, como a extensão do omp](arquivo/175-commandcode-mod-mensagens-e-controles.md) | P1 | L | 170–174 | DONE, em produção (2026-12-02, `33c8f71c`). Fora: `/new`, `resume`, aside, `ask` |
| 176 | [Command Code no Zaplaud: mensagens e controles no Kotlin e no Rust](176-commandcode-mensagens-e-controles-no-zaplaud.md) | P1 | M | 175 | DONE, em produção (2026-12-02, `ba119e70`); iOS não compilado |
| 177 | Command Code: interruptor de retenção zero (ZDR) nas Configurações do Zaplaud, desligado por padrão (pedido direto do dono, sem arquivo de plano) | P2 | S | 176 | DONE, em produção (2026-12-02, `d7273efa`) |
| 178 | [Exibir o projeto detectado pelo OMP no escritório, Recentes e Zaplaud](178-projeto-vinculado-pelo-omp.md) | P1 | M | OMP 011 | BLOCKED: aguarda o contrato de detecção automática do OMP 011; sem integração com `ask` |
| 179 | [Referências de skills no Zaplaud](179-skills-zaplaud.md) | P1 | L | — | DONE (2026-12-13, `v2026.12.13.1`); referência, sem despacho nativo; iPad não validado |
| 180 | [Zaplaud nativo no macOS: build e pacote saem do repositório](arquivo/180-zaplaud-macos-nativo-build-versionado.md) | P1 | M | — | DONE (2026-12-16; `desktop/native-macos.sh`) |
| 181 | [Zaplaud nativo no macOS: tela cheia e demais callbacks do AppKit não lançam exceção](arquivo/181-zaplaud-macos-nativo-metadados-jni-do-awt.md) | P1 | S/M | 180 | DONE (2026-12-16) |
| 182 | [Zaplaud nativo no macOS: abrir sem exceções Java na thread do AppKit](arquivo/182-zaplaud-macos-nativo-excecoes-na-abertura.md) | P2 | S | 181 | DONE (2026-12-16) |
| 183 | [Zaplaud nativo no macOS: sessão no Chaveiro, sem perder o login ao reabrir](183-zaplaud-macos-nativo-chaveiro.md) | P1 | M | — | DONE em parte (`f87172d`): Chaveiro padrão não verificado (só na sessão gráfica) |
| 184 | [Zaplaud nativo no macOS: roteiro de aceite que cobre o uso real](184-zaplaud-macos-nativo-roteiro-de-aceite.md) | P2 | M | 180–183 | DONE em parte: checklist manual de `docs/zaplaud-paridade.md` pendente com o dono |
| 185 | [Zaplaud nativo no macOS: menos memória e menos acordadas em repouso](arquivo/185-zaplaud-macos-nativo-consumo-em-repouso.md) | P1 | M | 180 | DONE — substituído por 186 |
| 186 | [Zaplaud nativo no macOS: matriz de flags gráficas](arquivo/186-zaplaud-macos-matriz-de-flags.md) | P1 | S | 185 | DONE |
| 187 | [Zaplaud no macOS: fechar a janela sem encerrar o app](arquivo/187-zaplaud-macos-fechar-janela-sem-sair.md) | P1 | M | — | DONE — fechar esconde (descartar vaza ~90 MB por reabertura) |
| 188 | [Imagens e Mermaid do chat no tamanho exibido](arquivo/188-zaplaud-imagens-no-tamanho-exibido.md) | P2 | M | — | DONE |
| 189 | [Live pausado sem timer e histórico solto ao fechar conversa](arquivo/189-zaplaud-live-pausa-e-historico-fechado.md) | P3 | S | — | DONE |
| 190 | [Deploy do homex funciona com umask 077 de quem chama](arquivo/190-deploy-independente-do-umask.md) (HB-01) | P1 | S | — | FEITO (`d753682f`, tag v2026.12.17.2) |
| 191 | [Aprovação de `cfg://` recusa quando o cartão expira ou some](arquivo/191-aprovacao-cfg-recusa-quando-o-cartao-some.md) (GAP-1) | P1 | S | — | FEITO (`522d1b29`, tag v2026.12.17.2); salas omp abertas só pegam ao reiniciar |
| 192 | [`LiveCallService` entra em primeiro plano antes de qualquer saída](arquivo/192-live-servico-em-primeiro-plano-antes-de-parar.md) (HB-07) | P1 | S | — (rodar no emulador exige autorização) | FEITO |
| 193 | [Testes em emulador, simulador, Xvfb ou aparelho do dono só com autorização explícita](arquivo/193-testes-em-aparelho-so-com-autorizacao.md) (HB-05) | P2 | S | — | FEITO — 027013a6 (2026-12-17) |
| 194 | [Gate de release sem verde com vermelho conhecido: quarentena explícita](arquivo/194-gate-de-release-sem-verde-com-vermelho-conhecido.md) (HB-06) | P2 | M | 193; emulador autorizado | FEITO (`eff03381`); 9 testes antigos em quarentena |
| 195 | [Toolchain nativo: GraalVM de release fixado por checksum, fora do `/tmp`](195-toolchain-nativo-fixado-fora-do-tmp.md) (HB-02) | P2 | M | 193 (só a trava do `install-andersonix.sh`) | PARCIAL (`075d5c0c`, `c3b1809a`): falta instalar no andersonix; macOS aguarda decisão |
| 196 | [Suíte instrumentada com prazo de 40 min, `force-stop` no aparelho e `--continue`](arquivo/196-instrumentados-com-prazo-e-continue.md) | P2 | S | — (Passo 4 no emulador exige autorização) | FEITO — 61d6d179; emulador 361/0 (2026-12-17) |
| 197 | [Travamento intermitente no `@Before` do `FixtureUiInstrumentedTest`: pilha e correção](197-instrumentado-que-trava-no-before.md) | P2 | M | 196 só para o Passo 5; emulador autorizado | NÃO REPRODUZIDO (0 em 63 rodadas). `drop-next-response` fica armado se `uncertainSendAsksBeforeResending` estoura o tempo (só em laço) |
| 198 | [`drop-next-response` por rota e fila do agente vazia no envio incerto](arquivo/198-fixture-drop-com-escopo-e-fila-limpa.md) | P3 | S | — (passos 1 e 6 no emulador exigem autorização) | FEITO (`4fc2c243`); `:395` virou o 202 |
| 199 | [Slash remoto sem comandos nativos de conta, publicação, host ou encerramento](199-slash-remoto-sem-comandos-de-conta-e-host.md) (HB-12, OMP-01) | P3 | S | — (Passo 4, publicar, exige autorização) | TODO (publicar exige autorização) |
| 200 | [Suíte Node apaga as próprias pastas temporárias; resíduos em `/tmp` e no macmira com autorização](200-testes-sem-residuo-em-tmp.md) (HB-15) | P3 | S | — (passos 4-5 exigem autorização; `/tmp/zapgraal.VSaL` é do 195) | PARCIAL (`b4992f06`): passos 4–5 (limpar `/tmp/habblaud-*` no homex e macmira) exigem autorização |
| 201 | [Drop-ins do quadlet do homex versionados; montagem `~/projetos/zaplaud-imagens` aposentada](201-homex-sem-drop-in-fora-do-repo.md) (HB-10) | P3 | S | — (Passo 3, no host de produção, exige autorização) | PARCIAL (`8f5d8a28`): passo 3 (produção: aposentar `zaplaud-imagens.conf`, reiniciar `habblaud.service`) exige autorização |
| 202 | [Causa e correção de `systemBackReturnsToSessionsThenExits` em `:395` no laço do par](202-voltar-do-sistema-nao-chega-a-destroyed.md) (falha nova do 198) | P3 | M | 198; emulador autorizado | TODO |
| 203 | [Servidor SSE resiliente: `PRESENCE_MS`, graça de permissões, `keepAliveTimeout`, backpressure e logs](203-servidor-sse-presenca-permissoes-resiliencia.md) | P1 | M | — | DONE (2026-12-24) |
| 204 | [Desacoplar throttle de `Hub.current()` e `TranscriptSource.load()` assíncrono sem reset em troca de título OMP](204-servidor-filetail-assincrono-e-throttle-hub.md) | P2 | M | 203 | DONE (2026-12-24) |
| 205 | [Transporte HTTP/SSE resiliente no Zaplaud (pool dedicado, timeouts, watchdog, jitter, `AlertWatcher`, `AsideController`)](205-zaplaud-transporte-http-sse-resiliente.md) | P1 | M | 203 | DONE (2026-12-24) |
| 206 | [Estabilidade de sessões, compositor (caixa de texto) e ask cards durante quedas e reconexões](206-zaplaud-estabilidade-sessoes-compositor-ask-cards.md) | P1 | M | 205 | DONE (2026-12-24) |
| 207 | [Cache offline da lista de sessões, detector de rede do SO e estado visual "Reconectando"](207-zaplaud-cache-offline-detector-rede-e-reconectar.md) | P2 | M | 205, 206 | DONE (2026-12-24) |
| 208 | [Chaves de idempotência (`clientRequestId`) em `/api/messages` e `/api/permissions/:id/decision`](208-idempotencia-mensagens-e-ask-cards.md) | P2 | M | 203, 206 | DONE (2026-12-24) |
| 209 | [Diagnóstico sanitizado de rede (ring buffer no app) e crash report de 40 frames nas três plataformas](209-zaplaud-diagnostico-rede-e-crashes.md) | P2 | M | 205 | DONE (2026-12-24) |
| 210 | [Decompor `ReadingScreen.kt` e remover estado global `recentLoad` / `mutableStateListOf`](210-zaplaud-decompor-reading-screen-e-limpar-estado-global.md) | P3 | L | 206, 207 | DONE (2026-12-24) |
| 211 | [Command Code: a sessão volta depois de queda e os controles dizem a verdade](211-commandcode-estado-confiavel-e-controles.md) | P1 | L | — | IN PROGRESS |
| 212 | [Command Code: falhas, erros, ferramentas e tarefas aparecem como são](212-commandcode-conversa-fiel.md) | P1 | M | — | IN PROGRESS |
| 213 | [Command Code no elenco: retomar pelo CLI certo, modelo na abertura, troca segura de sessão](213-commandcode-elenco-retomar-modelo-e-identidade.md) | P1 | L | — | IN PROGRESS |
| 214 | [Zaplaud: Command Code com todos os modelos, retomada, conversa nova e motivos de recusa](214-zaplaud-commandcode-seletor-retomar-e-motivos.md) | P1 | L | contrato do 213 | IN PROGRESS |
| 215 | [Web: Command Code com retomada, ZDR, personagem, modelo e textos certos](215-web-commandcode-retomar-zdr-e-textos.md) | P1 | M | contrato do 213 | IN PROGRESS |
| 216 | [Command Code: verificação do contrato com o CLI instalado](216-commandcode-contrato-com-o-cli-instalado.md) | P1 | M | — | IN PROGRESS |
| 217 | [Command Code: perguntas pelo app, texto ao vivo, subagentes e bate-papo paralelo](217-commandcode-perguntas-texto-ao-vivo-subagentes-e-paralelo.md) | P2 | L | 211, 212 | TODO |
| 218 | [Web e Zaplaud: bate-papo paralelo e parada imediata no Command Code](218-clientes-commandcode-paralelo-e-parada.md) | P2 | M | 214, 215, 217, 219 | TODO |
| 219 | [Command Code: parar na hora com um Esc enviado pelo próprio mod](219-commandcode-parada-imediata-pelo-mod.md) | P2 | S | 211 | TODO |

Status values: TODO | IN PROGRESS | DONE | BLOCKED (with one-line reason) | REJECTED (with one-line rationale)

## Dependências e gates abertos

- 006 → 086 (READMEs compartilhados; sem edições paralelas). Só Markdown; não autorizam release, deploy nem inferência real.
- 156–169 não mesclados (registro de 2026-11-26). Ordem de merge: `advisor/164-…` (leva 161, 162, 157, 160, 164 e o 163 sem a emenda), `advisor/163-…` (emenda), `advisor/159-…` (leva 158), `advisor/165-…` (leva 166), depois 156, 167, 168, 169. Único conflito de código visto: `server/http/app.ts` (manter os dois `import`). O 160 só vale a partir do segundo reinício depois de publicado. Branches removidos; commits só pelos hashes da tabela, sem ref (risco de `git gc`): recriar as refs antes de mesclar.
- 201 e 200: passos restantes exigem autorização. 202 depende de emulador autorizado.
- Resiliência de rede (auditoria 2026-12-24, base `e5dc8fad`): ordem `203 → (204, 205) → 206 → (207, 208, 209) → 210`. Todos os 19 achados e 4 direções cobertos.
- Command Code (auditoria 2026-12-24, base `d161ac37`): 211, 212, 213, 214, 215 e 216 em paralelo, separados por arquivo; depois 217 e 219 (mesmo executor, mesmo mod); por fim 218. Rejeitados: ACP agora (perde o tmux, exige serviço próprio; reavaliar se a API de mods quebrar a cada versão); catálogo de comandos `/` (a API só lista os dos mods); uso do plano (exigiria a credencial do `cmd`).
- Backlog sem plano (Command Code; lançamento comercial: backup, licenças e atribuições, LGPD, marca, HTTP no Zaplaud, versão mínima de cliente): seção "Achados anotados para depois" nas notas.
