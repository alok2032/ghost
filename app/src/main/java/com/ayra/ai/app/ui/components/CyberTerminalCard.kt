package com.ayra.ai.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import kotlinx.coroutines.launch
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ayra.ai.app.security.CyberTerminalEngine
import com.ayra.ai.app.security.TerminalOutput
import com.ayra.ai.app.ui.theme.NeonCyan
import com.ayra.ai.app.ui.theme.NeonGreen
import com.ayra.ai.app.ui.theme.NeonRose
import com.ayra.ai.app.ui.theme.TextSecondary

@Composable
fun CyberTerminalCard(
    initialCommand: String? = null,
    onClose: () -> Unit = {}
) {
    val context = LocalContext.current
    var inputCmd by remember { mutableStateOf(initialCommand ?: "") }
    val history = remember {
        mutableStateListOf(
            TerminalOutput(
                command = "ayra-cyber-lab --init",
                output = CyberTerminalEngine.WELCOME_BANNER
            )
        )
    }
    val listState = rememberLazyListState()

    val scope = rememberCoroutineScope()
    var isExecuting by remember { mutableStateOf(false) }
    var pendingAuthorizedCmd by remember { mutableStateOf<String?>(null) }
    var authChecked by remember { mutableStateOf(false) }

    fun executeConfirmed(cmdToRun: String, authorized: Boolean) {
        inputCmd = ""
        isExecuting = true
        scope.launch {
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                CyberTerminalEngine.executeCommand(
                    rawInput = cmdToRun,
                    context = context,
                    userAuthorizedTarget = authorized
                )
            }
            history.add(result)
            isExecuting = false
        }
    }

    // Execute initial command if provided
    LaunchedEffect(initialCommand) {
        if (!initialCommand.isNullOrBlank()) {
            if (CyberTerminalEngine.requiresAuthorizationConfirmation(initialCommand)) {
                authChecked = false
                pendingAuthorizedCmd = initialCommand.trim()
            } else {
                isExecuting = true
                val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    CyberTerminalEngine.executeCommand(
                        rawInput = initialCommand,
                        context = context,
                        userAuthorizedTarget = false
                    )
                }
                history.add(result)
                isExecuting = false
                listState.animateScrollToItem(history.size - 1)
            }
        }
    }

    fun submitCommand(cmdToRun: String) {
        val trimmed = cmdToRun.trim()
        if (trimmed.isEmpty() || isExecuting) return

        if (trimmed.lowercase() == "clear" || trimmed.lowercase() == "cls") {
            history.clear()
            history.add(TerminalOutput("clear", CyberTerminalEngine.WELCOME_BANNER))
            inputCmd = ""
            return
        }

        if (trimmed.lowercase() == "exit") {
            onClose()
            return
        }

        if (CyberTerminalEngine.requiresAuthorizationConfirmation(trimmed)) {
            authChecked = false
            pendingAuthorizedCmd = trimmed
            return
        }

        executeConfirmed(trimmed, authorized = false)
    }

    LaunchedEffect(history.size) {
        if (history.isNotEmpty()) {
            listState.animateScrollToItem(history.size - 1)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cyber_terminal_card")
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF070B14))
            .border(1.2.dp, NeonGreen.copy(alpha = 0.7f), RoundedCornerShape(16.dp))
            .padding(12.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Header Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Window controls (Red, Yellow, Green dots)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(Color(0xFFFF5F56)))
                    Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(Color(0xFFFFBD2E)))
                    Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(Color(0xFF27C93F)))
                }

                Spacer(modifier = Modifier.width(12.dp))

                Icon(
                    imageVector = Icons.Default.Terminal,
                    contentDescription = null,
                    tint = NeonGreen,
                    modifier = Modifier.size(16.dp)
                )

                Spacer(modifier = Modifier.width(6.dp))

                Text(
                    text = "ayra@defense-lab:~$",
                    color = NeonGreen,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f)
                )

                IconButton(
                    onClick = {
                        val allText = history.joinToString("\n\n") { "$ ${it.command}\n${it.output}" }
                        com.ayra.ai.app.security.AndroidHardeningHelper.copyWithSensitivityProtection(
                            context = context,
                            label = "Terminal Log",
                            text = allText,
                            isSensitive = true,
                            autoClearMs = if (com.ayra.ai.app.data.AyraPreferences.isClipboardAutoClearEnabled(context)) 60_000L else 0L
                        )
                        Toast.makeText(context, "Terminal log copied securely!", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy Log", tint = TextSecondary, modifier = Modifier.size(18.dp))
                }

                IconButton(
                    onClick = {
                        history.clear()
                        history.add(TerminalOutput("clear", CyberTerminalEngine.WELCOME_BANNER))
                    },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.Default.Delete, contentDescription = "Clear", tint = TextSecondary, modifier = Modifier.size(18.dp))
                }

                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Close Terminal", tint = NeonRose, modifier = Modifier.size(18.dp))
                }
            }

            // Quick Command Chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    "help",
                    "ping 1.1.1.1",
                    "whois github.com",
                    "dig wikipedia.org",
                    "curl -I google.com",
                    "owasp top10",
                    "hash sha256 AyraAI",
                    "cve CVE-2024-3094",
                    "labs"
                ).forEach { suggestion ->
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF131B2E))
                            .border(0.8.dp, NeonCyan.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
                            .clickable { submitCommand(suggestion) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = suggestion,
                            color = NeonCyan,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            // Terminal Console Body
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 280.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF030712))
                    .border(1.dp, Color(0xFF1E293B), RoundedCornerShape(8.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(items = history, key = { it.id }) { item ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "➜ ",
                                color = NeonGreen,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = item.command,
                                color = Color.White,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        if (item.output.isNotBlank()) {
                            Text(
                                text = item.output,
                                color = if (item.isError) NeonRose else Color(0xFF4AF626),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.5.sp,
                                lineHeight = 14.sp,
                                modifier = Modifier.padding(start = 12.dp)
                            )
                        }
                    }
                }
            }

            // Input Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF0E1526))
                    .border(1.dp, NeonCyan.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$ ",
                    color = NeonGreen,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )

                BasicTextField(
                    value = inputCmd,
                    onValueChange = { inputCmd = it },
                    textStyle = TextStyle(
                        color = Color.White,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Normal
                    ),
                    singleLine = true,
                    cursorBrush = SolidColor(NeonGreen),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { submitCommand(inputCmd) }),
                    modifier = Modifier.weight(1f)
                )

                IconButton(
                    onClick = { submitCommand(inputCmd) },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Execute",
                        tint = NeonCyan,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }

    pendingAuthorizedCmd?.let { cmdToConfirm ->
        val host = CyberTerminalEngine.extractProbeTarget(cmdToConfirm) ?: "target"
        AlertDialog(
            onDismissRequest = { pendingAuthorizedCmd = null },
            title = { Text("Authorize Network Probe", color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Command: $cmdToConfirm\nTarget: $host\n\nAll probes are logged to the tamper-evident Audit Log (limit ${CyberTerminalEngine.MAX_PROBES_PER_MINUTE}/min).",
                        color = Color(0xFFCBD5E1),
                        fontSize = 12.sp
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { authChecked = !authChecked }
                    ) {
                        Checkbox(
                            checked = authChecked,
                            onCheckedChange = { authChecked = it },
                            modifier = Modifier.testTag("cyber_auth_checkbox")
                        )
                        Text(
                            text = "I am the owner / authorized to test this target",
                            color = NeonCyan,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = authChecked,
                    onClick = {
                        pendingAuthorizedCmd = null
                        executeConfirmed(cmdToConfirm, authorized = true)
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("cyber_auth_confirm_button")
                ) {
                    Text("Run Authorized Probe", color = if (authChecked) NeonGreen else TextSecondary)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingAuthorizedCmd = null
                        history.add(
                            TerminalOutput(
                                command = cmdToConfirm,
                                output = "Cancelled: Target ownership/authorization not confirmed.",
                                isError = true
                            )
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Cancel", color = NeonRose)
                }
            },
            containerColor = Color(0xFF0F172A)
        )
    }
}
