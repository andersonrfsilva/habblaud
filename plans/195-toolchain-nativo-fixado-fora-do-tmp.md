# Plan 195: O build nativo do Zaplaud desktop usa um GraalVM de release fixado por versão e checksum, instalado fora do `/tmp`

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 195 em `plans/README.md`.
>
> **Drift check (rode primeiro)**: `git -C ~/Desenvolvimento/agentes/habblaud diff --stat b9f1cbed..HEAD -- android/desktop/native-linux.sh android/desktop/native-macos.sh android/desktop/install-andersonix.sh docs/zaplaud-paridade.md`
> Se algum mudou, compare com "Estado atual"; divergência = STOP.

## Status

- **Priority**: P2
- **Effort**: M
- **Risk**: LOW
- **Depends on**: plans/arquivo/193-testes-em-aparelho-so-com-autorizacao.md só para a linha da trava em
  `install-andersonix.sh` (se o 193 ainda não foi feito, não acrescente a trava aqui); parte macOS depende da decisão
  abaixo
- **Category**: dx / supply chain
- **Planned at**: commit `b9f1cbed`, 2026-12-17
- **Origem**: auditoria Codex 2026-12-10 a 16, achado HB-02 (MED); toca HB-15 (resíduos em `/tmp`)

## Decision required (só para a parte macOS; a parte Linux não espera)

O executável macOS foi construído com GraalVM CE **25.7.0-dev** (build de desenvolvimento de 2026-12-14, baixado de
`graalvm-ce-dev-builds`), instalado no macmira em `~/opt/graalvm-ce-25.7.0-dev`. O plano 180 escolheu essa build
porque precisava de "GraalVM 25 com AWT no Darwin" e do contorno de oracle/graal#13994; não há registro de teste com
um GraalVM de release no Mac. Opções:

- **A — Testar um release e trocar se passar (recomendada).** Baixar Oracle GraalVM 25.0.4 para macOS aarch64 (o
  mesmo release do Linux, checksum publicado abaixo), gerar o app com ele e rodar o roteiro
  `android/desktop/macos-smoke/smoke.sh`. Passou: fixa esse release. Falhou: cai para B. Implica uma rodada de build
  (~26 min) e smoke na sessão gráfica do macmira, com autorização.
- **B — Fixar a build de desenvolvimento atual.** Registrar URL exata e sha256 do arquivo da build `25.7.0-dev`
  usada, guardar uma cópia do arquivo fora do `/tmp` (as dev builds somem do GitHub) e aceitar compilador de
  desenvolvimento em produção. Reprodutível, mas sem as garantias de um release.
- **C — Deixar o nativo do macOS como experimental.** Sem release fixado; o app JVM (`Zaplaud.app`) continua sendo
  o oficial no Mac e o nativo não é distribuído.

**STOP**: não faça os Passos 6-7 (macOS) até o dono escolher uma opção e ela estar escrita na linha do 195 em
`plans/README.md` (ex.: "Decisão do dono 2026-12-xx: A"). Os Passos 1-5 (Linux) podem ser feitos antes.

## Why this matters

O binário nativo do Zaplaud desktop é instalado nas máquinas do dono. No homex, o compilador (GraalVM) só existe em
`/tmp/zapgraal.VSaL/graal`, que o `systemd-tmpfiles` apaga; o próprio `install-andersonix.sh` usa esse caminho como
padrão. O `native-linux.sh` só confere "versão 25.x", então qualquer GraalVM 25 serve e o build não é reproduzível.
No Mac, o binário de produção sai de uma build de desenvolvimento sem checksum registrado. Depois deste plano: a versão
e o sha256 do GraalVM de cada plataforma ficam no repositório, um instalador baixa e confere o arquivo, instala fora
do `/tmp`, e os scripts de build recusam qualquer outro GraalVM.

## Current state

- `android/desktop/native-linux.sh` (HEAD `b9f1cbed`) — build nativo Linux:

```bash
# :4-7
: "${GRAALVM_HOME:?Defina GRAALVM_HOME (GraalVM 25)}"
version=$("$GRAALVM_HOME/bin/native-image" --version)
printf '%s\n' "$version"
[[ $version =~ ^native-image[[:blank:]]+25\. ]] || { echo 'Use GraalVM Native Image 25.x.' >&2; exit 1; }
# :10-20  --pgo usa default.iprof; --pgo=<perfis> usa os caminhos dados (as builds de release usaram /tmp/zapgraal.VSaL/train/login.iprof)
# :27  cp "$GRAALVM_HOME/lib/libjawt.so" "$out/lib/"
```

- `android/desktop/native-macos.sh:5` — `: "${GRAALVM_HOME:?Defina GRAALVM_HOME (GraalVM 25 com suporte a AWT no Darwin)}"`;
  não confere versão nenhuma; copia `libjawt.dylib` e fontes de `$GRAALVM_HOME/lib` (linha 28).
- `android/desktop/install-andersonix.sh` — gera da tag e instala no andersonix:

```bash
# :5-6  "A árvore de build fica em /tmp/zaplaud-build ... GRAALVM_HOME padrão: /tmp/zapgraal.VSaL/graal."
# :12   export GRAALVM_HOME=${GRAALVM_HOME:-/tmp/zapgraal.VSaL/graal} JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk}
# :16   build=/tmp/zaplaud-build
# :26   (cd "$build/android" && bash desktop/native-linux.sh) > /tmp/zaplaud-native-build.log 2>&1 \
```

- O GraalVM em uso no homex, conferido em 2026-12-17: `/tmp/zapgraal.VSaL/graal/release` diz
  `GRAALVM_VERSION="25.0.4"`, `JAVA_VERSION="25.0.4"`, módulos `com.oracle.graal.graal_enterprise` (é **Oracle
  GraalVM**, não CE). O arquivo baixado `/tmp/zapgraal.VSaL/jdk.tar.gz` tem sha256
  `76007c309f821aaf435bce63162ea0395587fc77350801c81643fe7feea37276`, igual ao publicado pela Oracle em
  `https://download.oracle.com/graalvm/25/archive/graalvm-jdk-25.0.4_linux-x64_bin.tar.gz.sha256`.
- Para macOS aarch64, a Oracle publica `https://download.oracle.com/graalvm/25/archive/graalvm-jdk-25.0.4_macos-aarch64_bin.tar.gz`
  com sha256 `0b79e23c133facbad2f7aa55a3b76d17bd59d2fa15e2735bb63391ace223fd13` (lido de `….tar.gz.sha256` em
  2026-12-17). Não testado no Mac.
- Licença: Oracle GraalVM sai sob a "GraalVM Free Terms and Conditions" (uso gratuito, inclusive em produção); o
  `LICENSE.txt` vem dentro do arquivo. CE seria GPLv2+CPE. Não mude de distribuição sem dizer isso no relatório.
- Convenções: ferramentas do dono no homex ficam em `~/.local/opt/` (ex.: `~/.local/opt/jdk-25.0.5+8`); no macmira,
  `~/opt/`. Caches em `~/.cache/`. Scripts em bash com `set -euo pipefail`, comentários curtos em português.
- `docs/zaplaud-paridade.md:18,24,49` documentam `GRAALVM_HOME` e dizem que no homex o GraalVM "só existe em
  `/tmp/zapgraal.VSaL/graal`".

## Commands you will need

| Purpose | Command (na raiz do repo) | Expected on success |
|---|---|---|
| Sintaxe | `bash -n android/desktop/graalvm.sh android/desktop/native-linux.sh android/desktop/native-macos.sh android/desktop/install-andersonix.sh` | exit 0 |
| Instalar o GraalVM fixado (homex) | `bash android/desktop/graalvm.sh --install` | imprime o `GRAALVM_HOME` em `~/.local/opt/graalvm/…` |
| Build nativo rápido a partir de uma tag | ver Passo 4 | binário em `desktop/build/native-linux/zaplaud` |

## Scope

**In scope**:
- `android/desktop/graalvm.lock` (criar), `android/desktop/graalvm.sh` (criar)
- `android/desktop/native-linux.sh`, `android/desktop/native-macos.sh`, `android/desktop/install-andersonix.sh`
- `docs/zaplaud-paridade.md` (linhas sobre `GRAALVM_HOME`)
- `CHANGELOG.md` só se o projeto registra mudanças de build ali (veja se há entradas de build em "Não lançado"; se
  não houver, não acrescente)
- `plans/README.md` (só a linha do 195)

**Out of scope**:
- Apagar `/tmp/zapgraal.VSaL`, `/tmp/zaplaud-build` ou qualquer resíduo (HB-15): só com autorização do dono, como
  passo à parte (Passo 5).
- Mudar flags do `native-image`, metadados de reachability, PGO além da guarda do Passo 3.
- `zaplaud-rs/**` (bloqueado), Gradle/JDK do Gradle (`JAVA_HOME` continua como está).
- Arquivos não commitados de outros agentes em `git status`.

## Git workflow

- Único checkout `~/Desenvolvimento/agentes/habblaud`, único branch `main`. Proibido: branch, worktree, `git stash`,
  `isolated`, `push --force`, `reset --hard`.
- `git status --short` antes de começar; arquivos sujos que não são seus ficam intactos.
- Commit pelo namespace `commit` do eval, só os arquivos do escopo (`d.only(...)`), mensagem
  `build(desktop): GraalVM de release fixado por checksum, fora do /tmp` com corpo
  `- graalvm.lock + graalvm.sh --install; scripts recusam outra versão (HB-02)`.
- Build de release e instalação em máquina do dono só a partir de tag anotada
  (`~/Desenvolvimento/_geral/release.sh tag ~/Desenvolvimento/agentes/habblaud`), nunca da árvore de trabalho.

## Steps

### Step 1: Fixar versão e checksum no repositório

Crie `android/desktop/graalvm.lock`, uma linha por plataforma, campos separados por espaço:

```
# plataforma versão url sha256 — conferir o sha256 com o .sha256 publicado ao trocar de versão
linux-x64 25.0.4 https://download.oracle.com/graalvm/25/archive/graalvm-jdk-25.0.4_linux-x64_bin.tar.gz 76007c309f821aaf435bce63162ea0395587fc77350801c81643fe7feea37276
```

A linha `macos-aarch64` só entra no Passo 6, conforme a decisão.

Antes de commitar, confira de novo: `curl -fsSL <url>.sha256` → o mesmo valor.

**Verify**: `awk '!/^#/ {print NF}' android/desktop/graalvm.lock` → `4`.

### Step 2: Instalador e resolvedor `graalvm.sh`

Crie `android/desktop/graalvm.sh` (executável):

- Plataforma: `linux-x64` em `Linux x86_64`, `macos-aarch64` em `Darwin arm64`; outra → erro.
- Lê a linha da plataforma no `graalvm.lock` ao lado do script; sem linha → erro "GraalVM não fixado para <plataforma>".
- Destino: `${ZAPLAUD_GRAALVM_ROOT:-$HOME/.local/opt/graalvm}/<versão>` no Linux e
  `${ZAPLAUD_GRAALVM_ROOT:-$HOME/opt/graalvm}/<versão>` no macOS.
- Sem argumento: se `<destino>/release` existe e contém `GRAALVM_VERSION="<versão>"`, imprime o `GRAALVM_HOME`
  (no macOS, o `Contents/Home` dentro do destino, que é onde o tar da Oracle põe o JDK) e sai 0; senão erro
  "rode bash android/desktop/graalvm.sh --install".
- `--install`: baixa com `curl -fL` para `~/.cache/zaplaud/graalvm-<versão>-<plataforma>.tar.gz` (não `/tmp`),
  confere `sha256sum -c` (no macOS, `shasum -a 256 -c`) contra o valor do lock — falha apaga o arquivo e sai 1 —,
  extrai para um diretório temporário **dentro** da raiz de destino e renomeia o único diretório de topo do
  tar (no Linux, `graalvm-jdk-25.0.4+…`) para `<destino>` (mesma partição, `mv` atômico). Já instalado e correto → só imprime.
- Nunca usa `sudo`; nunca escreve fora de `~/.cache/zaplaud` e da raiz de destino.

**Verify**: `bash -n android/desktop/graalvm.sh`;
`ZAPLAUD_GRAALVM_ROOT=$PWD/dados/graalvm-teste bash android/desktop/graalvm.sh; echo $?` → mensagem de "rode … --install"
e exit ≠ 0 (diretório vazio, `dados/` é ignorado pelo git); depois apague `dados/graalvm-teste`.

### Step 3: Scripts de build usam só o GraalVM fixado

- `native-linux.sh`: troque as linhas 4-7 por:

```bash
GRAALVM_HOME=${GRAALVM_HOME:-$(bash desktop/graalvm.sh)}
pinned=$(awk '$1 == "linux-x64" {print $2}' desktop/graalvm.lock)
grep -qx "GRAALVM_VERSION=\"$pinned\"" "$GRAALVM_HOME/release" \
    || { echo "GRAALVM_HOME não é o GraalVM fixado ($pinned em desktop/graalvm.lock)." >&2; exit 1; }
"$GRAALVM_HOME/bin/native-image" --version
```

  (O script já fez `cd "$(dirname "$0")/.."`, então `desktop/…` resolve a partir de `android/`.)
- `native-linux.sh`, tratamento de `--pgo=`: recuse perfis sob `/tmp` (`[[ $(realpath -- "$p") != /tmp/* ]]` para
  cada perfil) com a mensagem "Perfil PGO em /tmp não é reproduzível; guarde-o fora do /tmp." O `--pgo` sem caminho
  (`default.iprof`) continua.
- `native-macos.sh`: mesma troca da linha 5, com `macos-aarch64`, mantendo os outros requisitos (`JAVA_HOME`,
  `ZAPLAUD_VERSION`). Enquanto não houver linha `macos-aarch64` no lock (antes do Passo 6), o script falha com a
  mensagem do `graalvm.sh` — é o comportamento pretendido até a decisão.
- `install-andersonix.sh`: linha 12 sem padrão em `/tmp`
  (`export GRAALVM_HOME=${GRAALVM_HOME:-$(bash "$repo/android/desktop/graalvm.sh")} JAVA_HOME=…`); `build` em
  `${XDG_CACHE_HOME:-$HOME/.cache}/zaplaud-build` e o log em `${XDG_CACHE_HOME:-$HOME/.cache}/zaplaud-native-build.log`;
  atualize o comentário das linhas 5-6. (A trava do plano 193 nesse arquivo fica como está, se já existir.)

**Verify**: `bash -n` dos três; `grep -n '/tmp' android/desktop/native-linux.sh android/desktop/native-macos.sh android/desktop/install-andersonix.sh`
→ só a guarda de PGO do `native-linux.sh`.

### Step 4: Instalar no homex e provar o build Linux

Instalar o GraalVM em `~/.local/opt/graalvm/25.0.4` é mudança local na máquina de desenvolvimento (não produção):

```bash
cd ~/Desenvolvimento/agentes/habblaud
bash android/desktop/graalvm.sh --install
```

Prova de build a partir de commit, sem instalar em lugar nenhum (o binário fica no export, em `dados/`). O export usa
`git archive HEAD`: faça antes o commit dos Passos 1-3 (mensagem do "Git workflow"); a documentação do Passo 7 pode
ir num commit seguinte.

```bash
rm -rf dados/prova-195 && mkdir -p dados/prova-195
git archive HEAD | tar -x -C dados/prova-195
cp android/local.properties dados/prova-195/android/
(cd dados/prova-195/android && ZAPLAUD_RAPIDO=1 bash desktop/native-linux.sh)
ls -l dados/prova-195/android/desktop/build/native-linux/zaplaud
GRAALVM_HOME=$HOME/.local/opt/jdk-25.0.5+8 bash -c 'cd dados/prova-195/android && bash desktop/native-linux.sh'; echo "exit $?"   # JDK que não é o fixado
rm -rf dados/prova-195
```

**Verify**: `graalvm.sh --install` imprime `…/.local/opt/graalvm/25.0.4` e o sha256 confere; o primeiro build gera
`zaplaud` (~2 min com `-Ob`); o segundo, com um JDK que não é o fixado, sai com `exit 1` e "não é o GraalVM
fixado" antes de qualquer Gradle.

### Step 5: Resíduos e instalação no andersonix — STOP: peça autorização ao dono antes de rodar

Cada item abaixo é ação separada; peça autorização nomeando-o:

1. Instalar no andersonix a partir de uma tag nova (máquina do dono, reabre o app dele):
   `tag=$(~/Desenvolvimento/_geral/release.sh tag "$PWD" "Toolchain nativo fixado (HB-02)") && git push origin main "$tag" && bash android/desktop/install-andersonix.sh "$tag"`.
   Rollback: o script guarda o anterior em `~/.local/opt/zaplaud-kotlin/zaplaud.prev` no andersonix;
   `ssh -o BatchMode=yes -o HostKeyAlias=100.87.7.108 anderson@10.10.10.247 'cd ~/.local/opt/zaplaud-kotlin && mv -f zaplaud.prev zaplaud'`.
2. Remover `/tmp/zapgraal.VSaL` e `/tmp/zaplaud-build` do homex (HB-15), depois do item 1 provar o toolchain novo:
   `gio trash /tmp/zapgraal.VSaL /tmp/zaplaud-build` (não `rm -rf`).

**Verify**: item 1 imprime "andersonix: <tag> instalado"; item 2: `ls /tmp/zapgraal.VSaL` → não existe.

### Step 6: macOS — só depois da decisão registrada (ver "Decision required")

- **Opção A**: acrescente ao lock
  `macos-aarch64 25.0.4 https://download.oracle.com/graalvm/25/archive/graalvm-jdk-25.0.4_macos-aarch64_bin.tar.gz 0b79e23c133facbad2f7aa55a3b76d17bd59d2fa15e2735bb63391ace223fd13`
  (reconfira o `.sha256` publicado). No macmira (STOP: autorização do dono para cada passo no Mac remoto e na sessão
  gráfica dele), a partir de uma tag: export da tag para `~/Library/Caches/zaplaud-build-<tag>`, `bash
  android/desktop/graalvm.sh --install`, `ZAPLAUD_VERSION=<tag sem v> JAVA_HOME=<JDK 17> bash
  android/desktop/native-macos.sh`, e na sessão gráfica `bash android/desktop/macos-smoke/smoke.sh "<app>"` (com a
  trava do plano 193: `ZAPLAUD_TESTE_AUTORIZADO=1`). Passou → commit do lock. Falhou → relate a falha e aplique B só se
  o dono confirmar.
- **Opção B**: identifique no macmira o arquivo da build `25.7.0-dev` usada (URL do release em
  `graalvm/graalvm-ce-dev-builds` e o nome exato do asset `…darwin-aarch64…`), calcule o sha256, copie o arquivo para
  um lugar fora do `/tmp` escolhido pelo dono (ex.: `~/dados/toolchains/` no homex), e registre no lock a linha
  `macos-aarch64 25.7.0-dev <url> <sha256>`; o `graalvm.sh` compara `GRAALVM_VERSION` do `release` — confira o
  valor exato que a dev build escreve lá e use-o como versão.
- **Opção C**: não acrescente linha macOS; em `docs/zaplaud-paridade.md:49` escreva que o nativo do macOS é
  experimental e não distribuído.

**Verify**: A ou B: `bash android/desktop/graalvm.sh` no macmira imprime o `GRAALVM_HOME` fixado e o smoke termina
com `smoke ok`. C: `grep -c macos-aarch64 android/desktop/graalvm.lock` → `0`.

### Step 7: Documentação e commit

`docs/zaplaud-paridade.md`: na linha 18, "`GRAALVM_HOME` apontando para GraalVM 25" → "o GraalVM fixado em
`android/desktop/graalvm.lock` (instale com `bash desktop/graalvm.sh --install`; os scripts o encontram sozinhos)";
remova a frase da linha 24 sobre `/tmp/zapgraal.VSaL`; na linha 49, troque o caminho do macmira conforme a decisão.
Commit como em "Git workflow" (pode ser um commit para Linux, Passos 1-4 e 7, e outro para macOS, Passo 6).

**Verify**: `grep -n 'zapgraal' docs/zaplaud-paridade.md android/desktop/*.sh` → nada.

## Test plan

- Sem teste unitário: a lógica nova é download + checksum + comparação de versão em shell. Provas:
  - Passo 2: resolvedor falha sem instalação;
  - Passo 4: instalação confere o sha256; build com o fixado passa; build com outro JDK é recusado antes do Gradle;
  - guarda de PGO: `bash desktop/native-linux.sh --pgo=/tmp/x.iprof` (em `android/`) sai 1 com a mensagem, antes do Gradle.
- macOS: smoke do roteiro existente, com autorização (Passo 6).

## Done criteria

- [ ] `android/desktop/graalvm.lock` com `linux-x64 25.0.4 <url> 76007c30…37276`; `graalvm.sh` existe e é executável
- [ ] `grep -rn 'zapgraal' android/desktop docs/zaplaud-paridade.md` → nada
- [ ] `native-linux.sh` recusa GraalVM que não é o fixado e perfil PGO em `/tmp`
- [ ] Build `-Ob` a partir de `git archive HEAD` passou no homex com o GraalVM em `~/.local/opt/graalvm/25.0.4`
- [ ] Decisão macOS registrada no `plans/README.md` e Passo 6 feito conforme ela (ou plano parado esperando a decisão)
- [ ] Nenhum arquivo fora do escopo modificado por você
- [ ] Linha do 195 em `plans/README.md` atualizada

## STOP conditions

- O `.sha256` publicado pela Oracle não bate com o valor deste plano (arquivo trocado ou URL mudou): não atualize o
  lock por conta própria; relate.
- O tar da Oracle não tem a estrutura esperada (um único diretório de topo com `bin/native-image` e `release`, no Linux; com `Contents/Home`, no macOS).
- A decisão macOS não está registrada e o próximo passo é o 6.
- Qualquer ação no andersonix, no macmira ou remoção em `/tmp` sem a autorização do Passo 5/6.
- O build com o GraalVM fixado falha onde o do `/tmp` passava (mesma versão, então não deveria): relate o log.

## Maintenance notes

- Trocar de versão = editar uma linha do lock (versão, URL, sha256 do `.sha256` publicado) e rodar `--install`;
  revise o `reachability-metadata.json` do macOS, que depende da versão.
- O `graalvm.sh` não apaga versões antigas em `~/.local/opt/graalvm/`; limpe à mão depois de trocar.
- Se o dono quiser CE em vez de Oracle GraalVM (licença), o lock muda de URL; a lógica não.
