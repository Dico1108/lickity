import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.2.20"
    kotlin("plugin.serialization") version "2.2.20"
    kotlin("plugin.compose") version "2.2.20"
    id("org.jetbrains.compose") version "1.9.3"
}

group = "dev.lickity"
version = "0.1.0"

repositories {
    mavenCentral()
    google()
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")

    testImplementation(kotlin("test"))
}

kotlin {
    jvmToolchain(21)
}

compose.desktop {
    application {
        mainClass = "dev.lickity.launcher.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Dmg, TargetFormat.Deb)
            packageName = "Lickity"
            description = "NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT."
            vendor = "Lickity contributors"
            // macOS DMG packaging requires MAJOR > 0, so installers ship as 1.0.0 even while
            // the project is 0.x. Keep this in step with the first public release.
            packageVersion = "1.0.0"
        }
    }
}

// Development runs (gradlew run) may read launcher/local.properties for the Azure client ID.
// Installed builds never set this property, so they read only the environment variable.
tasks.withType(org.gradle.api.tasks.JavaExec::class.java).matching { it.name == "run" }.configureEach {
    systemProperty("lickity.dev", "true")
}

tasks.test {
    useJUnitPlatform()
}
