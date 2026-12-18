# Plan 201: Drop-ins do quadlet do homex versionados no repositório, e a montagem `~/projetos/zaplaud-imagens` aposentada

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 201 em `plans/README.md`.
>
> **Drift check (rode primeiro)**: `git -C ~/Desenvolvimento/agentes/habblaud diff --stat 361b4330..HEAD -- deploy/podman docs/zaplaud-paridade.md`
> Se mudou, compare com "Estado atual"; divergência = STOP.

## Status

- **Priority**: P3
- **Effort**: S
- **Risk**: LOW (passos 1-2 só no repositório); MED no Passo 3, que reinicia o Habblaud de produção
- **Depends on**: none. **O Passo 3 mexe no host de produção (arquivos em `~/.config`, `~/projetos` e reinício do
  serviço) e exige autorização expressa do dono.**
- **Category**: tech-debt
- **Planned at**: commit `361b4330`, 2026-12-17
- **Origem**: auditoria Codex 2026-12-10 a 16 (`_geral/dados/entregas/auditoria-codex-2026-12-10a16.md`), achado
  HB-10 (LOW): drop-in `zaplaud-imagens.conf` criado à mão no homex e pasta nova `~/projetos/` fora do padrão
  `dados/entregas`.

## Why this matters

O que roda no homex deveria sair de `deploy/podman`. Conferido em 2026-12-17: o quadlet principal
(`~/.config/containers/systemd/habblaud.container`) e `habblaud-live.service` são idênticos aos do repositório, e
`live.conf` vem de `deploy/podman/live.conf` pelo `install-live.sh`. Mas o diretório de drop-ins tem mais três
arquivos que não existem no repositório: `zaplaud-imagens.conf` (montagem de `~/projetos/zaplaud-imagens`),
`pasta-elenco.conf` (`HABBLAUD_CAST_FOLDER`) e `artificial-analysis.conf` (arquivo de ambiente com a chave do
Artificial Analysis). Reinstalar o homex a partir do repositório perde os três sem aviso. Além disso,
`~/projetos/zaplaud-imagens` foi uma pasta criada para imagens de teste do Zaplaud, fora da regra atual: entregas vão
para `dados/entregas/` do projeto, dentro de `~/Desenvolvimento`, que o quadlet já monta só leitura. A pasta não
recebe nada desde 2026-12-15. Depois deste plano, os dois drop-ins que são escolha de implantação ficam versionados e
documentados, e a montagem avulsa sai.

## Current state

- Drop-ins no homex (`ls ~/.config/containers/systemd/habblaud.container.d/`, 2026-12-17):
  `artificial-analysis.conf`, `live.conf`, `pasta-elenco.conf`, `zaplaud-imagens.conf`, todos 644. Conteúdo (sem
  segredos; o `artificial-analysis.conf` só aponta para o arquivo que guarda a chave):

```ini
# zaplaud-imagens.conf
[Container]
Volume=%h/projetos/zaplaud-imagens:%h/projetos/zaplaud-imagens:ro

# pasta-elenco.conf
# Conversas novas do elenco abrem em ~/Desenvolvimento, não na home.
[Container]
Environment=HABBLAUD_CAST_FOLDER=%h/Desenvolvimento

# artificial-analysis.conf
[Container]
# Chave do Artificial Analysis (índice de inteligência no seletor de modelos), no env global do usuário.
EnvironmentFile=%h/.config/environment.d/60-artificial-analysis.conf
```

  **Nunca** abra nem imprima `~/.config/environment.d/60-artificial-analysis.conf`: tem a chave.
- `deploy/podman/` hoje: `Containerfile`, `deploy.sh`, `habblaud-bridge.service`, `habblaud-live.service`,
  `habblaud-live.socket`, `habblaud.container`, `install-live.sh`, `live.conf`. Molde de drop-in versionado:
  `deploy/podman/live.conf`, instalado por `deploy/podman/install-live.sh:75`:

```bash
install -Dm644 "$here/live.conf" "$HOME/.config/containers/systemd/habblaud.container.d/live.conf"
```

- `deploy/podman/habblaud.container:1-6` (cabeçalho com a instalação) e `:28` (exemplo comentado):

```ini
# Quadlet do Habblaud de produção (podman rootless, systemd do usuário).
#
# Instalar:
#   install -Dm644 deploy/podman/habblaud.container ~/.config/containers/systemd/habblaud.container
#   systemctl --user daemon-reload && systemctl --user start habblaud
# (precisa de `loginctl enable-linger` para subir no boot sem login.)
...
# Environment=HABBLAUD_CAST_FOLDER=%h/Desenvolvimento
...
# :41
Volume=%h/Desenvolvimento:%h/Desenvolvimento:ro
```

- `deploy/podman/deploy.sh` **não** instala o quadlet nem drop-ins (só `habblaud-bridge.service` e as units do Live);
  mudança de drop-in exige `systemctl --user daemon-reload` e reinício do `habblaud.service`.
- `~/projetos` é uma raiz de arquivos do próprio produto (`server/index.ts:501-507`: "as salas reais e ~/projetos"),
  vinda do upstream. Não mude o código: sem a montagem, a raiz simplesmente não existe dentro do contêiner, como
  antes de 2026-12-13.
- `docs/zaplaud-paridade.md:174` documenta a montagem:
  "No homex, `~/projetos` não está montado por padrão. O drop-in local
  `~/.config/containers/systemd/habblaud.container.d/zaplaud-imagens.conf` monta apenas
  `Volume=%h/projetos/zaplaud-imagens:…:ro` em `[Container]`. Crie a pasta com modo `700` antes de iniciar o serviço.
  Não exponha `/tmp`. Salas abertas carregam a extensão nova após `/restart`."
- `~/projetos` (700) tem só `zaplaud-imagens/` (700), com ~10 imagens/PDF de teste de 2026-12-15 (1,7 MB). O mais
  recente é de 2026-12-15.

## Commands you will need

| Purpose | Command | Expected on success |
|---|---|---|
| Conferir drop-ins do host | `ls ~/.config/containers/systemd/habblaud.container.d/` | lista |
| Comparar com o repo | `diff deploy/podman/pasta-elenco.conf ~/.config/containers/systemd/habblaud.container.d/pasta-elenco.conf` | sem saída |
| Saúde | `curl -fsS http://127.0.0.1:4747/api/health` | ok |

## Scope

**In scope**:
- `deploy/podman/pasta-elenco.conf` (criar, conteúdo idêntico ao do host)
- `deploy/podman/artificial-analysis.conf` (criar, conteúdo idêntico ao do host)
- `deploy/podman/habblaud.container` (só o comentário de cabeçalho)
- `docs/zaplaud-paridade.md` (parágrafo da linha `:174`)
- `plans/README.md` (só a linha do 201)
- No host, só no Passo 3 e com autorização: `~/.config/containers/systemd/habblaud.container.d/zaplaud-imagens.conf`,
  `~/projetos/`, reinício de `habblaud.service`.

**Out of scope**:
- Ler, copiar ou mover `~/.config/environment.d/60-artificial-analysis.conf` (segredo; rotação de credenciais está
  adiada por decisão do dono de 2026-12-17).
- `deploy/podman/deploy.sh` instalar drop-ins sozinho: muda o contrato do deploy; fica para outro plano se o dono
  quiser.
- Código do produto (`server/index.ts` e a raiz `~/projetos`).
- `win11iot.container.d/` e outros quadlets do diretório: não são do Habblaud.
- Arquivos não commitados de outros agentes em `git status`.

## Git workflow

- Único checkout `~/Desenvolvimento/agentes/habblaud`, único branch `main`. Proibido: branch, worktree, `git stash`,
  `isolated`, `push --force`, `reset --hard`.
- `git status --short` antes de começar; arquivos sujos que não são seus ficam intactos.
- Commit pelo namespace `commit` do eval, só os seus arquivos:
  `d = await commit.draft(repo="/home/anderson/Desenvolvimento/agentes/habblaud"); await d.only("deploy/podman/pasta-elenco.conf", "deploy/podman/artificial-analysis.conf", "deploy/podman/habblaud.container", "docs/zaplaud-paridade.md", "plans/README.md"); print(d); await d.commit("chore(deploy): drop-ins do homex versionados; montagem de ~/projetos aposentada", ["- HB-10"])`.
- Sem push, tag ou deploy: drop-ins não entram na imagem; o Passo 3 é a única ação no host.

## Steps

### Step 1: Versionar os dois drop-ins de implantação

```bash
cd ~/Desenvolvimento/agentes/habblaud
install -m644 ~/.config/containers/systemd/habblaud.container.d/pasta-elenco.conf deploy/podman/pasta-elenco.conf
install -m644 ~/.config/containers/systemd/habblaud.container.d/artificial-analysis.conf deploy/podman/artificial-analysis.conf
```

Confira que `deploy/podman/artificial-analysis.conf` tem só `[Container]`, um comentário e `EnvironmentFile=%h/…`
(nenhuma chave). Em `deploy/podman/habblaud.container`, depois da linha `:6`, acrescente ao comentário:

```ini
# Drop-ins opcionais (habblaud.container.d/): live.conf (install-live.sh), pasta-elenco.conf (HABBLAUD_CAST_FOLDER) e
# artificial-analysis.conf (EnvironmentFile com ARTIFICIAL_ANALYSIS_API_KEY, fora do repositório):
#   install -Dm644 -t ~/.config/containers/systemd/habblaud.container.d deploy/podman/<nome>.conf
```

**Verify**: `diff deploy/podman/pasta-elenco.conf ~/.config/containers/systemd/habblaud.container.d/pasta-elenco.conf`
e o mesmo para `artificial-analysis.conf` → sem saída; `grep -c "API_KEY=" deploy/podman/artificial-analysis.conf` →
`0`.

### Step 2: Documentação

Em `docs/zaplaud-paridade.md:174`, troque o parágrafo citado em "Estado atual" por:
"No homex, imagens e arquivos que o OMP entrega ficam em `dados/entregas/` do projeto, dentro de `~/Desenvolvimento`,
que o quadlet monta só leitura. Não monte `~/projetos` nem `/tmp`. Os drop-ins de implantação estão em
`deploy/podman/*.conf` (veja o cabeçalho de `habblaud.container`). Salas abertas carregam a extensão nova após
`/restart`."

Commit conforme "Git workflow".

**Verify**: `grep -c "zaplaud-imagens" docs/zaplaud-paridade.md deploy/podman/habblaud.container` → `0` nos dois;
`git show --stat HEAD` → só os arquivos do escopo.

### Step 3 (STOP: peça autorização ao dono): aposentar a montagem no host

Ação no host de produção. Só com autorização expressa do dono:

```bash
dest=~/Desenvolvimento/_geral/dados/entregas/zaplaud-imagens-2026-12
mkdir -p "$dest" && cp -a ~/projetos/zaplaud-imagens/. "$dest"/
diff -r ~/projetos/zaplaud-imagens "$dest" && gio trash ~/projetos/zaplaud-imagens
rmdir ~/projetos 2>/dev/null || ls -la ~/projetos
gio trash ~/.config/containers/systemd/habblaud.container.d/zaplaud-imagens.conf
systemctl --user daemon-reload
systemctl --user restart habblaud.service
for _ in $(seq 30); do curl -fsS --max-time 2 http://127.0.0.1:4747/api/health >/dev/null 2>&1 && break; sleep 1; done
curl -fsS http://127.0.0.1:4747/api/health
```

Rollback: `gio trash --restore` não é confiável em scripts; restaure à mão o `.conf` de
`~/.local/share/Trash/files/zaplaud-imagens.conf` para o diretório de drop-ins, `daemon-reload` e `restart`.

**Verify**: `/api/health` responde ok; `podman inspect habblaud --format '{{range .Mounts}}{{.Destination}} {{end}}'`
não contém `projetos`; `ls ~/.config/containers/systemd/habblaud.container.d/` → `artificial-analysis.conf live.conf
pasta-elenco.conf`. Sem autorização: anote "Passo 3 não rodado" na linha do 201.

## Test plan

- Sem teste automatizado: são arquivos de implantação. A prova é o `diff` vazio com o host (Passo 1) e, no Passo 3,
  `/api/health` ok com o contêiner sem a montagem.

## Done criteria

- [ ] `deploy/podman/pasta-elenco.conf` e `deploy/podman/artificial-analysis.conf` existem e batem com o host
- [ ] `grep -c "API_KEY=" deploy/podman/artificial-analysis.conf` → `0`
- [ ] `grep -c "zaplaud-imagens" docs/zaplaud-paridade.md` → `0`
- [ ] `git status --short` sem arquivos seus fora do escopo
- [ ] Linha do 201 em `plans/README.md` atualizada (com o estado do Passo 3)

## STOP conditions

- O drop-in do host contém uma chave, token ou senha em vez de um caminho: não copie; relate ao dono sem imprimir o
  valor.
- O diretório de drop-ins do host tem arquivos diferentes dos quatro listados (alguém mudou o host desde o plano).
- No Passo 3, `diff -r` da cópia não sai vazio, ou o `/api/health` não volta em 30 s: restaure o `.conf`, reinicie e
  relate.
- O dono quer manter `~/projetos` montado (por exemplo, para a raiz de arquivos do produto): pule o Passo 3 e só
  versione também `zaplaud-imagens.conf` no Passo 1.

## Maintenance notes

- Drop-in novo no homex: entra primeiro em `deploy/podman/` e no comentário de `habblaud.container`.
- Se um dia `deploy.sh` passar a instalar drop-ins, os três `.conf` de `deploy/podman/` já estão prontos.
