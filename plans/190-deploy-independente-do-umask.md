# Plan 190: O deploy do homex funciona mesmo quando quem chama tem umask 077

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 190 em `plans/README.md`.
>
> **Drift check (rode primeiro)**: `git -C ~/Desenvolvimento/agentes/habblaud diff --stat b9f1cbed..HEAD -- deploy/podman/deploy.sh CONTRIBUTING.md CHANGELOG.md`
> Se `deploy/podman/deploy.sh` mudou desde o plano, compare com os trechos de "Estado atual"; divergência = STOP.

## Status

- **Priority**: P1
- **Effort**: S
- **Risk**: LOW
- **Depends on**: none
- **Category**: bug (ops)
- **Planned at**: commit `b9f1cbed`, 2026-12-17
- **Origem**: auditoria Codex 2026-12-10 a 16, achado HB-01 (HIGH)

## Why this matters

`deploy/podman/deploy.sh` cria o snapshot da release herdando o umask de quem chama. O shell dos agentes roda com
umask 0077: o export da tag e o `npm ci` saem com arquivos 600, o `podman build` copia esses modos para a imagem
(arquivos de `root`), e o Node do contêiner (que roda com o uid do usuário, `UserNS=keep-id`) não consegue ler o
`package.json`. Em 2026-12-13 o `deploy.sh v2026.12.13.6` derrubou a produção assim; houve rollback manual e um
`chmod 644` feito à mão dentro do snapshot. Depois deste plano, o script fixa o próprio umask e normaliza as
permissões do snapshot antes de publicá-lo, então qualquer shell consegue fazer deploy.

## Current state

- `deploy/podman/deploy.sh` — publica uma tag anotada no homex: exporta a tag para um diretório temporário,
  roda `npm ci`, move para `~/.local/share/habblaud/releases/<tag>`, constrói `localhost/habblaud:<tag>`,
  aponta `current` e reinicia os serviços. Não há `umask` em nenhum ponto. Trechos (HEAD `b9f1cbed`):

```bash
# deploy/podman/deploy.sh:7
set -euo pipefail
...
# deploy/podman/deploy.sh:26-38
if [[ ! -f $dir/node_modules/.package-lock.json || ! -f $dir/.release-commit || $(<"$dir/.release-commit") != "$commit" ]]; then
  [[ ! -e $dir ]] || { echo "O snapshot $dir não corresponde à tag $tag ou está incompleto." >&2; exit 1; }
  mkdir -p "$releases"
  tmp=$(mktemp -d "$releases/.tmp.XXXXXX")
  trap 'rm -rf "$tmp"' EXIT
  "$release_sh" export "$repo" "$tag" "$tmp" >/dev/null
  printf '%s\n' "$commit" > "$tmp/.release-commit"
  (cd "$tmp" && npm ci --no-audit --no-fund --loglevel=error)
  mv -T "$tmp" "$dir"
  trap - EXIT
fi
podman image exists "localhost/habblaud:$tag" \
  || podman build -f "$dir/deploy/podman/Containerfile" -t "localhost/habblaud:$tag" "$dir"
```

- `deploy/podman/Containerfile` — `COPY . .` no estágio de build e `COPY --from=builder /app/package.json` /
  `/app/dist` no final: os modos dos arquivos do snapshot vão para a imagem.
- `deploy/podman/habblaud.container:22` — `UserNS=keep-id`: o processo do contêiner roda com o uid do usuário,
  não como dono (`root`) dos arquivos copiados.
- `~/Desenvolvimento/_geral/release.sh export` faz `git archive <tag> | tar -x -C <dir>`; o `tar` aplica o umask
  do processo.
- `mktemp -d` sempre cria o diretório com modo 700, qualquer que seja o umask.
- Estilo do repositório: bash com `set -euo pipefail`, comentários curtos em português (ver o próprio
  `deploy.sh`). Mudança visível ao operador entra em "Não lançado" no `CHANGELOG.md` (regra do `AGENTS.md`).

## Commands you will need

| Purpose | Command (na raiz do repo) | Expected on success |
|---|---|---|
| Sintaxe | `bash -n deploy/podman/deploy.sh` | exit 0, sem saída |
| Lint de shell (se instalado) | `command -v shellcheck && shellcheck deploy/podman/deploy.sh` | sem avisos novos nas linhas alteradas |
| Prova local do umask | ver Passo 3 | lista vazia |
| Plano do verify | `bash scripts/verify.sh --dry-run` | exit 0 |

## Scope

**In scope** (os únicos arquivos que você pode modificar):
- `deploy/podman/deploy.sh`
- `CHANGELOG.md` (uma linha em "Não lançado" → "Corrigido")
- `plans/README.md` (só a linha do 190)

**Out of scope** (não toque):
- `~/Desenvolvimento/_geral/release.sh` — compartilhado por todos os repositórios; o `deploy.sh` resolve o próprio
  caso.
- Configuração de umask do shell do OMP/agentes — é ambiente do dono, não deste repositório.
- Snapshots e imagens já existentes no homex — mexer neles é ação de produção (ver Passo 5).
- Qualquer arquivo não commitado de outro agente que aparecer em `git status` (ex.: notas, SSE): não leia como estado
  esperado, não edite, não inclua no commit.

## Git workflow

- Trabalhe no único checkout `~/Desenvolvimento/agentes/habblaud`, no único branch `main`. Proibido: criar branch,
  worktree, `git stash`, modo `isolated`, `push --force`, `reset --hard`.
- Rode `git status --short` antes de começar e guarde a lista: arquivos sujos que não são seus ficam intactos.
- Commit só das suas linhas, pelo namespace `commit` do eval:
  `d = await commit.draft(); await d.only("deploy/podman/deploy.sh", "CHANGELOG.md", "plans/README.md"); await d.commit("fix(deploy): snapshot legível com qualquer umask", ["- umask 022 e permissões normalizadas antes de publicar (HB-01)"])`.
- Estilo de mensagem: Conventional Commits em português (ex.: `fix(deploy): keep the snapshot bridge unit on rollback`,
  `fix(zaplaud): anotações só marcam a revisão como vista depois de recarregar`).
- Não faça push, tag nem deploy sem o Passo 5.

## Steps

### Step 1: Fixar o umask no início do script

Logo depois de `set -euo pipefail` (linha 7), acrescente:

```bash
# O snapshot vira imagem e é lido pelo uid do contêiner (keep-id): não herdar o umask 077 de quem chama.
umask 022
```

**Verify**: `bash -n deploy/podman/deploy.sh && grep -n '^umask 022$' deploy/podman/deploy.sh` → exit 0 e uma linha
logo após `set -euo pipefail`.

### Step 2: Normalizar as permissões do snapshot antes do `mv`

Dentro do bloco do snapshot, entre o `npm ci` e o `mv -T "$tmp" "$dir"`, acrescente:

```bash
  chmod -R u+rwX,go+rX,go-w -- "$tmp"  # mktemp -d cria 700; o resto já sai 644/755 com o umask acima
```

Não acrescente `chmod` fora desse bloco: snapshots existentes são tratados no Passo 5, com autorização.

**Verify**: `bash -n deploy/podman/deploy.sh` → exit 0; `grep -n 'chmod -R u+rwX,go+rX,go-w' deploy/podman/deploy.sh`
→ uma linha, antes da linha do `mv -T`.

### Step 3: Provar localmente, sem tocar a produção

Reproduza só a parte do snapshot num diretório descartável sob `dados/` (não em `/tmp`), com umask 077 no shell
que chama, usando o `release.sh export` real e uma tag existente (ex.: a última de `git tag --sort=-creatordate | head -1`):

```bash
cd ~/Desenvolvimento/agentes/habblaud
tag=$(git tag --sort=-creatordate | head -1)
work=dados/prova-190; rm -rf "$work"; mkdir -p "$work"
( umask 077
  umask 022   # a linha do Passo 1
  t=$(mktemp -d "$work/.tmp.XXXXXX")
  ~/Desenvolvimento/_geral/release.sh export "$PWD" "$tag" "$t" >/dev/null
  chmod -R u+rwX,go+rX,go-w -- "$t"   # a linha do Passo 2
  find "$t" \( -type f ! -perm -o+r \) -o \( -type d ! -perm -o+rx \) | head )
rm -rf "$work"
```

(`npm ci` fica fora da prova: segue o mesmo umask.)

**Verify**: o `find` não imprime nada. Repita sem as duas linhas (`umask 022` e `chmod`) e confirme que o `find`
lista arquivos (prova de que o teste detecta o problema).

### Step 4: CHANGELOG e commit

Em `CHANGELOG.md`, seção "Não lançado", subseção "Corrigido" (crie a subseção se não existir, no formato das
vizinhas), uma linha: "Deploy no homex não deixa mais o Habblaud fora do ar quando é chamado de um shell com umask
077: o snapshot sai legível pelo contêiner." Commit como em "Git workflow".

**Verify**: `git show --stat HEAD` → só `deploy/podman/deploy.sh`, `CHANGELOG.md` e, se já atualizado,
`plans/README.md`.

### Step 5: Publicar (ação de produção) — STOP: peça autorização ao dono antes de rodar

Só com autorização expressa do dono nesta sessão. Comandos exatos:

```bash
cd ~/Desenvolvimento/agentes/habblaud
git push origin main
tag=$(~/Desenvolvimento/_geral/release.sh tag "$PWD" "Deploy independente do umask (HB-01)")
git push origin "$tag"
prev=$(readlink ~/.local/share/habblaud/current); prev=${prev#releases/}   # guarde para o rollback
( umask 077; deploy/podman/deploy.sh "$tag" )   # prova real: deploy a partir de umask 077
find ~/.local/share/habblaud/releases/"$tag" \( -type f ! -perm -o+r \) | head   # esperado: vazio
curl -fsS http://127.0.0.1:4747/api/health
```

Rollback (se a saúde falhar): `deploy/podman/deploy.sh "$prev"` (o script mantém a release anterior e a imagem dela).

Snapshots/imagens antigos com arquivos 600 (ex.: o `v2026.12.13.6` corrigido à mão) não são tocados por este plano;
se o dono quiser removê-los, isso é outra ação de produção a autorizar.

**Verify**: o `find` não imprime nada; `/api/health` responde `ok`; `systemctl --user is-active habblaud.service
habblaud-bridge.service` → `active` duas vezes.

## Test plan

Sem teste automatizado novo: o `deploy.sh` depende de podman e systemd, e o repositório não tem harness para ele. A
prova é o Passo 3 (com e sem a correção) e, com autorização, o deploy real do Passo 5 a partir de umask 077.

## Done criteria

- [ ] `bash -n deploy/podman/deploy.sh` exit 0
- [ ] `grep -c '^umask 022$' deploy/podman/deploy.sh` → `1`
- [ ] `grep -c 'chmod -R u+rwX,go+rX,go-w' deploy/podman/deploy.sh` → `1`, antes do `mv -T`
- [ ] Passo 3: `find` vazio com a correção e não vazio sem ela
- [ ] `git status --short` não mostra arquivo seu fora do escopo; arquivos sujos de outros agentes continuam como estavam
- [ ] Linha do 190 em `plans/README.md` atualizada

## STOP conditions

- `deploy.sh` não tem mais o bloco `mktemp`/`npm ci`/`mv -T` como no excerto.
- A prova do Passo 3 continua listando arquivos com a correção aplicada.
- Qualquer passo exigiria rodar `deploy.sh`, `podman`, `systemctl` ou mexer em `~/.local/share/habblaud` sem a
  autorização do Passo 5.
- O `release.sh export` falha para a tag escolhida (não tente consertar o `release.sh`).

## Maintenance notes

- Se o deploy passar a gerar arquivos sensíveis dentro do snapshot (hoje só código e `node_modules`), revise o
  `go+rX`: o diretório de releases fica legível por outros usuários locais.
- A pergunta da auditoria "o umask 077 vale para todos os shells do OMP?" fica em aberto: outros repositórios com
  deploy por snapshot podem ter o mesmo problema e não fazem parte deste plano.
- Revisor: confirme que o `chmod` só roda no snapshot novo (dentro do `if`), nunca num snapshot já publicado.
