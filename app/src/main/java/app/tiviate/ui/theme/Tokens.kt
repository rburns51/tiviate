package app.tiviate.ui.theme

import app.tiviate.BuildConfig

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tiviate.data.AppSettings
import app.tiviate.data.BackgroundTheme
import app.tiviate.data.ClockSize
import app.tiviate.data.LogoStyle

/** Tests only (like forcedFormFactor): the whole test suite can run in one style, whatever is saved. */
@Volatile var forcedUiStyle: app.tiviate.data.UiStyle? = null

/**
 * Appearance chosen in Settings → Appearance. Compose state, so anything reading [Tokens] redraws
 * when the viewer changes a colour, transparency or style — no restart needed.
 */
object ThemeState {
    var accent by mutableStateOf(Color(0xFF16D9E3))
    var background by mutableStateOf(BackgroundTheme.DARK)
    /** 0 (solid) … 60 % see-through panels. */
    var transparency by mutableStateOf(0)
    var animations by mutableStateOf(true)
    var logoStyle by mutableStateOf(LogoStyle.ROUNDED)
    var twoLineNames by mutableStateOf(false)
    var twoLineTitles by mutableStateOf(false)
    var clockSize by mutableStateOf(ClockSize.MEDIUM)
    var clockShowDate by mutableStateOf(false)
    var showStreamBadges by mutableStateOf(true)
    var solidInfoBar by mutableStateOf(false)
    var loadingSpinner by mutableStateOf(true)
    var guideLogosFirst by mutableStateOf(false)
    var bigLogos by mutableStateOf(false)
    /** Settings → Appearance → Style: Minimalist. Read through [Tokens.minimal]. */
    var minimal by mutableStateOf(app.tiviate.data.defaultUiStyle(BuildConfig.SEDATE) == app.tiviate.data.UiStyle.MINIMALIST)
    /** Settings → Appearance → Font size (1 = Medium). Read by Minimalist's row heights only. */
    var fontScale by mutableStateOf(1f)

    fun apply(s: AppSettings) {
        loadingSpinner = s.loadingSpinner
        guideLogosFirst = s.guideLogosFirst
        bigLogos = s.bigLogos
        minimal = (forcedUiStyle ?: s.uiStyle) == app.tiviate.data.UiStyle.MINIMALIST
        fontScale = s.fontSize.scale
        accent = Color(s.accent.argb)
        background = s.backgroundTheme
        transparency = s.panelTransparency.coerceIn(0, 60)
        animations = s.animations
        logoStyle = s.logoStyle
        twoLineNames = s.twoLineNames
        twoLineTitles = s.twoLineTitles
        clockSize = s.clockSize
        clockShowDate = s.clockShowDate
        showStreamBadges = s.showStreamBadges
        solidInfoBar = s.solidInfoBar
    }
}

/** Tiviate's own visual language, derived from the app logo (deep navy, blue → cyan). */
object Tokens {
    val Background: Color get() = when (ThemeState.background) {
        BackgroundTheme.DARK -> if (BuildConfig.SEDATE) Color(0xFF10131F) else Color(0xFF05080F)
        BackgroundTheme.BLACK -> Color(0xFF000000)
        BackgroundTheme.BLUE_GREY -> Color(0xFF0F1720)
    }
    val Surface: Color get() = when (ThemeState.background) {
        BackgroundTheme.DARK -> if (BuildConfig.SEDATE) Color(0xFF161A29) else Color(0xFF0B1220)
        BackgroundTheme.BLACK -> Color(0xFF0B0B0B)
        BackgroundTheme.BLUE_GREY -> Color(0xFF18232E)
    }
    val Raised: Color get() = when (ThemeState.background) {
        BackgroundTheme.DARK -> if (BuildConfig.SEDATE) Color(0xFF1D2233) else Color(0xFF121C30)
        BackgroundTheme.BLACK -> Color(0xFF171717)
        BackgroundTheme.BLUE_GREY -> Color(0xFF223140)
    }
    val Outline: Color get() = when (ThemeState.background) {
        BackgroundTheme.DARK -> if (BuildConfig.SEDATE) Color(0xFF2A314A) else Color(0xFF1E2A44)
        BackgroundTheme.BLACK -> Color(0xFF282828)
        BackgroundTheme.BLUE_GREY -> Color(0xFF2E3F50)
    }
    val Text = Color(0xFFEAF2FF)
    // Brighter than the first 0xFF8DA2C0: times, descriptions and past shows were hard to read from the sofa (Reddit, 17 Dec).
    val TextSecondary = Color(0xFFA9BBD6)
    val Blue = Color(0xFF2D6BFF)

    /** The accent colour (named Cyan for its default). */
    val Cyan: Color get() = ThemeState.accent
    val Danger = Color(0xFFFF5A6E)
    /** The playing ("live") channel: its own colour, different from the focus. */
    // Sedate TV: the accent, so the playing channel, its bars and every "live" mark match the rest of the look.
    val Live: Color get() = if (BuildConfig.SEDATE) ThemeState.accent else Color(0xFF3DDC84)
    /** The playing channel's outline: a light green, so the yellow selection stands out over it. */
    val LiveSoft: Color get() = if (BuildConfig.SEDATE) ThemeState.accent.copy(alpha = 0.6f) else Color(0xFF9BEFC0).copy(alpha = 0.6f)
    /** The channel the viewer is moving through with Up/Down in the guide: yellow, noticed at once. */
    val Selector = Color(0xFFFFD23F)

    /** Panel backgrounds over video; "UI transparency" makes them more see-through. */
    // Neutral black (not the navy background) so panels over the video never tint the picture blue.
    val Scrim: Color get() = Color.Black.copy(alpha = 0.86f * (1f - ThemeState.transparency / 100f))
    val ScrimSoft: Color get() = Color.Black.copy(alpha = 0.58f * (1f - ThemeState.transparency / 100f))

    val BrandGradient: Brush get() = Brush.horizontalGradient(listOf(Blue, Cyan))

    /** TVs draw Tiviate at 960 × 540 dp (2× on a 1080p panel), so margins stay small: 24 dp = 48 px. */
    val SafeMargin = 24.dp
    /**
     * The Minimalist style (Settings → Appearance → Style). Classic is the default and stays exactly as it was:
     * every Minimalist value below is behind this flag. Screens read it for what the shared values cannot express
     * (hiding a decoration, a tighter layout).
     */
    val minimal: Boolean get() = ThemeState.minimal

    private val ClassicShape = RoundedCornerShape(14.dp)
    private val ClassicSmallShape = RoundedCornerShape(10.dp)
    private val ClassicRowShape = RoundedCornerShape(18.dp)
    private val MinimalShape = RoundedCornerShape(6.dp)
    private val MinimalSmallShape = RoundedCornerShape(4.dp)

    val Radius get() = if (minimal) 6.dp else 14.dp
    val Shape: Shape get() = if (minimal) MinimalShape else ClassicShape
    val SmallShape: Shape get() = if (minimal) MinimalSmallShape else ClassicSmallShape
    /** Settings rows and other list rows (Expressive look: rounder than cards' content). */
    val RowShape: Shape get() = if (minimal) MinimalShape else ClassicRowShape
    /** Buttons, chips and value labels. Minimalist squares them off; use [RoundShape] for what must stay round. */
    val PillShape: Shape get() = if (minimal) MinimalShape else RoundShape
    /** Always fully round, in both styles: switches, dots, progress bars, round icon buttons. */
    val RoundShape = RoundedCornerShape(50)

    /** A list row's least height and its padding above and below. */
    /** Minimalist: 40 dp at Medium, taller with a larger font size (text stays clear of the lines between rows). */
    val RowMinHeight get() = if (minimal) 40.dp * ThemeState.fontScale.coerceAtLeast(1f) else 56.dp
    val RowPadV get() = if (minimal) 6.dp else 12.dp
    val RowPadH get() = if (minimal) 14.dp else 16.dp
    /** Space between stacked cards, rows and sections; Minimalist packs them closer. */
    val Gap get() = if (minimal) 6.dp else 12.dp
    /** Tonal icon badges in front of rows and menu entries: Classic only. */
    val RowIcons: Boolean get() = !minimal

    /** Focused rows and cards: a glow of the accent over the raised surface (white text stays readable). */
    val Focused: Color get() = Cyan.copy(alpha = if (minimal) 0.24f else 0.38f).compositeOver(Raised)
    /** The selected (current) item when not focused: a faint accent tint. */
    val Selected: Color get() = Cyan.copy(alpha = 0.12f).compositeOver(Surface)

    val LogoShape: Shape get() = when (ThemeState.logoStyle) {
        LogoStyle.ROUNDED -> SmallShape
        LogoStyle.SQUARE -> RectangleShape
        LogoStyle.CIRCLE -> CircleShape
    }

    /** Focused items grow slightly; "Animations" off keeps them still. */
    val FocusScale: Float get() = if (ThemeState.animations && !minimal) 1.03f else 1f
    val FocusBorder = 2.dp

    /** All UI motion stays short and simple so TV GPUs never drop frames. */
    const val MotionMs = 140
    fun <T> motion(): FiniteAnimationSpec<T> = if (ThemeState.animations) tween(durationMillis = MotionMs, easing = FastOutSlowInEasing) else snap()

    val TitleSize = 24.sp
    val HeadingSize = 18.sp
    val BodySize = 15.sp
    val CaptionSize = 12.sp
}
