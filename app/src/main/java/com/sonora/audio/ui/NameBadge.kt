package com.sonora.audio.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sonora.audio.R
import com.sonora.audio.data.SonoraLogic
import kotlin.math.PI
import kotlin.math.roundToInt

/**
 * v1.1.10: the Home header name badge, fully user-customisable
 * (Settings → Name Badge). v1.1.9 shipped one fixed look — M2
 * "Rainbow Letters": bare letters, no box, each letter its own
 * colour with its own breathing glow. That look is now simply the
 * DEFAULT [SonoraLogic.BadgeConfig]; every part of it (text, font,
 * size, spacing, colour mode, glow, animation) is driven by the
 * persisted config, and the Settings preview renders through this
 * same composable so what the user tunes is exactly what Home
 * shows. The colour/glow maths lives in [SonoraLogic] (pure,
 * unit-tested); this file only maps config → Compose values.
 *
 * v1.1.18 (Workstream C):
 *  - LETTER SPACING FIX. v1.1.10 put the spacing into each
 *    letter-Text's TextStyle.letterSpacing; text layout appends
 *    letterSpacing after EVERY glyph of a Text — so the full
 *    spacing trailed the LAST letter too (the centred badge sat
 *    off-centre with a dead gap at its right edge) and doubled up
 *    beside word spaces. Spacing is now an explicit Spacer BETWEEN
 *    two letters of the same word only (SonoraLogic.badgeHasGapAfter)
 *    — uniform, never trailing. The saved value is unchanged; it is
 *    applied as a dp width (identical to sp at font scale 1.0).
 *  - Case transform, rainbow palettes + reverse, gradient
 *    direction (Vertical/Diagonal render as a per-letter Brush —
 *    a one-line badge has no vertical extent to sweep across
 *    letters, so the gradient runs through each glyph instead),
 *    outline letters (TextStyle.drawStyle Stroke), a plain offset
 *    drop shadow (a duplicate glyph behind, independent of the
 *    glow's TextStyle shadow slot), underline, whole-badge
 *    opacity, and the Bounce + Shimmer animations.
 *
 * Bundled fonts (verified TTFs in res/font, OFL-licensed):
 * Poppins SemiBold, Pacifico, Audiowide — plus the system families
 * Sans / Serif / Monospace / Cursive.
 */
fun badgeFontFamily(fontKey: String): FontFamily = when (fontKey) {
    "serif" -> FontFamily.Serif
    "mono" -> FontFamily.Monospace
    "cursive" -> FontFamily.Cursive
    "poppins" -> FontFamily(Font(R.font.poppins_semibold, FontWeight.SemiBold))
    "pacifico" -> FontFamily(Font(R.font.pacifico, FontWeight.Normal))
    "audiowide" -> FontFamily(Font(R.font.audiowide, FontWeight.Normal))
    else -> FontFamily.SansSerif
}

/** Font choices offered on the badge sub-screen: key → label. */
val BADGE_FONT_OPTIONS: List<Pair<String, String>> = listOf(
    "sans" to "Sans",
    "serif" to "Serif",
    "mono" to "Mono",
    "cursive" to "Cursive",
    "poppins" to "Poppins",
    "pacifico" to "Pacifico",
    "audiowide" to "Audiowide",
)

@Composable
fun NameBadge(config: SonoraLogic.BadgeConfig, modifier: Modifier = Modifier) {
    val dark = So.isDark
    val displayText = SonoraLogic.badgeDisplayText(
        config.text.ifBlank { SonoraLogic.BadgeConfig.DEFAULT.text },
        config.caseMode,
    )
    val letterCount = displayText.count { it != ' ' }
    val animationsOn = rememberAnimationsEnabled()
    val animated = animationsOn && config.animMode != SonoraLogic.BADGE_ANIM_NONE
    val phase = if (animated) {
        val transition = rememberInfiniteTransition(label = "nameBadge")
        val animatedPhase by transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = config.animDurationMs.coerceIn(400, 10_000),
                    easing = LinearEasing,
                ),
                repeatMode = RepeatMode.Restart,
            ),
            label = "nameBadgePhase",
        )
        animatedPhase
    } else {
        0.9f
    }
    val badgeFamily = remember(config.fontKey) { badgeFontFamily(config.fontKey) }
    val weight = when (config.weightKey) {
        "normal" -> FontWeight.Normal
        "medium" -> FontWeight.Medium
        else -> FontWeight.Bold
    }
    val themeArgb = So.Text.toArgb().toLong() and 0xFFFFFFFF
    // v1.1.18: Vertical / Diagonal gradients are per-letter BRUSHES
    // (see the header note); Horizontal keeps the shipped per-letter
    // colour lerp.
    val gradientBrush: Brush? =
        if (config.colorMode == SonoraLogic.BADGE_COLOR_GRADIENT &&
            config.gradDirection != SonoraLogic.BADGE_GRAD_HORIZONTAL
        ) {
            val colors = listOf(Color(config.gradStartArgb), Color(config.gradEndArgb))
            if (config.gradDirection == SonoraLogic.BADGE_GRAD_VERTICAL) {
                Brush.verticalGradient(colors)
            } else {
                Brush.linearGradient(
                    colors,
                    start = Offset.Zero,
                    end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
                )
            }
        } else {
            null
        }
    Column(
        modifier
            .graphicsLayer { alpha = config.opacity.coerceIn(0f, 1f) }
            .clearAndSetSemantics {
                contentDescription = displayText
            },
    ) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            var letterIndex = 0
            displayText.forEachIndexed { charIndex, ch ->
                if (ch == ' ') {
                    Spacer(Modifier.width((config.sizeSp * 0.32f).dp))
                    return@forEachIndexed
                }
                val index = letterIndex++
                var argb = SonoraLogic.badgeLetterArgb(config, index, letterCount, themeArgb, dark)
                if (animated && config.animMode == SonoraLogic.BADGE_ANIM_SHIMMER &&
                    gradientBrush == null
                ) {
                    argb = SonoraLogic.badgeShimmerArgb(
                        argb, SonoraLogic.badgeShimmerBoost(phase, index, letterCount),
                    )
                }
                val color = Color(argb)
                val wave = SonoraLogic.badgeLetterWave(config.animMode, phase, index)
                val glowColor = if (config.glowColorMode == SonoraLogic.BADGE_GLOW_SINGLE) {
                    Color(config.glowArgb)
                } else {
                    color
                }
                val drawStyle = if (config.outlineEnabled) {
                    Stroke(
                        width = config.outlineWidth.coerceIn(0.5f, 6f),
                        join = androidx.compose.ui.graphics.StrokeJoin.Round,
                    )
                } else {
                    androidx.compose.ui.graphics.drawscope.Fill
                }
                // v1.1.18: NO letterSpacing in any style — see header.
                val plainStyle = TextStyle(
                    fontFamily = badgeFamily,
                    fontWeight = weight,
                    fontStyle = if (config.italic) FontStyle.Italic else FontStyle.Normal,
                    fontSize = config.sizeSp.sp,
                    drawStyle = drawStyle,
                )
                val baseStyle = if (gradientBrush != null) {
                    TextStyle(
                        brush = gradientBrush,
                        fontFamily = badgeFamily,
                        fontWeight = weight,
                        fontStyle = if (config.italic) FontStyle.Italic else FontStyle.Normal,
                        fontSize = config.sizeSp.sp,
                        drawStyle = drawStyle,
                    )
                } else {
                    plainStyle
                }
                // Glow off = the plain style (TextStyle's default shadow
                // renders nothing); glow on adds the per-letter Shadow.
                val style = if (config.glowEnabled) {
                    baseStyle.copy(
                        shadow = Shadow(
                            color = glowColor.copy(
                                alpha = SonoraLogic.badgeGlowAlpha(
                                    wave, dark, config.glowIntensity,
                                ),
                            ),
                            offset = Offset.Zero,
                            // The stored radius is the dark-theme blur;
                            // the light theme renders it softer
                            // (v1.1.9: 18 vs 10 at the default 18).
                            blurRadius = config.glowRadius * if (dark) 1f else (10f / 18f),
                        ),
                    )
                } else {
                    baseStyle
                }
                val scale = SonoraLogic.badgeLetterScale(wave)
                val bounce = if (animated) {
                    SonoraLogic.badgeLetterBounce(config.animMode, phase, index)
                } else {
                    0f
                }
                val letterModifier = Modifier
                    .offset {
                        IntOffset(
                            0,
                            -(bounce * config.sizeSp * 0.38f * density).roundToInt(),
                        )
                    }
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    }
                if (config.shadowEnabled) {
                    // Plain drop shadow: a solid dark duplicate of
                    // the glyph behind the real letter, offset by
                    // the strength — independent of the glow (which
                    // owns the TextStyle shadow slot).
                    val strength = config.shadowStrength.coerceIn(0f, 1f)
                    Box {
                        Text(
                            ch.toString(),
                            color = Color.Black.copy(alpha = 0.20f + 0.45f * strength),
                            style = plainStyle,
                            maxLines = 1,
                            modifier = Modifier
                                .offset(
                                    x = (1f + 3f * strength).dp,
                                    y = (1.5f + 3.5f * strength).dp,
                                )
                                .graphicsLayer {
                                    scaleX = scale
                                    scaleY = scale
                                },
                        )
                        Text(
                            ch.toString(),
                            color = if (gradientBrush != null) {
                                Color.Unspecified
                            } else {
                                color
                            },
                            style = style,
                            maxLines = 1,
                            modifier = letterModifier,
                        )
                    }
                } else {
                    Text(
                        ch.toString(),
                        color = if (gradientBrush != null) Color.Unspecified else color,
                        style = style,
                        maxLines = 1,
                        modifier = letterModifier,
                    )
                }
                // v1.1.18: the spacing gap — BETWEEN letters of the
                // same word only, never after the last letter.
                if (SonoraLogic.badgeHasGapAfter(displayText, charIndex) &&
                    config.letterSpacingSp > 0f
                ) {
                    Spacer(Modifier.width(config.letterSpacingSp.dp))
                }
            }
        }
        if (config.underline) {
            Spacer(Modifier.height(3.dp))
            // The rule spans exactly the letters' width (this Column
            // wraps the Row). Rainbow mode: the rule FOLLOWS the
            // letter colours — a horizontal brush through every
            // letter's own colour. Other modes use their letter
            // colour (gradient: its two ends).
            val underlineModifier = Modifier.fillMaxWidth().height(2.5.dp)
                .clip(RoundedCornerShape(50))
            when (config.colorMode) {
                SonoraLogic.BADGE_COLOR_RAINBOW -> {
                    val colors = (0 until letterCount).map { i ->
                        Color(
                            SonoraLogic.badgeLetterArgb(
                                config, i, letterCount, themeArgb, dark,
                            ),
                        )
                    }
                    Box(
                        underlineModifier.background(
                            Brush.horizontalGradient(
                                if (colors.isEmpty()) listOf(So.Text, So.Text) else colors,
                            ),
                        ),
                    )
                }
                SonoraLogic.BADGE_COLOR_GRADIENT -> Box(
                    underlineModifier.background(
                        Brush.horizontalGradient(
                            listOf(Color(config.gradStartArgb), Color(config.gradEndArgb)),
                        ),
                    ),
                )
                SonoraLogic.BADGE_COLOR_SINGLE -> Box(
                    underlineModifier.background(Color(config.singleArgb)),
                )
                else -> Box(underlineModifier.background(So.Text))
            }
        }
    }
}
