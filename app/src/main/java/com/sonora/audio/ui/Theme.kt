package com.sonora.audio.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Immutable theme token snapshot provided via [LocalSonoraTokens]. */
@Immutable
data class SonoraTokens(
    val isDark: Boolean,
    val pureBlack: Boolean,
    val accent: Color,
    val onAccent: Color,
    val error: Color,
    val background: Color,
    val surface: Color,
    val elevated: Color,
    val surfaceGlass: Color,
    val surfaceGlassStrong: Color,
    val glassBorder: Color,
    val glassHighlight: Color,
    val text: Color,
    val muted: Color,
    val border: Color,
    val cardCorner: Dp,
    val glassStyle: String,
    val glassOpacity: Float,
    val ambientGlow: Boolean,
    val navBarStyle: String,
    val nowPlayingBackdrop: String,
    val hapticsEnabled: Boolean,
)

val LocalSonoraTokens = staticCompositionLocalOf {
    SonoraTokens(
        isDark = true,
        pureBlack = false,
        accent = Color(0xFF1ED760),
        onAccent = Color(0xFF06130A),
        error = Color(0xFFFF5252),
        background = Color(0xFF0B0B0F),
        surface = Color(0xFF15151C),
        elevated = Color(0xFF1E1E28),
        surfaceGlass = Color(0x94161822),
        surfaceGlassStrong = Color(0xCC181A24),
        glassBorder = Color(0x28FFFFFF),
        glassHighlight = Color(0x42FFFFFF),
        text = Color(0xFFFFFFFF),
        muted = Color(0xFFA7A7B3),
        border = Color(0xFF2A2A35),
        cardCorner = 20.dp,
        glassStyle = "frosted",
        glassOpacity = 0.58f,
        ambientGlow = true,
        navBarStyle = "pill",
        nowPlayingBackdrop = "dynamic",
        hapticsEnabled = true,
    )
}

/**
 * Sonora Pro design tokens — reactive state + glassmorphism surfaces + contrast-safe accents.
 */
object So {
    var isDark by mutableStateOf(true)
    var pureBlack by mutableStateOf(false)

    /** Accent picker: green / cyan / amber / violet / dynamic (Material You). */
    var accentName by mutableStateOf("green")
    var dynamicAccent: Color? by mutableStateOf(null)
    var showFormatBadges by mutableStateOf(true)
    var motionMode by mutableStateOf("smooth")
    var compactLists by mutableStateOf(false)
    var miniPlayerProgress by mutableStateOf(true)
    var artworkShape by mutableStateOf("rounded")
    var showLanguageChips by mutableStateOf(true)
    var gridColumns by mutableIntStateOf(2)
    var showRecentOnHome by mutableStateOf(true)
    var showLikedOnHome by mutableStateOf(true)
    var showBottomLabels by mutableStateOf(true)
    var showOfflineOnHome by mutableStateOf(true)
    var showYourPlaylistsOnHome by mutableStateOf(true)
    var showTrendingOnHome by mutableStateOf(true)
    var showMoodsOnHome by mutableStateOf(true)
    var showRecentSearches by mutableStateOf(true)
    var showArtistInLists by mutableStateOf(true)
    var showDurationInLists by mutableStateOf(true)
    var showPlayerActionLabels by mutableStateOf(true)
    var artworkSwipeEnabled by mutableStateOf(true)
    var showMiniPlayerArtwork by mutableStateOf(true)

    // Pro Glass & Personalization state tokens
    var glassStyle by mutableStateOf("frosted")
    var glassOpacity by mutableFloatStateOf(0.58f)
    var ambientGlow by mutableStateOf(true)
    var navBarStyle by mutableStateOf("pill")
    var cardCornerStyle by mutableStateOf("rounded")
    var nowPlayingBackdrop by mutableStateOf("dynamic")
    var hapticsEnabled by mutableStateOf(true)

    val Accent: Color
        get() {
            val base = Color(
                com.sonora.audio.data.SonoraLogic.resolveAccentArgb(
                    accentName,
                    dynamicAccent?.let { (it.toArgb().toLong() and 0xFFFFFFFF) },
                ),
            )
            if (isDark) return base
            return when (accentName) {
                "green" -> Color(0xFF109A43)
                "cyan" -> Color(0xFF00838F)
                "amber" -> Color(0xFFC26D00)
                "violet" -> Color(0xFF6D28D9)
                else -> if (base.luminance() > 0.48f) {
                    Color(
                        red = base.red * 0.68f,
                        green = base.green * 0.68f,
                        blue = base.blue * 0.68f,
                        alpha = 1f,
                    )
                } else base
            }
        }

    val OnAccent: Color
        get() = if (Accent.luminance() > 0.42f) Color(0xFF07140B) else Color(0xFFFFFFFF)

    val Error: Color
        get() = if (isDark) Color(0xFFFF5252) else Color(0xFFD32F2F)

    val Background: Color
        get() = when {
            !isDark -> Color(0xFFF3F5FA)
            pureBlack -> Color(0xFF000000)
            else -> Color(0xFF090B10)
        }

    val Surface: Color
        get() = when {
            !isDark -> Color(0xFFFFFFFF)
            pureBlack -> Color(0xFF0C0C10)
            else -> Color(0xFF13151E)
        }

    val Elevated: Color
        get() = when {
            !isDark -> Color(0xFFE7ECF3)
            pureBlack -> Color(0xFF191A22)
            else -> Color(0xFF1C202C)
        }

    val CardCorner: Dp
        get() = when (cardCornerStyle) {
            "soft" -> 14.dp
            "sharp" -> 8.dp
            else -> 20.dp
        }

    private fun styleAlphaFactor(): Float = when (glassStyle) {
        "crystal" -> 0.72f
        "subtle" -> 1.24f
        else -> 1.0f
    }

    val SurfaceGlass: Color
        get() {
            val alpha = (glassOpacity * styleAlphaFactor()).coerceIn(0.22f, 0.94f)
            return when {
                !isDark -> Color(0xFFFFFFFF).copy(alpha = (alpha + 0.14f).coerceIn(0.45f, 0.96f))
                pureBlack -> Color(0xFF12131B).copy(alpha = alpha)
                else -> Color(0xFF171A25).copy(alpha = alpha)
            }
        }

    val SurfaceGlassStrong: Color
        get() {
            val alpha = (glassOpacity * styleAlphaFactor() + 0.20f).coerceIn(0.50f, 0.97f)
            return when {
                !isDark -> Color(0xFFFFFFFF).copy(alpha = (alpha + 0.10f).coerceIn(0.72f, 0.98f))
                pureBlack -> Color(0xFF151620).copy(alpha = alpha)
                else -> Color(0xFF1B1E2B).copy(alpha = alpha)
            }
        }

    val GlassBorder: Color
        get() = when {
            !isDark -> Color(0xFF0F172A).copy(alpha = if (glassStyle == "crystal") 0.14f else 0.09f)
            pureBlack -> Color.White.copy(alpha = if (glassStyle == "crystal") 0.20f else 0.13f)
            else -> Color.White.copy(alpha = if (glassStyle == "crystal") 0.22f else 0.14f)
        }

    val GlassHighlight: Color
        get() = when {
            !isDark -> Color.White.copy(alpha = if (glassStyle == "crystal") 0.92f else 0.76f)
            else -> Color.White.copy(alpha = if (glassStyle == "crystal") 0.34f else 0.22f)
        }

    val Text: Color get() = if (isDark) Color(0xFFF6F7FB) else Color(0xFF10131A)
    val Muted: Color get() = if (isDark) Color(0xFFA7ACB9) else Color(0xFF525866)
    val Border: Color
        get() = when {
            !isDark -> Color(0xFFD5DCE6)
            pureBlack -> Color(0xFF282A36)
            else -> Color(0xFF2B2F3D)
        }
}

private val DarkColors = darkColorScheme(
    primary = Color(0xFF1ED760),
    onPrimary = Color(0xFF06130A),
    background = Color(0xFF090B10),
    onBackground = Color(0xFFF6F7FB),
    surface = Color(0xFF13151E),
    onSurface = Color(0xFFF6F7FB),
    surfaceVariant = Color(0xFF1C202C),
    onSurfaceVariant = Color(0xFFA7ACB9),
    outline = Color(0xFF2B2F3D),
    error = Color(0xFFFF5252),
)

private val DarkOledColors = darkColorScheme(
    primary = Color(0xFF1ED760),
    onPrimary = Color(0xFF06130A),
    background = Color(0xFF000000),
    onBackground = Color(0xFFF6F7FB),
    surface = Color(0xFF0C0C10),
    onSurface = Color(0xFFF6F7FB),
    surfaceVariant = Color(0xFF191A22),
    onSurfaceVariant = Color(0xFFA7ACB9),
    outline = Color(0xFF282A36),
    error = Color(0xFFFF5252),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF109A43),
    onPrimary = Color(0xFFFFFFFF),
    background = Color(0xFFF3F5FA),
    onBackground = Color(0xFF10131A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF10131A),
    surfaceVariant = Color(0xFFE7ECF3),
    onSurfaceVariant = Color(0xFF525866),
    outline = Color(0xFFD5DCE6),
    error = Color(0xFFD32F2F),
)

private fun typographyFor(family: FontFamily): Typography = Typography(
    headlineSmall = TextStyle(fontFamily = family, fontWeight = FontWeight.Bold, fontSize = 22.sp),
    titleMedium = TextStyle(fontFamily = family, fontWeight = FontWeight.Medium, fontSize = 16.sp),
    bodySmall = TextStyle(fontFamily = family, fontWeight = FontWeight.Normal, fontSize = 13.sp),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = 11.sp,
    ),
)

@Composable
fun SonoraTheme(
    darkTheme: Boolean,
    pureBlack: Boolean = false,
    accentName: String = "green",
    fontFamilyMode: String = "sans",
    content: @Composable () -> Unit,
) {
    So.isDark = darkTheme
    So.pureBlack = pureBlack && darkTheme
    So.accentName = accentName
    val context = androidx.compose.ui.platform.LocalContext.current
    val dynamicScheme = if (accentName == "dynamic" && android.os.Build.VERSION.SDK_INT >= 31) {
        if (darkTheme) {
            androidx.compose.material3.dynamicDarkColorScheme(context)
        } else {
            androidx.compose.material3.dynamicLightColorScheme(context)
        }
    } else null
    So.dynamicAccent = dynamicScheme?.primary

    val tokens = remember(
        darkTheme,
        pureBlack,
        accentName,
        So.dynamicAccent,
        So.glassStyle,
        So.glassOpacity,
        So.ambientGlow,
        So.navBarStyle,
        So.cardCornerStyle,
        So.nowPlayingBackdrop,
        So.hapticsEnabled,
    ) {
        SonoraTokens(
            isDark = So.isDark,
            pureBlack = So.pureBlack,
            accent = So.Accent,
            onAccent = So.OnAccent,
            error = So.Error,
            background = So.Background,
            surface = So.Surface,
            elevated = So.Elevated,
            surfaceGlass = So.SurfaceGlass,
            surfaceGlassStrong = So.SurfaceGlassStrong,
            glassBorder = So.GlassBorder,
            glassHighlight = So.GlassHighlight,
            text = So.Text,
            muted = So.Muted,
            border = So.Border,
            cardCorner = So.CardCorner,
            glassStyle = So.glassStyle,
            glassOpacity = So.glassOpacity,
            ambientGlow = So.ambientGlow,
            navBarStyle = So.navBarStyle,
            nowPlayingBackdrop = So.nowPlayingBackdrop,
            hapticsEnabled = So.hapticsEnabled,
        )
    }

    val baseScheme = dynamicScheme ?: when {
        darkTheme && pureBlack -> DarkOledColors
        darkTheme -> DarkColors
        else -> LightColors
    }
    val scheme = if (dynamicScheme != null) {
        baseScheme
    } else {
        baseScheme.copy(
            primary = tokens.accent,
            onPrimary = tokens.onAccent,
            secondary = tokens.accent,
            onSecondary = tokens.onAccent,
            secondaryContainer = tokens.accent.copy(alpha = 0.24f),
            onSecondaryContainer = tokens.text,
            background = tokens.background,
            onBackground = tokens.text,
            surface = tokens.surface,
            onSurface = tokens.text,
            surfaceVariant = tokens.elevated,
            onSurfaceVariant = tokens.muted,
            outline = tokens.border,
            error = tokens.error,
        )
    }

    CompositionLocalProvider(LocalSonoraTokens provides tokens) {
        MaterialTheme(
            colorScheme = scheme,
            typography = typographyFor(
                when (fontFamilyMode) {
                    "serif" -> FontFamily.Serif
                    "mono" -> FontFamily.Monospace
                    else -> FontFamily.SansSerif
                },
            ),
            content = content,
        )
    }
}
