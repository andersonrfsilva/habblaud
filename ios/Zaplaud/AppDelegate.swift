import UIKit
import ZaplaudShared

@main
final class AppDelegate: UIResponder, UIApplicationDelegate {
    func application(_ application: UIApplication,
                     didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {
        // No Catalyst o NSApplication existe, mas não é exposto ao UIKit: chega-se a ele pelo runtime.
        let attention = NSSelectorFromString("requestUserAttention:")
        if ProcessInfo.processInfo.isMacCatalystApp,
           let app = (NSClassFromString("NSApplication") as? NSObject.Type)?.value(forKey: "sharedApplication") as? NSObject,
           app.responds(to: attention) {
            // Recebe e devolve NSInteger: perform(_:with:) trataria os dois como objeto. 0 = NSCriticalRequest, pula até ativar.
            typealias Request = @convention(c) (AnyObject, Selector, Int) -> Int
            let request = unsafeBitCast(app.method(for: attention), to: Request.self)
            IosAlertsKt.macAttention = { _ = request(app, attention, 0) }
        }
        return true
    }

    func application(_ application: UIApplication,
                     configurationForConnecting connectingSceneSession: UISceneSession,
                     options: UIScene.ConnectionOptions) -> UISceneConfiguration {
        UISceneConfiguration(name: "Default Configuration", sessionRole: connectingSceneSession.role)
    }

    // ⌘+ / ⌘- / ⌘0 no menu Visualizar (barra do Mac e teclado físico do iPad) mudam o tamanho da fonte.
    override func buildMenu(with builder: UIMenuBuilder) {
        super.buildMenu(with: builder)
        guard builder.system == .main else { return }
        // O menu Formato traz Fonte > Maior/Menor com os mesmos atalhos e não age no Compose.
        builder.remove(menu: .format)
        var commands = [
            UIKeyCommand(title: "Aumentar fonte", action: #selector(fontBigger), input: "+", modifierFlags: .command),
            UIKeyCommand(title: "Diminuir fonte", action: #selector(fontSmaller), input: "-", modifierFlags: .command),
            UIKeyCommand(title: "Tamanho normal da fonte", action: #selector(fontNormal), input: "0", modifierFlags: .command),
        ]
        if #available(iOS 16.0, *) {
            // ⌘= sem Shift também aumenta, como nos navegadores.
            // Ação própria: dois comandos com a mesma ação (e propertyList) no menu derrubam o UIKit na abertura.
            let equals = UIKeyCommand(title: "Aumentar fonte", action: #selector(fontBiggerEquals), input: "=", modifierFlags: .command)
            equals.attributes = .hidden
            commands.append(equals)
        }
        insert(commands, id: "br.com.xlinx.zaplaud.fonte", into: .view, atStart: true, builder: builder)

        // Atalhos do desktop (Linux) com ⌘. O Editar > Localizar do sistema usa ⌘F/⌘G/⌘J e não age no Compose;
        // atalho repetido no menu derruba o UIKit, então o submenu sai antes de entrar o nosso.
        builder.remove(menu: .find)
        let shortcuts = [
            UIKeyCommand(title: "Buscar", action: #selector(shortcutSearch), input: "f", modifierFlags: .command),
            UIKeyCommand(title: "Bate-papo paralelo", action: #selector(shortcutAside), input: "j", modifierFlags: .command),
            UIKeyCommand(title: "Fechar documento", action: #selector(shortcutDocumentClose), input: "e", modifierFlags: [.command, .shift]),
            UIKeyCommand(title: "Dispensar", action: #selector(shortcutDismiss), input: "d", modifierFlags: [.command, .shift]),
            UIKeyCommand(title: "Nova sessão", action: #selector(shortcutNewSession), input: "n", modifierFlags: [.command, .shift]),
        ]
        insert(shortcuts, id: "br.com.xlinx.zaplaud.atalhos", into: .edit, atStart: false, builder: builder)
    }

    /// Insere sem derrubar o app: pula menu pai ausente e atalho que o sistema já usa (o UIKit aborta nesses casos).
    private func insert(_ commands: [UIKeyCommand], id: String, into parent: UIMenu.Identifier, atStart: Bool, builder: UIMenuBuilder) {
        guard builder.menu(for: parent) != nil, builder.menu(for: UIMenu.Identifier(id)) == nil else { return }
        var taken = Set<String>()
        func collect(_ element: UIMenuElement) {
            if let menu = element as? UIMenu { menu.children.forEach(collect) }
            else if let key = element as? UIKeyCommand, let input = key.input { taken.insert("\(input)|\(key.modifierFlags.rawValue)") }
        }
        if let root = builder.menu(for: .root) { collect(root) }
        let free = commands.filter { key in key.input.map { !taken.contains("\($0)|\(key.modifierFlags.rawValue)") } ?? true }
        guard !free.isEmpty else { return }
        let menu = UIMenu(title: "", identifier: UIMenu.Identifier(id), options: .displayInline, children: free)
        if atStart { builder.insertChild(menu, atStartOfMenu: parent) } else { builder.insertChild(menu, atEndOfMenu: parent) }
    }

    // Esc com campo de texto focado no Mac: volta como no Linux (o Compose só soltaria o foco).
    // Sem campo focado o Esc segue para o Compose, que já o trata como voltar.
    override var keyCommands: [UIKeyCommand]? {
        let escape = UIKeyCommand(input: UIKeyCommand.inputEscape, modifierFlags: [], action: #selector(escapeBack))
        // Return sem modificadores envia a mensagem; Shift+Return e colar não passam por aqui e quebram linha.
        let send = UIKeyCommand(input: "\r", modifierFlags: [], action: #selector(returnSend))
        if #available(iOS 15.0, *) { escape.wantsPriorityOverSystemBehavior = true; send.wantsPriorityOverSystemBehavior = true }
        return [escape, send]
    }

    override func canPerformAction(_ action: Selector, withSender sender: Any?) -> Bool {
        if action == #selector(escapeBack) {
            // Composição de IME em andamento: o Esc cancela o texto marcado, não volta.
            guard let input = FirstResponder.current as? UITextInput, input.markedTextRange == nil else { return false }
            return MainViewControllerKt.escapeGoesBack()
        }
        if action == #selector(returnSend) {
            guard let input = FirstResponder.current as? UITextInput, input.markedTextRange == nil else { return false }
            return MainViewControllerKt.shortcutReady(name: "Send")
        }
        // Resposta explícita: o super aceita toda ação que esta classe implementa.
        if action == #selector(copy(_:)) { return SelectionCopy_iosKt.canCopySelection() }
        if action == #selector(paste(_:)) { return macTextInput != nil && UIPasteboard.general.hasStrings }
        if action == #selector(selectAll(_:)) { return macTextInput?.hasText == true }
        return super.canPerformAction(action, withSender: sender)
    }

    // Editar › Copiar (⌘C) no Mac chega aqui quando nenhum responder do UIKit copia: copia a seleção do Compose.
    // Não repassa ao super: a seleção pode sumir entre a validação e a ação, e o UIResponder não garante implementação.
    override func copy(_ sender: Any?) {
        _ = SelectionCopy_iosKt.performCopySelection()
    }

    // Campo de texto focado no Mac. O Compose 1.12.2 recusa Colar no campo vazio refocado e Selecionar tudo com seleção
    // parcial; a ação recusada pela view sobe até aqui. Copiar e recortar do campo ficam só com o Compose (senha).
    private var macTextInput: UITextInput? {
        let process = ProcessInfo.processInfo
        guard process.isMacCatalystApp || process.isiOSAppOnMac else { return nil }
        return FirstResponder.current as? UITextInput
    }

    override func paste(_ sender: Any?) {
        guard let input = macTextInput, let text = UIPasteboard.general.string, !text.isEmpty else { return }
        if input.markedTextRange != nil { input.unmarkText() }
        // insertText("\n") executa a ação do teclado e enviaria a mensagem.
        if text == "\n" {
            if let range = input.selectedTextRange { input.replace(range, withText: text) }
        } else { input.insertText(text) }
    }

    override func selectAll(_ sender: Any?) {
        guard let input = macTextInput else { return }
        input.selectedTextRange = input.textRange(from: input.beginningOfDocument, to: input.endOfDocument)
    }

    @objc private func escapeBack() { MainViewControllerKt.performEscapeBack() }
    @objc private func returnSend() { _ = MainViewControllerKt.performShortcut(name: "Send") }
    @objc private func shortcutSearch() { _ = MainViewControllerKt.performShortcut(name: "Search") }
    @objc private func shortcutAside() { _ = MainViewControllerKt.performShortcut(name: "Aside") }
    @objc private func shortcutDocumentClose() { _ = MainViewControllerKt.performShortcut(name: "DocumentClose") }
    @objc private func shortcutDismiss() { _ = MainViewControllerKt.performShortcut(name: "Dismiss") }
    @objc private func shortcutNewSession() { _ = MainViewControllerKt.performShortcut(name: "NewSession") }

    @objc private func fontBigger() { MainViewControllerKt.stepFontScale(step: 1) }
    @objc private func fontBiggerEquals() { MainViewControllerKt.stepFontScale(step: 1) }
    @objc private func fontSmaller() { MainViewControllerKt.stepFontScale(step: -1) }
    @objc private func fontNormal() { MainViewControllerKt.stepFontScale(step: 0) }
}

/** Primeiro respondedor atual, achado pela cadeia de ações do UIKit. */
private enum FirstResponder {
    static weak var found: UIResponder?
    static var current: UIResponder? {
        found = nil
        UIApplication.shared.sendAction(#selector(UIResponder.zaplaudCaptureFirstResponder), to: nil, from: nil, for: nil)
        return found
    }
}

private extension UIResponder {
    @objc func zaplaudCaptureFirstResponder() { FirstResponder.found = self }
}
