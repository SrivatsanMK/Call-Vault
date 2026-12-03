package com.callvault.app.ui.theme

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.callvault.app.R
import com.callvault.app.domain.model.BackupStatus

@Immutable
data class StatusStyle(
    val color: Color,
    val containerColor: Color,
    val onContainerColor: Color,
    val icon: ImageVector,
    val label: String,
    @StringRes val labelResId: Int,
    val isAnimated: Boolean = false
)

@Immutable
data class CallVaultStatusColors(
    val detected: StatusStyle,
    val waiting: StatusStyle,
    val uploading: StatusStyle,
    val completed: StatusStyle,
    val failed: StatusStyle,
    val retryPending: StatusStyle
) {
    fun styleFor(status: BackupStatus): StatusStyle {
        return when (status) {
            BackupStatus.DETECTED -> detected
            BackupStatus.WAITING -> waiting
            BackupStatus.UPLOADING -> uploading
            BackupStatus.COMPLETED -> completed
            BackupStatus.FAILED -> failed
            BackupStatus.RETRY_PENDING -> retryPending
        }
    }
}

val LightStatusColors = CallVaultStatusColors(
    detected = StatusStyle(
        color = Color(0xFF2979FF),
        containerColor = Color(0xFFE3F2FD),
        onContainerColor = Color(0xFF0D47A1),
        icon = Icons.Default.Search,
        label = "Detected",
        labelResId = R.string.status_detected
    ),
    waiting = StatusStyle(
        color = Color(0xFFFFB300),
        containerColor = Color(0xFFFFF8E1),
        onContainerColor = Color(0xFFE65100),
        icon = Icons.Default.HourglassTop,
        label = "Waiting",
        labelResId = R.string.status_waiting
    ),
    uploading = StatusStyle(
        color = Color(0xFF3D5AFE),
        containerColor = Color(0xFFEDE7F6),
        onContainerColor = Color(0xFF1A237E),
        icon = Icons.Default.CloudUpload,
        label = "Uploading",
        labelResId = R.string.status_uploading,
        isAnimated = true
    ),
    completed = StatusStyle(
        color = Color(0xFF00BFA5),
        containerColor = Color(0xFFE0F2F1),
        onContainerColor = Color(0xFF004D40),
        icon = Icons.Default.CheckCircle,
        label = "Completed",
        labelResId = R.string.status_completed
    ),
    failed = StatusStyle(
        color = Color(0xFFD32F2F),
        containerColor = Color(0xFFFFEBEE),
        onContainerColor = Color(0xFFB71C1C),
        icon = Icons.Default.Error,
        label = "Failed",
        labelResId = R.string.status_failed
    ),
    retryPending = StatusStyle(
        color = Color(0xFFFF8F00),
        containerColor = Color(0xFFFFF3E0),
        onContainerColor = Color(0xFFE65100),
        icon = Icons.Default.Refresh,
        label = "Retry Pending",
        labelResId = R.string.status_retry_pending
    )
)

val DarkStatusColors = CallVaultStatusColors(
    detected = StatusStyle(
        color = Color(0xFF82B1FF),
        containerColor = Color(0xFF1A2A44),
        onContainerColor = Color(0xFFD1E4FF),
        icon = Icons.Default.Search,
        label = "Detected",
        labelResId = R.string.status_detected
    ),
    waiting = StatusStyle(
        color = Color(0xFFFFD54F),
        containerColor = Color(0xFF3E2D0E),
        onContainerColor = Color(0xFFFFE082),
        icon = Icons.Default.HourglassTop,
        label = "Waiting",
        labelResId = R.string.status_waiting
    ),
    uploading = StatusStyle(
        color = Color(0xFF8C9EFF),
        containerColor = Color(0xFF1E2648),
        onContainerColor = Color(0xFFDEE1FF),
        icon = Icons.Default.CloudUpload,
        label = "Uploading",
        labelResId = R.string.status_uploading,
        isAnimated = true
    ),
    completed = StatusStyle(
        color = Color(0xFF64FFDA),
        containerColor = Color(0xFF0A332C),
        onContainerColor = Color(0xFFA7FCE8),
        icon = Icons.Default.CheckCircle,
        label = "Completed",
        labelResId = R.string.status_completed
    ),
    failed = StatusStyle(
        color = Color(0xFFFF8A80),
        containerColor = Color(0xFF401416),
        onContainerColor = Color(0xFFFFCDD2),
        icon = Icons.Default.Error,
        label = "Failed",
        labelResId = R.string.status_failed
    ),
    retryPending = StatusStyle(
        color = Color(0xFFFFB74D),
        containerColor = Color(0xFF42280E),
        onContainerColor = Color(0xFFFFE0B2),
        icon = Icons.Default.Refresh,
        label = "Retry Pending",
        labelResId = R.string.status_retry_pending
    )
)

val LocalStatusColors = staticCompositionLocalOf { LightStatusColors }
