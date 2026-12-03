package com.callvault.app.ui.screens.onboarding

import android.content.res.Configuration
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.callvault.app.R
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.ui.components.LiquidGlassBackdrop
import com.callvault.app.ui.components.PrimaryButton
import com.callvault.app.ui.components.SecondaryButton
import com.callvault.app.ui.theme.CallVaultTheme
import com.callvault.app.ui.theme.LocalBackdropHazeState
import kotlinx.coroutines.launch

data class OnboardingPageData(
    val title: String,
    val subtitle: String,
    val description: String,
    val illustrationType: IllustrationType
)

enum class IllustrationType {
    LOCAL_RECORDINGS,
    GOOGLE_DRIVE,
    FOLDER_PICKER,
    AUTOMATIC_BACKUP
}

@Composable
fun OnboardingScreen(
    onFinishOnboarding: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: OnboardingViewModel = hiltViewModel()
) {
    val hasValidClientId by viewModel.hasValidClientId.collectAsStateWithLifecycle()
    OnboardingContent(
        hasValidClientId = hasValidClientId,
        onFinishOnboarding = {
            viewModel.markOnboardingCompleted()
            onFinishOnboarding()
        },
        modifier = modifier
    )
}

@Composable
fun OnboardingContent(
    hasValidClientId: Boolean,
    onFinishOnboarding: () -> Unit,
    modifier: Modifier = Modifier,
    initialPage: Int = 0
) {
    val appName = stringResource(R.string.app_name)
    val pages = listOf(
        OnboardingPageData(
            title = stringResource(R.string.onboarding_page1_title),
            subtitle = stringResource(R.string.onboarding_page1_subtitle),
            description = stringResource(R.string.onboarding_page1_desc, appName),
            illustrationType = IllustrationType.LOCAL_RECORDINGS
        ),
        OnboardingPageData(
            title = stringResource(R.string.onboarding_page2_title),
            subtitle = stringResource(R.string.onboarding_page2_subtitle),
            description = stringResource(R.string.onboarding_page2_desc, DriveRepository.DRIVE_FOLDER_NAME),
            illustrationType = IllustrationType.GOOGLE_DRIVE
        ),
        OnboardingPageData(
            title = stringResource(R.string.onboarding_page3_title),
            subtitle = stringResource(R.string.onboarding_page3_subtitle),
            description = stringResource(R.string.onboarding_page3_desc, appName),
            illustrationType = IllustrationType.FOLDER_PICKER
        ),
        OnboardingPageData(
            title = stringResource(R.string.onboarding_page4_title),
            subtitle = stringResource(R.string.onboarding_page4_subtitle),
            description = stringResource(R.string.onboarding_page4_desc),
            illustrationType = IllustrationType.AUTOMATIC_BACKUP
        )
    )

    val pagerState = rememberPagerState(initialPage = initialPage, pageCount = { pages.size })
    val scope = rememberCoroutineScope()
    val fontScale = LocalDensity.current.fontScale

    val glass = CallVaultTheme.liquidGlass
    val backdropHaze = LocalBackdropHazeState.current
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isCompactHeight = maxHeight < 500.dp
        val illustrationSize = if (isCompactHeight || fontScale >= 1.5f) 132.dp else 220.dp

        if (backdropHaze == null) {
            LiquidGlassBackdrop(modifier = Modifier.fillMaxSize())
        }

        Scaffold(
            containerColor = Color.Transparent,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = CallVaultTheme.spacing.default, vertical = CallVaultTheme.spacing.xs),
                horizontalArrangement = Arrangement.End
            ) {
                if (pagerState.currentPage < pages.size - 1) {
                    TextButton(
                        onClick = onFinishOnboarding,
                        modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                    ) {
                        Text(
                            text = stringResource(R.string.action_skip),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.height(48.dp))
                }
            }
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(glass.topBarBrush)
                    .navigationBarsPadding()
                    .padding(CallVaultTheme.spacing.default)
            ) {
                // Page Indicator Dots
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = CallVaultTheme.spacing.md),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    repeat(pages.size) { index ->
                        val isSelected = pagerState.currentPage == index
                        val dotDesc = stringResource(R.string.onboarding_step_dot_cd, index + 1, pages.size)
                        val width by animateDpAsState(
                            targetValue = if (isSelected) 24.dp else 8.dp,
                            animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
                            label = "dot_width"
                        )
                        val color = if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outline
                        }

                        Box(
                            modifier = Modifier
                                .padding(horizontal = 4.dp)
                                .height(8.dp)
                                .width(width)
                                .clip(CircleShape)
                                .background(color)
                                .semantics { contentDescription = dotDesc }
                        )
                    }
                }

                // Bottom Action Buttons (stack cleanly at >= 1.5x font scale when Back is shown)
                val isDrivePageMissingConfig = pagerState.currentPage == 1 && !hasValidClientId
                val primaryText = when {
                    pagerState.currentPage == pages.size - 1 ->
                        stringResource(R.string.onboarding_get_started)
                    isDrivePageMissingConfig ->
                        stringResource(R.string.onboarding_setup_google_cloud)
                    else ->
                        stringResource(R.string.onboarding_next)
                }
                val onPrimaryClick = {
                    if (pagerState.currentPage == pages.size - 1 || isDrivePageMissingConfig) {
                        onFinishOnboarding()
                    } else {
                        scope.launch {
                            pagerState.animateScrollToPage(pagerState.currentPage + 1)
                        }
                        Unit
                    }
                }

                if (fontScale >= 1.5f && pagerState.currentPage > 0) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        PrimaryButton(
                            text = primaryText,
                            onClick = onPrimaryClick,
                            fullWidth = true
                        )
                        SecondaryButton(
                            text = stringResource(R.string.onboarding_back),
                            onClick = {
                                scope.launch {
                                    pagerState.animateScrollToPage(pagerState.currentPage - 1)
                                }
                            },
                            fullWidth = true
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.md)
                    ) {
                        if (pagerState.currentPage > 0) {
                            SecondaryButton(
                                text = stringResource(R.string.onboarding_back),
                                onClick = {
                                    scope.launch {
                                        pagerState.animateScrollToPage(pagerState.currentPage - 1)
                                    }
                                },
                                fullWidth = false,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        PrimaryButton(
                            text = primaryText,
                            onClick = onPrimaryClick,
                            fullWidth = false,
                            modifier = Modifier.weight(if (pagerState.currentPage > 0) 2f else 1f)
                        )
                    }
                }
            }
        },
        modifier = Modifier.fillMaxSize()
    ) { innerPadding ->
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) { pageIndex ->
            val page = pages[pageIndex]
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = CallVaultTheme.spacing.xl, vertical = CallVaultTheme.spacing.md)
            ) {
                // Illustration Canvas
                OnboardingIllustration(
                    type = page.illustrationType,
                    modifier = Modifier.size(illustrationSize)
                )

                Spacer(modifier = Modifier.height(if (isCompactHeight) CallVaultTheme.spacing.md else CallVaultTheme.spacing.xxl))

                Text(
                    text = page.title,
                    style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xs))

                Text(
                    text = page.subtitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))

                Text(
                    text = page.description,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
    }
}

/**
 * Pure Compose Canvas illustrations for each onboarding step (Lottie-free).
 */
@Composable
fun OnboardingIllustration(
    type: IllustrationType,
    modifier: Modifier = Modifier
) {
    val primaryColor = MaterialTheme.colorScheme.primary
    val tealColor = CallVaultTheme.statusColors.completed.color
    val amberColor = CallVaultTheme.statusColors.waiting.color
    val surfaceVariant = MaterialTheme.colorScheme.surfaceVariant

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val center = Offset(w / 2f, h / 2f)

        // Backdrop glow circle
        drawCircle(
            color = surfaceVariant,
            radius = w * 0.45f,
            center = center
        )

        when (type) {
            IllustrationType.LOCAL_RECORDINGS -> {
                // Vault shield + Audio waveforms
                val shieldPath = Path().apply {
                    moveTo(w * 0.5f, h * 0.22f)
                    lineTo(w * 0.75f, h * 0.32f)
                    lineTo(w * 0.75f, h * 0.55f)
                    cubicTo(w * 0.75f, h * 0.72f, w * 0.62f, h * 0.82f, w * 0.5f, h * 0.86f)
                    cubicTo(w * 0.38f, h * 0.82f, w * 0.25f, h * 0.72f, w * 0.25f, h * 0.55f)
                    lineTo(w * 0.25f, h * 0.32f)
                    close()
                }
                drawPath(shieldPath, color = primaryColor.copy(alpha = 0.15f))
                drawPath(shieldPath, color = primaryColor, style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round))

                // Waveform bars inside
                val barHeights = listOf(0.12f, 0.22f, 0.32f, 0.18f, 0.28f, 0.14f)
                val barWidth = 6.dp.toPx()
                val totalBarsWidth = barHeights.size * 14.dp.toPx()
                var startX = center.x - totalBarsWidth / 2f

                barHeights.forEach { fraction ->
                    val barH = h * fraction
                    drawRoundRect(
                        color = tealColor,
                        topLeft = Offset(startX, center.y - barH / 2f),
                        size = Size(barWidth, barH),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                    startX += 14.dp.toPx()
                }
            }

            IllustrationType.GOOGLE_DRIVE -> {
                // Cloud outline with vault lock in center
                val cloudPath = Path().apply {
                    moveTo(w * 0.35f, h * 0.65f)
                    lineTo(w * 0.68f, h * 0.65f)
                    cubicTo(w * 0.76f, h * 0.65f, w * 0.82f, h * 0.59f, w * 0.82f, h * 0.52f)
                    cubicTo(w * 0.82f, h * 0.45f, w * 0.77f, h * 0.40f, w * 0.70f, h * 0.39f)
                    cubicTo(w * 0.68f, h * 0.30f, w * 0.60f, h * 0.25f, w * 0.50f, h * 0.25f)
                    cubicTo(w * 0.41f, h * 0.25f, w * 0.33f, h * 0.31f, w * 0.31f, h * 0.40f)
                    cubicTo(w * 0.24f, h * 0.41f, w * 0.18f, h * 0.47f, w * 0.18f, h * 0.54f)
                    cubicTo(w * 0.18f, h * 0.61f, w * 0.24f, h * 0.65f, w * 0.35f, h * 0.65f)
                    close()
                }
                drawPath(cloudPath, color = primaryColor.copy(alpha = 0.18f))
                drawPath(cloudPath, color = primaryColor, style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round))

                // Secure check circle badge
                drawCircle(color = tealColor, radius = 22.dp.toPx(), center = Offset(center.x, h * 0.68f))
                val check = Path().apply {
                    moveTo(center.x - 8.dp.toPx(), h * 0.68f)
                    lineTo(center.x - 2.dp.toPx(), h * 0.68f + 6.dp.toPx())
                    lineTo(center.x + 8.dp.toPx(), h * 0.68f - 6.dp.toPx())
                }
                drawPath(check, color = Color.White, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
            }

            IllustrationType.FOLDER_PICKER -> {
                // Folder outline with active search icon
                val folder = Path().apply {
                    moveTo(w * 0.25f, h * 0.38f)
                    lineTo(w * 0.42f, h * 0.38f)
                    lineTo(w * 0.48f, h * 0.44f)
                    lineTo(w * 0.75f, h * 0.44f)
                    cubicTo(w * 0.78f, h * 0.44f, w * 0.80f, h * 0.46f, w * 0.80f, h * 0.49f)
                    lineTo(w * 0.80f, h * 0.72f)
                    cubicTo(w * 0.80f, h * 0.75f, w * 0.78f, h * 0.77f, w * 0.75f, h * 0.77f)
                    lineTo(w * 0.25f, h * 0.77f)
                    cubicTo(w * 0.22f, h * 0.77f, w * 0.20f, h * 0.75f, w * 0.20f, h * 0.72f)
                    lineTo(w * 0.20f, h * 0.43f)
                    cubicTo(w * 0.20f, h * 0.40f, w * 0.22f, h * 0.38f, w * 0.25f, h * 0.38f)
                    close()
                }
                drawPath(folder, color = amberColor.copy(alpha = 0.20f))
                drawPath(folder, color = amberColor, style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round))

                // Lens targeting audio file
                drawCircle(color = primaryColor, radius = 16.dp.toPx(), center = Offset(w * 0.62f, h * 0.58f), style = Stroke(width = 3.5.dp.toPx()))
                drawLine(
                    color = primaryColor,
                    start = Offset(w * 0.62f + 12.dp.toPx(), h * 0.58f + 12.dp.toPx()),
                    end = Offset(w * 0.62f + 22.dp.toPx(), h * 0.58f + 22.dp.toPx()),
                    strokeWidth = 4.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            IllustrationType.AUTOMATIC_BACKUP -> {
                // Circular rotating arrows enclosing a vault check
                val arcRadius = w * 0.32f
                drawArc(
                    color = tealColor,
                    startAngle = 40f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(center.x - arcRadius, center.y - arcRadius),
                    size = Size(arcRadius * 2, arcRadius * 2),
                    style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                )
                drawArc(
                    color = primaryColor,
                    startAngle = 220f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(center.x - arcRadius, center.y - arcRadius),
                    size = Size(arcRadius * 2, arcRadius * 2),
                    style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                )

                // Central shield
                drawCircle(color = primaryColor, radius = 24.dp.toPx(), center = center)
                val check = Path().apply {
                    moveTo(center.x - 9.dp.toPx(), center.y)
                    lineTo(center.x - 2.dp.toPx(), center.y + 7.dp.toPx())
                    lineTo(center.x + 9.dp.toPx(), center.y - 7.dp.toPx())
                }
                drawPath(check, color = Color.White, style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round))
            }
        }
    }
}

@Preview(
    name = "Onboarding - Light 1.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun OnboardingLight1xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        OnboardingContent(hasValidClientId = true, onFinishOnboarding = {})
    }
}

@Preview(
    name = "Onboarding - Light 2.0x (Page 2)",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun OnboardingLight2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        OnboardingContent(hasValidClientId = false, onFinishOnboarding = {}, initialPage = 1)
    }
}

@Preview(
    name = "Onboarding - Dark 1.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun OnboardingDark1xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        OnboardingContent(hasValidClientId = true, onFinishOnboarding = {}, initialPage = 1)
    }
}

@Preview(
    name = "Onboarding - Dark 2.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun OnboardingDark2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        OnboardingContent(hasValidClientId = true, onFinishOnboarding = {}, initialPage = 3)
    }
}
