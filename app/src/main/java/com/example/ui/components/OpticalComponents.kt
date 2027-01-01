package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Hd
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.SurroundSound
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.disc.DiscType
import com.example.ui.theme.LaserCyan
import com.example.ui.theme.ReferenceAmber
import com.example.ui.theme.SpectralEmerald
import com.example.ui.theme.SpectralViolet

fun discTypeIcon(type: DiscType): ImageVector = when (type) {
    DiscType.BLU_RAY -> Icons.Filled.Hd
    DiscType.DVD_VIDEO -> Icons.Filled.Movie
    DiscType.DVD_AUDIO -> Icons.Filled.HighQuality
    DiscType.VCD, DiscType.SVCD -> Icons.Filled.Album
    DiscType.AUDIO_CD -> Icons.Filled.MusicNote
    DiscType.SACD -> Icons.Filled.SurroundSound
    DiscType.DATA_DISC -> Icons.Filled.FolderZip
    else -> Icons.Filled.Album
}

@Composable
fun discTypeAccent(type: DiscType): Color = when (type) {
    DiscType.BLU_RAY -> LaserCyan
    DiscType.DVD_VIDEO -> ReferenceAmber
    DiscType.DVD_AUDIO -> ReferenceAmber
    DiscType.VCD, DiscType.SVCD -> SpectralViolet
    DiscType.AUDIO_CD -> SpectralEmerald
    DiscType.SACD -> SpectralEmerald
    else -> MaterialTheme.colorScheme.primary
}

@Composable
fun DiscFormatBadge(
    discType: DiscType,
    modifier: Modifier = Modifier
) {
    val accent = discTypeAccent(discType)
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(6.dp),
        color = accent.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
    ) {
        Text(
            text = discType.shortLabel,
            style = MaterialTheme.typography.labelMedium,
            color = accent,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun OpticalDiscVisual(
    isSpinning: Boolean,
    accentColor: Color = LaserCyan,
    size: Dp = 200.dp,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "disc_spin")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 7000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "disc_angle"
    )
    val effectiveAngle = if (isSpinning) angle else 0f
    val centerBg = MaterialTheme.colorScheme.background

    Canvas(modifier = modifier.size(size)) {
        val radius = this.size.minDimension / 2f
        val center = Offset(this.size.width / 2f, this.size.height / 2f)

        rotate(degrees = effectiveAngle, pivot = center) {
            // Outer polycarbonate disc sheen
            drawCircle(
                brush = Brush.sweepGradient(
                    colors = listOf(
                        Color(0xFF1A2636),
                        accentColor.copy(alpha = 0.55f),
                        Color(0xFF28374E),
                        ReferenceAmber.copy(alpha = 0.35f),
                        Color(0xFF1A2636),
                        SpectralViolet.copy(alpha = 0.42f),
                        Color(0xFF1A2636)
                    ),
                    center = center
                ),
                radius = radius,
                center = center
            )

            // Concentric optical groove rings
            for (i in 1..6) {
                val r = radius * (0.36f + i * 0.095f)
                drawCircle(
                    color = Color.White.copy(alpha = if (i % 2 == 0) 0.12f else 0.06f),
                    radius = r,
                    center = center,
                    style = Stroke(width = 1.5f)
                )
            }

            // Inner metallic clamping ring
            drawCircle(
                color = Color(0xFF0E1522),
                radius = radius * 0.30f,
                center = center
            )
            drawCircle(
                color = accentColor.copy(alpha = 0.55f),
                radius = radius * 0.28f,
                center = center,
                style = Stroke(width = 3f, cap = StrokeCap.Round)
            )
            // Spindle hole
            drawCircle(
                color = centerBg,
                radius = radius * 0.13f,
                center = center
            )
        }
    }
}

@Composable
fun NoticeBanner(
    text: String,
    isWarning: Boolean = false,
    modifier: Modifier = Modifier
) {
    val tint = if (isWarning) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
    val container = if (isWarning) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
    else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = container,
        border = BorderStroke(1.dp, tint.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = if (isWarning) Icons.Filled.Warning else Icons.Filled.Info,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(18.dp).padding(top = 1.dp)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
fun SectionHeader(
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        trailing?.invoke()
    }
}

@Composable
fun EmptyStateView(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(30.dp)
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(300.dp)
        )
    }
}
