package com.callvault.app.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.ui.theme.CallVaultTheme

/**
 * SettingToggleRow:
 * - Minimum 48dp touch target for accessibility
 * - Accessible toggleable row semantics
 * - Supports icon, title, description, and Switch control
 */
@Composable
fun SettingToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(
                horizontal = CallVaultTheme.spacing.default,
                vertical = CallVaultTheme.spacing.md
            )
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.50f),
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(CallVaultTheme.spacing.default))
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.50f)
            )

            if (!description.isNullOrBlank()) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.50f)
                )
            }
        }

        Spacer(modifier = Modifier.width(CallVaultTheme.spacing.md))

        CvSwitch(
            checked = checked,
            onCheckedChange = null, // Handled by row toggleable
            enabled = enabled
        )
    }
}

@Composable
private fun SettingToggleRowAllStatesPreviewContent() {
    Column(
        verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(CallVaultTheme.spacing.default)
    ) {
        CvCard(contentPadding = 0.dp) {
            Column {
                SettingToggleRow(
                    title = "Enabled On",
                    description = "Active toggle in checked state",
                    checked = true,
                    enabled = true,
                    icon = Icons.Default.Cloud,
                    onCheckedChange = {}
                )
                SettingToggleRow(
                    title = "Enabled Off",
                    description = "Active toggle in unchecked state",
                    checked = false,
                    enabled = true,
                    icon = Icons.Default.Cloud,
                    onCheckedChange = {}
                )
                SettingToggleRow(
                    title = "Disabled On",
                    description = "Unavailable toggle while checked",
                    checked = true,
                    enabled = false,
                    icon = Icons.Default.Cloud,
                    onCheckedChange = {}
                )
                SettingToggleRow(
                    title = "Disabled Off",
                    description = "Unavailable toggle while unchecked",
                    checked = false,
                    enabled = false,
                    icon = Icons.Default.Cloud,
                    onCheckedChange = {}
                )
            }
        }
    }
}

@Preview(
    name = "SettingToggleRow States - Light",
    widthDp = 360,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun SettingToggleRowLightPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        SettingToggleRowAllStatesPreviewContent()
    }
}

@Preview(
    name = "SettingToggleRow States - Dark",
    widthDp = 360,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun SettingToggleRowDarkPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        SettingToggleRowAllStatesPreviewContent()
    }
}
