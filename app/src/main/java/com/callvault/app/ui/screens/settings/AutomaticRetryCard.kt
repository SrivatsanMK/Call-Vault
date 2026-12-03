package com.callvault.app.ui.screens.settings

import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.callvault.app.R
import com.callvault.app.domain.model.RetryDelayUnit
import com.callvault.app.domain.model.RetryRowValidation
import com.callvault.app.domain.model.RetryScheduleConfig
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.ui.components.CvCard
import com.callvault.app.ui.components.SecondaryButton
import com.callvault.app.ui.components.SettingToggleRow
import com.callvault.app.ui.theme.CallVaultTheme
import com.callvault.app.ui.theme.cvFilterChipBorder
import com.callvault.app.ui.theme.cvOutlinedTextFieldColors
import kotlinx.coroutines.delay

private data class RetryScheduleRowDraft(
    val keyId: Int,
    val valueText: String,
    val unit: RetryDelayUnit
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AutomaticRetryCard(
    retryEnabled: Boolean,
    retryScheduleMinutes: List<Int>,
    onRetryEnabledChange: (Boolean) -> Unit,
    onRetryScheduleChange: (List<Int>) -> Unit,
    modifier: Modifier = Modifier,
    saveDebounceMs: Long = RetryScheduleConfig.SAVE_DEBOUNCE_MS,
    savedIndicatorDurationMs: Long = 2_000L
) {
    var nextKeyId by remember { mutableIntStateOf(1) }
    fun buildDrafts(minutes: List<Int>): List<RetryScheduleRowDraft> {
        val safeList = minutes.ifEmpty { RetryScheduleConfig.DEFAULT_SCHEDULE_MINUTES }
        return safeList.map { entryMinutes ->
            val (value, unit) = RetryScheduleConfig.fromMinutes(entryMinutes)
            RetryScheduleRowDraft(
                keyId = nextKeyId++,
                valueText = value.toString(),
                unit = unit
            )
        }
    }

    var rows by remember { mutableStateOf(buildDrafts(retryScheduleMinutes)) }
    var lastExternalSchedule by remember { mutableStateOf(retryScheduleMinutes) }
    var showSavedIndicator by remember { mutableStateOf(false) }

    val rowValidations = remember(rows) {
        rows.map { RetryScheduleConfig.parseRow(it.valueText, it.unit) }
    }
    val hasErrors = remember(rowValidations) {
        rowValidations.any { it is RetryRowValidation.Invalid }
    }
    val currentValidMinutes: List<Int>? = remember(rowValidations, hasErrors) {
        if (hasErrors) {
            null
        } else {
            rowValidations.filterIsInstance<RetryRowValidation.Valid>().map { it.totalMinutes }
        }
    }

    LaunchedEffect(retryScheduleMinutes) {
        if (retryScheduleMinutes != lastExternalSchedule) {
            lastExternalSchedule = retryScheduleMinutes
            if (currentValidMinutes != retryScheduleMinutes) {
                rows = buildDrafts(retryScheduleMinutes)
            }
        }
    }

    LaunchedEffect(currentValidMinutes) {
        val candidate = currentValidMinutes ?: return@LaunchedEffect
        if (candidate == retryScheduleMinutes) return@LaunchedEffect
        if (saveDebounceMs > 0L) {
            delay(saveDebounceMs)
        }
        onRetryScheduleChange(candidate)
        showSavedIndicator = true
    }

    LaunchedEffect(showSavedIndicator) {
        if (showSavedIndicator && savedIndicatorDurationMs > 0L) {
            delay(savedIndicatorDurationMs)
            showSavedIndicator = false
        }
    }

    val summaryMinutes = currentValidMinutes ?: retryScheduleMinutes
    val isLargeFontScale = LocalDensity.current.fontScale >= 1.5f

    CvCard(
        contentPadding = 0.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
            modifier = Modifier.padding(vertical = CallVaultTheme.spacing.default)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = CallVaultTheme.spacing.default)
            ) {
                Text(
                    text = stringResource(R.string.settings_auto_retry_card_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                AnimatedVisibility(
                    visible = showSavedIndicator,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            tint = CallVaultTheme.statusColors.completed.color,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = stringResource(R.string.settings_auto_retry_saved),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = CallVaultTheme.statusColors.completed.color
                        )
                    }
                }
            }

            SettingToggleRow(
                title = stringResource(R.string.settings_auto_retry_switch_title),
                description = stringResource(R.string.settings_auto_retry_switch_desc),
                checked = retryEnabled,
                onCheckedChange = onRetryEnabledChange,
                icon = Icons.Default.Replay
            )

            AnimatedVisibility(visible = retryEnabled) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = CallVaultTheme.spacing.default)
                ) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier.padding(vertical = CallVaultTheme.spacing.xs)
                    )

                    Text(
                        text = RetryScheduleConfig.formatTotalSummaryPhrase(summaryMinutes),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )

                    val presets = listOf(
                        stringResource(R.string.settings_auto_retry_preset_quick) to RetryScheduleConfig.QUICK_PRESET_MINUTES,
                        stringResource(R.string.settings_auto_retry_preset_balanced) to RetryScheduleConfig.BALANCED_PRESET_MINUTES,
                        stringResource(R.string.settings_auto_retry_preset_patient) to RetryScheduleConfig.PATIENT_PRESET_MINUTES
                    )

                    val glass = CallVaultTheme.liquidGlass
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
                        verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        presets.forEach { (label, presetMinutes) ->
                            val isSelected = currentValidMinutes == presetMinutes
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    rows = buildDrafts(presetMinutes)
                                },
                                shape = CircleShape,
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = if (isSelected) {
                                        glass.specularTopLeft.copy(alpha = if (glass.isDark) 0.45f else 0.92f)
                                    } else {
                                        glass.dividerColor
                                    }
                                ),
                                label = {
                                    Text(
                                        text = label,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = glass.glassWell,
                                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    selectedContainerColor = if (glass.isDark) {
                                        Color(0x528C9EFF)
                                    } else {
                                        Color(0xF0FFFFFF)
                                    },
                                    selectedLabelColor = MaterialTheme.colorScheme.primary
                                ),
                                modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                            )
                        }
                    }

                    rows.forEachIndexed { index, row ->
                        val validation = rowValidations[index]
                        key(row.keyId) {
                            RetryScheduleRowEditor(
                                attemptNumber = index + 1,
                                valueText = row.valueText,
                                unit = row.unit,
                                validation = validation,
                                canRemove = rows.size > RetryScheduleConfig.MIN_ENTRIES,
                                isLargeFontScale = isLargeFontScale,
                                onValueChange = { updatedText ->
                                    rows = rows.mapIndexed { idx, existing ->
                                        if (idx == index) existing.copy(valueText = updatedText) else existing
                                    }
                                },
                                onUnitChange = { updatedUnit ->
                                    rows = rows.mapIndexed { idx, existing ->
                                        if (idx == index) existing.copy(unit = updatedUnit) else existing
                                    }
                                },
                                onRemove = {
                                    if (rows.size > RetryScheduleConfig.MIN_ENTRIES) {
                                        rows = rows.filterIndexed { idx, _ -> idx != index }
                                    }
                                }
                            )
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                        verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        SecondaryButton(
                            text = stringResource(R.string.settings_auto_retry_add_button),
                            icon = Icons.Default.Add,
                            enabled = rows.size < RetryScheduleConfig.MAX_ENTRIES,
                            fullWidth = false,
                            onClick = {
                                if (rows.size < RetryScheduleConfig.MAX_ENTRIES) {
                                    val fallbackLast = (rowValidations.lastOrNull() as? RetryRowValidation.Valid)
                                        ?.totalMinutes
                                        ?: 60
                                    val suggestedMinutes = minOf(
                                        RetryScheduleConfig.MAX_DELAY_MINUTES,
                                        maxOf(1, fallbackLast * 2)
                                    )
                                    val (valNum, valUnit) = RetryScheduleConfig.fromMinutes(suggestedMinutes)
                                    rows = rows + RetryScheduleRowDraft(
                                        keyId = nextKeyId++,
                                        valueText = valNum.toString(),
                                        unit = valUnit
                                    )
                                }
                            }
                        )

                        TextButton(
                            onClick = {
                                rows = buildDrafts(RetryScheduleConfig.DEFAULT_SCHEDULE_MINUTES)
                            },
                            enabled = currentValidMinutes != RetryScheduleConfig.DEFAULT_SCHEDULE_MINUTES || hasErrors,
                            modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                        ) {
                            Text(
                                text = stringResource(R.string.settings_auto_retry_reset_button),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RetryScheduleRowEditor(
    attemptNumber: Int,
    valueText: String,
    unit: RetryDelayUnit,
    validation: RetryRowValidation,
    canRemove: Boolean,
    isLargeFontScale: Boolean,
    onValueChange: (String) -> Unit,
    onUnitChange: (RetryDelayUnit) -> Unit,
    onRemove: () -> Unit
) {
    val removeDesc = stringResource(R.string.settings_auto_retry_remove_cd, attemptNumber)
    val unitDesc = stringResource(R.string.settings_auto_retry_unit_cd, attemptNumber)
    var unitMenuExpanded by remember { mutableStateOf(false) }

    val unitLabel = when (unit) {
        RetryDelayUnit.MINUTES -> stringResource(R.string.settings_auto_retry_unit_minutes)
        RetryDelayUnit.HOURS -> stringResource(R.string.settings_auto_retry_unit_hours)
        RetryDelayUnit.DAYS -> stringResource(R.string.settings_auto_retry_unit_days)
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = CallVaultTheme.liquidGlass.glassWell,
        border = BorderStroke(
            width = 1.dp,
            color = if (validation is RetryRowValidation.Invalid) {
                MaterialTheme.colorScheme.error
            } else {
                CallVaultTheme.liquidGlass.dividerColor
            }
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
            modifier = Modifier
                .fillMaxWidth()
                .padding(CallVaultTheme.spacing.md)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.settings_auto_retry_row_label, attemptNumber),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onRemove,
                    enabled = canRemove,
                    modifier = Modifier
                        .size(CallVaultTheme.spacing.minTouchTarget)
                        .semantics { contentDescription = removeDesc }
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = null,
                        tint = if (canRemove) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                        }
                    )
                }
            }

            if (isLargeFontScale) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    RetryNumberField(
                        attemptNumber = attemptNumber,
                        valueText = valueText,
                        isError = validation is RetryRowValidation.Invalid,
                        onValueChange = onValueChange,
                        modifier = Modifier.fillMaxWidth()
                    )
                    RetryUnitSelector(
                        unitLabel = unitLabel,
                        unitDescription = unitDesc,
                        expanded = unitMenuExpanded,
                        onExpandedChange = { unitMenuExpanded = it },
                        onSelectUnit = onUnitChange,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    RetryNumberField(
                        attemptNumber = attemptNumber,
                        valueText = valueText,
                        isError = validation is RetryRowValidation.Invalid,
                        onValueChange = onValueChange,
                        modifier = Modifier.weight(0.85f)
                    )
                    RetryUnitSelector(
                        unitLabel = unitLabel,
                        unitDescription = unitDesc,
                        expanded = unitMenuExpanded,
                        onExpandedChange = { unitMenuExpanded = it },
                        onSelectUnit = onUnitChange,
                        modifier = Modifier.weight(1.15f)
                    )
                }
            }

            when (validation) {
                is RetryRowValidation.Invalid -> Text(
                    text = validation.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                is RetryRowValidation.Valid -> Text(
                    text = RetryScheduleConfig.formatRowExplanation(
                        attemptNumber = attemptNumber,
                        value = validation.numericValue,
                        unit = unit
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun RetryNumberField(
    attemptNumber: Int,
    valueText: String,
    isError: Boolean,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val labelDesc = "${stringResource(R.string.settings_auto_retry_row_label, attemptNumber)} ${stringResource(R.string.settings_auto_retry_wait_label)}"
    OutlinedTextField(
        value = valueText,
        onValueChange = onValueChange,
        label = {
            Text(
                text = stringResource(R.string.settings_auto_retry_wait_label),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        singleLine = true,
        isError = isError,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Number,
            imeAction = ImeAction.Next
        ),
        colors = cvOutlinedTextFieldColors(),
        modifier = modifier
            .defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
            .semantics { contentDescription = labelDesc }
    )
}

@Composable
private fun RetryUnitSelector(
    unitLabel: String,
    unitDescription: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelectUnit: (RetryDelayUnit) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = CallVaultTheme.liquidGlass.glassWell,
            border = BorderStroke(1.dp, CallVaultTheme.liquidGlass.dividerColor),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 56.dp)
                .clickable(role = Role.DropdownList) { onExpandedChange(true) }
                .semantics { contentDescription = unitDescription }
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 14.dp)
            ) {
                Text(
                    text = unitLabel,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Default.ArrowDropDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) }
        ) {
            val items = listOf(
                RetryDelayUnit.MINUTES to stringResource(R.string.settings_auto_retry_unit_minutes),
                RetryDelayUnit.HOURS to stringResource(R.string.settings_auto_retry_unit_hours),
                RetryDelayUnit.DAYS to stringResource(R.string.settings_auto_retry_unit_days)
            )
            items.forEach { (delayUnit, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        onExpandedChange(false)
                        onSelectUnit(delayUnit)
                    },
                    modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                )
            }
        }
    }
}

@Composable
private fun AutomaticRetryCardPreviewContent(enabled: Boolean = true) {
    AutomaticRetryCard(
        retryEnabled = enabled,
        retryScheduleMinutes = RetryScheduleConfig.DEFAULT_SCHEDULE_MINUTES,
        onRetryEnabledChange = {},
        onRetryScheduleChange = {},
        modifier = Modifier.padding(16.dp)
    )
}

@Preview(
    name = "Automatic Retry Card - Light 1.0x",
    widthDp = 360,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun AutomaticRetryCardLight1xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        AutomaticRetryCardPreviewContent()
    }
}

@Preview(
    name = "Automatic Retry Card - Light 2.0x",
    widthDp = 360,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun AutomaticRetryCardLight2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        AutomaticRetryCardPreviewContent()
    }
}

@Preview(
    name = "Automatic Retry Card - Dark 1.0x",
    widthDp = 360,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun AutomaticRetryCardDark1xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        AutomaticRetryCardPreviewContent()
    }
}

@Preview(
    name = "Automatic Retry Card - Dark 2.0x",
    widthDp = 360,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun AutomaticRetryCardDark2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        AutomaticRetryCardPreviewContent()
    }
}

@Preview(
    name = "Automatic Retry Card Off - Dark 2.0x",
    widthDp = 360,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun AutomaticRetryCardOffDark2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        AutomaticRetryCardPreviewContent(enabled = false)
    }
}
