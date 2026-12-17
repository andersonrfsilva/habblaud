import UIKit
import ZaplaudShared

@main
final class AppDelegate: UIResponder, UIApplicationDelegate {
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
        builder.insertChild(UIMenu(title: "", options: .displayInline, children: commands), atStartOfMenu: .view)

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
        builder.insertChild(UIMenu(title: "", options: .displayInline, children: shortcuts), atEndOfMenu: .edit)
    }

    // Esc com campo de texto focado no Mac: volta como no Linux (o Compose só soltaria o foco).
    // Sem campo focado o Esc segue para o Compose, que já o trata como voltar.
    override var keyCommands: [UIKeyCommand]? {
        let escape = UIKeyCommand(input: UIKeyCommand.inputEscape, modifierFlags: [], action: #selector(escapeBack))
        if #available(iOS 15.0, *) { escape.wantsPriorityOverSystemBehavior = true }
        return [escape]
    }

    override func canPerformAction(_ action: Selector, withSender sender: Any?) -> Bool {
        if action == #selector(escapeBack) {
            // Composição de IME em andamento: o Esc cancela o texto marcado, não volta.
            guard let input = FirstResponder.current as? UITextInput, input.markedTextRange == nil else { return false }
            return MainViewControllerKt.escapeGoesBack()
        }
        return super.canPerformAction(action, withSender: sender)
    }

    @objc private func escapeBack() { MainViewControllerKt.performEscapeBack() }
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
