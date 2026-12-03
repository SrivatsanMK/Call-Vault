package com.callvault.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.callvault.app.domain.model.BackupStatus
import com.callvault.app.ui.theme.CallVaultTheme

/**
 * StatusChip:
 * - CRITICAL DESIGN RULE: Status colors must always be paired with an icon and label (never color alone)
 * - Detected: blue / search
 * - Waiting: amber / hourglass
 * - Uploading: blue / cloud-upload (animated pulse)
 * - Completed: teal / check-circle
 * - Failed: red / error
 * - Retry Pending: amber / refresh
 * - Full-round frosted Liquid Glass capsule
 */
@Composable
fun StatusChip(
    status: BackupStatus,
    modifier: Modifier = Modifier,
    customLabel: String? = null,
    onClick: (() -> Unit)? = null
) {
    val style = CallVaultTheme.statusColors.styleFor(status)
    val glass = CallVaultTheme.liquidGlass
    val label = customLabel ?: stringResource(style.labelResId)

    val baseModifier = if (onClick != null) {
        modifier
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
    } else {
        modifier.clip(CircleShape)
    }

    val chipFillAlpha = if (glass.isDark) 0.78f else 0.82f

    Box(
        modifier = baseModifier
            .background(style.containerColor.copy(alpha = chipFillAlpha))
            .drawWithContent {
                drawContent()
                drawLine(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.White.copy(alpha = if (glass.isDark) 0.24f else 0.72f),
                            Color.Transparent
                        )
                    ),
                    start = Offset(size.width * 0.14f, 1.dp.toPx()),
                    end = Offset(size.width * 0.86f, 1.dp.toPx()),
                    strokeWidth = 0.8.dp.toPx()
                )
            }
            .border(width = 1.dp, color = style.color.copy(alpha = 0.42f), shape = CircleShape)
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .semantics(mergeDescendants = true) {}
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (style.isAnimated) {
                PulsingUploadIcon(
                    icon = style.icon,
                    tint = style.color,
                    size = 14.dp,
                    contentDescription = null
                )
            } else {
                Icon(
                    imageVector = style.icon,
                    contentDescription = null,
                    tint = style.color,
                    modifier = Modifier.size(14.dp)
                )
            }

            Spacer(modifier = Modifier.width(6.dp))

            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = style.onContainerColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
