package dev.pulse.kmp

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Source-scan guard (DECISIONS (ai)): tappables must vibrate via the Pulse
 * wrappers and dismissal must carry a haptic, so violations fail CI. */
class HapticCoverageTest {

    private fun uiSourceFiles(): List<File> {
        var directory: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(5) {
            val candidates = listOf(
                File(directory, "src/main/java/dev/pulse/kmp/ui"),
                File(directory, "androidApp/src/main/java/dev/pulse/kmp/ui"),
            )
            candidates.firstOrNull { it.isDirectory }?.let { uiDirectory ->
                return uiDirectory.listFiles { file -> file.extension == "kt" }!!.sortedBy { it.name }
            }
            directory = directory?.parentFile
        }
        fail("ui source dir not found from ${System.getProperty("user.dir")}")
        return emptyList()
    }

    private fun findViolations(
        skippedFileName: String? = null,
        stripLineComments: Boolean = false,
        isViolation: (String) -> Boolean,
    ): List<String> {
        val violations = mutableListOf<String>()
        for (file in uiSourceFiles()) {
            if (file.name == skippedFileName) continue
            file.readLines().forEachIndexed { lineIndex, line ->
                val code = if (stripLineComments) line.substringBefore("//") else line
                if (isViolation(code)) {
                    violations += "${file.name}:${lineIndex + 1}: ${line.trim()}"
                }
            }
        }
        return violations
    }

    @Test
    fun noRawTappableControlsOutsidePulseControls() {
        val bannedControls = Regex(
            """(?<![A-Za-z])(Button|OutlinedButton|TextButton|IconButton|FloatingActionButton|DropdownMenuItem)\s*\(|\.clickable\s*[({]"""
        )
        val violations = findViolations(
            skippedFileName = "PulseControls.kt",
            stripLineComments = true,
        ) { code -> bannedControls.containsMatchIn(code) }
        assertTrue(
            "Use PulseButton/PulseIconButton/pulseClickable etc. (haptic by default):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun everyDismissalCarriesHaptic() {
        // The non-dismissible progress dialog is the one exception.
        val violations = findViolations { line ->
            "onDismissRequest" in line &&
                "haptics.tap()" !in line &&
                "onDismissRequest = { }" !in line
        }
        assertTrue(
            "Outside-tap/back dismissal is a user interaction and must vibrate:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun vibrationsOnlyGoThroughPulseHaptics() {
        val violations = findViolations(skippedFileName = "PulseHaptics.kt") { line ->
            "performHapticFeedback" in line || "Vibrator" in line
        }
        assertTrue(
            "Route every vibration through PulseHaptics (Settings switch + semantics):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }
}
