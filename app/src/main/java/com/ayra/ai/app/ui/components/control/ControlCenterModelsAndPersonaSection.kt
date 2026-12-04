package com.ayra.ai.app.ui.components.control

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ayra.ai.app.ai.providers.ExternalAiProviders
import com.ayra.ai.app.ai.providers.ModelTier
import com.ayra.ai.app.data.AyraPreferences
import com.ayra.ai.app.ui.components.GitHubPluginHubSection
import com.ayra.ai.app.ui.components.ProviderKeysSection
import com.ayra.ai.app.ui.theme.GlassSurfaceDark
import com.ayra.ai.app.ui.theme.NeonCyan
import com.ayra.ai.app.ui.theme.NeonGreen
import com.ayra.ai.app.ui.theme.NeonRose
import com.ayra.ai.app.ui.theme.TextPrimary
import com.ayra.ai.app.ui.theme.TextSecondary
import com.ayra.ai.app.voice.CrisisDetector
import com.ayra.ai.app.voice.UserSentiment
import java.util.Locale

@Composable
internal fun ControlCenterModelsAndProvidersSection(
    context: Context,
    selectedModelTier: String,
    isKeySectionExpanded: Boolean,
    onToggleKeySection: () -> Unit,
    onModelTierChange: (String) -> Unit,
    onSelectPrompt: (String) -> Unit,
    onDismiss: () -> Unit,
    onQuickFeedback: (String) -> Unit
) {
    Text(
        text = "⚡ AI Model Selection / স্পিড বনাম রিজনিং ডেপথ",
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Bold,
        color = NeonCyan,
        fontSize = 13.sp
    )

    val coreTiers = remember {
        listOf(
            ModelTier.AUTO,
            ModelTier.OMNI_ROUTE,
            ModelTier.GEMINI_FLASH,
            ModelTier.GEMINI_PRO,
            ModelTier.OPENROUTER_DEEPSEEK,
            ModelTier.OPEN_WEIGHTS
        )
    }

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        coreTiers.forEach { tier ->
            val isSelected = ModelTier.canonicalizeId(selectedModelTier) == tier.id
            val tierColor = Color(tier.accentColorHex)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (isSelected) tierColor.copy(alpha = 0.16f) else GlassSurfaceDark)
                    .border(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) tierColor else Color(0x2200FFFF),
                        shape = RoundedCornerShape(14.dp)
                    )
                    .clickable {
                        onModelTierChange(tier.id)
                        onQuickFeedback("মডেল সক্রিয়: ${tier.displayName}")
                    }
                    .padding(12.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (isSelected) Icons.Default.RadioButtonChecked else Icons.Default.RadioButtonUnchecked,
                            contentDescription = null,
                            tint = if (isSelected) tierColor else TextSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = tier.displayName,
                                color = if (isSelected) tierColor else TextPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp
                            )
                            Text(text = tier.providerName, color = TextSecondary, fontSize = 10.5.sp)
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFF1E283F))
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text(text = tier.speedLabel, color = NeonCyan, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(tierColor.copy(alpha = 0.2f))
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text(text = tier.reasoningLabel, color = tierColor, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    Text(
                        text = tier.description,
                        color = TextSecondary,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        modifier = Modifier.padding(start = 28.dp)
                    )
                }
            }
        }
    }

    var activationRevision by remember { mutableStateOf(0) }
    val providersEngine = remember(isKeySectionExpanded, activationRevision) { ExternalAiProviders(context) }
    val activeChannels = remember(isKeySectionExpanded, activationRevision) { providersEngine.getActiveChannels() }
    val reliablyConfiguredChannels = remember(activeChannels, isKeySectionExpanded, activationRevision) {
        val hasPollinationsKey = AyraPreferences.getPollinationsKey(context).isNotBlank()
        activeChannels.filter {
            it.provider != com.ayra.ai.app.ai.providers.AiProviderType.POLLINATIONS_FREE || hasPollinationsKey
        }
    }
    val savedCount = remember(isKeySectionExpanded, activationRevision) { providersEngine.getSavedKeyProvidersIgnoringConsent().size }
    val hasConsent = remember(isKeySectionExpanded, activationRevision) { AyraPreferences.hasExternalAiConsent(context) }
    val isLocalOnly = remember(isKeySectionExpanded, activationRevision) { AyraPreferences.isLocalOnlyAiModeEnabled(context) }
    val freePoolOn = remember(isKeySectionExpanded, activationRevision) { AyraPreferences.isFreeAiPoolEnabled(context) }
    val fbReady = remember(isKeySectionExpanded, activationRevision) { com.ayra.ai.app.ai.FirebaseAiEngine.isAvailable(context) }
    val reliableCount = reliablyConfiguredChannels.size + if (fbReady) 1 else 0
    val isMultiAiReady = reliableCount > 0 || activeChannels.isNotEmpty()

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (isMultiAiReady) Color(0x1A00FF7F) else GlassSurfaceDark)
            .border(
                1.dp,
                if (isMultiAiReady) NeonGreen.copy(alpha = 0.5f) else Color(0x2200FFFF),
                RoundedCornerShape(14.dp)
            )
            .padding(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.VpnKey,
                    contentDescription = null,
                    tint = if (isMultiAiReady) NeonGreen else NeonCyan,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            reliableCount > 0 -> "🟢 Built-in AI ও এনসেম্বল সক্রিয় ($reliableCount ইঞ্জিন)"
                            activeChannels.isNotEmpty() -> "🟡 কমিউনিটি পুল সক্রিয় (অপশনাল কী সাপোর্ট)"
                            savedCount > 0 && !hasConsent -> "🟠 $savedCount কী সেভ করা আছে • Cloud Consent অন করুন"
                            else -> "⚠️ কোনো AI চ্যানেল সক্রিয় নেই"
                        },
                        color = if (isMultiAiReady) NeonGreen else NeonCyan,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.5.sp
                    )
                    Text(
                        text = when {
                            reliableCount > 0 -> "জিরো-কনফিগ Firebase AI, Google Search, Live News ও Multi-Wiki সক্রিয়"
                            savedCount > 0 && !hasConsent -> "নিচের ১-ট্যাপ বাটন চাপলেই আপনার সেভ করা সব AI ও Live Search চালু হবে"
                            else -> "নিচের ১-ট্যাপ বাটনে ক্লিক করলেই সব AI ও Live Search একসাথে চালু হবে"
                        },
                        color = TextSecondary,
                        fontSize = 10.5.sp
                    )
                }

                Button(
                    onClick = onToggleKeySection,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E283F)),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        text = if (isKeySectionExpanded) "হাইড" else "অপশনাল কী",
                        color = NeonCyan,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (isLocalOnly || !hasConsent || !freePoolOn) {
                Button(
                    onClick = {
                        AyraPreferences.setLocalOnlyAiModeEnabled(context, false)
                        AyraPreferences.setExternalAiConsent(context, true)
                        AyraPreferences.setFreeAiPoolEnabled(context, true)
                        ExternalAiProviders.clearDynamicModelCache(null)
                        com.ayra.ai.app.ai.UnifiedAiEngine.clearCache()
                        com.ayra.ai.app.ai.providers.AiModelRegistry.refreshConfigurationStates(context)
                        activationRevision++
                        onQuickFeedback("সব Active AI ও Live Search চালু হয়েছে ⚡")
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = NeonCyan),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("control_enable_all_ai_button")
                ) {
                    Text(
                        text = "সব AI ও Live Search চালু করুন (1-Tap) ⚡",
                        color = Color.Black,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (isKeySectionExpanded) {
                ProviderKeysSection(
                    context = context,
                    modifier = Modifier.padding(top = 8.dp),
                    externalRefreshTick = activationRevision,
                    onActivationChanged = { activationRevision++ }
                )
            }
        }
    }

    var showPluginHub by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(GlassSurfaceDark)
            .border(1.dp, Color(0x2200FFFF), RoundedCornerShape(12.dp))
            .clickable { showPluginHub = !showPluginHub }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "🧩 GitHub Plugins & Extensions",
            color = NeonCyan,
            fontWeight = FontWeight.Bold,
            fontSize = 12.5.sp
        )
        Text(
            text = if (showPluginHub) "Hide ▲" else "Manage ▼",
            color = TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
    if (showPluginHub) {
        GitHubPluginHubSection(
            context = context,
            onUsePluginPrompt = { prompt ->
                onSelectPrompt(prompt)
                onDismiss()
            },
            onQuickFeedback = onQuickFeedback
        )
    }
}

@Composable
internal fun ControlCenterPrivacySummaryCard(
    onOpenSecurityCenter: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "🛡️ Device Privacy & Security",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = NeonCyan,
            fontSize = 13.sp
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(GlassSurfaceDark)
                .border(1.2.dp, Color(0x2200FFFF), RoundedCornerShape(14.dp))
                .padding(14.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(NeonCyan.copy(alpha = 0.2f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(imageVector = Icons.Default.Security, contentDescription = null, tint = NeonCyan, modifier = Modifier.size(20.dp))
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Device Privacy & Security", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                        Text("Transparent local execution & direct TLS AI requests", color = TextSecondary, fontSize = 10.5.sp)
                    }
                }

                Text(
                    text = "• Local Vault: SQLCipher database & AES-256-GCM encrypted file vault.\n• ActionGate: Calls, SMS & AI tool calls require explicit user policy checks.\n• E2EE & Zero-Trust: Keystore hardware keys, anti-SSRF, biometric lock & encrypted backups.",
                    color = TextSecondary,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF0F172A))
                        .padding(10.dp)
                )

                if (onOpenSecurityCenter != null) {
                    Button(
                        onClick = {
                            onDismiss()
                            onOpenSecurityCenter()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = NeonCyan.copy(alpha = 0.2f)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("open_security_center_button")
                    ) {
                        Icon(imageVector = Icons.Default.Lock, contentDescription = null, tint = NeonCyan, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Open Zero-Trust Security Center", color = NeonCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ControlCenterPersonaSection(
    context: Context,
    currentPersona: String,
    showCompanionAgeGateDialog: Boolean,
    onShowAgeGateChange: (Boolean) -> Unit,
    onPersonaChange: (String) -> Unit,
    onQuickFeedback: (String) -> Unit
) {
    Text(
        text = "🎭 AI Persona / সহকারীর আচরণ ও ব্যক্তিত্ব",
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Bold,
        color = NeonCyan,
        fontSize = 13.sp
    )

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val isNeutral = currentPersona == "AI_ASSISTANT" || currentPersona == "PROFESSIONAL"
        Box(
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(if (isNeutral) NeonCyan.copy(alpha = 0.22f) else GlassSurfaceDark)
                .border(1.2.dp, if (isNeutral) NeonCyan else Color(0x3300FFFF), RoundedCornerShape(14.dp))
                .clickable {
                    onPersonaChange("AI_ASSISTANT")
                    onQuickFeedback("🤖 AI Assistant Mode সক্রিয় করা হলো!")
                }
                .padding(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Settings, contentDescription = null, tint = NeonCyan, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("AI Assistant", color = if (isNeutral) NeonCyan else TextPrimary, fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                }
                Text(
                    text = "নির্ভরযোগ্য ও সরাসরি পেশাদার সহকারী। কোডিং, গবেষণা ও দৈনন্দিন কাজের জন্য ডিফল্ট মোড।",
                    color = TextSecondary,
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp
                )
            }
        }

        val isGf = currentPersona == "GF_COMPANION"
        Box(
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(if (isGf) NeonRose.copy(alpha = 0.22f) else GlassSurfaceDark)
                .border(1.2.dp, if (isGf) NeonRose else Color(0x33FF007F), RoundedCornerShape(14.dp))
                .clickable {
                    if (AyraPreferences.isCompanionAgeVerified(context)) {
                        onPersonaChange("GF_COMPANION")
                        onQuickFeedback("💖 Companion Mode (18+) সক্রিয় করা হলো!")
                    } else {
                        onShowAgeGateChange(true)
                    }
                }
                .padding(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Favorite, contentDescription = null, tint = NeonRose, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Companion (18+)", color = if (isGf) NeonRose else TextPrimary, fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                }
                Text(
                    text = "আন্তরিক ও যত্নশীল কথোপকথন মোড (১৮+ বছর বয়সীদের জন্য ঐচ্ছিক অপ্ট-ইন)।",
                    color = TextSecondary,
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp
                )
            }
        }
    }

    if (showCompanionAgeGateDialog) {
        AlertDialog(
            onDismissRequest = { onShowAgeGateChange(false) },
            title = { Text("18+ Companion Persona Confirmation", color = TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "Companion Mode uses affectionate, personal conversational tones intended only for adults (18+). Please confirm you are 18 or older to enable this optional persona.",
                    color = TextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        AyraPreferences.setCompanionAgeVerified(context, true)
                        onShowAgeGateChange(false)
                        onPersonaChange("GF_COMPANION")
                        onQuickFeedback("💖 Companion Mode (18+) সক্রিয় করা হলো!")
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("confirm_18_plus_companion_button")
                ) {
                    Text("Confirm 18+ & Enable")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { onShowAgeGateChange(false) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Keep Neutral AI", color = TextSecondary)
                }
            },
            containerColor = Color(0xFF131B2E)
        )
    }
}

@Composable
internal fun ControlCenterVoiceSentimentAndLanguageSection(
    context: Context,
    currentSentiment: UserSentiment,
    dynamicVoiceModulationEnabled: Boolean,
    onToggleDynamicVoiceModulation: (Boolean) -> Unit,
    selectedSentimentLock: UserSentiment?,
    onSentimentLockChange: (UserSentiment?) -> Unit,
    onTestSentimentVoice: (UserSentiment) -> Unit,
    lockScreenWakeEnabled: Boolean,
    onLockScreenWakeChange: (Boolean) -> Unit,
    wakeWordEnabled: Boolean,
    onWakeWordToggle: (Boolean) -> Unit,
    selectedLanguage: String,
    onLanguageChange: (String) -> Unit,
    onQuickFeedback: (String) -> Unit
) {
    Text(
        text = "🎭 Dynamic Voice Tone & Sentiment / কণ্ঠের সুর ও আবেগ রূপান্তর",
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Bold,
        color = NeonRose,
        fontSize = 13.sp
    )

    var autoSpeakEnabled by remember { mutableStateOf(AyraPreferences.isAutoSpeakEnabled(context)) }
    SettingToggleRow(
        icon = Icons.AutoMirrored.Filled.VolumeUp,
        title = "Auto-Speak AI Replies (Default OFF)",
        subtitle = "বন্ধ থাকলে আয়রা উত্তর লিখবে কিন্তু নিজে থেকে স্পিকার অন করবে না; চাইলে বাবলের স্পিকার আইকনে ট্যাপ করে শুনুন",
        checked = autoSpeakEnabled,
        onCheckedChange = {
            autoSpeakEnabled = it
            AyraPreferences.setAutoSpeakEnabled(context, it)
            onQuickFeedback(if (it) "🔊 অটো ভয়েস উত্তর চালু হয়েছে" else "🔇 অটো স্পিকার বন্ধ রাখা হলো")
        },
        modifier = Modifier.testTag("toggle_auto_speak")
    )

    SettingToggleRow(
        icon = Icons.Default.RecordVoiceOver,
        title = "Dynamic Voice Modulation",
        subtitle = "ইউজারের আবেগ (ভালোবাসা, কষ্ট, আনন্দ, ক্ষোভ) অনুযায়ী কণ্ঠের সুর, পিচ ও গতি রূপান্তর করবে",
        checked = dynamicVoiceModulationEnabled,
        onCheckedChange = {
            onToggleDynamicVoiceModulation(it)
            onQuickFeedback(if (it) "🎭 Dynamic Voice Modulation সক্রিয়" else "স্বাভাবিক কণ্ঠে স্থিতিশীল করা হলো")
        }
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(currentSentiment.glowColorHex).copy(alpha = 0.12f))
            .border(1.2.dp, Color(currentSentiment.glowColorHex).copy(alpha = 0.6f), RoundedCornerShape(14.dp))
            .padding(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text = currentSentiment.emoji, fontSize = 20.sp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(currentSentiment.displayName, color = Color(currentSentiment.glowColorHex), fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                        Text(currentSentiment.bengaliName, color = TextSecondary, fontSize = 11.sp)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xFF1E283F)).padding(horizontal = 6.dp, vertical = 2.dp)) {
                        Text("Pitch ${String.format(Locale.US, "%.2f", currentSentiment.pitch)}x", color = NeonCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    Box(modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xFF1E283F)).padding(horizontal = 6.dp, vertical = 2.dp)) {
                        Text("Rate ${String.format(Locale.US, "%.2f", currentSentiment.speechRate)}x", color = NeonRose, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            Text(currentSentiment.description, color = TextSecondary, fontSize = 11.5.sp, lineHeight = 15.sp)

            Button(
                onClick = {
                    onTestSentimentVoice(currentSentiment)
                    onQuickFeedback("🔊 টেস্টিং ভয়েস: ${currentSentiment.displayName}")
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(currentSentiment.glowColorHex).copy(alpha = 0.25f)),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, tint = Color(currentSentiment.glowColorHex), modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Test This Voice Tone (কণ্ঠে শুনে দেখুন) 🔊", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }

    var showToneGrid by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(GlassSurfaceDark)
            .border(1.dp, Color(0x2200FFFF), RoundedCornerShape(10.dp))
            .clickable { showToneGrid = !showToneGrid }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "🎵 Voice Moods (Test / Lock)",
            color = TextSecondary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium
        )
        Text(
            text = if (showToneGrid) "Hide ▲" else "10 Moods ▼",
            color = NeonCyan,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
    }

    if (selectedSentimentLock != null) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(NeonCyan.copy(alpha = 0.2f))
                .clickable {
                    onSentimentLockChange(null)
                    onQuickFeedback("⚡ স্বয়ংক্রিয় আবেগ সনাক্তকরণ সক্রিয় করা হলো")
                }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("🔒 Locked to: ${selectedSentimentLock.displayName}", color = NeonCyan, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
            Text("Reset to Auto Dynamic ⚡", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
    }

    if (showToneGrid) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            UserSentiment.entries.chunked(2).forEach { rowSentiments ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    rowSentiments.forEach { sentiment ->
                        val isSelected = (selectedSentimentLock == sentiment) || (selectedSentimentLock == null && currentSentiment == sentiment)
                        val chipColor = Color(sentiment.glowColorHex)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSelected) chipColor.copy(alpha = 0.22f) else GlassSurfaceDark)
                                .border(1.dp, if (isSelected) chipColor else Color(0x2200FFFF), RoundedCornerShape(10.dp))
                                .clickable {
                                    onSentimentLockChange(sentiment)
                                    onTestSentimentVoice(sentiment)
                                    onQuickFeedback("${sentiment.emoji} ${sentiment.displayName} লক ও টেস্ট করা হলো!")
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(text = sentiment.emoji, fontSize = 14.sp)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Column {
                                        Text(
                                            text = sentiment.displayName.substringBefore(" &"),
                                            color = if (isSelected) chipColor else TextPrimary,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text("${String.format(Locale.US, "%.2f", sentiment.pitch)}x", color = TextSecondary, fontSize = 9.sp)
                                    }
                                }
                                Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = "Test", tint = if (isSelected) chipColor else TextSecondary, modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    Spacer(modifier = Modifier.height(4.dp))

    Text(
        text = "🎙️ Voice Wake & Lock Screen / লক স্ক্রিন ও ভয়েস সেটিংস",
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Bold,
        color = NeonCyan,
        fontSize = 13.sp
    )

    SettingToggleRow(
        icon = Icons.Default.Lock,
        title = "Lock Screen Wake ('Ayra')",
        subtitle = "ফোন লক থাকলেও 'Ayra' বললেই সহকারী অন হবে",
        checked = lockScreenWakeEnabled,
        onCheckedChange = {
            onLockScreenWakeChange(it)
            AyraPreferences.setLockScreenWakeEnabled(context, it)
            onQuickFeedback(if (it) "Lock Screen Wake Enabled 🔓" else "Lock Screen Wake Disabled")
        }
    )

    var showWakeWordConsentDialog by remember { mutableStateOf(false) }

    SettingToggleRow(
        icon = Icons.Default.Mic,
        title = "Always-On Voice Trigger",
        subtitle = "গুগল বা সিরি-র মত 'Ayra' ডাকলে স্বয়ংক্রিয় সক্রিয়",
        checked = wakeWordEnabled,
        onCheckedChange = { enable ->
            if (enable) {
                showWakeWordConsentDialog = true
            } else {
                onWakeWordToggle(false)
                onQuickFeedback("Voice Trigger Disabled")
            }
        }
    )

    if (showWakeWordConsentDialog) {
        AlertDialog(
            onDismissRequest = { showWakeWordConsentDialog = false },
            title = { Text("Enable Always-On Voice Trigger?", color = TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "Continuous wake-word listening keeps Android speech recognition active while the app is open, increasing battery consumption and microphone usage.",
                    color = TextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showWakeWordConsentDialog = false
                        onWakeWordToggle(true)
                        onQuickFeedback("Voice Trigger Enabled 🎙️")
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("confirm_wake_word_button")
                ) {
                    Text("Confirm & Enable")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showWakeWordConsentDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Cancel", color = TextSecondary)
                }
            },
            containerColor = Color(0xFF131B2E)
        )
    }

    Text(
        text = "🗣️ Voice Language / কথা বলার ভাষা",
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Bold,
        color = NeonCyan,
        fontSize = 13.sp
    )

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("Auto" to "🌐 Auto", "bn" to "বাংলা", "hi" to "हिन्दी", "en" to "English").forEach { (code, label) ->
            val isSelected = selectedLanguage == code
            Box(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isSelected) NeonCyan.copy(alpha = 0.25f) else Color(0xFF131B2E))
                    .border(1.dp, if (isSelected) NeonCyan else Color(0x2200FFFF), RoundedCornerShape(10.dp))
                    .clickable {
                        onLanguageChange(code)
                        AyraPreferences.setPreferredLanguage(context, code)
                        onQuickFeedback("Language preference: $label")
                    }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    color = if (isSelected) NeonCyan else TextSecondary,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                    fontSize = 12.sp
                )
            }
        }
    }

    var selectedRegionCode by remember { mutableStateOf(AyraPreferences.getCrisisRegion(context)) }
    Text(
        text = "🆘 Crisis Helpline Region / জরুরি হেল্পলাইন অঞ্চল",
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Bold,
        color = NeonCyan,
        fontSize = 13.sp
    )

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(
            CrisisDetector.CrisisRegion.AUTO,
            CrisisDetector.CrisisRegion.INDIA,
            CrisisDetector.CrisisRegion.BANGLADESH,
            CrisisDetector.CrisisRegion.US_CA,
            CrisisDetector.CrisisRegion.UK
        ).forEach { region ->
            val isSelected = selectedRegionCode.equals(region.code, ignoreCase = true)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isSelected) NeonCyan.copy(alpha = 0.25f) else Color(0xFF131B2E))
                    .border(1.dp, if (isSelected) NeonCyan else Color(0x2200FFFF), RoundedCornerShape(10.dp))
                    .clickable {
                        selectedRegionCode = region.code
                        AyraPreferences.setCrisisRegion(context, region.code)
                        onQuickFeedback("Crisis helpline region: ${region.label}")
                    }
                    .testTag("crisis_region_${region.code.lowercase(Locale.ROOT)}"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = region.code,
                    color = if (isSelected) NeonCyan else TextSecondary,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                    fontSize = 11.sp
                )
            }
        }
    }
}
