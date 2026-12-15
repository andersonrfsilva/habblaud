import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose)
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.components.resources)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    implementation(libs.composenativetray)
}
compose.desktop {
    application {
        mainClass = "br.com.xlinx.habblaud.desktop.MainKt"
        // --add-opens: Main.kt troca o WM_CLASS do XToolkit para "zaplaud" (ícone no dock); sem isso a reflexão falha calada.
        jvmArgs += listOf("-XX:+UseSerialGC", "-Xmx256m", "--add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED")
        // shortcut: ProGuard 7.8 falha em referências opcionais do OkHttp; reavaliar com regras -dontwarn medidas no 067
        buildTypes.release.proguard { isEnabled.set(false) }
        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.Rpm, TargetFormat.Dmg)
            packageName = "Zaplaud"
            packageVersion = "1.0.0"
            description = "Cliente do Habblaud"
            vendor = "xlinx"
            modules("java.instrument", "java.management", "java.prefs", "jdk.security.auth", "jdk.unsupported")
            linux {
                iconFile.set(project.file("icons/zaplaud.png"))
                shortcut = true
                menuGroup = "Network"
            }
            macOS {
                bundleID = "br.com.xlinx.zaplaud.kotlin"
                infoPlist {
                    extraKeysRawXml = "<key>NSMicrophoneUsageDescription</key><string>O Zaplaud Live usa o microfone para transcrever sua fala durante a ligação.</string>"
                }
                project.file("icons/zaplaud.icns").takeIf { it.exists() }?.let { iconFile.set(it) }
            }
        }
    }
}
