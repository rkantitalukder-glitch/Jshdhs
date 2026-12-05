package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.security.AccessGateState
import com.example.security.ChannelTokenVault
import com.example.ui.theme.AppIcons
import com.example.ui.theme.CrimsonError
import com.example.ui.theme.EmeraldBright
import kotlinx.coroutines.delay

private val ShieldBg = Color(0xFF080B16)
private val ShieldPanel = Color(0xFF111727)
private val ShieldPanelAlt = Color(0xFF151D31)
private val ShieldCyan = Color(0xFF65E6F2)
private val ShieldBlue = Color(0xFF6488FF)
private val ShieldViolet = Color(0xFF9B78FF)
private val ShieldGreen = Color(0xFF54E0B0)
private val ShieldAmber = Color(0xFFFFCA78)
private val ShieldMuted = Color(0xFF8994B2)

@Composable
fun HwidLockScreen(
    gateState: AccessGateState,
    isChecking: Boolean,
    onRetryVerify: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Non-bypassable lock gate: block Back press dismissal
    BackHandler(enabled = true) {}

    val context = LocalContext.current
    var copiedFeedback by remember { mutableStateOf(false) }

    LaunchedEffect(copiedFeedback) {
        if (copiedFeedback) {
            delay(1_800L)
            copiedFeedback = false
        }
    }

    val isIntegrityBlocked = gateState is AccessGateState.IntegrityBlocked
    val isLocked = gateState is AccessGateState.Locked
    val effectiveChecking = isChecking || gateState is AccessGateState.Checking
    val reasonText = when (gateState) {
        is AccessGateState.IntegrityBlocked -> gateState.reason
        is AccessGateState.Locked -> gateState.reason
        else -> "Please wait while META AUTO PRO verifies your device access."
    }
    val isNetworkIssue = (gateState as? AccessGateState.Locked)?.isNetworkError == true

    val infiniteTransition = rememberInfiniteTransition(label = "hwid_orbit")
    val outerRotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 8000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "outer_orbit"
    )
    val innerRotation by infiniteTransition.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 18000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "inner_orbit"
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ShieldBg)
            .testTag("hwid_lock_screen")
    ) {
        ShieldTechGridBackdrop(modifier = Modifier.fillMaxSize())

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout))
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 16.dp)
                .widthIn(max = 460.dp)
                .align(Alignment.TopCenter),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top Brand Header + Secure Check Chip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(Color(0xFF8A9CFF), Color(0xFF596DFF), Color(0xFF8F69FF))
                                )
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "MA",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White,
                            letterSpacing = (-0.5).sp
                        )
                    }
                    Column {
                        Text(
                            text = "META AUTO PRO",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFF4F6FF),
                            letterSpacing = 1.2.sp
                        )
                        Text(
                            text = "AUTOMATION SUITE",
                            fontSize = 9.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ShieldMuted,
                            letterSpacing = 2.sp
                        )
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.05f),
                    modifier = Modifier.border(1.dp, Color(0xFFBECDFE).copy(alpha = 0.14f), CircleShape)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        isIntegrityBlocked -> CrimsonError
                                        effectiveChecking -> ShieldCyan
                                        else -> ShieldGreen
                                    }
                                )
                        )
                        Text(
                            text = if (isIntegrityBlocked) "TAMPER BLOCK" else "SECURE CHECK",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFB9C4DF),
                            letterSpacing = 0.7.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(22.dp))

            // Orbiting Shield Hero
            Box(
                modifier = Modifier.size(124.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .rotate(outerRotation)
                ) {
                    drawArc(
                        brush = Brush.sweepGradient(
                            listOf(
                                ShieldCyan,
                                ShieldViolet,
                                Color(0x407C8FFF),
                                Color(0x407C8FFF)
                            )
                        ),
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        style = Stroke(width = 2.dp.toPx())
                    )
                }
                Canvas(
                    modifier = Modifier
                        .size(104.dp)
                        .rotate(innerRotation)
                ) {
                    drawCircle(
                        color = Color(0x408CA0FF),
                        style = Stroke(
                            width = 1.2.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f), 0f)
                        )
                    )
                }
                Surface(
                    shape = RoundedCornerShape(26.dp),
                    color = Color(0xFF1A2542),
                    modifier = Modifier
                        .size(78.dp)
                        .border(
                            1.dp,
                            if (isIntegrityBlocked) CrimsonError.copy(alpha = 0.75f)
                            else Color(0xFFA7B7FF).copy(alpha = 0.35f),
                            RoundedCornerShape(26.dp)
                        )
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (effectiveChecking) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(34.dp),
                                color = ShieldCyan,
                                strokeWidth = 3.dp
                            )
                        } else {
                            Icon(
                                imageVector = if (isIntegrityBlocked) AppIcons.Lock else AppIcons.Shield,
                                contentDescription = "Device Protection Shield",
                                tint = when {
                                    isIntegrityBlocked -> CrimsonError
                                    isLocked -> ShieldAmber
                                    else -> ShieldCyan
                                },
                                modifier = Modifier.size(38.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = "DEVICE AUTHENTICATION",
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 2.8.sp,
                color = if (isIntegrityBlocked) CrimsonError else ShieldCyan
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = when {
                    isIntegrityBlocked -> "Integrity Check Failed"
                    effectiveChecking -> "Verifying your device"
                    isNetworkIssue -> "Connection Required"
                    else -> "Activation Required"
                },
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = Color(0xFFF4F6FF),
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = reasonText,
                fontSize = 13.sp,
                color = if (isIntegrityBlocked) Color(0xFFFCA5A5) else ShieldMuted,
                textAlign = TextAlign.Center,
                lineHeight = 19.sp,
                modifier = Modifier
                    .padding(horizontal = 10.dp)
                    .testTag("hwid_error_banner")
            )

            Spacer(modifier = Modifier.height(18.dp))

            // Main Panel (3-Step Progress + HWID Card + Actions)
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = ShieldPanel.copy(alpha = 0.94f),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, Color(0xFFBECDFE).copy(alpha = 0.14f), RoundedCornerShape(24.dp))
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // 3-Step Indicator
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        VerificationStepItem(
                            label = "CONNECTED",
                            state = if (isNetworkIssue) StepState.WARN else StepState.OK,
                            modifier = Modifier.weight(1f)
                        )
                        VerificationStepItem(
                            label = "DEVICE READ",
                            state = if (isIntegrityBlocked) StepState.ERROR else StepState.OK,
                            modifier = Modifier.weight(1f)
                        )
                        VerificationStepItem(
                            label = "LICENSE",
                            state = when {
                                isIntegrityBlocked -> StepState.ERROR
                                effectiveChecking -> StepState.RUNNING
                                else -> StepState.WARN
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    // YOUR DEVICE ID Card
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(Color(0xFF1B2A4B), Color(0xFF172039), Color(0xFF211D42))
                                )
                            )
                            .border(1.dp, Color(0xFF839CFF).copy(alpha = 0.30f), RoundedCornerShape(18.dp))
                            .padding(16.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "YOUR DEVICE ID",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = 1.4.sp,
                                    color = Color(0xFF9EACCB)
                                )
                                Surface(
                                    shape = CircleShape,
                                    color = when {
                                        isIntegrityBlocked -> Color(0xFF450A0A)
                                        effectiveChecking -> Color(0xFF173D3C)
                                        else -> Color(0xFF49351F)
                                    },
                                    modifier = Modifier.testTag("hwid_status_chip")
                                ) {
                                    Text(
                                        text = when {
                                            isIntegrityBlocked -> "BLOCKED"
                                            effectiveChecking -> "CHECKING"
                                            isNetworkIssue -> "OFFLINE"
                                            else -> "NOT ACTIVATED"
                                        },
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        letterSpacing = 0.8.sp,
                                        color = when {
                                            isIntegrityBlocked -> Color(0xFFFCA5A5)
                                            effectiveChecking -> Color(0xFF71E6BD)
                                            else -> Color(0xFFFFD18A)
                                        },
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                    )
                                }
                            }

                            Text(
                                text = gateState.hwid.ifBlank { "GENERATING..." },
                                fontFamily = FontFamily.Monospace,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.1.sp,
                                color = Color(0xFFF4F6FF),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("hwid_value_text")
                            )

                            OutlinedButton(
                                onClick = {
                                    if (gateState.hwid.isNotBlank()) {
                                        copyToClipboard(context, gateState.hwid)
                                        copiedFeedback = true
                                    }
                                },
                                enabled = gateState.hwid.isNotBlank(),
                                shape = RoundedCornerShape(13.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (copiedFeedback) Color(0xFFDFFCF2) else Color.White.copy(alpha = 0.06f),
                                    contentColor = if (copiedFeedback) Color(0xFF087E5B) else Color(0xFFEEF2FF)
                                ),
                                border = androidx.compose.foundation.BorderStroke(
                                    1.dp,
                                    if (copiedFeedback) Color(0xFFDFFCF2) else Color.White.copy(alpha = 0.16f)
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("hwid_copy_button")
                            ) {
                                Icon(
                                    imageVector = if (copiedFeedback) AppIcons.Check else AppIcons.ContentCopy,
                                    contentDescription = "Copy Device HWID",
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (copiedFeedback) "DEVICE ID COPIED" else "Copy HWID",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    // Guidance text
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .background(Color(0xFF273451)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "i",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color(0xFF9FB4FF)
                            )
                        }
                        Text(
                            text = "Copy your permanent HWID above and send it to the Admin on Telegram. Once added, tap Verify Access.",
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = ShieldMuted,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    // Verify Access / Retry Button
                    Button(
                        onClick = onRetryVerify,
                        enabled = !effectiveChecking,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF243359),
                            contentColor = Color.White
                        ),
                        contentPadding = PaddingValues(vertical = 12.dp, horizontal = 16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("hwid_verify_button")
                    ) {
                        if (effectiveChecking) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = ShieldCyan,
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Verifying Live Access...", fontWeight = FontWeight.Bold)
                        } else {
                            Icon(
                                imageVector = AppIcons.CheckCircle,
                                contentDescription = "Verify Access",
                                tint = EmeraldBright,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (isNetworkIssue) "Retry" else "Verify Access",
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Contact Admin (Telegram) Gradient CTA
            val telegramTarget = remember { ChannelTokenVault.telegramUrl() }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color(0xFF526FFF), Color(0xFF7864F4), Color(0xFF9A68EF))
                        )
                    )
                    .border(1.dp, Color(0xFFC0CAFF).copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                    .clickable { openExternalUrl(context, telegramTarget) }
                    .testTag("hwid_contact_admin_button"),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Icon(
                        imageVector = AppIcons.Send,
                        contentDescription = "Open Admin Telegram",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Contact Admin (Telegram)",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "Protected access for META AUTO PRO\nLicense approval is verified live on every session.",
                fontSize = 10.sp,
                lineHeight = 15.sp,
                color = Color(0xFF65718E),
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}

private enum class StepState { OK, RUNNING, WARN, ERROR }

@Composable
private fun VerificationStepItem(
    label: String,
    state: StepState,
    modifier: Modifier = Modifier
) {
    val dotBg = when (state) {
        StepState.OK -> Color(0xFF173D3C)
        StepState.RUNNING -> Color(0xFF202D55)
        StepState.WARN -> Color(0xFF49351F)
        StepState.ERROR -> Color(0xFF450A0A)
    }
    val dotBorder = when (state) {
        StepState.OK -> Color(0x664BD9AD)
        StepState.RUNNING -> Color(0xFF7790FF)
        StepState.WARN -> Color(0xFFD89C4B)
        StepState.ERROR -> CrimsonError
    }
    val contentTint = when (state) {
        StepState.OK -> ShieldGreen
        StepState.RUNNING -> ShieldBlue
        StepState.WARN -> ShieldAmber
        StepState.ERROR -> Color(0xFFFCA5A5)
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(dotBg)
                .border(1.dp, dotBorder, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            when (state) {
                StepState.OK -> Icon(
                    imageVector = AppIcons.Check,
                    contentDescription = null,
                    tint = contentTint,
                    modifier = Modifier.size(14.dp)
                )
                StepState.RUNNING -> Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(ShieldBlue)
                )
                StepState.WARN -> Text("!", color = contentTint, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                StepState.ERROR -> Icon(
                    imageVector = AppIcons.Close,
                    contentDescription = null,
                    tint = contentTint,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = if (state == StepState.WARN) Color(0xFFF4D7B2) else Color(0xFFDCE5FF),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun ShieldTechGridBackdrop(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(Color(0x2B4767FF), Color.Transparent),
                center = Offset(size.width * 0.15f, size.height * 0.08f),
                radius = size.width * 0.75f
            )
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(Color(0x266844D2), Color.Transparent),
                center = Offset(size.width * 0.90f, size.height * 0.35f),
                radius = size.width * 0.65f
            )
        )
        val stepPx = 34.dp.toPx()
        val lineColor = Color.White.copy(alpha = 0.025f)
        var x = 0f
        while (x < size.width) {
            drawLine(lineColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
            x += stepPx
        }
        var y = 0f
        while (y < size.height) {
            drawLine(lineColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
            y += stepPx
        }
    }
}

private fun copyToClipboard(context: Context, value: String) {
    runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("Device HWID", value))
    }
}

internal fun openExternalUrl(context: Context, rawUrl: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(rawUrl)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
