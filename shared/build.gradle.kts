import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

// Exact-pinned versions + lockfile: regenerate via the CI
// "lockfiles" job (workflow_dispatch) after any version bump.
dependencyLocking {
    lockAllConfigurations()
}

kotlin {
    android {
        namespace = "dev.pulse.kmp.shared"
        // The KMP Android library extension has no compileSdkMinor
        // property; minor SDK releases use the CompileSdkSpec block
        // (AGP 8.13+ / 9.x, per Android Developers KMP plugin docs).
        compileSdk {
            version = release(libs.versions.compileSdk.get().toInt()) {
                minorApiLevel = libs.versions.compileSdkMinor.get().toInt()
            }
        }
        minSdk = libs.versions.minSdk.get().toInt()
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
        androidResources {
            enable = true
        }
    }

    // JVM target exists so the shared logic is unit-tested on the host
    // (jvmTest) without an emulator.
    jvm()

    // iOS: static Shared framework consumed by iosApp (DECISIONS (be)).
    // No iosX64: Compose Multiplatform ships no Intel-simulator artifact.
    listOf(iosArm64(), iosSimulatorArm64()).forEach { iosTarget ->
        iosTarget.binaries.framework {
            baseName = "Shared"
            isStatic = true
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.ui)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
        jvmTest.dependencies {
            implementation(libs.kotlin.test.junit)
        }
    }
}
