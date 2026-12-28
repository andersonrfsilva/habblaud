# Plan 233: Copiar e colar no Zaplaud do Mac funciona sempre

> **Executor**: siga os passos em ordem, rode cada verificação e pare nas STOP conditions. Não atualize `plans/README.md`: o revisor cuida do índice.
> **Drift check primeiro**: rode "Audited state". Hash diferente: compare com "Current state"; se não bater, STOP.

## Status

- **Priority**: P1 | **Effort**: M | **Risk**: MED | **Depends on**: none | **Category**: bug
- **Covers**: 1 colar após refoco; 2 "há texto para colar" velho; 3 cópia da seleção mais recente; 4 resposta recolhida selecionável; 5 aviso de limite; 6 ⌘A com seleção parcial; 7 resposta paralela estável; 8 rótulos fora da seleção; 9 testes; 10 rascunho antigo sobre texto novo
- **Planned at**: `805c16e8`, 2026-12-28

## Why this matters

O dono relata copiar e colar inconsistente e intermitente no Zaplaud do Mac. O app instalado lá é o do iPad (Catalyst), em UIKit + Compose 1.12.2. O uso típico (selecionar resposta, ⌘C, clicar no campo vazio, ⌘V) cai num defeito do Compose, e outros pontos nossos copiam texto velho, recusam a colagem calados ou apagam o que foi colado.

## Current state

Fatos do Compose 1.12.2 (tag `v1.12.2`, conferidos na fonte):
- Cada foco cria nova `UIView` de entrada. `NativeTextInputView.canPerformAction` só aceita `copy:`/`paste:`/`cut:` com o bloco preenchido; os blocos só são reenviados quando texto, cursor ou disponibilidade mudam. Campo vazio refocado fica sem `paste:`. `ComposeTextInputView` (demais campos) tem o mesmo problema.
- `hasAvailableTextToPaste` é lido ao compor o campo e depois só após ação de edição.
- `selectAll:` da view nativa só vale com seleção vazia.
- As duas views são `UITextInput`. `insertText(t)` faz `commitText`, que troca a seleção; mas `insertText("\n")` executa a ação do teclado (**envia a mensagem**). `replace(_:withText:)` não executa.
- Ação recusada pela view sobe a cadeia de responders até o `AppDelegate`.
- `SelectionRegistrarImpl.subselections` é `mutableStateOf`.

No projeto (K = `android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud`):
- `ios/Zaplaud/AppDelegate.swift`: `canPerformAction` trata `escapeBack`, `returnSend` e `copy(_:)`; `copy(_:)` chama `performCopySelection()` e senão `super.copy`. Não há `paste` nem `selectAll`. `FirstResponder.current` já existe no arquivo.
- `SelectionCopy.ios.kt`: `registrars` é um `mutableSetOf`; `selectedText()` devolve o primeiro com seleção, na ordem de registro.
- `K/MessageComposer.kt`, `onInput`: `else if (currentSession() && value.text.length <= MESSAGE_TEXT_LIMIT - (draftText.length - draft.body.length))`, sem `else`. O contador em `supportingText` só aparece a partir de 18000.
- `K/AsideSheet.kt`: `TextField(draft, { if (it.length <= ASIDE_QUESTION_MAX) draft = it }`; `AsideTurnView` usa `Markdown(remember(turn.answer) { chatMarkdown(turn.answer) }, flavour = chatFlavour, …)`, sem `retainState`.
- `K/NotesScreen.kt`: `NoteDraft.edit` faz `if (next.length > NOTE_MAX_TEXT) return`; a edição faz `if (it.length <= NOTE_MAX_TEXT) editText = it`.
- `K/ReadingScreen.kt`, `EntryView`: `if (summarized && !expanded) { Column(Modifier….clickable { …onExpanded(true) }) { … Text(shown…) ; Text(summary_label) } }`, sem `SelectionContainer`. No ramo expandido já se usa `rememberMarkdownState(…, retainState = true, flavour = chatFlavour)`: é o exemplo para o passo 6.
- `K/MermaidCodeFence.kt` `CopyableCode` (TextButton "Copiar") e `K/ToolGroup.kt` `ToolText` (rótulo, `Action` Copiar e `Action` Ver tudo) ficam dentro de `SelectionContainer`.
- `K/data/MessageController.kt`: `start()` → `open(key)` põe `loading = false` na hora quando já há rascunho; depois do disco faz `val draft = saved.draft.also { drafts[key] = it }` e publica `draft`. O `token != generation` não cobre `edit()`. No fim de `send`, `drafts[key] = saved.draft` e `copy(draft = saved?.draft …)` têm a mesma janela. `edit()` usa `revision + 1`, e a limpeza após envio também: **as revisões empatam**, e `edit()` só grava no disco se a do disco for menor.

Convenções: comentários e textos em português, comentário só para o porquê; textos visíveis em `composeResources/values/strings.xml`; todo `SelectionContainer` leva `SelectionCopyHook()` dentro; mudança visível entra em "Não lançado" do `CHANGELOG.md`.

## Audited state

```bash
sha256sum -c <<'SUMS'
be1c4576a63c45fcdabdddd4b7b5e5c9d1ad14476be797e352f73d93266b6e3d  ios/Zaplaud/AppDelegate.swift
5737f17def6e564202e19c62ef014141a7063d62bc96327355438afad0758cc9  android/shared/src/iosMain/kotlin/br/com/xlinx/habblaud/SelectionCopy.ios.kt
1ffcb504a287270011e54ca3344eb251b76def0dac9c22ccfff439d93211058d  android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/MessageComposer.kt
f59284c7cb769d0cc292911a84445569013b65eb49eee1c72e90e1db69f630b4  android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/AsideSheet.kt
5c27d80a7f0e3e5acfbca013daf2783cf60ef4a851b0eeab8be76b12ea3d0dc2  android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/NotesScreen.kt
7f69171028b2faf1871b5b0bbd3d5b9a5f3b2f1ba82dd5ab762e3a7956a138df  android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ReadingScreen.kt
cedd55e78645038a7af4791e462f8bb811deb51aea02c1ec97192e2834caf49b  android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/MermaidCodeFence.kt
d05d49c3eb14950ef31b533d74098a7f9f71656ef1597c09240faee0dd220b0c  android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/ToolGroup.kt
e28e425e0fe17ebce5cb32428f3d5c08e6d634b529a2167cfeda0f9c0a029810  android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/data/MessageController.kt
4d90c285598eff2471642c58f698d0cb5efc84ab071b24350a991c7ba64a4db5  android/shared/src/commonMain/composeResources/values/strings.xml
6469900b245a4e625eeb54ea14255615e66fabd8494d5d361f46da1947e0fb07  android/shared/src/commonTest/kotlin/br/com/xlinx/habblaud/MessageForegroundTest.kt
84434842dc7b51ca28e85494d02f58cb8bd1f2986f006e836adccd727f3835ee  android/shared/src/jvmTest/kotlin/br/com/xlinx/habblaud/ComposerParityTest.kt
3ab024c52587fd9108f460ca107947509598fdca7961ebb4d853d64c7cc58876  docs/zaplaud-paridade.md
34e0f51b16db97e6c998a4365a8869e8da467eb424a9c2c55f41d347fdc71d1b  CHANGELOG.md
SUMS
test ! -e android/shared/src/jvmTest/kotlin/br/com/xlinx/habblaud/SelectionTest.kt && echo "absent OK"
```

## Commands you will need

| Para | Comando (raiz do repo) | Esperado |
|---|---|---|
| Testes focados | `android/gradlew -p android :shared:jvmTest --tests '*ComposerParityTest*' --tests '*SelectionTest*' --tests '*MessageForegroundTest*'` | exit 0 |
| Host Android | `android/gradlew -p android :shared:testAndroidHostTest` | exit 0 |
| Kotlin iOS | `android/gradlew -p android :shared:compileKotlinIosArm64` | exit 0; se o Linux não suportar o alvo (tarefa SKIPPED), registre: o revisor compila no Mac |

## Scope

**In scope**: os arquivos de "Audited state" e `android/shared/src/jvmTest/kotlin/br/com/xlinx/habblaud/SelectionTest.kt` (criar).

**Out of scope**: `zaplaud-rs/`; versão do Compose; número de versão, tag, push, publicação; colar imagem ou arquivo; trocar o menu Editar padrão; ligar `isNewContextMenuEnabled`; qualquer acesso ao Mac, emulador, simulador ou aparelho.

## Git workflow

Branch único `main`, neste checkout, sem worktree nem stash. Commits por unidade lógica com o namespace `commit` do eval, só das suas linhas, no estilo `fix(ios): …` / `fix(zaplaud): …`. Sem push e sem tag.

## Steps

### 1. Colar e Selecionar tudo no AppDelegate (1, 2, 6)
Em `canPerformAction`, só no Mac (`ProcessInfo.processInfo.isMacCatalystApp || .isiOSAppOnMac`) e com `FirstResponder.current as? UITextInput`:
- `paste(_:)`: true se `UIPasteboard.general.hasStrings` (consulta na hora).
- `selectAll(_:)`: true se o documento não está vazio.

`paste(_:)`: lê `UIPasteboard.general.string`; se houver texto marcado, `unmarkText()`; texto igual a `"\n"` entra por `replace(selectedTextRange, withText:)`, porque `insertText("\n")` envia; o resto por `insertText`. `selectAll(_:)`: `selectedTextRange = textRange(from: beginningOfDocument, to: endOfDocument)`.

São alternativas: só rodam quando a view recusou, então não há colagem dupla. Nunca leia texto do campo para copiar ou recortar: o Compose bloqueia isso na senha, e assim deve ficar. Se algum preview usar `WKWebView`, recuse quando o first responder estiver dentro dele. Em `copy(_:)`, retire o `super.copy`: a seleção pode sumir entre a validação e a ação, e o UIResponder não garante implementação.

**Verify**: `rg -n 'func (paste|selectAll|copy)\(|super\.copy' ios/Zaplaud/AppDelegate.swift` → três funções e nenhum `super.copy`.

### 2. Copiar a seleção mais recente (3)
Em `SelectionCopyHook`, observe `registrar.subselections` com `snapshotFlow`; quando não vazia, mova o registro para o fim do conjunto (remove + add) só se ele ainda estiver registrado. `selectedText()` percorre do mais recente para o mais antigo. Mantenha a remoção no `onDispose`.

**Verify**: comando Kotlin iOS da tabela.

### 3. Rascunho antigo não apaga texto novo (10)
Em `open()` e no fim de `send()`: guarde a revisão do rascunho usada no `updateMessage`; ao publicar, inclusive depois de cada suspensão (`releaseUnused`, `withContext(IO)`), se `drafts[key]` tiver sido editado depois dela, mantenha o editado. Como a limpeza e a edição empatam na revisão, suba a do mantido para no mínimo `saved.draft.revision + 1` e grave-o no disco. Não solte anexos ainda usados pelo rascunho mantido. Um helper privado para os dois pontos.

Testes em `MessageForegroundTest.kt`, com um store que suspende após aplicar o update, como `oldControlPollCannotReplaceTheNextOperation`: (a) `stop()`/`start()`, `edit("colado")` com o disco pendente → estado e disco ficam com "colado"; (b) o mesmo na conclusão do envio; (c) sem edição, o envio segue limpando o campo.

**Verify**: testes focados → passam; (a) e (b) falham sem a correção (confira antes de aplicá-la).

### 4. Avisar o limite (5)
Texto novo `text_limit`: "O texto passaria de %1$d caracteres e não foi inserido." Mostre-o como `supportingText`, com `isError`, quando a entrada for recusada por tamanho em `MessageComposer`, `AsideSheet`, anotação nova e edição de anotação; some na próxima mudança aceita ou ao trocar de sessão. Não corte o texto. Recusa por `currentSession()` falso não é limite: não avise.

Teste em `ComposerParityTest`: `SetText` com 20.001 caracteres mostra o aviso e preserva o texto; 20.000 passa sem aviso.

### 5. Resposta recolhida selecionável (4)
Envolva só o `Text(shown…)` em `SelectionContainer { SelectionCopyHook(); … }`. O container consome o clique do mouse, então preserve "clicar expande": entre a `Column` clicável e o container, um `pointerInput` que, para mouse com o botão primário e down já consumido pelo filho, expande ao soltar sem ter passado do touch slop. Arrastar seleciona e não expande. Toque, teclado e acessibilidade continuam pelo `clickable`. Cada clique expande uma vez só.

Testes em `SelectionTest.kt` (`ImageComposeScene` e `sendPointerEvent`, no molde de `ComposerParityTest`): clique no texto chama `onExpanded(true)` uma vez; arrastar não chama e ⌘C/Ctrl+C ou o registro mostra seleção não vazia. Use clipboard falso: nunca toque no do sistema.

### 6. Resposta paralela estável (7)
Em `AsideTurnView`, use `rememberMarkdownState(…, retainState = true, flavour = chatFlavour)`, como em `EntryView`.

### 7. Rótulos fora da seleção (8)
Envolva em `DisableSelection` o botão de `CopyableCode` e, em `ToolText`, a linha de rótulo/Copiar e a ação Ver tudo. O código e a saída continuam selecionáveis. Teste em `SelectionTest.kt`: selecionar de antes até depois de um `CopyableCode` não inclui "Copiar".

**Verify (4 a 7)**: testes focados → passam.

### 8. Documentar (9)
Em `docs/zaplaud-paridade.md`, na seção de copiar/colar de 2026-12-18, registre curto: a causa, que `AppDelegate` atende `paste:`/`selectAll:` recusados, e que o patch de diagnóstico não aplica mais inteiro. Em "Conferência manual pendente", o roteiro do Mac: (1) selecionar resposta, ⌘C, clicar no campo vazio, ⌘V; (2) abrir a conversa com imagem na área de transferência, copiar texto em outro app, ⌘V; (3) ⌘A com uma palavra selecionada; (4) colar só uma quebra de linha não envia; (5) selecionar na conversa e depois num painel, ⌘C; (6) arrastar e clicar numa resposta recolhida; (7) ⌘C na senha não copia; (8) colar com ´ pendente. `CHANGELOG.md`: um item em "Não lançado".

**Verify**: testes focados e host Android → exit 0.

## Done criteria

- [ ] Testes focados e `testAndroidHostTest` com exit 0
- [ ] 1, 2, 6: `paste(_:)` e `selectAll(_:)` no `AppDelegate`, com `hasStrings` lido na hora
- [ ] 3: `selectedText()` parte do registro mais recente
- [ ] 4, 8: `SelectionTest` cobre clique, arraste e rótulo
- [ ] 5: teste de 20.000 / 20.001
- [ ] 7: `rg -n 'retainState = true' android/shared/src/commonMain/kotlin/br/com/xlinx/habblaud/AsideSheet.kt` encontra
- [ ] 9: testes novos e roteiro do Mac na documentação
- [ ] 10: testes (a), (b), (c)
- [ ] Nenhum arquivo fora do escopo alterado; tudo commitado em `main`

## STOP conditions

- Trechos de "Current state" não batem com o código.
- Uma verificação falha duas vezes depois de um ajuste razoável.
- Clique e arraste não convivem na resposta recolhida sem perder "clicar expande".
- A correção exigir arquivo fora do escopo ou acesso ao Mac.

## Maintenance notes

- Ao subir o Compose, reconferir `SelectionRegistrarImpl` e se a view ainda recusa `paste:`; a 1.13.0 parece resolver só o refoco do campo nativo.
- O menu do Mac não tem teste automático: o projeto não gera Catalyst no Xcode (o app é remarcado com `vtool`). Vale o roteiro manual.
- Parágrafo ainda crescendo perde a seleção quando muda: é regra do `SelectionManager`.
