package org.wulingcluster.hub.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 只用于基座界面。投屏和预览的明暗由各自的车辆或样例数据决定。 */
@Immutable
internal class BizPalette(val isDark: Boolean) {
    val Bg = if (isDark) Color(0xFF0E1117) else Color(0xFFF3F6F9)
    val Rail = if (isDark) Color(0xFF131820) else Color(0xFFE8EFF4)
    val Card = if (isDark) Color(0xFF171D27) else Color.White
    val CardSub = if (isDark) Color(0xFF1D2532) else Color(0xFFEBF0F5)
    val Border = if (isDark) Color(0xFF273142) else Color(0xFFCBD6DF)
    val TextPrimary = if (isDark) Color(0xFFEEF2F7) else Color(0xFF162433)
    val TextSecondary = if (isDark) Color(0xFFADBBCD) else Color(0xFF46596B)
    val Accent = if (isDark) Color(0xFF71E1CC) else Color(0xFF006455)
    val OnAccent = if (isDark) Color(0xFF092725) else Color.White
    val Selected = if (isDark) Color(0xFF1D403F) else Color(0xFFCEF1E9)
    val AccentSoft = Accent.copy(alpha = .12f)
    val Ok = if (isDark) Color(0xFF66D8A9) else Color(0xFF00603D)
    val Warn = if (isDark) Color(0xFFFFBE62) else Color(0xFF844500)
    val Danger = if (isDark) Color(0xFFFF908A) else Color(0xFFA5242E)
    val Info = if (isDark) Color(0xFF8ABDFF) else Color(0xFF1556A0)
    val OkSoft = Ok.copy(alpha = .10f)
    val WarnSoft = Warn.copy(alpha = .10f)
    val DangerSoft = Danger.copy(alpha = .10f)

    val scheme = (if (isDark) darkColorScheme() else lightColorScheme()).copy(
        primary = Accent, onPrimary = OnAccent, primaryContainer = Selected, onPrimaryContainer = Accent,
        secondary = Accent, onSecondary = OnAccent, secondaryContainer = Selected, onSecondaryContainer = Accent,
        background = Bg, onBackground = TextPrimary,
        surface = Card, onSurface = TextPrimary, surfaceTint = Accent,
        surfaceVariant = CardSub, onSurfaceVariant = TextSecondary,
        surfaceContainerLowest = Bg, surfaceContainerLow = Rail, surfaceContainer = Card,
        surfaceContainerHigh = Card, surfaceContainerHighest = CardSub,
        outline = TextSecondary, outlineVariant = Border,
        error = Danger, onError = OnAccent,
    )
}

private val dayPalette = BizPalette(isDark = false)
private val nightPalette = BizPalette(isDark = true)
internal fun bizPalette(dark: Boolean) = if (dark) nightPalette else dayPalette
private val LocalBizPalette = staticCompositionLocalOf { nightPalette }
internal val BizColors: BizPalette
    @Composable @ReadOnlyComposable get() = LocalBizPalette.current

@Composable
internal fun BusinessClusterTheme(dark: Boolean, content: @Composable () -> Unit) {
    val palette = bizPalette(dark)
    CompositionLocalProvider(LocalBizPalette provides palette, LocalContentColor provides palette.TextPrimary) {
        MaterialTheme(colorScheme = palette.scheme, content = content)
    }
}

@Composable
fun BizCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier,
        color = BizColors.Card,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, BizColors.Border),
        content = content,
    )
}

@Composable
fun BizPill(
    text: String,
    fg: Color = BizColors.TextSecondary,
    bg: Color = BizColors.CardSub,
    border: Color = BizColors.Border,
) {
    Surface(
        color = bg,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, border),
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 4.dp),
        )
    }
}

@Composable
fun BizPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = BizColors.Accent,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = BizColors.OnAccent,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(text = text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun BizOutlineButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, if (active) BizColors.Accent else BizColors.Border),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (active) BizColors.AccentSoft else Color.Transparent,
            contentColor = if (active) BizColors.Accent else BizColors.TextSecondary,
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
    ) {
        Text(text = text, fontSize = 13.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
    }
}
