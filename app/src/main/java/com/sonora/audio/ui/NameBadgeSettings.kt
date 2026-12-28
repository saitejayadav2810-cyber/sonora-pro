package com.sonora.audio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sonora.audio.data.SonoraLogic

/**
 * v1.1.10: Settings → Name Badge — full customisation of the Home
 * header name badge. A LIVE PREVIEW (the real Home header strip,
 * rendered through the same [NameBadge] composable Home uses) is
 * pinned above the controls as a sticky header and re-renders on
 * every change. Every control writes straight to SettingsStore via
 * [update]; the defaults reproduce the v1.1.9 M2 look exactly, and
 * "Reset to default" restores them. All controls use the shared
 * So-tokened components (SelectChip / SwitchRow / PlaylistNameField)
 * — no stock colours, single-line fields only.
 */

/** The pinned live preview: Home's header strip, inside a floating glass card. */
@Composable
private fun NameBadgePreview(cfg: SonoraLogic.BadgeConfig) {
    GlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(So.CardCorner),
        strong = true,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(
                "LIVE PREVIEW — HOME HEADER",
                color = So.Muted, style = MaterialTheme.typography.labelSmall,
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column {
                    Text(
                        "Good evening",
                        style = MaterialTheme.typography.headlineSmall,
                        color = So.Text, fontWeight = FontWeight.Bold,
                    )
                    Text(
                        "Sonora Pro",
                        style = MaterialTheme.typography.bodySmall,
                        color = So.Muted,
                    )
                }
                Box(
                    Modifier.weight(1f),
                    contentAlignment = when (cfg.homeAlign) {
                        SonoraLogic.BADGE_ALIGN_LEFT -> Alignment.CenterStart
                        SonoraLogic.BADGE_ALIGN_RIGHT -> Alignment.CenterEnd
                        else -> Alignment.Center
                    },
                ) {
                    NameBadge(config = cfg)
                }
                Icon(
                    Icons.Filled.Search,
                    contentDescription = null,
                    tint = So.Text,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
}

private fun fmt1(v: Float): String =
    if (v == v.toInt().toFloat()) v.toInt().toString() else "%.1f".format(v)

@Composable
private fun BadgeSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(label, color = So.Text)
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = So.Accent, activeTrackColor = So.Accent,
            ),
        )
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun BadgeSwatchRow(selected: Long, onPick: (Long) -> Unit) {
    val haptic = rememberProHaptic()
    androidx.compose.foundation.layout.FlowRow(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
    ) {
        SonoraLogic.BADGE_SWATCHES.forEachIndexed { idx, argb ->
            val isSelected = argb == selected
            Box(
                Modifier.size(36.dp)
                    .clip(CircleShape)
                    .background(Color(argb))
                    .then(
                        if (isSelected) {
                            Modifier.border(3.dp, So.Accent, CircleShape)
                        } else {
                            Modifier.border(1.dp, So.GlassBorder, CircleShape)
                        },
                    )
                    .clickable(onClickLabel = "Select color swatch ${idx + 1}") {
                        haptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                        onPick(argb)
                    },
            ) {}
        }
    }
}

/** All Name Badge items, as one Settings section (LazyListScope). */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun LazyListScope.nameBadgeItems(
    cfg: SonoraLogic.BadgeConfig,
    update: (SonoraLogic.BadgeConfig) -> Unit,
    onReset: () -> Unit,
) {
    stickyHeader {
        NameBadgePreview(cfg)
    }
    // ---- TEXT ----
    item {
        Text(
            "Name text", color = So.Text,
            modifier = Modifier.padding(start = 16.dp, top = 12.dp),
        )
        PlaylistNameField(
            value = cfg.text,
            onValueChange = { update(cfg.copy(text = it)) },
            placeholder = "Sai Teja",
            modifier = Modifier.fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
    // ---- CASE (v1.1.18) ----
    item {
        Text(
            "Text case", color = So.Text,
            modifier = Modifier.padding(start = 16.dp, top = 12.dp),
        )
        ChipRow {
            listOf(
                SonoraLogic.BADGE_CASE_ASIS to "As typed",
                SonoraLogic.BADGE_CASE_UPPER to "UPPERCASE",
                SonoraLogic.BADGE_CASE_LOWER to "lowercase",
                SonoraLogic.BADGE_CASE_CAPITALIZE to "Capitalize",
            ).forEach { (key, label) ->
                SelectChip(cfg.caseMode == key, label) { update(cfg.copy(caseMode = key)) }
            }
        }
    }
    // ---- FONT ----
    item {
        Text(
            "Font", color = So.Text,
            modifier = Modifier.padding(start = 16.dp, top = 12.dp),
        )
        ChipRow {
            BADGE_FONT_OPTIONS.forEach { (key, label) ->
                SelectChip(cfg.fontKey == key, label) { update(cfg.copy(fontKey = key)) }
            }
        }
    }
    item {
        Text(
            "Weight", color = So.Text,
            modifier = Modifier.padding(start = 16.dp, top = 4.dp),
        )
        ChipRow {
            listOf(
                "normal" to "Normal", "medium" to "Medium", "bold" to "Bold",
            ).forEach { (key, label) ->
                SelectChip(cfg.weightKey == key, label) { update(cfg.copy(weightKey = key)) }
            }
        }
    }
    item {
        SwitchRow(
            "Italic", "Slant the letters (synthesised for fonts without an italic cut)",
            cfg.italic,
        ) { update(cfg.copy(italic = it)) }
    }
    // ---- SIZE & SPACING ----
    item {
        BadgeSliderRow(
            "Size: ${fmt1(cfg.sizeSp)} sp",
            cfg.sizeSp, 14f..32f,
        ) { update(cfg.copy(sizeSp = it)) }
    }
    item {
        BadgeSliderRow(
            // v1.1.18: the value is now applied as an exact gap
            // BETWEEN letters (see NameBadge) — the label drops the
            // old "sp" claim; the stored number is unchanged.
            "Letter spacing: ${fmt1(cfg.letterSpacingSp)}",
            cfg.letterSpacingSp, 0f..6f,
        ) { update(cfg.copy(letterSpacingSp = it)) }
    }
    // ---- COLOUR ----
    item {
        Text(
            "Colour", color = So.Text,
            modifier = Modifier.padding(start = 16.dp, top = 12.dp),
        )
        ChipRow {
            listOf(
                SonoraLogic.BADGE_COLOR_RAINBOW to "Rainbow",
                SonoraLogic.BADGE_COLOR_SINGLE to "Single",
                SonoraLogic.BADGE_COLOR_GRADIENT to "Gradient",
                SonoraLogic.BADGE_COLOR_THEME to "Theme",
            ).forEach { (key, label) ->
                SelectChip(cfg.colorMode == key, label) { update(cfg.copy(colorMode = key)) }
            }
        }
    }
    if (cfg.colorMode == SonoraLogic.BADGE_COLOR_SINGLE) {
        item {
            BadgeSwatchRow(cfg.singleArgb) { update(cfg.copy(singleArgb = it)) }
        }
    }
    // ---- RAINBOW PALETTE (v1.1.18) ----
    if (cfg.colorMode == SonoraLogic.BADGE_COLOR_RAINBOW) {
        item {
            Text(
                "Rainbow palette", color = So.Text,
                modifier = Modifier.padding(start = 16.dp, top = 12.dp),
            )
            ChipRow {
                listOf(
                    SonoraLogic.BADGE_PALETTE_CLASSIC to "Classic",
                    SonoraLogic.BADGE_PALETTE_NEON to "Neon",
                    SonoraLogic.BADGE_PALETTE_PASTEL to "Pastel",
                    SonoraLogic.BADGE_PALETTE_FIRE to "Fire",
                    SonoraLogic.BADGE_PALETTE_OCEAN to "Ocean",
                ).forEach { (key, label) ->
                    SelectChip(cfg.rainbowPalette == key, label) {
                        update(cfg.copy(rainbowPalette = key))
                    }
                }
            }
        }
        item {
            SwitchRow(
                "Reverse colours", "Run the palette from the last letter back",
                cfg.rainbowReverse,
            ) { update(cfg.copy(rainbowReverse = it)) }
        }
    }
    // ---- GRADIENT DIRECTION (v1.1.18) ----
    if (cfg.colorMode == SonoraLogic.BADGE_COLOR_GRADIENT) {
        item {
            Text(
                "Gradient direction", color = So.Text,
                modifier = Modifier.padding(start = 16.dp, top = 12.dp),
            )
            ChipRow {
                listOf(
                    SonoraLogic.BADGE_GRAD_HORIZONTAL to "Horizontal",
                    SonoraLogic.BADGE_GRAD_VERTICAL to "Vertical",
                    SonoraLogic.BADGE_GRAD_DIAGONAL to "Diagonal",
                ).forEach { (key, label) ->
                    SelectChip(cfg.gradDirection == key, label) {
                        update(cfg.copy(gradDirection = key))
                    }
                }
            }
        }
    }
    if (cfg.colorMode == SonoraLogic.BADGE_COLOR_GRADIENT) {
        item {
            Text(
                "Gradient start", color = So.Muted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 16.dp, top = 4.dp),
            )
            BadgeSwatchRow(cfg.gradStartArgb) { update(cfg.copy(gradStartArgb = it)) }
        }
        item {
            Text(
                "Gradient end", color = So.Muted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 16.dp, top = 4.dp),
            )
            BadgeSwatchRow(cfg.gradEndArgb) { update(cfg.copy(gradEndArgb = it)) }
        }
    }
    // ---- GLOW ----
    item {
        SwitchRow(
            "Glow", "A soft halo behind each letter",
            cfg.glowEnabled,
        ) { update(cfg.copy(glowEnabled = it)) }
    }
    if (cfg.glowEnabled) {
        item {
            BadgeSliderRow(
                "Glow intensity: ×${fmt1(cfg.glowIntensity)}",
                cfg.glowIntensity, 0f..2f,
            ) { update(cfg.copy(glowIntensity = it)) }
        }
        item {
            BadgeSliderRow(
                "Glow spread: ${fmt1(cfg.glowRadius)}",
                cfg.glowRadius, 4f..40f,
            ) { update(cfg.copy(glowRadius = it)) }
        }
        item {
            Text(
                "Glow colour", color = So.Text,
                modifier = Modifier.padding(start = 16.dp, top = 4.dp),
            )
            ChipRow {
                SelectChip(
                    cfg.glowColorMode == SonoraLogic.BADGE_GLOW_MATCH, "Match letters",
                ) { update(cfg.copy(glowColorMode = SonoraLogic.BADGE_GLOW_MATCH)) }
                SelectChip(
                    cfg.glowColorMode == SonoraLogic.BADGE_GLOW_SINGLE, "Single colour",
                ) { update(cfg.copy(glowColorMode = SonoraLogic.BADGE_GLOW_SINGLE)) }
            }
        }
        if (cfg.glowColorMode == SonoraLogic.BADGE_GLOW_SINGLE) {
            item {
                BadgeSwatchRow(cfg.glowArgb) { update(cfg.copy(glowArgb = it)) }
            }
        }
    }
    // ---- ANIMATION ----
    item {
        Text(
            "Animation", color = So.Text,
            modifier = Modifier.padding(start = 16.dp, top = 12.dp),
        )
        ChipRow {
            listOf(
                SonoraLogic.BADGE_ANIM_BREATHE to "Breathing",
                SonoraLogic.BADGE_ANIM_WAVE to "Wave",
                SonoraLogic.BADGE_ANIM_PULSE to "Pulse",
                SonoraLogic.BADGE_ANIM_BOUNCE to "Bounce",
                SonoraLogic.BADGE_ANIM_SHIMMER to "Shimmer",
                SonoraLogic.BADGE_ANIM_NONE to "None",
            ).forEach { (key, label) ->
                SelectChip(cfg.animMode == key, label) { update(cfg.copy(animMode = key)) }
            }
        }
    }
    item {
        BadgeSliderRow(
            "Animation speed: ${fmt1(cfg.animDurationMs / 1000f)} s per loop",
            cfg.animDurationMs.toFloat(), 1200f..5000f,
        ) { update(cfg.copy(animDurationMs = it.toInt())) }
    }
    // ---- OUTLINE / SHADOW / EXTRAS (v1.1.18) ----
    item {
        SwitchRow(
            "Outline letters", "Hollow letters — just the stroke, in your colours",
            cfg.outlineEnabled,
        ) { update(cfg.copy(outlineEnabled = it)) }
    }
    if (cfg.outlineEnabled) {
        item {
            BadgeSliderRow(
                "Outline width: ${fmt1(cfg.outlineWidth)}",
                cfg.outlineWidth, 0.5f..4f,
            ) { update(cfg.copy(outlineWidth = it)) }
        }
    }
    item {
        SwitchRow(
            "Drop shadow", "A plain dark shadow under the letters (separate from glow)",
            cfg.shadowEnabled,
        ) { update(cfg.copy(shadowEnabled = it)) }
    }
    if (cfg.shadowEnabled) {
        item {
            BadgeSliderRow(
                "Shadow strength: ${fmt1(cfg.shadowStrength * 100)}%",
                cfg.shadowStrength, 0f..1f,
            ) { update(cfg.copy(shadowStrength = it)) }
        }
    }
    item {
        SwitchRow(
            "Underline", "A rule under the name, following the letter colours",
            cfg.underline,
        ) { update(cfg.copy(underline = it)) }
    }
    item {
        Text(
            "Home alignment", color = So.Text,
            modifier = Modifier.padding(start = 16.dp, top = 12.dp),
        )
        ChipRow {
            listOf(
                SonoraLogic.BADGE_ALIGN_LEFT to "Left",
                SonoraLogic.BADGE_ALIGN_CENTRE to "Centre",
                SonoraLogic.BADGE_ALIGN_RIGHT to "Right",
            ).forEach { (key, label) ->
                SelectChip(cfg.homeAlign == key, label) { update(cfg.copy(homeAlign = key)) }
            }
        }
    }
    item {
        BadgeSliderRow(
            "Opacity: ${fmt1(cfg.opacity * 100)}%",
            cfg.opacity, 0.3f..1f,
        ) { update(cfg.copy(opacity = it)) }
    }
    // ---- RESET ----
    item {
        TextButton(
            onClick = onReset,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
        ) {
            Text("Reset to default", color = So.Accent)
        }
        Text(
            "Default = the original rainbow look: Sai Teja, Sans Bold 22 sp, per-letter glow, breathing.",
            color = So.Muted, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Spacer(Modifier.height(24.dp))
    }
}
