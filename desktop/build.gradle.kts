import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
    sourceSets["main"].kotlin.srcDir("../shared-ui/src")
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
    implementation("org.json:json:20240303")
    implementation("com.github.javakeyring:java-keyring:1.0.4")
    testImplementation("junit:junit:4.13.2")
}

val appVersion = "2.2.0"

compose.desktop {
    application {
        mainClass = "com.homelab.syncnest.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.Rpm, TargetFormat.Msi)
            packageName = "SyncNest"
            packageVersion = appVersion
            description = "Sync folders to your home server, manage its files and watch its health"
            vendor = "SyncNest"
            includeAllModules = true
            linux {
                iconFile.set(project.file("icons/syncnest.png"))
                shortcut = true
                menuGroup = "Utility"
                debMaintainer = "syncnest@localhost"
            }
            windows {
                iconFile.set(project.file("icons/syncnest.ico"))
                menu = true
                menuGroup = "SyncNest"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                upgradeUuid = "6f1d3c1e-2a43-4d3b-9c55-5b8f2d6a9e11"
            }
        }
    }
}
