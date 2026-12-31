# Novidades

O que entrou em cada versão do Habblaud. Cada versão tem a sua seção aqui, e o texto dela vira as notas da
[release no GitHub](https://github.com/marmottajr/habblaud/releases) (`npm run release`), que o Habblaud abre em
**Configurações › Sobre › Ver o que mudou**.

O formato segue o [Keep a Changelog](https://keepachangelog.com/pt-BR/1.1.0/), e os números seguem o
[versionamento semântico](https://semver.org/lang/pt-BR/): correção sobe o último número (0.2.**1**), novidade sobe o
do meio (0.**3**.0).

## [Não lançado]

### Alterado

- **Zaplaud:** o aplicativo passa a ter repositório próprio, [andersonrfsilva/zaplaud](https://github.com/andersonrfsilva/zaplaud).

### Corrigido

- **Zaplaud 1.18.32 — configurações redesenhadas:** ajustes separados em categorias, em duas colunas no desktop e no tablet e em telas próprias no celular.
- **Zaplaud 1.18.31 — Android:** o anexo escolhido não se perde quando o sistema recria a tela com o seletor aberto.
- **Zaplaud no Linux:** anexar arquivo abre o seletor em vez de «Erro no Zaplaud Kotlin».

### Adicionado

- **Command Code — uso do plano:** o uso de 5 horas e semanal e o saldo de créditos do mês, com a data de renovação,
  aparecem no escritório e no Zaplaud, consultados a cada 5 min com o login do `cmd`. `HABBLAUD_COMMANDCODE_USAGE=0`
  desliga.
- **Zaplaud 1.18.30 — atualização pelo app no Linux e no macOS:** o desktop procura a versão nova ao abrir e a cada
  6 horas, baixa e confere a assinatura do pacote; «Reiniciar e atualizar» troca a versão e reabre o app. No Linux, uma
  versão que não abre dá lugar à anterior sozinha. O computador precisa receber a 1.18.30 à mão uma vez.
- **Zaplaud 1.18.29 — atualização pelo app (Android):** o aplicativo procura a versão nova, baixa, confere o arquivo e abre
  o instalador do Android, que ainda pede a sua confirmação. Configurações ganhou «Procurar atualização».
- **Zaplaud 1.18.28 — ferramentas e pensamentos:** cada ferramenta é uma linha com o estado (concluída, falhou ou sem
  resultado) que abre no toque, com entrada e resultado em caixas para copiar; o grupo fechado conta as falhas. Pensamentos
  e comentários do advisor aparecem formatados e separados por um traço.
- **Zaplaud 1.18.27 — avisos do omp:** avisos e blocos recolhíveis das respostas do omp aparecem formatados, em vez das marcas
  `:::`; a leitura em voz alta e a busca também ignoram as marcas.
- **Página web e Entregas:** avisos e blocos recolhíveis das respostas do omp aparecem formatados; manchetes e avisos não
  trazem mais as marcas `:::`.
- **Command Code — controles (web, Android, iPad e desktop):** «Nova conversa» no mesmo personagem, retomar conversas
  encerradas, escolher o modelo ao abrir e bate-papo paralelo, respondido com um trecho recente da conversa e sem
  ferramentas. Nas sessões abertas pelo Habblaud, parar interrompe o agente na hora.
- **Command Code — acompanhamento:** perguntas do agente chegam ao escritório e ao Zaplaud; a resposta aparece enquanto é
  escrita; subagentes e lista de tarefas ficam visíveis.
- **Command Code mais perto do omp:** o agente entrega arquivos e imagens pelo Zaplaud, segue as instruções do personagem e
  aceita skills (`/` no Zaplaud); entrar no modo plano e aprovar o plano são perguntas no app, com o plano inteiro na
  conversa; o contexto aparece desde o primeiro turno; a compactação aparece na conversa; turno que falhou ou foi
  interrompido não entra em Entregas.
- **Command Code — alertas de segurança:** o pedido que só aparecia no terminal agora chega como pergunta ao escritório e ao
  Zaplaud, com o comando na conversa. Dá para aprovar, recusar ou recusar dizendo o que fazer.
- **Command Code com a mesma caixa de texto do omp:** «Acrescentar agora» entra na próxima etapa sem parar o turno, «Mudar direção»
  interrompe e envia, e `/` oferece comandos (`/model`, `/effort`, `/compact`, `/rename`…) além das skills.
- **Command Code — sugestões da próxima mensagem:** até 3 opções depois de cada resposta, geradas pelo Qwen3.7-Flash com retenção
  zero. Param sozinhas se o modelo passar de US$ 0,03 / 0,13 por 1M tokens, perder a retenção zero ou sair do catálogo; no
  máximo 500 por dia. Dá para desligar em Configurações.
- **Command Code na web:** retenção zero (ZDR) nas Configurações e escolha de personagem ao abrir um agente.
- **Command Code:** `npm run commandcode:contract` confere se o `cmd` instalado ainda oferece o que o mod usa.
- **Command Code — correções:** a sessão volta sozinha depois de queda ou reinício do servidor, sem perder a lista de
  modelos; comandos que falham aparecem como falha; erros do CLI não aparecem mais como mensagem sua; turno com erro ou
  interrompido não avisa «concluiu»; `/compact` longo não trava as mensagens; troca de modelo que não pegou é recusada;
  «Continuar» reabre no Command Code quando a conversa era dele, no último modelo usado.
- **Zaplaud:** o seletor do Command Code mostra também os modelos Claude e GPT, e as recusas dizem o motivo.

- **Zaplaud no iPad/Mac — contagem no ícone:** avisos chegados com o app em segundo plano aparecem como número no ícone e zeram ao voltar ao app; no Mac, o ícone também pula no Dock até o app ser ativado.
- **Zaplaud 1.18.16 — subagentes que já terminaram (omp):** a seção «Contexto dos subagentes» também lista, como «terminou», os subagentes que a sessão já chamou, com o contexto final e o modelo de cada um; vale também para sessões encerradas. O resumo da sessão (`GET /api/sessions/:conta/:id/summary`) passa a trazer `sessionId` e `subagents`.
- **Zaplaud 1.18.15 — contexto dos subagentes:** as informações da sessão principal mostram o contexto usado por cada subagente e advisor em atividade, com a barra de ocupação quando a janela do modelo é conhecida.
- **Zaplaud 1.18.11 — Live em lugar barulhento:** enquanto o Live ouve, o botão **Enviar agora** encerra a fala e envia o que foi captado, sem esperar o silêncio.
- **Zaplaud 1.18.11 — Anotações sincronizadas:** criar, editar ou apagar uma anotação atualiza a tela de Anotações aberta nos outros aparelhos, sem reabrir.
- **Zaplaud 1.18.11 no desktop e no iPad/Mac:** os avisos de permissão e de resposta pronta voltam a funcionar ao reabrir o app, sem precisar religar a opção.
- **Zaplaud no iPad com teclado e no Mac:** Return envia a mensagem e Shift+Return quebra a linha; colar texto com quebra de linha não envia. Menus com ⌘+ e ⌘− para o tamanho da fonte e os atalhos do desktop.
- **Zaplaud 1.18.10 no desktop — teclas de atalho da conversa** (Cmd no Mac): **Ctrl+Shift+E** documenta para encerrar (omp), **Ctrl+Shift+D** dispensa o contato e **Ctrl+Shift+N** abre nova sessão (omp e ZeroClaw). Fazem o mesmo que os itens do menu ⋮, com as mesmas confirmações.
- **Zaplaud 1.18.9 — presets de papéis:** em Configurações, abaixo dos papéis do omp, aplique um preset (troca todos os papéis e o raciocínio padrão, como o `/preset`), salve os papéis atuais com um nome ou apague um preset. O preset em uso aparece marcado.
- **Zaplaud 1.18.8:** Configurações listam os 16 papéis do omp (smol, slow, vision, commit, memory, widget, image, web, speech, dictation e judge, além dos que já existiam).
- **Zaplaud 1.18.6 no desktop:** o bate-papo paralelo fica num painel fixo à direita da conversa; **Ctrl+J** (Cmd+J no Mac) abre e fecha. Com a janela abaixo de 1000 dp, abre como folha.
- **Zaplaud 1.18.0 — Anotações:** em Sessões › ⋮ › **Anotações**, digite ou dite notas pelo microfone e ouça cada uma com a voz e a velocidade do Live. As notas ficam no servidor e aparecem em todos os aparelhos. Também é possível editar, copiar e excluir. No iPad, só por texto.
- **Zaplaud:** a cota semanal fica num rodapé fixo da lista de sessões, e os botões de novo agente aparecem acima dele. A última sessão rola até ficar visível.
- **Zaplaud 1.18.1:** um botão de **Anotações** fica ao lado dos botões de nova sessão na lista.
- **Zaplaud 1.18.3:** segure o botão de Anotações na lista de sessões para ditar uma nota sem sair da tela. A gravação para no silêncio ou ao tocar de novo no botão, e a nota é salva sozinha.
- **Zaplaud 1.18.2:** ao ditar uma anotação, o texto aparece enquanto você fala. A nota é salva sozinha quando você para de falar ou toca em parar, que agora transcreve o que foi gravado em vez de descartar.
- **Zaplaud Live:** a voz começa enquanto o agente ainda escreve a resposta, também quando você abre a conversa no meio do turno. Trocar de conversa mantém a ligação, e o avatar mostra se a sessão está ouvindo, falando ou pausada.
- **Zaplaud Live no desktop:** clique no microfone ao lado de Enviar em uma conversa livre. Mude de janela sem interromper a ligação; sair da conversa encerra a captura. Voz, velocidade e pausa antes de enviar ficam em Configurações.

- **Zaplaud 1.17.0 no Android:** ajuste o silêncio antes de enviar de 1 a 5 segundos em Configurações › Voz do Zaplaud Live. O padrão é 3 segundos. O Live não envia mais a mensagem só porque a gravação chegou a 20 segundos.
- **Zaplaud 1.16.0 no Android:** o Live mostra uma transcrição provisória durante a fala e aguarda dois segundos de silêncio antes de enviar. Respostas longas podem começar a tocar antes do primeiro ponto.
- **Zaplaud 1.15.0 no Android:** em Configurações › Voz do Zaplaud Live, selecione Faber (Piper) para ouvir a prévia ou salvar a voz como padrão ou por personagem. As escolhas anteriores continuam valendo.
- **Zaplaud 1.14.0 no Android:** em Configurações › Live, ouça Dora, Alex ou Santa e escolha a voz padrão, a velocidade e uma voz própria para cada personagem do servidor. A prévia fica desativada durante ligações. As escolhas ficam no aparelho e valem a partir da próxima pergunta.
- **Zaplaud 1.13.0 no Android:** o Live continua ouvindo e enviando sua voz transcrita à conversa original mesmo em outra tela, em outro aplicativo ou com a tela bloqueada. Permita microfone e notificações. Toque na notificação para voltar à conversa ou use os controles para pausar, retomar ou encerrar a ligação.
- **Live no Android:** uma onda sonora substitui o campo de mensagem e acompanha sua voz e a do agente. Toque no microfone para descartar a gravação em curso e pausar; toque novamente para retomar. Pule a leitura da resposta ou use o botão vermelho para voltar ao teclado. A leitura ignora as marcas de formatação sem alterar o histórico.
- **Leitura no Live:** frases curtas são lidas juntas e o próximo trecho é preparado durante a fala para reduzir as pausas entre frases.
- **Zaplaud 1.12.1 no Android:** com o agente ocioso e a mensagem vazia, mantenha **Enviar** pressionado para iniciar o Live e permita o microfone. Ao fazer uma pausa, sua fala é transcrita no servidor e enviada ao agente sem confirmação. O microfone fica desligado durante a resposta. Saia do Live para voltar ao texto. Requer servidor com voz habilitada.
- **Zaplaud desktop experimental:** volta a compartilhar a interface Kotlin com Android e iPad. Usa dados e sessão separados do cliente Rust, que continua disponível.
- **Zaplaud Kotlin no desktop:** erros da janela têm texto com quebra de linha, rolagem e diagnóstico copiável, sem incluir a mensagem bruta da exceção.
- **Leitura no desktop Kotlin:** mensagens e títulos de conversas lidas usam Noto Sans Light quando disponível. Trechos destacados e conversas não lidas permanecem em negrito.
- **Zaplaud no desktop:** o cursor da mensagem fica visível sem piscar após cinco segundos de inatividade. A lista mostra agentes em atividade com um ponto fixo e tempo em minutos. Cronômetros e animações de atividade pausam quando a janela perde o foco.
- **Zaplaud no desktop:** desenhos SVG e diagramas Mermaid agora exibem os rótulos de texto junto com as formas.
- **Zaplaud no Linux:** a caixa de mensagem volta a aceitar letras digitadas com acento, como «á» e «ã», na versão nativa.
- **Zaplaud no desktop:** o botão direito abre o menu da sessão sem entrar na conversa. No Linux, abrir um download ou sua pasta não fecha mais o aplicativo.
- **Zaplaud no desktop:** links da conversa, arquivos e entregas abrem imagens, texto, PDFs e vídeos sem salvar em Downloads. Use **Baixar** para guardar uma cópia. PDFs usam Poppler e vídeos usam FFmpeg, FFprobe e FFplay instalados no sistema.
- **Zaplaud 1.18.12:** depois do shake, a divisão do contexto (ferramentas, raciocínio, mensagens) mostra o que o modelo de fato lê, sem os resultados já tirados pelo `/shake`.
- **Zaplaud 1.18.12:** a marca da cota semanal soma ao uso atual o ritmo das últimas 24 horas até a renovação, em vez da média desde o início da semana; um pico no começo da semana não empurra mais a marca para o fim. Enquanto o servidor ainda não tem 24 horas de leituras da janela, vale a média desde o início, contando no mínimo um dia. No desktop, arquivos `.md` e `.markdown` abrem com títulos, listas, tabelas e código formatados.
- **Zaplaud no Android:** links, arquivos e entregas abrem imagens, texto, Markdown formatado, PDFs e vídeos compatíveis no próprio aplicativo. Toque em **Baixar** se quiser guardar uma cópia.

- **Zaplaud com OMP:** digite `/` no início da mensagem para escolher um comando. O app sugere argumentos
  e explica as opções. Confira o comando antes de enviar. «Entregue» confirma o recebimento pelo terminal,
  não a conclusão do comando.
- **Zaplaud:** a aba «Favoritas», ao lado de «Recentes», reúne as conversas marcadas com estrela.
  A busca e o filtro por servidor também funcionam nessa aba.
- **Zaplaud com OMP:** digite `/` na mensagem para ver skills favoritas e recentes. Digite mais para filtrar.
  Toque numa sugestão ou use as setas e Enter para selecioná-la sem enviar. Combine várias skills na mesma
  mensagem ou remova uma pelo ×. Esc fecha as sugestões sem apagar o rascunho.
- **Command Code:** a lista de modelos no Habblaud e no Zaplaud marca como «não-ZDR» apenas os modelos que o catálogo
  identifica como incompatíveis com retenção zero. Sem informação do catálogo, o modelo fica sem marca.
- **Zaplaud (Android, iPad e desktop):** toque em «Sugestões» para ler cada opção por inteiro em uma linha própria.
  Escolher uma opção preenche o rascunho sem enviar.
- **Zaplaud (Android, iPad e desktop):** «Documentar para encerrar», no menu da conversa OMP, pede ao agente que
  documente o trabalho, faça commit e push, publique a release quando couber e limpe os temporários.
  A sessão fica aberta para você revisar o resultado e encerrá-la manualmente.
- **Histórico:** botão para copiar o comando que retoma a sessão do Claude Code ou do Codex no terminal.
- **Avisos de limite de uso:** o escritório avisa uma vez por ciclo quando uma janela de uso passa de 80% e de 95%.
  Desliga em **Configurações**.
- **Títulos das salas:** com `HABBLAUD_ROOM_TITLES=1`, a sala mostra o título da sessão; o apelido dado à sala
  continua valendo mais. Desligado por padrão.
- **Logo da empresa:** `logo.png` (e opcionalmente `signage.png`) na pasta `brand/` dos dados do Habblaud trocam a
  marca da página e o favicon; sem eles, fica a marca padrão.
- **Placa da sala:** a faixa da placa mostra o estado da sala, e a sala fica a meia-luz quando ninguém trabalha.

### Alterado

- **Zaplaud 1.18.26 — modelo das sugestões:** escolha em Configurações entre os modelos com retenção zero do Command Code, com preço e custo máximo por 1.000 sugestões. O preço visto na escolha vira o limite: se subir, as sugestões param até você aceitar o novo.
- **Zaplaud 1.18.26 no Android — teclado:** abrir o teclado não empurra mais a conversa para fora da tela nem deixa um vão acima dele.
- **Zaplaud 1.18.25 — Command Code:** sugestões da próxima mensagem e o interruptor delas em Configurações.
- **Zaplaud 1.18.24 — Command Code:** a caixa de texto é a mesma do omp: contexto em volta do clipe (segure para compactar), segurar Enviar para o agente, comandos `/` e os três modos de envio.
- **Zaplaud 1.18.23 — Command Code:** skills, «Documentar para encerrar», fila de mensagens informada pela sessão (sobrevive a reabrir o app), atalho de nova sessão, identificação na lista e raciocínio «Padrão do modelo».
- **Zaplaud 1.18.22 — Command Code:** todos os modelos no seletor, retomada, «Nova sessão», bate-papo paralelo, «Parar agente» na hora e motivo das recusas.
- **Zaplaud 1.18.21 — resiliência em internet lenta/instável:** pool SSE isolado do HTTP geral, watchdog de inatividade, `retryOnConnectionFailure` com HTTP/2 ping, jitter e reset de backoff ao receber dados, estado visual "Reconectando" com toque para reconectar, monitor nativo de rede (`ConnectivityManager`/`NWPathMonitor`), cache offline da lista de sessões, compositor e ask cards estáveis durante oscilações, idempotência opcional (`clientRequestId`) em mensagens e aprovações, diagnóstico local sanitizado em Configurações e crash report de 40 frames (com `ultimo-erro.txt` no Android). No servidor: `PRESENCE_MS` de 30 s renovado em `ack()`, graça `offline` em permissões, `keepAliveTimeout` de 65 s, TCP keepalive em SSE, coalescência de backpressure, deduplicação de `readerSnapshot`, throttle respeitado em `Hub.current()` e carregamento assíncrono do transcript sem reset na troca de título OMP.
- **Zaplaud 1.18.20 — lista de sessões:** o horário da última interação passou para o fim da linha do avatar; a primeira linha fica toda para o título.
- **Zaplaud 1.18.19 — lista de sessões:** enquanto o agente trabalha, o tempo aparece só na linha de estado; o horário da última interação no canto volta quando ele para.
- **Zaplaud no macOS:** ⌘W e o botão vermelho escondem a janela sem encerrar o app; clique no ícone do Dock ou em "Abrir" na barra de menus para voltar à conversa como estava. ⌘Q encerra.
- **Zaplaud:** ao abrir ou retomar uma conversa, o aviso de progresso flutua sobre a tela sem deslocar
  as mensagens. Depois da confirmação de sucesso, desaparece em 1,5 segundo.
- **Zaplaud com OMP:** toque na seta para enviar ou, quando aparecer o quadrado vermelho, segure para parar
  o agente. Toque no clipe para anexar ou segure para conferir o uso do contexto em percentual e tokens
  antes de confirmar o shake.
- **Zaplaud (Android, iPad e desktop):** ao abrir ou continuar uma sessão, o app escolhe o primeiro contato
  livre sem mostrar a lista. Na retomada, dá preferência ao contato original. Se ninguém estiver livre,
  o servidor sorteia um novo contato.
- **Zaplaud (Android, iPad e desktop):** enquanto uma pergunta do OMP aguarda resposta, o botão «Responder»
  aparece no fim da conversa e rola com as mensagens.
- **Terminal interativo:** colagens grandes vão em partes, falhas de envio aparecem no terminal e a janela se
  recupera quando o servidor reinicia. F6 sai do terminal sem capturar o Esc.
- **Zaplaud (Android, iPad e desktop):** no menu da conversa, «Arquivos» abre direto as entregas daquela sessão
  (também em subagente: no Codex, as do próprio subagente; no OMP e no Claude, as da sessão a que ele pertence), com
  legenda, hora e manchete de cada entrega.
  A árvore da pasta de trabalho abre pelo «Arquivos» do menu da lista, sem depender da conversa selecionada.
- **Zaplaud (Android, iPad e desktop):** a lista de downloads ficou mais compacta: o mais novo em cima, uma linha
  por arquivo com ícone de estado, progresso com percentual, cancelar, «Abrir» e «Mostrar na pasta» (desktop) na
  mesma linha, erro em vermelho, contador no título e «Limpar concluídos». Os downloads continuam ao fechar a
  janela, o mesmo arquivo não baixa duas vezes, a linha mostra o nome com que foi salvo e, depois de salvo, oferece
  «Abrir» e «Baixar novamente»; a falha tem «Tentar de novo» e mostra o motivo dado pelo servidor.
- **Zaplaud (Android, iPad e desktop):** «Atualizar» mantém a lista visível e avisa se a atualização falhar; a árvore
  ganhou «Atualizar». Link para arquivo na conversa baixa com o andamento à vista, sem abrir a árvore.
- **Zaplaud (iPad):** a ação de abrir um download aparece como «Compartilhar…».

### Corrigido

- **Zaplaud — bate-papo paralelo:** no Mac, no iPad com teclado e no desktop, Enter envia a pergunta e Shift+Enter quebra a linha,
  como no campo de mensagem.
- **Desempenho do servidor (omp):** corrigido o loop que relia sincronamente arquivos inteiros de subagentes `omp` já encerrados a cada ciclo quando o agente principal continuava enviando heartbeat (consumo de 100% de CPU e lentidão em `/api/health`). O `LivenessCache` dos subagentes agora fica separado do cache dos principais, o `fs.watch` em pastas de projeto não dispara varredura completa do histórico a cada escrita, a leitura inicial de sessões grandes do `omp` usa `seekTail` com prefixo assíncrono, trocas apenas do slot de título na linha 1 atualizam sem reler o corpo, e o `codex-bridge` não reporta mais o `403` do spawn desligado como recusa geral quando o elenco responde normalmente.
- **Zaplaud — copiar e colar:** no Mac, ⌘V funciona ao voltar para um campo vazio, ⌘A seleciona tudo mesmo com um trecho já
  selecionado, e ⌘C copia a seleção mais recente. Em todos os aparelhos, o texto colado ao reabrir a conversa ou logo após
  um envio não some mais, um texto acima do limite mostra um aviso em vez de ser ignorado, dá para selecionar o texto de
  uma resposta recolhida, e «Copiar» não entra mais no texto selecionado.
- **Zaplaud no iPad/Mac — notificações recusadas:** quando o sistema recusa as notificações (ex.: desligadas nos Ajustes), Configurações avisa e mostra a opção desligada, em vez de parecer ligada sem nunca avisar.
- **Zaplaud 1.18.18 no Android:** na lista de sessões, «Trabalhando» mostra um indicador fixo e só atualiza o tempo a cada minuto, como no desktop. Dentro da conversa, o cronômetro continua em segundos.
- **Zaplaud 1.18.17 — tabela com separador errado:** quando o modelo escreve a linha `|---|` com mais ou menos colunas que o cabeçalho (ex.: 9 títulos e 10 `---`), a tabela é desenhada em vez de aparecer como texto corrido. Vale na conversa, na busca e no bate-papo paralelo.
- **Zaplaud iPad no Mac:** ⌘C e ⌘V funcionam no campo de mensagem, que passa a usar o campo de texto do sistema.
- **Zaplaud iPad no Mac (em conferência):** os dados do app ficam legíveis enquanto a tela está bloqueada, para tentar evitar o «Não foi possível acessar o armazenamento seguro» e o app parado ao voltar do sleep; ⌘C e Editar › Copiar passam a copiar o texto selecionado nas mensagens. Return no campo de mensagem e clique direito ainda não foram conferidos.
- **Zaplaud:** menus suspensos têm altura máxima e rolam, como proteção contra um fechamento do app no Mac cuja origem não foi confirmada.
- **Zaplaud 1.18.15:** com a fonte aumentada, o nome e a atividade dos subagentes sob o agente principal não ficam mais cortados.
- **Zaplaud 1.18.14 — divisão do contexto:** cada parte tem uma cor própria e bem diferente das outras (sistema cinza, prompts azul, respostas verde, raciocínio roxo, ferramentas laranja); ferramentas e raciocínio não usam mais as cores de erro e de alerta.
- **Zaplaud iPad no Mac (sem assinatura de time):** o login volta a ficar salvo ao fechar e reabrir o app.
- **Zaplaud com OMP:** a divisão do contexto usa a medida do sistema feita pelo omp (prompt, ferramentas, instruções e skills) e reparte o restante do total real entre as mensagens. O que a estimativa por caracteres não alcançava deixa de aparecer como «sistema», e o resumo e os quadros do snapcompact contam como «sistema», não como ferramentas.
- Deploy no homex não deixa mais o Habblaud fora do ar quando é chamado de um shell com umask 077: o snapshot sai legível pelo contêiner.
- Mudança de configuração do omp pedida pelo agente não trava mais o turno quando o cartão de aprovação expira no Zaplaud: a mudança é recusada e o agente pode pedir de novo.
- Zaplaud Android: iniciar o Live com notificações ou microfone bloqueados no meio do caminho não fecha mais o app.
- **Zaplaud 1.18.5:** tabela escrita logo abaixo de um título, sem linha em branco, aparece como tabela, e não como texto corrido.
- **Zaplaud 1.18.8 no desktop:** o bate-papo paralelo deixou de usar os botões que derrubaram o app com "O Zaplaud encontrou um erro".
- **Zaplaud 1.18.4:** tabelas cabem na tela do celular. Cada coluna fica com a largura do seu conteúdo e o texto quebra em várias linhas, em vez de colunas iguais que escondiam as últimas fora da tela. Só tabelas que não cabem mesmo rolam para o lado. Links clicáveis aparecem em azul sublinhado, como no navegador, e não mais em negrito na cor do texto.
- **Zaplaud Live:** um turno que termina sem texto volta a ouvir em vez de esperar cinco minutos e desligar. Um pedido de permissão ou uma pergunta do agente pausa a escuta até ser respondido. A pausa manual não encerra mais a ligação. Depois de uma queda de conexão, o Live só volta a ouvir quando a conversa estiver sincronizada. Uma fala muito longa é enviada até o limite, com aviso.
- **Zaplaud Live:** trechos de senhas e chaves não aparecem nem são falados antes de a máscara reconhecê-los. Envios lentos de áudio não ocupam a voz de outros pedidos, e uma síntese travada reinicia o serviço de voz.
- **Implantação:** o deploy e o rollback verificam a tag, atualizam o serviço de voz para o código publicado e conferem a síntese antes de concluir. A instalação das dependências de voz usa versões com hash e guarda a anterior para rollback.
- **Zaplaud no Android:** downloads continuam ao sair do app, apagar a tela ou girar o aparelho. No Android 8 e 9, o download escolhido começa depois que você concede a permissão. Prévias temporárias antigas são apagadas ao abrir o app.
- **Zaplaud no desktop:** só uma janela por perfil (a segunda avisa que o Zaplaud já está aberto). Downloads funcionam em pendrives FAT/exFAT. O vídeo mantém o último quadro e a posição ao terminar. No Linux, até três avisos ficam abertos ao mesmo tempo, com prioridade para pedidos de permissão.
- **Servidor:** a busca de sessões para quando o app desiste e recusa filas longas. A procura de sessões do Command Code e do Codex não trava mais o servidor.
- **Zaplaud Nativo no macOS:** maximizar (tela cheia) não trava mais a janela, o login fica no Chaveiro ao reabrir, os downloads vão para a pasta Downloads e o Live pode pedir acesso ao microfone. Parado, o app acorda o processador cerca de 45 vezes por segundo em vez de 170.
- **Zaplaud desktop e Android:** imagens e diagramas grandes da conversa ocupam menos memória; a imagem ampliada continua na resolução original. Fechar uma conversa solta o histórico dela, e o Live pausado no desktop não fica mais acordando o processador.

- **Zaplaud com OMP:** imagens incorporadas aparecem na conversa sem precisar expandir o resumo.
  No desktop, imagens grandes não aparecem mais como blocos de texto em base64.
- **Zaplaud desktop:** o título de Tarefas e o botão de fechar ficam no topo do painel de subagentes,
  inclusive em janelas estreitas.
- **Zaplaud (Android e iPad):** o menu da conversa e seus submenus abrem no topo. «Modelo» e «Dispensar
  contato» ficam visíveis, mas desativados, enquanto aguardam os dados do servidor.
- **Zaplaud desktop:** o menu da conversa exibe os nomes completos das ações mesmo na largura mínima.
- **Zaplaud (Android e iPad):** «Arquivos» na lista respeita o filtro de servidor. Em «Todos», é possível
  dispensar um contato pelo menu da lista sem abrir a conversa. O menu da conversa mostra as preferências
  salvas de visualização e envio, e o chat avisa quando não há confirmação do envio de «Documentar para encerrar».

- **OMP:** os modelos descobertos após a abertura da sessão e seus preços aparecem no Zaplaud no próximo
  batimento, sem precisar reabrir a conversa.
- **OMP:** a recusa do provedor (por exemplo, a salvaguarda cyber do Claude) aparece no terminal e no Zaplaud como
  linha de erro com o motivo, e encerra o turno; antes, nada aparecia e a sessão seguia como «trabalhando».
- **Entregas:** a lista da sessão vem do servidor já filtrada (`/api/deliveries?account=&session=`) e não fica vazia
  quando outras conversas ocupam o limite das entregas recentes; anexos de uma listagem continuam abrindo depois de
  outras; anexo atualizado ou removido recarrega a lista e avisa.
- **Entregas:** respostas em vários blocos de texto e respostas curtas que trazem anexo viram entrega; pedidos com
  erro ou interrompidos no OMP não viram; vale a última legenda de um arquivo repetido; link relativo ao projeto
  (também com espaço no nome) vira anexo quando o arquivo existe.
- **Arquivos:** arquivo trocado no disco não volta com o conteúdo antigo; nomes com espaço, acento, aspas e
  parênteses baixam com o nome certo; atalhos para pastas ocultas não aparecem mais na lista; id de anexo
  malformado dá erro 400 em vez de 500.
- **Zaplaud (Android 8/9):** o download escolhido continua depois de conceder a permissão de armazenamento, e há
  orientação quando ela é negada.
- **Zaplaud (Android, iPad e desktop):** imagem local que não abre oferece «Baixar original»; os botões de download
  citam o nome do arquivo para leitores de tela.
- **Zaplaud (desktop):** cancelar não marca mais como cancelado um arquivo já salvo; links com `%` no nome do arquivo
  e caminhos do Windows abrem o arquivo certo; arrastar um arquivo com Arquivos ou Entregas abertos não o anexa ao
  rascunho; falha ao abrir ou mostrar na pasta aparece na linha do download; a árvore não rouba o foco dos botões.
- **Zaplaud (Android, iPad e desktop):** «Novo contato» do Command Code permite escolher um avatar do elenco. Sem personagem livre, a conversa abre direto.
- **Personagens:** a aparência fica com a sessão ao retomar ou depois de `/clear`. O tipo da chamada do subagente vira
  o nome do personagem quando não há personagem escolhido.
- **Shells:** servidores de desenvolvimento e watchers em segundo plano não deixam o agente esperando.
- **Responder pelo escritório:** o pedido espera quem abre o escritório depois; a gaveta diz quando a pergunta só
  se responde no terminal.
- **Contas:** a conta única do Claude Code se chama «Claude Code». O resumo do `docker:up` mostra o nome da conta.
- **Gaveta:** as estatísticas mostram as compactações.
- **Interface:** cor malformada não vira NaN; o filtro por conta do feed e outros textos que escapavam da tradução
  agora são traduzidos; os botões de som e a seção «Controles» da Ajuda ficaram alinhados.
- **`codex:install`:** no Windows, recusa caminhos do hook ou do Node com `$`, crase ou `%`.
- **Codex — subagentes:** a história herdada do pai não vira título, número nem atividade do filho. O filho entra
  com a tarefa dada pelo pai e conta uma vez só. Netos aparecem na barra lateral e na gaveta. Um subagente mostra
  um «Concluiu» só, inclusive no feed, e o interrompido pelo Codex não diz «por você».
- **Codex — turnos:** o turno que termina com erro mostra um «Concluiu» com o erro. O comando encerrado pelo Codex
  depois do fim do turno não vira erro. A última resposta de um subagente não se perde quando ele solta a trava.
- **Codex — textos:** mensagens cifradas do multiagente não aparecem na tela. O `send_message` diz para quem vai a
  mensagem. O balão de aprovação diz se o pedido é um comando, uma edição ou uma permissão. O título segue o nome
  dado à conversa (`/rename`).
- **Codex — terminal e histórico:** o terminal mostra comandos em andamento e os de rollouts migrados. A lista de
  conversas filtra subagentes antes do limite e ordena pelo horário das linhas, não pelo do arquivo.
- **Codex — uso:** o cartão mostra só as janelas do plano, com «—» na que já reiniciou, e aceita os formatos
  antigos de `rate_limits`. A conta sem sessão aberta relê o uso a cada minuto e fica com a leitura mais nova.
- **Codex — instalação:** `codex:install` tira cópias repetidas sem deslocar hooks de outros apps. No Windows, o
  hook vira `node "<caminho>"`, que roda no PowerShell e no cmd. Rode `npm run codex:install` de novo nas contas.
- **Docker:** `docker:up` monta o índice das sessões do Codex, pula pastas sem `sessions/` e respeita
  `HABBLAUD_CODEX=0` no `.env`.
- **Codex:** leituras, listagens e buscas que o Codex reconhece após executar um comando atualizam a atividade original.
- **Salas:** caminhos estendidos do Windows, letras de drive minúsculas e URLs `file://` não criam salas duplicadas.
  O elenco mantém o histórico dessas salas.
- **Claude Code:** a contagem de compactações inclui o trecho anterior de transcripts longos.
- **Idiomas:** contagens regressivas e durações em dias usam o idioma ativo.
- **Codex:** o cartão desativa as decisões quando o prazo do hook termina. Entre dois rollouts da mesma sessão,
  o escritório prefere o da última linha mais recente. Subagentes retomam a atividade sem entregar antes da hora.
- **Claude Code:** «Assumir» abre uma nova sessão quando não há conversa para retomar. Membros de equipe
  aparecem no escritório e ficam ociosos entre tarefas.
- **Entregas:** substituir um arquivo no cache não conta os bytes duas vezes.
- **Claude Code:** sessões órfãs não voltam quando o sistema reaproveita seu PID. Subagentes retomados voltam a trabalhar
  no escritório. O fim do turno fecha tarefas em andamento, exceto quando o app aguarda uma resposta.
- **Worktrees:** o escritório acompanha o transcript movido e leva o agente e seus subagentes para a nova sala.
- **Codex:** sessões vivas não somem só porque a trava é antiga. O escritório consulta a trava sem adquiri-la e
  reconstrói o estado do turno ao abrir rollouts longos.
- **Segurança:** o servidor rejeita portas fora de `1–65535` no cabeçalho `Host`. O escritório mascara segredos
  conhecidos antes de encurtar as prévias.
- **Codex:** o hook verifica a identidade do Habblaud antes de aceitar decisões de aprovação. No Docker, chamadas
  do hook pelo gateway exigem a chave privada montada por `npm run docker:up`. Atualize o hook com
  `npm run codex:install` nas contas usadas.
- **Entregas (web, Zaplaud Android, iPad e desktop):** arquivos citados na resposta com `~/` (pasta pessoal) e nos
  formatos texto, planilha, documento e zip (`.md`, `.txt`, `.csv`, `.log`, `.xlsx`, `.docx`, `.pptx`, `.zip`) agora
  entram como arquivos da entrega; antes só imagem, PDF, vídeo e HTML com caminho absoluto contavam. Caminhos do
  Windows citados numa resposta não viram mais arquivo falso num servidor Linux ou macOS.
- **Elenco:** um personagem com terminal tmux aberto continua ocupado mesmo quando some do escritório. A tentativa
  de chamar ou retomar com ele informa «personagem ocupado» sem fechar o terminal existente.
- **Zaplaud (Android, iPad e desktop):** «Nova conversa» no bate-papo paralelo põe o cursor direto na caixa da
  pergunta.
- **Zaplaud (Android, iPad e desktop):** ao chamar um contato (do elenco ou «Novo»), a conversa dele abre sozinha
  assim que ele entra no escritório.

### Removido

- A integração com o Antigravity CLI foi removida e não é mais suportada.
- **Zaplaud:** o bate-papo paralelo não abre mais pela puxada no fim da conversa; abre só pelo menu.
- **Zaplaud:** o desktop Compose foi removido. O cliente desktop é o Zaplaud em Rust.
  Veja o [guia de instalação e empacotamento](zaplaud-rs/packaging/README.md).
- **Elenco:** foram removidos a escolha de pasta ao chamar, as salas dos personagens, `HABBLAUD_CAST_ROOTS`
  e as rotas `GET /api/cast/dirs` e `GET /api/cast/folders`.

### Adicionado

- **Zaplaud (Android, iPad e desktop):** a busca da lista também procura nos prompts e nas respostas das conversas
  de Recentes. A sessão achada aparece com o trecho («Pedido: …» ou «Resposta: …») embaixo do título. A busca não
  diferencia maiúsculas nem acentos e não olha ferramentas nem pensamentos. O servidor ganhou a rota
  `GET /api/sessions/search?q=…[&step=N]`, com a mesma permissão do histórico.
- **Zaplaud (Android, iPad e desktop):** com o Command Code disponível no servidor, a lista de contatos ganha um
  segundo botão de novo contato, com «$», que abre um agente Command Code direto. O botão de sempre volta a ser só do
  omp e do elenco: o diálogo não lista mais «Novo Command Code».
- **Seletor de modelo (web, Zaplaud Android, iPad e desktop):** com `ARTIFICIAL_ANALYSIS_API_KEY` no servidor, cada
  modelo avaliado pelo Artificial Analysis mostra o índice de inteligência («IA 55») ao lado do preço, e a dica cita
  a fonte. O servidor consulta a lista uma vez por dia; só casa o nome exato do modelo (o índice é o do esforço
  máximo), então modelos não avaliados ficam sem número.
- **Seletor de modelo (web, Zaplaud Android, iPad e desktop):** com preços informados, dá para ordenar a lista por
  «Provedor» (como antes) ou por «Preço» (lista única, da menor para a maior soma entrada + saída; sem preço no fim). A escolha fica
  salva.
- **Seletor de modelo (web, Android, iPad e desktop):** cada modelo das sessões do omp e do Command Code mostra o
  preço em US$ por 1M tokens (entrada / saída), ou «grátis», com uma dica acima da lista. O omp usa o `cost` do seu
  catálogo, sem a tarifa fora de pico; o mod do Command Code lê o catálogo público de modelos do Command Code. Sem
  preço, só o nome aparece.
- **Zaplaud (Android, iPad e desktop):** Configurações ganhou «Retenção zero no Command Code (ZDR)». A opção fica
  gravada no servidor e vale para os agentes do Command Code que o Habblaud abrir. Vem desligada, porque modelos grátis
  não funcionam com ela; antes o auxiliar do host ligava a retenção zero sempre, e a variável de
  ambiente que a desligava no auxiliar deixou de existir.
- **Command Code (`cmd`):** sessões aparecem no escritório com terminal e histórico somente leitura. `HABBLAUD_COMMANDCODE=0` desliga a fonte.
- **Command Code (`cmd`):** com `npm run commandcode:install`, o mod do Habblaud no Command Code mostra a sessão ao
  vivo, recebe mensagens da gaveta (parado, inicia o turno; ocupado, entra como próximo pedido ou depois da etapa
  atual), troca de modelo e de raciocínio, compacta a conversa e **para depois da etapa atual**. Com
  `HABBLAUD_COMMANDCODE_PERMISSOES=1` no ambiente do `command-code`, os pedidos de permissão são respondidos pelo
  escritório. O instalador remove os hooks de shell das versões anteriores.
- **Elenco:** **Novo agente** abre o Command Code no host com `npm run codex:bridge`.
- **Zaplaud (Android, iPad e desktop):** mostra o nome Command Code e oferece «Novo Command Code» nos servidores com uma conta desse runtime.
- **Zaplaud (Android, iPad e desktop):** manda mensagens ao Command Code («Enfileirar» ou «Mudar direção»), para depois da etapa atual, troca modelo e raciocínio, compacta a conversa e mostra o uso de contexto.
- **Zaplaud (Android, iPad e desktop):** até 5 atalhos de modelo no cabeçalho das conversas do omp. Configure cada
  atalho em Configurações › Atalhos de modelo, com modelo e, se quiser, o raciocínio. Tocar troca o modelo da sessão.
  Os atalhos ficam salvos no aparelho.
- **Zaplaud (Android, iPad e desktop):** as sugestões do omp para a próxima mensagem aparecem acima da caixa de texto
  vazia. Tocar numa sugestão a coloca no rascunho sem enviar; no desktop, Tab aceita a primeira. Requer o omp do fork
  com o evento `composer_prediction` e as sugestões ligadas no omp (`composer.predictions`).
- **Zaplaud (Android, iPad e desktop):** os detalhes da sessão e do subagente mostram a seção «Uso», com tokens de
  entrada e saída, custo estimado, chamadas de ferramenta, linhas alteradas e subagentes disparados. Mostram também o
  início, a duração e a branch. O contexto aparece abreviado, por exemplo `120 k / 200 k · 60%`.
- **omp:** cada subagente informa o próprio contexto em uso. O Zaplaud mostra esse valor nos detalhes do subagente.
  As sessões do omp abertas antes da atualização passam a informar esse contexto depois de reiniciadas.
- **Zaplaud (Android, iPad e desktop):** a barra de contexto dos detalhes da sessão e do subagente aparece dividida
  em cores: Sistema, Prompts, Respostas, Raciocínio e Ferramentas. Uma legenda mostra os tokens de cada parte. A
  extensão do omp estima essas partes a partir do texto da conversa atual. Sem essa estimativa, a barra fica em uma cor.
- **Zaplaud (Android, iPad e desktop):** os detalhes de uma sessão encerrada mostram início, fim, duração, modelo,
  contexto, uso, tarefas, branch e tamanho do transcript. O servidor lê esses dados do transcript pela nova rota
  `GET /api/sessions/<conta>/<sessão>/summary`.
- **Zaplaud (Android, iPad e desktop):** retomar uma conversa não pede mais confirmação. Tocar no personagem ou em
  «Novo» já retoma a conversa na pasta dela.
- **Zaplaud e terminal web:** comentários públicos do Advisor do omp aparecem em um bloco «Advisor» recolhido.
  Abra o bloco para ler as notas sem misturá-las à resposta do agente.
- **Zaplaud (Android, iPad e desktop):** as sessões fixadas e favoritas ficam guardadas no servidor e valem em todos
  os aparelhos: fixar ou favoritar num deles aparece nos outros na hora. As marcas que cada aparelho já tinha sobem
  sozinhas e se somam. Com um servidor de versão anterior, elas continuam só no aparelho.
- **Zaplaud (Android e desktop):** o aviso de resposta só aparece quando o agente está parado e há texto final.
  Comentários intermediários, interrupções e conclusões sem texto não geram esse aviso. Pedidos de aprovação
  e perguntas têm uma preferência separada. A conversa aberta continua sem notificação.
- **Zaplaud (Android e desktop):** a lista de conversas mostra no fim a cota semanal (7 dias) de cada provedor, numa
  linha compacta com a data de renovação, barra curta e percentual. Em tenants o provedor aparece como «XLinx».
- **Zaplaud (Android e desktop):** os botões «Todos» e «Favoritas» da lista ficam recolhidos e aparecem junto com a
  busca; com o filtro Favoritas ligado, continuam à vista.
- **Servidor:** os avisos (`notice`) levam tipo, motivo da espera, id do pedido de permissão e duração do turno.
  Pedidos de permissão distintos do mesmo agente avisam cada um.
- **Zaplaud (Android/iPad):** o seletor de modelo mostra só a versão mais nova de cada família, com «Ver mais» por
  provedor, como no desktop.
- **Zaplaud desktop:** «Dispensar» pelo clique direito na lista; «Entrar de novo» aparece na hora quando falta o
  login salvo; arrastar arquivos para a janela anexa (X11 e macOS); URL solta vira link; cache de conversas com teto
  de 64 MiB.
- **Zaplaud (Android/iPad e desktop):** «Buscar na conversa» no menu da conversa (desktop: também Ctrl+F/Cmd+F):
  acha o termo sem diferenciar maiúsculas nem acentos, destaca as ocorrências, pula de uma para outra e abre a
  resposta recolhida.
- **Zaplaud (Android/iPad e desktop):** a aba Recentes termina com «Carregar mais sessões», que amplia a janela em
  degraus (7, 30, 90 e 365 dias; até 600 sessões). Servidor: `GET /api/sessions/recent?step=N`.
- **omp:** a lista de tarefas do agente (ferramenta `todo`, com fases) aparece na página e no cartão da conversa.
- **Zaplaud (Android/iPad):** a lista de tarefas do agente aparece nas informações da sessão, com o progresso acima do campo de mensagem.
- **Zaplaud desktop:** a lista de tarefas do agente aparece nas informações da sessão, com o progresso acima do campo de mensagem.
- **Zaplaud desktop:** clicar no progresso das tarefas abre a lista num painel flutuante à direita da conversa, que fica aberto ao trocar de conversa.
- **Zaplaud (Android/iPad e desktop):** a linha abaixo do título, na lista e na conversa, mostra personagem, pasta,
  modelo sem o nome do fornecedor (`opus-5-5`) e nível de raciocínio; o estado sai dela (a linha de atividade já o mostra).
- **Zaplaud desktop:** o texto das mensagens se seleciona arrastando, como em qualquer programa; Ctrl+C copia a seleção.
  Atualizado para Slint 1.19.
- **Zaplaud (Android):** os avisos voltam sozinhos depois de reiniciar o aparelho ou atualizar o app, se estavam ligados.
- **Zaplaud (Android):** GIF animado toca na conversa (Android 9 ou superior).
- **Zaplaud:** o menu da conversa abre as Entregas da sessão, com o pedido, a resposta e os arquivos de cada
  trabalho concluído, e baixa os arquivos.
- **Zaplaud (desktop Rust):** Entregas da sessão também no menu da conversa, com texto selecionável e download dos anexos.
- **Zaplaud (Android, iPad e desktop):** Configurações mostra, por servidor, o que a conexão pode fazer (conversas, mensagens, aprovações, arquivos) e o que pedir ao operador quando algo está bloqueado.
- **Zaplaud:** a tela de Configurações mostra a versão e o número da compilação no Android e no iPad; o ícone do Android agora é adaptativo e aceita temas do lançador.
- **Zaplaud:** blocos ```` ```svg ```` aparecem desenhados na conversa, como os diagramas Mermaid, com tela cheia e zoom.
- **Zaplaud:** imagens do markdown aparecem abaixo do texto. Imagens embutidas (`data:`) e arquivos do computador do
  agente (caminho absoluto, onde o navegador de arquivos é permitido) carregam sozinhas; imagens de outros sites só
  depois de tocar em "Carregar imagem". Link comum que aponta para um arquivo de imagem também é desenhado.
- **Zaplaud desktop:** GIF animado toca na conversa.
- **Zaplaud desktop:** o carregamento de GIFs usa uma fila para limitar o pico de memória da conversa.
- **Zaplaud:** linha da lista de sessões mais compacta. O horário vai para o canto do título, sem o "há"; o contador
  de não lidas fica na linha de baixo; as ações da sessão abrem com toque longo no Android e no iPad ou com
  clique direito no desktop. "Dispensar contato" fica nesse menu no Android e no iPad; no desktop Rust, segue
  no menu da conversa.
- **Zaplaud:** botão "Recolher" no fim de resumos, pensamentos e ferramentas abertos, sem precisar voltar ao começo.
- **Zaplaud desktop:** botão de busca no topo da lista; Ctrl/Cmd+F também funciona na janela estreita.

- **Detalhes da sessão reorganizados nos clientes Zaplaud.** A tela de detalhes, da sessão principal e dos subagentes,
  agora tem seções (Estado, Modelo, Contexto, Identificadores), esconde campos vazios e permite copiar identificadores.
  Subagentes mostram papel, tarefa, modelo e contexto próprios e levam à sessão principal.
- **Zaplaud Android:** copiar blocos de código, código do Mermaid e mensagens inteiras; botão para tentar de novo após
  erro de envio; links externos só abrem se forem `http` ou `https`.
- **Diagramas Mermaid nos clientes Zaplaud.** Blocos ` ```mermaid ` (flowcharts, sequência e demais tipos) aparecem
  desenhados num cartão claro. O desktop Rust desenha localmente; o app Kotlin usa a nova rota `POST /api/mermaid`
  do servidor. Diagrama inválido ou ainda chegando continua como bloco de código. Tocar ou clicar no diagrama
  abre tela cheia com fundo branco e arrasto: Android/iOS ampliam por pinça; desktop Rust usa botões e teclado
  +/−, até 8×. Duplo toque/clique restaura o enquadramento; Fechar ou Esc sai no desktop.
  Os clientes preservam respostas abertas e posição de leitura ao sair e voltar; rolar cancela a restauração.
- **Entrada do fork nos quatro READMEs.** Identifica `andersonrfsilva/habblaud`, preserva os créditos do projeto
  original e aponta para os guias do servidor, clientes Zaplaud e planos da revisão documental. Clone e migração
  de `origin` usam o fork; os avisos de privacidade distinguem execução local de envio de conversas e uso de tokens.
- **Sessões:** fixar e favoritar são ações independentes no Habblaud web e no Zaplaud Android/iOS e desktop Rust.
  Sessões fixadas aparecem primeiro sem ignorar os filtros; favoritas ficam acessíveis pela seção do Histórico
  no web e pelo filtro Favoritas nos clientes nativos. As marcações persistem localmente, por identidade completa
  da sessão, e não são sincronizadas entre aparelhos. Favoritos web existentes são preservados.
- **Modelos:** busca por nome, provedor ou fabricante na gaveta e no Elenco do Habblaud web, e nos seletores de sessão
  e papéis do Zaplaud Kotlin/Rust. OpenRouter aparece dividido por fabricante; variantes `:batch`, `:free`,
  `:extended` e aliases `~` deixam de poluir a lista, preservando o modelo atual. IDs enviados não mudam.
  A extensão passa a anunciar até 1.000 modelos, em vez de truncar em 200. Corrigida a ordenação de versões
  numéricas e sufixos alfanuméricos, que podia interromper a montagem do seletor Kotlin com catálogos grandes.
  Os seletores agora normalizam também os nomes completos (`Claude Opus 5.5`, `DeepSeek V4 Flash`, `GLM 4.6`),
  mantendo datas e variantes visíveis quando selecionadas; a busca aceita tanto o nome legível quanto o ID original.
- **Elenco web / ZeroClaw:** personagens podem usar agentes fixos declarados pelo administrador, editar a persona
  e solicitar vínculo de bot Telegram; a aplicação pelo host reinicia brevemente os personagens abertos.
- **Zaplaud:** com "Resumir respostas" desligado, a resposta longa mostra na hora o começo dela em texto corrido,
  sem chamar modelo; tocar mostra a resposta completa. Vale no Android, iOS e desktop Rust.
- **Zaplaud desktop:** O desktop Rust agora reconhece os controles disponíveis no ZeroClaw, permite interromper e iniciar conversas sem misturar rascunhos e esconde indicadores de contexto não confiáveis. Resumos HTTP funcionam sem Tiny. Aprovações e perguntas também mostram o resumo enviado pelo servidor.
- **Zaplaud desktop:** no cliente Rust, navegador de arquivos com download, chamada de personagens com conversa aberta,
  conversa em largura total, login salvo em coleção desbloqueada do chaveiro, quebra de linha no campo de mensagem
  e rolagem do bate-papo paralelo que preserva a leitura. O envio paralelo ignora texto vazio e indica turnos em execução.
- **Zaplaud:** navegador de arquivos nas pastas de trabalho no Android e no iPad, com navegação por
  pastas, download em fluxo com progresso e cancelamento e abertura do arquivo salvo.
- **Zaplaud:** novo cliente desktop nativo em Rust, com lista e conversa, Markdown, mensagens e anexos,
  aprovações, configurações, elenco e bate-papo paralelo, seguindo o comportamento do celular. O padrão Linux/macOS
  usa o renderizador leve do Slint e emoji de contorno embutido; Skia colorido é opt-in de compilação e execução.
  A medição inicial de 37 MiB era de uma janela Xvfb 1100×760: no Mac Retina real, Skia por CPU chegou a 237 MB,
  contra 47–49 MB do renderer software. O pacote macOS gera o ícone com resvg, sem o quadrado branco do Quick Look.
  A fonte macOS usa a família de interface nativa com peso regular 400. Em foco mantém indicadores a 1 Hz;
  sem foco, o cronômetro macOS atualiza a cada 15 s e não anima; oculto, suspende o timer.
  Corrige a altura de texto rico e código que sobrepunha mensagens em conversas longas e escala Retina.
  Wayland e persistência de login no chaveiro Linux real ainda exigem validação.
- **Zaplaud:** no desktop, ícone na bandeja (waybar, KDE, GNOME com extensão de indicadores): clique traz a janela, e
  o menu tem "Abrir o Zaplaud" e "Fechar o Zaplaud". A janela se identifica como `zaplaud` (`WM_CLASS`), e docks como
  o wf-dock passam a mostrar o ícone do app.
- **Zaplaud:** lista e conversa lado a lado em telas largas (desktop, iPad e tablet), com a sessão aberta destacada.
  Esc fecha a conversa e Ctrl+F (Cmd+F no macOS) abre a busca. No desktop, Enter envia e Shift+Enter quebra linha.
  No celular, a navegação continua em uma coluna e Enter continua quebrando linha.
- **Zaplaud desktop:** avisos de aprovação, pergunta e fim de turno quando a janela está sem foco.
  No Linux, a ação "Abrir" leva à sessão do agente. Os avisos dependem de o aplicativo estar aberto.
- **Resumos:** suporte opcional a Anthropic Messages por HTTP, sem processos OMP nem Tiny, com token em arquivo
  rotacionável e capacidade `summaryHttp` por conexão. Sem configuração, o RPC existente continua disponível;
  ativação em produção depende do operador.
- **Cota da instalação:** consulta HTTP autenticada pelo arquivo de token do tenant, sem processo OMP ou sessão aberta.
  A mesma cota aparece nas contas reais; sem a nova configuração, o comportamento legado permanece intacto.
- **ZeroClaw (opt-in):** fonte do gateway HTTP em loopback, intenções persistidas e espelho JSONL de mensagens,
  deltas e ferramentas. Reconexão sem replay de prompts, lacunas explícitas e histórico local preservado offline.
  `HABBLAUD_ZEROCLAW_URL` habilita a integração sem token nesse ambiente isolado.
- **ZeroClaw:** entrega pelo mesmo socket da fonte, com followUp em fila e steering durante o turno; STOP por
  abort HTTP e conversa nova com UUID novo, preservando o personagem. Aside e controles OMP incompatíveis são
  recusados. `delivered` indica somente aceitação no buffer local, sem ack de aplicação nem replay automático.
  Anexos continuam como caminhos absolutos compartilhados, sem upload de mídia ao gateway.
- **Elenco ZeroClaw:** abertura, retomada e dispensa pelo gateway, sem auxiliar ou tmux, com catálogo configurado
  em `GET /api/cast/models`. Instruções são contexto textual; a dispensa confirma o fim do turno antes de fechar,
  preservando histórico e limite de personagens. O caminho OMP permanece disponível sem configuração ZeroClaw.
- **Clientes ZeroClaw:** navegador e Zaplaud reconhecem a identidade das sessões, preservam o provider no
  histórico e nos favoritos e retomam conversas pelo elenco, sem cruzar sessões OMP e ZeroClaw.
  O catálogo apresenta nomes legíveis de modelos e envia seus aliases, inclusive sem personagens abertos.
  Mensagens oferecem `steer` e `followUp`; STOP e conversa nova mantêm proteção da sessão.
  Controles exclusivos do OMP ficam ocultos. O contexto ZeroClaw não é exibido por falta de leitura confiável,
  não porque esteja vazio. No Zaplaud, resumo HTTP dispensa Tiny quando o servidor anuncia essa capacidade.
- **Zaplaud:** o ▶ "Retomar conversa" aparece em toda sessão omp encerrada com pasta e oferece **Novo** (nome e
  visual sorteados) além dos contatos livres da pasta. `POST /api/cast/new` aceita `session` para retomar a conversa.
- **Zaplaud:** toque longo no anel de contexto do campo de mensagem pergunta se quer fazer shake (liberar contexto) e,
  confirmado, envia o mesmo comando do menu da sessão. Só em sessões omp que aceitam mensagens.
- **Zaplaud:** símbolo pequeno da família do modelo (Claude, OpenAI, Gemini) no canto do avatar da sessão, na lista e
  no topo da conversa. Modelos de outras famílias ficam sem símbolo.
- **Zaplaud:** bate-papo paralelo pelo menu da conversa de um agente do omp: perguntas sobre o que ele está fazendo,
  respondidas sem interromper o agente nem entrar na conversa dele (a mesma `/api/asides` da janela lateral da
  página). Troca entre as conversas da sessão, abre uma nova e para a pergunta em andamento.
- **Zaplaud:** conecta a vários servidores Habblaud ao mesmo tempo: uma lista com as sessões de todos, filtro por
  servidor, login e saída por servidor e notificações Android de todos. Atualizar mantém o login e os rascunhos do
  servidor atual. A migração descarta somente o cache antigo de conversas e preserva as marcas de leitura no iPad.
  A lista mantém as mensagens específicas de erro, inclusive sessão alterada e conversa acima do limite.
  No iPad, a tela de login permanece na raiz para preservar o foco dos campos e os toques na confirmação de HTTP.
- **Zaplaud / plano 041:** extração das telas, regras e transporte para Kotlin Multiplatform e Compose Multiplatform,
  com host Android preservado e novo host UIKit para iPad. O código usa Ktor, adaptadores Apple de Keychain,
  arquivos privados e seleção de documentos. No iPad, funciona somente em primeiro plano, sem notificações.
  A instrumentação Android passou com 102 testes (87 shared + 15 app), sem falhas ou erros, em emulador Android 16.
  A verificação integrada final dos testes host shared, lint e APK debug também passou após os ajustes de estado e cookie.
  O smoke local comprovou login, leitura, envio único com resposta 201, entrega e retorno sem reenvio automático.
  Xcode 26.3 no macOS 15.7.9 compilou o simulador e o IPA arm64 sem downgrade de dependências.
  Os 65 testes nativos e o smoke de login, envio único e recuperação de rascunho após encerrar o app passaram.
  O heap Gradle passou de 2 para 4 GiB para concluir a otimização Release Kotlin/Native.
  O IPA sem assinatura foi gerado para reassinatura pelo SideStore. Atualização sobre APK antigo, VoiceOver,
  instalação física, atualização e refresh pelo SideStore/Tailscale ainda exigem os gates do plano.
- **Android:** linha de estado enquanto o agente trabalha, na lista de conversas e dentro da sessão, como no
  rodapé do terminal da web: spinner, a atividade atual e o cronômetro desde que começou. Some quando o agente
  para. As cores seguem o tema claro/escuro do app; com as animações do sistema desligadas, o símbolo fica parado.
- **Android:** Configurações › Resumos liga o resumo das respostas longas do agente, desligado por padrão.
  Toque no resumo para ver a resposta completa. O resumo fica guardado no aparelho junto da conversa.
  Sem resumo HTTP, é necessário escolher um modelo para o papel Tiny.
- **Android:** o papel `tiny` do omp entra nos modelos configuráveis. O seletor agrupa os modelos por provedor, com
  a versão mais nova primeiro, e esconde as variantes `:batch` e as cópias datadas de um modelo que também aparece
  sem data. A linha de cada papel mostra o provedor.
- **Android:** a tela principal ordena as conversas pela resposta mais recente do agente e mostra um balão com as
  respostas que chegaram desde a última vez que a conversa foi aberta (até "99+"). O servidor manda, para cada agente
  principal, a hora das últimas 99 respostas em texto (`replies` no snapshot).
- **Android:** as ferramentas de um turno viram uma linha só, "Ferramentas (N)", como o pensamento. Ao expandir,
  mostra cada ferramenta com a entrada e os resultados, na ordem em que rodaram. O cabeçalho do pensamento e o das
  ferramentas mostram a hora do último evento (nas ferramentas, o último resultado também conta).
- **Android:** o menu de modelo da sessão agrupa por provedor, com a versão mais nova primeiro, como o seletor dos
  papéis; o item do menu mostra o provedor do modelo atual.
- **Zaplaud (Android e desktop):** Configurações também trocam o modelo e o raciocínio do papel `default` do omp
  (agente principal), além de `task`, `plan`, `advisor` e `tiny`.
- **Zaplaud (Android e desktop):** em tenants ZeroClaw com mais de um modelo, chamar um personagem ou "Novo" pede o
  modelo da conversa nova (`model` em `POST /api/cast/new` e `/api/cast/:id/start`). Retomar uma conversa segue no
  modelo em que ela começou, mesmo que o personagem tenha trocado de modelo depois.

### Alterado

- **Zaplaud desktop (macOS):** a conversa não pula mais ao soltar o trackpad. A inércia é só a do macOS; a do Slint,
  que brigava com a lista ao entrar um bloco de altura diferente, fica desligada.
- **Zaplaud (Android e iPad):** a lista de sessões abre sem esperar a resposta de todos os servidores cadastrados.
- **Zaplaud Android:** o cache de conversas tem teto de 64 MiB. Conversas removidas do cache são baixadas novamente ao abrir.
- **Zaplaud (Android e iPad):** a conversa aberta reúne mudanças do cache em gravações a cada 3 segundos e grava sem esperar ao sair da conversa ou do app.
- **Zaplaud desktop:** a conversa aberta é gravada no cache a cada poucos segundos mesmo durante uma resposta longa.
- **Histórico:** sessão encerrada que rodou em pasta temporária (`/tmp`) volta a aparecer quando tem título ou
  primeiro pedido. Só ficam de fora as sessões sem nenhuma instrução sua.
- **Elenco:** chamar um personagem ou "Novo" não pede pasta. A sessão nova usa `HABBLAUD_CAST_FOLDER` ou,
  se não estiver definida, a pasta pessoal do host. "Continuar" retoma a conversa mais recente do personagem;
  retomar pelo histórico mantém a pasta da conversa escolhida.
- **Zaplaud:** botões e indicadores usam ícones Material no lugar de caracteres de texto.
- **Zaplaud:** "Abertas" e "Recentes" usam um botão segmentado no lugar das abas.
- **Zaplaud:** pontos de conexão e alertas de contexto e cota usam as cores do tema claro ou escuro.
- **Zaplaud:** títulos longos na lista de sessões usam até duas linhas.
- **Zaplaud:** ferramentas e pensamentos aparecem como linhas compactas com seta de expandir, sem competir com as respostas.
- **Zaplaud:** a busca da lista fica oculta, aparece com uma puxada longa no topo e permanece fixa enquanto a lista rola. Sem resultados, o app oferece "Limpar busca".
- **Zaplaud:** o campo de mensagem é uma pílula com o anexo e o uso de contexto dentro dela.
- **Zaplaud (iPad):** o app passa a usar o ciclo de vida por cenas, exigido pelos próximos SDKs da Apple.

### Corrigido

- **Zaplaud (Android/iPad):** uma falha temporária na atualização das Configurações não fecha o seletor de modelos.
  Se o envio da escolha falhar, o seletor mantém o modelo para uma nova tentativa.
- **Zaplaud (Android/iPad):** a conversa aberta não fica lida enquanto você lê acima da última resposta ou está em
  Configurações; o modo de envio é o escolhido ao apertar Enviar, mesmo com anexos subindo; um status antigo de
  Parar/Nova sessão não sobrescreve o atual; acesso revogado fecha a conversa; o «Abrir» da notificação também acha a
  sessão que só aparece ao reler Recentes; dispensar não segue para um alvo que parou; links de arquivo do projeto
  funcionam no bate-papo paralelo; imagem markdown por referência é desenhada.
- **Zaplaud desktop:** responder uma aprovação pela lista não troca a conversa; histórico retomado passa à sessão ao vivo;
  detalhes do subagente se atualizam; o bate-papo paralelo volta ao fim ao enviar ou trocar de tópico; falha nas cotas
  não esconde papéis e resumos, e servidor omp sem resumidor mostra como ativar o Tiny; a busca dos seletores de modelo
  aparece sempre; cercas `Mermaid`/`SVG` em maiúsculas são desenhadas e o limite do Mermaid conta caracteres como no Android.
- **Zaplaud desktop:** a rolagem não salta nem volta sozinha depois da atualização do Slint 1.19.
- **Zaplaud:** links para arquivos do projeto citados pelo agente (caminho relativo) passam a abrir: imagens
  aparecem na conversa e os demais arquivos podem ser baixados.
- Imagens que o agente mostra com `<img src="…">` aparecem no Zaplaud como imagem.
- **Zaplaud desktop:** desenhos `svg` e diagramas Mermaid de tamanho real aparecem desenhados; antes, só os muito
  pequenos, e os demais apareciam como código.
- **omp:** toda pergunta em formulário aparece no Zaplaud: listas viram escolha sem "Outro", e o que o cartão não
  representa vira resposta em texto livre. Formulários com senha ou arquivo continuam só no terminal.
- **omp:** formulários de pergunta com até 12 perguntas e 12 opções por pergunta aparecem no Zaplaud e na página
  (antes, acima de 4 perguntas ficavam só no terminal). Opções com rótulo de até 300 caracteres (os agentes costumam
  escrever a explicação dentro dele) também passam, e o cartão mostra o rótulo inteiro, com quebra de linha.
- **Zaplaud iPad:** selecionar mais de cinco arquivos mostra um aviso de anexo, sem fechar o app.
- **Zaplaud iPad:** trocar de app e voltar mantém a tela aberta e os campos de login já preenchidos.
- **Zaplaud desktop:** o cliente preserva o erro HTTP (acesso bloqueado, sessão inexistente ou erro interno) quando a conexão cai durante a leitura do corpo, em vez de classificar a resposta como falha de rede.
- **Zaplaud (Android e iOS):** uma queda durante a resposta do stream não oculta o erro do servidor nem impede o pedido de novo login quando a sessão vence.
- **Zaplaud desktop:** trocar de conversa logo depois de rolar não altera mais o ponto de leitura da outra conversa.
- **Zaplaud desktop:** ao reabrir uma conversa com mensagens de alturas diferentes, a lista para de oscilar e
  recupera o ponto de leitura salvo.
- **Zaplaud desktop:** conversas longas abrem na última mensagem mesmo quando a fonte do sistema muda.
- **Zaplaud desktop:** o bate-papo paralelo só apaga a pergunta quando o servidor aceita o envio.
- **Zaplaud desktop:** o bate-papo paralelo volta a atualizar a resposta após uma falha de rede.
- **Zaplaud desktop:** um conflito de envio ou comando não fecha outra conversa aberta enquanto a operação estava em curso.
- **Zaplaud desktop:** Recentes é atualizada sem reconectar quando uma sessão sai da lista ao vivo e ainda não está no histórico.
- **Zaplaud desktop:** trocar de conversa ou servidor cancela a confirmação de retomar ou dispensar, sem enviar a ação.
- **Zaplaud desktop:** botão Cancelar, Esc e clique fora não fecham a folha de permissão durante o envio da decisão.
- **Zaplaud desktop:** Esc fecha a folha de permissão aberta pelo botão “Aprovação pendente” da lista.
- **Zaplaud desktop:** imagens que falham mostram um aviso. O cliente recusa imagens grandes demais, URLs com credenciais e redirecionamentos.
- **Zaplaud (Android e iOS):** imagens grandes demais ou que falham exibem um aviso; imagens remotas não seguem redirecionamentos.
- **Zaplaud:** o Android não renderiza SVGs com declarações de documento ou entidade; no Android e no iOS, diagramas Mermaid acima de 2 MiB aparecem como código.
- **Acesso remoto:** “Sair” e o vencimento da sessão fecham na hora os streams já abertos.
- **Zaplaud (Android e iOS):** envio incerto continua pedindo confirmação mesmo com outra mensagem na fila.
- **Zaplaud Android:** o login guardado não se perde se o app for encerrado no meio de uma gravação.
- **Zaplaud (Android e iOS):** as confirmações de elenco fecham ao trocar de conversa ou servidor, e a folha de permissão fica aberta enquanto envia a decisão.
- **Zaplaud (Android e iOS):** no bate-papo paralelo, a pergunta não some quando o envio falha, a janela continua
  funcionando depois de sair e voltar ao app, e a resposta volta a atualizar depois de uma falha de rede.
- **Zaplaud Android:** tocar numa notificação abre a conversa do aviso, mesmo que a última conversa aberta seja de outro servidor.
- **Zaplaud:** a conversa que termina com o app aberto aparece em Recentes sem precisar reconectar.
- **Zaplaud Android:** o interruptor de avisos mostra bloqueios do sistema. A vigilância não reinicia sem necessidade e acompanha as mudanças na lista de servidores.
- **Zaplaud (Android e iOS):** o bate-papo paralelo volta a acompanhar o fim: abre na última resposta, mostra a
  pergunta enviada e segue a resposta enquanto ela cresce. Lendo mais acima, a lista fica parada. Antes ela não
  saía do lugar, porque a rolagem automática pedia um deslocamento que estourava a conta.
- **ZeroClaw:** após reconexão ou reinício, recupera respostas finais ausentes pelo histórico HTTP quando o turno termina.
  Texto e data evitam duplicatas; raciocínio e ferramentas perdidos não podem ser recuperados.
- **Zaplaud (Android e iOS):** tabelas nas mensagens não cortam mais o texto com reticências: a célula quebra em
  várias linhas e a coluna ficou mais larga (180 dp). Tabela que não cabe na tela continua rolando na horizontal.
- **Zaplaud:** resposta resumida que você abriu continua aberta até ser recolhida, mesmo ao sair e voltar da
  conversa, e a posição de leitura volta ao mesmo trecho (ou ao fim, se você acompanhava o fim). Abrir e recolher
  resumos e grupos mantém o cabeçalho tocado no lugar, sem saltos quando chegam entradas ou resumos novos.
- **Elenco:** agente chamado como "Novo" (nome e visual sorteados) não perde mais o botão Dispensar ao trocar de
  pasta ou de sessão. O servidor apagava o id `novo-…` nessas trocas, e sem ele a sessão deixava de contar como
  aberta pelo Habblaud.
- **Zaplaud:** quando o servidor recusa chamar um personagem, o Android/iOS e o desktop Rust mostram o motivo que
  ele mandou (por exemplo "só 1 personagem trabalha por vez: dispense o atual antes de chamar outro") em vez do
  genérico "Este contato está ocupado."; sem motivo no corpo, o texto genérico continua.
- **ZeroClaw:** depois de reiniciar o servidor, personagem aberto e nunca usado não fica mais "trabalhando" para
  sempre: se o gateway não tem registro do turno e a conversa não tem nenhum pedido seu, ele volta a parado. E uma
  sessão com estado desconhecido não marca mais o auxiliar inteiro como indisponível, o que bloqueava chamar
  qualquer personagem.
- **Zaplaud macOS:** a sessão autenticada volta a ser salva no Keychain e restaurada ao reabrir o app.
  O backend escolhe o chaveiro de login sem receber o alvo inválido `default`; limpar uma sessão ausente não
  desativa mais a persistência. Senhas não são gravadas: somente o cookie de sessão fica no armazenamento seguro.
- **Zaplaud:** tocar num resumo abre a resposta completa sem perder o cabeçalho de vista, tanto na última resposta
  quanto no histórico. A posição acompanha a medida do texto, inclusive quando o Markdown demora a ficar pronto.
- **Zaplaud desktop:** respostas e saídas de ferramenta muito longas não fecham mais o app. Em telas de alta
  resolução, uma mensagem mais alta que cerca de 16 mil pixels estourava o limite do desenho por software; agora ela
  é exibida em pedaços que continuam parecendo uma única mensagem.

- **Zaplaud:** em telas largas, chamar um contato continua disponível com uma conversa aberta, e a conversa
  ocupa toda a coluna direita. Aprovações mostram o resumo e entradas JSON; o bate-papo
  paralelo preserva a leitura do histórico. O bloqueio de login por excesso de tentativas dura no máximo 24 horas.
- **ZeroClaw:** depois do /new, o terminal passa a mostrar a conversa nova; antes continuava na sessão anterior do
  personagem e escondia as respostas novas.
- **ZeroClaw:** cada resposta aparece como um item só no terminal, e não um item por pedaço recebido do streaming. O
  texto entra quando o bloco termina; se o Habblaud reiniciar ou a conexão cair no meio do bloco, ele não aparece no
  terminal (o histórico do gateway continua com a resposta).
- **Zaplaud:** com agentes trabalhando, a lista não refaz a tela várias vezes por segundo: o spinner e o cronômetro
  mudam juntos uma vez por segundo. Na conversa, o avatar do contato fica parado na linha de estado, no lugar do avatar
  pulando com pontos "digitando" no pé, que redesenhava a tela a 60 qps. Com o app em segundo plano ou a
  tela bloqueada, cronômetros, animações e consultas periódicas (pedidos do elenco, cotas e papéis) param. No M35 o
  processo gastava ~25% de um núcleo com a lista parada e ~27% com a tela bloqueada.
- **Zaplaud:** com um servidor offline ou pedindo login, as ações de chamar personagem continuam disponíveis no
  servidor filtrado que está conectado.
- **Zaplaud:** falha ao gravar o estado local (marcas de leitura, cache de conversa ou última sessão) não fecha mais
  o app; os dados seguem em memória e a próxima gravação tenta de novo.
- **Zaplaud:** o build release usa R8 (APK de 15,3 MB para 2,3 MB). O README explica como manter a chave do app
  pessoal fora do repositório.
- **CI Android:** saiu a etapa `VpnGuardTest`, que não rodava nenhum teste. O README do app agora descreve vários
  servidores e o SDK `android-37.0`.
- **Zaplaud:** o agrupamento de pensamentos e ferramentas acumula texto e entradas sem recopiar o grupo a cada
  evento, preservando a ordem, a contagem e a hora exibidas.
- **Android:** rolagem. Na conversa, a mensagem nova e o indicador de trabalho aparecem no pé sem o botão "↓" piscar
  e sem ficarem escondidos; expandir um item ou o resumo deixa o ponto tocado no lugar mesmo quando o texto cresce
  depois. Na lista de conversas, a que sobe para o topo aparece em vez de ficar acima da tela, e voltar de uma
  conversa mantém a aba, a busca e a posição.
- **Resumos:** o servidor mantém dois omp abertos (um por resumo simultâneo), então o segundo resumo de uma rajada
  não espera mais o omp abrir. No app, o pedido não é cancelado quando o item sai da tela, e o resumo fica guardado
  mesmo assim; o mesmo item não pede o resumo duas vezes.
- **Android:** gravações antigas de conversas não recriam o cache após sair da conta ou trocar de servidor.
- **Android:** a última sessão segue a ordem das escolhas, mesmo quando gravações antigas terminam depois.

- **Android:** alertas oferecem uma versão genérica quando o sistema oculta conteúdo privado. A exibição depende
  das configurações do sistema e do usuário.
- **Android:** economia de energia e pausa das animações do escritório ligadas por padrão, inclusive em tablets.
  Escolhas já salvas são preservadas; o botão de pausa agora também guarda a escolha ao recarregar.
- **Terminal:** avisos de envio, ditado e anexos aparecem junto ao estado da sessão, acima da caixa de mensagem.
- **omp:** a espera (`wait`) diz o que aguarda: o comando em segundo plano, o subagente pelo nome ou os dois, em vez
  de sempre "Esperando os subagentes".
- **Elenco:** personagens do host usam Moli como navegador headless, inclusive após reiniciar o auxiliar.
- **Android:** sessão encerrada sai das conversas abertas assim que o servidor a marca como fechada, e o contato
  fica livre para ser chamado ou retomado na hora, sem esperar os ~20 s em que ela ainda aparece no snapshot.

### Adicionado

- **Android:** cada autenticação HTTP pede confirmação sobre o risco de enviar senha e sessão sem criptografia.
- **Android:** conversas ficam guardadas no aparelho e aparecem na hora ao abrir; o servidor manda só o que veio
  depois da última mensagem guardada (`?after=` no stream do terminal).
- **Servidor:** streams (`/api/stream`, terminal) e respostas JSON grandes vão com gzip para quem aceita: o snapshot
  do escritório cai de ~41 KB para ~6,5 KB.
- **Android:** subagentes e advisors aparecem num galho abaixo do agente principal na lista de conversas, só enquanto
  trabalham.
- **Elenco:** "Novo" em chamar contato abre um agente fora do elenco, com nome e visual sorteados
  (`POST /api/cast/new`); ele pode ser dispensado e sai sozinho por ociosidade como um personagem.
- **Android:** Configurações trocam modelo e raciocínio dos papéis `task`, `plan` e `advisor` do omp (modelRoles
  global da conta padrão). O auxiliar do host grava com `omp config set` e devolve os valores lidos a cada rodada
  (`GET`/`POST /api/cast/roles`).
- **Zaplaud:** novo ícone de aplicativo combina conversa e inteligência artificial.

- **Android:** cliente nativo para login remoto, lista de sessões e conversa, envio com anexos, aprovações e
  interrupção omp, conforme as permissões do servidor. Acompanha o tema claro ou escuro do sistema e mostra Markdown
  selecionável nas mensagens. HTTP é aceito em qualquer rede, inclusive LAN e VPN. Mensagens, anexos e interrupção
  precisam do servidor deste fork. O upstream atende no máximo leitura e aprovações, conforme `HABBLAUD_REMOTE_ALLOW`
  e os recursos ligados nele.
- **Proteção de sessão:** mensagens e controles aceitam `expectedSessionId` e recusam troca de sessão com
  `409` e `code: 'session_changed'`. `/api/access` anuncia `messageSessionGuard` quando mensagens estão autorizadas.

- **Elenco:** o auxiliar aceita `--only-cast` para atender apenas personagens, sem iniciar os outros serviços.
- **Terminal:** o título mostra o modelo e o raciocínio em uso no omp, por exemplo `Opus 5.5 M`.
- **Elenco:** a ficha escolhe o modelo numa lista agrupada por provedor (a mesma da gaveta), em vez de digitar.

- **Elenco:** edite personagens em uma janela integrada ao escritório.

- **Elenco:** personagens principais podem guardar modelo, instruções, conta e limite de ociosidade. Chame ou dispense
  sessões omp pelo auxiliar do host; personagens livres descansam no lounge do escritório. Sem limite na ficha, o
  personagem é dispensado depois de 2 h parado.
- **Elenco pelo celular:** com `terminal` em `HABBLAUD_REMOTE_ALLOW`, o elenco pode ser editado, chamado e dispensado
  pela porta remota (com login).

- **Elenco:** crie personagens fixos para principais, advisors e subagentes e vista cada sessão pela gaveta.
  No omp, `HABBLAUD_CAST=<id>` pede um membro. Personagens antigos das salas migram para `cast.json`, com
  cópia de segurança em `names.json.pre-031`.

- **Anexos no prompt:** o clipe no terminal e na gaveta aceita seleção, colagem e arraste de até cinco arquivos
  de 15 MiB, inclusive sem texto. Cada envio grava em `~/.habblaud/attachments/<UUID>/` (ou
  `HABBLAUD_ATTACHMENTS_DIR`) antes da entrega, sem escrever no projeto. Rascunhos e anexos ficam por agente;
  novas tentativas reutilizam uploads válidos. Arquivos persistidos não expiram: a limpeza é manual.
  Os uploads do prompt e do **Novo agente** agora recebem bytes (`application/octet-stream`) e metadados nos
  cabeçalhos `X-Habblaud-File-Name`/`X-Habblaud-File-Type`, com resposta `201 {id, name, size}`; JSON/base64
  nesses uploads recebe 415. Um único orçamento de 120 MiB cobre reservas, pendentes e lotes em preparação,
  mantendo 15 MiB por arquivo e cinco/oito por mensagem/Novo agente. O staging usa disco persistente
  (`<attachmentsRoot>/.pending/` ou `<config.dataDir>/attachments-pending/` no Docker), sem reter o lote em RAM.
  O auxiliar recebe descritores, baixa os bytes por GET de um job vivo e promove o lote por rename local antes
  do ACK. Host, Origin, login e permissões continuam efetivos; a nova leitura é somente local.
  Só pendentes expiram em 30 minutos. Atualização e rollback exigem servidor, navegador e auxiliar da mesma versão,
  com uploads suspensos no reinício e páginas recarregadas; anexos finais antigos permanecem intactos.

- **Arquivos no terminal:** a barra de cima do terminal ganha o botão de gaveteiro, que abre o navegador de arquivos
  na pasta da sala do agente (só com o agente ao vivo e com os arquivos liberados, como na gaveta).

- **Pausar as animações do escritório:** um botão no canto inferior direito congela o escritório (a câmera e os
  cliques continuam); ao retomar, ele volta ao presente.

- **Salas comuns compactas:** em **Configurações › Escritório › Salas comuns**, a opção **Compactas** troca os
  banheiros, a copa e o lounge por um lounge só, com copa (cafeteiras, bebedouro, máquina de lanches, mesinhas, sofá e
  TV), ao lado da recepção. O núcleo passa a ocupar uma coluna em vez de duas, e as salas de projeto começam mais
  perto da entrada. Sem banheiros, ping-pong e fliperama, os agentes ociosos fazem as outras atividades. A página
  recarrega ao trocar; o padrão continua sendo **Completas**.

- **Sessões favoritas no Histórico:** cada sessão do Histórico ganha uma estrela. A favorita vai para a seção
  "Favoritas", no topo, e continua lá depois dos 7 dias (abre a conversa normalmente). A mesma estrela aparece na
  gaveta: ao lado do id da sessão do agente e em cada agente da lista "Agentes" da sala (subagentes e o demo ficam
  sem estrela) e na barra do terminal (sessão ao vivo ou do histórico). Ficam guardadas no navegador (até 100), sem
  sincronizar entre aparelhos.
- **Arquivos da pasta de trabalho:** na gaveta da sala e na do agente, o botão Arquivos abre as pastas e os arquivos da
  sala (e de ~/projetos, quando existir). Dá para ver imagem, PDF, vídeo, texto e página e baixar qualquer arquivo; nada
  com "." no nome nem com cara de segredo aparece. Só leitura, com a mesma trava do terminal (pelo celular, com terminal
  em HABBLAUD_REMOTE_ALLOW). Desligado no Docker.
- **Modo sem marca:** com `HABBLAUD_SEM_MARCA=1` (instalação multiusuário que não quer expor a ferramenta por trás),
  os textos da interface e do servidor dizem "agente" no lugar de omp, Claude Code e Codex ("Agente principal",
  "Comandos do agente", conta "Agente"); some o selo OMP/CODEX das etiquetas e da gaveta, a pasta da conta no cartão de
  uso e, na ajuda, as dicas de instalação e a seção do Codex. Os nomes dos modelos não mudam. Sem a variável, nada muda.
- **Bate-papo paralelo no omp:** no terminal de um agente do omp, o botão de balão na barra de cima abre uma janela
  lateral de bate-papo. Ali dá para perguntar sobre a conversa sem interromper o agente e sem entrar no contexto dele
  (a mesma maquinaria do `/btw` do omp). As conversas ficam guardadas por sessão em `<dataDir>/asides/`. Reinstale a
  extensão (`npm run omp:install`) e reabra as sessões do omp.
- **Cartão de cota de uso:** quando o JSON no lugar do `omp usage` traz `"quota": true` (um proxy multiusuário com cota
  própria), o cartão de uso mostra só as barras de 5 h e da semana, com "cota de uso" embaixo do nome, sem pasta,
  idade nem a lista de provedores; a dica fica só com as duas janelas e o aviso de bloqueio em 100%. Cota esgotada
  aparece em 100% com a hora de renovação, não como "sem cota". Sem a marca, o cartão do omp não muda.
- **Modelos liberados no omp:** com `HABBLAUD_OMP_MODELS` (`provedor/id` ou `provedor/*`, separados por vírgula) no
  ambiente do omp, a gaveta de modelo do escritório só lista e só troca para esses. Serve para quem usa o omp por um
  gateway que atende só parte do catálogo do provedor. Sem a variável, nada muda. Reabra as sessões do omp.
- **Retomar conversa do omp pelo escritório:** no histórico de sessões, a conversa encerrada do omp ganha
  **Retomar em…**, com a lista dos agentes do omp livres; no rodapé do terminal de um agente do omp, o botão
  `/resume` abre o histórico para escolher a conversa a retomar nele. A extensão digita `/resume <id>` na tela do omp
  (só com o agente livre e o editor vazio) e a conversa atual continua no histórico. Reinstale a extensão
  (`npm run omp:install`) e reabra as sessões do omp.
- **Economia de energia** (Configurações › Escritório, ligada por padrão no Android e desligada nos demais sistemas):
  desenha o escritório a 10 quadros por segundo (5 com a janela sem foco), mesmo com gente andando, e o cenário
  em resolução menor e ampliado;
  nomes e balões continuam na resolução da tela, nítidos, e com o zoom bem afastado (visão geral no celular) o cenário
  ganha resolução para a pixel art não virar borrão. Mexer o mouse, a câmera ou o teclado volta ao ritmo do monitor
  na hora. Medido com GPU, 1440×900 em densidade 2: 81% → 35% de CPU (15% sem foco).
- **Histórico de sessões e Entregas com o omp:** as conversas do omp dos últimos 7 dias (abertas ou encerradas) entram
  no histórico de sessões, com título e projeto, e abrem no terminal; as Entregas passam a mostrar o que os agentes
  do omp terminaram. Antes os dois painéis ficavam vazios com o omp.
- **STOP e /shake único no omp:** o botão **STOP** no rodapé do terminal de um agente do omp interrompe o turno em
  andamento, como o Esc na tela do omp; só fica ativo com o agente trabalhando, e a extensão confirma ou diz por que
  não parou. Os botões `/shake elide` e `/shake thinking` viraram um só, `/shake`, que roda os dois em seguida.
  Reinstale a extensão (`npm run omp:install`) e reabra as sessões do omp.
- **Windows nativo (sem Docker nem WSL):** o Habblaud roda no Windows 10/11 com Node, inclusive o terminal
  interativo, Assumir daqui, os instaladores e o Novo agente. O acesso pelo celular funciona pelo IP (sem o
  anúncio `.local` automático). `npm run demo` passa a usar `--demo` (vale também fora do Windows); o CI roda
  no Ubuntu e no Windows.
- **omp (oh-my-pi) no escritório:** as sessões do CLI `omp` entram na sala do projeto, como as do Claude Code e do
  Codex, com atividade, título, modelo, tokens, subagentes e o selo **OMP**, lidas de `~/.omp/agent/sessions/` sem
  instalar nada. `npm run omp:install` (e `omp:uninstall`, `omp:status`) põe a extensão do Habblaud no omp: status ao
  vivo, saída em até 30 s se o processo morrer, **Mandar mensagem** (turno novo com o agente à toa, continuação com
  ele trabalhando) e as aprovações no escritório: por padrão o personagem levanta a mão enquanto o omp pergunta no
  terminal; com `HABBLAUD_OMP_PERMISSOES=1` (e `omp --approval-mode yolo`), terminal e escritório decidem juntos e
  vale a primeira resposta. `HABBLAUD_OMP=0` desliga; `HABBLAUD_OMP_DIRS` escolhe as pastas; no Docker, o
  `docker:up` monta só as `sessions/` do omp, somente leitura. No topo, a conta do omp tem o seu cartão: uso de 5 h e
  da semana do provedor do modelo em uso, por `omp usage --json` (a cada 5 min, com sessão aberta;
  `HABBLAUD_OMP_USAGE=0` desliga), e a dica traz ferramenta, provedor, pasta e sessões abertas.
- **omp: modelo e raciocínio pela gaveta.** Com a extensão, os seletores Modelo (agrupados por provedor, nome curto,
  versão mais nova primeiro) e Raciocínio trocam a sessão ao vivo (`POST /api/messages/control`, `pi.setModel` /
  `setThinkingLevel`); pelo celular, com `messages` em `HABBLAUD_REMOTE_ALLOW`.
- **omp: perguntas do `ask` pelo escritório.** O cartão **Pergunta para você** abre junto com o diálogo do terminal e
  vale a primeira resposta; o modelo recebe o mesmo texto do `ask` do omp.
- **omp: todos os provedores no cartão de uso.** O botão **N ▾** do cartão da conta do omp lista cada provedor com
  todos os limites (5 h, semana, por modelo ou grupo; esgotados em destaque).
- **omp: sala por projeto** (Configurações, desligada por padrão): com o omp numa pasta que junta vários projetos e não
  é repositório git, o personagem vai para a sala da subpasta em que as ferramentas estão trabalhando.
- **Terminal mais compacto:** a entrada das ferramentas (comando, diff, código) e a saída sem erro ficam recolhidas;
  aparecem o título e o "… +N linhas", que abre num clique (a busca abre sozinha o trecho achado). Saída de até 2
  linhas curtas continua à vista, e a saída com erro mostra as 6 primeiras linhas. A conversa fica cerca de 60% mais
  curta.
- **Modo de envio ao omp:** em **Configurações › Mensagens ao omp**, escolha como a mensagem entra com o agente
  trabalhando: **Acrescentar agora** (`aside`, o padrão), **Enfileirar** (`followUp`) ou **Mudar direção** (`steer`).
  Vale para todos os agentes do omp e fica guardado no navegador. Sessões abertas antes de atualizar a extensão sempre
  enfileiram.
- **Abas do terminal com todos os agentes:** as abas da janela de terminal mostram todos os agentes principais do
  escritório, não só os da sala do agente aberto. A ordem das abas é guardada separada da lista lateral.
- **Contadores do topo:** clicar em "trabalhando" ou "precisam de você" abre a lista desses agentes, para selecionar
  um ou abrir o terminal dele.
- **Olho do advisor no omp:** o olho em pixel art na barra de cima do terminal liga e desliga o advisor da sessão
  (`/advisor on` e `/advisor off`). O Habblaud não lê o estado real: o olho mostra o último comando enviado.
- **Custo das sessões do omp:** a gaveta soma `usage.cost.total` do omp ao custo da sessão.
- **Terminal:** tabelas de Markdown viram tabela de verdade (cabeçalho, alinhamento e Markdown nas células), e links
  das respostas abrem numa aba nova; endereços soltos também viram link.
- **Elenco:** `HABBLAUD_CAST_MAX` (1 a 50) limita quantos personagens ficam abertos ao mesmo tempo; sem a variável,
  não há limite. A lista do elenco agrupa principais, advisors e subagentes, e o **Retomar em…** do histórico também
  oferece os personagens livres do elenco. Personagens na reserva leem um livro ou mexem no celular.
- **Entregas:** cada entrega mostra o avatar e o nome do agente da sessão, mesmo depois que ele saiu do escritório.

### Alterado

- **Página abre mais leve:** o player do timelapse e a janela do Habblaud World saem do JS carregado na abertura. O
  timelapse só é baixado na primeira abertura. A janela do World é baixada logo depois que a página abre quando o
  servidor do mundo está configurado (o padrão) e nunca quando não está. O JS carregado na abertura (o `app-*.js` mais
  os pedaços que ele importa de forma estática) caiu de 879.994 para 822.375 bytes (294.100 → 278.043 com gzip).

- **Escritório mais leve:** sem ninguém andando na tela, o escritório desenha a 10 quadros por segundo (5 sem foco)
  em vez de 30; volta a 30 (15 sem foco) assim que alguém anda, uma sala é montada ou cai confete. Arrastar, dar zoom
  e a câmera seguindo alguém continuam no ritmo do monitor. Medido com GPU: 79% → 35% de CPU.
- **Escritório:** móveis do prédio e árvores, cercas e flores do lado de fora são pintados uma vez e reaproveitados
  a cada quadro, em vez de desenhados um a um: 72,8% → 58,5% de CPU a 30 quadros por segundo (medido com GPU); no
  ritmo de 10 quadros por segundo com o escritório parado, 31,1% → 25,6%.
- **Página com Content-Security-Policy:** o servidor passa a mandar uma CSP junto com a página (só em produção, não no
  `npm run dev`). Scripts só rodam se vierem do próprio Habblaud, e a página não pode ser embutida em outro site. É uma
  barreira extra caso algum texto de agente chegue à tela como HTML. Nada muda no uso.
- **Chip do agente:** mostra o selo do modelo em uso no lugar da letra da conta.
- **Lista lateral:** a sala mostra só o nome; o caminho fica na dica.
- **Arquivos:** a janela fecha só pelo X ou pelo Esc, nunca por clique fora dela.
- **Terminal:** ao abrir, maximizar ou restaurar, o foco vai para a caixa de mensagem. No celular, a janela sobe com
  o teclado virtual.
- **Celular:** a barra do topo não mostra mais os botões de câmera.

### Corrigido

- **Pergunta paralela não volta mais em branco:** a pergunta ia ao omp sem a moldura do `/btw`, e o modelo às vezes
  só chamava uma ferramenta; o omp descartava a chamada e a resposta chegava vazia. Agora vai com a mesma moldura
  ("nunca use ferramentas"); se ainda vier vazia, a extensão tenta de novo uma vez e, vazia de novo, mostra o motivo.

- **Troca de modelo do omp pela gaveta não cai mais no primeiro da lista:** cada atualização do omp recriava a lista
  e reescrevia o seletor; com a lista aberta, a escolha voltava para o primeiro modelo (e o navegador podia enviá-lo
  ao fechar a lista). Agora a lista só é recriada quando as opções mudam, e o modelo e o raciocínio mostrados só
  mudam quando o omp confirma outro valor ou recusa a troca.
- **Cache de sprites sem engasgo ao encher:** quando um cache de sprites (personagens, móveis, pisos, avatares) enche,
  ele agora descarta só a quarta parte mais antiga, em vez de zerar tudo e regenerar a tela toda de uma vez.
- **Servidor não cai mais por um erro ao montar o snapshot:** uma falha numa das fontes do escritório (permissões,
  mensagens, terminais, atualizações, mundo) derrubava o processo inteiro e todas as abas. Agora o erro vai para o log
  uma vez, as abas seguem com o último estado bom e o servidor tenta de novo sozinho; o feed e os avisos pendentes não
  se perdem. O desligamento sempre termina, mesmo se um serviço falhar ao parar, e um erro realmente inesperado é
  registrado antes de o processo sair (o contêiner reinicia).
- **Login remoto: uma tentativa errada de qualquer pessoa não tranca mais o dono:** o freio de senha era um só para
  todos, então quem mandasse uma senha errada por janela mantinha o dono sem poder entrar (e a porta do celular ou de
  um tenant fica exposta). Agora o freio é por origem (o endereço do cliente; IPv6 por /64), com um teto global de
  60 erros por 5 min para chute distribuído e no máximo 4 conferências de senha ao mesmo tempo. Atrás de um proxy
  reverso, `HABBLAUD_REMOTE_TRUST_PROXY=<ip do proxy>` faz o Habblaud ler o endereço real no `X-Forwarded-For` (só vindo
  desse proxy) e marca o cookie de sessão como `Secure` quando o proxy fala HTTPS (`X-Forwarded-Proto: https`). Sem a
  variável, nada muda além do freio por origem.
- **Pergunta paralela cancelada ainda gastava tokens:** parar uma pergunta do bate-papo paralelo que ainda esperava
  na fila não a tirava dela, e o omp a respondia assim mesmo (e recusava a pergunta seguinte). Agora ela sai da fila
  na hora do cancelamento.
- **Mensagem entregue aparecendo como "não confirmada":** se a confirmação de entrega da extensão do omp se perdia
  por um instante (rede ou servidor ocupado), a mensagem aparecia como falha e o reenvio chegava duas vezes ao
  agente. A extensão agora repete a confirmação algumas vezes. Reinstale a extensão (`npm run omp:install`) e reabra
  as sessões do omp.
- **Agentes do omp sumindo depois de reiniciar o Habblaud:** uma sessão do omp aberta e ainda sem mensagens (sem
  arquivo gravado) não voltava ao escritório quando o Habblaud reiniciava, porque o batimento da extensão não dizia o
  projeto. Agora o batimento leva o projeto e o arquivo da sessão, e ela volta em até 10 s. Reabra as sessões do omp
  para carregar a extensão nova.
- **Terminal no celular:** o escritório continuava sendo desenhado atrás do terminal em tela cheia e ocupava o
  aparelho inteiro, então a digitação chegava com atraso. Com o terminal aberto numa tela de até 600 px, o desenho do
  escritório para e volta quando o terminal fecha. A rolagem do histórico ficou fluida: o terminal não usa mais
  `backdrop-filter` (com o fundo quase opaco o desfoque não aparecia e refazia a tela a cada quadro) e, no celular,
  fica opaco e sem sombra. Fora do celular, com o terminal aberto, o escritório é desenhado a 30 quadros por segundo
  (cerca de metade da CPU). Medições em [`docs/terminal-celular-desempenho.md`](docs/terminal-celular-desempenho.md).
- **Segurança:** pedidos que mudam o escritório (mensagens, novo agente, permissões) só são aceitos da própria
  página do Habblaud; uma página aberta em outra porta do computador não passa mais.
- No Windows, os arquivos entregues pelos agentes (`C:\...`, em links ou soltos no texto) eram rejeitados como
  "caminho inválido", e as pastas temporárias e scratch do Claude apareciam na lista do Novo agente.
- No Windows, `~` e `/projects/` com `\` no `CLAUDE_CONFIG_DIR` e no `transcript_path` do statusline.
- `claude.cmd` (npm) e o `claude.exe` do bun agora rodam nos instaladores, no Novo agente e no terminal: o Habblaud
  roda direto o programa que eles chamam, então o pedido vai inteiro (com quebras de linha). Um `.cmd`/`.bat`
  desconhecido roda pelo `cmd.exe`, escapado (aí um pedido de várias linhas chega numa linha só).
- Terminal aberto por um intermediário (um `.bat`, um wrapper): o escritório não o reconhecia como o terminal do
  agente, porque o Claude Code é um processo filho. Agora o terminal passa a ser do Claude Code que aparece no
  registro de sessões descendendo do processo aberto.
- Agente que ficava "trabalhando" depois de terminar: duas gravações do registro de sessões no mesmo tique do relógio
  e do mesmo tamanho ("busy" -> "idle") não eram relidas. Acontecia mais no Windows (mtime avança a cada ~16 ms).
- Testes que passavam do prazo ou dependiam de `/` e de permissões POSIX agora passam no Windows.
- omp: mensagem ou troca de modelo mandada pela página logo antes de um `/new` ou `/resume` não cai na conversa nova;
  ela aparece como não entregue (a conversa mudou).
- omp: sessão reaberta com `omp --resume`/`--restore` não aparecia no escritório até a próxima mensagem (o arquivo
  ainda terminava no encerramento do processo anterior).
- omp: a conversa aberta por `/new` ou `/resume` só aparecia (e só recebia mensagens) depois do primeiro prompt no
  terminal do omp.
- **Terminal interativo: teclas no terminal errado:** ao trocar de agente logo depois de digitar, as teclas do terminal
  novo podiam ser enviadas ao terminal do agente anterior (e o tamanho da tela também). Agora a fila de teclas e o
  ajuste de tamanho pertencem a cada terminal, e a ordem das teclas dentro de um terminal continua a mesma.
- **Histórico do agente do omp com atividades repetidas:** quando o omp trocava o título da sessão, o Habblaud relia o
  transcript e copiava de novo as atividades já conhecidas para o histórico do agente, que enchia de repetidas e mostrava
  uma linha do tempo mais curta. Agora cada atividade entra uma vez só.
- **omp: subagente parado numa ferramenta longa** (`wait`, bash de até 1 h) não escreve no arquivo e saía do
  escritório. Agora ele fica enquanto a última ferramenta segue sem resultado e o agente principal continua batendo.
- **Acesso remoto:** se a lista de sessões encerradas estiver ilegível quando o servidor sobe, os logins emitidos
  antes disso deixam de valer (falha fechada), em vez de aceitar tokens que talvez tenham sido revogados.

## [1.0.3] - 2026-10-16

### Corrigido

- **Cidade: “Responder” e “Mostrar no escritório” nos avisos voltam ao escritório e abrem o pedido do agente.** Com
  a cidade aberta, o clique no aviso de um pedido ou pergunta (e na notificação do navegador, no chip de pedidos da
  barra e nas Entregas) não fazia nada visível: o agente era escolhido atrás da cidade. Agora a cidade fecha, a
  gaveta abre no agente e o cartão do pedido recebe o foco.

## [1.0.2] - 2026-10-16

### Corrigido

- **Cidade: entrar e curtir voltaram a funcionar depois de deixar a aba em segundo plano.** Depois de meio minuto com
  o Habblaud em outra aba ou janela, o personagem parava de mandar a posição ao Habblaud World: andava na tela, mas
  "Entrar" e curtir diziam para chegar mais perto da porta.

## [1.0.1] - 2026-10-16

### Corrigido

- **Cidade: as teclas voltaram a andar.** Na 1.0.0, com os popups de lançamento e a janela do Habblaud World na
  página, WASD, as setas e os atalhos do escritório paravam de responder mesmo com tudo fechado: um `<dialog>`
  fechado continua na página e era tomado por um modal aberto. Só os diálogos abertos contam agora.

## [1.0.0] - 2026-10-16

Por que 1.0: o escritório (salas, personagens, subagentes, uso por conta, terminal, timelapse, celular com login) está
estável há várias versões, e o Habblaud World chega inteiro: conta, personagem, prédio, cidade, visitas e o social
leve. Para atualizar: `git pull` e `npm run docker:up`.

### Habblaud World

A cidade online do Habblaud está no ar: cada Habblaud vira um prédio, aceso ao vivo enquanto os agentes trabalham, e
cada pessoa passeia pela cidade com um personagem. **Vem ligado por padrão**, apontando para `server.habblaud.com`;
**nada sai do computador até você criar a conta** e entrar, e `HABBLAUD_WORLD=0` desliga tudo (esconde até as
rotas). O acesso é liberado por lista de espera. O que pode sair e o que nunca sai está em
[`docs/world/privacidade.md`](docs/world/privacidade.md); o README tem a seção **Habblaud World** completa, nos quatro
idiomas.

- **Configurar e testar:** sem `HABBLAUD_WORLD_URL`, o servidor oficial (`https://server.habblaud.com`; o `npm run
  docker:up` e o log do servidor dizem "(padrão)"); definida, vale a definida (só `https://` ou `wss://`; recusada, o
  World fica desligado, com o motivo no log). `HABBLAUD_WORLD=0` desliga tudo, e `HABBLAUD_WORLD_DEV=1` aceita um
  servidor do mundo local sem TLS em `http://127.0.0.1:<porta>` (o `npm run dev` já aceita) ou, de dentro do Docker, em
  `http://host.docker.internal:<porta>`. O `docker-compose.yml` repassa as três variáveis e liga `host.docker.internal`
  ao host (`extra_hosts` com `host-gateway`, inofensivo no macOS), e o `npm run docker:up` termina dizendo se o World
  está ligado e para qual servidor. O build grava `dist/build.json` com o commit e se a cópia estava modificada (vai na
  primeira mensagem da conexão do prédio).
- **Janela própria:** o Habblaud World tem um botão só dele na barra do topo (o ícone de cidade, ao lado de
  Configurações; só aparece com o servidor do mundo configurado) e abre num modal só dele, fora das Configurações: o
  prédio em pixels, o estado da conta no cabeçalho e tudo o que segue num corpo rolável. O chip "no mundo" ao lado da
  versão, os popups de lançamento e o aviso "Enquanto você estava fora" abrem a mesma janela, na tela certa.
- **Conta:** na janela do Habblaud World. **Criar conta** (e-mail e senha de 12
  caracteres ou mais, o resumo do que sai e do que nunca sai do computador, a linha dos dados verdadeiros e o aceite
  obrigatório dos Termos de Uso e da Política de Privacidade; o desafio anti-robô é resolvido pelo próprio Habblaud) ou
  **Já tenho conta**; código de 6 dígitos com reenvio; **Esqueci a senha**; **Dispositivos** (até 3, com revogar) e
  sair. Na lista de espera, só o aviso, sem posição nem previsão, e o Habblaud aberto confere sozinho a cada 30 minutos
  se o acesso foi liberado. Tudo só pelo próprio computador: nunca pela porta do celular, e o que age pela conta só com
  o acesso local (a trava do terminal). O token do dispositivo fica em `~/.habblaud/world.json` (permissão 600; no
  Docker, no volume `/data`) e nunca vai ao navegador, ao snapshot, aos logs nem à URL.
- **Nome de jogador escolhido no cadastro (fica reservado na lista de espera):** o cadastro pede o nome de jogador
  (3 a 20 caracteres, único no mundo) junto com o e-mail e a senha, conferido na hora e, se já estiver em uso, com o
  aviso no próprio campo. Ele fica reservado para a conta enquanto espera na lista (a tela da espera mostra "Seu nome
  de jogador: X (reservado)") e vira o nome do personagem, que nasce com ele sem pedir o nome de novo (dá para trocar
  depois, uma vez a cada 30 dias); contas antigas, sem reserva, seguem escolhendo o nome ao criar o personagem.
  `docs/world/privacidade.md` passa a dizer que o servidor do mundo guarda, além do país, o IP do cadastro e o do
  último login com senha, para auditoria (só a administração vê; apagados com a conta; incluídos em "Baixar meus
  dados"), e nenhum outro.
- **Popups de lançamento:** três avisos em janela modal, por cima do escritório (e de Configurações). **Novidade:
  Habblaud World**, para quem ainda não tem conta, com o botão **Criar conta**: "Agora não" o traz de volta em 3 dias
  (no máximo 3 vezes), "Não mostrar de novo" encerra e, com a conta criada, ele não volta. **Você está na lista de
  espera**, logo depois do cadastro (ou ao abrir a página já na espera), uma vez por navegador. **Acesso liberado!**,
  quando chega a sua vez e o personagem ainda não existe, com **Criar personagem** levando direto à tela dele. Nenhum
  deles aparece pela porta do celular, no timelapse ou no modo demonstração.
- **Personagem:** nome de jogador, dica visual, o mesmo editor de aparência da gaveta do agente, 2 ou 3 traços de
  personalidade (os que não combinam ficam desabilitados) e uma frase de apresentação da lista; dá para criar ainda na
  lista de espera. Se a moderação trocar o nome, a seção pede um nome novo, que entra sem esperar os 30 dias.
- **Visibilidade do prédio:** ao vivo ou discreto, fechado a visitas, esconder o país, tokens (só em faixas), placar,
  compactações e **Avisar quando baterem na porta** (desligado por padrão).
- **Conta e dados** (nova tela da janela do Habblaud World): o interruptor **Avisar por e-mail antes de retirar
  meu prédio por inatividade**; **Baixar meus dados**, que salva `habblaud-world-dados.json` com o que o mundo guarda da
  conta (uma vez por dia); e **Excluir conta** em três etapas: o que some e quando (o prédio e o perfil na hora; a
  conta, os likes, os bloqueios, as denúncias feitas e os dispositivos do banco em 7 dias; dos backups, em até 30), a
  confirmação, que manda um código ao e-mail, e o código. Com a conta excluída (daqui ou de outro computador), a conexão
  do prédio fecha e o `world.json` some deste computador; a seção avisa que a conta foi excluída.
- **Seu prédio no mundo:** com o acesso liberado e o personagem criado, o cartão **Seu prédio** mostra se o prédio está
  conectado, reconectando, pausado ou fora do mundo (ou se ainda falta o personagem), quantos andares e agentes ele
  tem, quando saiu a última remessa e, se o mundo recusar uma remessa, o motivo. Quando o servidor do mundo para o
  prédio, o cartão diz por quê: **Atualize o Habblaud** (versão antiga), **Conectado em outro computador** (com
  **Trazer para este computador**), conta suspensa ou banida (com **Recorrer por e-mail**, que abre um e-mail para
  privacidade@habblaud.com com o id da conta no assunto) ou conta excluída. Um prédio marcado como **não verificado**
  mostra o selo e **Contestar por e-mail**, e o mundo em manutenção aparece como **Em manutenção** (o Habblaud tenta de
  novo sozinho, com espera). **Pausar** interrompe o envio na hora e apaga o prédio, guardando o lote; **Retomar**
  acende de novo. **Sair do mundo** (em dois cliques, com a diferença para a pausa ao lado) retira o prédio na hora e
  libera o lote; a conta e o personagem continuam, e **Voltar ao mundo** cria um prédio novo, em outro lote (sair em
  outro computador também vale aqui). **Ver o que foi enviado** abre o JSON exato da última remessa, com o horário, o
  tamanho em bytes, a resposta do mundo (com os bytes que ele contou) e um botão para copiar: é tudo o que saiu do
  computador. O tema escolhido em **Aparência › Tema do escritório** também vale para o prédio (e o tema guardado para o
  prédio vale para o escritório), e a barra do topo ganha o selo "🏙️ no mundo" / "⏸ pausado" / "⚠️ parado", que abre
  a seção (some na barra apertada e no celular).
- **O prédio sobe ao mundo:** com a conta liberada e o personagem criado, o Habblaud abre uma conexão (WebSocket) com o
  servidor do mundo e manda o prédio ao vivo: um andar por sala com alguém presente e, por agente, só um id aleatório,
  principal ou subagente, a ferramenta, o status, um nome sorteado e a aparência; mais o tema, as tarefas concluídas no
  dia em faixa, os tokens do prédio arredondados (desligável) e, se você ligar, as compactações. Os ids dos andares e
  dos agentes são aleatórios e trocam a cada 24 h (±6 h); caminhos, nomes de sala, títulos, atividades, modelo, branch,
  conta e nomes editados nunca saem. Manda ao mudar (no máximo uma vez a cada 5 s), reconecta sozinho com espera
  crescente (2 s a 60 s, também na manutenção do mundo) e para quando o servidor pede (conta suspensa, banida ou
  excluída, versão antiga, conectada em outro lugar). Agentes do modo demonstração nunca sobem. As tarefas e as
  compactações são contadas também com o prédio pausado ou sem conexão, e vão na remessa seguinte.
- **A cidade (botão Mundo):** com a cena disponível (`meta.world.scene.available`), o botão **Mundo** ao lado do
  Timelapse troca o escritório pela cidade do Habblaud World, em pixel art 3/4 no mesmo estilo: quarteirões de 6 lotes
  com calçada, meio-fio, postes, árvores, faixas de pedestres e a praça central com a fonte, os bancos e o totem; lotes
  vazios viram jardins (parque, lago, pomar, café). Cada prédio tem a altura dos projetos abertos (até 12 andares
  desenhados, com placa "+N" acima disso), janelas acesas na proporção dos agentes trabalhando e piscando em âmbar as de
  quem espera, o tema do dono (abóboras, teias e morcegos no Halloween; neve, luzes, festão e árvore no Natal), tudo
  apagado com a tabuleta "Fechado" quando o prédio está fora, cor e acabamento pela semente do lote e a placa com a
  bandeira, o nome do dono e os ❤️ likes. A fileira de baixo de cada quarteirão mostra a fachada com a vitrine e a
  porta; a de cima, com a porta virada para o norte, mostra o telhado com a marquise da entrada e os fundos. À noite os
  postes e as janelas acendem. Anda com setas/WASD (Shift corre) ou clicando (o A* do escritório); a câmera segue, com o
  zoom de sempre e afastando até ver uns 200 prédios; perto de uma porta aparece **Entrar (E)** (veja "Visitar um
  prédio", abaixo). Passar o mouse num prédio abre o cartão (dono, país, estado, andares até "24+", agentes trabalhando,
  esperando e à toa ou "modo discreto", likes, "no mundo desde"); clicar num jogador abre o perfil (personagem, país,
  traços, frase, prédio e likes recebidos). Os outros jogadores andam suaves, um pouco atrás, no ritmo em que as
  posições chegam (5 por segundo para os 20 mais perto, 2,5 para os outros), com o nome em cima; quem para em cima de um
  banco aparece sentado (você também), e ausente o seu personagem fica parado onde está. O minimapa no canto mostra os
  quarteirões em volta, mais acesos quanto mais prédios ligados, e leva a câmera até onde você clicar. Esc ou
  **Escritório** voltam, e reabrir a cidade volta exatamente onde você estava (o personagem, a câmera e o zoom, sem
  piscar); Configurações continua aberta na cidade, e o escritório para de desenhar enquanto isso. A cena é carregada só
  quando abre. **Pausado ou fora do mundo, seu prédio fica apagado, mas você pode andar pela cidade**: com a cena
  aberta, a conexão leva só a primeira mensagem, o sinal de vida e os comandos da cena, nunca o pacote do prédio, e
  fecha junto com a cena. Conta banida, suspensa ou excluída (ou o prédio parado por versão antiga ou por outro
  computador): o botão Mundo some; ele também só aparece pela página do próprio computador (nunca pela porta do celular
  nem sem o acesso só local).
- **A cidade pelo servidor local:** com a cena aberta, o Habblaud pede ao servidor do mundo o pedaço da cidade em volta
  do seu personagem (`view`) pela mesma conexão do prédio e repassa ao navegador por `GET /api/world/stream` (SSE: o
  estado inteiro ao abrir, depois cada mudança na ordem); fechada a cena, avisa (`view.off`) e nada mais desce. Prédios
  por chunk com revisão (um salto pede a área de novo), jogadores por perto, minimapa e a sua posição ficam só em
  memória. Os comandos do personagem (`POST /api/world/cmd`: andar, perfil, entrar e sair de um prédio e os do social
  leve) são conferidos campo a campo, no máximo 5 lotes por segundo e só o último passo de cada lote; no máximo 4 abas
  com a cidade. Só pelo próprio computador e só pela própria página (nunca por outro site). A geometria da cidade
  (lotes, quarteirões, portas, chunks e o que é caminhável) fica em `shared/world/city.ts`, a mesma do servidor do
  mundo. O seu personagem entra na rua na posição que o servidor do mundo validou (na calçada da sua porta ou na praça).
- **Visitar um prédio:** a até 2 tiles da porta de um prédio, **Entrar (E)** leva para dentro: o escritório do dono como
  ele vê o dele, com o tema dele, as salas com os nomes fictícios do dia ("Projeto Ipê", "Projeto Jade"...) e os agentes
  no status de agora (digitando, de mão levantada, de olho no terminal ou à toa, com a vida social simulada no seu
  navegador), mudando na hora a cada pacote do dono. Você entra pelo elevador com o seu personagem e o crachá de
  **visitante** e anda com o teclado ou clicando (sem sentar nas mesas). A faixa do topo diz de quem é o prédio, quantos
  andares e agentes e se está em modo discreto (salas vazias, com a luz acesa) ou apagado (pausado: tudo escuro); o
  painel ao lado lista as salas e os agentes (nome, papel, ferramenta e status; clicar abre um cartão com isso e nada
  mais). Nada do que vem do mundo tem horário, então lá dentro não existe pipoca, teia, cronômetro nem "espera há X".
  **Sair** pelo botão, pelo Esc ou pelo elevador da recepção volta para a calçada em frente à porta. No painel,
  **Curtir** (com o total; de dentro, sem a distância da porta) e **Deixar um carimbo** (um dos 8 carimbos da portaria,
  um por prédio por dia); o quadro de cortiça da recepção mostra o carimbo que você deixou hoje e, no seu próprio
  prédio, os do "Enquanto você estava fora". Prédio fechado a visitas, cheio (20 visitantes), bloqueado ou longe demais
  dá um aviso na tela. Nada que age no escritório existe na visita (nem terminal, gaveta, feed, avisos, pedidos de
  permissão, mensagens, Meu dia, timelapse, editor ou renomear sala): ela roda num mundo à parte, que só fala com
  `/api/world/*`, e nenhum passo seu lá dentro sai do computador. As moedinhas da vida social dos agentes visitados
  ficam numa chave à parte e somem ao sair. **Ver como os outros veem** (no cartão **Seu prédio** e na porta do seu
  prédio) entra no seu próprio prédio. **Para o dono:** o selo do topo ganha "👀 N" e o cartão **Seu prédio**, "N
  visitantes agora" (só a contagem, nunca quem); o primeiro visitante de cada conexão dá o aviso "Alguém entrou no seu
  prédio", desligável em **Habblaud World › Avisar quando alguém visitar**. Pelo servidor local, o
  stream da cena repassa o interior (`building`, `building.patch` com a revisão conferida e `resync {building}` num
  salto) e os visitantes (`visitors`, também em `meta.world.building.visitors`).
- **O social leve, sem nenhum texto livre:** na cidade, **L** (ou o botão ❤️ que aparece perto da porta, até 4 passos)
  curte um prédio, e o coração voa até a placa, cujo contador pula; **G** abre a roda com os 10 cumprimentos (teclas 1–9
  e 0, setas ou toque), para quem acabou de te cumprimentar, quem está no cartão ou quem está mais perto, com balões de
  5 s sobre as cabeças (um não cobre o outro) e "G para responder" quando alguém te cumprimenta; **K** bate na porta de
  quem aceita (até 2 passos). O cartão do jogador ganha **Cumprimentar**, **Bloquear** (em dois cliques: vocês deixam de
  se ver) e **Denunciar** (motivos fixos, "Denúncia enviada"); o do prédio, **Curtir**, **Bater**, o código do prédio e
  o selo "não verificado". No minimapa, **Ir para HB-XXXX** e **Visitar um prédio aleatório**, com um fade enquanto o
  personagem vai até a calçada da porta. Na praça, o termômetro da meta coletiva da semana ("10 mil horas de agentes
  trabalhando") e a placa da prefeitura (os prédios acesos e "a cidade consumiu ≈ X esta semana", só com 10 prédios ou
  mais); batida a meta, 20 s de fogos (às vezes em forma de coração) e, para todos, bandeirinhas com lampadazinhas e o
  enfeite da estação. Nas fachadas, o medidor de tokens do dia ao lado da porta, o letreiro com 5 intensidades pela
  faixa da semana (de apagado a neon com faíscas) e confete quando um prédio termina o turno. No celular, os botões
  ficam no canto, só com os ícones. **No escritório:** o chip da barra ganha "❤️ N hoje"; ao conectar, o cartão
  **Enquanto você estava fora** (visitas, likes e os carimbos deixados na portaria, sem quem) aparece no canto e também
  em **Seu prédio**, com o código do prédio para mandar a um amigo; **Avisar quando baterem na porta** (Visibilidade,
  desligado por padrão) mostra "Alguém bateu na porta do seu prédio"; **Habblaud World › Bloqueados**
  lista quem você bloqueou, com **Desbloquear**. **Pelo servidor local:** `POST /api/world/summary/seen` e
  `/api/world/unblock`, e os comandos `like`, `unlike`, `greet`, `block`, `unblock`, `report`, `stamp`, `teleport`,
  `knock` e `summary.seen` na cena, conferidos campo a campo.
- **Rotas locais** (`/api/world/*`, só pelo próprio computador): a conta (cadastro, código, entrar, sair, reenviar,
  trocar a senha, personagem, visibilidade com o aviso de inatividade opcional, dispositivos); o prédio
  (`POST /api/world/pause` e `/resume`, que param o envio antes de responder; `/leave`, que só responde depois de o
  servidor do mundo retirar o prédio; `/join`, que pede a volta antes de reconectar; `PUT /api/world/theme`, com o
  automático virando o tema do dia; `GET /api/world/last-uplink`, a última remessa guardada em
  `~/.habblaud/world-last-uplink.json`, permissão 600); e a conta e os dados (`POST /api/world/delete-account` e
  `/delete-account/confirm`, que só responde depois de fechar o prédio e apagar o `world.json`; `GET /api/world/export`,
  o JSON da conta como anexo, só pela própria página). Uma retomada que o servidor do mundo não confirmou tenta de novo
  com a espera da reconexão. O status do World e o snapshot (`meta.world.building`) trazem o resumo do prédio:
  conectado, pausado, fora do mundo, parado, andares, agentes e a última remessa.
- **Protocolo aberto e transparência:** `shared/world/protocol.ts` e `schema.json` definem tudo o que o Habblaud troca
  com o World (a Fase 4 acrescenta os avisos da porta, os visitantes do dono e o `resync` do prédio; a Fase 5, os
  nomes do social leve: carimbos, metas da cidade, likes do dia, o resumo "enquanto você estava fora", bater na porta e
  o código do prédio; a Fase 6, o `goodbye` `deleted`, o erro `maintenance`, a recusa `implausible` do pacote, o
  `notifyInactivity` da visibilidade, o selo `unverified` do prédio e os formatos da exclusão e da exportação); as
  regras do nome de jogador, os 14 traços, as 20 frases de apresentação, os 10 cumprimentos e os 60 nomes fictícios de
  andar ("Projeto Ipê", "Projeto Jade"...) ficam em `shared/world/`. `docs/world/privacidade.md` lista cada campo do
  pacote e da conexão, com um teste que confere a página contra o `schema.json`; os testes da projeção conferem cada
  chave e que nenhum texto do escritório aparece no pacote. O aviso sobre dados verdadeiros, para pessoas e agentes de
  IA, está no `CLAUDE.md`, no `AGENTS.md`, no `shared/world/README.md` e nos arquivos do World, e o `CONTRIBUTING.md`
  tem a regra de revisão de PRs que mexem nele.
- **Modo demonstração:** `?mock=1&world=logged_out` (ou `waiting`, `approved`) simula o servidor (o código é 123456),
  com o prédio e a remessa de exemplo de `docs/world/privacidade.md`; `?mock=1&world=approved&scene=city` abre uma
  cidade de mentira (20 prédios, o seu no lote (3,1), 5 pessoas andando e uma sentada num banco da praça; `&perf=N`
  enche N lotes), com prédios para visitar (ao vivo, discreto e apagado) e o social leve (bots que se cumprimentam e
  respondem, a meta a 80 % e, com `&fireworks=1`, um botão de teste dos fogos). `npm run shots:world` refaz as capturas
  `docs/screenshots/world-predio.png`, `world-enviado.png`, `world-cidade.png`, `world-cartao.png`, `world-visita.png`,
  `world-visita-painel.png`, `world-social.png` e `world-praca.png`.

## [0.11.0] - 2026-10-13

Para atualizar: `git pull` e `npm run docker:up` (ele também atualiza o mod do Habblaud nas contas). O acesso pelo
celular é opcional e fica desligado até você rodar `npm run remote:setup`; o passo a passo está no README, em
"Celular com login e HTTPS". O Novo agente precisa de `HABBLAUD_PTY=1` no `.env`.

### Adicionado

- **Celular com login e HTTPS (opcional, desligado até configurar):** `npm run remote:setup` pergunta usuário, senha
  (guardada só como hash scrypt no `.env`), um nome para o endereço (`https://<nome>.local`) e, se quiser, um endereço
  próprio (ex.: `meuclaude.home`). Ele cria uma CA local e o certificado do servidor e deixa o anúncio do
  `<nome>.local` rodando como serviço. O celular entra numa **segunda porta** (443 se estiver livre, senão 4748), que
  só é publicada depois do setup: toda requisição nela exige login, e por padrão o celular **aprova e recusa pedidos
  de permissão**; mensagens, terminal (com as **Entregas**: o que cada agente terminou, com resumo e anexos) e o
  Novo agente só com `HABBLAUD_REMOTE_ALLOW`. A porta 4747 continua só no computador e sem login. **Configurações ›
  Acesso pelo celular › Sair** encerra o login daquele aparelho (uma cópia do cookie também deixa de valer). Contribuição de
  @jasminaladdn (#96).
- **Novo agente (botão + na barra do topo, opt-in com `HABBLAUD_PTY=1`):** começa uma sessão do Claude Code em
  segundo plano no computador (`claude --bg`), na pasta escolhida (os projetos recentes vêm sugeridos), com o pedido
  escrito e anexos; ela aparece no escritório e recebe mensagens e permissões pelo Habblaud. Numa pasta que o Claude
  Code ainda não conhece, abre a tela de sessão nova do app do Claude preenchida. No Docker, quem começa é o auxiliar
  do host (`npm run codex:bridge`, que agora roda também sem o Codex). Pelo celular, também precisa de `spawn` em
  `HABBLAUD_REMOTE_ALLOW`.
- **Ditado** no Novo agente e na caixa de mensagem: o navegador grava e o **Whisper local** transcreve (`whisper-cli`
  + `ffmpeg` + um modelo multilíngue); a voz não sai do computador. Sem eles, o botão não aparece.
- **Espera de até 24 h pelo escritório:** `HABBLAUD_PERMISSION_TIMEOUT` aceita até 86400 s (antes 1800, e o plugin
  cortava em 330 s). O padrão continua 5 min. Numa espera longa, sem nenhuma página que responda por 5 min (e sem o
  celular com login configurado para responder), o pedido volta ao terminal.
- **Mensagens para sessões do app desktop do Claude:** o plugin `habblaud-mensagens` também pergunta ao Habblaud nas
  sessões com `CLAUDE_CODE_ENTRYPOINT=claude-desktop` (antes só nas que tinham terminal na tela).
- Pedido esperando sem botões no escritório (o hook já devolveu ao terminal, ou a sessão abriu sem o plugin): o
  rodapé do terminal diz para responder no Claude Code (ou no Codex).

### Segurança

- Na porta remota, quem separa "do próprio computador" de "da rede" é a porta em que a conexão chegou, nunca o
  cabeçalho Host. As rotas dos hooks, dos plugins e do auxiliar do host, o terminal interativo, o editor de
  personagem e renomear salas nunca valem por ela, nem com login.
- A CA local só assina `localhost`, nomes `.local`, o endereço próprio e IPs de rede privada (`nameConstraints`
  crítico): mesmo com a chave vazada, um certificado para outro site é recusado. A chave nunca vai para o container.
- Sessão em cookie `HttpOnly`, `SameSite=Strict` e `Secure`, assinado com HMAC (trocar a senha derruba todas). Uma
  conferência de senha por vez, contada antes do scrypt; depois de 5 senhas erradas seguidas, cada tentativa espera
  de 1 s a 5 min.
- No Docker, o auxiliar do host só lê arquivos de entrega de pastas de projeto conhecidas (as que o Claude Code tem em
  `<conta>/projects`), da pasta temporária e dos anexos, e nada com cara de segredo. Arquivos e ditado usam rodadas
  com espera (o servidor só responde quando chega trabalho), em vez de perguntar a cada meio segundo.

### Corrigido

- Celular: tocar num campo de texto não dá mais zoom (o Safari do iPhone amplia campos com letra menor que 16 px).
- No timelapse, os avisos do canto ficam acima da barra de reprodução, em vez de cobrir a linha do tempo e os botões.
- Com muitas contas ou a janela estreita, os cartões de uso vão para uma segunda linha da barra superior, em vez de
  cobrir os botões da direita (zoom, Meu dia, Configurações, Ajuda).
- No celular (até 480 px), a barra superior não corta mais o logo e o botão do painel lateral: os
  contadores descem para a linha dos cartões de uso.
- "Meu dia" no celular: o seletor Demonstração | Dados reais não sai mais da tela (em francês, nem a 390 px).
- Dois pedidos de permissão do mesmo agente no mesmo instante: o detalhe do mais novo não diz mais que há outro
  pedido esperando atrás dele.
- "Meu dia": o limite de 1.000 esperas por dia vale também quando todas estão abertas (antes a lista e o arquivo do
  dia cresciam sem teto).
- Um arquivo de conversa reescrito no mesmo lugar (em vez de só crescer) volta a ser lido do começo; antes o
  conteúdo novo era ignorado ou lido a partir do meio.

## [0.10.0] - 2026-10-13

Para atualizar: `git pull` e `npm run docker:up`. A interface segue o idioma do navegador (ou Configurações › Idioma).
Os textos que o servidor monta continuam em português; para outro idioma, defina `HABBLAUD_LANG` (`en`, `es` ou `fr`)
no `.env` antes do `docker:up`. Em outubro, o tema automático já deixa o escritório no clima de Halloween; para o
visual de sempre, escolha **Nenhum** em Configurações › Aparência.

### Adicionado

- **Temas do escritório** em Configurações › Aparência: decoração em pixel art (árvores com presentes, guirlandas e
  neve nas janelas no Natal; abóboras, fantasmas, teias e morcegos no Halloween), luzes, tapetes e acessórios nos
  personagens. **Automático**, o padrão, segue o calendário: Halloween de 1º a 31 de outubro e Natal de 1º de
  novembro a 26 de dezembro (no resto do ano, o visual de sempre). **Nenhum** deixa o visual de sempre o ano todo, e
  **Natal** e **Halloween** fixam um tema. A escolha fica salva no navegador.
- **Interface em inglês, espanhol e francês.** Os textos passam por `tr()` (`shared/i18n.ts`), com o português como
  língua de origem: um texto sem tradução continua em PT. A interface segue o navegador e pode ser fixada em
  **Configurações › Idioma**. Os textos montados pelo servidor (atividades, avisos, terminal, logs e scripts de
  instalação) seguem `HABBLAUD_LANG` (`pt-BR`, `en`, `es` ou `fr`) e, sem ele, o idioma do sistema, menos o inglês
  (muita máquina e todo container vêm em inglês por padrão): para o servidor em inglês, `HABBLAUD_LANG=en`.
  `npm run i18n:check` lista os textos ainda sem tradução. O francês veio da comunidade (#67).
- **README em inglês**, com versões em português (`README.pt-BR.md`), espanhol e francês, e a linha de idiomas no
  topo de cada um.

## [0.9.0] - 2026-10-13

Para atualizar: `git pull` e `npm run docker:up`. O terminal interativo vem desligado e só funciona fora do Docker:
`npm install`, `npm run build` e `HABBLAUD_PTY=1 npm start` (leia antes o aviso em "Privacidade e segurança" no
README).

### Adicionado

- **Terminal interativo (opt-in, `HABBLAUD_PTY=1`):** o Claude Code de verdade numa janela do escritório, com abas para
  os agentes do mesmo projeto. **Nova sessão** abre um Claude Code na pasta da sala; **Assumir daqui** encerra a sessão
  aberta noutro terminal e continua a mesma conversa aqui (`claude --resume`); **Encerrar** e o X das abas fecham a
  sessão, aqui ou noutro terminal. Só para sessões do Claude Code (nem Codex nem demo). Antes de encerrar um processo de
  fora, o Habblaud confere que o PID ainda é aquele Claude Code. Usa `node-pty` e `@xterm/headless` (dependências
  opcionais); a tela volta inteira ao reconectar ou trocar de aba, com os modos que o Claude ligou. Ao iniciar, abre
  um terminal de teste: se o `node-pty` ou o `claude` não funcionarem, o recurso fica desligado, com o motivo no log
  (no macOS, antes ele corrige a permissão de execução que falta no `spawn-helper` do `node-pty` 1.1.0).
- **Abas e atalho do terminal:** a janela de terminal ganhou abas com os agentes principais do mesmo projeto (com o
  começo do que cada um faz), e a lista lateral, um atalho ao lado de cada agente que abre o terminal dele. Com um
  terminal aberto, clicar noutro agente da lista troca a janela para o dele. Valem também para o terminal ao vivo, com
  o interativo desligado.

### Corrigido

- Mensagem mandada pelo escritório não vai mais para a conversa errada: se o agente trocar de conversa (`/clear`,
  `/resume` ou outro thread no Codex) antes de buscá-la, ela falha com o motivo em vez de entrar na conversa nova.
- As tarefas antigas e seus estados são preservados ao recuperar sessões com histórico longo que ganharam novas tarefas.
- O detalhe da atividade não mostra mais o segredo de webhooks (Slack, Discord e Telegram) nem de tokens `npm_` e
  `hf_` colados num comando.
- Mensagens ao Codex no Docker agora são entregues uma por vez por sessão e confirmadas individualmente, reduzindo
  falhas prematuras e reenvios duplicados.
- Listas de tarefas malformadas do Claude Code não interrompem a leitura; o escritório preserva as demais atividades
  do mesmo lote, inclusive nos subagentes.
- Uma imagem do Codex gravada no Windows (disco `C:` ou pasta de rede `\\servidor\...`) aparecia com o caminho
  errado na atividade e no terminal (`/C:/...`, ou a pasta sem o servidor). Agora o caminho é o do arquivo de origem.
- Salvar um personagem ou voltar ao sorteio não fecha mais outra edição aberta enquanto a resposta chega, nem mostra
  nela um erro da edição anterior.
- Uma linha enorme numa conversa, ou uma linha que nunca fechava, ficava inteira na memória e a leitura
  ia ficando mais lenta. Uma linha acima de 8 MB agora é ignorada, e o Habblaud segue na linha seguinte.
- Sessões do Codex revertidas passam a mostrar o turno atual no escritório e no terminal, mesmo quando o arquivo da
  conversa anterior continua no disco.
- No timelapse, a linha do tempo do agente deixa de mostrar o que aconteceu depois do momento reproduzido quando se
  volta no tempo. Uma resposta de histórico que ainda estava a caminho também não entra durante o replay.
- No timelapse, os tempos dos painéis acompanham a reprodução e ficam parados ao pausar, junto com o escritório e o
  selo do replay.
- O feed pausado guarda só os 50 eventos mais recentes e libera os dados de sessões antigas, mantendo a contagem de
  novidades.
- No timelapse, as setas no controle de velocidade passam a trocar a velocidade, em vez de mover a câmera do escritório.
- O escritório evita conexões ao vivo duplicadas e libera os recursos de rede e fontes ao ser fechado.
- `usage:install`, `hooks:install`, `mod:install` e `codex:install` param quando o arquivo de configuração muda
  no meio da instalação, em vez de apagar essa edição (ela também sumia do backup). Rode o comando de novo; o
  backup passa a ser o arquivo que foi substituído.

## [0.8.0] - 2026-10-09

Para atualizar: `git pull` e `npm run docker:up`. Renomear salas e editar o personagem funcionam só pelo próprio
computador (a mesma trava do terminal). Os nomes das salas ficam em `rooms.json` e os personagens em `names.json`, na
pasta de dados do Habblaud; voltar para a 0.7 faz os personagens escolhidos sumirem na primeira gravação.

### Adicionado

- A lista lateral e a dica do personagem mostram o título da sessão (nos subagentes, a tarefa) embaixo do nome. Na
  lista, o agente principal parado há 1 minuto ou mais mostra **ocioso 12 min** no lugar de "Principal"; na dica, o
  estado vem com há quanto tempo ele está assim (**há 12 min**).
- **Janelas móveis:** o terminal e a gaveta do agente se soltam do lugar arrastando pela barra, mudam de tamanho por
  qualquer borda ou quina e voltam ao lugar com um duplo clique na barra. O terminal ganha o botão **Expandir na tela
  toda**. Posição e tamanho ficam guardados no navegador; em tela estreita tudo continua fixo. Solta, a gaveta deixa de
  reservar a lateral do escritório.
- **Reordenar a lista lateral:** arrastar a linha de um agente principal muda a ordem dos agentes da sala, e arrastar
  o cabeçalho de uma sala muda a ordem das salas (no prédio elas ficam onde estão). A ordem fica guardada no
  navegador; a dos agentes vai pela sessão do Claude Code e sobrevive a retomar a sessão.
- **Renomear sala:** botão direito numa sala (na lista lateral ou no escritório) abre um campo para dar outro nome a
  ela; vazio volta ao nome da pasta. O nome fica no servidor (`rooms.json`, na pasta de dados do Habblaud), por pasta:
  vale em qualquer navegador e sobrevive a reinícios. Na gaveta da sala, um lápis ao lado do nome abre o mesmo campo.
  Só pelo próprio computador; as salas de demonstração não mudam.
- **Editar o personagem de um projeto.** Nos detalhes do agente principal, o lápis ao lado do nome abre um editor
  com o nome, **Sortear** e as peças (pele, cabelo, barba, olhos, roupa, sapatos e acessório), com prévia. A escolha
  vale para o projeto: a próxima sessão na mesma sala chega com o mesmo personagem, e **Voltar ao sorteio** desfaz.
  Só funciona pelo próprio computador, como o terminal.

### Alterado

- A linha do tempo do agente mostra os 15 itens mais recentes, com **Mostrar mais** (mais 15 a cada clique, até
  os 200 guardados) e **Mostrar menos** (volta aos 15). Antes eram 80 de uma vez.

### Corrigido

- No Windows, as mensagens ao Codex procuravam `codex` no PATH e achavam o script que o npm instala ao lado do
  executável: o Habblaud dizia que as mensagens estavam ligadas, mas cada entrega falhava, porque o script não roda
  sem shell. Agora a busca é pelo `codex.exe`. Com o Codex instalado só pelo npm, aponte `HABBLAUD_CODEX_BIN` para um
  `codex.exe`.
- No Windows, o comando de statusline que já existia antes do `npm run usage:install` (o Habblaud o guarda e
  continua rodando) era executado pelo `cmd.exe`, e o que funcionava no Claude Code (aspas simples, variáveis, pipes)
  quebrava. Agora ele roda no Git Bash, como no Claude Code: o de `CLAUDE_CODE_GIT_BASH_PATH` ou o da instalação do
  Git. Sem o Git Bash, continua no `cmd.exe`.
- No Windows, os instaladores (`usage:install`, `hooks:install`, `codex:install` e `mod:install`) mostravam os
  caminhos da pasta do usuário por inteiro (`C:\Users\...`) em vez de `~/...`.
- A suíte de testes (`npm test`) passa no Windows: os testes que supunham caminhos, shell ou permissões do Linux e do
  macOS agora valem nos três sistemas, e os poucos que dependem de algo que o Windows não tem são pulados nele.

## [0.7.0] - 2026-10-09

Para atualizar: `git pull` e `npm run docker:up` (o Codex aparece sozinho, se houver uma pasta `~/.codex`). Para ver o
Codex ao vivo e aprovar pelo escritório: `npm run codex:install` e aprove os hooks do Habblaud em `/hooks` no Codex
(reinicie o Codex antes, se ele estava aberto). Com o Habblaud no Docker, para mandar mensagens ao Codex deixe
`npm run codex:bridge` rodando no Mac.

### Adicionado

- **Codex no escritório.** As sessões do Codex da OpenAI (a CLI `codex` e o app) entram no escritório como as do
  Claude Code: cada projeto é uma sala (a mesma do Claude Code, quando os dois estão no mesmo projeto), cada sessão um
  personagem com o selo **CODEX**, com atividade, subagentes, terminal, histórico, uso de 5 horas e semanal (com a
  idade dos números e "sem cota" quando acabam os créditos) e o Meu dia (só tokens: o Codex não informa custo). Sem
  instalar nada, o Habblaud lê os arquivos do Codex (`~/.codex`, `CODEX_HOME` ou `~/.codex*`; `HABBLAUD_CODEX_DIRS`
  escolhe as pastas e `HABBLAUD_CODEX=0` desliga). Uma sessão entra com a primeira mensagem, que é quando o Codex diz
  a pasta do projeto (uma CLI aberta e ainda sem conversa não aparece). No Docker, só `sessions/`,
  `archived_sessions/` e `thread-writer-locks/` são montadas, somente leitura.
- **Codex ao vivo e aprovar pelo escritório:** `npm run codex:install` acrescenta os hooks do Habblaud no
  `~/.codex/hooks.json` (com backup; os hooks de outros apps ficam no mesmo lugar) e, depois de aprová-los em `/hooks`
  no Codex, a atividade é a de agora (e não só quando cada passo termina) e os pedidos de aprovação esperam a sua resposta no
  escritório por até 25 s (`-- --espera <s>`) antes de irem ao terminal. `codex:status` confere e `codex:uninstall`
  tira.
- **Mensagens ao Codex** pela mesma caixa **Mandar mensagem**, via `codex queue` (entram quando a sessão termina o que
  está fazendo). No Docker, deixe `npm run codex:bridge` rodando no Mac.

### Alterado

- Uma pasta do Codex nunca vira conta do Claude Code, nem listada em `HABBLAUD_CLAUDE_DIRS` ou `CLAUDE_CONFIG_DIR`; o
  servidor e o `docker:up` avisam.
- Com quatro contas ou mais, os cartões de uso do topo ficam mais estreitos e os botões de zoom somem até 1700 px de
  largura, para não invadir os botões da direita.

## [0.6.0] - 2026-10-09

Para atualizar: `git pull`, `npm run docker:up` e `npm run mod:install` (traz o plugin de permissões novo e o de
mensagens); nas sessões já abertas, `/reload-plugins`.

### Adicionado

- **Responder as perguntas do agente pelo escritório.** Quando o agente faz uma pergunta (`AskUserQuestion`), o cartão
  de perguntas mostra cada uma com as opções e as descrições: escolha uma (ou várias, quando a pergunta deixa),
  escreva a sua em "Outro" ou recuse. Como nas permissões, o diálogo continua no terminal e vale o que você responder
  primeiro; a tecla `P` e o contador "precisam de você" também levam às perguntas. Precisa do plugin
  `habblaud-permissoes` desta versão.
- **Mandar mensagens aos agentes pelo escritório.** Os detalhes de cada agente principal ganham a seção "Mandar
  mensagem": o texto entra na sessão como se você tivesse digitado no terminal dela (com o agente ocupado, entra
  quando ele terminar o turno), e a caixa mostra se a mensagem está na fila, foi entregue ou não. Vem de um plugin
  novo, `habblaud-mensagens` (Claude Code 2.1.287+), instalado pelo `npm run mod:install` (`-- --sem-mensagens` deixa
  de fora); o `npm run docker:up` não o instala sozinho, só avisa. Segue a trava do terminal (só acesso local) e
  `HABBLAUD_MENSAGENS=0` desliga. Leia o aviso em "Privacidade e segurança" no README: qualquer programa desta máquina
  consegue mandar mensagem às sessões que têm o plugin.

### Alterado

- **O terminal (tecla `T`) aceita digitação.** Deixou de ser "somente leitura": nos agentes principais, o rodapé
  virou a caixa de mensagem (`Enter` manda, `Shift+Enter` quebra a linha). Subagentes e sessões do histórico continuam
  só para ler.
- `npm run mod:install`, `mod:status` e `mod:uninstall` cuidam também do plugin `habblaud-mensagens`, e o
  `mod:status` diz se o Habblaud está com as mensagens ligadas.

## [0.5.0] - 2026-10-09

### Adicionado

- O cartão "Precisa de você" mostra as perguntas do `AskUserQuestion` completas, com as opções e as descrições
  (até 4 perguntas, com 6 opções cada). É só para ler: a resposta continua sendo dada no Claude Code.
- Verificação automática no GitHub (Actions): a cada push na `main` e a cada pull request, o projeto roda
  `typecheck`, testes e build no Node 22.12, a versão mínima que o `package.json` declara.

### Corrigido

- Quando um arquivo de transcript era apagado e outro, maior, era criado no lugar, o Habblaud podia não perceber a
  troca: alguns sistemas de arquivos reaproveitam o número (inode) do arquivo apagado, e só o inode era comparado.
  Agora também contam o momento de criação do arquivo (quando o sistema o informa) e o começo dele, e a leitura
  recomeça do início do arquivo novo.
- No Windows, com o Node 23 até o 24.19, o hook do plugin `habblaud-permissoes` caía ao sair (código 0xC0000409,
  um bug do Node: nodejs/node#56645) logo depois de receber a resposta do escritório. A decisão chegava antes da
  queda, mas sem decisão (como em "Responder no terminal") a sessão podia registrar um erro do hook. Agora o hook
  sai sem cair.
- O `npm install` alterava o `package-lock.json` (o do repositório estava desatualizado em relação ao
  `package.json`), e por isso o `git pull` da versão seguinte parava com "Your local changes … would be
  overwritten". Agora o arquivo fica igual. Quem já tem a alteração roda uma vez `git checkout -- package-lock.json`
  antes do `git pull`.
- No Windows, o mod não gravava o uso de 5 horas e semanal quando o `HOME` não estava definido (o normal fora do Git
  Bash): agora usa o `USERPROFILE`. E um `CLAUDE_CONFIG_DIR` com `\` (ex.: `C:\Users\voce\.claude-conta2`) virava um
  nome de arquivo inválido; agora dá a mesma conta, inclusive com o Habblaud no Docker.

## [0.4.0] - 2026-10-08

### Alterado

- **O CodeTown agora se chama Habblaud.** O nome muda em toda parte: interface, logotipo, placa da recepção, totem da
  entrada, prévia de link, repositório (`github.com/marmottajr/habblaud`), marketplace e plugins do Claude Code
  (`habblaud` e `habblaud-permissoes`, com o comando `/habblaud`), variáveis de ambiente (`HABBLAUD_*`), pasta de
  estado (`~/.habblaud`) e Docker (container e imagem `habblaud`, volume `habblaud-data`).
- Para quem vem do CodeTown: rode `npm run mod:install` uma vez (troca o marketplace e os plugins antigos pelos novos
  em cada conta) e `npm run docker:up` (tira o container antigo e copia os nomes, a linha do tempo e as estatísticas
  do volume `codetown_codetown-data` para o novo, sem apagar o antigo). A pasta `~/.codetown` e as preferências e
  moedinhas guardadas no navegador passam para os nomes novos sozinhas. As variáveis `CODETOWN_*` não valem mais:
  renomeie para `HABBLAUD_*` no `.env` (o servidor e o `docker:up` avisam). Detalhes no README, em
  "Vindo do CodeTown".

## [0.3.2] - 2026-10-08

### Corrigido

- Quando um terminal fechava e a sala dele era desmontada, ficava um jardim no meio do prédio, entre salas. Agora a
  sala mais distante se muda para a vaga: é montada lá, ainda apagada; o primeiro a chegar acende a luz e cada um
  volta para a mesma mesa. O endereço antigo apaga e é desmontado, e o prédio encolhe. Uma sala que abre ocupa a
  primeira vaga livre, e a carga inicial já vem sem buracos.
- Quem estava a caminho de algo que deixou de existir, como o bebedouro de uma coluna do corredor que sumiu quando o
  prédio encolheu, era teletransportado. Agora muda de plano e segue andando.

## [0.3.1] - 2026-10-08

### Corrigido

- Quem cochilava na mesa (ocioso há mais de 10 minutos) e levantava para uma roda, uma festa ou um passeio saía
  andando com o "zzz" na cabeça. Agora o "zzz" só aparece enquanto o personagem dorme.

## [0.3.0] - 2026-10-08

### Adicionado

- **Mod do Habblaud para o Claude Code** (2.1.287 ou mais novo): `npm run mod:install` instala, em cada conta, o
  marketplace desta pasta com o mod `habblaud` (uso de 5 horas e semanal ao vivo, uma linha no terminal quando outra
  sessão precisa de você e o comando `/habblaud`) e o plugin `habblaud-permissoes` (responder permissões pelo
  escritório; `-- --sem-permissoes` deixa de fora). `npm run mod:status` mostra o que cada conta tem e
  `npm run mod:uninstall` tira tudo. O `npm run docker:up` atualiza o mod de quem já instalou.

### Mudado

- O tap de statusline (`npm run usage:install`) e o hook de permissão (`npm run hooks:install`) viram o jeito antigo,
  para o Claude Code anterior ao 2.1.287. O `npm run mod:install` tira os dois da conta (com backup), porque o mod faz
  o mesmo. A interface e o README passam a ensinar o `npm run mod:install`.
- O script do hook de permissão mudou para `mod/habblaud-permissoes/hooks/permission-hook.mjs`. O caminho antigo
  (`scripts/permission-hook.mjs`) virou um atalho, então quem instalou o hook antes continua funcionando.
- Em Contas e uso, a origem dos números diz quando vêm do mod ("ao vivo (mod do Habblaud)").
- O leitor do uso ao vivo ignora um arquivo lido pela metade e fica com o último número bom, em vez de esconder a
  conta por um ciclo.

## [0.2.0] - 2026-10-08

Primeira versão publicada.

### Adicionado

- **Versão e atualizações:** a versão em uso aparece na barra superior e em Configurações › Sobre. A cada 6 horas o
  Habblaud confere as releases no GitHub; quando sai uma versão nova, aparece o selo **Nova versão**, com um aviso e o
  link do que mudou. `HABBLAUD_UPDATE_CHECK=0` desliga a consulta.
- **Meu dia** (tecla M): para onde foi o tempo dos agentes, quanto tempo esperaram você, tokens e custo, com 30 dias
  de histórico.
- **GitHub no escritório:** PR aberto ou mergeado e release publicada viram festa na sala; CI vermelho liga o alarme,
  até um CI verde.
- **Responder pelo escritório** (tecla P): com o hook instalado (`npm run hooks:install`), aprovar, recusar ou
  "sempre permitir" pedidos de permissão sem ir ao terminal. Só com acesso local.
- **Timelapse do dia** (tecla L): o escritório reproduz o dia em alta velocidade.
- **Terminal somente leitura** (tecla T): a conversa de cada agente, ao vivo, no estilo do Claude Code, com busca,
  filtro, botão de copiar e histórico das sessões dos últimos 7 dias. Só com acesso local.
- **Dia e noite** pela hora local e **sons** sintetizados no navegador (desligados por padrão).
- **Vida social:** quem está à toa se junta em rodas (TV, videogame, pingue-pongue, papo na copa, jokenpô valendo
  moedinhas), com personalidades, amizades e rivalidades.
- **Esperando o shell:** o agente que espera um comando longo fica na mesa com a ampulheta, e a espera vira uma gag.
- Forks de sessão aparecem no escritório.
- A página aberta se recarrega sozinha quando o servidor passa a servir outra versão.
- O container usa o fuso horário do computador.
- **O escritório:** cada projeto aberto no Claude Code vira uma sala e cada sessão, um personagem com nome próprio.
  Subagentes chegam, trabalham e entregam ao principal. Mostra as duas contas, com o uso de 5 horas e semanal de
  cada uma (tap de statusline), além de feed de atividade, avisos e modo demonstração. Roda no Node ou no Docker local.

[Não lançado]: https://github.com/marmottajr/habblaud/compare/v1.0.3...HEAD
[1.0.3]: https://github.com/marmottajr/habblaud/compare/v1.0.2...v1.0.3
[1.0.2]: https://github.com/marmottajr/habblaud/compare/v1.0.1...v1.0.2
[1.0.1]: https://github.com/marmottajr/habblaud/compare/v1.0.0...v1.0.1
[1.0.0]: https://github.com/marmottajr/habblaud/compare/v0.11.0...v1.0.0
[0.11.0]: https://github.com/marmottajr/habblaud/releases/tag/v0.11.0
[0.10.0]: https://github.com/marmottajr/habblaud/releases/tag/v0.10.0
[0.9.0]: https://github.com/marmottajr/habblaud/releases/tag/v0.9.0
[0.8.0]: https://github.com/marmottajr/habblaud/releases/tag/v0.8.0
[0.7.0]: https://github.com/marmottajr/habblaud/releases/tag/v0.7.0
[0.6.0]: https://github.com/marmottajr/habblaud/releases/tag/v0.6.0
[0.5.0]: https://github.com/marmottajr/habblaud/releases/tag/v0.5.0
[0.4.0]: https://github.com/marmottajr/habblaud/releases/tag/v0.4.0
[0.3.2]: https://github.com/marmottajr/habblaud/releases/tag/v0.3.2
[0.3.1]: https://github.com/marmottajr/habblaud/releases/tag/v0.3.1
[0.3.0]: https://github.com/marmottajr/habblaud/releases/tag/v0.3.0
[0.2.0]: https://github.com/marmottajr/habblaud/releases/tag/v0.2.0
