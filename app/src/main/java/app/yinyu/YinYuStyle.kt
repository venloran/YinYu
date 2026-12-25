package app.yinyu

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape

private val Day = lightColorScheme(
    primary = Color(0xFF6640CE), onPrimary = Color.White,
    primaryContainer = Color(0xFFEAE3FF), onPrimaryContainer = Color(0xFF44238F),
    secondary = Color(0xFF655B7B), secondaryContainer = Color(0xFFECE6FC),
    onSecondaryContainer = Color(0xFF483086), tertiary = Color(0xFFC94164),
    background = Color(0xFFFBFAFE), onBackground = Color(0xFF1B1926),
    surface = Color(0xFFFBFAFE), onSurface = Color(0xFF1B1926),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF5F3FB),
    surfaceContainer = Color(0xFFF1EFF7), surfaceContainerHigh = Color(0xFFF7F5FC),
    surfaceContainerHighest = Color(0xFFE9E6F2), onSurfaceVariant = Color(0xFF686478),
    outline = Color(0xFF827D90), outlineVariant = Color(0xFFE2DFEC)
)
private val Night = darkColorScheme(
    primary = Color(0xFFBFA8FF), onPrimary = Color(0xFF281450),
    primaryContainer = Color(0xFF392A5D), onPrimaryContainer = Color(0xFFE3D8FF),
    secondary = Color(0xFFD1C3EB), secondaryContainer = Color(0xFF342B49),
    onSecondaryContainer = Color(0xFFE0CEFF), tertiary = Color(0xFFFF92AD),
    background = Color(0xFF121219), onBackground = Color(0xFFF6F4FF),
    surface = Color(0xFF121219), onSurface = Color(0xFFF6F4FF),
    surfaceContainerLowest = Color(0xFF1C1B26), surfaceContainerLow = Color(0xFF201F2B),
    surfaceContainer = Color(0xFF262431), surfaceContainerHigh = Color(0xFF2A2836),
    surfaceContainerHighest = Color(0xFF343240), onSurfaceVariant = Color(0xFFB2AFC2),
    outline = Color(0xFF9B95AB), outlineVariant = Color(0xFF363443)
)

internal val PlayerColors = Night.copy(
    onSurface = Color.White, primary = Color.White, onPrimary = Color(0xFF201D29),
    onSurfaceVariant = Color(0xFFDEDCE4), surfaceContainerHigh = Color(0xFF272633),
    surfaceContainer = Color(0xFF312D3C)
)

private val AppShapes = Shapes(
    small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp), extraLarge = RoundedCornerShape(28.dp)
)

@Composable
internal fun YinYuTheme(dark: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) Night else Day, shapes = AppShapes, content = content)
}

@Composable
internal fun IslandMark() {
    val ink = MaterialTheme.colorScheme.primary
    Canvas(Modifier.size(30.dp)) {
        val u = size.width / 30f
        drawCircle(Brush.verticalGradient(listOf(Color(0xFFFFA15D), Color(0xFFFF518F)),
            endY = 21 * u), radius = 9 * u, center = Offset(15 * u, 12 * u))
        for (i in 0..6) {
            val x = (3 + i * 4) * u
            val half = when (i) { 1, 5 -> 4; 2 -> 6; 3 -> 8; 4 -> 5; else -> 2 } * u
            drawLine(ink, Offset(x, 19 * u - half), Offset(x, 19 * u + half),
                2.8f * u, cap = StrokeCap.Round)
        }
    }
}

internal enum class Glyph(private val data: String, private val solid: Boolean = false) {
    Search("M10.5 3a7.5 7.5 0 1 0 0 15a7.5 7.5 0 1 0 0 -15 M16 16L21 21"),
    Close("M6 6L18 18 M18 6L6 18"),
    Scan("M3 8V5Q3 3 5 3H8 M16 3H19Q21 3 21 5V8 M3 16V19Q3 21 5 21H8 M16 21H19Q21 21 21 19V16 M3 12H21"),
    Settings("M3 7H6 M11 7H21 M3 17H13 M18 17H21 M11 7a2.5 2.5 0 1 0 -5 0a2.5 2.5 0 1 0 5 0 M18 17a2.5 2.5 0 1 0 -5 0a2.5 2.5 0 1 0 5 0"),
    Sort("M3 5H14 M3 11H11 M3 17H8 M18 5V20 M14 16L18 20L22 16"),
    Plus("M5 12H19 M12 5V19"),
    More("M12 5h0.01 M12 12h0.01 M12 19h0.01"),
    Queue("M3 5H21 M3 11H13 M3 17H11 M16 12L21 16L16 20Z"),
    Next("M4 5Q4 3 6 4L16 11Q17.5 12 16 13L6 20Q4 21 4 19Z M17.5 5Q17.5 3.5 19 3.5Q20.5 3.5 20.5 5V19Q20.5 20.5 19 20.5Q17.5 20.5 17.5 19Z", true),
    Previous("M20 5Q20 3 18 4L8 11Q6.5 12 8 13L18 20Q20 21 20 19Z M3.5 5Q3.5 3.5 5 3.5Q6.5 3.5 6.5 5V19Q6.5 20.5 5 20.5Q3.5 20.5 3.5 19Z", true),
    Play("M6 4.5Q6 2 8.3 3.4L20 10.5Q22.5 12 20 13.5L8.3 20.6Q6 22 6 19.5Z", true),
    Pause("M5 5Q5 3.5 6.5 3.5H9Q10.5 3.5 10.5 5V19Q10.5 20.5 9 20.5H6.5Q5 20.5 5 19Z M13.5 5Q13.5 3.5 15 3.5H17.5Q19 3.5 19 5V19Q19 20.5 17.5 20.5H15Q13.5 20.5 13.5 19Z", true),
    Down("M5 9L12 16L19 9"),
    Sequential("M17 2L20 5L17 8 M20 5H8Q3 5 3 10 M7 16L4 19L7 22 M4 19H16Q21 19 21 14"),
    One("M17 2L20 5L17 8 M20 5H8Q3 5 3 10 M7 16L4 19L7 22 M4 19H16Q21 19 21 14 M10 10L12.5 8.5V15"),
    Random("M3 6H5C11 6 13 18 18 18H21 M3 18H5Q8 18 10 15 M14 9Q16 6 18 6H21 M18 3L21 6L18 9 M18 15L21 18L18 21"),
    Playing("M4 10V14 M9.5 5V19 M15 8V16 M20 6V18");

    val image by lazy {
        val ink = SolidColor(Color.Black)
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(PathParser().parsePathString(data).toNodes(),
                fill = if (solid) ink else null, stroke = if (solid) null else ink,
                strokeLineWidth = if (name == "More") 3.4f else 2f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round).build()
    }
}

@Composable
internal fun PlayerButton(glyph: Glyph, label: String, size: Dp = 44.dp,
    iconSize: Dp = 22.dp, tint: Color = MaterialTheme.colorScheme.onSurface,
    fill: Color = Color.Transparent, enabled: Boolean = true, onClick: () -> Unit) {
    Box(Modifier.size(size).clip(CircleShape).background(fill)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(glyph.image, label, Modifier.size(iconSize),
            tint = if (enabled) tint else tint.copy(alpha = 0.32f))
    }
}
