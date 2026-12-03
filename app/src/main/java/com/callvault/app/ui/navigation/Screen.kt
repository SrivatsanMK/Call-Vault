package com.callvault.app.ui.navigation

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.graphics.vector.ImageVector
import com.callvault.app.R
import kotlinx.serialization.Serializable

/**
 * Type-safe navigation routes for Navigation Compose
 */
sealed interface Screen {
    @Serializable
    data object Splash : Screen

    @Serializable
    data object Onboarding : Screen

    @Serializable
    data class ConnectDrive(val fromOnboarding: Boolean = false) : Screen

    @Serializable
    data class SelectFolder(val fromOnboarding: Boolean = false) : Screen

    @Serializable
    data object Dashboard : Screen

    @Serializable
    data class History(val initialFilter: String? = null) : Screen

    @Serializable
    data object Settings : Screen

    @Serializable
    data object Troubleshooting : Screen

    @Serializable
    data object PipelineDiagnostics : Screen

    @Serializable
    data object CompatibilityReport : Screen

    @Serializable
    data object ComponentPreview : Screen
}

/**
 * Items displayed on the bottom navigation bar on main destinations
 */
enum class BottomNavItem(
    @StringRes val titleRes: Int,
    val title: String,
    val icon: ImageVector,
    val route: Screen
) {
    DASHBOARD(R.string.nav_dashboard, "Dashboard", Icons.Default.Home, Screen.Dashboard),
    HISTORY(R.string.nav_history, "History", Icons.Default.History, Screen.History()),
    SETTINGS(R.string.nav_settings, "Settings", Icons.Default.Settings, Screen.Settings);

    fun matchesRoute(currentRoute: String?): Boolean {
        if (currentRoute == null) return false
        val routeName = route::class.simpleName ?: return false
        val cleanRoute = currentRoute.substringBefore("?").substringBefore("/")
        return cleanRoute == route::class.qualifiedName ||
            cleanRoute == routeName ||
            cleanRoute.endsWith(".$routeName")
    }

    companion object {
        fun isBottomNavDestination(route: String?): Boolean =
            entries.any { it.matchesRoute(route) }
    }
}
