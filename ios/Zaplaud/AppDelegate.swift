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
            let equals = UIKeyCommand(title: "Aumentar fonte", action: #selector(fontBigger), input: "=", modifierFlags: .command)
            equals.attributes = .hidden
            commands.append(equals)
        }
        builder.insertChild(UIMenu(title: "", options: .displayInline, children: commands), atStartOfMenu: .view)
    }

    @objc private func fontBigger() { MainViewControllerKt.stepFontScale(step: 1) }
    @objc private func fontSmaller() { MainViewControllerKt.stepFontScale(step: -1) }
    @objc private func fontNormal() { MainViewControllerKt.stepFontScale(step: 0) }
}
