package dev.pulse.kmp.ui

import androidx.compose.foundation.Indication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MenuItemColors
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role

/**
 * Haptic-by-default controls (docs/DECISIONS.md (ai)).
 *
 * Every tappable element in the app goes through one of these wrappers (or
 * [pulseClickable] / the shared components in Components.kt), so a new button
 * cannot forget its vibration: the semantic [HapticKind] is a parameter with
 * a TAP default, and [PulseHaptics] applies the Settings master switch.
 * Raw Material3 buttons and `Modifier.clickable` are banned outside this
 * file by HapticCoverageTest.
 */

/** Default-ripple variant; use the overload below to pass an explicit indication (or null for none). */
@Composable
fun Modifier.pulseClickable(
    kind: HapticKind = HapticKind.TAP,
    enabled: Boolean = true,
    onClickLabel: String? = null,
    role: Role? = null,
    onClick: () -> Unit,
): Modifier {
    val haptics = rememberPulseHaptics()
    val interaction = androidx.compose.runtime.remember { MutableInteractionSource() }
    return this.clickable(
        interactionSource = interaction,
        // Softer than the default state layer: full-strength ripple on
        // large rows reads as a flash, especially on dark surfaces.
        indication = androidx.compose.material3.ripple(
            color = pulsePalette.text.copy(alpha = 0.08f),
        ),
        enabled = enabled,
        onClickLabel = onClickLabel,
        role = role,
    ) {
        haptics.perform(kind)
        onClick()
    }
}

@Composable
fun Modifier.pulseClickable(
    kind: HapticKind = HapticKind.TAP,
    interactionSource: MutableInteractionSource?,
    indication: Indication?,
    enabled: Boolean = true,
    onClickLabel: String? = null,
    role: Role? = null,
    onClick: () -> Unit,
): Modifier {
    val haptics = rememberPulseHaptics()
    return this.clickable(
        interactionSource = interactionSource,
        indication = indication,
        enabled = enabled,
        onClickLabel = onClickLabel,
        role = role,
    ) {
        haptics.perform(kind)
        onClick()
    }
}

@Composable
fun PulseButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    kind: HapticKind = HapticKind.TAP,
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val haptics = rememberPulseHaptics()
    Button(
        onClick = { haptics.perform(kind); onClick() },
        modifier = modifier.heightIn(min = PulseTokens.MinTouchTarget),
        enabled = enabled,
        colors = colors,
        contentPadding = contentPadding,
        content = content,
    )
}

@Composable
fun PulseOutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    kind: HapticKind = HapticKind.TAP,
    content: @Composable RowScope.() -> Unit,
) {
    val haptics = rememberPulseHaptics()
    OutlinedButton(
        onClick = { haptics.perform(kind); onClick() },
        modifier = modifier.heightIn(min = PulseTokens.MinTouchTarget),
        enabled = enabled,
        content = content,
    )
}

@Composable
fun PulseTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    kind: HapticKind = HapticKind.TAP,
    content: @Composable RowScope.() -> Unit,
) {
    val haptics = rememberPulseHaptics()
    TextButton(
        onClick = { haptics.perform(kind); onClick() },
        modifier = modifier.heightIn(min = PulseTokens.MinTouchTarget),
        enabled = enabled,
        content = content,
    )
}

@Composable
fun PulseIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    kind: HapticKind = HapticKind.TAP,
    content: @Composable () -> Unit,
) {
    val haptics = rememberPulseHaptics()
    IconButton(
        onClick = { haptics.perform(kind); onClick() },
        modifier = modifier.heightIn(min = PulseTokens.MinTouchTarget),
        enabled = enabled,
        content = content,
    )
}

@Composable
fun PulseFab(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: HapticKind = HapticKind.TAP,
    content: @Composable () -> Unit,
) {
    val haptics = rememberPulseHaptics()
    FloatingActionButton(
        onClick = { haptics.perform(kind); onClick() },
        modifier = modifier,
        content = content,
    )
}

@Composable
fun PulseDropdownMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    enabled: Boolean = true,
    colors: MenuItemColors? = null,
    kind: HapticKind = HapticKind.TAP,
) {
    val haptics = rememberPulseHaptics()
    if (colors != null) {
        DropdownMenuItem(
            text = text,
            onClick = { haptics.perform(kind); onClick() },
            modifier = modifier,
            leadingIcon = leadingIcon,
            trailingIcon = trailingIcon,
            enabled = enabled,
            colors = colors,
        )
    } else {
        DropdownMenuItem(
            text = text,
            onClick = { haptics.perform(kind); onClick() },
            modifier = modifier,
            leadingIcon = leadingIcon,
            trailingIcon = trailingIcon,
            enabled = enabled,
        )
    }
}
