package dev.knotkt.deg26.shared.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun Deg26AvatarCircle(
    label: String,
    size: Dp = 36.dp,
    containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    modifier: Modifier = Modifier,
) {
    val display = label.trim().take(1).ifEmpty { "2" }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(containerColor),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = display,
            style = if (size >= 48.dp) {
                MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
            } else {
                MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
            },
            color = contentColor,
            maxLines = 1,
        )
    }
}

internal fun formatDeg26Time(epochMillis: Long): String {
    if (epochMillis <= 0L) return "刚刚"
    val totalMinutes = (epochMillis / 60_000L).coerceAtLeast(0L)
    val minuteOfDay = (totalMinutes % 1_440L).toInt()
    val hour = ((minuteOfDay / 60) + 8) % 24
    val minute = minuteOfDay % 60
    val hh = if (hour < 10) "0$hour" else "$hour"
    val mm = if (minute < 10) "0$minute" else "$minute"
    return "$hh:$mm"
}
