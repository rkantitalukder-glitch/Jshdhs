package com.example.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.security.ForceUpdateConfig
import com.example.ui.theme.AppIcons

private val UpdateBg = Color(0xFF080B16)
private val UpdatePanel = Color(0xFF111727)
private val UpdateAmber = Color(0xFFFFCA78)
private val UpdateCyan = Color(0xFF65E6F2)
private val UpdateMuted = Color(0xFF8994B2)

@Composable
fun ForceUpdateScreen(
    config: ForceUpdateConfig,
    isChecking: Boolean,
    onCheckAgain: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Strictly unskippable until remote update flag is cleared or disabled
    BackHandler(enabled = true) {}

    val context = LocalContext.current

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(UpdateBg)
            .testTag("force_update_screen")
    ) {
        ShieldTechGridBackdrop(modifier = Modifier.fillMaxSize())

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout))
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp)
                .widthIn(max = 460.dp)
                .align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Surface(
                shape = CircleShape,
                color = Color(0xFF281E12),
                modifier = Modifier
                    .size(86.dp)
                    .border(1.5.dp, UpdateAmber.copy(alpha = 0.55f), CircleShape)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = AppIcons.Download,
                        contentDescription = "Mandatory Update Available",
                        tint = UpdateAmber,
                        modifier = Modifier.size(40.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            Surface(
                shape = CircleShape,
                color = Color(0xFF172742),
                modifier = Modifier
                    .border(1.dp, UpdateCyan.copy(alpha = 0.45f), CircleShape)
                    .testTag("force_update_version")
            ) {
                Text(
                    text = "VERSION ${config.version}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 1.4.sp,
                    color = UpdateCyan,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = config.title,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = Color(0xFFF4F6FF),
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("force_update_title")
            )

            Spacer(modifier = Modifier.height(12.dp))

            Surface(
                shape = RoundedCornerShape(22.dp),
                color = UpdatePanel.copy(alpha = 0.94f),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, Color(0xFFBECDFE).copy(alpha = 0.14f), RoundedCornerShape(22.dp))
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = config.message,
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                        color = Color(0xFFD5DEF5),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag("force_update_message")
                    )

                    if (config.updatedAt.isNotBlank()) {
                        Text(
                            text = "Updated: ${config.updatedAt}",
                            fontSize = 11.sp,
                            color = UpdateMuted
                        )
                    }

                    // Primary Telegram Channel Button
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clip(RoundedCornerShape(15.dp))
                            .background(
                                Brush.horizontalGradient(
                                    listOf(Color(0xFF526FFF), Color(0xFF7864F4), Color(0xFF9A68EF))
                                )
                            )
                            .border(1.dp, Color(0xFFC0CAFF).copy(alpha = 0.42f), RoundedCornerShape(15.dp))
                            .clickable { openExternalUrl(context, config.telegramChannelUrl) }
                            .testTag("force_update_telegram_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                        ) {
                            Icon(
                                imageVector = AppIcons.Send,
                                contentDescription = "Join Telegram Group",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Join Telegram Group",
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                    }

                    Button(
                        onClick = onCheckAgain,
                        enabled = !isChecking,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF222F52),
                            contentColor = Color.White
                        ),
                        contentPadding = PaddingValues(vertical = 12.dp, horizontal = 16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("force_update_check_again_button")
                    ) {
                        if (isChecking) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = UpdateCyan,
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Checking Status...", fontWeight = FontWeight.Bold)
                        } else {
                            Icon(
                                imageVector = AppIcons.CheckCircle,
                                contentDescription = "Check Again",
                                tint = UpdateCyan,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Check Again", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}
