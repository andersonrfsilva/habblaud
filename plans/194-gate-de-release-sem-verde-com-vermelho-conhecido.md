# Plan 194: O gate de release não fica verde com testes de UI vermelhos conhecidos: eles rodam ou estão em quarentena explícita

> **Instruções ao executor**: siga o plano passo a passo. Rode cada verificação e confira o resultado esperado antes
> de seguir. Se acontecer algo da seção "STOP conditions", pare e relate; não improvise. Ao terminar, atualize a
> linha do 194 em `plans/README.md`.
>
> **Drift check (rode primeiro)**: `git -C ~/Desenvolvimento/agentes/habblaud diff --stat b9f1cbed..HEAD -- scripts/verify.sh scripts/android-instrumented-ci.py android/app/src/androidTest/ docs/zaplaud-paridade.md CONTRIBUTING.md`
> Se `scripts/verify.sh` mudou, compare com "Estado atual"; divergência = STOP.

## Status

- **Priority**: P2
- **Effort**: M
- **Risk**: MED (mexe no gate de todo deploy)
- **Depends on**: plans/193-testes-em-aparelho-so-com-autorizacao.md (a trava e a regra de autorização para rodar a
  suíte no emulador); o Passo 1 precisa de autorização do dono
- **Category**: tests
- **Planned at**: commit `b9f1cbed`, 2026-12-17
- **Origem**: auditoria Codex 2026-12-10 a 16, achado HB-06 (MED)

## Why this matters

`scripts/verify.sh` é o gate de todo deploy (`deploy/podman/deploy.sh` o chama com a tag). Ele roda TypeScript,
traduções, testes Kotlin de host/JVM/unidade e o worker Live, mas **não** os testes instrumentados (emulador). Em
2026-12-16 a suíte instrumentada com fixture tinha 13 falhas, "as mesmas no commit anterior", e a sessão seguiu
publicando com "todos os testes passam". Um vermelho conhecido e tolerado esconde a próxima regressão na mesma
suíte. Depois deste plano: as falhas conhecidas estão marcadas uma a uma com `@Ignore("Quarentena HB-06: …")`, a suíte
instrumentada volta a ser um sinal (verde = sem falha nova), e o `verify.sh` diz em toda execução que os instrumentados
não rodaram nele e quantos testes estão em quarentena — nada de verde implícito.

## Current state

- `scripts/verify.sh` (HEAD `b9f1cbed`):

```bash
# scripts/verify.sh:17-27
model_dir=$HOME/.local/share/habblaud/live
kotlin=(:shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest)
if $dry; then
  if [[ -n $tag ]]; then printf 'git archive %s (%s); npm ci\n' "$tag" "$ref"; fi
  printf '%s\n' 'npm run typecheck; npm test; npm run i18n:check' "Gradle em cópia temporária: ${kotlin[*]}"
  ...
  exit 0
fi
# :39-49
(cd "$source" && npm run typecheck && npm test && npm run i18n:check)
rsync -a --exclude build --exclude .gradle "$source/android/" "$work/android/"
...
(cd "$work/android" && ./gradlew --max-workers=2 "${kotlin[@]}")
if [[ -x $model_dir/.venv/bin/python ]]; then
  (cd "$model_dir" && .venv/bin/python -B "$source/scripts/live/test_worker.py")
else
  echo 'Worker Live: ambiente não instalado, teste ignorado.'
fi
```

- `scripts/android-instrumented-ci.py` — roda a suíte instrumentada inteira (`:shared:connectedAndroidDeviceTest
  :app:connectedDebugAndroidTest`) com as fixtures (`scripts/android-smoke.ts` na porta 14748 e as de arquivos),
  valida os XML (`validate_results`, linhas 46-67: falha com qualquer `failures`/`errors` ou classe obrigatória sem
  teste executado; testes `skipped` não contam como executados). Classes obrigatórias (linhas 30-39) incluem
  `FixtureUiInstrumentedTest`.
- `android/app/src/androidTest/java/br/com/xlinx/habblaud/FixtureUiInstrumentedTest.kt` — 32 testes `@Test` de
  interface com fixture; nenhum `@Ignore` em todo o `android/` hoje. Testes citados nas falhas daquela sessão (lista
  **incompleta**, só pistas): `conversationReplacesListOnNarrowScreen`,
  `tabletListUsesFilteredServerWithoutChangingConversation`, `zeroClawClosedHistoryResumesOnlyThroughCast`,
  `tabletKeepsCastAndUsesFullConversationWidth`, `swipeAtConversationEndDoesNotOpenParallelChat`,
  `parallelChatAnswersWithoutTouchingTheConversation`, `longPressOnAttachmentAsksBeforeShakeAndShowsContext`,
  `allServersCanDismissFromRowWithoutAnOpenConversation`. Um dos motivos vistos: "Expected exactly '1' node but found
  '2' nodes that satisfy: (Text ... contains 'Responder')".
- `docs/zaplaud-paridade.md:185`: "Os testes de interface com fixture no emulador têm 13 falhas idênticas em
  `b717c551` e em `v2026.12.16.1`; não são regressão das mudanças de Live e anotações."
- `CONTRIBUTING.md:35-38,46` descreve o `verify.sh` e manda rodar os instrumentados à parte com
  `python3 scripts/android-instrumented-ci.py`.
- Regra do `AGENTS.md`: emulador só com autorização expressa do dono (o plano 193 transforma isso em trava:
  `ZAPLAUD_TESTE_AUTORIZADO=1` e `ANDROID_SERIAL`).
- Decisão de desenho deste plano (por que quarentena e não "o verify roda os instrumentados"): rodar a suíte exige
  emulador ligado e autorização do dono a cada release, e leva muitos minutos; o gate de deploy roda sem aparelho.
  Então o gate declara o que não rodou, e a suíte instrumentada, rodada à parte, só fica verde sem falha nova.

## Commands you will need

| Purpose | Command (na raiz do repo) | Expected on success |
|---|---|---|
| Plano do verify | `bash scripts/verify.sh --dry-run` | exit 0, inclui as linhas novas |
| Gate completo (sem aparelho) | `bash scripts/verify.sh` | exit 0, termina com o resumo novo |
| Compilar instrumentados | `cd android && ./gradlew --max-workers=2 :app:assembleDebugAndroidTest` | `BUILD SUCCESSFUL` |
| Suíte instrumentada (só com autorização) | ver Passo 1 | ver Passo 1 |

## Scope

**In scope**:
- `android/app/src/androidTest/java/br/com/xlinx/habblaud/*.kt` e `android/shared/src/androidDeviceTest/**/*.kt` —
  **só** acrescentar `@Ignore("Quarentena HB-06: …")` (e o import `org.junit.Ignore`) nos testes que falharam no
  Passo 1
- `scripts/verify.sh` (resumo final e linha no `--dry-run`)
- `docs/zaplaud-paridade.md` (troca da linha 185), `CONTRIBUTING.md` (uma frase sobre a quarentena)
- `plans/README.md` (linha do 194 e uma linha em "Achados anotados para depois" para consertar os testes)

**Out of scope**:
- Consertar a causa das falhas: é outro plano (registre como achado; o molde é o plano 116, que investigou dois
  instrumentados que já falhavam).
- Mudar a lógica de `validate_results` no `android-instrumented-ci.py`.
- Pôr emulador dentro do `verify.sh` ou do `deploy.sh`.
- `zaplaud-rs/**`, iOS.
- Arquivos não commitados de outros agentes em `git status`.

## Git workflow

- Único checkout `~/Desenvolvimento/agentes/habblaud`, único branch `main`. Proibido: branch, worktree, `git stash`,
  `isolated`, `push --force`, `reset --hard`. Exports de tag para comparação vão para `dados/` (ignorado pelo git) via
  `git archive`, nunca worktree.
- `git status --short` antes de começar; arquivos sujos que não são seus ficam intactos.
- Commit pelo namespace `commit` do eval, só os arquivos que você mudou (`d.only(...)`), mensagem
  `test(android): quarentena explícita dos instrumentados vermelhos e gate que diz o que não rodou` com corpo
  `- N testes com @Ignore("Quarentena HB-06"); verify.sh resume instrumentados e quarentena (HB-06)`.
- Sem push, tag ou deploy (o próximo deploy normal já usa o `verify.sh` novo).

## Steps

### Step 1: Levantar a lista exata de falhas — STOP: peça autorização ao dono antes de rodar

Exige emulador. Peça ao dono, nomeando o alvo: "rodar a suíte instrumentada no emulador `habblaud034` (API 36), sem o
celular". Sem autorização, pare aqui e relate; os Passos 4-5 (`verify.sh`) podem ser feitos sem ela, mas o plano não
fecha sem a lista.

Com autorização (o celular do dono não pode estar no `adb`; se estiver, peça para desconectar ou use o serial do
emulador e confira com `adb devices`):

```bash
cd ~/Desenvolvimento/agentes/habblaud
"$HOME/Android/Sdk/emulator/emulator" -avd habblaud034 -no-window -no-audio -no-snapshot-save -no-boot-anim &   # se ainda não estiver ligado
adb devices                                   # anote emulator-NNNN
export ANDROID_SERIAL=emulator-NNNN ZAPLAUD_TESTE_AUTORIZADO=1
export HB06_START=$(date +%s)                 # só XML desta execução (há XML antigo em build/)
python3 scripts/android-instrumented-ci.py; echo "exit $?"
python3 - <<'PY'
import os, pathlib, xml.etree.ElementTree as ET
start = int(os.environ['HB06_START'])
roots = [pathlib.Path('android/app/build/outputs/androidTest-results/connected'), pathlib.Path('android/shared/build/outputs')]
for root in roots:
    for f in root.rglob('*.xml'):
        if f.stat().st_mtime < start:
            continue
        for case in ET.parse(f).getroot().iter('testcase'):
            if case.find('failure') is not None or case.find('error') is not None:
                print(case.get('classname'), case.get('name'))
PY
```

Guarde a saída (classe + método) no relatório. Desligue o emulador se foi você quem ligou
(`adb -s "$ANDROID_SERIAL" emu kill`).

**Verify**: a lista tem nomes concretos. Se tiver exatamente 13 entradas, siga. Se tiver outro número, faça o
Passo 2 antes de qualquer `@Ignore`.

### Step 2: Separar falha antiga de regressão (só se a contagem não for 13, ou se o dono pedir)

Rode a mesma suíte num export de `v2026.12.16.1` (onde as 13 já existiam), com a mesma autorização:

```bash
rm -rf dados/hb06-v2026.12.16.1 && mkdir -p dados/hb06-v2026.12.16.1
git archive v2026.12.16.1 | tar -x -C dados/hb06-v2026.12.16.1
cp android/local.properties dados/hb06-v2026.12.16.1/android/
(cd dados/hb06-v2026.12.16.1 && npm ci --no-audit --no-fund && python3 scripts/android-instrumented-ci.py)
```

(Esse export é anterior ao plano 193: ele não tem a trava; tudo bem, a autorização já foi dada.) Extraia a lista do
mesmo jeito (trocando a raiz dos caminhos). Falha que existe na HEAD e não existe na tag antiga é **regressão**: não
vai para quarentena (STOP). Apague `dados/hb06-v2026.12.16.1` no fim.

**Verify**: toda falha da HEAD aparece também na lista da tag antiga.

### Step 3: Quarentena explícita, teste a teste

Para cada teste da lista (já classificado como antigo), acrescente acima do `@Test` (ou junto, se o arquivo usa
`@Test fun ...` na mesma linha):

```kotlin
@Ignore("Quarentena HB-06 (2026-12-17): falha conhecida desde v2026.12.16.1; causa não investigada")
```

com `import org.junit.Ignore`. Não apague nem mude o corpo de nenhum teste. Não use `@Ignore` na classe inteira.

**Verify**: `grep -rc 'Quarentena HB-06' android/app/src/androidTest android/shared/src/androidDeviceTest | awk -F: '{s+=$2} END {print s}'`
→ igual ao número de falhas do Passo 1; `cd android && ./gradlew --max-workers=2 :app:assembleDebugAndroidTest` →
`BUILD SUCCESSFUL`.

### Step 4: O `verify.sh` diz o que não rodou

Em `scripts/verify.sh`:

- No `--dry-run`, antes do `exit 0`, imprima:
  `Instrumentados Android: fora deste gate (rode python3 scripts/android-instrumented-ci.py com autorização do dono).`
- No fim da execução normal (depois do bloco do worker Live), imprima o resumo, contando a quarentena na fonte
  verificada (`$source`, que é o export da tag quando há tag):

```bash
# grep sem resultado sai 1; com pipefail e set -e isso derrubaria o gate.
quarantined=$({ grep -rho '@Ignore("Quarentena' "$source/android/app/src/androidTest" "$source/android/shared/src/androidDeviceTest" || true; } | wc -l)
echo "Instrumentados Android: NÃO executados por este gate; em quarentena: $quarantined teste(s) (@Ignore \"Quarentena\")."
```

Não transforme isso em falha do gate: o objetivo é que nenhum relatório possa dizer "todos os testes passam" sem essa
linha. (Se o dono quiser que quarentena > 0 bloqueie o deploy, é uma linha a mais; não faça sem pedido.)

**Verify**: `bash scripts/verify.sh --dry-run` → exit 0 e contém `Instrumentados Android: fora deste gate`;
`bash scripts/verify.sh` (sem tag; leva alguns minutos, sem aparelho) → exit 0 e a última linha é
`Instrumentados Android: NÃO executados por este gate; em quarentena: N teste(s)` com o N do Passo 3.

### Step 5: Documentação e índice

- `docs/zaplaud-paridade.md:185`: troque a frase por "Testes instrumentados em quarentena: procure
  `@Ignore(\"Quarentena HB-06` em `android/`; falham desde `v2026.12.16.1`, causa não investigada (plano 194). A
  suíte instrumentada só é verde sem falha nova."
- `CONTRIBUTING.md`, depois da frase dos instrumentados (linha ~46): "Teste que falha por motivo conhecido e não
  consertado agora vai para quarentena com `@Ignore(\"Quarentena <id>: <motivo>\")`; o `verify.sh` informa quantos
  há. Não aceite falha conhecida sem quarentena."
- `plans/README.md`, em "Achados anotados para depois (sem plano)": uma linha "HB-06 (2026-12-17): consertar os N
  instrumentados em quarentena (`@Ignore(\"Quarentena HB-06`), molde do plano 116; exige emulador autorizado."

**Verify**: `grep -c 'Quarentena HB-06' docs/zaplaud-paridade.md` → `1`; `grep -c 'Quarentena' CONTRIBUTING.md` → ≥ 1.

### Step 6: Prova de que a suíte volta a ser sinal — com a mesma autorização do Passo 1

Rode de novo `python3 scripts/android-instrumented-ci.py` com `ANDROID_SERIAL` e `ZAPLAUD_TESTE_AUTORIZADO=1`.

**Verify**: exit 0 e a linha `Android test results: T tests, 0 failures, 0 errors`. Sem autorização para esta segunda
execução, relate "quarentena aplicada, suíte não reexecutada".

## Test plan

- Sem teste novo de produto. A verificação é a própria suíte instrumentada (Passos 1 e 6, com autorização) e o
  `verify.sh` (Passo 4, sem aparelho).
- Regressão que o plano evita: uma 14ª falha nova deixa a suíte vermelha (antes ficava escondida entre as 13).

## Done criteria

- [ ] Lista exata das falhas registrada no relatório (classe + método), com a classificação "antiga" de cada uma
- [ ] Número de `@Ignore("Quarentena HB-06` = número de falhas antigas; nenhum corpo de teste alterado (`git diff` só mostra linhas de `@Ignore` e import)
- [ ] `bash scripts/verify.sh --dry-run` e `bash scripts/verify.sh` exit 0, com as linhas novas
- [ ] `docs/zaplaud-paridade.md`, `CONTRIBUTING.md` e "Achados anotados para depois" atualizados
- [ ] Suíte instrumentada verde no Passo 6, ou relatado que não foi reexecutada por falta de autorização
- [ ] Nenhum arquivo fora do escopo modificado por você
- [ ] Linha do 194 em `plans/README.md` atualizada

## STOP conditions

- O dono não autorizou o emulador (pare depois do Passo 4 e relate).
- O único aparelho no `adb` é físico, ou o celular do dono aparece em `adb devices` e não pode ser desconectado.
- Alguma falha da HEAD não aparece na tag antiga (regressão: relate, não ponha em quarentena).
- A suíte falha antes de rodar testes (fixture, `adb reverse`, Gradle): relate a mensagem; não ajuste o roteiro.
- Pôr um teste em quarentena tiraria de `FixtureUiInstrumentedTest` (ou de outra classe obrigatória das linhas
  30-39 do `android-instrumented-ci.py`) todos os testes executados — o `validate_results` passaria a falhar: relate.

## Maintenance notes

- Quarentena é dívida com nome: cada `@Ignore("Quarentena …")` precisa de um plano para sair. O `verify.sh` imprime o
  total em todo deploy; o revisor deve estranhar se o número subir.
- Se um dia o deploy tiver emulador disponível e autorizado, troque o resumo por uma chamada ao
  `android-instrumented-ci.py` no `verify.sh` (com a trava do plano 193) e remova a frase "fora deste gate".
