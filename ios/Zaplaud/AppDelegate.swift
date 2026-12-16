import UIKit

@main
final class AppDelegate: UIResponder, UIApplicationDelegate {
    func application(_ application: UIApplication,
                     configurationForConnecting connectingSceneSession: UISceneSession,
                     options: UIScene.ConnectionOptions) -> UISceneConfiguration {
        UISceneConfiguration(name: "Default Configuration", sessionRole: connectingSceneSession.role)
    }

    // No Mac e na barra de menus do iPad, ⌘C/⌘X/⌘V/⌘A do menu Editar viram ações `paste:`
    // que o campo de texto do Compose recusa; sem esse grupo, as teclas chegam ao Compose.
    override func buildMenu(with builder: UIMenuBuilder) {
        super.buildMenu(with: builder)
        if builder.system == .main { builder.remove(menu: .standardEdit) }
    }
}
