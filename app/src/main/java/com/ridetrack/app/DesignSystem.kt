package com.ridetrack.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object RideTrackPalette {
    val background = Color(0xFF0A0B0E)
    val surface = Color(0xFF12141A)
    val card = Color(0xFF181B22)
    val elevated = Color(0xFF20242E)
    val active = Color(0xFF2A303D)
    val border = Color(0xFF252A36)
    val orange = Color(0xFFFF6B00)
    val orangeSoft = Color(0xFFFF8533)
    val amber = Color(0xFFFFB300)
    val green = Color(0xFF10B981)
    val red = Color(0xFFEF4444)
    val blue = Color(0xFF007AFF)
    val primaryText = Color(0xFFFFFFFF)
    val secondaryText = Color(0xFF9EACB9)
    val mutedText = Color(0xFF5F6C7D)
}

private val RideTrackColors: ColorScheme = darkColorScheme(
    primary = RideTrackPalette.orange,
    onPrimary = Color.White,
    secondary = RideTrackPalette.orangeSoft,
    background = RideTrackPalette.background,
    onBackground = RideTrackPalette.primaryText,
    surface = RideTrackPalette.surface,
    onSurface = RideTrackPalette.primaryText,
    surfaceVariant = RideTrackPalette.elevated,
    onSurfaceVariant = RideTrackPalette.secondaryText,
    error = RideTrackPalette.red
)

@Composable
fun RideTrackTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = RideTrackColors,
        typography = Typography(
            headlineLarge = androidx.compose.ui.text.TextStyle(
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.5).sp
            ),
            headlineMedium = androidx.compose.ui.text.TextStyle(
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold
            ),
            bodyLarge = androidx.compose.ui.text.TextStyle(fontSize = 14.sp),
            bodyMedium = androidx.compose.ui.text.TextStyle(fontSize = 13.sp),
            labelSmall = androidx.compose.ui.text.TextStyle(
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.5.sp
            )
        ),
        content = content
    )
}

@Composable
fun SurfaceCard(
    modifier: Modifier = Modifier,
    active: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            if (active) 2.dp else 1.dp,
            if (active) RideTrackPalette.orange else RideTrackPalette.border
        ),
        colors = CardDefaults.cardColors(
            containerColor = if (active) RideTrackPalette.active else RideTrackPalette.card
        ),
        content = content
    )
}

@Composable
fun Overline(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        color = RideTrackPalette.secondaryText,
        style = MaterialTheme.typography.labelSmall
    )
}

@Composable
fun MetricCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = RideTrackPalette.primaryText
) {
    SurfaceCard(modifier) {
        Column(Modifier.padding(14.dp)) {
            Overline(label)
            Spacer(Modifier.height(5.dp))
            Text(value, color = valueColor, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(52.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = RideTrackPalette.orange,
            contentColor = Color.White,
            disabledContainerColor = RideTrackPalette.elevated,
            disabledContentColor = RideTrackPalette.mutedText
        )
    ) {
        Text(text, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp)
    }
}

@Composable
fun TertiaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    danger: Boolean = false
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.height(48.dp),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, SolidColor(if (danger) RideTrackPalette.red else RideTrackPalette.border)),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = if (danger) RideTrackPalette.red else RideTrackPalette.primaryText
        )
    ) { Text(text, fontWeight = FontWeight.SemiBold) }
}

@Composable
fun ScreenHeader(
    title: String,
    onBack: (() -> Unit)? = null,
    action: (@Composable () -> Unit)? = null
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (onBack != null) {
            TertiaryButton("‹", onBack, modifier = Modifier)
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = RideTrackPalette.primaryText, style = MaterialTheme.typography.headlineLarge)
            Spacer(Modifier.height(2.dp))
            Text("RIDE TRACK", color = RideTrackPalette.orange, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.8.sp)
        }
        action?.invoke()
    }
}

@Composable
fun StatusPill(text: String, color: Color, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(100.dp),
        color = color.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f))
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = RoundedCornerShape(100.dp), color = color, modifier = Modifier.size(7.dp)) {}
            Spacer(Modifier.padding(horizontal = 3.dp))
            Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun EmptyState(text: String, modifier: Modifier = Modifier) {
    SurfaceCard(modifier.fillMaxWidth()) {
        Text(text, color = RideTrackPalette.secondaryText, modifier = Modifier.padding(18.dp))
    }
}