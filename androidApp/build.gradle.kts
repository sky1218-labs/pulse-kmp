import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Exact-pinned versions + lockfile: regenerate via the CI
// "lockfiles" job (workflow_dispatch) after any version bump.
dependencyLocking {
    lockAllConfigurations()
}

// Release signing is supplied entirely from Gradle properties (CI passes them
// via -P flags or ~/.gradle/gradle.properties; locally they can live in
// local.properties, which is git-ignored). No secret value is ever committed.
//   pulse.keystoreFile       path to the .jks keystore
//   pulse.keystorePassword   keystore password
//   pulse.keyAlias           key alias
//   pulse.keyPassword        key password
fun signingProperty(name: String): String? {
    val fromProject = providers.gradleProperty(name).orNull
    if (!fromProject.isNullOrBlank()) return fromProject
    val local = File(rootDir, "local.properties")
    if (local.exists()) {
        val props = Properties()
        local.inputStream().use { props.load(it) }
        val value = props.getProperty(name)
        if (!value.isNullOrBlank()) return value
    }
    return System.getenv(name.replace('.', '_').uppercase())?.takeIf { it.isNotBlank() }
}

val keystoreFilePath = signingProperty("pulse.keystoreFile")
val hasReleaseSigning = keystoreFilePath != null &&
    signingProperty("pulse.keystorePassword") != null &&
    signingProperty("pulse.keyAlias") != null &&
    signingProperty("pulse.keyPassword") != null

android {
    // Standalone KMP app: its own package name and signing key,
    // unrelated to any earlier Pulse codebase.
    namespace = "dev.pulse.kmp"
    compileSdk = libs.versions.compileSdk.get().toInt()
    compileSdkMinor = libs.versions.compileSdkMinor.get().toInt()

    defaultConfig {
        applicationId = "dev.pulse.kmp"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = libs.versions.versionCode.get().toInt()
        versionName = libs.versions.versionName.get()

        // App strings live in shared Kotlin (three locales); this only
        // drops other-locale resource variants from library AARs.
        resourceConfigurations.addAll(listOf("en", "zh-rTW", "zh-rCN"))

        // The app keeps its own Media3 player, so the legacy
        // "extractNativeLibs" behaviour is not needed.
        vectorDrawables.useSupportLibrary = true
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(keystoreFilePath!!)
                storePassword = signingProperty("pulse.keystorePassword")
                keyAlias = signingProperty("pulse.keyAlias")
                keyPassword = signingProperty("pulse.keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // 1.0.1: minify/shrink ON with the full keep rules in
            // proguard-rules.pro (kotlinx.serialization / Media3 /
            // Compose / Haze official rules). An earlier pre-release
            // build crashed on launch with R8 + an EMPTY rules file;
            // 1.0.0 shipped unminified to remove that variable. The
            // minified build is only published behind the CI emulator
            // launch test (signed release APK installed + started +
            // logcat fatal check) — see ci/launch-core.sh / ci/launch-ui.sh.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            isMinifyEnabled = false
        }
    }

    // ABI splits: arm64-v8a is the primary target, armeabi-v7a kept for older
    // devices, plus a universal APK for direct download.
    // Disabled with -Ppulse.noSplits=true for bundleRelease: AGP fails
    // buildReleasePreBundle when splits + resource shrinking produce
    // multiple shrunk-resources files (issuetracker 402800800).
    splits {
        abi {
            isEnable = !project.hasProperty("pulse.noSplits")
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        // Updater reads BuildConfig.VERSION_NAME for update checks.
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/INDEX.LIST",
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":shared"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    // No @Preview in the app; keep tooling out of the release APK.
    debugImplementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.common)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    // Backdrop blur for the MiniPlayer glass pill (only glass surface in UI).
    implementation(libs.haze)
    implementation(libs.haze.blur)

    // Drag-to-reorder for playlist tracks (long-press handle).
    implementation(libs.reorderable)

    testImplementation(libs.junit)
}
