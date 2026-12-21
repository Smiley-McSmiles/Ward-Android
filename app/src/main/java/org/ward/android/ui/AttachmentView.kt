@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package org.ward.android.ui

import android.content.Intent
import android.graphics.SurfaceTexture
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ward.android.util.AppLockStore
import org.ward.android.util.WardFileProvider
import org.ward.android.xmpp.guessMime
import java.io.File

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AttachmentView(vm: AppViewModel, a: Map<String, Any>) {
    val url = a["url"]?.toString() ?: return
    val name = prettyName(a["name"]?.toString()?.takeIf { it.isNotBlank() }
        ?: url.substringAfterLast('/').substringBefore('?').substringBefore('#').ifBlank { "attachment" })
    val declaredMime = a["mime"]?.toString().orEmpty()
    val guessedMime = guessMime(name).takeUnless { it == "application/octet-stream" } ?: guessMime(url)
    val mime = when {
        declaredMime.isBlank() -> guessedMime
        declaredMime == "application/octet-stream" && guessedMime != "application/octet-stream" -> guessedMime
        else -> declaredMime
    }
    // The cache file needs a usable extension for MediaPlayer: peers sometimes send a display
    // name without one, or an encrypted upload named file.mp4.enc, while the MIME type still
    // says video/audio.
    val wantedExtension = extensionForMime(mime)
    val usableName = guessMime(name) != "application/octet-stream" && !name.endsWith(".enc", ignoreCase = true)
    val downloadName = if (usableName || wantedExtension.isBlank()) name else name + wantedExtension
    val size = (a["size"] as? Number)?.toLong() ?: 0L
    val matrixAccountId = (a["matrixAccountId"] as? Number)?.toLong() ?: 0L
    val matrixFileJson = a["matrixFile"]?.toString().orEmpty()
    val encrypted = url.startsWith("aesgcm://") || a["encrypted"] == true || matrixFileJson.isNotBlank()
    val pending = a["pending"] == true
    val localPath = a["local"]?.toString()?.takeIf { it.isNotBlank() }
        ?: if (url.startsWith("local://")) url.removePrefix("local://") else null
    val localFile = localPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0 }
    // A finished download stays in the cache, so a re-created row (leaving the chat, coming back
    // from the home screen) must look it up instead of showing "not downloaded" until a tap.
    var file by remember(url) { mutableStateOf(localFile ?: vm.core.cachedFile(url)) }
    var failed by remember(url) { mutableStateOf(false) }
    var loading by remember(url) { mutableStateOf(localFile == null && file == null) }
    var downloadRequested by remember(url) { mutableStateOf(false) }
    val progressFlow = remember(url) {
        vm.core.downloadProgress.map { it[url] }.distinctUntilChanged()
    }
    val progress: Float? = if (file == null) progressFlow.collectAsState(initial = null).value else null
    val context = LocalContext.current
    val autoLimit = (vm.settings.string("attachments.auto_download", "1024").toIntOrNull() ?: 1024) * 1024L
    val allowUnmeteredSetting = vm.settings.bool("attachments.accept_unmetered")
    val isUnmetered = remember(context) {
        context.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered == false
    }
    val allowUnmetered = allowUnmeteredSetting && isUnmetered
    val autoDownload = shouldAutoDownload(
        hasLocalFile = file != null,
        isLocalUrl = url.startsWith("local://"),
        size = if (size == 0L && url.startsWith("mxc://") && mime.startsWith("image/")) 256 * 1024L else size,
        limitBytes = autoLimit,
        allowUnmetered = allowUnmetered
    )
    LaunchedEffect(url, downloadRequested) {
        if (file == null && (autoDownload || downloadRequested)) {
            loading = true
            failed = false
            try {
                file = vm.core.localFile(url, downloadName, mime, matrixAccountId, matrixFileJson)
                failed = file == null
            } finally {
                loading = false
                downloadRequested = false
            }
        } else if (file == null) {
            loading = false
        }
    }
    val scope = rememberCoroutineScope()
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(mime.ifBlank { "application/octet-stream" })
    ) { uri ->
        val f = file
        if (uri == null) return@rememberLauncherForActivityResult
        if (f == null) {
            android.widget.Toast.makeText(context, "Wait for the download to finish", android.widget.Toast.LENGTH_SHORT).show()
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        f.inputStream().use { input -> input.copyTo(out) }
                    } != null
                }.getOrDefault(false)
            }
            android.widget.Toast.makeText(context, if (saved) "File saved" else "Could not save file",
                android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    fun saveFile() {
        if (file == null) {
            android.widget.Toast.makeText(context, if (loading) "Wait for the download to finish" else "File is not downloaded",
                android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        saveLauncher.launch(downloadName)
    }
    val metaWidth = (a["width"] as? Number)?.toInt() ?: 0
    val metaHeight = (a["height"] as? Number)?.toInt() ?: 0
    val reservedImageModifier = remember(metaWidth, metaHeight) {
        if (metaWidth > 0 && metaHeight > 0) {
            val scale = minOf(290f / metaWidth.toFloat(), 320f / metaHeight.toFloat(), 1f)
            val targetW = (metaWidth * scale).coerceIn(72f, 290f).dp
            val targetH = (metaHeight * scale).coerceIn(56f, 320f).dp
            Modifier.size(targetW, targetH)
        } else {
            Modifier.widthIn(max = 290.dp).heightIn(min = 72.dp, max = 320.dp)
        }
    }
    var lightboxOpen by remember(url) { mutableStateOf(false) }
    when {
        mime.startsWith("image/") -> Box(reservedImageModifier, contentAlignment = Alignment.Center) {
            val image = file
            if (image != null) Box {
                AsyncImage(model = image, contentDescription = name,
                    modifier = (if (metaWidth > 0 && metaHeight > 0) Modifier.fillMaxSize() else Modifier)
                        .clip(RoundedCornerShape(8.dp))
                        .combinedClickable(
                            onClick = { lightboxOpen = true },
                            onLongClick = { saveFile() }
                        ), contentScale = ContentScale.Fit)
                if (lightboxOpen) {
                    ImageLightboxDialog(
                        file = image,
                        name = name,
                        mime = mime,
                        onSave = { saveFile() },
                        onOpenExternal = { openWithDefaultApp(context, image, mime, name) },
                        onDismiss = { lightboxOpen = false }
                    )
                }
                if (!pending) {
                    Surface(
                        onClick = { saveFile() },
                        color = Color.Black.copy(alpha = 0.45f),
                        shape = androidx.compose.foundation.shape.CircleShape,
                        modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(28.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Download, contentDescription = "Save image",
                                tint = Color.White, modifier = Modifier.size(16.dp))
                        }
                    }
                }
                if (pending) Surface(color = Color.Black.copy(alpha = 0.55f), shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(6.dp)) {
                    Text("Sending…", color = Color.White, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                }
            }
            else if (loading) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                Spacer(Modifier.height(6.dp))
                if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.width(170.dp))
                else LinearProgressIndicator(Modifier.width(170.dp))
                Text("Downloading… ${if (progress != null) "${(progress * 100).toInt()}%" else ""}",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (failed) "Could not load image" else name, color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                TextButton(onClick = { failed = false; downloadRequested = true }) { Text(if (failed) "Retry" else "Download") }
            }
        }
        mime.startsWith("video/") -> VideoAttachment(file, name, loading, failed, progress, size, encrypted, mime, pending, { failed = false; downloadRequested = true }, ::saveFile)
        mime.startsWith("audio/") -> AudioAttachment(file, name, loading, failed, progress, mime, encrypted, pending, { downloadRequested = true }, ::saveFile)
        else -> {
            Row(Modifier.combinedClickable(
                onClick = {
                    val f = file ?: return@combinedClickable
                    openWithDefaultApp(context, f, mime, name)
                },
                onLongClick = { saveFile() }
            ).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Filled.InsertDriveFile, null, Modifier.size(30.dp))
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(name, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
                    if (loading) {
                        if (progress != null) LinearProgressIndicator(progress = { progress },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                        else LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                        Text("Downloading… ${if (progress != null) "${(progress * 100).toInt()}%" else ""}",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        Text(if (pending) "Sending…" else if (failed) "Download failed" else formatBytes(size) +
                            if (encrypted) " · encrypted" else "", fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (file == null) TextButton(onClick = { failed = false; downloadRequested = true }) { Text(if (failed) "Retry" else "Download") }
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoAttachment(file: File?, name: String, loading: Boolean, failed: Boolean,
                            progress: Float?, size: Long, encrypted: Boolean, mime: String, pending: Boolean,
                            onDownload: () -> Unit, onLongClick: () -> Unit) {
    if (file == null) {
        Box(Modifier.widthIn(max = 290.dp).fillMaxWidth().height(150.dp)
            .clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (loading) {
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.height(6.dp))
                    if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.width(170.dp))
                    else LinearProgressIndicator(Modifier.width(170.dp))
                    Text("Downloading… ${if (progress != null) "${(progress * 100).toInt()}%" else ""}",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Icon(Icons.Filled.Movie, null, Modifier.size(34.dp))
                    Text(if (failed) "Could not load video" else name, fontSize = 12.sp,
                        color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = onDownload) { Text(if (failed) "Retry" else "Download") }
                }
            }
        }
        return
    }

    var aspect by remember(file) { mutableFloatStateOf(16f / 9f) }
    LaunchedEffect(file) {
        aspect = withContext(Dispatchers.IO) { videoAspect(file) }
    }
    val context = LocalContext.current
    VideoSurface(file = file, aspect = aspect, onLongClick = onLongClick,
        onOpenExternal = { openWithDefaultApp(context, file, mime, name) })

    Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, fontSize = 11.sp, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(6.dp))
        Text(if (pending) "Sending…" else listOfNotNull(
            size.takeIf { it > 0 }?.let { formatBytes(it) },
            if (encrypted) "encrypted" else null
        ).joinToString(" · "), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun VideoSurface(file: File, aspect: Float, onLongClick: () -> Unit,
                         onOpenExternal: () -> Unit) {
    var player by remember(file) { mutableStateOf<MediaPlayer?>(null) }
    var surface by remember(file) { mutableStateOf<Surface?>(null) }
    var playing by remember(file) { mutableStateOf(false) }
    var prepared by remember(file) { mutableStateOf(false) }
    var failed by remember(file) { mutableStateOf(false) }
    var duration by remember(file) { mutableIntStateOf(0) }
    var position by remember(file) { mutableIntStateOf(0) }
    var scrubbing by remember(file) { mutableStateOf(false) }
    val ratio = aspect
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

    DisposableEffect(file, lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP && playing) {
                runCatching { player?.pause() }
                playing = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(obs)
            player?.release()
            player = null
            surface?.release()
            surface = null
        }
    }
    LaunchedEffect(playing, scrubbing) {
        while (playing && !scrubbing) {
            val v = player ?: break
            val p = runCatching { v.currentPosition }.getOrDefault(position)
            val d = runCatching { v.duration }.getOrDefault(duration)
            if (d > 0) duration = d
            position = p
            delay(500)
        }
    }

    // Inline videos use the full width of the bubble and as much height as their aspect ratio
    // needs. Capping the height cut portrait videos off at the top and bottom.
    val frame = Modifier.widthIn(max = 290.dp).fillMaxWidth().aspectRatio(ratio)
    Box(frame.clip(RoundedCornerShape(8.dp)).background(Color.Black)) {
        key(file) {
            AndroidView(
                factory = { ctx ->
                TextureView(ctx).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                            if (player != null) return
                            runCatching {
                                val s = Surface(st)
                                surface = s
                                val mp = MediaPlayer()
                                mp.setDataSource(file.absolutePath)
                                mp.setSurface(s)
                                mp.setOnPreparedListener { preparedPlayer ->
                                    prepared = true
                                    duration = preparedPlayer.duration
                                }
                                mp.setOnCompletionListener {
                                    playing = false
                                    position = duration
                                }
                                mp.setOnErrorListener { _, _, _ ->
                                    failed = true
                                    playing = false
                                    true
                                }
                                mp.prepareAsync()
                                player = mp
                            }.onFailure { failed = true }
                        }

                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) = Unit
                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            player?.release()
                            player = null
                            surface?.release()
                            surface = null
                            return true
                        }
                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                    }
                }
            },
            modifier = Modifier.fillMaxSize()
        )
        }
        // Interop views can swallow Compose gestures. Put a transparent gesture layer over the
        // video so long-press-to-save works everywhere except on the controls above it.
        Box(Modifier.matchParentSize().combinedClickable(onClick = {}, onLongClick = onLongClick))
        if (!prepared && !failed) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(30.dp), strokeWidth = 2.dp)
        }
        if (failed) {
            Text("Could not play video", color = Color.White, fontSize = 12.sp,
                modifier = Modifier.align(Alignment.Center))
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.7f))
            .padding(horizontal = 6.dp, vertical = 2.dp)) {
            Slider(
                value = position.toFloat().coerceIn(0f, duration.coerceAtLeast(1).toFloat()),
                onValueChange = { scrubbing = true; position = it.toInt() },
                onValueChangeFinished = {
                    if (prepared) player?.seekTo(position)
                    scrubbing = false
                },
                valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
                enabled = duration > 0,
                modifier = Modifier.fillMaxWidth().height(22.dp)
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = {
                    val v = player ?: return@IconButton
                    if (!prepared) return@IconButton
                    if (playing) {
                        v.pause(); playing = false
                    } else {
                        if (duration > 0 && position >= duration) {
                            v.seekTo(0); position = 0
                        }
                        v.start(); playing = true
                    }
                }, modifier = Modifier.size(32.dp)) {
                    Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        if (playing) "Pause" else "Play", Modifier.size(21.dp), tint = Color.White)
                }
                IconButton(onClick = {
                    val v = player ?: return@IconButton
                    if (!prepared) return@IconButton
                    v.pause(); v.seekTo(0)
                    playing = false; position = 0
                }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Filled.Stop, "Stop", Modifier.size(19.dp), tint = Color.White)
                }
                Text("${formatDuration(position)} / ${formatDuration(duration)}", color = Color.White,
                    fontSize = 10.sp, maxLines = 1)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = {
                    player?.pause()
                    playing = false
                    onOpenExternal()
                }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, "Open in video player", Modifier.size(21.dp), tint = Color.White)
                }
            }
        }
    }
}

private fun prettyName(name: String): String =
    if ('%' in name) runCatching { java.net.URLDecoder.decode(name, "UTF-8") }.getOrDefault(name) else name

private fun videoAspect(file: File): Float = runCatching {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(file.absolutePath)
        val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        if (w > 0 && h > 0) w.toFloat() / h.toFloat() else 16f / 9f
    } finally {
        retriever.release()
    }
}.getOrDefault(16f / 9f)

private fun formatDuration(ms: Int): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

private fun extensionForMime(raw: String): String = when (raw.substringBefore(';').trim().lowercase()) {
    "video/mp4" -> ".mp4"; "video/x-matroska" -> ".mkv"; "video/webm" -> ".webm"
    "video/quicktime" -> ".mov"; "video/x-msvideo" -> ".avi"; "video/3gpp" -> ".3gp"
    "video/3gpp2" -> ".3g2"; "video/mpeg" -> ".mpeg"; "video/mp2t" -> ".ts"; "video/ogg" -> ".ogv"
    "audio/mp4" -> ".m4a"; "audio/mpeg" -> ".mp3"; "audio/ogg" -> ".ogg"; "audio/wav" -> ".wav"
    "audio/flac" -> ".flac"; "audio/amr" -> ".amr"; "audio/webm" -> ".weba"
    "image/jpeg" -> ".jpg"; "image/png" -> ".png"; "image/gif" -> ".gif"; "image/webp" -> ".webp"
    else -> ""
}

@Composable
private fun ImageLightboxDialog(
    file: File,
    name: String,
    mime: String,
    onSave: () -> Unit,
    onOpenExternal: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var scale by remember(file) { mutableFloatStateOf(1f) }
    var offset by remember(file) { mutableStateOf(Offset.Zero) }
    var showChrome by remember(file) { mutableStateOf(true) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .pointerInput(file) {
                    detectTapGestures(
                        onTap = { showChrome = !showChrome },
                        onDoubleTap = {
                            if (scale > 1.05f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                scale = 2.5f
                            }
                        }
                    )
                }
                .pointerInput(file) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (scale * zoom).coerceIn(1f, 5f)
                        scale = nextScale
                        offset = if (nextScale <= 1.01f) {
                            Offset.Zero
                        } else {
                            val maxX = size.width * (nextScale - 1f) * 0.5f
                            val maxY = size.height * (nextScale - 1f) * 0.5f
                            Offset(
                                (offset.x + pan.x).coerceIn(-maxX, maxX),
                                (offset.y + pan.y).coerceIn(-maxY, maxY)
                            )
                        }
                    }
                }
        ) {
            AsyncImage(
                model = file,
                contentDescription = name,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y
                    )
            )
            if (showChrome) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.55f))
                        .statusBarsPadding()
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close", tint = Color.White)
                    }
                    Text(
                        text = name,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f).padding(horizontal = 6.dp)
                    )
                    IconButton(onClick = onSave) {
                        Icon(Icons.Filled.Download, contentDescription = "Save image", tint = Color.White)
                    }
                    IconButton(onClick = { shareFileWithChooser(context, file, mime, name) }) {
                        Icon(Icons.Filled.Share, contentDescription = "Share image", tint = Color.White)
                    }
                    IconButton(onClick = onOpenExternal) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open in another app", tint = Color.White)
                    }
                }
            }
        }
    }
}

private fun shareFileWithChooser(
    context: android.content.Context,
    file: File,
    mime: String,
    displayName: String = file.name
) {
    runCatching {
        val (viewerFile, trueMime) = WardFileProvider.prepareViewerFile(
            context = context,
            src = file,
            displayName = displayName,
            declaredMime = mime
        )
        val uri = FileProvider.getUriForFile(context, "org.ward.android.files", viewerFile)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = trueMime.ifBlank { "image/*" }
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        AppLockStore.beginExternalActivity()
        context.startActivity(Intent.createChooser(shareIntent, displayName))
    }.onFailure {
        AppLockStore.endExternalActivity()
        android.widget.Toast.makeText(context, "Could not share file", android.widget.Toast.LENGTH_SHORT).show()
    }
}

private fun openWithDefaultApp(
    context: android.content.Context,
    file: File,
    mime: String,
    displayName: String = file.name
) {
    runCatching {
        val (viewerFile, trueMime) = WardFileProvider.prepareViewerFile(
            context = context,
            src = file,
            displayName = displayName,
            declaredMime = mime
        )
        val uri = FileProvider.getUriForFile(context, "org.ward.android.files", viewerFile)
        // Do NOT attach ClipData.newRawUri("", uri) here: newRawUri tags the ClipData as
        // `text/uri-list`, which causes Google Photos' HostPhotoPagerActivity to treat a single
        // image URI as an unresolved multi-item collection and loop its circular progress bar
        // until timeout. FLAG_GRANT_READ_URI_PERMISSION grants read permission to intent.data
        // directly on ACTION_VIEW.
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, trueMime.ifBlank { "application/octet-stream" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        AppLockStore.beginExternalActivity()
        context.startActivity(intent)
    }.onFailure {
        AppLockStore.endExternalActivity()
        android.widget.Toast.makeText(context, "No app can open this file", android.widget.Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun AudioAttachment(file: File?, name: String, loading: Boolean, failed: Boolean,
                            progress: Float?, mime: String, encrypted: Boolean, pending: Boolean,
                            onDownload: () -> Unit, onLongClick: () -> Unit) {
    val context = LocalContext.current
    var player by remember(file) { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember(file) { mutableStateOf(false) }
    var duration by remember(file) { mutableStateOf(0) }
    DisposableEffect(file) { onDispose { player?.release(); player = null } }
    Row(verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.combinedClickable(onClick = {}, onLongClick = onLongClick).padding(4.dp)) {
        FilledIconButton(onClick = {
            if (file == null) return@FilledIconButton
            if (playing) { runCatching { player?.pause() }; playing = false }
            else {
                if (player == null) {
                    val created = MediaPlayer()
                    runCatching {
                        created.setDataSource(file.absolutePath)
                        created.setOnPreparedListener { mp ->
                            duration = mp.duration
                            mp.start()
                            playing = true
                        }
                        created.setOnCompletionListener { playing = false }
                        created.setOnErrorListener { mp, _, _ ->
                            playing = false
                            mp.release()
                            if (player === mp) player = null
                            android.widget.Toast.makeText(context, "Could not play audio", android.widget.Toast.LENGTH_SHORT).show()
                            true
                        }
                        player = created
                        created.prepareAsync()
                    }.onFailure {
                        created.release()
                        player = null
                        playing = false
                        android.widget.Toast.makeText(context, "Could not play audio", android.widget.Toast.LENGTH_SHORT).show()
                    }
                } else {
                    runCatching { player?.start(); playing = true }
                        .onFailure { playing = false }
                }
            }
        }, enabled = file != null) {
            Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playing) "Pause" else "Play")
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(if (loading) "Voice message…" else name, fontSize = 13.sp)
            if (loading) {
                if (progress != null) LinearProgressIndicator(progress = { progress },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                else LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                Text("Downloading… ${if (progress != null) "${(progress * 100).toInt()}%" else ""}",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text(
                    when {
                        pending -> "Sending…"
                        failed -> "Download failed"
                        duration > 0 -> "${duration / 1000}s · ${if (encrypted) "encrypted audio" else "audio"}"
                        else -> "Voice message"
                    },
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        IconButton(onClick = { if (file == null) onDownload() else openWithDefaultApp(context, file, mime, name) }, enabled = file != null || !loading) {
            Icon(if (file == null) Icons.Filled.Download else Icons.AutoMirrored.Filled.OpenInNew,
                if (file == null) "Download audio" else "Open audio with another app")
        }
    }
}

fun formatBytes(size: Long): String = when {
    size > 1_000_000 -> "%.1f MB".format(size / 1_000_000.0)
    size > 1_000 -> "%.0f kB".format(size / 1_000.0)
    else -> "$size B"
}


/** Keep unknown-size attachments manual on metered networks instead of downloading without limit. */
internal fun shouldAutoDownload(hasLocalFile: Boolean, isLocalUrl: Boolean, size: Long,
                                limitBytes: Long, allowUnmetered: Boolean): Boolean =
    hasLocalFile || isLocalUrl || (limitBytes > 0L && size > 0L && size <= limitBytes) || allowUnmetered
