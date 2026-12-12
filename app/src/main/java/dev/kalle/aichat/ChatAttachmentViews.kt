package dev.kalle.aichat

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun ChatUpload(vm: ChatViewModel, ui: ChatUi) {
    FileUploadButton(enabled = !ui.busy && !ui.importingAttachments && ui.model != null,
        images = ui.model?.vision == true, upload = vm::attach)
}

@Composable
internal fun ChatAttachmentList(attachments: List<ChatAttachment>, modifier: Modifier = Modifier,
                                remove: ((String) -> Unit)? = null) {
    val context = LocalContext.current
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        attachments.forEach { attachment -> key(attachment.id) {
            Row(Modifier.widthIn(max = 244.dp).clip(Corner).background(Panel).padding(start = 8.dp, top = 6.dp, bottom = 6.dp,
                end = if (remove == null) 10.dp else 0.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (attachment.needsVision) PhotoImage(attachment.images(context).first(), attachment.name,
                    Modifier.size(56.dp).clip(Corner), 160, fit = true)
                Column(Modifier.weight(1f, fill = false).widthIn(max = if (attachment.needsVision) 120.dp else 172.dp)) {
                    Text(attachment.name, color = Ink, style = Type.small, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (attachment.mime == "application/pdf" || attachment.pages > 1)
                        Text(if (attachment.pages == 1) "1 page".ui() else ui("@1 pages", attachment.pages), color = Muted, style = Type.tiny)
                }
                if (remove != null) Tool(R.drawable.ic_close, ui("Remove @1", attachment.name), iconSize = 16.dp) { remove(attachment.id) }
            }
        } }
    }
}
