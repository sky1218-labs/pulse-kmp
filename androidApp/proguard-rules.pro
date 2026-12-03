# Pulse KMP — R8/ProGuard keep rules.
#
# Since v1.0.1 the release build ships minified + resource-shrunk
# (androidApp/build.gradle.kts), gated by the CI emulator launch test
# on the signed release APK. History: a pre-release build once shipped
# with this file EMPTY and crashed on launch on a real device; v1.0.0
# shipped unminified while these rules were written and verified.
# Every block below names its source.

# ---------------------------------------------------------------------------
# kotlinx.serialization (official rules from the kotlinx.serialization
# README / R8 docs). The @Serializable models in the shared module
# (LibraryData, Track, Playlist, Settings, PlaybackStateData) are decoded
# via generated serializers; R8 must keep the serializer machinery.
# ---------------------------------------------------------------------------
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**

-keep,includedescriptorclasses class dev.pulse.kmp.**$$serializer { *; }
-keepclassmembers class dev.pulse.kmp.** {
    *** Companion;
}
-keepclasseswithmembers class dev.pulse.kmp.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class dev.pulse.kmp.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Kotlin metadata / coroutines
-keepattributes Signature, Exceptions, SourceFile, LineNumberTable
-keep class kotlin.Metadata { *; }
-dontwarn kotlinx.coroutines.**

# ---------------------------------------------------------------------------
# Jetpack Compose: keep composable entry points and the runtime's
# reflection-adjacent pieces. Compose ships its own consumer rules; these
# cover app-side classes referenced from layouts/manifests.
# ---------------------------------------------------------------------------
-keep class androidx.compose.** { *; }
-dontwarn androidx.compose.**

# Material icons: icon classes are referenced as static properties from
# app code; keep them so R8 does not strip/rename the accessors.
-keep class androidx.compose.material.icons.** { *; }

# ---------------------------------------------------------------------------
# Media3 / ExoPlayer: Media3 ships consumer rules; keep the session
# service and player classes that the framework instantiates by name.
# ---------------------------------------------------------------------------
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
-keep class dev.pulse.kmp.playback.PulsePlaybackService { *; }
-keep class dev.pulse.kmp.playback.** { *; }
# Guava ListenableFuture (MediaController.Builder.buildAsync) — Media3
# consumer rules cover most of this; keep the future types intact.
-dontwarn com.google.common.**

# ---------------------------------------------------------------------------
# Haze (backdrop blur): keep the public API surface.
# ---------------------------------------------------------------------------
-keep class dev.chrisbanes.haze.** { *; }
-dontwarn dev.chrisbanes.haze.**

# App entry points instantiated by the framework
-keep class dev.pulse.kmp.MainActivity { *; }
-keep class * extends android.app.Activity { *; }
-keep class * extends android.app.Service { *; }
-keep class * extends android.content.BroadcastReceiver { *; }

# Parcelable / Serializable members (standard Android rules)
-keepclassmembers class * implements android.os.Parcelable {
    static ** CREATOR;
}
-keepclasseswithmembernames class * {
    native <methods>;
}

# ---------------------------------------------------------------------------
# Reorderable (sh.calvin.reorderable): drag-to-reorder for playlists.
# Keep the public API; the library is pure Compose with no reflection.
# ---------------------------------------------------------------------------
-keep class sh.calvin.reorderable.** { *; }
-dontwarn sh.calvin.reorderable.**
