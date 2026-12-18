import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.1.0"
    id("org.jetbrains.compose") version "1.7.3"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.0"
    id("org.jetbrains.kotlin.plugin.serialization") version "2.1.0"
}

group = "com.localaistudio"
version = "0.1.0"

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.localaistudio:agents")
    // OS credential store (macOS Keychain, Windows Credential Manager, Linux Secret Service)
    implementation("com.github.javakeyring:java-keyring:1.0.4")

    testImplementation("junit:junit:4.13.2")
}

compose.desktop {
    application {
        mainClass = "com.localaistudio.desktop.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            modules("java.management", "jdk.management", "java.naming", "java.logging", "jdk.crypto.ec")
            packageName = "Local AI Studio"
            packageVersion = "1.0.0"
            description = "On-device AI Studio workbench powered by llama.cpp"
            vendor = "Local AI Studio"

            macOS {
                bundleID = "com.localaistudio.desktop"
            }
            windows {
                menuGroup = "Local AI Studio"
                upgradeUuid = "9D37E864-0C1B-4D73-B59D-E66A8B2E4109"
                shortcut = true
            }
        }
    }
}
