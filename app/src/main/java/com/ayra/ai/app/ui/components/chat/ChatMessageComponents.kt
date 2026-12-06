package com.ayra.ai.app.ui.components.chat

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.compose.SubcomposeAsyncImage
import com.ayra.ai.app.data.AyraPreferences
import com.ayra.ai.app.data.ChatMessage
import com.ayra.ai.app.data.StorageHelper
import com.ayra.ai.app.security.AndroidHardeningHelper
import com.ayra.ai.app.ui.components.CyberTerminalCard
import com.ayra.ai.app.ui.components.GitHubPluginCard
import com.ayra.ai.app.ui.components.PdfDocumentDownloadCard
import com.ayra.ai.app.ui.components.RichMarkdownView
import com.ayra.ai.app.ui.components.SongPlayerCard
import com.ayra.ai.app.ui.components.ThreeDModelCard
import com.ayra.ai.app.ui.components.VideoPlayerCard
import com.ayra.ai.app.ui.theme.GlassSurfaceDark
import com.ayra.ai.app.ui.theme.NeonCyan
import com.ayra.ai.app.ui.theme.NeonGreen
import com.ayra.ai.app.ui.theme.NeonPurple
import com.ayra.ai.app.ui.theme.NeonRose
import com.ayra.ai.app.ui.theme.TextPrimary
import com.ayra.ai.app.ui.theme.TextSecondary
import com.ayra.ai.app.ui.theme.UserBubble
import org.json.JSONObject

@Composable
internal fun GlassMessageBubble(
    message: ChatMessage,
    onImageClick: (String) -> Unit,
    onCopy: () -> Unit,
    onSpeak: () -> Unit,
    onEdit: (String) -> Unit,
    onRunPluginPrompt: (String) -> Unit = {},
    onRegenerate: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null
) {
    val isUser = message.role == "user"
    val context = LocalContext.current

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(if (isUser) 0.86f else 1f)
                .clip(RoundedCornerShape(15.dp))
                .background(if (isUser) UserBubble else GlassSurfaceDark)
                .border(
                    0.9.dp,
                    if (isUser) {
                        Brush.linearGradient(listOf(NeonCyan.copy(alpha = 0.45f), Color(0x3300FFFF)))
                    } else {
                        Brush.linearGradient(listOf(NeonCyan.copy(alpha = 0.55f), NeonPurple.copy(alpha = 0.4f), NeonRose.copy(alpha = 0.45f)))
                    },
                    RoundedCornerShape(15.dp)
                )
                .padding(horizontal = 12.dp, vertical = 9.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(if (isUser) NeonCyan else NeonRose))
                        Text(
                            text = if (isUser) "You" else "Ayra AI",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            color = if (isUser) NeonCyan else NeonRose
                        )
                    }

                    if (!isUser && !message.actionCommand.isNullOrBlank()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFF0F172A))
                                .border(0.7.dp, NeonCyan.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = message.actionCommand,
                                color = NeonCyan,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                if (!message.attachedImagePath.isNullOrBlank()) {
                    val resolvedImageModel = remember(message.attachedImagePath) {
                        StorageHelper.resolveCoilImageModel(context, message.attachedImagePath)
                    }
                    AsyncImage(
                        model = resolvedImageModel,
                        contentDescription = "Image preview",
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(190.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .border(1.dp, NeonCyan.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                            .clickable { onImageClick(message.attachedImagePath) },
                        contentScale = ContentScale.Crop
                    )
                }

                if (message.craftType == "IMAGE" && !message.craftPayload.isNullOrBlank()) {
                    var imgRetryTick by remember(message.craftPayload) { mutableStateOf(0) }
                    val rawCraftPayload = message.craftPayload
                    val isRemoteImageUrl = rawCraftPayload.startsWith("http://", ignoreCase = true) ||
                        rawCraftPayload.startsWith("https://", ignoreCase = true)
                    val activeImgModel = remember(rawCraftPayload, imgRetryTick) {
                        if (isRemoteImageUrl) {
                            if (imgRetryTick == 0) rawCraftPayload else {
                                val sep = if (rawCraftPayload.contains("?")) "&" else "?"
                                "${rawCraftPayload}${sep}retry=$imgRetryTick"
                            }
                        } else {
                            StorageHelper.resolveCoilImageModel(context, rawCraftPayload) ?: rawCraftPayload
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .border(1.dp, NeonCyan, RoundedCornerShape(12.dp))
                    ) {
                        SubcomposeAsyncImage(
                            model = activeImgModel,
                            contentDescription = "AI Generated Photo",
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(230.dp)
                                .clickable { onImageClick(message.craftPayload) },
                            contentScale = ContentScale.Crop,
                            loading = {
                                Box(
                                    modifier = Modifier.fillMaxWidth().height(230.dp).background(Color(0xFF0F172A)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        CircularProgressIndicator(modifier = Modifier.size(28.dp), color = NeonCyan, strokeWidth = 2.5.dp)
                                        Text("Generating HD Photo...", color = TextSecondary, fontSize = 11.5.sp)
                                    }
                                }
                            },
                            error = {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(230.dp)
                                        .background(Color(0xFF1E293B))
                                        .clickable { imgRetryTick++ },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("Tap to reload preview", color = TextSecondary, fontSize = 12.sp)
                                }
                            }
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(8.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color.Black.copy(alpha = 0.72f))
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        ) {
                            Text("Tap to Expand 🔍", color = NeonCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                if ((message.craftType == "VIDEO" || message.craftType == "STORYBOARD") && !message.craftPayload.isNullOrBlank()) {
                    VideoPlayerCard(jsonPayload = message.craftPayload, onExpand = onImageClick)
                }
                if (message.craftType == "SONG" && !message.craftPayload.isNullOrBlank()) {
                    SongPlayerCard(jsonPayload = message.craftPayload)
                }
                if (message.craftType == "3D") {
                    ThreeDModelCard(craftPayload = message.craftPayload, title = "3D Interactive Hologram")
                }
                if ((message.craftType == "SCHEDULED_ROUTINE" || message.craftType == "SCHEDULED_CALL" ||
                            message.craftType == "SCHEDULED_MESSAGE" || message.craftType == "SCHEDULED_REMINDER") &&
                    !message.craftPayload.isNullOrBlank()
                ) {
                    ScheduledRoutineBannerCard(jsonPayload = message.craftPayload)
                }
                if (message.craftType == "PDF_DOWNLOAD" && !message.craftPayload.isNullOrBlank()) {
                    PdfDocumentDownloadCard(filePath = message.craftPayload)
                }
                if (message.craftType == "CYBER_TERMINAL") {
                    CyberTerminalCard(initialCommand = message.craftPayload)
                }
                if (message.craftType == "GITHUB_PLUGIN" && !message.craftPayload.isNullOrBlank()) {
                    GitHubPluginCard(jsonPayload = message.craftPayload, onRunPluginPrompt = onRunPluginPrompt)
                }

                MarkdownCodeContentView(
                    content = message.content,
                    onCopyCode = { codeToCopy ->
                        AndroidHardeningHelper.copyWithSensitivityProtection(
                            context = context,
                            label = "Ayra AI Code",
                            text = codeToCopy,
                            isSensitive = true,
                            autoClearMs = if (AyraPreferences.isClipboardAutoClearEnabled(context)) 60_000L else 0L
                        )
                        Toast.makeText(context, "Code copied 📋", Toast.LENGTH_SHORT).show()
                    }
                )

                if (isUser) {
                    Row(
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onCopy() }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy question", tint = TextSecondary, modifier = Modifier.size(16.dp))
                        }
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(NeonCyan.copy(alpha = 0.12f))
                                .clickable { onEdit(message.content) }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                .testTag("edit_question_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Icon(Icons.Default.Edit, contentDescription = "Edit Question", tint = NeonCyan, modifier = Modifier.size(14.dp))
                                Text(
                                    text = "Edit",
                                    color = NeonCyan,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (onDelete != null) {
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onDelete() }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                    .testTag("delete_user_message_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Delete message", tint = TextSecondary, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                } else {
                    val isErrorBubble = message.content.trimStart().startsWith("⚠️")
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).clip(RoundedCornerShape(8.dp)).clickable { onCopy() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy", tint = TextSecondary, modifier = Modifier.size(16.dp))
                        }
                        Box(
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).clip(RoundedCornerShape(8.dp)).clickable { onSpeak() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = "Listen", tint = NeonCyan, modifier = Modifier.size(17.dp))
                        }
                        Box(
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).clip(RoundedCornerShape(8.dp)).clickable { onEdit(message.content) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = "Edit Note", tint = NeonPurple, modifier = Modifier.size(16.dp))
                        }
                        if (onRegenerate != null) {
                            Box(
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).clip(RoundedCornerShape(8.dp)).clickable { onRegenerate() }.testTag("regenerate_message_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = "Regenerate", tint = NeonCyan, modifier = Modifier.size(17.dp))
                            }
                        }
                        if (onDelete != null) {
                            Box(
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).clip(RoundedCornerShape(8.dp)).clickable { onDelete() }.testTag("delete_message_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Delete message", tint = TextSecondary, modifier = Modifier.size(17.dp))
                            }
                        }
                        if (isErrorBubble) {
                            Row(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFF1E293B))
                                    .border(0.8.dp, NeonRose.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
                                    .clickable {
                                        AndroidHardeningHelper.copyWithSensitivityProtection(
                                            context = context,
                                            label = "Ayra AI Diagnostic",
                                            text = message.content,
                                            isSensitive = false,
                                            autoClearMs = 0L
                                        )
                                        Toast.makeText(context, "Diagnostic copied! 📋", Toast.LENGTH_SHORT).show()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                                    .testTag("copy_diagnostic_button"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Default.ContentCopy, contentDescription = "Copy Diagnostic", tint = NeonRose, modifier = Modifier.size(13.dp))
                                Text("Copy Diagnostic", color = NeonRose, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ScheduledRoutineBannerCard(jsonPayload: String) {
    val data = remember(jsonPayload) {
        try {
            JSONObject(jsonPayload)
        } catch (_: Exception) {
            null
        }
    }
    val taskType = data?.optString("taskType", "ROUTINE") ?: "ROUTINE"
    val recipient = data?.optString("recipient", "Friend") ?: "Friend"
    val targetApp = data?.optString("targetApp", "WhatsApp") ?: "WhatsApp"
    val time = data?.optString("time", "12:00 AM") ?: "12:00 AM"
    val phone = data?.optString("phone", "") ?: ""
    val spokenMessage = data?.optString("spokenMessage", "") ?: ""
    val reminder = data?.optString("reminder", "") ?: ""
    val message = data?.optString("message", "") ?: ""

    val isCall = taskType == "CALL" || targetApp.equals("CALL", ignoreCase = true)
    val isReminder = taskType == "REMINDER" || targetApp.equals("REMINDER", ignoreCase = true)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(
                Brush.linearGradient(
                    when {
                        isCall -> listOf(Color(0xFF0F172A), Color(0xFF1E1B4B))
                        isReminder -> listOf(Color(0xFF2E1065), Color(0xFF0F172A))
                        else -> listOf(Color(0xFF0D2520), Color(0xFF0A1526))
                    }
                )
            )
            .border(
                1.2.dp,
                Brush.linearGradient(
                    when {
                        isCall -> listOf(NeonCyan, NeonPurple)
                        isReminder -> listOf(Color(0xFFFFD700), NeonRose)
                        else -> listOf(NeonGreen, NeonCyan)
                    }
                ),
                RoundedCornerShape(14.dp)
            )
            .padding(12.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(if (isCall) NeonCyan else if (isReminder) Color(0xFFFFD700) else NeonGreen))
                    Text(
                        text = if (isCall) "VOICE CALL ARMED" else if (isReminder) "REMINDER ARMED" else "SCHEDULED MESSAGE ARMED",
                        color = if (isCall) NeonCyan else if (isReminder) Color(0xFFFFD700) else NeonGreen,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.8.sp
                    )
                }
                Box(modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(NeonCyan.copy(alpha = 0.2f)).padding(horizontal = 6.dp, vertical = 2.dp)) {
                    Text(
                        text = if (isCall) "PHONE CALL" else if (isReminder) "REMINDER" else targetApp.uppercase(),
                        color = NeonCyan,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (isCall) {
                Text("📞 কল প্রাপক: $recipient ${if (phone.isNotBlank()) "($phone)" else ""} • সময়: $time", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                if (spokenMessage.isNotBlank()) {
                    Text("🎙️ কলে যে বার্তাটি বলবে: \"$spokenMessage\"", color = NeonCyan, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
                Text("🛡️ মোবাইল স্লিপ বা লক থাকলেও AlarmManager অ্যালার্ম বাজিয়ে বার্তাটি মনে করিয়ে দেবে এবং এক-ট্যাপ ডায়ালার (ACTION_DIAL) নোটিফিকেশন দেখাবে।", color = TextSecondary, fontSize = 11.sp, lineHeight = 15.sp)
            } else if (isReminder) {
                Text("⏰ রিমাইন্ডার সময়: $time", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                if (reminder.isNotBlank()) {
                    Text("📌 কাজ: \"$reminder\"", color = Color(0xFFFFD700), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
                Text("🔔 নির্ধারিত সময়ে রিংটোন বাজিয়ে এবং ভয়েস অ্যাসিস্ট্যান্টের মাধ্যমে স্পষ্ট কণ্ঠে আপনাকে কাজটি মনে করিয়ে দেওয়া হবে।", color = TextSecondary, fontSize = 11.sp, lineHeight = 15.sp)
            } else {
                Text("🎯 প্রাপক: $recipient ${if (phone.isNotBlank()) "($phone)" else ""} • সময়: $time", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                if (message.isNotBlank()) {
                    Text("✉️ বার্তা: \"$message\"", color = NeonGreen, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
                Text("🔔 নির্ধারিত সময়ে AlarmManager আপনাকে মনে করিয়ে দেবে এবং এক-ট্যাপে মেসেজ রিভিউ ও পাঠানোর নোটিফিকেশন দেখাবে।", color = TextSecondary, fontSize = 11.sp, lineHeight = 15.sp)
            }
        }
    }
}

@Composable
fun MarkdownCodeContentView(
    content: String,
    onCopyCode: (String) -> Unit
) {
    RichMarkdownView(
        content = content,
        onCopyCode = onCopyCode,
        modifier = Modifier.fillMaxWidth()
    )
}
