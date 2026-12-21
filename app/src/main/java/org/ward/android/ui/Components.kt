package org.ward.android.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.Coil
import coil.compose.AsyncImage
import coil.memory.MemoryCache
import coil.request.ImageRequest
import org.ward.android.data.ChatEntity
import org.ward.android.data.ContactEntity
import org.ward.android.util.Colors
import org.ward.android.util.TimeUtil

/** Set by [WardTheme] so the avatar-shape preference applies everywhere. */
val LocalAvatarShapeRounded = compositionLocalOf { false }

/** The elevated purple-grey panel used throughout the app in dark mode. */
@Composable
fun wardPanelColor(): Color = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) {
    MaterialTheme.colorScheme.surfaceContainer
} else {
    MaterialTheme.colorScheme.surfaceContainerLow
}

/** Android Settings-style pastel icon tiles. */
object WardIconColors {
    val blue = Color(0xFFA8C7FA)
    val cyan = Color(0xFF9DDDEB)
    val green = Color(0xFFA6E6A0)
    val yellow = Color(0xFFF2D06B)
    val orange = Color(0xFFF4BE86)
    val pink = Color(0xFFF2A7C3)
    val purple = Color(0xFFC9B6F5)
    val red = Color(0xFFF2A6A0)
    val teal = Color(0xFF9DE0D2)
    val grey = Color(0xFFCAC4D0)
}

@Composable
fun SettingsIconTile(icon: androidx.compose.ui.graphics.vector.ImageVector, color: Color, size: Int = 40) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size((size * 0.54f).dp), tint = Color(0xFF1C1B1F))
    }
}

/** Dark mode uses a background-coloured gap between rows, matching Android settings panels. */
@Composable
fun wardDividerColor(): Color = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) {
    MaterialTheme.colorScheme.background
} else {
    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
}

@Composable
fun WardBackButton(onClick: () -> Unit) {
    FilledIconButton(
        onClick = onClick,
        shape = CircleShape,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = wardPanelColor(),
            contentColor = MaterialTheme.colorScheme.onSurface
        )
    ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
}

@Composable
fun Avatar(text: String, size: Int = 44, color: String = "", modifier: Modifier = Modifier, show: String? = null,
           photo: String = "") {
    val context = LocalContext.current
    val roundedPreference = LocalAvatarShapeRounded.current
    val shape = if (size > 60) RoundedCornerShape(size.dp / 3)
        else if (roundedPreference) RoundedCornerShape((size * 0.3f).dp) else CircleShape
    val initialModel = remember(photo) {
        when {
            photo.startsWith("mxc://") -> runCatching { org.ward.android.WardCore.get().cachedFile(photo) }.getOrNull()
            photo.isNotBlank() -> photo
            else -> null
        }
    }
    var resolvedModel by remember(photo) { mutableStateOf<Any?>(initialModel) }
    val inMemoryHit = remember(context, photo) {
        photo.isNotBlank() && Coil.imageLoader(context).memoryCache?.get(MemoryCache.Key(photo)) != null
    }
    var imageLoaded by remember(photo) { mutableStateOf(inMemoryHit) }
    var imageFailed by remember(photo) { mutableStateOf(false) }

    LaunchedEffect(photo) {
        if (photo.startsWith("mxc://") && resolvedModel == null) {
            val core = runCatching { org.ward.android.WardCore.get() }.getOrNull() ?: return@LaunchedEffect
            val delaysMs = longArrayOf(0L, 1200L, 2500L)
            for (waitMs in delaysMs) {
                if (waitMs > 0L) kotlinx.coroutines.delay(waitMs)
                val fetched = core.cachedFile(photo)
                    ?: core.localFile(photo, "avatar.png", "image/png", trackProgress = false)
                if (fetched != null) {
                    imageFailed = false
                    resolvedModel = fetched
                    break
                }
            }
        }
    }

    val imageRequest = remember(context, photo, resolvedModel) {
        resolvedModel?.let { model ->
            ImageRequest.Builder(context)
                .data(model)
                .memoryCacheKey(photo)
                .crossfade(false)
                .build()
        }
    }
    val bgColor = if (imageLoaded && !imageFailed) {
        MaterialTheme.colorScheme.surfaceVariant
    } else {
        parseColor(color.ifBlank { Colors.forJid(text) })
    }
    Box(modifier = modifier.size(size.dp).clip(shape).background(bgColor),
        contentAlignment = Alignment.Center) {
        if (!imageLoaded || imageFailed || imageRequest == null) {
            Text(Colors.initials(text), color = Color.White, fontSize = (size * 0.38).sp, fontWeight = FontWeight.SemiBold)
        }
        if (imageRequest != null && !imageFailed) {
            AsyncImage(
                model = imageRequest,
                contentDescription = null,
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Crop,
                onSuccess = {
                    imageLoaded = true
                    imageFailed = false
                },
                onError = {
                    imageFailed = true
                }
            )
        }
        if (show != null && show != "offline") {
            Box(Modifier.align(Alignment.BottomEnd).size((size * 0.24).dp).clip(CircleShape)
                .background(presenceColor(show)).padding(0.dp))
        }
    }
}

fun parseColor(hex: String): Color = try {
    Color(android.graphics.Color.parseColor(hex))
} catch (_: Exception) { Color(0xFF3584E4) }

fun presenceColor(show: String): Color = when (show) {
    "available", "chat" -> Color(0xFF2EC27E)
    "away" -> Color(0xFFF5C211)
    "dnd" -> Color(0xFFE01B24)
    "xa" -> Color(0xFFC88800)
    else -> Color(0xFF9A9996)
}

@Composable
fun PresenceDot(show: String, size: Int = 10) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(presenceColor(show)))
}

/**
 * A rounded Material 3 surface that groups related preferences. Section titles live outside the
 * surface, so every page has one consistent background instead of alternating list bands.
 */
@Composable
fun SettingsGroup(
    title: String? = null,
    supporting: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp)) {
        if (title != null) {
            Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 8.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary)
                if (supporting != null) Text(supporting, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
            }
        }
        Surface(
            shape = MaterialTheme.shapes.large,
            color = wardPanelColor(),
            tonalElevation = 0.dp
        ) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable
fun SettingsDivider(startIndent: Int = 0) {
    HorizontalDivider(
        modifier = Modifier.padding(start = startIndent.dp),
        thickness = 1.dp,
        color = wardDividerColor()
    )
}

@Composable
fun WardSnackbarHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(state, modifier = modifier) { data ->
        Snackbar(
            snackbarData = data,
            shape = RoundedCornerShape(18.dp),
            containerColor = MaterialTheme.colorScheme.inverseSurface,
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            actionColor = MaterialTheme.colorScheme.inversePrimary,
            dismissActionContentColor = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.7f)
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatRow(
    chat: ChatEntity,
    typing: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showPreview: Boolean = true,
    compact: Boolean = false,
    showAvatar: Boolean = true,
    showTimestamp: Boolean = true,
    photo: String = chat.avatar,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    protocolBadge: String = ""
) {
    val context = LocalContext.current
    val twelveHour = TimeUtil.twelveHour(context, LocalTimeFormat.current)
    Surface(shape = RoundedCornerShape(20.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else wardPanelColor(),
        tonalElevation = 0.dp,
        modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = if (compact) 1.dp else 3.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)) {
        PanelListItem(
            modifier = Modifier,
            leadingContent = if (showAvatar) ({ Avatar(chat.displayName, 44, photo = photo) }) else null,
            headlineContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(chat.displayName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f), fontSize = 16.sp)
                    if (protocolBadge.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier.padding(start = 4.dp)
                        ) {
                            Text(
                                protocolBadge,
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                    }
                    if (chat.pinned) Icon(Icons.Filled.PushPin, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (showTimestamp) Text(TimeUtil.listStamp(chat.lastActivity, LocalTimeSeconds.current, twelveHour),
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 6.dp))
                }
            },
            supportingContent = if (showPreview) ({
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val hasDraft = typing.isBlank() && chat.draft.isNotBlank()
                    val draftLine = if (hasDraft) chat.draft.lineSequence().firstOrNull()?.trim().orEmpty() else ""
                    val preview = when {
                        typing.isNotBlank() -> "$typing is typing…"
                        hasDraft -> "Draft: $draftLine"
                        chat.preview.isNotBlank() -> if (chat.isGroup) "${chat.previewSender}: ${chat.preview}" else chat.preview
                        else -> "No messages yet"
                    }
                    val previewColor = when {
                        typing.isNotBlank() -> MaterialTheme.colorScheme.primary
                        hasDraft -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Text(preview, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        fontSize = 14.sp, color = previewColor,
                        fontWeight = if (chat.unread > 0) FontWeight.Medium else FontWeight.Normal)
                    if (chat.mutedUntil == -1L || chat.mutedUntil > System.currentTimeMillis()) Icon(Icons.Filled.NotificationsOff, null, Modifier.size(15.dp))
                    if (chat.unread > 0) {
                        Spacer(Modifier.width(6.dp))
                        Badge(containerColor = if (chat.mentions > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) {
                            Text(if (chat.unread > 99) "99+" else chat.unread.toString(), color = Color.White)
                        }
                    }
                }
            }) else null,
            trailingContent = if (selectionMode) ({
                Icon(if (selected) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                    if (selected) "Selected" else "Not selected",
                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }) else null
        )
    }
}

@Composable
fun ContactRow(contact: ContactEntity, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(20.dp), color = wardPanelColor(),
        tonalElevation = 0.dp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp)) {
        PanelListItem(
            leadingContent = { Avatar(contact.name, 40, photo = contact.avatar, show = contact.presence) },
            headlineContent = { Text(contact.name, fontWeight = FontWeight.Medium) },
            supportingContent = {
                Text(if (contact.presence == "offline") contact.jid else contact.status.ifBlank {
                    when (contact.presence) { "available", "chat" -> "Available"; "away" -> "Away"; "dnd" -> "Busy"; "xa" -> "Away for a while"; else -> "Offline" }
                }, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        )
    }
}

@Composable
fun EmptyState(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String) {
    Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Icon(icon, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary.copy(alpha = .7f))
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(6.dp))
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun SectionCard(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = wardPanelColor())) {
        Column(content = content)
    }
}


/**
 * A ListItem that does not paint its own surface. Group panels and cards in Ward already provide
 * the elevated tone, so Material's default `surface` container would cover them and erase the
 * background/panel contrast.
 */
@Composable
fun PanelListItem(
    headlineContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    supportingContent: (@Composable () -> Unit)? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    overlineContent: (@Composable () -> Unit)? = null
) {
    ListItem(
        headlineContent = headlineContent,
        modifier = modifier,
        overlineContent = overlineContent,
        supportingContent = supportingContent,
        leadingContent = leadingContent,
        trailingContent = trailingContent,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}
