package top.gapic.vpn.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val BgMidnight = Color(0xFF0B0F1E)
val SurfaceCard = Color(0xFF151C32)
val SurfaceCardElevated = Color(0xFF1E2847)
val AccentIndigo = Color(0xFF6366F1)
val AccentEmerald = Color(0xFF10B981)
val AccentAmber = Color(0xFFF59E0B)
val AccentRose = Color(0xFFF43F5E)
val TextPrimary = Color(0xFFF8FAFC)
val TextSecondary = Color(0xFF94A3B8)
val BorderSubtle = Color(0xFF283459)

private val GapicDarkColors = darkColorScheme(
    primary = AccentEmerald,
    onPrimary = Color(0xFF042F2E),
    secondary = AccentIndigo,
    onSecondary = TextPrimary,
    background = BgMidnight,
    onBackground = TextPrimary,
    surface = SurfaceCard,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceCardElevated,
    onSurfaceVariant = TextSecondary,
    error = AccentRose,
    outline = BorderSubtle
)

@Composable
fun GapicVpnTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = GapicDarkColors,
        content = content
    )
}
