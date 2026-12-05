package com.ayra.ai.app.ui.components

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.ayra.ai.app.ai.providers.AiProviderType
import com.ayra.ai.app.ai.providers.ExternalAiProviders
import com.ayra.ai.app.data.AyraPreferences

private fun invalidateNvidiaNim(context: Context, onKeyChanged: () -> Unit) {
    ExternalAiProviders.clearDynamicModelCache(AiProviderType.NVIDIA_NIM)
    com.ayra.ai.app.ai.UnifiedAiEngine.clearCache()
    com.ayra.ai.app.ai.providers.AiModelRegistry.refreshConfigurationStates(context)
    runCatching { ExternalAiProviders(context).circuitBreaker.resetProvider(AiProviderType.NVIDIA_NIM) }
    onKeyChanged()
}

@Composable
fun NvidiaNimMultiKeySection(
    context: Context,
    hasExternalConsent: Boolean = AyraPreferences.hasExternalAiConsent(context),
    isLocalOnly: Boolean = AyraPreferences.isLocalOnlyAiModeEnabled(context),
    editsLocked: Boolean = false,
    onKeyChanged: () -> Unit = {}
) {
    val activeKey = AyraPreferences.getNvidiaKey(context)
    val badgeLabel = when {
        activeKey.isBlank() -> "Not set"
        isLocalOnly -> "Local-Only Blocked"
        !hasExternalConsent -> "Enable Consent"
        else -> "Active ✓"
    }

    SpecializedIntegrationKeyCard(
        context = context,
        title = "NVIDIA NIM Unified API Key (All Models)",
        description = "Single nvapi-... key powers Llama 3.3 70B Instruct plus MiniMax M3.1 Flash, GLM 5.3 Flash, Meta Muse 30B, and Gemma 4 31B.",
        portalLabel = "NVIDIA Build",
        portalUrl = "https://build.nvidia.com",
        icon = Icons.Default.Key,
        initialKey = activeKey,
        placeholder = "nvapi-...",
        testTagPrefix = "nim_unified",
        statusBadgeOverride = badgeLabel,
        editsLocked = editsLocked,
        onSave = {
            AyraPreferences.setNvidiaKey(context, it)
            AyraPreferences.setNvidiaMinimaxKey(context, "")
            AyraPreferences.setNvidiaGlmKey(context, "")
            AyraPreferences.setNvidiaMuseKey(context, "")
            AyraPreferences.setNvidiaGemmaKey(context, "")
            invalidateNvidiaNim(context, onKeyChanged)
        },
        onClear = {
            AyraPreferences.setNvidiaKey(context, "")
            AyraPreferences.setNvidiaMinimaxKey(context, "")
            AyraPreferences.setNvidiaGlmKey(context, "")
            AyraPreferences.setNvidiaMuseKey(context, "")
            AyraPreferences.setNvidiaGemmaKey(context, "")
            invalidateNvidiaNim(context, onKeyChanged)
        },
        onTest = { key ->
            ExternalAiProviders(context).testProviderConnection(
                AiProviderType.NVIDIA_NIM,
                customKey = key,
                customModel = ExternalAiProviders.NVIDIA_LLAMA_MODEL
            )
        }
    )
}

@Composable
fun FreeAiPoolCard(
    context: Context,
    hasExternalConsent: Boolean = AyraPreferences.hasExternalAiConsent(context),
    isLocalOnly: Boolean = AyraPreferences.isLocalOnlyAiModeEnabled(context),
    editsLocked: Boolean = false,
    externalRefreshTick: Int = 0,
    onChanged: () -> Unit = {}
) {
    var freePoolEnabled by remember { mutableStateOf(AyraPreferences.isFreeAiPoolEnabled(context)) }
    var pollinationsKeyInput by remember { mutableStateOf(AyraPreferences.getPollinationsKey(context)) }
    var isKeyVisible by remember { mutableStateOf(false) }
    var keySavedMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(externalRefreshTick, hasExternalConsent, isLocalOnly) {
        freePoolEnabled = AyraPreferences.isFreeAiPoolEnabled(context)
        pollinationsKeyInput = AyraPreferences.getPollinationsKey(context)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Global Free AI Pool (Auto-Active) 🌐",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = when {
                            isLocalOnly && freePoolEnabled -> "Enabled, but Local-Only Privacy Mode blocks cloud requests."
                            freePoolEnabled && !hasExternalConsent -> "Paused — enable External Cloud AI Consent above to activate."
                            freePoolEnabled && pollinationsKeyInput.isNotBlank() -> "Active with Pollinations API key ✓ GPT/OSS, Qwen Coder & DeepSeek via gen.pollinations.ai."
                            freePoolEnabled -> "Active ✓ Pollinations pool ready (optional API key recommended at enter.pollinations.ai for higher quotas)."
                            else -> "Optional multi-AI fallback endpoints via gen.pollinations.ai when External Cloud AI is active."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = freePoolEnabled,
                    enabled = !editsLocked,
                    onCheckedChange = {
                        freePoolEnabled = it
                        AyraPreferences.setFreeAiPoolEnabled(context, it)
                        ExternalAiProviders.clearDynamicModelCache(AiProviderType.POLLINATIONS_FREE)
                        com.ayra.ai.app.ai.UnifiedAiEngine.clearCache()
                        com.ayra.ai.app.ai.providers.AiModelRegistry.refreshConfigurationStates(context)
                        onChanged()
                    },
                    colors = SwitchDefaults.colors(checkedThumbColor = MaterialTheme.colorScheme.primary)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = pollinationsKeyInput,
                    onValueChange = { if (!editsLocked) pollinationsKeyInput = it },
                    readOnly = editsLocked,
                    enabled = !editsLocked,
                    modifier = Modifier.weight(1f).testTag("pollinations_api_key_input"),
                    placeholder = { Text("Optional Pollinations key (enter.pollinations.ai)", style = MaterialTheme.typography.bodySmall) },
                    singleLine = true,
                    visualTransformation = if (isKeyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { isKeyVisible = !isKeyVisible }, modifier = Modifier.size(48.dp)) {
                            Icon(
                                imageVector = if (isKeyVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = "Toggle Pollinations key visibility",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                )
                Button(
                    onClick = {
                        AyraPreferences.setPollinationsKey(context, pollinationsKeyInput.trim())
                        ExternalAiProviders.clearDynamicModelCache(AiProviderType.POLLINATIONS_FREE)
                        com.ayra.ai.app.ai.UnifiedAiEngine.clearCache()
                        com.ayra.ai.app.ai.providers.AiModelRegistry.refreshConfigurationStates(context)
                        runCatching { ExternalAiProviders(context).circuitBreaker.resetProvider(AiProviderType.POLLINATIONS_FREE) }
                        keySavedMessage = if (pollinationsKeyInput.isBlank()) "Pollinations key cleared." else "Pollinations key saved ✓"
                        onChanged()
                    },
                    enabled = !editsLocked,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pollinations_api_key_save")
                ) {
                    Text("Save", style = MaterialTheme.typography.labelMedium)
                }
            }

            keySavedMessage?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 4.dp, start = 4.dp)
                )
            }
        }
    }
}
