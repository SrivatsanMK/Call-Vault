package com.callvault.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.callvault.app.R
import com.callvault.app.ui.theme.CallVaultShapes
import com.callvault.app.ui.theme.CallVaultTheme

/**
 * CallVault Error Banner:
 * - High contrast error styling with translucent Liquid Glass sheen
 * - Paired icon and descriptive message
 * - Optional collapsible technical Details section (collapsed by default)
 * - Optional extra action/detail content (e.g. app package & SHA-1 copy rows)
 * - Optional retry action or dismiss button
 * - LiveRegion accessibility semantics for TalkBack
 */
@Composable
fun ErrorBanner(
    message: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    details: String? = null,
    extraContent: (@Composable ColumnScope.() -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
    retryLabel: String = stringResource(R.string.action_retry),
    onDismiss: (() -> Unit)? = null
) {
    val errorStyle = CallVaultTheme.statusColors.failed
    val glass = CallVaultTheme.liquidGlass
    var detailsExpanded by rememberSaveable(details) { mutableStateOf(false) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlassSurface(
                shape = RoundedCornerShape(20.dp),
                shadowElevation = if (glass.isDark) 10.dp else 6.dp,
                borderWidth = 1.dp,
                customBrush = Brush.linearGradient(
                    colors = listOf(
                        errorStyle.containerColor.copy(alpha = if (glass.isDark) 0.78f else 0.86f),
                        errorStyle.containerColor.copy(alpha = if (glass.isDark) 0.62f else 0.70f)
                    )
                ),
                customBorder = BorderStroke(1.dp, errorStyle.color.copy(alpha = 0.48f))
            )
            .padding(CallVaultTheme.spacing.md)
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                imageVector = Icons.Default.ErrorOutline,
                contentDescription = stringResource(R.string.status_error),
                tint = errorStyle.color,
                modifier = Modifier
                    .size(24.dp)
                    .padding(top = 2.dp)
            )

            Spacer(modifier = Modifier.width(CallVaultTheme.spacing.md))

            Column(modifier = Modifier.weight(1f)) {
                if (!title.isNullOrBlank()) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = errorStyle.onContainerColor
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                }

                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = errorStyle.onContainerColor
                )

                if (extraContent != null) {
                    Spacer(modifier = Modifier.height(CallVaultTheme.spacing.sm))
                    extraContent()
                }

                if (!details.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xs))
                    val stateText = stringResource(
                        if (detailsExpanded) R.string.state_expanded else R.string.state_collapsed
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                            .clickable(role = Role.Button) { detailsExpanded = !detailsExpanded }
                            .semantics { stateDescription = stateText }
                            .padding(horizontal = 4.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.error_details_label),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = errorStyle.onContainerColor,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = if (detailsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = errorStyle.onContainerColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    AnimatedVisibility(
                        visible = detailsExpanded,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        Text(
                            text = details,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = errorStyle.onContainerColor.copy(alpha = 0.9f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.5f))
                                .padding(CallVaultTheme.spacing.sm)
                        )
                    }
                }

                if (onRetry != null) {
                    Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xs))
                    TextButton(
                        onClick = onRetry,
                        modifier = Modifier
                            .align(Alignment.End)
                            .defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                    ) {
                        Text(
                            text = retryLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = errorStyle.color
                        )
                    }
                }
            }

            if (onDismiss != null) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.action_dismiss_error),
                        tint = errorStyle.onContainerColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
