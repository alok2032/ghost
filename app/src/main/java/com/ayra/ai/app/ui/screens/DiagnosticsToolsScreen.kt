package com.ayra.ai.app.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.ayra.ai.app.audio.AyraAudioSynthesizer
import com.ayra.ai.app.data.AyraPreferences
import com.ayra.ai.app.data.ChatDatabase
import com.ayra.ai.app.data.StorageHelper
import com.ayra.ai.app.data.StorageHelper.WorkspaceArtifact
import com.ayra.ai.app.ui.components.AyraDiagnosticsSection
import com.ayra.ai.app.ui.components.CyberTerminalCard
import com.ayra.ai.app.ui.components.GitHubPluginHubSection
import com.ayra.ai.app.ui.components.InAppPdfPreviewDialog
import com.ayra.ai.app.ui.components.McpServersSection
import com.ayra.ai.app.ui.components.ProviderKeysSection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ToolsSubTab(val label: String) {
    SECURITY("Security Vault"),
    NETWORK("Network & Diag"),
    KEYS("API Keys Vault"),
    WORKSPACE("Files & Backup"),
    TERMINAL("Cyber Terminal"),
    PLUGINS("GitHub Plugins"),
    MCP("MCP Servers")
}

@Composable
fun DiagnosticsToolsScreen(
    onRunPromptInChat: (String) -> Unit,
    onVaultWiped: () -> Unit = {},
    openFilesNonce: Int = 0,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val advancedSecurityUi by AyraPreferences.advancedSecurityUiFlow.collectAsStateWithLifecycle(
        initialValue = AyraPreferences.isAdvancedSecurityUiEnabled(context)
    )
    var lastHandledNonce by remember { mutableIntStateOf(openFilesNonce) }
    var activeTab by remember {
        mutableStateOf(if (openFilesNonce > 0 || !advancedSecurityUi) ToolsSubTab.WORKSPACE else ToolsSubTab.SECURITY)
    }
    LaunchedEffect(openFilesNonce, advancedSecurityUi) {
        if (openFilesNonce > lastHandledNonce) {
            lastHandledNonce = openFilesNonce
            activeTab = ToolsSubTab.WORKSPACE
        } else if (!advancedSecurityUi) {
            activeTab = ToolsSubTab.WORKSPACE
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (onBack != null) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.size(48.dp).testTag("tools_back_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = MaterialTheme.colorScheme.primary)
                }
            }
            Text(
                text = if (advancedSecurityUi) "Tools, Security Vault & Workspace" else "Saved Files & Backups",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
        }
        Text(
            text = if (advancedSecurityUi) {
                "Enterprise Zero-Trust Security Center, Keystore keys, workspace artifacts, safe backups, cyber terminal & plugins."
            } else {
                "Private photos, PDFs, research notes, songs, storyboards & encrypted backups stored safely on your phone."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (advancedSecurityUi) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = activeTab == ToolsSubTab.SECURITY,
                    onClick = { activeTab = ToolsSubTab.SECURITY },
                    leadingIcon = { Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Security Vault", fontSize = 12.sp) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("tools_subtab_security")
                )
                FilterChip(
                    selected = activeTab == ToolsSubTab.NETWORK,
                    onClick = { activeTab = ToolsSubTab.NETWORK },
                    leadingIcon = { Icon(Icons.Default.NetworkCheck, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Network & Diag", fontSize = 12.sp) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("tools_subtab_network")
                )
                FilterChip(
                    selected = activeTab == ToolsSubTab.KEYS,
                    onClick = { activeTab = ToolsSubTab.KEYS },
                    leadingIcon = { Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Keys", fontSize = 12.sp) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("tools_subtab_keys")
                )
                FilterChip(
                    selected = activeTab == ToolsSubTab.WORKSPACE,
                    onClick = { activeTab = ToolsSubTab.WORKSPACE },
                    leadingIcon = { Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Workspace", fontSize = 12.sp) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("tools_subtab_workspace")
                )
                FilterChip(
                    selected = activeTab == ToolsSubTab.TERMINAL,
                    onClick = { activeTab = ToolsSubTab.TERMINAL },
                    leadingIcon = { Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Terminal", fontSize = 12.sp) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("tools_subtab_terminal")
                )
                FilterChip(
                    selected = activeTab == ToolsSubTab.PLUGINS,
                    onClick = { activeTab = ToolsSubTab.PLUGINS },
                    leadingIcon = { Icon(Icons.Default.Extension, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Plugins", fontSize = 12.sp) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("tools_subtab_plugins")
                )
                FilterChip(
                    selected = activeTab == ToolsSubTab.MCP,
                    onClick = { activeTab = ToolsSubTab.MCP },
                    leadingIcon = { Icon(Icons.Default.Hub, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("MCP", fontSize = 12.sp) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("tools_subtab_mcp")
                )
            }
        }

        when (activeTab) {
            ToolsSubTab.SECURITY -> {
                SecurityCenterScreen(
                    onBack = null,
                    onVaultWiped = onVaultWiped,
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
            }
            ToolsSubTab.NETWORK -> {
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AyraDiagnosticsSection(context = context)
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
            ToolsSubTab.KEYS -> {
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    ProviderKeysSection(context = context)
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
            ToolsSubTab.WORKSPACE -> {
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    WorkspaceAndBackupPanel(context = context)
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
            ToolsSubTab.TERMINAL -> {
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CyberTerminalCard(
                        onClose = { activeTab = ToolsSubTab.KEYS }
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
            ToolsSubTab.PLUGINS -> {
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    GitHubPluginHubSection(
                        context = context,
                        onUsePluginPrompt = { pluginPrompt ->
                            onRunPromptInChat(pluginPrompt)
                        },
                        onQuickFeedback = { msg ->
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
            ToolsSubTab.MCP -> {
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    McpServersSection(context = context)
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
        }
    }
}

private enum class ArtifactFilterCategory(val label: String) {
    ALL("All"),
    IMAGES("Images"),
    DOCS_PDF("Docs & PDFs"),
    VAULT("Vault 🔒"),
    EXPORTS_3D("Media & 3D")
}

@Composable
internal fun WorkspaceAndBackupPanel(context: android.content.Context) {
    val scope = rememberCoroutineScope()
    val db = remember { ChatDatabase.getDatabase(context) }

    val themeMode by AyraPreferences.themeModeFlow.collectAsStateWithLifecycle(
        initialValue = AyraPreferences.getThemeMode(context)
    )
    var searchGrounding by remember { mutableStateOf(AyraPreferences.isSearchGroundingEnabled(context)) }
    val isLocalOnly = AyraPreferences.isLocalOnlyAiModeEnabled(context)
    var freePool by remember { mutableStateOf(AyraPreferences.isFreeAiPoolEnabled(context)) }
    var showFreePoolConsentDialog by remember { mutableStateOf(false) }
    var memoryEnabled by remember { mutableStateOf(AyraPreferences.isMemoryEnabled(context)) }
    var artifacts by remember { mutableStateOf<List<WorkspaceArtifact>>(emptyList()) }
    var selectedCategory by remember { mutableStateOf(ArtifactFilterCategory.ALL) }
    var backupStatus by remember { mutableStateOf<String?>(null) }

    fun reloadArtifacts() {
        scope.launch {
            artifacts = withContext(Dispatchers.IO) {
                StorageHelper.listWorkspaceArtifacts(context)
            }
        }
    }

    LaunchedEffect(Unit) {
        artifacts = withContext(Dispatchers.IO) {
            StorageHelper.listWorkspaceArtifacts(context)
        }
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val countSummary = withContext(Dispatchers.IO) {
                    val sessions = db.chatSessionDao().getAllSessionsOnce()
                    val messages = db.chatDao().getAllMessages().first()
                    val plugins = db.gitHubPluginDao().getAllPluginsSync()
                    val json = StorageHelper.exportSafeWorkspaceBackupJson(
                        context = context,
                        sessions = sessions,
                        messages = messages,
                        plugins = plugins
                    )
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    }
                    "Exported ${sessions.size} sessions, ${messages.size} messages & ${plugins.size} plugins (0 secrets included)."
                }
                backupStatus = countSummary
                Toast.makeText(context, "Key-free workspace backup exported", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val resultMsg = withContext(Dispatchers.IO) {
                    runCatching {
                        val raw = context.contentResolver.openInputStream(uri)?.use { stream ->
                            com.ayra.ai.app.data.DocumentParsers.readBoundedStream(
                                stream,
                                com.ayra.ai.app.data.DocumentParsers.MAX_BACKUP_JSON_BYTES,
                                "Workspace backup"
                            ).toString(Charsets.UTF_8)
                        }.orEmpty()
                        val payload = StorageHelper.importSafeWorkspaceBackupJson(context, raw)
                        val stats = StorageHelper.mergeWorkspaceBackupIntoDatabase(db, payload)
                        "Restored ${stats.sessionsInserted} new (${stats.sessionsMatched} matched) sessions, ${stats.messagesInserted} messages (${stats.messagesSkipped} duplicates skipped) & ${stats.pluginsUpserted} plugins."
                    }.getOrElse { err ->
                        "Restore failed: ${err.localizedMessage ?: "Invalid JSON"}"
                    }
                }
                backupStatus = resultMsg
            }
        }
    }

    var showEngineControls by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Collapsible Quick Engine & Theme Toggles (primary settings live in Appearance & AI Hub)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Quick Theme & Engine Controls",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Search Grounding: ${if (searchGrounding) "ON" else "OFF"} • Memory: ${if (memoryEnabled) "ON" else "OFF"}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp
                    )
                }
                TextButton(
                    onClick = { showEngineControls = !showEngineControls },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("workspace_quick_controls_toggle")
                ) {
                    Text(if (showEngineControls) "Hide" else "Configure", fontSize = 12.sp)
                }
            }
            if (showEngineControls) {
                Text("Material 3 Theme", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.5.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("dark" to "Dark", "light" to "Light", "system" to "System").forEach { (mode, label) ->
                        FilterChip(
                            selected = themeMode == mode,
                            onClick = { AyraPreferences.setThemeMode(context, mode) },
                            label = { Text(label, fontSize = 12.sp) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("theme_mode_$mode")
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Live Search Grounding", color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text("Augment answers with Google News / Wikipedia / DDG / OpenAlex", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                    }
                    Switch(
                        checked = searchGrounding,
                        onCheckedChange = {
                            searchGrounding = it
                            AyraPreferences.setSearchGroundingEnabled(context, it)
                        },
                        modifier = Modifier.testTag("toggle_search_grounding")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Community Fallback Pool", color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text(
                            text = when {
                                isLocalOnly -> "Blocked while Local-Only AI Mode is enabled"
                                !AyraPreferences.hasExternalAiConsent(context) -> "Paused — enable External Cloud AI consent to reactivate"
                                else -> "Pollinations community fallback (gen.pollinations.ai • optional key)"
                            },
                            color = if (isLocalOnly) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = !isLocalOnly && freePool && AyraPreferences.hasExternalAiConsent(context),
                        enabled = !isLocalOnly,
                        onCheckedChange = { enable ->
                            if (!enable) {
                                AyraPreferences.setFreeAiPoolEnabled(context, false)
                                freePool = false
                            } else if (AyraPreferences.hasExternalAiConsent(context)) {
                                AyraPreferences.setFreeAiPoolEnabled(context, true)
                                freePool = AyraPreferences.isFreeAiPoolEnabled(context)
                            } else {
                                showFreePoolConsentDialog = true
                            }
                        },
                        modifier = Modifier.testTag("toggle_free_ai_pool")
                    )
                }

                if (showFreePoolConsentDialog) {
                    AlertDialog(
                        onDismissRequest = { showFreePoolConsentDialog = false },
                        title = { Text("Enable External Cloud AI & Fallback Pool?") },
                        text = {
                            Text(
                                "Enabling the Community Fallback Pool grants External Cloud AI Provider Consent for Pollinations endpoints (optional API key recommended at enter.pollinations.ai).",
                                fontSize = 12.5.sp
                            )
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    AyraPreferences.setExternalAiConsent(context, true)
                                    AyraPreferences.setFreeAiPoolEnabled(context, true)
                                    freePool = AyraPreferences.isFreeAiPoolEnabled(context)
                                    showFreePoolConsentDialog = false
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text("Enable")
                            }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = { showFreePoolConsentDialog = false },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text("Cancel")
                            }
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Persistent AI Memory", color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text("Remember user profile facts & coding preferences across chats", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                    }
                    Switch(
                        checked = memoryEnabled,
                        onCheckedChange = {
                            memoryEnabled = it
                            AyraPreferences.setMemoryEnabled(context, it)
                        },
                        modifier = Modifier.testTag("toggle_ai_memory")
                    )
                }
            }
        }

        // Safe Key-Free JSON Backup & Restore Card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                .border(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Key-Free Workspace Backup & Restore",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.tertiary
            )
            Text(
                text = "Exports chats, installed plugins, and non-secret preferences to JSON. API keys remain strictly inside Android Keystore and are NEVER exported.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.5.sp
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { exportBackupLauncher.launch("ayra_workspace_backup.json") },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("workspace_export_backup_button")
                ) {
                    Icon(Icons.Default.Backup, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Export JSON", fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = { importBackupLauncher.launch(arrayOf("application/json", "text/plain")) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("workspace_import_backup_button")
                ) {
                    Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Restore JSON", fontSize = 12.sp)
                }
            }
            backupStatus?.let { msg ->
                Text(text = msg, color = MaterialTheme.colorScheme.secondary, fontSize = 11.5.sp)
            }
        }

        // Workspace Artifacts Explorer Card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                .border(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val totalKb = artifacts.sumOf { it.sizeBytes } / 1024L
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Workspace Files Explorer (${artifacts.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Text(
                        text = "Total storage: ${totalKb} KB across docs, images, 3D, audio & code ZIPs",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp
                    )
                }
                IconButton(
                    onClick = { reloadArtifacts() },
                    modifier = Modifier.size(48.dp).testTag("workspace_refresh_files_button")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh Files", tint = MaterialTheme.colorScheme.primary)
                }
            }

            var previewTextTitle by remember { mutableStateOf<String?>(null) }
            var previewTextBody by remember { mutableStateOf<String?>(null) }
            var previewHtmlTitle by remember { mutableStateOf<String?>(null) }
            var previewHtmlBody by remember { mutableStateOf<String?>(null) }
            var previewAudioArtifact by remember { mutableStateOf<WorkspaceArtifact?>(null) }
            var previewImageArtifact by remember { mutableStateOf<WorkspaceArtifact?>(null) }
            var previewPdfArtifact by remember { mutableStateOf<WorkspaceArtifact?>(null) }

            if (previewTextTitle != null && previewTextBody != null) {
                AlertDialog(
                    onDismissRequest = { previewTextTitle = null; previewTextBody = null },
                    title = { Text(previewTextTitle!!, fontSize = 15.sp, fontWeight = FontWeight.Bold) },
                    text = {
                        Column(modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                            Text(previewTextBody!!, fontSize = 12.sp)
                        }
                    },
                    confirmButton = {
                        TextButton(
                            onClick = { previewTextTitle = null; previewTextBody = null },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text("Close") }
                    }
                )
            }

            if (previewHtmlTitle != null && previewHtmlBody != null) {
                AlertDialog(
                    onDismissRequest = { previewHtmlTitle = null; previewHtmlBody = null },
                    title = { Text(previewHtmlTitle!!, fontSize = 15.sp, fontWeight = FontWeight.Bold) },
                    text = {
                        WorkspaceSandboxedHtmlPreview(
                            html = previewHtmlBody!!,
                            modifier = Modifier.fillMaxWidth().height(340.dp).clip(RoundedCornerShape(10.dp))
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = { previewHtmlTitle = null; previewHtmlBody = null },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text("Close") }
                    }
                )
            }

            previewAudioArtifact?.let { audioArt ->
                val activeAudioTrack by AyraAudioSynthesizer.activeTrackKeyFlow.collectAsStateWithLifecycle()
                val audioTrackKey = "workspace_audio_${audioArt.file.absolutePath}"
                val isAudioPlaying = activeAudioTrack == audioTrackKey
                DisposableEffect(audioArt.file.absolutePath) {
                    scope.launch {
                        val resolvedFile = withContext(Dispatchers.IO) {
                            runCatching { StorageHelper.prepareShareableFile(context, audioArt.file) }.getOrNull()
                        }
                        if (resolvedFile != null) {
                            AyraAudioSynthesizer.playAudioOrSynth(
                                localAudioPath = resolvedFile.absolutePath,
                                context = context,
                                trackKey = audioTrackKey
                            )
                        }
                    }
                    onDispose {
                        if (AyraAudioSynthesizer.activeTrackKeyFlow.value == audioTrackKey) {
                            AyraAudioSynthesizer.stop()
                        }
                    }
                }
                AlertDialog(
                    onDismissRequest = {
                        AyraAudioSynthesizer.stop()
                        previewAudioArtifact = null
                    },
                    title = { Text(audioArt.name, fontSize = 14.sp, fontWeight = FontWeight.Bold) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Default.GraphicEq, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text(
                                    text = if (isAudioPlaying) "Playing encrypted workspace audio..." else "Audio ready",
                                    fontSize = 12.5.sp
                                )
                            }
                            Button(
                                onClick = {
                                    if (isAudioPlaying) {
                                        AyraAudioSynthesizer.stop()
                                    } else {
                                        scope.launch {
                                            val resolvedFile = withContext(Dispatchers.IO) {
                                                runCatching { StorageHelper.prepareShareableFile(context, audioArt.file) }.getOrNull()
                                            }
                                            if (resolvedFile != null) {
                                                AyraAudioSynthesizer.playAudioOrSynth(
                                                    localAudioPath = resolvedFile.absolutePath,
                                                    context = context,
                                                    trackKey = audioTrackKey
                                                )
                                            }
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            ) {
                                Icon(if (isAudioPlaying) Icons.Default.Stop else Icons.Default.Visibility, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (isAudioPlaying) "Stop Audio" else "Play Audio")
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                AyraAudioSynthesizer.stop()
                                previewAudioArtifact = null
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text("Close") }
                    }
                )
            }

            previewImageArtifact?.let { imgArt ->
                val imgModel = remember(imgArt.file.absolutePath) {
                    StorageHelper.resolveCoilImageModel(context, imgArt.file.absolutePath)
                }
                AlertDialog(
                    onDismissRequest = { previewImageArtifact = null },
                    title = { Text(imgArt.name, fontSize = 14.sp, fontWeight = FontWeight.Bold) },
                    text = {
                        AsyncImage(
                            model = imgModel,
                            contentDescription = imgArt.name,
                            modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp).clip(RoundedCornerShape(10.dp)),
                            contentScale = ContentScale.Fit
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = { previewImageArtifact = null },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text("Close") }
                    }
                )
            }

            previewPdfArtifact?.let { pdfArt ->
                InAppPdfPreviewDialog(
                    file = pdfArt.file,
                    displayName = pdfArt.name.removeSuffix(" 🔒"),
                    onDismiss = { previewPdfArtifact = null }
                )
            }

            val filteredArtifacts = remember(artifacts, selectedCategory) {
                when (selectedCategory) {
                    ArtifactFilterCategory.ALL -> artifacts
                    ArtifactFilterCategory.IMAGES -> artifacts.filter { art ->
                        val lower = art.name.lowercase()
                        lower.contains(".png") || lower.contains(".jpg") || lower.contains(".jpeg") || lower.contains(".webp") || art.folder.contains("images")
                    }
                    ArtifactFilterCategory.DOCS_PDF -> artifacts.filter { art ->
                        val lower = art.name.lowercase()
                        lower.contains(".pdf") || lower.contains(".doc") || lower.contains(".txt") || lower.contains(".md") || lower.contains(".csv") || art.folder.contains("docs") || art.folder.contains("pdf")
                    }
                    ArtifactFilterCategory.VAULT -> artifacts.filter { it.isEncrypted }
                    ArtifactFilterCategory.EXPORTS_3D -> artifacts.filter { art ->
                        val lower = art.name.lowercase()
                        lower.contains(".obj") || lower.contains(".zip") || lower.contains(".mp3") || lower.contains(".wav") ||
                            lower.contains(".m4a") || lower.contains(".aac") || lower.contains(".ogg") ||
                            lower.contains(".mp4") || lower.contains(".html") || lower.contains(".htm") || lower.contains("storyboard") ||
                            art.folder.contains("3d") || art.folder.contains("exports") || art.folder.contains("code_projects") ||
                            art.folder.contains("videos") || art.folder.contains("audio")
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ArtifactFilterCategory.entries.forEach { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = { Text(cat.label, fontSize = 11.sp) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("workspace_filter_${cat.name.lowercase()}")
                    )
                }
            }

            if (filteredArtifacts.isEmpty()) {
                Text(
                    text = if (artifacts.isEmpty()) {
                        "No generated documents, 3D meshes, images, audio, or code ZIPs on disk yet."
                    } else {
                        "No files in ${selectedCategory.label} category."
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp
                )
            } else {
                filteredArtifacts.forEach { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = item.name, color = MaterialTheme.colorScheme.onSurface, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                            Text(
                                text = "${item.folder} • ${(item.sizeBytes / 1024L).coerceAtLeast(1L)} KB",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 10.5.sp
                            )
                        }
                        if (item.file.isFile) {
                            IconButton(
                                onClick = {
                                    val lowerName = item.name.removeSuffix(" 🔒").trim().lowercase()
                                    val isImg = lowerName.endsWith(".png") || lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") || lowerName.endsWith(".webp")
                                    val isPdf = lowerName.endsWith(".pdf")
                                    val isHtml = lowerName.endsWith(".html") || lowerName.endsWith(".htm")
                                    val isAudio = lowerName.endsWith(".wav") || lowerName.endsWith(".m4a") || lowerName.endsWith(".mp3") || lowerName.endsWith(".aac") || lowerName.endsWith(".ogg")
                                    val isText = lowerName.endsWith(".txt") || lowerName.endsWith(".md") || lowerName.endsWith(".json") || lowerName.endsWith(".csv") || lowerName.endsWith(".obj")
                                    when {
                                        isImg -> previewImageArtifact = item
                                        isPdf -> previewPdfArtifact = item
                                        isAudio -> previewAudioArtifact = item
                                        isHtml -> {
                                            scope.launch {
                                                val html = withContext(Dispatchers.IO) {
                                                    runCatching {
                                                        StorageHelper.openReadableAttachmentStream(context, item.file.absolutePath)
                                                            ?.use { stream ->
                                                                com.ayra.ai.app.data.DocumentParsers.readBoundedStream(
                                                                    stream,
                                                                    512 * 1024,
                                                                    item.name
                                                                ).toString(Charsets.UTF_8)
                                                            }
                                                    }.getOrNull()
                                                }.orEmpty().ifBlank { "<html><body><p>Empty HTML artifact</p></body></html>" }
                                                previewHtmlTitle = item.name
                                                previewHtmlBody = html
                                            }
                                        }
                                        isText -> {
                                            scope.launch {
                                                val txt = withContext(Dispatchers.IO) {
                                                    runCatching {
                                                        StorageHelper.openReadableAttachmentStream(context, item.file.absolutePath)
                                                            ?.use { stream ->
                                                                com.ayra.ai.app.data.DocumentParsers.readBoundedStream(
                                                                    stream,
                                                                    512 * 1024,
                                                                    item.name
                                                                ).toString(Charsets.UTF_8)
                                                            }
                                                    }.getOrNull()
                                                }.orEmpty().ifBlank { "(Empty or unreadable file)" }
                                                previewTextTitle = item.name
                                                previewTextBody = txt.take(12_000)
                                            }
                                        }
                                        else -> {
                                            runCatching {
                                                val viewFile = StorageHelper.prepareShareableFile(context, item.file)
                                                val uri = FileProvider.getUriForFile(context, "com.ayra.ai.app.fileprovider", viewFile)
                                                val mime = when {
                                                    lowerName.endsWith(".pdf") -> "application/pdf"
                                                    lowerName.endsWith(".docx") -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                                                    lowerName.endsWith(".doc") -> "application/msword"
                                                    lowerName.endsWith(".mp4") -> "video/mp4"
                                                    else -> "*/*"
                                                }
                                                val openIntent = Intent(Intent.ACTION_VIEW).apply {
                                                    setDataAndType(uri, mime)
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                context.startActivity(Intent.createChooser(openIntent, "Open ${item.name}"))
                                            }.onFailure { err ->
                                                Toast.makeText(context, "Saved at: ${item.file.name} (${err.localizedMessage ?: "No viewer"})", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(Icons.Default.Visibility, contentDescription = "Open or Preview ${item.name}", tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(18.dp))
                            }
                            IconButton(
                                onClick = {
                                    runCatching {
                                        val shareFile = StorageHelper.prepareShareableFile(context, item.file)
                                        val uri = FileProvider.getUriForFile(context, "com.ayra.ai.app.fileprovider", shareFile)
                                        val share = Intent(Intent.ACTION_SEND).apply {
                                            type = "*/*"
                                            putExtra(Intent.EXTRA_STREAM, uri)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(Intent.createChooser(share, "Share ${item.name}"))
                                    }.onFailure {
                                        Toast.makeText(context, item.file.absolutePath, Toast.LENGTH_LONG).show()
                                    }
                                },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(Icons.Default.Share, contentDescription = "Share ${item.name}", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            }
                        }
                        IconButton(
                            onClick = {
                                scope.launch {
                                    val deleted = withContext(Dispatchers.IO) {
                                        StorageHelper.deleteWorkspaceArtifact(item.file)
                                    }
                                    if (deleted) {
                                        artifacts = withContext(Dispatchers.IO) {
                                            StorageHelper.listWorkspaceArtifacts(context)
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete ${item.name}", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WorkspaceSandboxedHtmlPreview(
    html: String,
    modifier: Modifier = Modifier
) {
    val cspMeta = "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; img-src data:;\">"
    val wrappedHtml = remember(html) {
        if (html.contains("Content-Security-Policy", ignoreCase = true)) html
        else if (html.contains("<head>", ignoreCase = true)) {
            html.replaceFirst("<head>", "<head>$cspMeta", ignoreCase = true)
        } else {
            "<!DOCTYPE html><html><head>$cspMeta</head><body>$html</body></html>"
        }
    }
    AndroidView(
        factory = { ctx ->
            WebView(ctx).apply {
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = false
                    allowFileAccess = false
                    allowContentAccess = false
                    blockNetworkLoads = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    @Suppress("DEPRECATION")
                    allowFileAccessFromFileURLs = false
                    @Suppress("DEPRECATION")
                    allowUniversalAccessFromFileURLs = false
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true
                    @Suppress("DEPRECATION")
                    override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean = true
                }
                setBackgroundColor(0xFF040711.toInt())
                loadDataWithBaseURL("https://local.ayra.render", wrappedHtml, "text/html", "UTF-8", null)
            }
        },
        onRelease = { webView ->
            webView.stopLoading()
            webView.destroy()
        },
        modifier = modifier
    )
}

