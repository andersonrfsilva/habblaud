# Plano 164: a página aberta de fora do computador não dá instruções de operador ao cliente

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. O revisor cuida de
> `plans/README.md`.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat c8fd8c83..HEAD -- server/http/remote.ts server/http/app.ts server/http/sessions.ts server/http/remote.test.ts client/src/ui/overlays.ts client/src/ui/provider.ts client/src/ui/provider.test.ts client/src/ui/composer-model.ts client/src/ui/composer-model.test.ts client/src/ui/composer.ts client/src/ui/permission.ts client/src/ui/terminal.ts client/src/ui/terminal.test.ts client/src/ui/drawer.ts client/src/ui/history.ts client/src/ui/index.ts client/src/ui/version.ts client/src/ui/version.test.ts client/src/ui/timelapse.ts client/src/ui/settings.ts client/src/ui/usage.ts shared/locales CHANGELOG.md`
> Se algum arquivo mudou desde `c8fd8c83`, compare os trechos de "Estado atual" com o código vivo. Se não baterem,
> é PARADA.

## Status

- **Prioridade**: P1 · **Esforço**: M · **Risco**: LOW (só textos e a visibilidade de um botão; o dono no
  computador continua vendo os textos de hoje)
- **Depende de**: nenhum · **Categoria**: bug
- **Planejado em**: commit `c8fd8c83`, 2026-11-26 (auditoria de lançamento comercial do Habblaud/Zaplaud)

## Por que importa

O cliente do serviço hospedado (tenant do omp-tenant) abre o Habblaud pela porta remota, atrás do Traefik, com
`HABBLAUD_SEM_MARCA=1`, `HABBLAUD_UPDATE_CHECK=0`, `HABBLAUD_WORLD=0` e só agentes ZeroClaw. Hoje ele lê textos
escritos para quem instalou o servidor. A tela de entrada manda usar a senha "que você escolheu no npm run
remote:setup". O aviso de servidor fora do ar manda rodar `npm run dev`. Recursos negados citam
`HABBLAUD_REMOTE_ALLOW`, e as Configurações citam `HABBLAUD_UPDATE_CHECK=0` e `HABBLAUD_LANG`. O escritório vazio
oferece "Ver demonstração", e o servidor recusa esse pedido pela porta remota. Também manda "abrir o Claude Code em
qualquer projeto", o que um cliente ZeroClaw não consegue fazer. O cliente pagante não consegue seguir nenhuma dessas
instruções.

Quando este plano estiver pronto, o cliente hospedado só vê textos que consegue seguir. Quando não há o que fazer,
o texto diz o que está indisponível e manda falar com quem forneceu o acesso. O dono, no próprio computador
(`localhost`), continua vendo os textos de operador de hoje.

## Estado atual

### Os dois gatilhos que já existem (não crie um terceiro)

- **Porta remota**: o cliente sabe pelo `GET /api/access` (`server/http/app.ts:490-507`, campo `remote`). A página
  lê o valor com `access()` (`client/src/net/access.ts:40-42`). Sem resposta do servidor, `fallbackAccess`
  (`access.ts:26-29`) devolve `remote: false` e `local` = "hostname é loopback". No servidor, `isRemote(req)`.
- **Modo sem marca**: `HABBLAUD_SEM_MARCA=1` liga `isNeutralBrand()` (`shared/i18n.ts:104-117`). No servidor, o
  valor vem do ambiente. No navegador, `client/src/main.ts:26-29` o lê do `/api/health` antes de importar o app.
  Por isso, chamar `isNeutralBrand()` no nível do módulo ou num construtor já devolve o valor certo. O omp-tenant
  liga essa variável em todo tenant (`omp-tenant/bin/omp-tenant:340`). `unbrand` (`shared/i18n.ts:126-135`) só
  tira o nome da ferramenta e `(npm run x)` entre parênteses. Não tira `HABBLAUD_*` nem `npm run` solto.

**Regra deste plano**:

- **Errado para qualquer pessoa fora do computador**, inclusive o dono no celular (mandar abrir `localhost`, rodar
  `npm`, responder no terminal): use `access().remote`. Nas duas faixas de "servidor fora do ar", use
  `!access().local`, porque elas aparecem antes de o `/api/access` responder, e só o fallback por hostname acerta.
- **Certo para o dono no celular e errado para o cliente hospedado** (nome de variável que só o dono configura, e
  o `remote:setup` da tela de entrada): use `isNeutralBrand()`.
- **Depende do tipo de agente, não de quem acessa** (escritório vazio e passo a passo de uso só com ZeroClaw): use
  o `provider` das contas (`providerOf`).
- Não crie flag nova.

Textos novos não citam variável, comando, porta nem endereço. Quando o usuário não tem o que fazer, eles terminam
com "fale com quem forneceu o seu acesso".

### Configuração do tenant (lida em `omp-tenant/bin/omp-tenant:333-345`, só leitura)

`HABBLAUD_SEM_MARCA=1`, `HABBLAUD_UPDATE_CHECK=0`, `HABBLAUD_WORLD=0`, `HABBLAUD_OMP=0`, `HABBLAUD_CODEX=0`,
`HABBLAUD_IN_DOCKER=0`, `HABBLAUD_REMOTE_ALLOW=terminal,permissions,messages` e `HABBLAUD_REMOTE_INSECURE_HTTP=1`
atrás do Traefik, portanto sem CA para baixar. O perfil do ZeroClaw tem `level = "full"` e
`require_approval_for_medium_risk = false` (linhas 996-1002), então o tenant quase nunca recebe pedido de aprovação.

### Inventário: textos que mudam

| # | Arquivo:linha | Texto de hoje (resumido) | Quem vê hoje | Gatilho | Texto novo (PT) |
|---|---|---|---|---|---|
| 1 | `server/http/remote.ts:537` | "Acesso pelo celular. Entre com o usuário e a senha que você escolheu no npm run remote:setup." | toda tela de entrada (porta remota) | `isNeutralBrand()` | "Entre com o usuário e a senha do seu acesso." |
| 2 | `server/http/app.ts:328-329` (`denied`, usado em 22 rotas: `rg -n "denied\(req" server/http/app.ts`) | "não liberado no acesso remoto (veja HABBLAUD_REMOTE_ALLOW)" | 403 de recurso não liberado na porta remota | `isNeutralBrand()` | "não liberado neste acesso" |
| 3 | `server/http/app.ts:933` (`/api/demo`) | o mesmo texto do #2 | 403 da porta remota | `isNeutralBrand()` | o mesmo do #2 |
| 4 | `server/http/sessions.ts:34` | o mesmo texto do #2 | 403 do histórico na porta remota | `isNeutralBrand()` | o mesmo do #2 |
| 5 | `client/src/ui/overlays.ts:52` (splash) | "O servidor do Habblaud não responde. Confira se ele está rodando (npm run dev ou npm start); seguimos tentando." | qualquer página sem servidor | `!access().local` | "O servidor do Habblaud não responde; seguimos tentando. Se continuar, fale com quem forneceu o seu acesso." |
| 6 | `client/src/ui/overlays.ts:177` (faixa) | "O servidor do Habblaud não responde. Confira se ele está rodando (npm run dev ou npm start)." | idem | `!access().local` | "O servidor do Habblaud não responde. Se continuar, fale com quem forneceu o seu acesso." |
| 7 | `client/src/ui/overlays.ts:95,114` | botão "Ver demonstração" (escondido só com `store.mock`) | escritório vazio; o servidor recusa pela porta remota (`app.ts:930-934`) | `access().remote` | sem texto: esconder, como `settings.ts:365` já faz |
| 8 | `client/src/ui/provider.ts:140-149` (`emptyOfficeHint`) | "Abra o Claude Code em qualquer projeto e veja seu agente chegar." (sem marca: "Abra o agente…") | escritório vazio | todas as contas `zeroclaw` | "Chame um agente pelo Elenco, no topo da tela, e veja ele chegar." |
| 9 | `client/src/ui/composer-model.ts:45` | "Para mandar mensagens por aqui, abra o Habblaud por http://localhost (ou 127.0.0.1)" | caixa de mensagem sem `messages` liberado | `remote` (campo novo de `ComposerEnv`, vindo de `access().remote`) | "Mandar mensagens por aqui não está liberado neste acesso" |
| 10 | `client/src/ui/composer-model.ts:46` | "Esta sessão ZeroClaw está indisponível: confira a conexão no servidor" (sem marca: "Esta sessão agente…") | sessão ZeroClaw sem `canMessage` | `isNeutralBrand()` | "Esta sessão está indisponível agora. Se continuar, fale com quem forneceu o seu acesso." |
| 11 | `client/src/ui/composer-model.ts:144` (`timeoutError('zeroclaw')`) | "sem notícia da entrega: confira a conversa no ZeroClaw; não reenvie sem conferir" | entrega ZeroClaw sem confirmação | `isNeutralBrand()` | "sem notícia da entrega: confira a conversa antes de reenviar" |
| 12 | `client/src/ui/permission.ts:252` (aplicado em `:396`) | "Para responder por aqui, abra o Habblaud por http://localhost (ou 127.0.0.1). Por enquanto, responda no terminal." | cartão de permissão sem `permissions` liberado | `access().remote` | "Responder por aqui não está liberado neste acesso." |
| 13 | `client/src/ui/permission.ts:498` | "Não foi possível falar com o Habblaud. Responda no terminal." | falha de rede ao responder | `access().remote` | "Não foi possível falar com o Habblaud. Tente de novo." |
| 14 | `client/src/ui/terminal.ts:58` (`TERMINAL_UNAVAILABLE_HINT`, usado em `drawer.ts:820`, `history.ts:241,280,281,302`, `index.ts:507`) | "O terminal só fica disponível quando o Habblaud roda com acesso local (bind 127.0.0.1)" | sem terminal liberado | `access().remote` | "O terminal não está liberado neste acesso" |
| 15 | `client/src/ui/drawer.ts:819` | "O terminal não está liberado no acesso remoto (HABBLAUD_REMOTE_ALLOW)." | porta remota sem `terminal` | `isNeutralBrand()` | o mesmo do #14 |
| 16 | `client/src/ui/terminal.ts:59` (aplicado em `:1445`) | "Não foi possível abrir o terminal. O recurso só funciona no acesso local, com o agente ainda aberto." | falha ao abrir o terminal; o tenant tem terminal liberado | `access().remote` | "Não foi possível abrir o terminal. O agente pode já ter saído do escritório." |
| 17 | `client/src/ui/terminal.ts:60` (aplicado em `:1445`) | "Não foi possível abrir a sessão. O histórico só funciona no acesso local, com o transcript ainda no disco." | idem, no histórico | `access().remote` | "Não foi possível abrir a sessão. A conversa pode não estar mais disponível." |
| 18 | `client/src/ui/version.ts:42` | "Verificação de versão nova desligada (HABBLAUD_UPDATE_CHECK=0)." | Configurações › Sobre; **todo tenant** (`UPDATE_CHECK=0`) | `isNeutralBrand()` | "Verificação de versão nova desligada neste servidor." |
| 19 | `client/src/ui/timelapse.ts:247` | "A gravação está desligada neste servidor (HABBLAUD_TIMELINE=0) e não há dias gravados." | timelapse sem gravação | `isNeutralBrand()` | "A gravação está desligada neste servidor e não há dias gravados." |
| 20 | `client/src/ui/settings.ts:209` | "Os textos das atividades vêm do servidor: seguem HABBLAUD_LANG ou o idioma do sistema onde o Habblaud roda (o inglês, só com HABBLAUD_LANG=en)." | Configurações › Idioma; **todo tenant** | `isNeutralBrand()` | "Os textos das atividades vêm do servidor e seguem o idioma configurado nele." |
| 21 | `client/src/ui/usage.ts:603` (botão "Como ativar") e `:685` (passo a passo `npm run mod:install`, `npm run usage:install` e `/usage` de `USAGE_SETUP_STEPS`, `usage.ts:43-53`) | passo a passo do Claude Code | cartão de uso de conta ZeroClaw sem `usage.quota` (antes da 1ª leitura da cota, ou quando ela falha) | `providerOf(a) === 'zeroclaw'` | sem texto: esconder o botão e o passo a passo, como já se faz no omp |

Traduções dos textos novos (vão para `shared/locales/en.ts`, `es.ts` e `fr.ts`; a chave é o texto PT exato):

| PT (chave) | EN | ES | FR |
|---|---|---|---|
| Entre com o usuário e a senha do seu acesso. | Sign in with the username and password for your access. | Entra con el usuario y la contraseña de tu acceso. | Connectez-vous avec le nom d'utilisateur et le mot de passe de votre accès. |
| não liberado neste acesso | not allowed for this access | no permitido en este acceso | non autorisé pour cet accès |
| O servidor do Habblaud não responde; seguimos tentando. Se continuar, fale com quem forneceu o seu acesso. | The Habblaud server isn't responding; we keep trying. If it continues, contact whoever provided your access. | El servidor de Habblaud no responde; seguimos intentando. Si continúa, habla con quien te dio el acceso. | Le serveur Habblaud ne répond pas ; nous continuons d'essayer. Si cela continue, contactez la personne qui vous a fourni l'accès. |
| O servidor do Habblaud não responde. Se continuar, fale com quem forneceu o seu acesso. | The Habblaud server isn't responding. If it continues, contact whoever provided your access. | El servidor de Habblaud no responde. Si continúa, habla con quien te dio el acceso. | Le serveur Habblaud ne répond pas. Si cela continue, contactez la personne qui vous a fourni l'accès. |
| Chame um agente pelo Elenco, no topo da tela, e veja ele chegar. | Call an agent from the Cast, at the top of the screen, and watch it arrive. | Llama a un agente desde el Elenco, arriba en la pantalla, y míralo llegar. | Appelez un agent depuis la Distribution, en haut de l'écran, et regardez-le arriver. |
| Mandar mensagens por aqui não está liberado neste acesso | Sending messages from here isn't enabled for this access | Enviar mensajes desde aquí no está habilitado en este acceso | L'envoi de messages d'ici n'est pas autorisé pour cet accès |
| Esta sessão está indisponível agora. Se continuar, fale com quem forneceu o seu acesso. | This session is unavailable right now. If it continues, contact whoever provided your access. | Esta sesión no está disponible ahora. Si continúa, habla con quien te dio el acceso. | Cette session est indisponible pour l'instant. Si cela continue, contactez la personne qui vous a fourni l'accès. |
| sem notícia da entrega: confira a conversa antes de reenviar | no delivery update: check the conversation before resending | sin noticias de la entrega: revisa la conversación antes de reenviar | aucune nouvelle de la livraison : vérifiez la conversation avant de renvoyer |
| Responder por aqui não está liberado neste acesso. | Answering from here isn't enabled for this access. | Responder desde aquí no está habilitado en este acceso. | Répondre d'ici n'est pas autorisé pour cet accès. |
| Não foi possível falar com o Habblaud. Tente de novo. | Couldn't reach Habblaud. Try again. | No se pudo hablar con Habblaud. Inténtalo de nuevo. | Impossible de joindre Habblaud. Réessayez. |
| O terminal não está liberado neste acesso | The terminal isn't enabled for this access | La terminal no está habilitada en este acceso | Le terminal n'est pas autorisé pour cet accès |
| Não foi possível abrir o terminal. O agente pode já ter saído do escritório. | Couldn't open the terminal. The agent may have already left the office. | No se pudo abrir la terminal. Puede que el agente ya haya salido de la oficina. | Impossible d'ouvrir le terminal. L'agent a peut-être déjà quitté le bureau. |
| Não foi possível abrir a sessão. A conversa pode não estar mais disponível. | Couldn't open the session. The conversation may no longer be available. | No se pudo abrir la sesión. Puede que la conversación ya no esté disponible. | Impossible d'ouvrir la session. La conversation n'est peut-être plus disponible. |
| Verificação de versão nova desligada neste servidor. | New version check is off on this server. | Búsqueda de versiones nuevas desactivada en este servidor. | Vérification des nouvelles versions désactivée sur ce serveur. |
| A gravação está desligada neste servidor e não há dias gravados. | Recording is off on this server and there are no recorded days. | La grabación está desactivada en este servidor y no hay días grabados. | L'enregistrement est désactivé sur ce serveur et aucun jour n'est enregistré. |
| Os textos das atividades vêm do servidor e seguem o idioma configurado nele. | Activity texts come from the server and follow the language set there. | Los textos de actividad vienen del servidor y siguen el idioma configurado en él. | Les textes d'activité viennent du serveur et suivent la langue qui y est configurée. |

Nenhum texto antigo sai do código, porque o dono continua vendo todos eles. Por isso nenhuma tradução é apagada.
`--strict` falha se faltar ou sobrar tradução.

### Inventário: textos que ficam (não mexa)

| Arquivo:linha | Texto | Por que fica |
|---|---|---|
| `server/http/remote.ts:497` | CA "(confira a impressão digital que o npm run remote:setup mostrou)" | Só aparece com CA (`caDownload`, `remote.ts:604,693`). O tenant usa HTTP atrás do Traefik e não tem CA. É certo para o dono. |
| `server/http/remote.ts:86-94`, `server/remote/tls.ts:238,299` | avisos de `remote:setup` | Vão só para o log ou o CLI do dono. |
| `server/http/app.ts:442` e `client/src/ui/world/*` | Habblaud World "só pelo próprio computador (http://localhost)" | O tenant tem `HABBLAUD_WORLD=0`. Para o dono no celular, a instrução está certa. |
| `server/http/app.ts:522,561-562,763,778`; `server/http/pty.ts:27-42` | terminal interativo e recursos desligados no servidor | O pty nunca vale pela porta remota, e a interface o esconde. Os outros só aparecem com o recurso desligado no servidor, e o tenant tem os recursos ligados. |
| `server/http/guard.ts:126-127` | "Host não permitido… HABBLAUD_ALLOWED_HOSTS" | É erro de configuração do operador. O tenant chega pelo nome que está liberado. |
| `server/http/static.ts:124` | "Cliente não compilado. Rode npm run build" | A release do tenant já vem compilada. |
| `server/messages/registry.ts:55-61,189`; `client/src/ui/composer-model.ts:12-18`; `client/src/ui/drawer.ts:403`; `client/src/ui/cast-screen.ts:16`; `server/cast/launcher.ts:82,115,158`; `server/deliveries/fetcher.ts:75,98`; `server/spawn/spawn.ts:221`; `server/dictation/dictation.ts:81`; `client/src/ui/provider.ts:160` | dicas de `mod:install`, `omp:install`, `codex:bridge` e `codex:install` | Valem só para Claude Code, Codex, omp ou Docker. Nada disso existe no tenant. Sem marca, `OMP_EXTENSION_HINT` já é neutro, e `unbrand` tira o "(npm run …)" entre parênteses. |
| `client/src/ui/help.ts:65,151,155,162,255-263` | ajuda com `npm run`, bind e plugins | Já ficam escondidos com `isNeutralBrand()` (`help.ts:149-168,255-263`). A pista da auditoria ("mais seis em help.ts") vale só para o dono. |
| `client/src/ui/help.ts:14`, `client/src/ui/topbar.ts:29`, `server/model/office.ts:380,413`, `server/http/app.ts:303`, `client/src/ui/drawer.ts:677-678` | "espera uma resposta sua no terminal", "Vá ao ZeroClaw … para responder" | São o vocabulário do status "esperando". No tenant, o ZeroClaw não pede aprovação (perfil `full`). O fluxo de aprovação do ZeroClaw é outra lacuna, fora deste plano. |
| `client/src/ui/permission.ts:47-48,53,56,87,265-266,359-413`; `client/src/ui/terminal.ts:392` | "Responder no terminal", prazos e notas do Codex/omp | O cartão de permissão não existe para o ZeroClaw. Para o dono, o terminal é uma opção real. |
| `client/src/ui/composer-model.ts:44` | "Para responder, use o ZeroClaw" | Só aparece com `messages` desligado no servidor. O tenant tem `messages` ligado. |
| `client/src/ui/version.ts:142-151` | "git pull … npm run docker:up" | Só aparece quando há versão nova. Com `UPDATE_CHECK=0`, isso nunca acontece. |
| `shared/activity.ts`, `shared/demo/*`, `client/src/world/*`, `client/src/art/*` | "Comando no terminal" e comandos de exemplo | Descrevem o que o agente faz. Não são instruções ao usuário. |

### Convenções que valem aqui

- Todo texto visível passa por `tr('texto em PT')`. As traduções ficam em `shared/locales/{en,es,fr}.ts`, com a
  chave igual ao texto PT. `npm run i18n:check -- --strict` precisa sair com 0. Cada chave nova entra nos três
  arquivos. Acrescente as chaves no fim de cada objeto, antes do `};`.
- Toda mudança visível ganha uma linha em "Não lançado" no `CHANGELOG.md` (a seção `### Corrigido` dela começa
  na linha 216).
- Este plano não muda os clientes Zaplaud (Kotlin `android/`, Rust `zaplaud-rs/`). Por isso não há entrada nova em
  `docs/zaplaud-paridade.md`. O texto 403 do #2 chega aos dois clientes pelo servidor, igual nos dois.
- O servidor nunca registra conteúdo de conversa. Este plano não toca em log.
- Verificação só por compilação e testes de host. Não use emulador, simulador, Xvfb, aparelho nem navegador.
- Exemplos de teste:
  - Tela de entrada: `server/http/remote.test.ts`, teste "sem login: a página vira /login e a API responde 401"
    (linhas 665-678), e os helpers `start`/`login`/`request` (linhas 361, 473 e 498).
  - Modo sem marca: `shared/i18n.test.ts:77-81` (`afterEach` com `setNeutralBrand(false)`).
  - Textos puros: `client/src/ui/composer-model.test.ts:61-75`, `client/src/ui/provider.test.ts:88-95` e
    `client/src/ui/version.test.ts:44-49`.
  - `access()` nos testes: `setAccess` (`client/src/net/access.ts:85-87`).

## Comandos

| Propósito | Comando | Esperado |
|---|---|---|
| Dependências (na worktree) | `npm ci` | sai com 0 |
| Tipos | `npm run typecheck` | sai com 0 |
| Testes | `npm test` | sai com 0; linha de base em `c8fd8c83`: 206 arquivos, 2972 passam, 7 pulados (mais os novos) |
| Testes de um arquivo | `npx vitest run server/http/remote.test.ts` (e os outros `*.test.ts` citados) | todos passam |
| Traduções | `npm run i18n:check -- --strict` | sai com 0 |

## Escopo

**Dentro (só estes arquivos):** `server/http/remote.ts`, `server/http/app.ts`, `server/http/sessions.ts`,
`server/http/remote.test.ts`, `client/src/ui/overlays.ts`, `client/src/ui/provider.ts`,
`client/src/ui/provider.test.ts`, `client/src/ui/composer-model.ts`, `client/src/ui/composer-model.test.ts`,
`client/src/ui/composer.ts`, `client/src/ui/permission.ts`, `client/src/ui/terminal.ts`,
`client/src/ui/terminal.test.ts`, `client/src/ui/drawer.ts`, `client/src/ui/history.ts`, `client/src/ui/index.ts`,
`client/src/ui/version.ts`, `client/src/ui/version.test.ts`, `client/src/ui/timelapse.ts`,
`client/src/ui/settings.ts`, `client/src/ui/usage.ts`, `shared/locales/en.ts`, `shared/locales/es.ts`,
`shared/locales/fr.ts`, `CHANGELOG.md`.

**Fora:**
- `shared/i18n.ts` e `unbrand`. Uma regex que apagasse `HABBLAUD_*`/`npm run` de qualquer texto deixaria frases
  pela metade ("Confira se ele está rodando;") e atingiria textos traduzidos. Use os gatilhos explícitos acima.
- Textos da tabela "ficam".
- Kotlin/Rust do Zaplaud, inclusive `access_allow_hint` (veja as Notas de manutenção).
- `omp-tenant`.
- Flag ou variável de ambiente nova.
- Fluxo de aprovação do ZeroClaw.

## Fluxo git

- No clone de desenvolvimento (`/home/anderson/Desenvolvimento/agentes/habblaud`), rode
  `git worktree add /tmp/habblaud-164 -b advisor/164-interface-remota-sem-instrucoes-de-operador producao`. Trabalhe
  só em `/tmp/habblaud-164`. Nunca trabalhe em `~/apps/habblaud`, que é produção.
- Faça um commit por passo ou por unidade lógica. Use conventional commits em português, por exemplo
  `fix(remoto): tela de entrada e avisos sem instruções de operador no serviço hospedado`.
- Não faça push, merge nem deploy. A publicação para os tenants é tarefa do operador.

## Passos

### Passo 1: servidor (tela de entrada e 403 da porta remota), testes primeiro

1. Em `server/http/remote.test.ts`:
   - Some `loginPage` e `remoteDeniedMessage` ao import de `'./remote'` (linhas 15-30).
   - Importe `setNeutralBrand` de `'../../shared/i18n'`.
   - Crie `describe('textos do acesso hospedado (sem marca)')` com `afterEach(() => setNeutralBrand(false))` e
     os casos da seção "Plano de testes" (servidor).
2. Em `server/http/remote.ts`:
   - Some `isNeutralBrand` ao import da linha 32.
   - Logo acima de `loginPage` (linha 495), crie:
     ```ts
     /** 403 de recurso que a porta remota não liberou. Sem marca (serviço hospedado), sem o nome da variável: quem acessa não a configura. */
     export function remoteDeniedMessage(): string {
       return isNeutralBrand() ? tr('não liberado neste acesso') : tr('não liberado no acesso remoto (veja HABBLAUD_REMOTE_ALLOW)');
     }
     ```
   - Na linha 537, troque o texto do `<p>` por
     `esc(isNeutralBrand() ? tr('Entre com o usuário e a senha do seu acesso.') : tr('Acesso pelo celular. Entre com o usuário e a senha que você escolheu no npm run remote:setup.'))`.
3. Em `server/http/app.ts`:
   - Some `remoteDeniedMessage` ao import de `'./remote'` (linha 18).
   - Linha 329: `isRemote(req) ? remoteDeniedMessage() : localMessage;`.
   - Linha 933: `{ error: remoteDeniedMessage() }`.
4. Em `server/http/sessions.ts`:
   - Importe `remoteDeniedMessage` de `'./remote'`.
   - Linha 34: `if (trusted === false) return remoteDeniedMessage();`.
5. Acrescente as chaves "Entre com o usuário e a senha do seu acesso." e "não liberado neste acesso" aos três
   arquivos de `shared/locales/`.

**Verificação**:
- `npx vitest run server/http/remote.test.ts server/http/sessions.test.ts` → tudo passa. Os casos novos falham
  antes dos itens 2-4.
- `npm run typecheck` → sai com 0.
- `rg -n "HABBLAUD_REMOTE_ALLOW" server/http/app.ts server/http/sessions.ts` → só linhas de comentário (`*` ou
  `//`), nenhuma dentro de `tr(`.

### Passo 2: cliente, textos puros com teste (`composer-model`, `provider`, `version`, `terminal`)

1. `client/src/ui/composer-model.ts`:
   - Em `ComposerEnv` (linhas 26-33), acrescente
     `/** Página aberta pela porta remota (login): mandar abrir localhost não serve. */ remote: boolean;`.
   - Linha 45: `if (!env.local) return { kind: 'off', text: env.remote ? tr('Mandar mensagens por aqui não está liberado neste acesso') : tr('Para mandar mensagens por aqui, abra o Habblaud por http://localhost (ou 127.0.0.1)') };`.
   - Linha 46: no ramo `zeroclaw`, use
     `isNeutralBrand() ? tr('Esta sessão está indisponível agora. Se continuar, fale com quem forneceu o seu acesso.') : tr('Esta sessão ZeroClaw está indisponível: confira a conexão no servidor')`.
   - Linha 144 (`timeoutError`): no ramo `zeroclaw`, use
     `isNeutralBrand() ? tr('sem notícia da entrega: confira a conversa antes de reenviar') : tr('sem notícia da entrega: confira a conversa no ZeroClaw; não reenvie sem conferir')`.
     `isNeutralBrand` já é importado na linha 8.
2. `client/src/ui/composer.ts:178-182`: acrescente `remote: access().remote,` ao objeto passado a `composerMode`.
3. `client/src/ui/composer-model.test.ts`: troque `ON` (linha 50) por
   `{ enabled: true, local: true, remote: false, replaying: false }` e escreva os casos novos (Plano de testes).
4. `client/src/ui/provider.ts` (`emptyOfficeHint`, linhas 140-149): a primeira linha do corpo passa a ser
   `if (accounts.length && accounts.every((a) => providerOf(a) === 'zeroclaw')) return tr('Chame um agente pelo Elenco, no topo da tela, e veja ele chegar.');`.
   O botão "Elenco" fica na barra do topo e sempre existe (`client/src/ui/index.ts:256`).
5. `client/src/ui/version.ts`:
   - Importe `isNeutralBrand` (linha 10).
   - Linha 42: `isNeutralBrand() ? tr('Verificação de versão nova desligada neste servidor.') : tr('Verificação de versão nova desligada (HABBLAUD_UPDATE_CHECK=0).')`.
6. `client/src/ui/terminal.ts`:
   - Importe `access` de `'../net/access'` e troque a constante da linha 58 pela função:
     ```ts
     /** Por que o terminal não abre: na porta remota é o acesso que não libera; no computador, o bind local. */
     export function terminalUnavailableHint(): string {
       return access().remote ? tr('O terminal não está liberado neste acesso') : tr('O terminal só fica disponível quando o Habblaud roda com acesso local (bind 127.0.0.1)');
     }
     ```
   - Abaixo de `OPEN_ERROR`/`SESSION_OPEN_ERROR` (linhas 59-60), crie
     `const REMOTE_OPEN_ERROR = tr('Não foi possível abrir o terminal. O agente pode já ter saído do escritório.');` e
     `const REMOTE_SESSION_OPEN_ERROR = tr('Não foi possível abrir a sessão. A conversa pode não estar mais disponível.');`.
   - Na linha 1445, escolha pelo `access().remote`:
     `setText(this.alertText, this.session ? (access().remote ? REMOTE_SESSION_OPEN_ERROR : SESSION_OPEN_ERROR) : access().remote ? REMOTE_OPEN_ERROR : OPEN_ERROR);`.
     A linha 779 fica como está, porque `renderState` reescreve o texto antes de a faixa aparecer.
7. Troque cada uso de `TERMINAL_UNAVAILABLE_HINT` por `terminalUnavailableHint()`, imports incluídos:
   - `client/src/ui/history.ts`: linhas 17, 241, 280, 281 e 302.
   - `client/src/ui/index.ts`: linhas 36 e 507.
   - `client/src/ui/drawer.ts`: linhas 57 e 820.
8. `client/src/ui/drawer.ts:818-819`:
   - Importe `isNeutralBrand` (linha 73).
   - Troque a condição por
     `: !isNeutralBrand() && this.ctx.store.snapshot?.meta.terminal && access().remote ? tr('O terminal não está liberado no acesso remoto (HABBLAUD_REMOTE_ALLOW).') : terminalUnavailableHint()`.
9. Acrescente às três línguas as chaves de: #8, #9, #10, #11, #14, #16, #17 e #18.

**Verificação**:
- `npx vitest run client/src/ui/composer-model.test.ts client/src/ui/provider.test.ts client/src/ui/version.test.ts client/src/ui/terminal.test.ts`
  → tudo passa, incluindo os casos novos.
- `npm run typecheck` → sai com 0.
- `rg -n "TERMINAL_UNAVAILABLE_HINT" client/src` → nenhuma linha.

### Passo 3: cliente, textos só de DOM (`overlays`, `permission`, `timelapse`, `settings`, `usage`)

1. `client/src/ui/overlays.ts`:
   - Importe `access` de `'../net/access'`.
   - Linha 52: o texto vira
     `access().local ? tr('O servidor do Habblaud não responde. Confira se ele está rodando (npm run dev ou npm start); seguimos tentando.') : tr('O servidor do Habblaud não responde; seguimos tentando. Se continuar, fale com quem forneceu o seu acesso.')`.
   - Linha 177: o mesmo padrão com
     `tr('O servidor do Habblaud não responde. Se continuar, fale com quem forneceu o seu acesso.')`.
   - Linha 114: `setHidden(this.demoBtn, store.mock || access().remote);`.
2. `client/src/ui/permission.ts` (`access` já é importado na linha 13):
   - Na linha 396, depois do `setHidden(this.remote, …)`, acrescente
     `setText(this.remote, access().remote ? tr('Responder por aqui não está liberado neste acesso.') : tr('Para responder por aqui, abra o Habblaud por http://localhost (ou 127.0.0.1). Por enquanto, responda no terminal.'));`.
     `setText` não regrava o DOM quando o texto é o mesmo.
   - Linha 498:
     `error = access().remote ? tr('Não foi possível falar com o Habblaud. Tente de novo.') : tr('Não foi possível falar com o Habblaud. Responda no terminal.');`.
3. `client/src/ui/timelapse.ts`:
   - Importe `isNeutralBrand`.
   - Linha 247: `isNeutralBrand() ? tr('A gravação está desligada neste servidor e não há dias gravados.') : tr('A gravação está desligada neste servidor (HABBLAUD_TIMELINE=0) e não há dias gravados.')`.
4. `client/src/ui/settings.ts`:
   - Importe `isNeutralBrand` (linha 14).
   - Linha 209: `text: isNeutralBrand() ? tr('Os textos das atividades vêm do servidor e seguem o idioma configurado nele.') : tr('Os textos das atividades vêm do servidor: seguem HABBLAUD_LANG ou o idioma do sistema onde o Habblaud roda (o inglês, só com HABBLAUD_LANG=en).')`.
5. `client/src/ui/usage.ts`:
   - Linha 603: `setHidden(r.how, state === 'noquota' || omp || provider === 'zeroclaw');`.
   - Linha 685: `setHidden(r.tipSetup, live || provider === 'zeroclaw');`.
   - As duas funções já têm `provider` no escopo: `provider` é usado na linha 562 e definido na linha 615 de
     `updateTip`.
6. Acrescente às três línguas as chaves de: #5, #6, #12, #13, #19 e #20.

**Verificação**:
- `npm run typecheck` → sai com 0.
- `npm run i18n:check -- --strict` → sai com 0.
- `rg -n "access\(\)\.(local|remote)" client/src/ui/overlays.ts` → 3 linhas.
- `rg -n "provider === 'zeroclaw'" client/src/ui/usage.ts` → 2 linhas.

### Passo 4: changelog e suíte inteira

Em `CHANGELOG.md`, seção `## [Não lançado]` › `### Corrigido` (linha 216), acrescente:

```markdown
- **Acesso remoto e serviço hospedado sem instruções de operador:** fora do computador, a página não manda mais
  rodar `npm`, abrir `localhost` nem responder no terminal, e o escritório vazio não oferece a demonstração, que a
  porta remota recusa. No modo sem marca, a tela de entrada, os avisos de recurso não liberado, a verificação de
  versão, a gravação e o idioma não citam variáveis de configuração. Só com agentes ZeroClaw, o escritório vazio
  manda chamar um agente pelo Elenco e o cartão de uso não mostra o passo a passo do Claude Code.
```

**Verificação**:
- `npm run typecheck` → sai com 0.
- `npm test` → sai com 0. Passam pelo menos 2972 mais os testes novos, e o número de pulados não aumenta.
- `npm run i18n:check -- --strict` → sai com 0.

## Plano de testes

**Servidor**: em `server/http/remote.test.ts`, no describe novo, modelado no teste das linhas 665-678 e no
`afterEach` de `shared/i18n.test.ts:78-81`:

1. `loginPage({ caDownload: false })` sem marca contém `npm run remote:setup`. Com `setNeutralBrand(true)`, contém
   `Entre com o usuário e a senha do seu acesso.` e não contém `npm run` nem `remote:setup`.
2. `remoteDeniedMessage()` devolve `não liberado no acesso remoto (veja HABBLAUD_REMOTE_ALLOW)` sem marca, e
   `não liberado neste acesso` com `setNeutralBrand(true)`.
3. Integração: `start(['permissions'])` e `login(h.remoteBase)`. Depois, envie
   `request(h.remoteBase, '/api/demo', { method: 'POST', headers: { Cookie: cookie }, body: { enabled: true } })`
   com `setNeutralBrand(true)`. Espere `403` e `JSON.parse(body).error === 'não liberado neste acesso'`.
4. Integração do histórico: `start(['permissions'], { history: true })` (com histórico ligado e sem `terminal` em
   `allow`; sem `history: true` a trava responde "terminal desligado" antes), `login`, `setNeutralBrand(true)` e
   `GET /api/sessions/recent` pela porta remota com o cookie (a rota de `server/http/sessions.test.ts:142`). Espere
   `403` com `error === 'não liberado neste acesso'`. Se vier outra mensagem, é PARADA.

**Cliente** (vitest com `environment: 'node'`, sem DOM: só as funções puras):

5. `composer-model.test.ts`, modelado nas linhas 61-75:
   - `composerMode(agent(), { ...ON, local: false, remote: true })` → `off` com
     `Mandar mensagens por aqui não está liberado neste acesso`.
   - Com `remote: false`, o texto continua casando `/localhost/`.
   - Com `setNeutralBrand(true)` (e `afterEach` desligando):
     - `composerMode(agent({ provider: 'zeroclaw', canMessage: false }), ON)` → `hint` com
       `Esta sessão está indisponível agora. Se continuar, fale com quem forneceu o seu acesso.`
     - `timeoutError('zeroclaw')` → `sem notícia da entrega: confira a conversa antes de reenviar`.
   - Sem marca, os dois devolvem os textos de hoje.
6. `provider.test.ts`, modelado nas linhas 88-95:
   - `emptyOfficeHint([{ short: 'Z', provider: 'zeroclaw' }])` → `Chame um agente pelo Elenco, no topo da tela, e veja ele chegar.`
   - `emptyOfficeHint([{ short: 'C' }, { short: 'Z', provider: 'zeroclaw' }])` continua começando com
     `Abra o Claude Code`.
   - `emptyOfficeHint([])` não muda.
7. `version.test.ts`, modelado na linha 48: com `setNeutralBrand(true)`,
   `updateStatusLine('0.2.0', { state: 'off', repo: 'a/b', available: false }, NOW).text` →
   `Verificação de versão nova desligada neste servidor.` e não casa `/HABBLAUD_/`. A linha 48 continua passando
   sem marca.
8. `terminal.test.ts`:
   - `setAccess({ remote: true, local: false, permissions: false, messages: false, terminal: false, spawn: false })`
     → `terminalUnavailableHint()` = `O terminal não está liberado neste acesso`.
   - `setAccess(null)` → o texto do bind 127.0.0.1.
   - Use `afterEach(() => setAccess(null))`.

`overlays.ts`, `permission.ts`, `timelapse.ts`, `settings.ts` e `usage.ts` mudam dentro de componentes DOM, que não
têm teste em ambiente node. A cobertura deles vem do typecheck, das verificações `rg` do Passo 3 e do i18n
`--strict`. Não crie infraestrutura de DOM para testá-los.

Rode: `npx vitest run server/http/remote.test.ts client/src/ui/composer-model.test.ts client/src/ui/provider.test.ts client/src/ui/version.test.ts client/src/ui/terminal.test.ts`
→ tudo passa, incluindo os novos casos 1-8.

## Critérios de conclusão

- [ ] `npm run typecheck` sai com 0.
- [ ] `npm test` sai com 0, com os casos 1-8 presentes e passando.
- [ ] `npm run i18n:check -- --strict` sai com 0.
- [ ] `rg -n "TERMINAL_UNAVAILABLE_HINT" client/src` → nenhuma linha.
- [ ] `rg -c "remoteDeniedMessage\(\)" server/http/app.ts server/http/sessions.ts` → `app.ts:2` e `sessions.ts:1`.
- [ ] `rg -n "isNeutralBrand\(\)" server/http/remote.ts` → pelo menos 2 linhas (tela de entrada e 403).
- [ ] Cada uma das 16 chaves novas aparece uma vez em cada arquivo. Para cada chave, rode
      `rg -cF '"<chave>"' shared/locales/en.ts shared/locales/es.ts shared/locales/fr.ts` → `1` em cada arquivo.
- [ ] `CHANGELOG.md` tem a linha "Acesso remoto e serviço hospedado sem instruções de operador" dentro de
      `## [Não lançado]`.
- [ ] `git status` na worktree só mostra arquivos da lista "Dentro".

## Condições de PARADA

- Algum trecho de "Estado atual" não bate com o código vivo, por exemplo `denied` não está mais em
  `app.ts:328-329`, `emptyOfficeHint` mudou de assinatura ou `ComposerEnv` tem outros campos.
- `isNeutralBrand()` devolve `false` dentro de `loginPage` com `setNeutralBrand(true)`. Isso indicaria cópia
  separada do estado de i18n no servidor. Não crie leitura própria de `process.env`.
- O servidor deixa de responder 403 pela porta remota numa rota que hoje responde 403. Este plano só muda textos e
  não pode afrouxar nenhuma trava.
- `npm run i18n:check -- --strict` acusa tradução sobrando de um texto que este plano não removeu.
- O typecheck pede `remote` em outro lugar além de `composer.ts:178-182` e do `ON` do teste. Isso indicaria
  outro chamador de `composerMode`; liste os chamadores antes de seguir.
- Uma verificação falha duas vezes depois de uma correção razoável.
- Para cumprir um passo, seria preciso mexer em `shared/i18n.ts`, nos clientes Zaplaud ou em arquivo fora da lista
  "Dentro".

## Notas de manutenção

- **Regra para textos novos**: o que manda agir no computador (`npm`, `localhost`, terminal) depende de
  `access().remote` (ou `!access().local` antes do `/api/access`). O que cita variável que só o dono configura
  depende de `isNeutralBrand()`. Revisor: confira que nenhum texto novo cita `HABBLAUD_*`, `npm run`, porta ou
  endereço sem um desses gatilhos.
- **Zaplaud (plano 168)**: os textos do Zaplaud que citam `HABBLAUD_REMOTE_ALLOW`, Docker ou terminal
  (`access_allow_hint` e outros, em `android/shared/src/commonMain/composeResources/values/strings.xml`, de onde o
  Rust gera os dele) são tratados em `plans/168-zaplaud-sem-instrucoes-de-operador.md`.
- **Aprovações do ZeroClaw**: um `approval_request` deixa o agente "esperando" com "responder no terminal"
  (`server/model/office.ts:413`). Para isso, o servidor grava "Aprovação de ferramenta pendente no ZeroClaw"
  (`server/sources/zeroclaw/mirror.ts:269-271`). No tenant isso não ocorre (perfil `full`). Se o perfil mudar, esse
  fluxo precisa de plano próprio.
- **Publicação**: o tenant só vê a mudança quando o operador publicar uma release do Habblaud pelo omp-tenant. O
  executor não faz isso. O omp-tenant não precisa mudar: ele já define `HABBLAUD_SEM_MARCA=1`.
