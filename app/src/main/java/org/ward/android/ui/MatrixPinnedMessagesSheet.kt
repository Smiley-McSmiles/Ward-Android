package org.ward.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.ward.android.data.MessageEntity

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MatrixPinnedMessagesSheet(
    pinnedMessages: List<MessageEntity>,
    pinnedIds: List<String>,
    onUnpin: (String) -> Unit,
    onJumpToMessage: (MessageEntity) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Text("Pinned Messages (${pinnedIds.size})", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(10.dp))
            if (pinnedIds.isEmpty()) {
                Text("No pinned messages in this room.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(pinnedIds.distinct(), key = { it }) { eventId ->
                        val msg = pinnedMessages.firstOrNull { it.stanzaId == eventId || it.originId == eventId }
                        Card(
                            onClick = { if (msg != null) { onJumpToMessage(msg); onDismiss() } },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        msg?.senderName?.ifBlank { msg.sender } ?: eventId,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        msg?.body ?: "(Event $eventId — load older history to view)",
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 3
                                    )
                                }
                                IconButton(onClick = { onUnpin(eventId) }) {
                                    Icon(Icons.Filled.Close, contentDescription = "Unpin")
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}
