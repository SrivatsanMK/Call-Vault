package com.callvault.app.ui.screens.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.callvault.app.R
import com.callvault.app.domain.model.BackupStatus
import com.callvault.app.ui.components.AnimatedCheckmark
import com.callvault.app.ui.components.CvCard
import com.callvault.app.ui.components.CvTopBar
import com.callvault.app.ui.components.EmptyState
import com.callvault.app.ui.components.ErrorBanner
import com.callvault.app.ui.components.LiquidGlassBackdrop
import com.callvault.app.ui.components.PermissionStepCard
import com.callvault.app.ui.components.PrimaryButton
import com.callvault.app.ui.components.PulsingUploadIcon
import com.callvault.app.ui.components.SecondaryButton
import com.callvault.app.ui.components.SectionHeader
import com.callvault.app.ui.components.SettingToggleRow
import com.callvault.app.ui.components.ShimmerPlaceholder
import com.callvault.app.ui.components.StatTile
import com.callvault.app.ui.components.StatusChip
import com.callvault.app.ui.theme.CallVaultShapes
import com.callvault.app.ui.theme.CallVaultTheme
import com.callvault.app.ui.theme.LocalBackdropHazeState
import com.callvault.app.ui.theme.withTabularFigures

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ComponentPreviewScreen(
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    var checkmarkKey by remember { mutableIntStateOf(0) }
    var toggleState1 by remember { mutableStateOf(true) }
    var toggleState2 by remember { mutableStateOf(false) }

    val backdropHaze = LocalBackdropHazeState.current
    Box(modifier = modifier.fillMaxSize()) {
        if (backdropHaze == null) {
            LiquidGlassBackdrop(modifier = Modifier.fillMaxSize())
        }
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                CvTopBar(
                    title = "Design System Gallery (Debug)",
                    onNavigateBack = onNavigateBack
                )
            },
            modifier = Modifier.fillMaxSize()
        ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = CallVaultTheme.spacing.default),
            verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.md)
        ) {
            item {
                Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xs))
                SectionHeader(title = "1. Status Chips (Colors Paired with Icon & Label)")
            }

            // Status Chips Showcase
            item {
                CvCard {
                    Column(verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm)) {
                        Text(
                            text = stringResource(
                                R.string.preview_status_chips_rule,
                                stringResource(R.string.app_name)
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xs))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            StatusChip(status = BackupStatus.DETECTED)
                            StatusChip(status = BackupStatus.WAITING)
                            StatusChip(status = BackupStatus.UPLOADING)
                            StatusChip(status = BackupStatus.COMPLETED)
                            StatusChip(status = BackupStatus.FAILED)
                            StatusChip(status = BackupStatus.RETRY_PENDING)
                        }
                    }
                }
            }

            item {
                SectionHeader(title = "2. Motion & Animations (Lottie-Free)")
            }

            // Canvas Checkmark & Pulse Upload
            item {
                CvCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceAround,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(8.dp)
                        ) {
                            AnimatedCheckmark(
                                key1 = checkmarkKey,
                                size = 56.dp
                            )
                            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xs))
                            Text(
                                text = "Success Check",
                                style = MaterialTheme.typography.labelMedium
                            )
                            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xs))
                            SecondaryButton(
                                text = "Replay",
                                onClick = { checkmarkKey++ },
                                fullWidth = false
                            )
                        }

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(8.dp)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(CircleShape)
                                    .background(CallVaultTheme.statusColors.uploading.containerColor)
                            ) {
                                PulsingUploadIcon(
                                    size = 28.dp,
                                    tint = CallVaultTheme.statusColors.uploading.color
                                )
                            }
                            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xs))
                            Text(
                                text = "Pulse Upload",
                                style = MaterialTheme.typography.labelMedium
                            )
                            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xs))
                            Text(
                                text = "Infinite subtle wave",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item {
                SectionHeader(title = "3. Buttons (Min 48dp Touch Targets & Full-Round)")
            }

            // Buttons
            item {
                CvCard {
                    Column(verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm)) {
                        PrimaryButton(
                            text = "Primary Button (Full Width)",
                            fullWidth = true,
                            onClick = {}
                        )
                        PrimaryButton(
                            text = "With Cloud Icon",
                            icon = Icons.Default.CloudUpload,
                            fullWidth = true,
                            onClick = {}
                        )
                        PrimaryButton(
                            text = "Loading State",
                            isLoading = true,
                            fullWidth = true,
                            onClick = {}
                        )
                        PrimaryButton(
                            text = "Disabled State",
                            enabled = false,
                            fullWidth = true,
                            onClick = {}
                        )
                        SecondaryButton(
                            text = "Secondary Outlined Button",
                            fullWidth = true,
                            onClick = {}
                        )
                    }
                }
            }

            item {
                SectionHeader(title = "4. Stat Tiles (Tabular Figures)")
            }

            // StatTiles
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.md)
                ) {
                    StatTile(
                        title = "Backed Up Audio",
                        value = "1,428",
                        subtitle = "Total Recordings",
                        icon = Icons.Default.CloudDone,
                        iconTint = CallVaultTheme.statusColors.completed.color,
                        iconBackground = CallVaultTheme.statusColors.completed.containerColor,
                        modifier = Modifier.weight(1f)
                    )

                    StatTile(
                        title = "Storage Used",
                        value = "3.64 GB",
                        subtitle = "In Vault Folder",
                        icon = Icons.Default.Security,
                        iconTint = MaterialTheme.colorScheme.primary,
                        iconBackground = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            item {
                SectionHeader(title = "5. PermissionStepCard")
            }

            // Permission cards (granted & pending)
            item {
                Column(verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm)) {
                    PermissionStepCard(
                        stepNumber = 1,
                        title = "Storage Access (Granted)",
                        description = "Direct read permission to /Recordings/Call directory.",
                        isGranted = true,
                        onGrantClick = {},
                        icon = Icons.Default.Folder
                    )

                    PermissionStepCard(
                        stepNumber = 2,
                        title = "Unrestricted Battery (Pending)",
                        description = "Prevent aggressive OEM battery killer background shutdowns.",
                        isGranted = false,
                        onGrantClick = {},
                        icon = Icons.Default.Sync,
                        buttonText = "Grant Exemption"
                    )
                }
            }

            item {
                SectionHeader(title = "6. SettingToggleRow")
            }

            // Setting toggle rows
            item {
                CvCard(contentPadding = 0.dp) {
                    Column {
                        SettingToggleRow(
                            title = "Wi-Fi Only Sync",
                            description = "Only upload recordings when connected to Wi-Fi",
                            checked = toggleState1,
                            onCheckedChange = { toggleState1 = it }
                        )
                        SettingToggleRow(
                            title = "High-Quality Audio",
                            description = "Preserve raw uncompressed PCM/WAV files",
                            checked = toggleState2,
                            onCheckedChange = { toggleState2 = it }
                        )
                        SettingToggleRow(
                            title = "Disabled On",
                            description = "Unavailable active option",
                            checked = true,
                            enabled = false,
                            onCheckedChange = {}
                        )
                        SettingToggleRow(
                            title = "Disabled Off",
                            description = "Unavailable inactive option",
                            checked = false,
                            enabled = false,
                            onCheckedChange = {}
                        )
                    }
                }
            }

            item {
                SectionHeader(title = "7. ErrorBanner")
            }

            // Error banner
            item {
                ErrorBanner(
                    title = "Upload Failed",
                    message = "Could not connect to Google Drive API. Network timeout occurred.",
                    onRetry = {},
                    onDismiss = {}
                )
            }

            item {
                SectionHeader(title = "8. ShimmerPlaceholder Loading")
            }

            // Shimmer Loading Skeleton
            item {
                CvCard {
                    Column(verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm)) {
                        ShimmerPlaceholder(
                            modifier = Modifier
                                .fillMaxWidth(0.5f)
                                .height(20.dp)
                        )
                        ShimmerPlaceholder(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(14.dp)
                        )
                        ShimmerPlaceholder(
                            modifier = Modifier
                                .fillMaxWidth(0.8f)
                                .height(14.dp)
                        )
                    }
                }
            }

            item {
                SectionHeader(title = "9. EmptyState")
            }

            // Empty state
            item {
                CvCard {
                    EmptyState(
                        title = "No Recordings Found",
                        body = "Your phone has not saved any call recordings in the selected folder yet.",
                        ctaText = "Select Different Folder",
                        onCtaClick = {}
                    )
                }
            }

            item {
                Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xxl))
            }
        }
        }
    }
}

// Helper to support key replay on AnimatedCheckmark
@Composable
private fun AnimatedCheckmark(
    key1: Any?,
    size: androidx.compose.ui.unit.Dp
) {
    androidx.compose.runtime.key(key1) {
        AnimatedCheckmark(size = size)
    }
}
