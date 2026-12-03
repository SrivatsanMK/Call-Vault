package com.callvault.app.ui.navigation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.callvault.app.ui.components.liquidGlassSurface
import com.callvault.app.ui.theme.CallVaultMotion
import com.callvault.app.ui.theme.CallVaultTheme
import com.callvault.app.ui.theme.LocalContentHazeState

/**
 * Floating Crystal Vault Liquid Glass Pill Bottom Bar:
 * - Detached capsule dock hovering over scrollable content with real-time Haze blur
 * - Elevated convex frosted active lens behind the selected tab
 * - Single-line crisp labels guaranteed even at 320dp width & 1.5x font scale
 */
@Composable
fun CvBottomBar(
    currentRoute: String?,
    onNavigateToItem: (BottomNavItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val style = CallVaultTheme.liquidGlass
    val contentHaze = LocalContentHazeState.current
    val isInspection = LocalInspectionMode.current

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color.Transparent, style.dockFadeBottom)
                )
            )
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .height(66.dp)
                .liquidGlassSurface(
                    shape = CircleShape,
                    hazeState = contentHaze,
                    isStrong = true,
                    shadowElevation = if (style.isDark) 18.dp else 14.dp,
                    borderWidth = 1.4.dp,
                    blurRadius = style.dockBlurRadius,
                    customBrush = style.dockBrush
                )
                .padding(5.dp)
                .selectableGroup()
        ) {
            BottomNavItem.entries.forEach { item ->
                val selected = item.matchesRoute(currentRoute)
                val label = stringResource(item.titleRes)

                val itemTint by animateColorAsState(
                    targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    animationSpec = tween(durationMillis = CallVaultMotion.DURATION_FAST),
                    label = "dock_item_tint"
                )

                val lensModifier = if (selected) {
                    Modifier
                        .then(
                            if (!isInspection) {
                                Modifier.shadow(
                                    elevation = 6.dp,
                                    shape = CircleShape,
                                    clip = false,
                                    ambientColor = style.dockActiveLensShadow,
                                    spotColor = style.dockActiveLensShadow
                                )
                            } else {
                                Modifier
                            }
                        )
                        .clip(CircleShape)
                        .background(style.dockActiveLensBrush)
                        .border(
                            width = 1.dp,
                            color = style.specularTopLeft.copy(alpha = if (style.isDark) 0.45f else 0.92f),
                            shape = CircleShape
                        )
                } else {
                    Modifier.clip(CircleShape)
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .then(lensModifier)
                        .selectable(
                            selected = selected,
                            role = Role.Tab,
                            onClick = { onNavigateToItem(item) }
                        )
                        .padding(horizontal = 4.dp)
                ) {
                    Icon(
                        imageVector = item.icon,
                        contentDescription = label,
                        tint = itemTint,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = label,
                        fontSize = 11.sp,
                        lineHeight = 13.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                        color = itemTint,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Adaptive Floating Liquid Glass Navigation Rail for foldables and tablet landscape / wide screen modes (width >= 600dp)
 */
@Composable
fun CvNavigationRail(
    currentRoute: String?,
    onNavigateToItem: (BottomNavItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val style = CallVaultTheme.liquidGlass
    val contentHaze = LocalContentHazeState.current

    Box(
        modifier = modifier
            .fillMaxHeight()
            .systemBarsPadding()
            .displayCutoutPadding()
            .padding(start = 12.dp, top = 16.dp, bottom = 16.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
            modifier = Modifier
                .fillMaxHeight()
                .width(84.dp)
                .liquidGlassSurface(
                    shape = CircleShape,
                    hazeState = contentHaze,
                    isStrong = true,
                    shadowElevation = if (style.isDark) 16.dp else 12.dp,
                    borderWidth = 1.3.dp,
                    blurRadius = style.dockBlurRadius,
                    customBrush = style.dockBrush
                )
                .verticalScroll(rememberScrollState())
                .padding(6.dp)
                .selectableGroup()
        ) {
            BottomNavItem.entries.forEach { item ->
                val selected = item.matchesRoute(currentRoute)
                val label = stringResource(item.titleRes)

                val itemTint by animateColorAsState(
                    targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    animationSpec = tween(durationMillis = CallVaultMotion.DURATION_FAST),
                    label = "rail_item_tint"
                )

                val pillModifier = if (selected) {
                    Modifier
                        .clip(CircleShape)
                        .background(style.dockActiveLensBrush)
                        .border(
                            BorderStroke(1.dp, style.specularTopLeft.copy(alpha = if (style.isDark) 0.45f else 0.90f)),
                            CircleShape
                        )
                } else {
                    Modifier.clip(CircleShape)
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 56.dp)
                        .then(pillModifier)
                        .selectable(
                            selected = selected,
                            role = Role.Tab,
                            onClick = { onNavigateToItem(item) }
                        )
                        .padding(horizontal = 4.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = item.icon,
                        contentDescription = label,
                        tint = itemTint,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = label,
                        fontSize = 11.sp,
                        lineHeight = 13.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                        color = itemTint,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
