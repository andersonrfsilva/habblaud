plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.multiplatform.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose)
}

kotlin {
    android {
        namespace = "br.com.xlinx.habblaud.shared"
        compileSdk { version = release(37) { minorApiLevel = 0 } }
        minSdk = 26
        withHostTestBuilder {}.configure {}
        withDeviceTestBuilder { sourceSetTreeName = "test" }.configure {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
        compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
        androidResources { enable = true }
    }
    jvm { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "ZaplaudShared"
            isStatic = true
        }
        if (target.name == "iosSimulatorArm64") {
            providers.gradleProperty("zaplaud.nativeTestEntitlements").orNull?.let { path ->
                target.binaries.withType<org.jetbrains.kotlin.gradle.plugin.mpp.TestExecutable>().configureEach {
                    // Simulator entitlements belong in Mach-O sections, not the host macOS code signature.
                    linkerOpts("-sectcreate", "__TEXT", "__entitlements", path,
                        "-sectcreate", "__TEXT", "__ents_der", "$path.der")
                    linkTaskProvider.configure { inputs.files(path, "$path.der") }
                }
            }
        }
    }
    sourceSets {
        // A prévia usa java.nio.file, disponível no Android 8+ e na JVM.
        androidMain.get().kotlin.srcDir("src/androidJvmMain/kotlin")
        jvmMain.get().kotlin.srcDir("src/androidJvmMain/kotlin")
        commonMain.dependencies {
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.materialIconsExtended)
            implementation(compose.components.resources)
            implementation(libs.markdown.m3)
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
            implementation(libs.serialization.json)
            api(libs.ktor.client.core)
            implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
        }
        androidMain.dependencies {
            implementation(libs.activity.compose)
            implementation(libs.datastore)
            implementation(libs.coroutines.android)
            implementation(libs.okhttp)
            implementation(libs.ktor.client.okhttp)
            implementation("com.caverock:androidsvg-aar:1.4")
        }
        iosMain.dependencies { implementation(libs.ktor.client.darwin) }
        jvmMain.dependencies {
            implementation(compose.desktop.common)
            implementation(libs.jsvg)
            implementation(libs.okhttp)
            implementation(libs.ktor.client.okhttp)
            implementation(libs.java.keyring)
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
        }
        commonTest.dependencies { implementation(kotlin("test")); implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0") }
        jvmTest.dependencies { runtimeOnly(compose.desktop.currentOs) }
        getByName("androidHostTest").dependencies {
            implementation(libs.junit)
            implementation(libs.mockwebserver)
            implementation("io.ktor:ktor-client-mock:3.6.1")
            implementation("org.json:json:20250517")
        }
        getByName("androidDeviceTest").dependencies {
            implementation(libs.androidx.test.runner)
            implementation(libs.androidx.test.junit)
            implementation(project.dependencies.platform(libs.compose.bom))
            implementation(libs.compose.ui.test.junit4)
            runtimeOnly(libs.compose.ui.test.manifest)
            implementation(libs.mockwebserver)
        }
    }
}

tasks.named<Test>("jvmTest") {
    systemProperty("zaplaud.keyring", "memory")
    systemProperty("zaplaud.prefsNode", "br/com/xlinx/zaplaud-kotlin-test")
    systemProperty("zaplaud.dataDir", layout.buildDirectory.dir("jvmTest-data").get().asFile.absolutePath)
}

compose.resources {
    publicResClass = true
    packageOfResClass = "br.com.xlinx.habblaud.resources"
}
