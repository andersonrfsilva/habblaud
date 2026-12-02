# Plano 169: resumo e cota por HTTP só aceitam `http://` para destino local; destino externo exige `https://`

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confirme o resultado esperado
> antes do passo seguinte. Se ocorrer uma condição de PARADA, pare e relate; não improvise. O revisor cuida de
> `plans/README.md`.
>
> **Verificação de desvio (rode primeiro)**: `git diff --stat c8fd8c83..HEAD -- server/config.ts server/summaries/config.test.ts server/accounts/quota.test.ts server/README.md README.md README.pt-BR.md README.es.md README.fr.md CHANGELOG.md`
> Mudança esperada e aceitável: `CHANGELOG.md` e os quatro READMEs da raiz (outros planos acrescentam linhas em
> outras seções). Se `server/config.ts` mudou, compare os trechos de "Estado atual" com o código vivo; se não
> baterem, é PARADA.

## Status

- **Prioridade**: P2 · **Esforço**: S · **Risco**: MED (a validação roda na partida: uma instalação com
  `http://` para um endereço que não seja local deixa de subir até trocar para `https://`)
- **Depende de**: nenhum · **Categoria**: security
- **Planejado em**: commit `c8fd8c83`, 2026-11-26 (investigação comercial)

## Por que isto importa

O resumo das respostas (`HABBLAUD_SUMMARY_URL`) envia o **texto da conversa** e um **token** a um endpoint HTTP; a
cota (`HABBLAUD_QUOTA_URL`) envia um **bearer**. O `server/README.md` diz "HTTPS obrigatório" para servidores
externos, mas o código aceita `http://` para qualquer endereço. Numa instalação vendida, um operador que aponte
essas variáveis para outro computador por `http://` manda conversa e credencial em claro pela rede, sem aviso.
Depois deste plano, o servidor recusa na partida `http://` que não seja para a própria máquina.

## Estado atual

- `server/config.ts` — toda a validação de configuração do servidor. Trechos que este plano muda:

`server/config.ts:32-37` (dentro de `parseSummaryHttpConfig`):

```ts
  let parsed: URL;
  try { parsed = new URL(url); } catch { throw new Error('HABBLAUD_SUMMARY_URL inválida'); }
  if (!['http:', 'https:'].includes(parsed.protocol) || parsed.username || parsed.password ||
      url.includes('?') || url.includes('#') || /\/v1\/messages\/?$/.test(parsed.pathname.replace(/\/+$/, ''))) {
    throw new Error('HABBLAUD_SUMMARY_URL inválida');
  }
```

`server/config.ts:309-315` (dentro de `loadConfig`):

```ts
  if (quotaUrl || tokenFile) {
    const invalid = () => new Error('Configuração de cota inválida: informe HABBLAUD_QUOTA_URL HTTP(S) sem credenciais/fragmento e HABBLAUD_QUOTA_TOKEN_FILE absoluto.');
    if (!quotaUrl || !tokenFile || !isAbsolute(tokenFile)) throw invalid();
    let url: URL;
    try { url = new URL(quotaUrl); } catch { throw invalid(); }
    if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password || url.hash || quotaUrl.includes('#')) throw invalid();
    quota = { url: url.href, tokenFile };
  }
```

- Já existe no mesmo arquivo um teste de endereço local, `server/config.ts:173` `export function isLoopbackBind(value)`:
  aceita `127.0.0.0/8`, `::1` (com ou sem colchetes) e `localhost`. Reaproveite-o; não escreva outro.
- `isIP` de `node:net` já é importado em `server/config.ts` (usado por `isLoopbackBind` e `parseZeroClawUrl`).
- **Os tenants do `omp-tenant` usam `http://169.254.1.3:4000`** nas duas variáveis: é o loopback do host mapeado
  para dentro do sandbox (`omp-tenant/bin/omp-tenant:71` `GATEWAY_SANDBOX`, `:303` `--map-host-loopback,169.254.1.3`,
  `:353,355`). **Esse endereço exato tem de continuar aceito**, senão todos os tenants param de subir. O resto da
  faixa link-local (`169.254.0.0/16`) **não** é a própria máquina: pode ser outro equipamento no mesmo enlace ou um
  endpoint de metadados de nuvem (`169.254.169.254`), e fica recusado.
- Quem envia os dados (não mude estes arquivos): `server/summaries/summarizer.ts:36-51` (`fetch` de
  `${config.url}/v1/messages` com o texto e o token) e `server/accounts/quota.ts:76-79` (`GET` com `Authorization: Bearer`).
- Convenções: as mensagens de erro destas duas validações são texto fixo em português, **sem** `tr()` e **sem**
  ecoar o valor recebido (os testes conferem isso). Mantenha as mensagens existentes; não crie texto novo, assim
  não há tradução a acrescentar. Toda mudança visível entra em "Não lançado" no `CHANGELOG.md`.
- Testes existentes que servem de modelo: `server/summaries/config.test.ts` (resumo; já aceita
  `http://127.0.0.1:4000/` na linha 26) e `server/accounts/quota.test.ts:17-33` (cota).

## Comandos

| Para quê | Comando | Esperado |
|---|---|---|
| Tipos | `npm run typecheck` | exit 0 |
| Testes do plano | `npx vitest run server/summaries/config.test.ts server/accounts/quota.test.ts` | todos passam |
| Suíte | `npm test` | exit 0 |
| Traduções | `npm run i18n:check -- --strict` | exit 0 (nenhum texto novo) |

## Escopo

**Dentro** (só estes arquivos):
- `server/config.ts`
- `server/summaries/config.test.ts`
- `server/accounts/quota.test.ts`
- `server/README.md` (seções "Resumos por HTTP ou RPC" e "Cota da instalação por HTTP")
- `README.md`, `README.pt-BR.md`, `README.es.md`, `README.fr.md` (só as linhas das tabelas de `HABBLAUD_SUMMARY_URL` e `HABBLAUD_QUOTA_URL`)
- `CHANGELOG.md`

**Fora** (não toque):
- `server/summaries/summarizer.ts` e `server/accounts/quota.ts`: a recusa é na partida, não em cada pedido.
- `parseZeroClawUrl` e `HABBLAUD_ZEROCLAW_URL`: já exigem loopback.
- Qualquer coisa em `omp-tenant`: o endereço dos tenants continua válido.
- Variável de escape para forçar `http://` externo: não criar. Quem precisa de destino externo usa `https://`.

## Git

- Worktree: `git worktree add /tmp/habblaud-169 -b advisor/169-http-local c8fd8c83` (ou a ponta de `producao`, se o
  desvio estiver limpo). Nunca trabalhe em `~/apps/habblaud`.
- Commits no estilo do repositório, por exemplo `fix(servidor): resumo e cota recusam http para destino externo`.
- Não faça push nem merge.

## Passos

### Passo 1: função que diz se um host é local

Em `server/config.ts`, logo depois de `isLoopbackBind`, acrescente:

```ts
/** Loopback do host visto de dentro do sandbox do omp-tenant (`pasta --map-host-loopback`). */
const SANDBOX_HOST_LOOPBACK = '169.254.1.3';

/** `http://` sem TLS só para a própria máquina: loopback, ou o loopback do host mapeado no sandbox. */
function isLocalHttpHost(hostname: string): boolean {
  const host = hostname.replace(/^\[|\]$/g, '');
  return isLoopbackBind(host) || host === SANDBOX_HOST_LOOPBACK;
}
```

**Verificação**: `npm run typecheck` → exit 0.

### Passo 2: aplicar nas duas validações

- Em `parseSummaryHttpConfig`, acrescente à condição que lança `'HABBLAUD_SUMMARY_URL inválida'`:
  `|| (parsed.protocol === 'http:' && !isLocalHttpHost(parsed.hostname))`.
- Em `loadConfig`, na linha que termina em `throw invalid();` depois do `new URL(quotaUrl)`, acrescente à condição:
  `|| (url.protocol === 'http:' && !isLocalHttpHost(url.hostname))`.

Não mude as mensagens de erro.

**Verificação**: `npx vitest run server/summaries/config.test.ts server/accounts/quota.test.ts` → os testes
existentes continuam passando (eles usam `https://example.test` e `http://127.0.0.1`).

### Passo 3: testes

Em `server/summaries/config.test.ts`, dentro do `describe` existente:

- aceita `http://169.254.1.3:4000`, `http://localhost:4000` e `http://[::1]:4000` (o `url` devolvido é igual ao informado);
- recusa, com `/^HABBLAUD_SUMMARY_URL inválida$/`, `http://example.test`, `http://10.0.0.5:4000`,
  `http://100.83.131.11:4000`, `http://169.254.1.4:4000` e `http://169.254.169.254` (link-local que não é o
  endereço do sandbox);
- `https://10.0.0.5:4000` continua aceito.

Em `server/accounts/quota.test.ts`, no mesmo estilo do `it.each` da linha 27:

- `http://169.254.1.3:4000/v1/cota` é aceito (`quota.url` igual);
- `http://example.test/v1/cota`, `http://10.0.0.5:4000/v1/cota` e `http://169.254.169.254/v1/cota` lançam, e a
  mensagem não contém o endereço;
- `https://example.test/v1/cota` é aceito.

**Verificação**: `npx vitest run server/summaries/config.test.ts server/accounts/quota.test.ts` → todos passam,
incluindo os novos.

### Passo 4: documentação

- `server/README.md`, seção do resumo: troque a frase "Para servidores externos, use **HTTPS obrigatório**: o token
  e o texto da conversa seguem para esse endpoint. HTTP destina-se a serviços locais." por uma que diga que
  `http://` só é aceito para a própria máquina (`localhost`, `127.0.0.0/8`, `::1` e `169.254.1.3`, o loopback do
  host dentro do sandbox do `omp-tenant`) e que qualquer outro destino precisa de `https://`, senão o servidor não
  inicia.
- Mesma seção da cota: troque "Use loopback do pod ou HTTPS de destino confiável" pela mesma regra.
- Nos quatro READMEs da raiz, nas linhas de `HABBLAUD_SUMMARY_URL` e `HABBLAUD_QUOTA_URL`, acrescente a regra em
  uma frase, no idioma de cada arquivo.
- `CHANGELOG.md`, em "Não lançado", seção de correções (crie-a se não existir, no formato das outras): uma linha
  dizendo que resumo e cota por HTTP passam a recusar `http://` para endereços que não sejam da própria máquina.

**Verificação**: `rg -n "169\.254" server/README.md README.pt-BR.md` → ao menos uma linha em cada.

### Passo 5: suíte completa

**Verificação**: `npm run typecheck && npm run i18n:check -- --strict && npm test` → exit 0.

## Critérios de pronto

- [ ] `npm run typecheck` exit 0
- [ ] `npm test` exit 0, com os testes novos dos passos 3
- [ ] `npm run i18n:check -- --strict` exit 0
- [ ] `git status --short` só lista arquivos do escopo
- [ ] `rg -n "isLocalHttpHost" server/config.ts` mostra a definição e dois usos

## Condições de PARADA

- Os trechos de "Estado atual" não batem com o código.
- `omp-tenant/bin/omp-tenant` (se o checkout existir em `../omp-tenant`) não usa mais `169.254.1.3` no
  `GATEWAY_SANDBOX` ou no `--map-host-loopback`: o endereço aceito precisa ser revisto com o dono antes de continuar.
- Algum teste existente passa a falhar por usar `http://` para um endereço não local: relate qual; não afrouxe a regra.
- A correção parecer exigir mexer em `summarizer.ts` ou `quota.ts`.

## Notas de manutenção

- Publicar nos tenants (`omp-tenant release` + `sync`) é do operador. Antes de publicar numa instalação própria,
  o operador confere se `HABBLAUD_SUMMARY_URL`/`HABBLAUD_QUOTA_URL` dela usam `http://` para endereço não local
  (por exemplo um IP da tailnet): com este plano o servidor **não sobe** até trocar para `https://`.
- Endereços da tailnet (`100.64.0.0/10`), redes privadas e o resto da faixa link-local ficaram de fora de
  propósito: o servidor não tem como saber se o caminho é cifrado nem se o destino é a própria máquina. Se o
  `omp-tenant` mudar o endereço do `--map-host-loopback`, `SANDBOX_HOST_LOOPBACK` muda junto, na mesma entrega.
- O revisor confere que as mensagens de erro continuam sem o valor da URL.
