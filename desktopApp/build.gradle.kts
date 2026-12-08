import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/**
 * `packageVersion` below has to be the same versionName every other module ships — see
 * `gradle/relay-defaults.gradle.kts` for why it is read from `version.properties` rather than
 * written here a second time.
 */
apply(from = "$rootDir/gradle/relay-defaults.gradle.kts")

val appVersionName: String by extra

plugins {
    alias(libs.plugins.jetbrainsKotlinJvm)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.jetbrainsKotlinCompose)
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation("net.java.dev.jna:jna:5.17.0")
    implementation(project(":shared"))
    // The root host — Main.kt renders :ui-shell's Voyager Navigator host (and its
    // rememberPttHostUiEffects), starting Koin with the three feature screen modules' bindings,
    // reachable through :ui-shell's api edges (Phase 2 of the module-graph refactor).
    implementation(project(":ui-shell"))
    // Main.kt touches members the feature ViewModels inherit from :core's MviViewModel, and
    // supertype visibility is not transitive through an `implementation` edge — :ui-shell keeps
    // :core as `implementation`, so the edge has to be declared here directly (same reason as
    // the direct :core edges in :app's and :ui-shell's build files).
    implementation(projects.core)
    implementation(compose.desktop.currentOs)
    // :shared depends on these `implementation`-scoped, so they do not reach this module
    // transitively; Main.kt starts Koin itself, reads the graph through the Compose integration
    // (`koinInject` — see its kdoc for why not `koinViewModel`), and resolves a CMP string
    // resource directly for the one snackbar event it forwards.
    implementation(libs.di.koin.core)
    implementation(libs.di.koin.compose)
    implementation(compose.components.resources)
    implementation(compose.material3)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
    implementation(libs.lifecycle.viewmodel.compose.multiplatform)
}

compose.desktop {
    application {
        mainClass = "com.github.devapro.pttdroid.desktop.MainKt"
        nativeDistributions {
            // Preferences DataStore's shaded Protobuf uses sun.misc.Unsafe when writing.
            // jlink's reduced runtime must contain this module, including in packaged apps.
            modules("jdk.unsupported", "jdk.crypto.ec")

            // Each format is bound to one OS by jpackage — Deb to Linux, Msi/Exe to Windows,
            // Dmg to macOS — and cannot be cross-built, so `packageDeb` is the only one of these
            // that works on this machine. .github/workflows/desktop.yml builds the rest on their
            // own runners.
            targetFormats(
                TargetFormat.Deb,
                TargetFormat.Msi,
                TargetFormat.Exe,
                TargetFormat.Dmg,
            )
            packageName = "WalkieTalkie"
            packageVersion = appVersionName
            linux {
                // The CI build suffix is a Debian-only version; MSI/EXE and DMG retain SemVer.
                debPackageVersion = System.getenv("PTT_DESKTOP_PACKAGE_VERSION") ?: appVersionName
                iconFile.set(rootProject.file("shared/src/commonMain/composeResources/drawable/family_app_icon.png"))
            }
        }
    }
}

// The only embedded updater credential is the public release certificate. Local/debug builds
// without the certificate cannot install updates.
tasks.processResources {
    System.getenv("PTT_DESKTOP_UPDATE_PROPERTIES")?.let { from(file(it)) }
}
