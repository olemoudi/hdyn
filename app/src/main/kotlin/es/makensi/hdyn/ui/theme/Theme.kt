package es.makensi.hdyn.ui.theme

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DirectionsRun
import androidx.compose.material.icons.automirrored.outlined.DirectionsWalk
import androidx.compose.material.icons.outlined.DirectionsBike
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.DirectionsSubway
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import es.makensi.hdyn.core.model.Mode

/** Spacing scale: screens use these, never raw dp. */
@Immutable
object Spacing {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
    val touch = 48.dp
    val cardRadius = 16.dp
    val chartHeight = 72.dp
    val barsHeight = 160.dp
    val trackHeight = 240.dp
}

/** Motion: short and purposeful. */
object Motion {
    const val SHORT_MS = 120
    const val MEDIUM_MS = 220
    fun <T> standard() = tween<T>(MEDIUM_MS, easing = FastOutSlowInEasing)
}

/** One colour per way of travelling, the same on every screen (cards, bars, tracks, chips). */
@Immutable
data class ModeColors(val walk: Color, val bike: Color, val run: Color, val car: Color, val transit: Color, val wait: Color) {
    fun of(m: Mode): Color = when (m) {
        Mode.WALK -> walk
        Mode.BIKE -> bike
        Mode.RUN -> run
        Mode.CAR, Mode.VEHICLE -> car
        Mode.TRANSIT -> transit
        Mode.WAIT -> wait
    }
}

// Told apart by colour-blind eyes too, any two of them (dataviz validator, all pairs): on the map colour is all a line has.
private val DarkModes = ModeColors(Color(0xFF4FAF6A), Color(0xFFD660A8), Color(0xFFB9A7F5), Color(0xFF3987E5), Color(0xFFE0812B), Color(0xFF8A8F98))
private val LightModes = ModeColors(Color(0xFF2E8B47), Color(0xFFC2347F), Color(0xFF6230B0), Color(0xFF1F6FB5), Color(0xFFC2620E), Color(0xFF6B7078))

val LocalModeColors = staticCompositionLocalOf { DarkModes }

fun modeIcon(m: Mode): ImageVector = when (m) {
    Mode.WALK -> Icons.AutoMirrored.Outlined.DirectionsWalk
    Mode.BIKE -> Icons.Outlined.DirectionsBike
    Mode.RUN -> Icons.AutoMirrored.Outlined.DirectionsRun
    Mode.CAR, Mode.VEHICLE -> Icons.Outlined.DirectionsCar
    Mode.TRANSIT -> Icons.Outlined.DirectionsSubway
    Mode.WAIT -> Icons.Outlined.HourglassEmpty
}

private val Dark = darkColorScheme(
    primary = Color(0xFF3FC1BE),
    onPrimary = Color(0xFF00201F),
    primaryContainer = Color(0xFF0E4F4E),
    onPrimaryContainer = Color(0xFFB4F1EE),
    secondary = Color(0xFFFFC857),
    onSecondary = Color(0xFF2B1F00),
    secondaryContainer = Color(0xFF4A3A10),
    onSecondaryContainer = Color(0xFFFFE6A8),
    background = Color(0xFF0F1115),
    onBackground = Color(0xFFE4E6EB),
    surface = Color(0xFF0F1115),
    onSurface = Color(0xFFE4E6EB),
    surfaceVariant = Color(0xFF242832),
    onSurfaceVariant = Color(0xFFB5BAC4),
    surfaceContainerLowest = Color(0xFF0B0D10),
    surfaceContainerLow = Color(0xFF15181D),
    surfaceContainer = Color(0xFF191C22),
    surfaceContainerHigh = Color(0xFF20242B),
    surfaceContainerHighest = Color(0xFF2A2E36),
    outline = Color(0xFF555B66),
    outlineVariant = Color(0xFF353A43),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF3B0907),
    errorContainer = Color(0xFF5C1A15),
    onErrorContainer = Color(0xFFFFDAD5),
)

private val Light = lightColorScheme(
    primary = Color(0xFF0E7C7B),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB4F1EE),
    onPrimaryContainer = Color(0xFF00201F),
    secondary = Color(0xFF8A6200),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFE6A8),
    onSecondaryContainer = Color(0xFF2B1F00),
    background = Color(0xFFF7F8FA),
    surface = Color(0xFFF7F8FA),
    surfaceContainerLow = Color(0xFFF0F2F5),
    surfaceContainer = Color(0xFFEAEDF1),
    surfaceContainerHigh = Color(0xFFE3E7EC),
    surfaceContainerHighest = Color(0xFFDCE0E6),
)

private val base = Typography()

/** Numbers (durations, times): the text face with figures of one width, so columns line up. */
val Numeric = TextStyle(fontFeatureSettings = "tnum", fontWeight = FontWeight.Medium)

private val HdynType = base.copy(
    displaySmall = base.displaySmall.copy(fontWeight = FontWeight.SemiBold),
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    labelSmall = base.labelSmall.copy(letterSpacing = 0.4.sp),
)

@Composable
fun HdynTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    androidx.compose.runtime.CompositionLocalProvider(LocalModeColors provides if (dark) DarkModes else LightModes) {
        MaterialTheme(colorScheme = if (dark) Dark else Light, typography = HdynType, content = content)
    }
}

object Hdyn {
    val modes: ModeColors @Composable get() = LocalModeColors.current
}
