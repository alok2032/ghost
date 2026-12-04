package com.ayra.ai.app.ui.components.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.ayra.ai.app.ui.theme.NeonCyan
import com.ayra.ai.app.ui.theme.NeonPurple
import com.ayra.ai.app.ui.theme.NeonRose
import com.ayra.ai.app.ui.theme.TextPrimary
import com.ayra.ai.app.ui.theme.TextSecondary

@Composable
internal fun ChatAttachmentHubDialog(
    onDismiss: () -> Unit,
    onTakePhoto: () -> Unit,
    onPickGallery: () -> Unit,
    onPickDocument: () -> Unit,
    onShareGpsLocation: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = Color(0xFF070B16),
            border = BorderStroke(1.3.dp, Brush.linearGradient(listOf(NeonCyan, NeonPurple, NeonRose))),
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .heightIn(max = 520.dp)
                .padding(vertical = 10.dp)
                .testTag("chat_attachment_hub_dialog")
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Brush.radialGradient(listOf(NeonCyan, NeonPurple)))
                        ) {
                            Icon(
                                Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = Color.Black,
                                modifier = Modifier.size(18.dp).align(Alignment.Center)
                            )
                        }
                        Column {
                            Text(
                                text = "Attach & Analyze",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = NeonCyan,
                                fontSize = 15.5.sp
                            )
                            Text(
                                text = "Saved privately in your phone's encrypted vault",
                                color = TextSecondary,
                                fontSize = 10.sp
                            )
                        }
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(48.dp).testTag("attach_hub_close_button")
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = TextSecondary, modifier = Modifier.size(20.dp))
                    }
                }

                AttachmentHubRow(
                    icon = Icons.Default.CameraAlt,
                    tint = NeonCyan,
                    bgColor = Color(0xFF0F172A),
                    title = "Take Photo with Camera",
                    subtitle = "ছবি তুলে সরাসরি এআই অ্যানালাইসিস করুন",
                    modifier = Modifier.testTag("attach_camera_row"),
                    onClick = { onDismiss(); onTakePhoto() }
                )
                AttachmentHubRow(
                    icon = Icons.Default.Image,
                    tint = NeonPurple,
                    bgColor = Color(0xFF0F172A),
                    title = "Upload Photo from Gallery",
                    subtitle = "গ্যালারির ছবি দিয়ে ভিশন, লেখা ও অবজেক্ট পড়ুন",
                    modifier = Modifier.testTag("attach_gallery_row"),
                    onClick = { onDismiss(); onPickGallery() }
                )
                AttachmentHubRow(
                    icon = Icons.Default.Description,
                    tint = NeonCyan,
                    bgColor = Color(0xFF0F172A),
                    title = "Upload PDF / Word / Document",
                    subtitle = "PDF, DOCX বা টেক্সট ফাইলের সারাংশ ও প্রশ্নোত্তর",
                    modifier = Modifier.testTag("attach_document_row"),
                    onClick = { onDismiss(); onPickDocument() }
                )
                AttachmentHubRow(
                    icon = Icons.Default.LocationOn,
                    tint = NeonRose,
                    bgColor = Color(0xFF131B2E),
                    title = "Share Live GPS Location",
                    subtitle = "বর্তমান অবস্থান, আবহাওয়া ও কাছাকাছি তথ্য জানুন",
                    modifier = Modifier.testTag("attach_location_row"),
                    onClick = { onDismiss(); onShareGpsLocation() }
                )
            }
        }
    }
}

@Composable
private fun AttachmentHubRow(
    icon: ImageVector,
    tint: Color,
    bgColor: Color,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(bgColor)
            .border(0.8.dp, tint.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(modifier = Modifier.width(12.dp))
        Column {
            Text(title, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = TextSecondary, fontSize = 10.5.sp)
        }
    }
}
