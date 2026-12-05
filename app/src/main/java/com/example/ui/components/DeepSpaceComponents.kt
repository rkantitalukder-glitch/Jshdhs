package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.CrimsonError
import com.example.ui.theme.ElectricViolet
import com.example.ui.theme.ElectricVioletSoft
import com.example.ui.theme.EmeraldBright
import com.example.ui.theme.GlassBorderBrush
import com.example.ui.theme.GlassSubtleBorderBrush
import com.example.ui.theme.InterFontFamily
import com.example.ui.theme.MutedNebula
import com.example.ui.theme.NexusAccentHorizontalBrush
import com.example.ui.theme.SoftWhite
import com.example.ui.theme.SpaceDeepNavy
import com.example.ui.theme.SpaceGlassDark
import com.example.ui.theme.SpaceGlassElevated
import com.example.ui.theme.SpacePureBlack
import com.example.ui.theme.SunsetOrange
import kotlinx.coroutines.delay

/**
 * iOS-style spring scale-down feedback on touch/press.
 */
fun Modifier.bouncePressScale(
    pressedScale: Float = 0.96f,
    enabled: Boolean = true
): Modifier = composed {
    if (!enabled) return@composed this
    var isPressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (isPressed) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "ios_press_scale"
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .pointerInput(enabled) {
            detectTapGestures(
                onPress = {
                    isPressed = true
                    tryAwaitRelease()
                    isPressed = false
                }
            )
        }
}

/**
 * Frosted Glassmorphism Card with 24dp+ rounded corners, translucent deep space gradient fill,
 * subtle top sheen, and 1px gradient border.
 */
@Composable
fun FrostedGlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 24.dp,
    highlighted: Boolean = false,
    borderBrush: Brush = if (highlighted) GlassBorderBrush else GlassSubtleBorderBrush,
    contentPadding: PaddingValues = PaddingValues(14.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        SpaceGlassElevated,
                        SpaceGlassDark,
                        SpaceDeepNavy.copy(alpha = 0.92f)
                    )
                )
            )
            .drawBehind {
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = if (highlighted) 0.08f else 0.04f),
                            Color.Transparent
                        ),
                        startY = 0f,
                        endY = size.height * 0.35f
                    )
                )
            }
            .border(width = 1.dp, brush = borderBrush, shape = shape)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(contentPadding),
            content = content
        )
    }
}

/**
 * Top Header with Electric Violet -> Sunset Orange gradient app branding on the left
 * and a glowing profile / status badge on the right.
 */
@Composable
fun NexusTopHeader(
    anyRunning: Boolean,
    runningCount: Int,
    licenseValid: Boolean,
    licenseLabel: String,
    statsExpanded: Boolean,
    onToggleStats: () -> Unit,
    onOpenLicense: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "META AUTO PRO",
                style = TextStyle(
                    fontFamily = InterFontFamily,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 17.sp,
                    letterSpacing = 1.1.sp,
                    brush = NexusAccentHorizontalBrush
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (anyRunning) {
                    "$runningCount/4 Engines Active • Quantum Sync"
                } else {
                    "Deep Space Quad Runner • Ready"
                },
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = InterFontFamily,
                    fontWeight = FontWeight.Light,
                    fontSize = 10.5.sp
                ),
                color = MutedNebula,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                color = Color.Transparent,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .height(40.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(SpaceGlassElevated)
                    .border(1.dp, GlassSubtleBorderBrush, RoundedCornerShape(24.dp))
                    .clickable { onToggleStats() }
                    .testTag("toggle_global_stats_button")
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 10.dp)
                ) {
                    Text(
                        text = if (statsExpanded) "Stats ▲" else "Stats ▼",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = InterFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp
                        ),
                        color = SoftWhite
                    )
                }
            }

            // Glowing User / Status Badge
            val statusColor by animateColorAsState(
                targetValue = when {
                    anyRunning -> EmeraldBright
                    licenseValid -> ElectricVioletSoft
                    else -> SunsetOrange
                },
                animationSpec = tween(250),
                label = "header_status_color"
            )
            Surface(
                color = Color.Transparent,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .height(40.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                ElectricViolet.copy(alpha = 0.28f),
                                SunsetOrange.copy(alpha = 0.18f)
                            )
                        )
                    )
                    .border(1.dp, GlassBorderBrush, RoundedCornerShape(24.dp))
                    .testTag("nexus_profile_status_badge")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 11.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .drawBehind {
                                drawCircle(
                                    color = statusColor.copy(alpha = 0.45f),
                                    radius = size.minDimension * 0.9f
                                )
                            }
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Text(
                        text = if (anyRunning) "LIVE" else "READY",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = InterFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp
                        ),
                        color = SoftWhite,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/**
 * Global Stats Glass Card with System Health progress bar and Canvas Donut/Ring Success Rate chart.
 */
@Composable
fun GlobalStatsDashboardCard(
    systemHealthPercent: Float,
    successRatePercent: Float,
    totalCompleted: Int,
    runningCount: Int,
    proxyLabel: String,
    proxyEnabled: Boolean,
    modifier: Modifier = Modifier
) {
    val animatedHealth by animateFloatAsState(
        targetValue = systemHealthPercent.coerceIn(0f, 1f),
        animationSpec = tween(420, easing = FastOutSlowInEasing),
        label = "system_health_anim"
    )
    val animatedSuccess by animateFloatAsState(
        targetValue = successRatePercent.coerceIn(0f, 1f),
        animationSpec = tween(520, easing = FastOutSlowInEasing),
        label = "success_rate_anim"
    )

    FrostedGlassCard(
        modifier = modifier.testTag("global_stats_card"),
        cornerRadius = 24.dp,
        highlighted = runningCount > 0,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Left: System Health progress bar + live telemetry
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "System Health",
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontFamily = InterFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.5.sp
                        ),
                        color = SoftWhite
                    )
                    Text(
                        text = "${(animatedHealth * 100).toInt()}%",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = EmeraldBright
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(99.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(animatedHealth.coerceAtLeast(0.06f))
                            .clip(RoundedCornerShape(99.dp))
                            .background(
                                Brush.horizontalGradient(
                                    listOf(ElectricViolet, SunsetOrange)
                                )
                            )
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (runningCount > 0) "$runningCount/4 Active" else "4 Tabs Standby",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = MutedNebula,
                        maxLines = 1
                    )
                    Text(
                        text = if (proxyEnabled) "Proxy: $proxyLabel" else "Direct Net",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = if (proxyEnabled) EmeraldBright else MutedNebula,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Right: Custom Compose Canvas Donut / Ring Chart for Success Rate
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(54.dp)
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val strokePx = 6.dp.toPx()
                        val inset = strokePx / 2f
                        val arcSize = Size(size.width - strokePx, size.height - strokePx)
                        drawArc(
                            color = Color.White.copy(alpha = 0.09f),
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round)
                        )
                        drawArc(
                            brush = Brush.sweepGradient(
                                listOf(ElectricViolet, SunsetOrange, ElectricViolet)
                            ),
                            startAngle = -90f,
                            sweepAngle = (animatedSuccess * 360f).coerceAtLeast(if (totalCompleted > 0) 14f else 0f),
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round)
                        )
                    }
                    Text(
                        text = "${(animatedSuccess * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.5.sp
                        ),
                        color = SoftWhite
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Success Rate",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = InterFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp
                        ),
                        color = SoftWhite
                    )
                    Text(
                        text = "$totalCompleted saved",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = SunsetOrange
                    )
                }
            }
        }
    }
}

/**
 * Giant Pill-Shaped Gradient CTA Button with soft neon glow and iOS tactile press scale.
 */
@Composable
fun NexusGradientActionButton(
    label: String,
    icon: ImageVector,
    isRunning: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 52.dp
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.96f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "cta_press_scale"
    )
    val gradientColors = if (isRunning) {
        listOf(Color(0xFFDC2626), Color(0xFFF97316))
    } else {
        listOf(ElectricViolet, SunsetOrange)
    }
    val glowColor = if (isRunning) CrimsonError else ElectricViolet

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = height)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .drawBehind {
                drawRoundRect(
                    color = glowColor.copy(alpha = 0.28f),
                    topLeft = Offset(-2.dp.toPx(), 2.dp.toPx()),
                    size = Size(size.width + 4.dp.toPx(), size.height + 2.dp.toPx()),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(32.dp.toPx(), 32.dp.toPx())
                )
            }
            .clip(RoundedCornerShape(28.dp))
            .background(Brush.horizontalGradient(gradientColors))
            .border(
                width = 1.dp,
                color = Color.White.copy(alpha = 0.24f),
                shape = RoundedCornerShape(28.dp)
            )
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = Color.White),
                onClick = onClick
            )
            .padding(horizontal = 18.dp, vertical = 10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = SoftWhite,
                modifier = Modifier.size(19.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontFamily = InterFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.5.sp
                ),
                color = SoftWhite,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

/**
 * Animated Shimmer Skeleton Placeholder shown cleanly inside idle/blank WebView panes.
 */
@Composable
fun WebViewShimmerSkeleton(
    tabNumber: Int,
    accentColor: Color,
    isRunning: Boolean,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "pane_shimmer_$tabNumber")
    val shimmerShift by transition.animateFloat(
        initialValue = -0.4f,
        targetValue = 1.4f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmer_x_$tabNumber"
    )
    val shimmerBrush = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.04f),
            accentColor.copy(alpha = 0.16f),
            Color.White.copy(alpha = 0.05f)
        ),
        start = Offset(shimmerShift * 500f, 0f),
        end = Offset(shimmerShift * 500f + 240f, 220f)
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(SpacePureBlack.copy(alpha = 0.92f))
            .padding(12.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .width(64.dp)
                        .height(10.dp)
                        .clip(RoundedCornerShape(99.dp))
                        .background(shimmerBrush)
                )
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(accentColor.copy(alpha = 0.45f))
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.75f)
                    .height(14.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(shimmerBrush)
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(shimmerBrush)
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = if (isRunning) "Initializing Engine T$tabNumber..." else "Engine T$tabNumber Standby",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = InterFontFamily,
                    fontWeight = FontWeight.Medium,
                    fontSize = 10.sp
                ),
                color = MutedNebula.copy(alpha = 0.78f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.6f)
                    .height(8.dp)
                    .clip(RoundedCornerShape(99.dp))
                    .background(shimmerBrush)
            )
        }
    }
}

/**
 * Typewriter character reveal for the latest log line without lagging LazyColumn.
 */
@Composable
fun TypewriterLogLine(
    logId: Long,
    fullText: String,
    color: Color,
    isLatest: Boolean
) {
    var shownChars by remember(logId, fullText) {
        mutableIntStateOf(if (isLatest && fullText.length > 8) 6 else fullText.length)
    }

    LaunchedEffect(logId, fullText, isLatest) {
        if (!isLatest) {
            shownChars = fullText.length
            return@LaunchedEffect
        }
        val step = (fullText.length / 18).coerceIn(2, 6)
        while (shownChars < fullText.length) {
            delay(14L)
            shownChars = (shownChars + step).coerceAtMost(fullText.length)
        }
    }

    Text(
        text = fullText.take(shownChars),
        style = MaterialTheme.typography.labelSmall,
        color = color
    )
}

data class DockNavItem(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val testTag: String,
    val badgeText: String? = null,
    val badgeColor: Color = ElectricViolet
)

/**
 * Mac-style Floating Frosted Glass Dock above system navigation bar insets.
 * Active item floats upward smoothly and displays a glowing Electric Violet -> Sunset Orange underline.
 */
@Composable
fun FloatingDockNavigationBar(
    items: List<DockNavItem>,
    selectedId: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val dockShape = RoundedCornerShape(28.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(dockShape)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            SpaceGlassElevated.copy(alpha = 0.94f),
                            SpaceDeepNavy.copy(alpha = 0.96f)
                        )
                    )
                )
                .border(1.dp, GlassBorderBrush, dockShape)
                .padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            items.forEach { item ->
                val selected = item.id == selectedId
                val liftDp by animateDpAsState(
                    targetValue = if (selected) (-3).dp else 0.dp,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    ),
                    label = "dock_lift_${item.id}"
                )
                val iconScale by animateFloatAsState(
                    targetValue = if (selected) 1.12f else 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMedium
                    ),
                    label = "dock_scale_${item.id}"
                )
                val itemTint by animateColorAsState(
                    targetValue = if (selected) SoftWhite else MutedNebula,
                    animationSpec = tween(180),
                    label = "dock_tint_${item.id}"
                )

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 50.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .clickable { onSelect(item.id) }
                        .padding(vertical = 3.dp)
                        .testTag(item.testTag)
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.offset(y = liftDp)
                    ) {
                        Box(contentAlignment = Alignment.TopEnd) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = item.label,
                                tint = itemTint,
                                modifier = Modifier
                                    .size(21.dp)
                                    .graphicsLayer {
                                        scaleX = iconScale
                                        scaleY = iconScale
                                    }
                            )
                            if (!item.badgeText.isNullOrBlank()) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .offset(x = 8.dp, y = (-4).dp)
                                        .clip(CircleShape)
                                        .background(item.badgeColor)
                                        .padding(horizontal = 4.dp, vertical = 1.dp)
                                ) {
                                    Text(
                                        text = item.badgeText,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 8.5.sp,
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = SoftWhite,
                                        maxLines = 1
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(2.dp))

                        Text(
                            text = item.label,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = InterFontFamily,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                fontSize = 10.sp
                            ),
                            color = itemTint,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )

                        Spacer(modifier = Modifier.height(2.dp))

                        Box(
                            modifier = Modifier
                                .width(if (selected) 24.dp else 0.dp)
                                .height(3.dp)
                                .clip(RoundedCornerShape(99.dp))
                                .background(
                                    if (selected) NexusAccentHorizontalBrush else Brush.horizontalGradient(
                                        listOf(Color.Transparent, Color.Transparent)
                                    )
                                )
                        )
                    }
                }
            }
        }
    }
}
