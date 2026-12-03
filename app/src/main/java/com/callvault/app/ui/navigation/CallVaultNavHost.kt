package com.callvault.app.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.ui.components.LiquidGlassBackdrop
import com.callvault.app.ui.screens.connectdrive.ConnectDriveScreen
import com.callvault.app.ui.screens.dashboard.DashboardScreen
import com.callvault.app.ui.screens.history.HistoryScreen
import com.callvault.app.ui.screens.history.HistoryViewModel
import com.callvault.app.ui.screens.onboarding.OnboardingScreen
import com.callvault.app.ui.screens.preview.ComponentPreviewScreen
import com.callvault.app.ui.screens.report.CompatibilityReportScreen
import com.callvault.app.ui.screens.selectfolder.SelectFolderScreen
import com.callvault.app.ui.screens.settings.SettingsScreen
import com.callvault.app.ui.screens.splash.SplashScreen
import com.callvault.app.ui.screens.troubleshooting.PipelineDiagnosticsScreen
import com.callvault.app.ui.screens.troubleshooting.TroubleshootingScreen
import com.callvault.app.ui.theme.CallVaultMotion
import com.callvault.app.ui.theme.LocalBackdropHazeState
import com.callvault.app.ui.theme.LocalContentHazeState
import com.callvault.app.ui.theme.LocalLiquidGlassBottomPadding
import com.callvault.app.util.NotificationHelper
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

@Composable
fun CallVaultAppNavigation(
    modifier: Modifier = Modifier,
    pendingNotificationDestination: String? = null,
    onNotificationDestinationConsumed: () -> Unit = {}
) {
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    val isPastSetupFlow = currentRoute != null &&
        !currentRoute.contains("Splash") &&
        !currentRoute.contains("Onboarding") &&
        !currentRoute.contains("ConnectDrive") &&
        !currentRoute.contains("SelectFolder")

    LaunchedEffect(pendingNotificationDestination, currentRoute) {
        val dest = pendingNotificationDestination ?: return@LaunchedEffect
        if (!isPastSetupFlow) {
            val alreadyAtTargetDuringSetup =
                (dest == NotificationHelper.DEST_CONNECT_DRIVE && currentRoute.orEmpty().contains("ConnectDrive")) ||
                    (dest == NotificationHelper.DEST_FOLDER_SELECT && currentRoute.orEmpty().contains("SelectFolder"))
            if (alreadyAtTargetDuringSetup) {
                onNotificationDestinationConsumed()
            }
            return@LaunchedEffect
        }

        when (dest) {
            NotificationHelper.DEST_PIPELINE_DIAGNOSTICS -> {
                if (!currentRoute.orEmpty().contains("PipelineDiagnostics")) {
                    if (!currentRoute.orEmpty().contains("Troubleshooting")) {
                        navController.navigate(Screen.Troubleshooting) {
                            launchSingleTop = true
                        }
                    }
                    navController.navigate(Screen.PipelineDiagnostics) {
                        launchSingleTop = true
                    }
                }
            }
            NotificationHelper.DEST_HISTORY -> {
                navigateToHistory(navController, filterName = null)
            }
            NotificationHelper.DEST_HISTORY_FAILED -> {
                navigateToHistory(navController, filterName = UploadStatus.FAILED.name)
            }
            NotificationHelper.DEST_CONNECT_DRIVE -> {
                navController.navigate(Screen.ConnectDrive(fromOnboarding = false)) {
                    launchSingleTop = true
                }
            }
            NotificationHelper.DEST_FOLDER_SELECT -> {
                navController.navigate(Screen.SelectFolder(fromOnboarding = false)) {
                    launchSingleTop = true
                }
            }
            NotificationHelper.DEST_DASHBOARD -> {
                navController.navigate(Screen.Dashboard) {
                    popUpTo(navController.graph.findStartDestination().id) {
                        saveState = false
                    }
                    launchSingleTop = true
                }
            }
        }
        onNotificationDestinationConsumed()
    }

    val shouldShowBottomBar = BottomNavItem.isBottomNavDestination(currentRoute)

    val onNavigateToItem: (BottomNavItem) -> Unit = { item ->
        navController.navigate(item.route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    val backdropHazeState = rememberHazeState()
    val contentHazeState = rememberHazeState()

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isWideScreen = maxWidth >= 600.dp

        LiquidGlassBackdrop(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(state = backdropHazeState)
        )

        CompositionLocalProvider(
            LocalBackdropHazeState provides backdropHazeState,
            LocalContentHazeState provides contentHazeState
        ) {
            if (isWideScreen) {
                // Adaptive wide layout for tablets and foldables: Floating NavigationRail + centered max 600dp content
                Row(modifier = Modifier.fillMaxSize()) {
                    AnimatedVisibility(
                        visible = shouldShowBottomBar,
                        enter = slideInHorizontally(initialOffsetX = { -it }) + fadeIn(),
                        exit = slideOutHorizontally(targetOffsetX = { -it }) + fadeOut()
                    ) {
                        CvNavigationRail(
                            currentRoute = currentRoute,
                            onNavigateToItem = onNavigateToItem
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .weight(1f)
                            .hazeSource(state = contentHazeState),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        NavHost(
                            navController = navController,
                            startDestination = Screen.Splash,
                            enterTransition = { CallVaultMotion.sharedAxisXIn(isForward = true) },
                            exitTransition = { CallVaultMotion.sharedAxisXOut(isForward = true) },
                            popEnterTransition = { CallVaultMotion.sharedAxisXIn(isForward = false) },
                            popExitTransition = { CallVaultMotion.sharedAxisXOut(isForward = false) },
                            modifier = Modifier
                                .widthIn(max = 600.dp)
                                .fillMaxHeight()
                        ) {
                            callVaultNavGraph(navController = navController)
                        }
                    }
                }
            } else {
                // Standard portrait layout for mobile phones: Floating Glass Dock + edge-to-edge scrolling underneath
                Scaffold(
                    containerColor = Color.Transparent,
                    bottomBar = {
                        AnimatedVisibility(
                            visible = shouldShowBottomBar,
                            enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                            exit = slideOutVertically(targetOffsetY = { it }) + fadeOut()
                        ) {
                            CvBottomBar(
                                currentRoute = currentRoute,
                                onNavigateToItem = onNavigateToItem
                            )
                        }
                    },
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    modifier = Modifier.fillMaxSize()
                ) { innerPadding ->
                    CompositionLocalProvider(
                        LocalLiquidGlassBottomPadding provides innerPadding.calculateBottomPadding()
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .hazeSource(state = contentHazeState)
                        ) {
                            NavHost(
                                navController = navController,
                                startDestination = Screen.Splash,
                                enterTransition = { CallVaultMotion.sharedAxisXIn(isForward = true) },
                                exitTransition = { CallVaultMotion.sharedAxisXOut(isForward = true) },
                                popEnterTransition = { CallVaultMotion.sharedAxisXIn(isForward = false) },
                                popExitTransition = { CallVaultMotion.sharedAxisXOut(isForward = false) },
                                modifier = Modifier.fillMaxSize()
                            ) {
                                callVaultNavGraph(navController = navController)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun NavGraphBuilder.callVaultNavGraph(
    navController: NavHostController
) {
    composable<Screen.Splash> {
        SplashScreen(
            onNavigate = { destination ->
                navController.navigate(destination) {
                    popUpTo(Screen.Splash) { inclusive = true }
                }
            }
        )
    }

    composable<Screen.Onboarding> {
        OnboardingScreen(
            onFinishOnboarding = {
                navController.navigate(Screen.ConnectDrive(fromOnboarding = true)) {
                    launchSingleTop = true
                }
            }
        )
    }

    composable<Screen.ConnectDrive> { backStackEntry ->
        val route = backStackEntry.toRoute<Screen.ConnectDrive>()
        ConnectDriveScreen(
            onConnected = {
                if (route.fromOnboarding) {
                    navController.navigate(Screen.SelectFolder(fromOnboarding = true)) {
                        launchSingleTop = true
                    }
                } else {
                    navController.popBackStack()
                }
            },
            onSkip = {
                if (route.fromOnboarding) {
                    navController.navigate(Screen.SelectFolder(fromOnboarding = true)) {
                        launchSingleTop = true
                    }
                } else {
                    navController.popBackStack()
                }
            },
            onNavigateBack = {
                navController.popBackStack()
            }
        )
    }

    composable<Screen.SelectFolder> { backStackEntry ->
        val route = backStackEntry.toRoute<Screen.SelectFolder>()
        SelectFolderScreen(
            onFolderSelected = {
                if (route.fromOnboarding) {
                    navigateToRootDashboard(navController)
                } else {
                    navController.popBackStack()
                }
            },
            onNavigateBack = {
                navController.popBackStack()
            },
            onSkipToDashboard = if (route.fromOnboarding) {
                { navigateToRootDashboard(navController) }
            } else {
                null
            }
        )
    }

    composable<Screen.Dashboard> {
        DashboardScreen(
            onNavigateToHistoryFiltered = { status ->
                navigateToHistory(navController, filterName = status?.name)
            },
            onNavigateToPreview = {
                navController.navigate(Screen.ComponentPreview)
            },
            onNavigateToSettings = {
                navController.navigate(Screen.Settings)
            },
            onNavigateToFolderSelect = {
                navController.navigate(Screen.SelectFolder(fromOnboarding = false)) {
                    launchSingleTop = true
                }
            },
            onNavigateToConnectDrive = {
                navController.navigate(Screen.ConnectDrive(fromOnboarding = false)) {
                    launchSingleTop = true
                }
            },
            onNavigateToTroubleshooting = {
                navController.navigate(Screen.Troubleshooting)
            },
            onNavigateToPipelineDiagnostics = {
                navController.navigate(Screen.Troubleshooting) {
                    launchSingleTop = true
                }
                navController.navigate(Screen.PipelineDiagnostics) {
                    launchSingleTop = true
                }
            }
        )
    }

    composable<Screen.History> { backStackEntry ->
        val historyRoute = backStackEntry.toRoute<Screen.History>()
        val historyFilter = historyRoute.initialFilter?.let { raw ->
            HistoryViewModel.resolveInitialFilter(rawName = raw)
        }

        HistoryScreen(
            initialHistoryFilter = historyFilter
        )
    }

    composable<Screen.Settings> {
        SettingsScreen(
            onNavigateToTroubleshooting = {
                navController.navigate(Screen.Troubleshooting)
            },
            onNavigateToConnectDrive = {
                navController.navigate(Screen.ConnectDrive(fromOnboarding = false)) {
                    launchSingleTop = true
                }
            },
            onNavigateToFolderSelect = {
                navController.navigate(Screen.SelectFolder(fromOnboarding = false)) {
                    launchSingleTop = true
                }
            },
            onNavigateToCompatibilityReport = {
                navController.navigate(Screen.CompatibilityReport)
            }
        )
    }

    composable<Screen.Troubleshooting> {
        TroubleshootingScreen(
            onNavigateBack = {
                navController.popBackStack()
            },
            onNavigateToSelectFolder = {
                navController.navigate(Screen.SelectFolder(fromOnboarding = false)) {
                    launchSingleTop = true
                }
            },
            onNavigateToConnectDrive = {
                navController.navigate(Screen.ConnectDrive(fromOnboarding = false)) {
                    launchSingleTop = true
                }
            },
            onNavigateToCompatibilityReport = {
                navController.navigate(Screen.CompatibilityReport)
            },
            onNavigateToPipelineDiagnostics = {
                navController.navigate(Screen.PipelineDiagnostics)
            }
        )
    }

    composable<Screen.PipelineDiagnostics> {
        PipelineDiagnosticsScreen(
            onNavigateBack = {
                navController.popBackStack()
            },
            onNavigateToConnectDrive = {
                navController.navigate(Screen.ConnectDrive(fromOnboarding = false)) {
                    launchSingleTop = true
                }
            },
            onNavigateToSelectFolder = {
                navController.navigate(Screen.SelectFolder(fromOnboarding = false)) {
                    launchSingleTop = true
                }
            },
            onNavigateToSettings = {
                navController.navigate(Screen.Settings)
            }
        )
    }

    composable<Screen.CompatibilityReport> {
        CompatibilityReportScreen(
            onNavigateBack = {
                navController.popBackStack()
            }
        )
    }

    composable<Screen.ComponentPreview> {
        if (com.callvault.app.BuildConfig.DEBUG) {
            ComponentPreviewScreen(
                onNavigateBack = {
                    navController.popBackStack()
                }
            )
        } else {
            androidx.compose.runtime.LaunchedEffect(Unit) {
                navController.popBackStack()
            }
        }
    }
}

private fun navigateToHistory(navController: NavHostController, filterName: String?) {
    navController.navigate(Screen.History(initialFilter = filterName)) {
        popUpTo(navController.graph.findStartDestination().id) {
            saveState = false
        }
        launchSingleTop = true
    }
}

private fun navigateToRootDashboard(navController: NavHostController) {
    navController.navigate(Screen.Dashboard) {
        popUpTo(navController.graph.id) {
            inclusive = true
        }
        launchSingleTop = true
    }
}
