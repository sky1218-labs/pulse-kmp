package dev.pulse.kmp

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Haptic coverage guard (docs/DECISIONS.md (ai)): every tappable element must
 * vibrate via the Pulse wrappers, so raw Material3 buttons / Modifier.clickable
 * are banned outside PulseControls.kt, and dialog/menu dismissal must carry a
 * haptic. Source-scan architecture test — zero dependencies, runs in the
 * normal unit-test job so a forgotten vibration fails CI, not code review.
 */
class HapticCoverageTest {

    private fun uiSources(): List<File> {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(5) {
            val candidates = listOf(
                File(dir, "src/main/java/dev/pulse/kmp/ui"),
                File(dir, "androidApp/src/main/java/dev/pulse/kmp/ui"),
            )
            candidates.firstOrNull { it.isDirectory }?.let { root ->
                return root.listFiles { f -> f.extension == "kt" }!!.sortedBy { it.name }
            }
            dir = dir?.parentFile
        }
        fail("ui source dir not found from ${System.getProperty("user.dir")}")
        return emptyList()
    }

    @Test
    fun noRawTappableControlsOutsidePulseControls() {
        val banned = Regex(
            """(?<![A-Za-z])(Button|OutlinedButton|TextButton|IconButton|FloatingActionButton|DropdownMenuItem)\s*\(|\.clickable\s*[({]"""
        )
        val violations = mutableListOf<String>()
        for (file in uiSources()) {
            if (file.name == "PulseControls.kt") continue
            file.readLines().forEachIndexed { i, line ->
                val code = line.substringBefore("//")
                if (banned.containsMatchIn(code)) {
                    violations += "${file.name}:${i + 1}: ${line.trim()}"
                }
            }
        }
        assertTrue(
            "Use PulseButton/PulseIconButton/pulseClickable etc. (haptic by default):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun everyDismissCarriesHaptic() {
        val violations = mutableListOf<String>()
        for (file in uiSources()) {
            file.readLines().forEachIndexed { i, line ->
                if ("onDismissRequest" in line &&
                    "haptics.tap()" !in line &&
                    // Non-dismissible progress dialog (update downloading) is the one exception.
                    "onDismissRequest = { }" !in line
                ) {
                    violations += "${file.name}:${i + 1}: ${line.trim()}"
                }
            }
        }
        assertTrue(
            "Outside-tap/back dismissal is a user interaction and must vibrate:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun hapticsOnlyThroughPulseHaptics() {
        val violations = mutableListOf<String>()
        for (file in uiSources()) {
            if (file.name == "PulseHaptics.kt") continue
            file.readLines().forEachIndexed { i, line ->
                if ("performHapticFeedback" in line || "Vibrator" in line) {
                    violations += "${file.name}:${i + 1}: ${line.trim()}"
                }
            }
        }
        assertTrue(
            "Route every vibration through PulseHaptics (Settings switch + semantics):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }
}
