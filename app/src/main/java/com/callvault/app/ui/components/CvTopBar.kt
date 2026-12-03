package com.callvault.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.callvault.app.R
import com.callvault.app.ui.theme.CallVaultTheme
import com.callvault.app.ui.theme.LocalBackdropHazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

/**
 * CallVault Top Bar:
 * - Translucent Crystal Vault frosted header with subtle bottom hairline divider
 * - Floating circular glass droplet back button & action slots
 * - Minimum 48dp touch targets for accessibility
 * - Clear contrast and semantics
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CvTopBar(
    title: String,
    modifier: Modifier = Modifier,
    onNavigateBack: (() -> Unit)? = null,
    navigationIconDescription: String = stringResource(R.string.nav_back),
    actions: @Composable RowScope.() -> Unit = {},
    colors: TopAppBarColors = TopAppBarDefaults.topAppBarColors(
        containerColor = Color.Transparent,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
        actionIconContentColor = MaterialTheme.colorScheme.onSurface
    )
) {
    val style = CallVaultTheme.liquidGlass
    val hazeState = LocalBackdropHazeState.current
    val isInspection = LocalInspectionMode.current

    val glassHeaderModifier = modifier
        .fillMaxWidth()
        .then(
            if (hazeState != null && !isInspection) {
                Modifier.hazeEffect(
                    state = hazeState,
                    style = HazeStyle(
                        backgroundColor = Color.Transparent,
                        tint = HazeTint(style.hazeTintColor),
                        blurRadius = 22.dp,
                        noiseFactor = 0.02f
                    )
                )
            } else {
                Modifier
            }
        )
        .background(style.topBarBrush)

    Column(modifier = glassHeaderModifier) {
        CenterAlignedTopAppBar(
            title = {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            navigationIcon = {
                if (onNavigateBack != null) {
                    LiquidGlassIconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.semantics { contentDescription = navigationIconDescription }
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            },
            actions = actions,
            colors = colors
        )
        HorizontalDivider(thickness = 1.dp, color = style.dividerColor)
    }
}
