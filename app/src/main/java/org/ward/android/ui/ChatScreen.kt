package org.ward.android.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlin.math.abs
import kotlin.math.roundToInt
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.ward.android.data.*
import org.ward.android.parseReactions
import org.ward.android.service.ScheduledMessage
import org.ward.android.service.ScheduledSendStore
import org.ward.android.util.AppLockStore
import org.ward.android.util.Colors
import org.ward.android.util.TimeUtil
import org.ward.android.xmpp.OccupantInfo
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(vm: AppViewModel) {
    val chat by vm.selectedChatEntity.collectAsState()
    val timeline by vm.timeline.collectAsState()
    val contacts by vm.contacts.collectAsState()
    val typing by vm.typing.collectAsState()
    val accounts by vm.accounts.collectAsState()
    val allChats by vm.chats.collectAsState()
    val states by vm.states.collectAsState()
    val appSettings by vm.settings.state.collectAsState()
    val c = chat ?: return
    val account = accounts.firstOrNull { it.id == c.accountId }
    val contact = contacts.firstOrNull { it.accountId == c.accountId && it.jid == c.jid }
    val listState = remember(c.id) { LazyListState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val layoutDirection = LocalLayoutDirection.current
    val density = LocalDensity.current
    val maxSwipe = with(density) { configuration.screenWidthDp.dp.toPx() }
    var swipeOffset by remember { mutableFloatStateOf(0f) }
    val defaultComposerPx = with(density) { 64.dp.roundToPx() }
    var composerHeightPx by remember(c.id) { mutableIntStateOf(defaultComposerPx) }
    val composerHeight = with(density) { composerHeightPx.toDp() }
    fun closeChatAnimated() {
        scope.launch {
            animate(swipeOffset, maxSwipe, animationSpec = tween(220)) { value, _ -> swipeOffset = value }
            vm.selectChat(null)
        }
    }
    var searchMode by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    var messageDetails by remember { mutableStateOf<MessageEntity?>(null) }
    var members by remember { mutableStateOf(false) }
    var selectedMessage by remember { mutableStateOf<MessageEntity?>(null) }
    var forwardMessage by remember { mutableStateOf<MessageEntity?>(null) }
    var replyTo by remember { mutableStateOf<MessageEntity?>(null) }
    var editing by remember { mutableStateOf<MessageEntity?>(null) }
    var devices by remember { mutableStateOf(false) }
    var passwordOpen by remember { mutableStateOf(false) }
    var matrixReauthOpen by remember { mutableStateOf(false) }
    var text by remember(c.id) { mutableStateOf(c.draft) }
    // Picked files wait here until the send button, like the attachment tray in Google Messages.
    var pending by remember(c.id) { mutableStateOf<List<PendingAttachment>>(emptyList()) }
    val attach = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        AppLockStore.endExternalActivity()
        if (uris.isNotEmpty()) {
            scope.launch {
                val items = withContext(Dispatchers.IO) { uris.mapNotNull { pendingAttachment(context, it) } }
                pending = pending + items
            }
        }
    }
    var attachMenu by remember { mutableStateOf(false) }
    var gifPicker by remember { mutableStateOf(false) }
    var cameraChoice by remember { mutableStateOf(false) }
    var contactPicker by remember { mutableStateOf(false) }
    var scheduleDialog by remember { mutableStateOf(false) }
    var renameDialog by remember { mutableStateOf(false) }
    var showPollComposer by remember { mutableStateOf(false) }
    var activeThreadRoot by remember { mutableStateOf<MessageEntity?>(null) }
    var showPinnedSheet by remember { mutableStateOf(false) }
    var showPowerLevelsSheet by remember { mutableStateOf(false) }
    var showLocationSheet by remember { mutableStateOf(false) }
    var showStickerSheet by remember { mutableStateOf(false) }
    var sourceDialogMsg by remember { mutableStateOf<MessageEntity?>(null) }
    var reportDialogMsg by remember { mutableStateOf<MessageEntity?>(null) }
    val matrixRoomsForAcc by vm.matrixRooms(c.accountId).collectAsState(emptyList())
    val matrixRoom = remember(matrixRoomsForAcc, c.jid) { matrixRoomsForAcc.firstOrNull { it.roomId == c.jid } }
    val matrixReadReceipts by vm.matrixReadReceipts(c.accountId, c.jid).collectAsState(emptyList())
    val matrixPollVotes by vm.matrixPollVotes(c.accountId, c.jid).collectAsState(emptyList())
    val matrixSession = if (account?.isMatrix == true) vm.matrixSession(c.accountId) else null
    val memberProfilesVer by (matrixSession?.memberProfilesVersion
        ?: remember { MutableStateFlow(0L) }).collectAsState()
    val seenReadersByEvent: Map<String, Set<String>> = remember(matrixReadReceipts) {
        if (matrixReadReceipts.isEmpty()) emptyMap()
        else {
            val map = HashMap<String, MutableSet<String>>()
            for (r in matrixReadReceipts) {
                if (r.eventId.isNotBlank() && r.userId.isNotBlank()) {
                    map.getOrPut(r.eventId) { HashSet() }.add(r.userId)
                }
            }
            map
        }
    }
    val pollVotesByEvent: Map<String, List<MatrixPollVoteEntity>> = remember(matrixPollVotes) {
        if (matrixPollVotes.isEmpty()) emptyMap() else matrixPollVotes.groupBy { it.pollEventId }
    }
    var editingScheduled by remember { mutableStateOf<ScheduledMessage?>(null) }
    val schedVersion by ScheduledSendStore.version.collectAsState()
    val scheduled = remember(c.id, schedVersion) { ScheduledSendStore.forChat(context, c.id) }
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    var pendingCameraFile by remember { mutableStateOf<File?>(null) }

    fun handleCameraResult(ok: Boolean, video: Boolean) {
        AppLockStore.endExternalActivity()
        val uri = pendingCameraUri
        val file = pendingCameraFile
        pendingCameraUri = null
        pendingCameraFile = null
        if (ok && uri != null) {
            pending = pending + PendingAttachment(uri, file?.name ?: "camera", if (video) "video/mp4" else "image/jpeg",
                file?.length() ?: 0)
        } else file?.delete()
    }

    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        handleCameraResult(ok, video = false)
    }
    val captureVideo = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()) { ok ->
        handleCameraResult(ok, video = true)
    }

    fun launchCamera(video: Boolean) {
        val extension = if (video) "mp4" else "jpg"
        val file = File(context.cacheDir, "camera-${System.currentTimeMillis()}.$extension")
        val uri = runCatching {
            FileProvider.getUriForFile(context, "org.ward.android.files", file)
        }.getOrNull()
        if (uri == null) {
            file.delete()
            android.widget.Toast.makeText(context, "Could not prepare the camera file",
                android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        pendingCameraUri = uri
        pendingCameraFile = file
        AppLockStore.beginExternalActivity()
        runCatching { if (video) captureVideo.launch(uri) else takePicture.launch(uri) }
            .onFailure {
                AppLockStore.endExternalActivity()
                pendingCameraUri = null
                pendingCameraFile = null
                file.delete()
                android.widget.Toast.makeText(context, "No camera app is available",
                    android.widget.Toast.LENGTH_SHORT).show()
            }
    }

    val locationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.any { it }) {
            vm.core.scope.launch { shareLocation(vm, c, context) }
        } else {
            android.widget.Toast.makeText(context, "Location permission is required",
                android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    fun requestLocation() {
        val fine = androidx.core.content.ContextCompat.checkSelfPermission(context,
            Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val coarse = androidx.core.content.ContextCompat.checkSelfPermission(context,
            Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (fine || coarse) {
            vm.core.scope.launch { shareLocation(vm, c, context) }
        } else {
            locationPermission.launch(arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }

    var recorder by remember(c.id) { mutableStateOf<MediaRecorder?>(null) }
    var voiceStartedAt by remember(c.id) { mutableLongStateOf(0L) }
    // Keep the rapidly changing waveform in a State object and read it only inside the composer,
    // so a 12 fps recording preview does not recompose the whole message list.
    val voiceState = remember(c.id) { mutableStateOf(VoiceUiState()) }
    fun currentVoice() = voiceState.value
    var composerEmoji by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    fun releaseVoiceResources() {
        recorder?.let { r ->
            runCatching { r.stop() }
            runCatching { r.release() }
        }
        recorder = null
    }

    fun startVoice() {
        if (recorder != null) return
        currentVoice().file?.delete()
        val f = File(context.cacheDir, "voice-${System.currentTimeMillis()}.m4a")
        var r: MediaRecorder? = null
        try {
            r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
            // VOICE_COMMUNICATION asks the platform for its voice-processing path, which normally
            // includes noise suppression and automatic gain control while recording a voice note.
            r.setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(96000)
            r.setAudioSamplingRate(44100)
            r.setAudioChannels(1)
            r.setOutputFile(f.absolutePath)
            r.prepare()
            r.start()
            recorder = r
            voiceStartedAt = SystemClock.elapsedRealtime()
            voiceState.value = VoiceUiState(open = true, phase = VoicePhase.Recording, file = f,
                noiseCancellation = true)
        } catch (e: Exception) {
            runCatching { r?.release() }
            f.delete()
            voiceState.value = VoiceUiState(open = true,
                error = "Could not start recording: ${e.message ?: "microphone unavailable"}")
        }
    }

    fun stopVoice() {
        val r = recorder ?: return
        recorder = null
        val elapsed = (SystemClock.elapsedRealtime() - voiceStartedAt).coerceAtLeast(0L)
        var failed = false
        runCatching { r.stop() }.onFailure { failed = true }
        runCatching { r.release() }
        val v = currentVoice()
        val f = v.file
        if (failed || f == null || f.length() <= 1000L) {
            f?.delete()
            voiceState.value = v.copy(phase = VoicePhase.Idle, file = null, elapsedMs = 0L,
                waveform = emptyList(), noiseCancellation = null,
                error = "That recording was too short. Tap the microphone and try again.")
        } else {
            voiceState.value = v.copy(phase = VoicePhase.Review, elapsedMs = elapsed,
                noiseCancellation = null, error = "")
        }
    }

    fun restartVoice() {
        currentVoice().file?.delete()
        releaseVoiceResources()
        voiceState.value = currentVoice().copy(phase = VoicePhase.Idle, file = null,
            elapsedMs = 0L, waveform = emptyList(), noiseCancellation = null, error = "")
        startVoice()
    }

    fun cancelVoice() {
        releaseVoiceResources()
        currentVoice().file?.delete()
        voiceState.value = VoiceUiState()
    }

    fun attachVoice() {
        val f = currentVoice().file ?: return
        if (f.length() <= 1000L) {
            voiceState.value = currentVoice().copy(error = "That recording is too short to send.")
            return
        }
        // The outbox copies the file before uploading, but keep the cache file around until the
        // upload has read it. The document cache is cleaned up by the system later.
        vm.sendFile(Uri.fromFile(f))
        voiceState.value = VoiceUiState()
    }

    fun toggleVoice() {
        val v = currentVoice()
        when {
            !v.open -> {
                keyboard?.hide()
                focusManager.clearFocus()
                voiceState.value = VoiceUiState(open = true)
            }
            v.phase == VoicePhase.Recording -> stopVoice()
            else -> cancelVoice()
        }
    }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startVoice()
        else voiceState.value = currentVoice().copy(open = true,
            error = "Microphone permission is required to record voice messages.")
    }

    fun handleVoiceAction(action: VoiceAction) {
        when (action) {
            VoiceAction.Start -> if (androidx.core.content.ContextCompat.checkSelfPermission(context,
                    android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                startVoice()
            } else {
                micPermission.launch(android.Manifest.permission.RECORD_AUDIO)
            }
            VoiceAction.Stop -> stopVoice()
            VoiceAction.Restart -> restartVoice()
            VoiceAction.Cancel -> cancelVoice()
            VoiceAction.Attach -> attachVoice()
        }
    }

    DisposableEffect(c.id) {
        onDispose {
            recorder?.let { r -> runCatching { r.stop() }; runCatching { r.release() } }
            recorder = null
            currentVoice().file?.delete()
        }
    }

    // Key only on the recorder, not on the rapidly changing VoiceUiState, so updating the
    // waveform does not invalidate this whole screen's composition scope.
    LaunchedEffect(recorder) {
        val activeRecorder = recorder ?: return@LaunchedEffect
        if (voiceState.value.phase != VoicePhase.Recording) return@LaunchedEffect
        val startedAt = voiceStartedAt
        while (true) {
            if (voiceState.value.phase != VoicePhase.Recording) break
            val amplitude = runCatching { activeRecorder.maxAmplitude }.getOrDefault(0)
            val level = (amplitude / 32767f).coerceIn(0f, 1f)
            val v = voiceState.value
            voiceState.value = v.copy(
                elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L),
                waveform = (v.waveform + level).takeLast(48)
            )
            delay(80)
        }
    }

    var pendingVideoCall by remember { mutableStateOf(false) }
    val callPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val micOk = androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val camOk = !pendingVideoCall || androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (micOk && camOk) {
            vm.core.session(c.accountId)?.startCall(c, pendingVideoCall)
        } else {
            android.widget.Toast.makeText(context, "Microphone/camera permission required for calls", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    fun startCall(video: Boolean) {
        pendingVideoCall = video
        val needed = if (video) arrayOf(android.Manifest.permission.RECORD_AUDIO, android.Manifest.permission.CAMERA)
            else arrayOf(android.Manifest.permission.RECORD_AUDIO)
        val missing = needed.filter { androidx.core.content.ContextCompat.checkSelfPermission(context, it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) vm.core.session(c.accountId)?.startCall(c, video)
        else callPermission.launch(missing.toTypedArray())
    }
    BackHandler {
        if (searchMode) searchMode = false else if (selectedMessage != null) selectedMessage = null else closeChatAnimated()
    }
    val isMatrix = account?.isMatrix == true
    var matrixPeerId by remember(c.id) { mutableStateOf(matrixSession?.peerUserIdForRoom(c.jid)) }
    val isMatrixDirect = isMatrix && (
        c.type == "chat" ||
            matrixRoom?.isDirect == true ||
            !matrixPeerId.isNullOrBlank() ||
            (c.memberCount in 1..2 && c.subject.isBlank() && matrixRoom?.canonicalAlias.isNullOrBlank() && matrixRoom?.joinRule != "public")
        )
    val matrixPeerContact = remember(contacts, c.accountId, matrixPeerId) {
        matrixPeerId?.let { pid -> contacts.firstOrNull { it.accountId == c.accountId && it.jid == pid } }
    }
    var loadingOlder by remember(c.id) { mutableStateOf(false) }
    var historyExhausted by remember(c.id) { mutableStateOf(false) }
    var lastBackfillRetryMs by remember(c.id) { mutableLongStateOf(0L) }
    var suppressAutoLoadUntilMs by remember(c.id) { mutableLongStateOf(0L) }
    var highlightedMessageId by remember(c.id) { mutableStateOf<Long?>(null) }
    var highlightSeq by remember(c.id) { mutableIntStateOf(0) }
    var lastBottomId by remember(c.id) { mutableStateOf<Long?>(null) }
    var lastBottomTs by remember(c.id) { mutableLongStateOf(0L) }
    var didInitialBackfillCheck by remember(c.id) { mutableStateOf(false) }
    var searchMatches by remember(c.id) { mutableStateOf<List<MessageEntity>>(emptyList()) }
    LaunchedEffect(c.id, search) {
        if (search.isBlank()) {
            searchMatches = emptyList()
        } else {
            delay(180)
            searchMatches = vm.searchChatMessages(c.id, search).distinctBy { it.id }
        }
    }
    val isTimelineReady = timeline.chatId == c.id && timeline.loaded
    val baseReversed = if (isTimelineReady) timeline.reversedMessages else emptyList()
    val reversedMessages = if (search.isNotBlank()) searchMatches else baseReversed
    val messagesByRef = remember(reversedMessages) {
        HashMap<String, MessageEntity>(reversedMessages.size * 2).apply {
            for (msg in reversedMessages) {
                msg.stanzaId?.takeIf { it.isNotBlank() }?.let { put(it, msg) }
                if (msg.originId.isNotBlank()) putIfAbsent(msg.originId, msg)
                if (msg.msgId.isNotBlank()) putIfAbsent(msg.msgId, msg)
                putIfAbsent(msg.id.toString(), msg)
            }
        }
    }
    val showTopLoader = isMatrix && search.isBlank() && loadingOlder
    val reversedScheduled = remember(scheduled) { scheduled.asReversed().distinctBy { it.id } }
    val latestTimeline by rememberUpdatedState(timeline)
    val latestIsTimelineReady by rememberUpdatedState(isTimelineReady)
    val latestReversedMessages by rememberUpdatedState(reversedMessages)
    val latestReversedScheduled by rememberUpdatedState(reversedScheduled)
    val latestSearch by rememberUpdatedState(search)
    fun triggerLoadOlder() {
        if (!latestIsTimelineReady || loadingOlder || latestSearch.isNotBlank()) return
        val tl = latestTimeline
        if (tl.totalCount > tl.reversedMessages.size) {
            val step = if (isMatrix) {
                AppViewModel.ChatTimelineState.MATRIX_WINDOW_STEP
            } else {
                AppViewModel.ChatTimelineState.XMPP_WINDOW_STEP
            }
            vm.expandMessageWindow(step)
            return
        }
        if (!isMatrix || historyExhausted) return
        loadingOlder = true
        vm.loadOlder(c, 60) { count ->
            when {
                count == -1 -> historyExhausted = true
                count > 0 -> vm.expandMessageWindow(count.coerceAtLeast(AppViewModel.ChatTimelineState.MATRIX_WINDOW_STEP))
                else -> lastBackfillRetryMs = SystemClock.elapsedRealtime()
            }
            loadingOlder = false
        }
    }
    val latestTriggerLoadOlder by rememberUpdatedState(::triggerLoadOlder)
    LaunchedEffect(highlightedMessageId, highlightSeq) {
        val hid = highlightedMessageId ?: return@LaunchedEffect
        delay(3000L)
        if (highlightedMessageId == hid) {
            highlightedMessageId = null
        }
    }
    fun jumpToMessageRef(rawRef: String) {
        val ref = rawRef.trim()
        if (ref.isBlank()) return
        scope.launch {
            var target = messagesByRef[ref]
                ?: vm.findMessageAndExpandWindow(c.id, ref)
            if (target == null && isMatrix && matrixSession != null && !historyExhausted) {
                repeat(3) {
                    if (target != null || historyExhausted) return@repeat
                    suppressAutoLoadUntilMs = SystemClock.elapsedRealtime() + 2000L
                    val added = matrixSession.loadOlder(c, 60)
                    if (added <= 0) {
                        if (added == -1) historyExhausted = true
                        return@repeat
                    }
                    delay(90)
                    target = vm.findMessageAndExpandWindow(c.id, ref)
                }
            }
            val resolved = target ?: run {
                android.widget.Toast.makeText(
                    context,
                    "Original message is not in loaded history",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
                return@launch
            }
            suppressAutoLoadUntilMs = SystemClock.elapsedRealtime() + 1600L
            if (latestSearch.isNotBlank() && latestReversedMessages.none { it.id == resolved.id }) {
                search = ""
            }
            highlightedMessageId = resolved.id
            highlightSeq++
            // Wait up to a few frames for the expanded SQL window to emit and lay out.
            var revIdx = latestReversedMessages.indexOfFirst { it.id == resolved.id }
            repeat(6) {
                if (revIdx >= 0) return@repeat
                withFrameNanos { }
                revIdx = latestReversedMessages.indexOfFirst { it.id == resolved.id }
            }
            if (revIdx >= 0) {
                val itemIdx = 1 + latestReversedScheduled.size + revIdx
                val scrollTarget = if (revIdx <= 1) 0 else (itemIdx - 2).coerceAtLeast(0)
                if (abs(listState.firstVisibleItemIndex - scrollTarget) > 35) {
                    val preIdx = if (listState.firstVisibleItemIndex > scrollTarget) {
                        (scrollTarget + 6).coerceAtMost(1 + latestReversedScheduled.size + latestReversedMessages.size)
                    } else {
                        (scrollTarget - 6).coerceAtLeast(0)
                    }
                    listState.scrollToItem(preIdx)
                }
                listState.animateScrollToItem(scrollTarget)
            }
        }
    }
    LaunchedEffect(c.id) {
        swipeOffset = 0f
        vm.selectChat(c.id)
        vm.core.refreshPeerCapabilities(c)
        if (c.isGroup && !c.joined && !c.isRequest) vm.core.session(c.accountId)?.joinRoom(c)
        if (vm.settings.bool("pgp.enabled")) {
            vm.core.xmppSession(c.accountId)?.ensurePgp()
            vm.core.xmppSession(c.accountId)?.refreshPgp(c.jid)
        }
        vm.markRead()
    }
    LaunchedEffect(c.id, isTimelineReady) {
        if (!isTimelineReady || didInitialBackfillCheck) return@LaunchedEffect
        didInitialBackfillCheck = true
        val newest = reversedMessages.firstOrNull()
        lastBottomId = newest?.id
        lastBottomTs = newest?.timestamp ?: 0L
        vm.markRead()
        if (isMatrix && timeline.totalCount < 30 && !loadingOlder && !historyExhausted) {
            latestTriggerLoadOlder()
        }
    }
    val accountOnline = states[c.accountId]?.state == "online"
    LaunchedEffect(c.id, isMatrix, c.joined, accountOnline) {
        if (isMatrix && matrixSession != null && c.joined && (accountOnline || matrixSession.nativeHandle != 0L)) {
            val info = matrixSession.getRoomMembersInfo(c.jid, c.id)
            if (info != null && info.get("error")?.asString.isNullOrBlank()) {
                val peer = info.get("direct_peer")?.asString?.takeIf { it.startsWith("@") }
                val direct = (info.get("is_direct")?.asBoolean == true) || c.type == "chat"
                val resolvedName = info.get("name")?.asString?.takeIf { it.isNotBlank() && !it.startsWith("!") }
                val resolvedAvatar = info.get("avatar_url")?.asString?.takeIf { it.isNotBlank() }
                if (peer != null) matrixPeerId = peer
                val currentChat = vm.core.dao.chat(c.id) ?: c
                val nextType = if (direct) "chat" else currentChat.type
                val nextName = if (currentChat.name.isBlank() || currentChat.name.startsWith("!")) {
                    resolvedName ?: currentChat.name
                } else currentChat.name
                val nextAvatar = currentChat.avatar.ifBlank { resolvedAvatar.orEmpty() }
                if (nextType != currentChat.type || nextName != currentChat.name || nextAvatar != currentChat.avatar) {
                    vm.core.dao.updateChatMetadata(currentChat.id, nextType, nextName, nextAvatar, currentChat.memberCount)
                }
            }
        }
    }
    LaunchedEffect(c.id) {
        snapshotFlow {
            val tl = latestTimeline
            val hasMoreLocal = tl.totalCount > tl.reversedMessages.size
            val canLoadMore = hasMoreLocal || (isMatrix && !historyExhausted)
            val totalBeforeLoader = 1 + latestReversedScheduled.size + latestReversedMessages.size
            val lastVisibleIdx = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val shouldLoad = latestIsTimelineReady &&
                latestSearch.isBlank() &&
                !loadingOlder &&
                canLoadMore &&
                latestReversedMessages.isNotEmpty() &&
                lastVisibleIdx >= (totalBeforeLoader - 15).coerceAtLeast(1)
            shouldLoad to lastVisibleIdx
        }
            .distinctUntilChanged()
            .collect { (shouldLoad, _) ->
                if (shouldLoad) {
                    val now = SystemClock.elapsedRealtime()
                    if (now < suppressAutoLoadUntilMs) return@collect
                    val tl = latestTimeline
                    val hasMoreLocal = tl.totalCount > tl.reversedMessages.size
                    if (hasMoreLocal || now - lastBackfillRetryMs >= 2000L) {
                        latestTriggerLoadOlder()
                    }
                }
            }
    }
    LaunchedEffect(c.id, isTimelineReady, reversedMessages.firstOrNull()?.id) {
        if (!isTimelineReady) return@LaunchedEffect
        val newest = reversedMessages.firstOrNull() ?: return@LaunchedEffect
        val wasUninitialized = lastBottomId == null
        val isNewTail = newest.id != lastBottomId && newest.timestamp >= lastBottomTs
        lastBottomId = newest.id
        if (newest.timestamp > lastBottomTs) lastBottomTs = newest.timestamp
        if (wasUninitialized && search.isBlank()) {
            vm.markRead()
        } else if (isNewTail && search.isBlank()) {
            val nearBottom = listState.firstVisibleItemIndex <= 4
            if (nearBottom || newest.direction == 1) {
                listState.animateScrollToItem(0)
            }
            vm.markRead()
        }
    }
    // Persist the draft after a short idle period instead of writing on every keystroke.
    LaunchedEffect(c.id) {
        snapshotFlow { text }.drop(1).collectLatest { value ->
            delay(500)
            vm.setDraft(value)
        }
    }
    // Typing indicators are deliberately throttled: one composing stanza per 3 seconds while
    // the user is actually changing the text, then one paused after 4 seconds of no changes.
    LaunchedEffect(c.id) {
        var lastComposing = 0L
        var typingActive = false
        var pausedJob: Job? = null
        snapshotFlow { text }.drop(1).collect { value ->
            if (value.isBlank()) {
                pausedJob?.cancel()
                pausedJob = null
                if (typingActive) {
                    vm.typing("active")
                    typingActive = false
                }
                return@collect
            }
            val now = System.currentTimeMillis()
            if (!typingActive || now - lastComposing >= 3_000) {
                vm.typing("composing")
                lastComposing = now
                typingActive = true
            }
            pausedJob?.cancel()
            pausedJob = launch {
                delay(4_000)
                if (typingActive) {
                    vm.typing("paused")
                    typingActive = false
                }
            }
        }
    }
    // Keep the newest message above the floating composer when its height changes (keyboard,
    // voice recorder, attachment menu).
    LaunchedEffect(composerHeightPx) {
        if (reversedMessages.isNotEmpty() && search.isBlank() && listState.firstVisibleItemIndex <= 4) {
            listState.scrollToItem(0)
        }
    }
    // When the keyboard opens near the bottom of the conversation, keep index 0 anchored above
    // the composer without yanking the user away if they scrolled deep into older history.
    val imeVisible = WindowInsets.isImeVisible
    LaunchedEffect(imeVisible) {
        if (imeVisible && !searchMode && reversedMessages.isNotEmpty() && search.isBlank() && listState.firstVisibleItemIndex <= 6) {
            delay(180)
            listState.animateScrollToItem(0)
        }
    }
    Scaffold(
        modifier = Modifier.fillMaxSize()
            .offset { IntOffset(swipeOffset.roundToInt(), 0) },
        topBar = {
            // Scaffold expects a single top-bar composable. Emitting the app bar and the search
            // field as siblings makes Scaffold place both at y=0, which hides the search field
            // under the status bar. A Column keeps them stacked and lets Scaffold measure both.
            Column(Modifier.fillMaxWidth()) {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.background),
                navigationIcon = { WardBackButton { closeChatAnimated() } },
                title = {
                    val effectiveContact = contact ?: matrixPeerContact
                    val isGroupHeader = c.isGroup && !isMatrixDirect
                    val peerHeaderPhoto = remember(matrixPeerId, memberProfilesVer) {
                        matrixPeerId?.let { matrixSession?.memberAvatar(it) }.orEmpty()
                    }
                    val headerPhoto = if (isGroupHeader) {
                        c.avatar
                    } else {
                        effectiveContact?.avatar?.ifBlank { peerHeaderPhoto.ifBlank { c.avatar } }
                            ?: peerHeaderPhoto.ifBlank { c.avatar }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { details = true }) {
                        Avatar(c.displayName, 34, photo = headerPhoto,
                            show = if (isGroupHeader || isMatrix) null else effectiveContact?.presence)
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(c.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 17.sp)
                            val sub = when {
                                typing[c.id] != null -> "${typing[c.id]} is typing…"
                                isGroupHeader && !c.joined -> c.joinError.ifBlank { "Not joined" }
                                isGroupHeader && c.subject.isNotBlank() -> c.subject.lineSequence().first()
                                isGroupHeader -> "${c.memberCount} members"
                                isMatrixDirect -> matrixPeerId ?: c.jid
                                effectiveContact != null -> presenceText(effectiveContact)
                                else -> c.jid
                            }
                            Text(sub, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                },
                actions = {
                    if ((c.type == "chat" || isMatrixDirect) && vm.settings.bool("calls.enabled")) {
                        IconButton(onClick = { startCall(false) }) {
                            Icon(Icons.Filled.Call, "Audio call")
                        }
                        IconButton(onClick = { startCall(true) }) {
                            Icon(Icons.Filled.Videocam, "Video call")
                        }
                    }
                    val effEnc = vm.core.effectiveEncryption(c, account)
                    val lockTint = when {
                        isMatrix && effEnc == "matrix_e2ee" -> Color(0xFF3584E4)
                        isMatrix -> Color(0xFFE01B24)
                        else -> MaterialTheme.colorScheme.primary
                    }
                    Icon(Icons.Filled.Lock, encryptionLabel(c, effEnc), tint = lockTint)
                    if (c.isGroup && !isMatrixDirect) IconButton(onClick = { members = true }) { Icon(Icons.Filled.People, "Members") }
                    IconButton(onClick = { searchMode = !searchMode }) { Icon(Icons.Filled.Search, "Search") }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Menu") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Details") }, leadingIcon = { Icon(Icons.Filled.Info, null) }, onClick = { menu = false; details = true })
                            DropdownMenuItem(
                                text = { Text("Re-sync history") },
                                leadingIcon = { Icon(Icons.Filled.Refresh, null) },
                                onClick = {
                                    menu = false
                                    android.widget.Toast.makeText(context, "Re-syncing chat history…", android.widget.Toast.LENGTH_SHORT).show()
                                    vm.resyncChat(c) { summary ->
                                        android.widget.Toast.makeText(context, summary, android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                }
                            )
                            if (isMatrix && !isMatrixDirect && vm.settings.bool("calls.enabled")) {
                                DropdownMenuItem(text = { Text("Group Call (MatrixRTC)") }, leadingIcon = { Icon(Icons.Filled.Call, null) },
                                    onClick = { menu = false; startCall(false) })
                            }
                            if (isMatrix) {
                                DropdownMenuItem(text = { Text("Members") }, leadingIcon = { Icon(Icons.Filled.People, null) },
                                    onClick = { menu = false; members = true })
                            }
                            DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Filled.Edit, null) }, onClick = { menu = false; renameDialog = true })
                            DropdownMenuItem(text = { Text(if (c.pinned) "Unpin" else "Pin") }, leadingIcon = { Icon(Icons.Filled.PushPin, null) },
                                onClick = { menu = false; vm.setPinned(c, !c.pinned) })
                            DropdownMenuItem(text = { Text(if (c.archived) "Unarchive" else "Archive") }, leadingIcon = { Icon(Icons.Filled.Archive, null) },
                                onClick = { menu = false; vm.setArchived(c, !c.archived) })
                            DropdownMenuItem(text = { Text(if (c.mutedUntil == -1L || c.mutedUntil > System.currentTimeMillis()) "Unmute" else "Mute") },
                                leadingIcon = { Icon(Icons.Filled.NotificationsOff, null) },
                                onClick = { menu = false; vm.setMuted(c, if (c.mutedUntil == -1L) 0 else -1) })
                            if (account?.isMatrix == true) {
                                DropdownMenuItem(text = { Text("Create Poll") }, leadingIcon = { Icon(Icons.Filled.Poll, null) },
                                    onClick = { menu = false; showPollComposer = true })
                                DropdownMenuItem(text = { Text("Pinned Messages") }, leadingIcon = { Icon(Icons.Filled.PushPin, null) },
                                    onClick = { menu = false; showPinnedSheet = true })
                                DropdownMenuItem(text = { Text("Share Location") }, leadingIcon = { Icon(Icons.Filled.LocationOn, null) },
                                    onClick = { menu = false; showLocationSheet = true })
                                DropdownMenuItem(text = { Text("Stickers & Emotes") }, leadingIcon = { Icon(Icons.Filled.EmojiEmotions, null) },
                                    onClick = { menu = false; showStickerSheet = true })
                                DropdownMenuItem(text = { Text("Mark as Unread") }, leadingIcon = { Icon(Icons.Filled.MarkChatUnread, null) },
                                    onClick = {
                                        menu = false
                                        scope.launch { matrixSession?.setMarkedUnread(c.jid, true) }
                                    })
                            }
                            DropdownMenuItem(text = { Text("Export Chat") }, leadingIcon = { Icon(Icons.Filled.Download, null) },
                                onClick = {
                                    menu = false
                                    scope.launch {
                                        val exportDir = File(context.filesDir, "exports").apply { mkdirs() }
                                        val outFile = File(exportDir, "chat-${c.id}-${System.currentTimeMillis()}.md")
                                        val allHistory = withContext(Dispatchers.IO) {
                                            vm.core.dao.messagesNow(c.id, 10_000).asReversed()
                                        }
                                        val md = buildString {
                                            appendLine("# ${c.displayName} (${c.jid})")
                                            appendLine()
                                            allHistory.forEach { m ->
                                                appendLine("- **${m.senderName.ifBlank { m.sender }}** (${TimeUtil.clock(m.timestamp)}): ${m.body}")
                                            }
                                        }
                                        withContext(Dispatchers.IO) { outFile.writeText(md) }
                                        android.widget.Toast.makeText(context, "Exported to ${outFile.name}", android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                })
                            DropdownMenuItem(text = { Text("Clear history…") }, leadingIcon = { Icon(Icons.Filled.DeleteSweep, null) },
                                onClick = { menu = false; vm.clearHistory(c) })
                            DropdownMenuItem(text = { Text(if (c.isGroup && !isMatrixDirect) "Leave group" else "Close chat") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.Logout, null) },
                                onClick = { menu = false; if (c.isGroup && !isMatrixDirect) vm.leaveGroup(c) else vm.closeChat(c) })
                        }
                    }
                }
            )
            if (searchMode) {
                OutlinedTextField(search, { search = it }, placeholder = { Text("Search this chat") },
                    leadingIcon = { Icon(Icons.Filled.Search, null) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp), shape = CircleShape)
            }
            }
        },
        bottomBar = {
            val composerEffEnc = vm.core.effectiveEncryption(c, account)
            val encButtonHex = when (composerEffEnc) {
                "pq", "pqxdh", "spqr", "matrix_e2ee" -> vm.settings.string("appearance.bubble_color_pq", "#3584E4")
                "omemo", "omemo2", "omemo-legacy", "pgp" -> vm.settings.string("appearance.bubble_color_omemo", "#3A944A")
                else -> vm.settings.string("appearance.bubble_color_plain", "#E01B24")
            }
            Composer(chat = c, text = text, onText = { text = it },
                encryptionColor = parseColor(encButtonHex),
                isEncrypted = composerEffEnc != "off",
                replyTo = replyTo, editing = editing,
                onCancelReply = { replyTo = null; editing = null; text = c.draft },
                onSend = {
                    if (currentVoice().open) cancelVoice()
                    val sending = pending
                    when {
                        editing != null -> { vm.edit(editing!!, text); editing = null }
                        sending.isNotEmpty() -> {
                            pending = emptyList()
                            vm.sendFiles(sending.map { it.uri }, caption = text)
                        }
                        else -> vm.send(text, replyTo)
                    }
                    replyTo = null; text = ""
                },
                onSendSilent = {
                    if (currentVoice().open) cancelVoice()
                    if (text.isNotBlank()) {
                        vm.send(text, replyTo, silent = true)
                        replyTo = null; text = ""
                    }
                },
                onScheduleSend = {
                    if (text.isNotBlank()) scheduleDialog = true
                },
                pending = pending,
                onRemovePending = { pending = pending - it },
                onAttach = {
                    if (currentVoice().open) cancelVoice()
                    attachMenu = true
                },
                onEmoji = {
                    if (currentVoice().open) cancelVoice()
                    composerEmoji = true
                },
                sendWithEnter = (appSettings["chats.send_with"] ?: "enter") == "enter",
                voiceState = voiceState,
                onVoiceClick = { toggleVoice() },
                onVoiceAction = { handleVoiceAction(it) },
                onHeightChanged = { composerHeightPx = it })
        }
    ) { pad ->
        // Ignore the bottom bar inset: the transparent composer floats over the messages so
        // they remain visible behind the pill and recorder instead of being clipped by a panel.
        Column(Modifier.fillMaxSize().padding(
            start = pad.calculateStartPadding(layoutDirection),
            top = pad.calculateTopPadding(),
            end = pad.calculateEndPadding(layoutDirection))) {
            if (account != null && states[account.id]?.state != "online") {
                val accState = states[account.id]
                val needsMatrixReauth = account.isMatrix && accState?.state == "auth_error"
                Surface(color = if (needsMatrixReauth) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer) {
                    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (needsMatrixReauth) Icons.Filled.Lock else Icons.Filled.WifiOff, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(accState?.error?.ifBlank { "You are offline. Messages you write are sent when you are back online." }
                            ?: "You are offline. Messages you write are sent when you are back online.",
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        if (needsMatrixReauth) {
                            TextButton(onClick = { matrixReauthOpen = true }) { Text("Sign in again") }
                        } else if (accState?.state == "error" || accState?.state == "offline") {
                            TextButton(onClick = { vm.connect(account) }) { Text("Connect") }
                        }
                    }
                }
            }
            if (c.isRequest) {
                Surface(color = MaterialTheme.colorScheme.tertiaryContainer) {
                    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Person, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (isMatrix) "You have been invited to ${c.displayName}."
                            else "${c.displayName} is not in your contacts. Messages from strangers can be spam.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { vm.core.scope.launch { vm.core.acceptRequest(c.accountId, c.jid) } }) { Text("Accept") }
                        if (isMatrix) {
                            TextButton(onClick = {
                                vm.core.scope.launch {
                                    vm.core.declineRequest(c.accountId, c.jid, block = false)
                                }
                                vm.selectChat(null)
                            }) { Text("Decline") }
                        } else {
                            TextButton(onClick = { vm.block(c.accountId, c.jid, true) }) { Text("Block") }
                        }
                    }
                }
            }
            if (account != null && states[account.id]?.state == "locked") {
                Surface(color = MaterialTheme.colorScheme.tertiaryContainer) {
                    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Lock, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Enter your password to connect.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { passwordOpen = true }) { Text("Connect") }
                    }
                }
            }
            if (c.isGroup && !c.joined) {
                Surface(color = MaterialTheme.colorScheme.tertiaryContainer) {
                    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Warning, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(c.joinError.ifBlank { "You are not in this group right now" }, Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { vm.core.session(c.accountId)?.joinRoom(c) }) { Text("Join") }
                    }
                }
            }
            val matrixSess = vm.core.matrixSession(c.accountId)
            val ongoingRtc by (matrixSess?.ongoingRtcRooms?.collectAsState()
                ?: remember { mutableStateOf(emptySet()) })
            if (account?.isMatrix == true && c.jid in ongoingRtc) {
                Surface(color = MaterialTheme.colorScheme.primaryContainer) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Call, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text("Ongoing MatrixRTC call in room", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { matrixSess?.startCall(c, false) }) { Text("Join") }
                    }
                }
            }
            if (account?.isMatrix == true && c.encryption == "matrix_e2ee") {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Lock, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(6.dp))
                        Text("End-to-end encrypted (Megolm)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (account?.isMatrix == true && matrixRoom?.tombstoneRoomId?.isNotBlank() == true) {
                Surface(color = MaterialTheme.colorScheme.tertiaryContainer) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.Upgrade, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onTertiaryContainer)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            matrixRoom.tombstoneBody.ifBlank { "This room has been upgraded to a newer room." },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = {
                            val nextRoom = matrixRoom.tombstoneRoomId
                            scope.launch {
                                val joinedId = matrixSession?.joinRoomOrAlias(nextRoom)?.getOrNull() ?: nextRoom
                                vm.openChat(c.accountId, joinedId, "groupchat")
                            }
                        }) {
                            Text("Go to New Room")
                        }
                    }
                }
            }
            Box(
                Modifier.weight(1f).fillMaxWidth()
                    .pointerInput(maxSwipe) {
                        awaitEachGesture {
                            // Start even when a bubble's clickable has seen the down, so a
                            // left-to-right swipe anywhere in the conversation goes back.
                            val down = awaitFirstDown(requireUnconsumed = false)
                            var dragging = false
                            var totalX = 0f
                            var totalY = 0f
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                val delta = change.positionChange()
                                totalX += delta.x
                                totalY += delta.y
                                if (!dragging) {
                                    if (abs(totalY) > viewConfiguration.touchSlop &&
                                        abs(totalY) > abs(totalX)) break
                                    if (totalX > viewConfiguration.touchSlop && totalX > abs(totalY)) {
                                        dragging = true
                                        change.consume()
                                    }
                                }
                                if (dragging) {
                                    change.consume()
                                    swipeOffset = (swipeOffset + delta.x).coerceIn(0f, maxSwipe)
                                }
                            }
                            if (dragging) {
                                val shouldClose = swipeOffset > maxSwipe * 0.28f
                                val target = if (shouldClose) maxSwipe else 0f
                                scope.launch {
                                    animate(swipeOffset, target, animationSpec = tween(220)) { value, _ ->
                                        swipeOffset = value
                                    }
                                    if (shouldClose) vm.selectChat(null)
                                }
                            }
                        }
                    }
            ) {
                if (reversedMessages.isEmpty() && scheduled.isEmpty()) {
                    EmptyState(Icons.Outlined.ChatBubbleOutline, "No messages yet", "Say hello!")
                } else {
                    key(c.id) {
                    LazyColumn(
                        state = listState,
                        reverseLayout = true,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 8.dp)
                    ) {
                        item(key = "composer-space", contentType = "spacer") {
                            Spacer(Modifier.height(composerHeight + 22.dp))
                        }
                        items(reversedScheduled, key = { "sched-${it.id}" }, contentType = { "scheduled" }) { sm ->
                            ScheduledMessageBubble(sm, onClick = { editingScheduled = sm })
                        }
                        itemsIndexed(
                            items = reversedMessages,
                            key = { _, m -> m.id },
                            contentType = { _, m -> m.kind }
                        ) { revIndex, m ->
                            val prev = reversedMessages.getOrNull(revIndex + 1)
                            val showDayHeader = prev == null || !TimeUtil.sameDay(prev.timestamp, m.timestamp)
                            val quotedFallback = if (
                                m.replyTo.isNotBlank() &&
                                (m.replyAuthor.isBlank() || m.replyAuthor.startsWith("@") || m.replyPreview.isBlank())
                            ) {
                                messagesByRef[m.replyTo]
                            } else null
                            val evId = m.stanzaId ?: m.originId
                            val seenCount = if (isMatrix && evId.isNotBlank()) {
                                seenReadersByEvent[evId]?.count { it != m.sender } ?: 0
                            } else 0
                            Column(Modifier.fillMaxWidth()) {
                                if (showDayHeader) {
                                    Text(
                                        TimeUtil.day(m.timestamp),
                                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                    )
                                }
                                MessageItemRow(
                                    vm = vm,
                                    chat = c,
                                    m = m,
                                    prev = prev,
                                    contact = contact ?: matrixPeerContact,
                                    matrixSession = matrixSession,
                                    memberProfilesVer = memberProfilesVer,
                                    seenCount = seenCount,
                                    pollVotes = if (m.kind == "poll" && evId.isNotBlank()) pollVotesByEvent[evId].orEmpty() else emptyList(),
                                    modifier = Modifier,
                                    isHighlighted = highlightedMessageId == m.id,
                                    fallbackReplyAuthor = quotedFallback?.let { q ->
                                        matrixSession?.memberDisplayName(q.senderJid)
                                            ?: q.senderName.takeIf { it.isNotBlank() && !it.startsWith("@") }
                                            ?: q.senderName
                                    }.orEmpty(),
                                    fallbackReplyPreview = quotedFallback?.body
                                        ?.lineSequence()
                                        ?.firstOrNull { !it.trimStart().startsWith(">") }
                                        ?.trim()
                                        .orEmpty(),
                                    onJumpToReply = { ref -> jumpToMessageRef(ref) },
                                    onLongPress = { selectedMessage = m },
                                    onReply = { replyTo = m; editing = null },
                                    onReact = { vm.react(m, it) }
                                )
                            }
                        }
                        if (showTopLoader) {
                            item(key = "matrix-history-top", contentType = "loader") {
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                }
                            }
                        }
                    }
                    }
                }
                // Softly fade the conversation into the floating composer without drawing a
                // hard panel behind it.
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .height(composerHeight + 56.dp)
                    .background(Brush.verticalGradient(listOf(
                        Color.Transparent,
                        MaterialTheme.colorScheme.background.copy(alpha = 0.55f),
                        MaterialTheme.colorScheme.background))))
            }
        }
    }
    if (selectedMessage != null) {
        val sel = selectedMessage!!
        val selId = sel.stanzaId ?: sel.originId
        val pinnedIds = remember(matrixRoom?.pinnedEventIdsJson) {
            runCatching {
                com.google.gson.Gson().fromJson(matrixRoom?.pinnedEventIdsJson ?: "[]", Array<String>::class.java).toList()
            }.getOrDefault(emptyList())
        }
        val isPinned = selId.isNotBlank() && selId in pinnedIds
        MessageActionsSheet(vm, c, sel, onDismiss = { selectedMessage = null },
            onReply = { replyTo = it; editing = null; selectedMessage = null },
            onEdit = { editing = it; text = it.body; selectedMessage = null },
            onCopy = { context.copyText(it.body); selectedMessage = null },
            onForward = { forwardMessage = it; selectedMessage = null },
            onDetails = { selectedMessage = null; messageDetails = it },
            isMatrix = account?.isMatrix == true,
            isPinned = isPinned,
            onReplyInThread = { activeThreadRoot = it; selectedMessage = null },
            onTogglePin = { msgToPin ->
                selectedMessage = null
                if (selId.isNotBlank() && matrixSession != null) {
                    val next = if (isPinned) pinnedIds - selId else pinnedIds + selId
                    scope.launch { matrixSession.setPinnedEvents(c.jid, next) }
                }
            },
            onViewSource = { selectedMessage = null; sourceDialogMsg = it },
            onReport = { selectedMessage = null; reportDialogMsg = it })
    }
    if (forwardMessage != null) {
        ForwardMessageDialog(vm, forwardMessage!!, allChats, accounts,
            onDismiss = { forwardMessage = null })
    }
    if (messageDetails != null) MessageDetailsDialog(c, messageDetails!!, onDismiss = { messageDetails = null })
    if (details) ChatDetailsSheet(vm, c, contact, onDismiss = { details = false }, onMembers = { details = false; members = true },
        onDevices = { details = false; devices = true },
        onPowerLevels = { details = false; showPowerLevelsSheet = true },
        onPinned = { details = false; showPinnedSheet = true })
    if (showPollComposer && matrixSession != null) {
        MatrixPollComposerSheet(
            onDismiss = { showPollComposer = false },
            onCreatePoll = { q, ans, kind, maxSel ->
                scope.launch { matrixSession.sendPollStart(c.jid, q, ans, kind, maxSel) }
            }
        )
    }
    if (activeThreadRoot != null && matrixSession != null) {
        val root = activeThreadRoot!!
        val rootId = root.stanzaId ?: root.originId
        val threadMsgs by vm.core.dao.messagesInThread(c.id, rootId).collectAsState(emptyList())
        MatrixThreadSheet(
            rootMessage = root,
            threadMessages = threadMsgs,
            onSendReply = { body ->
                scope.launch { matrixSession.sendThreadReply(c.jid, rootId, body) }
            },
            onDismiss = { activeThreadRoot = null }
        )
    }
    if (showPinnedSheet && matrixSession != null) {
        val pinnedIds = remember(matrixRoom?.pinnedEventIdsJson) {
            runCatching {
                com.google.gson.Gson().fromJson(matrixRoom?.pinnedEventIdsJson ?: "[]", Array<String>::class.java).toList()
            }.getOrDefault(emptyList())
        }
        MatrixPinnedMessagesSheet(
            pinnedMessages = reversedMessages.asReversed(),
            pinnedIds = pinnedIds,
            onUnpin = { evId -> scope.launch { matrixSession.setPinnedEvents(c.jid, pinnedIds - evId) } },
            onJumpToMessage = { target ->
                val ref = (target.stanzaId ?: target.originId).ifBlank { target.id.toString() }
                jumpToMessageRef(ref)
            },
            onDismiss = { showPinnedSheet = false }
        )
    }
    if (showPowerLevelsSheet && matrixSession != null && matrixRoom != null) {
        var bannedList by remember { mutableStateOf<List<String>>(emptyList()) }
        var knockList by remember { mutableStateOf<List<String>>(emptyList()) }
        LaunchedEffect(matrixRoom.roomId) {
            matrixSession.getBannedMembers(c.jid).onSuccess { l -> bannedList = l.mapNotNull { it.get("user_id")?.asString } }
            matrixSession.getKnockingMembers(c.jid).onSuccess { l -> knockList = l.mapNotNull { it.get("user_id")?.asString } }
        }
        MatrixPowerLevelsSheet(
            roomId = c.jid,
            currentPowerLevelsJson = matrixRoom.powerLevelsJson,
            currentJoinRule = matrixRoom.joinRule,
            currentHistoryVisibility = matrixRoom.historyVisibility,
            currentGuestAccess = matrixRoom.guestAccess,
            currentAlias = matrixRoom.canonicalAlias,
            onSavePowerLevels = { patch -> scope.launch { matrixSession.updatePowerLevels(c.jid, patch) } },
            onSaveRoomSettings = { jr, hv, ga, alias, avatar ->
                scope.launch {
                    matrixSession.setJoinRules(c.jid, jr)
                    matrixSession.setHistoryVisibility(c.jid, hv)
                    matrixSession.setGuestAccess(c.jid, ga)
                    if (alias.isNotBlank()) matrixSession.setCanonicalAndAltAliases(c.jid, alias, emptyList())
                    if (avatar.isNotBlank()) matrixSession.setRoomAvatar(c.jid, avatar)
                }
            },
            onSaveServerAcl = { allow, deny, ip -> scope.launch { matrixSession.setServerAcl(c.jid, allow, deny, ip) } },
            bannedMembers = bannedList,
            knockingMembers = knockList,
            onAcceptKnock = { uid -> scope.launch { matrixSession.invite(c, uid) } },
            onDismiss = { showPowerLevelsSheet = false }
        )
    }
    if (showLocationSheet && matrixSession != null) {
        MatrixLocationSheet(
            onDismiss = { showLocationSheet = false },
            onSendLocation = { lat, lon, desc ->
                scope.launch {
                    matrixSession.sendLocation(c.jid, desc.ifBlank { "Location: $lat, $lon" }, lat, lon, description = desc)
                }
            }
        )
    }
    if (showStickerSheet && matrixSession != null) {
        var emotes by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
        LaunchedEffect(c.jid) {
            val userObj = matrixSession.getUserEmotes().getOrNull()?.getAsJsonObject("images")
            val roomObj = matrixSession.getRoomEmotes(c.jid).getOrNull()?.getAsJsonObject("images")
            val list = mutableListOf<Pair<String, String>>()
            userObj?.entrySet()?.forEach { (k, v) ->
                val url = v.asJsonObject.get("url")?.asString ?: return@forEach
                list.add(k to url)
            }
            roomObj?.entrySet()?.forEach { (k, v) ->
                val url = v.asJsonObject.get("url")?.asString ?: return@forEach
                list.add(k to url)
            }
            emotes = list
        }
        AlertDialog(
            onDismissRequest = { showStickerSheet = false },
            title = { Text("Stickers & Custom Emotes") },
            text = {
                if (emotes.isEmpty()) {
                    Text("No custom sticker/emote packs found on this account or room.")
                } else {
                    Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                        emotes.forEach { (name, mxc) ->
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable {
                                    scope.launch { matrixSession.sendSticker(c.jid, name, mxc) }
                                    showStickerSheet = false
                                }.padding(vertical = 6.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Avatar(name, 36, photo = mxc)
                                Spacer(Modifier.width(10.dp))
                                Text(name, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showStickerSheet = false }) { Text("Close") } }
        )
    }
    sourceDialogMsg?.let { msg ->
        MatrixEventSourceDialog(
            eventId = msg.stanzaId ?: msg.originId,
            rawJson = msg.rawJson,
            onDismiss = { sourceDialogMsg = null }
        )
    }
    reportDialogMsg?.let { msg ->
        var reason by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { reportDialogMsg = null },
            title = { Text("Report Message") },
            text = {
                OutlinedTextField(reason, { reason = it }, label = { Text("Reason (optional)") }, modifier = Modifier.fillMaxWidth())
            },
            confirmButton = {
                TextButton(onClick = {
                    val evId = msg.stanzaId ?: msg.originId
                    if (evId.isNotBlank()) scope.launch { matrixSession?.reportEvent(c.jid, evId, -100, reason.trim()) }
                    reportDialogMsg = null
                }) { Text("Report") }
            },
            dismissButton = { TextButton(onClick = { reportDialogMsg = null }) { Text("Cancel") } }
        )
    }
    if (members) {
        MembersSheet(
            vm = vm,
            chat = c,
            onMention = { mentionText ->
                text = if (text.isBlank() || text.endsWith(" ")) "$text$mentionText " else "$text $mentionText "
            },
            onDismiss = { members = false }
        )
    }
    if (devices) {
        val deviceTargetJid = if (isMatrix) (matrixPeerId ?: account?.jid ?: c.jid) else c.jid
        DevicesSheet(
            vm = vm,
            accountId = c.accountId,
            jid = deviceTargetJid,
            own = deviceTargetJid == account?.jid,
            onDismiss = { devices = false }
        )
    }
    if (composerEmoji) {
        EmojiPickerDialog(vm, title = "Insert emoji", onDismiss = { composerEmoji = false }) { emoji ->
            text += emoji
            composerEmoji = false
        }
    }
    if (attachMenu) {
        AttachmentMenu(
            onDismiss = { attachMenu = false },
            onCamera = { attachMenu = false; cameraChoice = true },
            onGifs = { attachMenu = false; gifPicker = true },
            onFiles = {
                attachMenu = false
                AppLockStore.beginExternalActivity()
                attach.launch(arrayOf("*/*"))
            },
            onContacts = { attachMenu = false; contactPicker = true },
            onSchedule = {
                attachMenu = false
                if (text.isBlank()) {
                    android.widget.Toast.makeText(context, "Type a message before scheduling it",
                        android.widget.Toast.LENGTH_SHORT).show()
                } else scheduleDialog = true
            },
            onOneTimeLocation = { attachMenu = false; requestLocation() }
        )
    }
    if (gifPicker) {
        TenorGifSheet(
            onDismiss = { gifPicker = false },
            onPick = { url ->
                gifPicker = false
                vm.core.scope.launch { sendTenorGif(vm, context, url) }
            }
        )
    }
    if (cameraChoice) {
        CameraChoiceDialog(
            onDismiss = { cameraChoice = false },
            onPhoto = { cameraChoice = false; launchCamera(false) },
            onVideo = { cameraChoice = false; launchCamera(true) }
        )
    }
    if (contactPicker) {
        ContactShareDialog(
            contacts = contacts.filter { it.accountId == c.accountId },
            onDismiss = { contactPicker = false },
            onPick = { contact ->
                contactPicker = false
                val linkLine = if (contact.jid.startsWith("@")) {
                    "Matrix: https://matrix.to/#/${contact.jid}"
                } else {
                    "XMPP: xmpp:${contact.jid}"
                }
                vm.send("Contact: ${contact.name}\n$linkLine", null)
            }
        )
    }
    if (editingScheduled != null) {
        val sm = editingScheduled!!
        EditScheduledMessageDialog(
            message = sm,
            onDismiss = { editingScheduled = null },
            onSave = { newText, newAt, newSilent ->
                ScheduledSendStore.update(context, sm.copy(text = newText, at = newAt, silent = newSilent))
                editingScheduled = null
                android.widget.Toast.makeText(context, "Scheduled message updated", android.widget.Toast.LENGTH_SHORT).show()
            },
            onSendNow = { newText, newSilent ->
                ScheduledSendStore.cancel(context, sm.id)
                editingScheduled = null
                if (newText.isNotBlank()) vm.send(newText, null, silent = newSilent)
            },
            onDelete = {
                ScheduledSendStore.cancel(context, sm.id)
                editingScheduled = null
                android.widget.Toast.makeText(context, "Scheduled message deleted", android.widget.Toast.LENGTH_SHORT).show()
            }
        )
    }
    if (renameDialog) {
        var newName by remember(c.id) { mutableStateOf(c.name.ifBlank { c.displayName }) }
        AlertDialog(
            onDismissRequest = { renameDialog = false },
            title = { Text("Rename chat") },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.renameChat(c, newName)
                    renameDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renameDialog = false }) { Text("Cancel") }
            }
        )
    }
    if (scheduleDialog) {
        ScheduleSendSheet(
            onDismiss = { scheduleDialog = false },
            onSchedule = { at, label ->
                if (text.isNotBlank()) {
                    ScheduledSendStore.add(context, ScheduledMessage(
                        id = UUID.randomUUID().toString(),
                        chatId = c.id,
                        accountId = c.accountId,
                        text = text,
                        at = at
                    ))
                    text = ""
                    scheduleDialog = false
                    android.widget.Toast.makeText(context, "Message scheduled: $label",
                        android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        )
    }
    if (passwordOpen) {
        var pw by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { passwordOpen = false }, title = { Text("Password") },
            text = { OutlinedTextField(pw, { pw = it }, label = { Text("Password for ${account?.jid}") },
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), singleLine = true) },
            confirmButton = { TextButton(onClick = {
                passwordOpen = false
                account?.let { a ->
                    vm.connect(a, pw)
                    if (!a.isMatrix) {
                        org.ward.android.util.SecretStore.encryptOrNull(pw)?.let { stored ->
                            vm.core.scope.launch { vm.core.updateAccount(a.copy(encryptedPassword = stored)) }
                        }
                    }
                }
            }) { Text("Connect") } },
            dismissButton = { TextButton(onClick = { passwordOpen = false }) { Text("Cancel") } })
    }
    if (matrixReauthOpen && account != null && account.isMatrix) {
        MatrixReauthDialog(
            account = account,
            vm = vm,
            onDismiss = { matrixReauthOpen = false }
        )
    }
}

fun android.content.Context.copyText(text: String) {
    val cm = getSystemService(android.content.ClipboardManager::class.java)
    cm.setPrimaryClip(android.content.ClipData.newPlainText("Ward", text))
}

fun presenceText(c: ContactEntity): String = when (c.presence) {
    "available", "chat" -> c.status.ifBlank { "Available" }
    "away" -> c.status.ifBlank { "Away" }
    "dnd" -> c.status.ifBlank { "Busy" }
    "xa" -> c.status.ifBlank { "Away for a while" }
    else -> if (c.lastSeen > 0) "Last seen ${TimeUtil.relative(c.lastSeen)}" else "Offline"
}

fun encryptionLabel(c: ChatEntity, effective: String = c.encryption): String = when {
    c.encryption == "off" || c.encryption == "plain" || effective == "off" || effective == "plain" -> "Not encrypted"
    c.encryption == "matrix_e2ee" || effective == "matrix_e2ee" -> "Encrypted with Matrix E2EE"
    c.encryption == "pgp" || effective == "pgp" -> "Encrypted with OpenPGP"
    c.encryption == "omemo2" -> "Encrypted with OMEMO 2"
    effective in listOf("pq", "pqxdh", "spqr") -> "Encrypted with Ward PQ"
    else -> "Encrypted with OMEMO"
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun MessageItemRow(
    vm: AppViewModel,
    chat: ChatEntity,
    m: MessageEntity,
    prev: MessageEntity?,
    contact: ContactEntity?,
    matrixSession: org.ward.android.matrix.MatrixSession? = null,
    memberProfilesVer: Long = 0L,
    seenCount: Int = 0,
    pollVotes: List<MatrixPollVoteEntity> = emptyList(),
    modifier: Modifier = Modifier,
    isHighlighted: Boolean = false,
    fallbackReplyAuthor: String = "",
    fallbackReplyPreview: String = "",
    onJumpToReply: (String) -> Unit = {},
    onLongPress: () -> Unit,
    onReply: () -> Unit,
    onReact: (String) -> Unit
) {
    val outgoing = m.direction == 1
    val context = LocalContext.current
    val rowScope = rememberCoroutineScope()
    val mxSess = matrixSession ?: vm.matrixSession(chat.accountId)
    val grouping = prev != null && prev.direction == m.direction && prev.senderJid == m.senderJid &&
        prev.attachmentsJson == "[]" && m.timestamp - prev.timestamp < 5 * 60_000 && prev.retracted == 0
    val reactions = remember(m.reactionsJson) { parseReactions(m.reactionsJson) }
    val layout = vm.settings.string("appearance.layout", "cozy")
    val compact = layout == "compact"
    val avatarMode = vm.settings.string("appearance.avatars", "always")
    val showMessageAvatar = (avatarMode == "always" || (avatarMode == "groups" && chat.isGroup)) && !compact
    val showSender = !compact
    val animateIn = remember(m.id) {
        vm.settings.bool("appearance.message_animations") && System.currentTimeMillis() - m.timestamp < 2500
    }
    val enter = remember(m.id) { androidx.compose.animation.core.Animatable(if (animateIn) 0f else 1f) }
    LaunchedEffect(m.id) { if (animateIn) enter.animateTo(1f, androidx.compose.animation.core.tween(220)) }
    val bubble = layout == "bubbles"
    val resolvedMemberName = remember(m.senderJid, memberProfilesVer, mxSess) {
        mxSess?.memberDisplayName(m.senderJid)
    }
    val name = when {
        outgoing -> if (chat.isGroup && mxSess == null) m.senderName.ifBlank { "You" } else "You"
        chat.isGroup -> {
            resolvedMemberName
                ?: m.senderName.takeIf { it.isNotBlank() && !it.startsWith("@") }
                ?: m.senderName.ifBlank { m.senderJid.ifBlank { m.sender } }
        }
        else -> {
            contact?.name?.takeIf { it.isNotBlank() && !it.startsWith("@") && !it.startsWith("!") }
                ?: resolvedMemberName
                ?: m.senderName.takeIf { it.isNotBlank() && !it.startsWith("@") }
                ?: chat.displayName
        }
    }
    val encKind = m.encryption.ifBlank {
        if (outgoing) vm.core.effectiveEncryption(chat, mxSess?.account) else ""
    }
    val tintHex = when (encKind) {
        "pq", "pqxdh", "spqr", "matrix_e2ee" -> vm.settings.string("appearance.bubble_color_pq", "#3584E4")
        "omemo", "omemo2", "omemo-legacy" -> vm.settings.string("appearance.bubble_color_omemo", "#3A944A")
        else -> vm.settings.string("appearance.bubble_color_plain", "#E01B24")
    }
    val settledOutgoing = androidx.compose.ui.graphics.lerp(
        MaterialTheme.colorScheme.background,
        MaterialTheme.colorScheme.onBackground,
        0.10f
    )
    val receivedColor = androidx.compose.ui.graphics.lerp(wardPanelColor(), parseColor(tintHex), 0.16f)
    val freshSend = remember(m.id) { outgoing && System.currentTimeMillis() - m.timestamp < 3000 }
    val flashProgress = remember(m.id) { androidx.compose.animation.core.Animatable(if (freshSend) 1f else 0f) }
    LaunchedEffect(m.id) {
        if (freshSend) flashProgress.animateTo(0f, tween(durationMillis = 2500))
    }
    val encFlashColor = androidx.compose.ui.graphics.lerp(settledOutgoing, parseColor(tintHex), 0.55f)
    val baseColor = if (!outgoing) receivedColor else androidx.compose.ui.graphics.lerp(settledOutgoing, encFlashColor, flashProgress.value)
    val highlightProgress by animateFloatAsState(
        targetValue = if (isHighlighted) 1f else 0f,
        animationSpec = tween(durationMillis = if (isHighlighted) 180 else 450),
        label = "replyHighlight"
    )
    val color = if (highlightProgress > 0.001f) {
        androidx.compose.ui.graphics.lerp(baseColor, MaterialTheme.colorScheme.primary, highlightProgress * 0.28f)
    } else {
        baseColor
    }
    Row(modifier.fillMaxWidth()
            .graphicsLayer { alpha = enter.value; translationY = (1f - enter.value) * 45f }
            .then(
                if (highlightProgress > 0.001f) {
                    Modifier.background(
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f * highlightProgress),
                        RoundedCornerShape(12.dp)
                    )
                } else Modifier
            )
            .padding(horizontal = 10.dp, vertical = if (grouping || compact) 1.dp else 5.dp),
        horizontalArrangement = if (outgoing) Arrangement.End else Arrangement.Start) {
        if (!outgoing && !grouping && showMessageAvatar) {
            val memberPhoto = remember(m.senderJid, memberProfilesVer, mxSess) {
                mxSess?.memberAvatar(m.senderJid).orEmpty()
            }
            val senderPhoto = if (chat.isGroup) {
                if (mxSess != null) memberPhoto else contact?.avatar.orEmpty()
            } else {
                memberPhoto.ifBlank { contact?.avatar?.ifBlank { chat.avatar } ?: chat.avatar }
            }
            Avatar(name, 34, photo = senderPhoto, show = if (chat.isGroup || mxSess != null) null else contact?.presence)
        }
        else if (!outgoing && (grouping || !showMessageAvatar)) Spacer(Modifier.width(if (grouping) 34.dp else 0.dp))
        Spacer(Modifier.width(if (showMessageAvatar || outgoing) 8.dp else 0.dp))
        Column(Modifier.widthIn(max = 560.dp)) {
            if (!grouping && !outgoing && showSender) {
                Text(name, color = parseColor(Colors.forJid(m.senderJid.ifBlank { m.sender })), fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp, modifier = Modifier.padding(start = if (bubble) 10.dp else 0.dp))
            }
            val singleLine = m.body.isNotBlank() && !m.body.contains('\n') && m.body.length <= 42 &&
                m.attachmentsJson == "[]" && m.kind != "file" && m.kind != "sticker" &&
                m.replyTo.isBlank() && m.retracted == 0
            val shape = when {
                !bubble -> RoundedCornerShape(if (compact) 8.dp else 12.dp)
                singleLine -> RoundedCornerShape(50)
                else -> RoundedCornerShape(26.dp)
            }
            var swipeX by remember(m.id) { mutableFloatStateOf(0f) }
            val maxSwipe = with(androidx.compose.ui.platform.LocalDensity.current) { 96.dp.toPx() }
            val replyThreshold = maxSwipe * 0.65f
            val swipeModifier = if (m.retracted == 0) Modifier
                .offset { IntOffset(swipeX.roundToInt(), 0) }
                .pointerInput(m.id) {
                    // Reply is a right-to-left swipe on the bubble. A left-to-right swipe must be
                    // left unconsumed so the parent chat gesture can take over and go back.
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var totalX = 0f
                        var totalY = 0f
                        var replying = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val delta = change.positionChange()
                            totalX += delta.x
                            totalY += delta.y
                            if (!replying) {
                                if (abs(totalY) > viewConfiguration.touchSlop &&
                                    abs(totalY) > abs(totalX)) break
                                if (abs(totalX) <= viewConfiguration.touchSlop) continue
                                if (totalX > 0) break // let the parent handle swipe-back
                                replying = true
                            }
                            if (replying) {
                                change.consume()
                                swipeX = (swipeX + delta.x).coerceIn(-maxSwipe, 0f)
                            }
                        }
                        if (replying && swipeX <= -replyThreshold) onReply()
                        swipeX = 0f
                    }
                } else Modifier
            Surface(
                color = color,
                shape = shape,
                border = if (highlightProgress > 0.01f) {
                    BorderStroke(2.dp, MaterialTheme.colorScheme.primary.copy(alpha = highlightProgress))
                } else null,
                tonalElevation = 0.dp,
                modifier = swipeModifier.combinedClickable(onLongClick = onLongPress, onClick = {})
            ) {
                Column(Modifier.padding(horizontal = if (bubble) 14.dp else 8.dp,
                    vertical = if (bubble) 10.dp else if (compact) 2.dp else 4.dp)) {
                    if (m.replyTo.isNotBlank()) {
                        val parsedFallbackQuote = remember(m.body) {
                            if (m.body.startsWith("> ")) org.ward.android.matrix.parseMatrixReplyFallbackHeader(m.body) else null
                        }
                        val rawAuthorCandidate = m.replyAuthor.takeIf { it.isNotBlank() && !it.startsWith("@") }
                            ?: fallbackReplyAuthor.takeIf { it.isNotBlank() && !it.startsWith("@") }
                            ?: m.replyAuthor.ifBlank { fallbackReplyAuthor.ifBlank { parsedFallbackQuote?.first.orEmpty() } }
                        val shownReplyAuthor = remember(rawAuthorCandidate, memberProfilesVer, mxSess) {
                            when {
                                rawAuthorCandidate.startsWith("@") -> mxSess?.memberDisplayName(rawAuthorCandidate) ?: rawAuthorCandidate
                                rawAuthorCandidate.isNotBlank() -> rawAuthorCandidate
                                else -> "Reply"
                            }
                        }
                        val shownReplyPreview = m.replyPreview
                            .ifBlank { fallbackReplyPreview }
                            .ifBlank { parsedFallbackQuote?.second.orEmpty() }
                            .ifBlank { "Tap to view original message" }
                        Surface(
                            onClick = { onJumpToReply(m.replyTo) },
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier.fillMaxWidth().padding(bottom = 5.dp)
                        ) {
                            Row(Modifier.height(IntrinsicSize.Min)) {
                                Box(
                                    Modifier
                                        .width(3.dp)
                                        .fillMaxHeight()
                                        .background(MaterialTheme.colorScheme.primary)
                                )
                                Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                                    Text(
                                        shownReplyAuthor,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        shownReplyPreview,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                    if (m.retracted > 0) {
                        Text(when (m.retracted) {
                            3 -> "Removed by a moderator"
                            2 -> "You deleted this message"
                            else -> "This message was deleted"
                        },
                            fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
                    } else {
                        val atts: List<Map<String, Any>> = remember(m.attachmentsJson, m.rawJson, chat.accountId) {
                            val atype = object : com.google.gson.reflect.TypeToken<List<Map<String, Any>>>() {}.type
                            val parsed: List<Map<String, Any>> = vm.core.gson.fromJson(m.attachmentsJson, atype) ?: emptyList()
                            if (parsed.isNotEmpty()) {
                                parsed
                            } else if (m.rawJson.isNotBlank() && (m.kind == "file" || m.kind == "sticker")) {
                                org.ward.android.matrix.extractMatrixAttachmentsFromEventJson(m.rawJson, chat.accountId)
                            } else {
                                emptyList()
                            }
                        }
                        for (a in atts) {
                            AttachmentView(vm, a)
                            Spacer(Modifier.height(4.dp))
                        }
                        val attachmentNames = atts.mapNotNull { it["name"] as? String }
                        if (m.threadRootId.isNotBlank()) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.padding(bottom = 4.dp)
                            ) {
                                Text(
                                    "Thread reply",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        if (m.kind == "poll" && m.rawJson.isNotBlank()) {
                            val pollId = m.stanzaId ?: m.originId
                            val ownUid = mxSess?.account?.jid.orEmpty()
                            MatrixPollCard(
                                rawJson = m.rawJson,
                                fallbackBody = m.body,
                                votes = pollVotes,
                                ownUserId = ownUid,
                                canClose = outgoing,
                                onVote = { answerId ->
                                    if (pollId.isNotBlank()) {
                                        vm.core.matrixSession(chat.accountId)?.sendPollVote(chat.jid, pollId, answerId)
                                    }
                                },
                                onClosePoll = {
                                    if (pollId.isNotBlank()) {
                                        val s = vm.core.matrixSession(chat.accountId)
                                        if (s != null) {
                                            rowScope.launch { s.sendPollEnd(chat.jid, pollId) }
                                        }
                                    }
                                }
                            )
                        } else if (m.kind == "location") {
                            val geoUri = remember(m.rawJson, m.body) {
                                runCatching {
                                    val obj = vm.core.gson.fromJson(m.rawJson, com.google.gson.JsonObject::class.java)
                                    val cObj = obj?.getAsJsonObject("content")
                                    cObj?.get("geo_uri")?.asString
                                        ?: cObj?.getAsJsonObject("org.matrix.msc3488.location")?.get("uri")?.asString
                                        ?: cObj?.getAsJsonObject("m.location")?.get("uri")?.asString
                                }.getOrNull().orEmpty()
                            }
                            Row(
                                modifier = if (geoUri.startsWith("geo:")) Modifier.clickable {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(geoUri)))
                                    }
                                } else Modifier,
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Filled.LocationOn, null, tint = MaterialTheme.colorScheme.primary)
                                Text(m.body.ifBlank { geoUri.ifBlank { "Shared location" } }, style = MaterialTheme.typography.bodyMedium)
                            }
                        } else if (m.kind == "sticker") {
                            if (atts.isEmpty()) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(Icons.Filled.EmojiEmotions, null, tint = MaterialTheme.colorScheme.secondary)
                                    Text("Sticker: ${m.body.ifBlank { "sticker" }}", style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        } else if (m.kind == "me") {
                            val action = m.body.removePrefix("/me ").trimStart()
                            if (action.isNotBlank()) {
                                val actionName = m.senderName.ifBlank { name }
                                Row(Modifier.padding(vertical = 1.dp)) {
                                    Text(actionName,
                                        color = if (outgoing) MaterialTheme.colorScheme.primary
                                        else parseColor(Colors.forJid(m.senderJid.ifBlank { m.sender })),
                                        fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                                        fontWeight = FontWeight.SemiBold)
                                    Text(" $action", color = MaterialTheme.colorScheme.onSurface,
                                        fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)
                                }
                            }
                        } else if (m.body.isNotBlank() && m.body !in attachmentNames) {
                            val hasSpoiler = m.body.contains("||") && m.body.indexOf("||") < m.body.lastIndexOf("||")
                            var spoilerRevealed by remember(m.id) { mutableStateOf(false) }
                            if (hasSpoiler && !spoilerRevealed) {
                                Surface(
                                    onClick = { spoilerRevealed = true },
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(
                                        "Spoiler (tap to reveal)",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            } else {
                                val rawDisplayBody = if (m.replyTo.isNotBlank() && m.body.startsWith("> ")) {
                                    val lines = m.body.lines()
                                    val firstNonQuote = lines.indexOfFirst { !it.startsWith(">") }
                                    if (firstNonQuote > 0) {
                                        lines.drop(firstNonQuote).dropWhile { it.isBlank() }.joinToString("\n").ifBlank { m.body }
                                    } else m.body
                                } else m.body
                                val displayBody = if (hasSpoiler) rawDisplayBody.replace("||", "") else rawDisplayBody
                                MarkdownText(displayBody, largeEmoji = vm.settings.bool("appearance.large_emoji"),
                                    onLongPress = onLongPress,
                                    onToggleTask = if (m.retracted == 0) { idx -> vm.toggleTask(m, idx) } else null)
                                val urlMatch = remember(displayBody) {
                                    Regex("https://[^\\s\\)\\]>]+").find(displayBody)?.value
                                }
                                if (urlMatch != null && mxSess != null) {
                                    var linkTitle by remember(urlMatch) {
                                        mutableStateOf(mxSess.cachedUrlPreviewTitle(urlMatch))
                                    }
                                    LaunchedEffect(urlMatch) {
                                        if (linkTitle == null) {
                                            mxSess.previewUrl(urlMatch).onSuccess { obj ->
                                                linkTitle = obj.get("og:title")?.asString?.trim().orEmpty()
                                            }.onFailure {
                                                linkTitle = ""
                                            }
                                        }
                                    }
                                    val shownTitle = linkTitle?.takeIf { it.isNotBlank() }
                                    if (shownTitle != null) {
                                        Surface(
                                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                                            shape = RoundedCornerShape(8.dp),
                                            modifier = Modifier.padding(top = 4.dp)
                                        ) {
                                            Text(
                                                shownTitle,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (m.status == -1 && m.error.isNotBlank()) {
                            Text(m.error, color = MaterialTheme.colorScheme.error, fontSize = 11.sp,
                                modifier = Modifier.padding(top = 3.dp))
                        }
                    }
                    Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (m.edited) Text("edited", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (m.rawJson.contains("\"silent\":true")) {
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.Filled.NotificationsOff, "Sent silently",
                                Modifier.size(11.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (m.encryption.isNotBlank()) {
                            Spacer(Modifier.width(4.dp))
                            Icon(if (m.trust == "verified") Icons.Filled.VerifiedUser else Icons.Filled.Lock, "Encrypted",
                                Modifier.size(11.dp), tint = if (m.trust == "verified") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.width(4.dp))
                        Text(TimeUtil.clock(m.timestamp, LocalTimeSeconds.current,
                            TimeUtil.twelveHour(context, LocalTimeFormat.current)), fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (outgoing) {
                            Spacer(Modifier.width(4.dp))
                            Icon(when (m.status) { -1 -> Icons.Filled.Error; 0 -> Icons.Filled.Schedule; 3 -> Icons.Filled.DoneAll; 2 -> Icons.Filled.DoneAll; else -> Icons.Filled.Done },
                                "Status", Modifier.size(13.dp), tint = if (m.status >= 2) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (seenCount > 0) {
                            Spacer(Modifier.width(4.dp))
                            Text("· Seen by $seenCount", fontSize = 10.sp, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
            if (reactions.isNotEmpty()) {
                val aggregatedReactions = remember(reactions) {
                    val counts = LinkedHashMap<String, Pair<Int, Boolean>>()
                    for (r in reactions) {
                        for (em in r.emoji) {
                            if (em.isBlank()) continue
                            val prevEntry = counts[em]
                            counts[em] = ((prevEntry?.first ?: 0) + 1) to ((prevEntry?.second ?: false) || r.mine)
                        }
                    }
                    counts.entries.map { Triple(it.key, it.value.first, it.value.second) }
                }
                FlowRow(
                    modifier = Modifier.padding(top = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    aggregatedReactions.forEach { (emoji, count, anyMine) ->
                        Surface(
                            shape = CircleShape,
                            color = if (anyMine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            border = if (anyMine) BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)) else null,
                            modifier = Modifier.clickable { onReact(emoji) }
                        ) {
                            Row(
                                Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(emoji, fontSize = 13.sp)
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    count.toString(),
                                    fontSize = 11.sp,
                                    fontWeight = if (anyMine) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (anyMine) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
        if (outgoing && !grouping) Spacer(Modifier.width(4.dp)) else if (outgoing) Spacer(Modifier.width(42.dp))
    }
}

private fun formatSize(size: Long): String = when {
    size > 1_000_000 -> "%.1f MB".format(size / 1_000_000.0)
    size > 1_000 -> "%.0f kB".format(size / 1_000.0)
    else -> "$size B"
}

enum class VoicePhase { Idle, Recording, Review }
enum class VoiceAction { Start, Stop, Restart, Cancel, Attach }

data class VoiceUiState(
    val open: Boolean = false,
    val phase: VoicePhase = VoicePhase.Idle,
    val elapsedMs: Long = 0L,
    val waveform: List<Float> = emptyList(),
    val noiseCancellation: Boolean? = null,
    val file: File? = null,
    val error: String = ""
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Composer(chat: ChatEntity, text: String, onText: (String) -> Unit, replyTo: MessageEntity?, editing: MessageEntity?,
             onCancelReply: () -> Unit, onSend: () -> Unit, onAttach: () -> Unit,
             onSendSilent: () -> Unit = {},
             onScheduleSend: () -> Unit = {},
             onEmoji: () -> Unit = {},
             encryptionColor: Color = MaterialTheme.colorScheme.primary,
             isEncrypted: Boolean = chat.encryption != "off",
             sendWithEnter: Boolean = true,
             pending: List<PendingAttachment> = emptyList(),
             onRemovePending: (PendingAttachment) -> Unit = {},
             voiceState: State<VoiceUiState>,
             onVoiceClick: () -> Unit = {},
             onVoiceAction: (VoiceAction) -> Unit = {},
             onHeightChanged: (Int) -> Unit = {}) {
    val voice by voiceState
    val hasContent = text.isNotBlank() || pending.isNotEmpty()
    val enterModifier = if (sendWithEnter) {
        Modifier.onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyDown && event.key == Key.Enter && !event.isShiftPressed) {
                if (hasContent) onSend()
                true
            } else false
        }
    } else Modifier
    // The composer sits directly over the chat background; only the input pill and the open
    // recorder card should be visible, not a full-width panel behind them.
    Surface(color = Color.Transparent, tonalElevation = 0.dp,
        modifier = Modifier
            // Measure the padded surface, not just its content: with the IME open the
            // navigation/IME inset is part of the space the chat must reserve below its
            // last bubble.
            .onSizeChanged { onHeightChanged(it.height) }
            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars)
                .only(WindowInsetsSides.Bottom))) {
        Column {
            AnimatedVisibility(visible = replyTo != null || editing != null,
                enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (editing != null) Icons.Filled.Edit else Icons.AutoMirrored.Filled.Reply, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (editing != null) "Edit message" else "Reply to ${replyTo?.senderName}",
                            fontWeight = FontWeight.Medium, fontSize = 12.sp)
                        Text((editing ?: replyTo)?.body?.lineSequence()?.firstOrNull() ?: "", maxLines = 1,
                            overflow = TextOverflow.Ellipsis, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onCancelReply) { Icon(Icons.Filled.Close, "Cancel") }
                }
            }
            // Picked files sit just above the pill, still part of the composer.
            AnimatedVisibility(visible = pending.isNotEmpty(),
                enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    .padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pending.forEach { item ->
                        PendingAttachmentTile(item, onRemove = { onRemovePending(item) })
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = RoundedCornerShape(30.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.weight(1f)) {
                    Row(Modifier.padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onAttach, enabled = !voice.open) {
                            Icon(Icons.Filled.AddCircleOutline, "Attach files",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        BasicTextField(
                            value = text,
                            onValueChange = onText,
                            modifier = Modifier.weight(1f).padding(vertical = 22.dp)
                                .onFocusChanged { if (it.isFocused && voice.open) onVoiceAction(VoiceAction.Cancel) }
                                .then(enterModifier),
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            maxLines = 6,
                            keyboardOptions = KeyboardOptions(imeAction = if (sendWithEnter) ImeAction.Send else ImeAction.Default),
                            keyboardActions = if (sendWithEnter) KeyboardActions(onSend = { if (text.isNotBlank()) onSend() }) else KeyboardActions(),
                            decorationBox = { inner ->
                                Box(contentAlignment = Alignment.CenterStart) {
                                    if (text.isEmpty()) {
                                        Text(if (isEncrypted) "Encrypted message" else "Message",
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    inner()
                                }
                            })
                        IconButton(onClick = onEmoji, enabled = !voice.open) {
                            Icon(Icons.Outlined.EmojiEmotions, "Insert emoji",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }

                    }
                }
                Spacer(Modifier.width(8.dp))
                val actionContainer by animateColorAsState(
                    targetValue = if (hasContent) encryptionColor
                    else androidx.compose.ui.graphics.lerp(MaterialTheme.colorScheme.surfaceContainerHigh, encryptionColor, 0.35f),
                    animationSpec = tween(180), label = "composerActionContainer")
                val actionContent by animateColorAsState(
                    targetValue = if (hasContent) Color.White
                    else MaterialTheme.colorScheme.onSurface,
                    animationSpec = tween(180), label = "composerActionContent")
                var sendOptionsMenu by remember { mutableStateOf(false) }
                Box {
                    Surface(
                        color = actionContainer,
                        contentColor = actionContent,
                        shape = CircleShape,
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .combinedClickable(
                                onClick = { if (hasContent) onSend() else onVoiceClick() },
                                onLongClick = { if (hasContent) sendOptionsMenu = true }
                            )
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            AnimatedContent(targetState = hasContent,
                                transitionSpec = {
                                    (fadeIn(tween(130)) + scaleIn(initialScale = 0.72f,
                                        animationSpec = tween(180))) togetherWith
                                        (fadeOut(tween(90)) + scaleOut(targetScale = 0.72f,
                                            animationSpec = tween(130)))
                                }, label = "composerAction") { sending ->
                                if (sending) Icon(Icons.AutoMirrored.Filled.Send, "Send")
                                else Icon(Icons.Filled.GraphicEq, "Record a voice message")
                            }
                        }
                    }
                    DropdownMenu(expanded = sendOptionsMenu, onDismissRequest = { sendOptionsMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("Send silently") },
                            leadingIcon = { Icon(Icons.Filled.NotificationsOff, null) },
                            onClick = { sendOptionsMenu = false; onSendSilent() }
                        )
                        DropdownMenuItem(
                            text = { Text("Schedule send") },
                            leadingIcon = { Icon(Icons.Outlined.Schedule, null) },
                            onClick = { sendOptionsMenu = false; onScheduleSend() }
                        )
                    }
                }
            }
            AnimatedVisibility(visible = voice.open,
                enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                VoiceRecorderPanel(voice, onVoiceAction)
            }
        }
    }
}

private fun formatVoiceTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return "%02d:%02d".format(total / 60, total % 60)
}

/** One picked file in the composer tray: a rounded thumbnail with its own remove button. */
@Composable
private fun PendingAttachmentTile(item: PendingAttachment, onRemove: () -> Unit) {
    Box(Modifier.size(92.dp)) {
        Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.matchParentSize()) {
            when {
                item.isImage -> AsyncImage(model = item.uri, contentDescription = item.name,
                    contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else -> Column(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(if (item.isVideo) Icons.Filled.Videocam else Icons.AutoMirrored.Filled.InsertDriveFile, null,
                        Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Text(item.name, fontSize = 9.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.55f),
            modifier = Modifier.align(Alignment.TopEnd).padding(5.dp).size(24.dp)
                .clickable(onClick = onRemove)) {
            Icon(Icons.Filled.Close, "Remove ${item.name}", Modifier.padding(5.dp), tint = Color.White)
        }
    }
}

@Composable
private fun VoiceRecorderPanel(voice: VoiceUiState, onAction: (VoiceAction) -> Unit) {
    Surface(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        shape = RoundedCornerShape(30.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(16.dp)) {
            when (voice.phase) {
                VoicePhase.Idle -> IdleVoiceCard()
                VoicePhase.Recording -> RecordingVoiceCard(voice)
                VoicePhase.Review -> ReviewVoiceCard(voice)
            }
            if (voice.error.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(voice.error, color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(14.dp))
            VoiceControls(voice, onAction)
        }
    }
}

@Composable
private fun IdleVoiceCard() {
    Column(Modifier.fillMaxWidth().height(210.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(84.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Mic, null, Modifier.size(38.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
        Spacer(Modifier.height(16.dp))
        Text("Tap to record your voice", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text("Listen before you send.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RecordingVoiceCard(voice: VoiceUiState) {
    Column(Modifier.fillMaxWidth().height(210.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).background(MaterialTheme.colorScheme.error, CircleShape))
            Spacer(Modifier.width(9.dp))
            Text(formatVoiceTime(voice.elapsedMs), fontSize = 30.sp,
                fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
        }
        Spacer(Modifier.height(14.dp))
        VoiceWaveform(voice.waveform, active = true,
            modifier = Modifier.fillMaxWidth().height(62.dp).padding(horizontal = 6.dp))
        Spacer(Modifier.height(12.dp))
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.GraphicEq, null, Modifier.size(17.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(6.dp))
                Text(if (voice.noiseCancellation == true) "Noise cancellation ON" else "Noise cancellation unavailable",
                    style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun ReviewVoiceCard(voice: VoiceUiState) {
    val file = voice.file
    var player by remember(file) { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember(file) { mutableStateOf(false) }
    DisposableEffect(file) {
        onDispose { player?.release(); player = null }
    }
    fun togglePlayback() {
        val f = file ?: return
        if (playing) {
            player?.pause()
            playing = false
            return
        }
        val p = player ?: runCatching {
            MediaPlayer().apply {
                setDataSource(f.absolutePath)
                prepare()
                setOnCompletionListener { playing = false; it.seekTo(0) }
            }
        }.getOrNull() ?: return
        player = p
        p.start()
        playing = true
    }
    Row(Modifier.fillMaxWidth().height(210.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        FilledIconButton(onClick = ::togglePlayback, enabled = file != null,
            modifier = Modifier.size(58.dp), shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer)) {
            Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                if (playing) "Pause recording" else "Play recording")
        }
        Spacer(Modifier.width(12.dp))
        VoiceWaveform(voice.waveform, active = false,
            modifier = Modifier.weight(1f).height(62.dp))
        Spacer(Modifier.width(12.dp))
        Text(formatVoiceTime(voice.elapsedMs), fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
    }
}

@Composable
private fun VoiceWaveform(samples: List<Float>, active: Boolean, modifier: Modifier) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val bars = 44
    val data = remember(samples, active) {
        val tail = samples.takeLast(bars)
        if (tail.size >= bars) tail else List(bars - tail.size) { 0f } + tail
    }
    Canvas(modifier) {
        val step = size.width / bars
        val base = 1.5.dp.toPx()
        // Keep the dots from overlapping when the waveform is wide.
        val max = minOf(size.height * 0.34f, step * 0.40f)
        val centerY = size.height / 2f
        data.forEachIndexed { i, raw ->
            val level = raw.coerceIn(0f, 1f)
            drawCircle(color.copy(alpha = if (active) 0.9f else 0.6f),
                base + max * level, Offset(step * (i + 0.5f), centerY))
        }
    }
}

@Composable
private fun VoiceControls(voice: VoiceUiState, onAction: (VoiceAction) -> Unit) {
    val idle = voice.phase == VoicePhase.Idle
    val recording = voice.phase == VoicePhase.Recording
    val review = voice.phase == VoicePhase.Review
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        VoiceTextButton(
            label = if (idle) "Cancel" else "Restart",
            icon = if (idle) Icons.Filled.Close else Icons.Filled.Replay,
            onClick = { onAction(if (idle) VoiceAction.Cancel else VoiceAction.Restart) },
            modifier = Modifier.weight(1f)
        )
        VoiceRoundButton(
            icon = if (idle) Icons.Filled.Mic else Icons.Filled.Stop,
            onClick = {
                if (idle) onAction(VoiceAction.Start)
                else if (recording) onAction(VoiceAction.Stop)
            },
            modifier = Modifier.weight(1.15f),
            container = when {
                idle -> MaterialTheme.colorScheme.primaryContainer
                recording -> MaterialTheme.colorScheme.errorContainer
                else -> MaterialTheme.colorScheme.surfaceContainerHighest
            },
            content = when {
                idle -> MaterialTheme.colorScheme.onPrimaryContainer
                recording -> MaterialTheme.colorScheme.onErrorContainer
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            enabled = idle || recording
        )
        VoiceTextButton(
            label = "Attach",
            icon = Icons.Filled.Check,
            onClick = { onAction(VoiceAction.Attach) },
            modifier = Modifier.weight(1f),
            enabled = review,
            filled = review
        )
    }
}

@Composable
private fun VoiceTextButton(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
                            onClick: () -> Unit, modifier: Modifier = Modifier,
                            enabled: Boolean = true, filled: Boolean = false) {
    val contentPadding = PaddingValues(horizontal = 10.dp)
    val shape = RoundedCornerShape(28.dp)
    if (filled) {
        Button(onClick = onClick, enabled = enabled, modifier = modifier.height(54.dp),
            shape = shape, contentPadding = contentPadding) {
            Icon(icon, null, Modifier.size(18.dp))
            Spacer(Modifier.width(5.dp))
            Text(label, maxLines = 1)
        }
    } else {
        OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier.height(54.dp),
            shape = shape, contentPadding = contentPadding) {
            Icon(icon, null, Modifier.size(18.dp))
            Spacer(Modifier.width(5.dp))
            Text(label, maxLines = 1)
        }
    }
}

@Composable
private fun VoiceRoundButton(icon: androidx.compose.ui.graphics.vector.ImageVector,
                             onClick: () -> Unit, modifier: Modifier = Modifier,
                             container: Color, content: Color, enabled: Boolean = true) {
    Button(onClick = onClick, enabled = enabled, modifier = modifier.height(54.dp),
        shape = RoundedCornerShape(28.dp), contentPadding = PaddingValues(0.dp),
        colors = ButtonDefaults.buttonColors(containerColor = container, contentColor = content)) {
        Icon(icon, null, Modifier.size(24.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AttachmentMenu(
    onDismiss: () -> Unit,
    onCamera: () -> Unit,
    onGifs: () -> Unit,
    onFiles: () -> Unit,
    onContacts: () -> Unit,
    onSchedule: () -> Unit,
    onOneTimeLocation: () -> Unit
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow, tonalElevation = 0.dp,
        dragHandle = { BottomSheetDefaults.DragHandle() }) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 30.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AttachmentTile("Camera", Icons.Outlined.PhotoCamera, onCamera, Modifier.weight(1f))
                AttachmentTile("GIFs", Icons.Filled.Gif, onGifs, Modifier.weight(1f))
                AttachmentTile("Files", Icons.Outlined.AttachFile, onFiles, Modifier.weight(1f))
            }
            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AttachmentTile("Contacts", Icons.Outlined.Person, onContacts, Modifier.weight(1f))
                AttachmentTile("Schedule\nSend", Icons.Outlined.Schedule, onSchedule, Modifier.weight(1f))
                AttachmentTile("One-time\nLocation", Icons.Outlined.LocationOn, onOneTimeLocation, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun AttachmentTile(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
                          onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(shape = RoundedCornerShape(30.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest,
            modifier = Modifier.size(72.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(28.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center,
            maxLines = 2, minLines = 2, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun CameraChoiceDialog(onDismiss: () -> Unit, onPhoto: () -> Unit, onVideo: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Camera") },
        text = { Text("Take a photo or record a video.") },
        confirmButton = { TextButton(onClick = onPhoto) { Text("Photo") } },
        dismissButton = { TextButton(onClick = onVideo) { Text("Video") } })
}

@Composable
private fun ContactShareDialog(contacts: List<ContactEntity>, onDismiss: () -> Unit,
                               onPick: (ContactEntity) -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Share a contact") },
        text = {
            if (contacts.isEmpty()) {
                Text("No contacts yet.")
            } else {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(contacts, key = { "${it.accountId}:${it.jid}" }) { contact ->
                        Row(Modifier.fillMaxWidth().clickable { onPick(contact) }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Avatar(contact.name, 36, photo = contact.avatar)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(contact.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(contact.jid, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
private fun ScheduledMessageBubble(message: ScheduledMessage, onClick: () -> Unit) {
    val fmt = remember { java.text.SimpleDateFormat("MMM d, HH:mm", java.util.Locale.getDefault()) }
    val whenLabel = remember(message.at) { fmt.format(java.util.Date(message.at)) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.End
    ) {
        Surface(
            onClick = onClick,
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
            modifier = Modifier.widthIn(max = 310.dp)
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Schedule, null, Modifier.size(13.dp),
                        tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(4.dp))
                    Text("Scheduled · $whenLabel", fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
                    if (message.silent) {
                        Spacer(Modifier.width(5.dp))
                        Icon(Icons.Filled.NotificationsOff, "Silent", Modifier.size(12.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(message.text, style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.height(2.dp))
                Text("Tap to edit, reschedule, or delete", fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditScheduledMessageDialog(
    message: ScheduledMessage,
    onDismiss: () -> Unit,
    onSave: (String, Long, Boolean) -> Unit,
    onSendNow: (String, Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    val fmt = remember { java.text.SimpleDateFormat("MMM d, HH:mm", java.util.Locale.getDefault()) }
    var draft by remember(message.id) { mutableStateOf(message.text) }
    var sendAt by remember(message.id) { mutableLongStateOf(message.at) }
    var silent by remember(message.id) { mutableStateOf(message.silent) }
    var pickingTime by remember { mutableStateOf(false) }

    if (pickingTime) {
        ScheduleSendSheet(
            onDismiss = { pickingTime = false },
            onSchedule = { at, _ ->
                sendAt = at
                pickingTime = false
            }
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Scheduled message") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text("Message") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 5
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Send at ${fmt.format(java.util.Date(sendAt))}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { pickingTime = true }) { Text("Change time") }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Send silently", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = silent, onCheckedChange = { silent = it })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = onDelete) {
                        Text("Delete", color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = { onSendNow(draft.trim(), silent) }, enabled = draft.isNotBlank()) {
                        Text("Send now")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(draft.trim(), sendAt, silent) },
                enabled = draft.isNotBlank()
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleSendSheet(onDismiss: () -> Unit, onSchedule: (Long, String) -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var days by remember { mutableIntStateOf(0) }
    var hours by remember { mutableIntStateOf(0) }
    var minutes by remember { mutableIntStateOf(15) }
    val totalMinutes = days * 24 * 60 + hours * 60 + minutes
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow, tonalElevation = 0.dp,
        dragHandle = { BottomSheetDefaults.DragHandle() }) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 28.dp)) {
            Text("Schedule send", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(4.dp))
            Text("Choose how long from now. Ward sends it when the account can reconnect.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WheelPicker((0..7).toList(), 0, "Days", Modifier.weight(1f)) { days = it }
                WheelPicker((0..23).toList(), 0, "Hours", Modifier.weight(1f)) { hours = it }
                WheelPicker((0..59).toList(), 15, "Minutes", Modifier.weight(1f)) { minutes = it }
            }
            Spacer(Modifier.height(16.dp))
            Button(onClick = {
                val label = scheduleLabel(days, hours, minutes)
                onSchedule(System.currentTimeMillis() + totalMinutes * 60_000L, label)
            }, enabled = totalMinutes > 0, modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(26.dp)) {
                Text("Schedule")
            }
        }
    }
}

@Composable
private fun WheelPicker(values: List<Int>, initial: Int, label: String,
                        modifier: Modifier = Modifier, onSelected: (Int) -> Unit) {
    val itemHeight = 44.dp
    val state = rememberLazyListState(initialFirstVisibleItemIndex = initial)
    val fling = rememberSnapFlingBehavior(lazyListState = state)
    val selected by remember {
        derivedStateOf {
            val info = state.layoutInfo
            val center = (info.viewportStartOffset + info.viewportEndOffset) / 2f
            info.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2f - center) }?.index ?: initial
        }
    }
    LaunchedEffect(selected) {
        values.getOrNull(selected)?.let(onSelected)
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        Box(Modifier.fillMaxWidth().height(itemHeight * 3), contentAlignment = Alignment.Center) {
            Surface(Modifier.fillMaxWidth().height(itemHeight).padding(horizontal = 2.dp),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest) {}
            LazyColumn(state = state, flingBehavior = fling,
                contentPadding = PaddingValues(vertical = itemHeight),
                modifier = Modifier.fillMaxSize()) {
                items(values.size, key = { values[it] }) { index ->
                    Box(Modifier.fillMaxWidth().height(itemHeight), contentAlignment = Alignment.Center) {
                        Text(values[index].toString().padStart(2, '0'),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
    }
}

private fun scheduleLabel(days: Int, hours: Int, minutes: Int): String {
    val parts = mutableListOf<String>()
    if (days > 0) parts += "$days day${if (days == 1) "" else "s"}"
    if (hours > 0) parts += "$hours hour${if (hours == 1) "" else "s"}"
    if (minutes > 0) parts += "$minutes minute${if (minutes == 1) "" else "s"}"
    return parts.joinToString(", ").ifBlank { "now" }
}

private fun locationText(location: Location): String {
    val lat = String.format(Locale.US, "%.6f", location.latitude)
    val lon = String.format(Locale.US, "%.6f", location.longitude)
    return "One-time location: https://www.openstreetmap.org/?mlat=$lat&mlon=$lon#map=16/$lat/$lon"
}

private suspend fun readLocation(context: Context): Location? = withContext(Dispatchers.Main) {
    val manager = context.getSystemService(LocationManager::class.java)
        ?: return@withContext null
    val fine = androidx.core.content.ContextCompat.checkSelfPermission(context,
        Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
    val providers = if (fine) {
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
    } else {
        listOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
    }
    val last = providers.mapNotNull {
        runCatching { manager.getLastKnownLocation(it) }.getOrNull()
    }.maxByOrNull { it.time }
    if (last != null && System.currentTimeMillis() - last.time < 10 * 60_000L) {
        return@withContext last
    }
    val provider = providers.firstOrNull {
        runCatching { manager.isProviderEnabled(it) }.getOrDefault(false)
    } ?: return@withContext last
    val fresh = withTimeoutOrNull(8_000L) {
        suspendCancellableCoroutine { continuation ->
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    manager.removeUpdates(this)
                    if (continuation.isActive) continuation.resume(location)
                }
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
            }
            @Suppress("DEPRECATION")
            runCatching {
                manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
            }.onFailure {
                manager.removeUpdates(listener)
                if (continuation.isActive) continuation.resume(last)
            }
            continuation.invokeOnCancellation { manager.removeUpdates(listener) }
        }
    }
    fresh ?: last
}

private suspend fun shareLocation(vm: AppViewModel, chat: ChatEntity, context: Context) {
    val location = readLocation(context)
    if (location == null) {
        withContext(Dispatchers.Main) {
            android.widget.Toast.makeText(context, "Could not get the current location",
                android.widget.Toast.LENGTH_SHORT).show()
        }
        return
    }
    vm.core.sendText(chat, locationText(location), null)
    withContext(Dispatchers.Main) {
        android.widget.Toast.makeText(context, "Location shared",
            android.widget.Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun TenorGifSheet(onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    var gifs by remember { mutableStateOf<List<String>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var searchNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(query, searchNonce) {
        loading = true
        error = ""
        delay(350)
        val result = runCatching { searchTenor(query) }.getOrElse { emptyList() }
        gifs = result
        loading = false
        if (result.isEmpty()) error = "No GIFs found. Check your connection and try again."
    }
    Dialog(onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("GIFs from Tenor", style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f))
                    IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, "Close") }
                }
                OutlinedTextField(query, { query = it }, singleLine = true,
                    placeholder = { Text("Search Tenor") },
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    trailingIcon = {
                        IconButton(onClick = { searchNonce++ }) {
                            Icon(Icons.Filled.Search, "Search Tenor")
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { searchNonce++ }),
                    modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(26.dp))
                Spacer(Modifier.height(10.dp))
                when {
                    loading -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    error.isNotBlank() -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text(error, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                    }
                    else -> LazyVerticalGrid(columns = GridCells.Fixed(3),
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val uniqueGifs = gifs.distinct()
                        items(uniqueGifs.size, key = { uniqueGifs[it] }) { index ->
                            AsyncImage(model = uniqueGifs[index], contentDescription = "GIF",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.aspectRatio(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onPick(uniqueGifs[index]) })
                        }
                    }
                }
                Text("Powered by Tenor", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 6.dp))
            }
        }
    }
}

private suspend fun searchTenor(query: String): List<String> = withContext(Dispatchers.IO) {
    val slug = query.trim().lowercase(Locale.ROOT)
        .replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "trending" }
    val connection = URL("https://tenor.com/search/$slug-gifs").openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 12_000
        connection.readTimeout = 12_000
        connection.setRequestProperty("User-Agent",
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36")
        connection.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
        val html = connection.inputStream.bufferedReader().use { it.readText() }
        Regex("""https://media\.tenor\.com/[^"']+\.gif""")
            .findAll(html)
            .map { it.value.replace("&amp;", "&") }
            .distinct()
            .take(30)
            .toList()
    } finally {
        connection.disconnect()
    }
}

private suspend fun sendTenorGif(vm: AppViewModel, context: Context, url: String) {
    val file = File(context.cacheDir, "tenor-${System.currentTimeMillis()}.gif")
    val ok = withContext(Dispatchers.IO) {
        runCatching {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36")
            connection.inputStream.use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            connection.disconnect()
        }.isSuccess && file.length() > 0L
    }
    if (ok) {
        vm.sendFile(Uri.fromFile(file))
    } else {
        file.delete()
        withContext(Dispatchers.Main) {
            android.widget.Toast.makeText(context, "Could not download that GIF",
                android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
private fun MessageDetailsDialog(chat: ChatEntity, msg: MessageEntity, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val enc = when (msg.encryption) {
        "pq", "pqxdh", "spqr" -> "Ward PQ"
        "matrix_e2ee" -> "Matrix E2EE"
        "omemo2" -> "OMEMO 2"
        "omemo" -> "Legacy OMEMO"
        "pgp" -> "OpenPGP"
        else -> "None"
    }
    val time = TimeUtil.day(msg.timestamp) + " " + TimeUtil.clock(msg.timestamp, true,
        TimeUtil.twelveHour(context, LocalTimeFormat.current))
    fun copy(value: String) {
        if (value.isBlank()) return
        context.copyText(value)
        android.widget.Toast.makeText(context, "Copied", android.widget.Toast.LENGTH_SHORT).show()
    }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text("Message details") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                DetailRow("Encryption", enc, ::copy)
                DetailRow("Sender", msg.senderJid.ifBlank { msg.sender }, ::copy)
                if (msg.senderDevice != 0L) DetailRow("Sender device", msg.senderDevice.toString(), ::copy)
                if (msg.trust.isNotBlank()) DetailRow("Trust", msg.trust.replaceFirstChar { it.uppercase() }, ::copy)
                DetailRow("Time", time, ::copy)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                DetailRow("Server id", msg.stanzaId.orEmpty().ifBlank { "—" }, ::copy)
                DetailRow("Origin id", msg.originId.ifBlank { "—" }, ::copy)
                DetailRow("Message id", msg.msgId.ifBlank { "—" }, ::copy)
                if (chat.isGroup && msg.occupantId.isNotBlank()) DetailRow("Occupant id", msg.occupantId, ::copy)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } })
}

@Composable
private fun DetailRow(label: String, value: String, onCopy: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall)
        }
        IconButton(onClick = { onCopy(value) }, enabled = value.isNotBlank() && value != "—") {
            Icon(Icons.Filled.ContentCopy, "Copy $label")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessageActionsSheet(vm: AppViewModel, chat: ChatEntity, msg: MessageEntity, onDismiss: () -> Unit,
                        onReply: (MessageEntity) -> Unit, onEdit: (MessageEntity) -> Unit, onCopy: (MessageEntity) -> Unit,
                        onForward: (MessageEntity) -> Unit, onDetails: (MessageEntity) -> Unit,
                        isMatrix: Boolean = false, isPinned: Boolean = false,
                        onReplyInThread: ((MessageEntity) -> Unit)? = null,
                        onTogglePin: ((MessageEntity) -> Unit)? = null,
                        onViewSource: ((MessageEntity) -> Unit)? = null,
                        onReport: ((MessageEntity) -> Unit)? = null) {
    var confirmDelete by remember { mutableStateOf(false) }
    var emojiPicker by remember { mutableStateOf(false) }
    val occupants = vm.core.xmppSession(chat.accountId)?.occupants?.collectAsState()?.value?.get(chat.jid).orEmpty()
    val moderation = vm.core.xmppSession(chat.accountId)?.moderationSupport?.collectAsState()?.value?.get(chat.jid) == true
    val self = occupants.firstOrNull { it.isSelf }
    val matrixRooms by vm.matrixRooms(chat.accountId).collectAsState(emptyList())
    val matrixCanRedact = remember(isMatrix, matrixRooms, chat.jid) {
        if (!isMatrix) false else {
            val plJson = matrixRooms.firstOrNull { it.roomId == chat.jid }?.powerLevelsJson.orEmpty()
            val ownUid = vm.matrixSession(chat.accountId)?.account?.jid.orEmpty()
            runCatching {
                val pl = vm.core.gson.fromJson(plJson, com.google.gson.JsonObject::class.java)
                val redactLvl = pl?.get("redact")?.asInt ?: 50
                val defLvl = pl?.get("users_default")?.asInt ?: 0
                val ownLvl = pl?.getAsJsonObject("users")?.get(ownUid)?.asInt ?: defLvl
                ownLvl >= redactLvl
            }.getOrDefault(false)
        }
    }
    val canModerate = (chat.isGroup && moderation &&
        (self?.role == "moderator" || self?.affiliation == "admin" || self?.affiliation == "owner")) || matrixCanRedact
    val mine = msg.direction == 1 ||
        (chat.isGroup && chat.ourNick.isNotBlank() && msg.sender.equals(chat.ourNick, ignoreCase = true))
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                val tone = vm.settings.string("chats.reaction_skin_tone", "")
                for (e in vm.settings.list("chats.quick_reactions").ifEmpty { listOf("👍", "❤️", "😂", "😮", "😢", "🎉") }) {
                    val reaction = applySkinTone(e, tone)
                    TextButton(onClick = { vm.react(msg, reaction); onDismiss() }) { Text(reaction, fontSize = 26.sp) }
                }
                IconButton(onClick = { emojiPicker = true }) {
                    Icon(Icons.Filled.AddReaction, "More reactions")
                }
            }
            HorizontalDivider()
            if (msg.retracted == 0) {
                SheetAction(Icons.AutoMirrored.Filled.Reply, "Reply") { onReply(msg) }
                if (isMatrix && onReplyInThread != null) {
                    SheetAction(Icons.Filled.Forum, "Reply in thread") { onReplyInThread(msg) }
                }
                if (mine && msg.kind != "file") SheetAction(Icons.Filled.Edit, "Edit") { onEdit(msg) }
                SheetAction(Icons.Filled.ContentCopy, "Copy text") { onCopy(msg) }
                SheetAction(Icons.AutoMirrored.Filled.Forward, "Forward") { onForward(msg) }
                if (isMatrix && onTogglePin != null) {
                    SheetAction(Icons.Filled.PushPin, if (isPinned) "Unpin message" else "Pin message") { onTogglePin(msg) }
                }
                if (isMatrix && onViewSource != null) {
                    SheetAction(Icons.Filled.Code, "View source") { onViewSource(msg) }
                }
                if (isMatrix && !mine && onReport != null) {
                    SheetAction(Icons.Filled.Flag, "Report message") { onReport(msg) }
                }
                if (mine || canModerate) SheetAction(Icons.Filled.Delete, "Delete for everyone") {
                    if (vm.settings.bool("chats.confirm_delete")) confirmDelete = true else { vm.retract(msg, true); onDismiss() }
                }
                SheetAction(Icons.Filled.DeleteOutline, "Delete for me") {
                    vm.retract(msg, false); onDismiss()
                }
                SheetAction(Icons.Filled.Info, "Message details") { onDetails(msg) }
            }
        }
    }
    if (emojiPicker) {
        EmojiPickerDialog(vm, onDismiss = { emojiPicker = false }) { emoji ->
            emojiPicker = false
            vm.react(msg, emoji)
            onDismiss()
        }
    }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("Delete for everyone?") },
        text = { Text("This removes the message for everyone in this chat.") },
        confirmButton = { TextButton(onClick = { vm.retract(msg, true); confirmDelete = false; onDismiss() }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EmojiPickerDialog(vm: AppViewModel, title: String = "Choose a reaction",
                              onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var tone by remember { mutableStateOf(vm.settings.string("chats.reaction_skin_tone", "")) }
    var toneMenu by remember { mutableStateOf(false) }
    val tones = listOf(
        "" to "\u270B", "\uD83C\uDFFB" to "\u270B\uD83C\uDFFB", "\uD83C\uDFFC" to "\u270B\uD83C\uDFFC",
        "\uD83C\uDFFD" to "\u270B\uD83C\uDFFD", "\uD83C\uDFFE" to "\u270B\uD83C\uDFFE",
        "\uD83C\uDFFF" to "\u270B\uD83C\uDFFF"
    )
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true }
    Dialog(onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            AnimatedVisibility(visible = visible,
                enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { it }) + fadeOut()) {
                Surface(Modifier.fillMaxWidth().fillMaxHeight(0.78f).navigationBarsPadding(),
                    shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow, tonalElevation = 0.dp) {
                    Column(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                        Row(Modifier.fillMaxWidth().padding(top = 12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                            Text("Skin tone", style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(6.dp))
                            Box {
                                TextButton(onClick = { toneMenu = true }) {
                                    Text(tones.firstOrNull { it.first == tone }?.second ?: "\u270B", fontSize = 22.sp)
                                    Icon(Icons.Filled.ArrowDropDown, "Choose skin tone")
                                }
                                DropdownMenu(expanded = toneMenu, onDismissRequest = { toneMenu = false }) {
                                    for ((value, label) in tones) {
                                        DropdownMenuItem(
                                            text = { Text(label, fontSize = 24.sp) },
                                            trailingIcon = {
                                                if (tone == value) Icon(Icons.Filled.Check, "Selected")
                                            },
                                            onClick = {
                                                tone = value
                                                vm.settings.set("chats.reaction_skin_tone", value)
                                                toneMenu = false
                                            }
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        val currentTone by rememberUpdatedState(tone)
                        val currentOnPick by rememberUpdatedState(onPick)
                        AndroidView(
                            factory = { ctx ->
                                val themed = android.view.ContextThemeWrapper(ctx,
                                    if (dark) android.R.style.Theme_Material_NoActionBar
                                    else android.R.style.Theme_Material_Light_NoActionBar)
                                androidx.emoji2.emojipicker.EmojiPickerView(themed).apply {
                                    emojiGridColumns = 8
                                    setOnEmojiPickedListener { item ->
                                        currentOnPick(applySkinTone(item.emoji, currentTone))
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth().weight(1f)
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = onDismiss) { Text("Cancel") }
                        }
                    }
                }
            }
        }
    }
}

/** Apply one skin tone choice to hand and people emoji the user picks. */
private fun applySkinTone(emoji: String, tone: String): String {
    if (tone.isEmpty()) return emoji
    val tones = listOf("\uD83C\uDFFB", "\uD83C\uDFFC", "\uD83C\uDFFD", "\uD83C\uDFFE", "\uD83C\uDFFF")
    val existing = tones.firstOrNull { emoji.contains(it) }
    if (existing != null) return emoji.replace(existing, tone)
    val first = emoji.codePointAt(0)
    val base = Character.charCount(first)
    if (!supportsSkinTone(first)) return emoji
    var at = base
    if (emoji.length > at && emoji[at] == '\uFE0F') at++
    return emoji.substring(0, at) + tone + emoji.substring(at)
}

private fun supportsSkinTone(cp: Int): Boolean =
    cp == 0x261D || cp == 0x26F9 || cp == 0x270A || cp == 0x270B || cp == 0x270C || cp == 0x270D ||
        cp in 0x1F385..0x1F385 || cp in 0x1F3C2..0x1F3C4 || cp in 0x1F3C7..0x1F3C7 ||
        cp in 0x1F3CA..0x1F3CC || cp in 0x1F442..0x1F443 || cp in 0x1F446..0x1F450 ||
        cp in 0x1F466..0x1F487 || cp == 0x1F4AA || cp in 0x1F574..0x1F575 ||
        cp == 0x1F57A || cp == 0x1F590 || cp in 0x1F595..0x1F596 || cp in 0x1F645..0x1F64F ||
        cp in 0x1F6A3..0x1F6A3 || cp in 0x1F6B4..0x1F6B6 || cp == 0x1F6C0 ||
        cp in 0x1F90C..0x1F90F || cp in 0x1F918..0x1F91F || cp == 0x1F926 ||
        cp in 0x1F930..0x1F939 || cp in 0x1F93C..0x1F93E || cp == 0x1F977 ||
        cp in 0x1F9B5..0x1F9B6 || cp in 0x1F9B8..0x1F9B9 || cp == 0x1F9BB ||
        cp in 0x1F9CD..0x1F9CF || cp in 0x1F9D1..0x1F9DD || cp in 0x1FAC3..0x1FAC5 ||
        cp in 0x1FAF0..0x1FAF8

@Composable
private fun ForwardMessageDialog(vm: AppViewModel, msg: MessageEntity, chats: List<ChatEntity>,
                                 accounts: List<AccountEntity>, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Forward to") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                chats.filter { it.id != msg.chatId && it.open && (!it.isGroup || it.joined) }.forEach { target ->
                    val account = accounts.firstOrNull { it.id == target.accountId }
                    PanelListItem(
                        headlineContent = { Text(target.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text(account?.jid ?: target.jid, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingContent = { Avatar(target.displayName, 32, photo = target.avatar, show = null) },
                        modifier = Modifier.clickable {
                            vm.forward(target, msg)
                            onDismiss()
                        }
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun SheetAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    PanelListItem(headlineContent = { Text(label) }, leadingContent = { Icon(icon, null) },
        modifier = Modifier.clickable(onClick = onClick))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatDetailsSheet(vm: AppViewModel, chat: ChatEntity, contact: ContactEntity?, onDismiss: () -> Unit, onMembers: () -> Unit, onDevices: () -> Unit,
                     onPowerLevels: (() -> Unit)? = null, onPinned: (() -> Unit)? = null) {
    val accounts by vm.accounts.collectAsState()
    var topic by remember(chat.id) { mutableStateOf(chat.subject) }
    var inviteOpen by remember(chat.id) { mutableStateOf(false) }
    var inviteJid by remember(chat.id) { mutableStateOf("") }
    var notify by remember(chat.id) { mutableStateOf(chat.notify) }
    var encryption by remember(chat.id) { mutableStateOf(if (chat.encryption == "omemo") "default" else chat.encryption) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 28.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Avatar(chat.displayName, 72, photo = if (chat.isGroup) chat.avatar else contact?.avatar ?: chat.avatar,
                    show = if (chat.isGroup) null else contact?.presence)
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(chat.displayName, style = MaterialTheme.typography.headlineSmall)
                    Text(chat.jid, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (contact != null) Text(presenceText(contact), style = MaterialTheme.typography.bodySmall)
                }
            }
            Spacer(Modifier.height(16.dp))
            if (chat.isGroup) {
                OutlinedTextField(topic, { topic = it }, label = { Text("Topic") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.setSubject(chat, topic); onDismiss() }) { Text("Save topic") }
                    OutlinedButton(onClick = onMembers) { Text("${chat.memberCount} members") }
                }
            }
            Spacer(Modifier.height(14.dp))
            Text("Settings", style = MaterialTheme.typography.titleMedium)
            Text("Notifications", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("default" to "Default", "all" to "All", "mentions" to "Mentions", "none" to "None").forEach { (v, l) ->
                    FilterChip(selected = notify == v, onClick = { notify = v; vm.setNotify(chat, v) }, label = { Text(l) })
                }
            }
            val acc = accounts.firstOrNull { it.id == chat.accountId }
            val isMatrix = acc?.isMatrix == true
            val mxSession = if (isMatrix) vm.matrixSession(chat.accountId) else null
            val isDirectMatrixChat = isMatrix && (chat.type == "chat" || mxSession?.peerUserIdForRoom(chat.jid) != null || chat.memberCount in 1..2)
            if (!chat.isGroup || isDirectMatrixChat) {
                PanelListItem(headlineContent = { Text("Devices and keys") }, supportingContent = { Text("Fingerprints and verification") },
                    leadingContent = { Icon(Icons.Filled.Key, null) }, trailingContent = { Icon(Icons.Filled.ChevronRight, null) },
                    modifier = Modifier.clickable { onDevices() })
            }
            val scope = rememberCoroutineScope()
            if (isMatrix) {
                Text("Encryption", style = MaterialTheme.typography.labelLarge)
                Text(
                    if (chat.encryption == "matrix_e2ee") "End-to-end encrypted (Megolm)" else "Unencrypted Matrix room",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (chat.encryption != "matrix_e2ee") {
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = { mxSession?.enableRoomEncryption(chat.jid) }) {
                        Text("Enable Megolm E2EE")
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (onPowerLevels != null) {
                    PanelListItem(headlineContent = { Text("Room settings & power levels") },
                        supportingContent = { Text("Join rules, history visibility, roles, ACL") },
                        leadingContent = { Icon(Icons.Filled.Tune, null) },
                        modifier = Modifier.clickable { onPowerLevels() })
                }
                if (onPinned != null) {
                    PanelListItem(headlineContent = { Text("Pinned messages") },
                        leadingContent = { Icon(Icons.Filled.PushPin, null) },
                        modifier = Modifier.clickable { onPinned() })
                }
                val matrixRooms by vm.matrixRooms(chat.accountId).collectAsState(emptyList())
                val isFavourite = chat.pinned || matrixRooms.firstOrNull { it.roomId == chat.jid }?.tagsJson?.contains("\"m.favourite\"") == true
                PanelListItem(headlineContent = { Text(if (isFavourite) "Remove from Favourites" else "Add to Favourites") },
                    leadingContent = { Icon(Icons.Filled.Star, null) },
                    modifier = Modifier.clickable {
                        vm.setPinned(chat, !isFavourite)
                        onDismiss()
                    })
                PanelListItem(headlineContent = { Text("Mark as unread") },
                    leadingContent = { Icon(Icons.Filled.MarkChatUnread, null) },
                    modifier = Modifier.clickable {
                        scope.launch { mxSession?.setMarkedUnread(chat.jid, true) }
                        onDismiss()
                    })
            } else {
            val legacyEnabled = vm.settings.bool("encryption.legacy_omemo")
            val defaultResolved = vm.core.effectiveEncryption(chat.copy(encryption = "default"), acc)
            val defaultChipLabel = when {
                chat.isGroup -> "Default (OMEMO)"
                defaultResolved == "pq" -> "Default (Ward PQ)"
                defaultResolved == "off" -> "Default (Off)"
                defaultResolved == "pgp" -> "Default (OpenPGP)"
                else -> "Default (OMEMO)"
            }
            val choices = if (chat.isGroup) {
                listOf("default" to "Default (OMEMO)", "off" to "Off")
            } else {
                listOf("default" to defaultChipLabel, "pq" to "Ward PQ", "omemo2" to "OMEMO 2", "off" to "Off") +
                    if (vm.settings.bool("pgp.enabled")) listOf("pgp" to "OpenPGP") else emptyList()
            }
            Text("Encryption", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                choices.forEach { (v, l) ->
                    FilterChip(selected = encryption == v, onClick = { encryption = v; vm.setEncryption(chat, v) }, label = { Text(l) })
                }
            }
            when {
                chat.isGroup -> {
                    Text("Default (OMEMO) uses legacy OMEMO for groups. OMEMO 2 group encryption is not implemented yet.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!legacyEnabled && encryption != "off") {
                        Text("OMEMO (legacy) is turned off in Settings → Encryption. Choose Off or enable it.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
                encryption == "off" -> {
                    Text("Messages in this chat are sent unencrypted.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                encryption == "pq" -> {
                    Text("Always uses Ward PQ (PQXDH + SPQR post-quantum encryption) for this chat.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                encryption == "omemo2" -> {
                    Text("Uses OMEMO 2 (XEP-0384) for this chat. Requires OMEMO 2 support on the other device.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                encryption == "pgp" -> {
                    Text("Uses OpenPGP (XEP-0374) for this chat.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                defaultResolved == "pq" -> {
                    Text("Default automatically uses Ward PQ (post-quantum) here because Ward devices were detected, falling back to OMEMO if unavailable.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                defaultResolved == "off" -> {
                    Text("Default encryption is turned off in Settings → Encryption.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                !legacyEnabled -> {
                    Text("Default falls back to legacy OMEMO here, which is turned off in Settings → Encryption. Choose Ward PQ, OMEMO 2, or Off, or enable legacy OMEMO.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                else -> {
                    Text("Default automatically uses Ward PQ when Ward is detected, and otherwise uses OMEMO (legacy) for compatibility with Conversations, Gajim, and Dino.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider()
            if (contact != null) {
                PanelListItem(headlineContent = { Text(if (contact.blocked) "Unblock" else "Block…") }, leadingContent = { Icon(Icons.Filled.Block, null) },
                    modifier = Modifier.clickable { vm.block(chat.accountId, chat.jid, !contact.blocked); onDismiss() })
                PanelListItem(headlineContent = { Text("Remove from contacts…") }, leadingContent = { Icon(Icons.Filled.PersonRemove, null) },
                    modifier = Modifier.clickable { vm.removeContact(chat.accountId, chat.jid); onDismiss() })
            }
            PanelListItem(headlineContent = { Text("Clear history…") }, leadingContent = { Icon(Icons.Filled.DeleteSweep, null) },
                modifier = Modifier.clickable { vm.clearHistory(chat); onDismiss() })
            if (chat.isGroup) {
                val shareUri = if (isMatrix) "https://matrix.to/#/${chat.jid}" else "xmpp:${chat.jid}?join"
                PanelListItem(headlineContent = { Text("Invite…") }, supportingContent = { Text(shareUri) },
                    leadingContent = { Icon(Icons.Filled.PersonAdd, null) }, modifier = Modifier.clickable { inviteOpen = true })
                PanelListItem(headlineContent = { Text("Leave group") }, leadingContent = { Icon(Icons.AutoMirrored.Filled.Logout, null) },
                    modifier = Modifier.clickable { vm.leaveGroup(chat); onDismiss() })
                if (isMatrix && !chat.joined) {
                    PanelListItem(headlineContent = { Text("Forget room") }, leadingContent = { Icon(Icons.Filled.DeleteForever, null) },
                        modifier = Modifier.clickable {
                            scope.launch { mxSession?.forgetRoom(chat.jid) }
                            onDismiss()
                        })
                }
            }
        }
    }
    if (inviteOpen) AlertDialog(onDismissRequest = { inviteOpen = false }, title = { Text("Invite to ${chat.displayName}") }, text = {
        Column {
            OutlinedTextField(inviteJid, { inviteJid = it }, label = { Text("Address") }, singleLine = true)
            Spacer(Modifier.height(8.dp))
            val shareUri = if (accounts.firstOrNull { it.id == chat.accountId }?.isMatrix == true) "https://matrix.to/#/${chat.jid}" else "xmpp:${chat.jid}?join"
            Text("Or share this link: $shareUri", style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = {
        TextButton(onClick = { if (inviteJid.isNotBlank()) vm.core.session(chat.accountId)?.invite(chat, inviteJid); inviteOpen = false }) { Text("Invite") }
    }, dismissButton = { TextButton(onClick = { inviteOpen = false }) { Text("Cancel") } })
}

private data class MatrixMemberRow(
    val userId: String,
    val displayName: String,
    val avatarUrl: String,
    val membership: String,
    val powerLevel: Int
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MembersSheet(
    vm: AppViewModel,
    chat: ChatEntity,
    onMention: ((String) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val mxSession = vm.matrixSession(chat.accountId)
    if (mxSession != null) {
        val scope = rememberCoroutineScope()
        var loading by remember(chat.jid) { mutableStateOf(true) }
        var members by remember(chat.jid) { mutableStateOf<List<MatrixMemberRow>>(emptyList()) }
        var ownLevel by remember(chat.jid) { mutableIntStateOf(0) }
        var kickLevel by remember(chat.jid) { mutableIntStateOf(50) }
        var banLevel by remember(chat.jid) { mutableIntStateOf(50) }
        var selected by remember { mutableStateOf<MatrixMemberRow?>(null) }

        suspend fun reloadMembers() {
            loading = true
            val info = mxSession.getRoomMembersInfo(chat.jid)
            if (info != null) {
                ownLevel = info.get("own_level")?.asInt ?: 0
                kickLevel = info.get("kick_level")?.asInt ?: 50
                banLevel = info.get("ban_level")?.asInt ?: 50
                val list = info.getAsJsonArray("members")?.mapNotNull { el ->
                    val o = el.asJsonObject
                    val uid = o.get("user_id")?.asString ?: return@mapNotNull null
                    MatrixMemberRow(
                        userId = uid,
                        displayName = o.get("display_name")?.asString?.takeIf { it.isNotBlank() }
                            ?: uid.removePrefix("@").substringBefore(':'),
                        avatarUrl = o.get("avatar_url")?.asString.orEmpty(),
                        membership = o.get("membership")?.asString ?: "join",
                        powerLevel = o.get("power_level")?.asInt ?: 0
                    )
                }.orEmpty()
                members = list
            }
            loading = false
        }

        LaunchedEffect(chat.jid) { reloadMembers() }

        ModalBottomSheet(onDismissRequest = onDismiss) {
            Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${if (members.isNotEmpty()) members.size else chat.memberCount} members",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onDismiss) { Text("Done") }
                }
                if (loading && members.isEmpty()) {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    }
                } else {
                    LazyColumn(Modifier.heightIn(max = 500.dp)) {
                        items(members.distinctBy { it.userId }, key = { it.userId }) { m ->
                            val isSelf = m.userId == mxSession.account.jid
                            val roleLabel = when {
                                m.powerLevel >= 100 -> "Admin (${m.powerLevel})"
                                m.powerLevel >= 50 -> "Moderator (${m.powerLevel})"
                                m.membership == "invite" -> "Invited"
                                else -> "Member"
                            }
                            PanelListItem(
                                headlineContent = { Text(m.displayName + if (isSelf) " (you)" else "") },
                                supportingContent = { Text("${m.userId} · $roleLabel") },
                                leadingContent = { Avatar(m.displayName, 36, photo = m.avatarUrl) },
                                trailingContent = {
                                    if (m.powerLevel >= 50) {
                                        Icon(Icons.Filled.Star, "Moderator", tint = MaterialTheme.colorScheme.primary)
                                    }
                                },
                                modifier = Modifier.clickable { selected = m }
                            )
                        }
                    }
                }
            }
        }
        if (selected != null) {
            val m = selected!!
            val isSelf = m.userId == mxSession.account.jid
            AlertDialog(
                onDismissRequest = { selected = null },
                title = { Text(m.displayName) },
                text = {
                    Column {
                        Text("${m.userId}\nPower level: ${m.powerLevel}")
                        Spacer(Modifier.height(8.dp))
                        if (!isSelf) {
                            TextButton(onClick = {
                                selected = null
                                onDismiss()
                                vm.addContactAndOpen(chat.accountId, m.userId, m.displayName)
                            }) { Text("Direct message") }
                        }
                        if (onMention != null) {
                            TextButton(onClick = {
                                onMention(m.userId)
                                selected = null
                                onDismiss()
                            }) { Text("Mention") }
                        }
                        if (!isSelf && ownLevel >= kickLevel && ownLevel > m.powerLevel) {
                            TextButton(onClick = {
                                scope.launch {
                                    mxSession.moderateRoomMember(chat.jid, m.userId, "kick")
                                    reloadMembers()
                                }
                                selected = null
                            }) { Text("Kick") }
                        }
                        if (!isSelf && ownLevel >= banLevel && ownLevel > m.powerLevel) {
                            TextButton(onClick = {
                                scope.launch {
                                    mxSession.moderateRoomMember(chat.jid, m.userId, "ban")
                                    reloadMembers()
                                }
                                selected = null
                            }) { Text("Ban") }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { selected = null }) { Text("Close") } }
            )
        }
        return
    }

    val occupants = vm.core.xmppSession(chat.accountId)?.occupants?.collectAsState()?.value?.get(chat.jid) ?: emptyList()
    var selected by remember { mutableStateOf<OccupantInfo?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${chat.memberCount} members", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = { onDismiss() }) { Text("Done") }
            }
            LazyColumn(Modifier.heightIn(max = 500.dp)) {
                items(occupants.distinctBy { it.nick }, key = { it.nick }) { o ->
                    PanelListItem(headlineContent = { Text(o.nick + if (o.isSelf) " (you)" else "") },
                        supportingContent = { Text(listOf(o.role, o.affiliation).filter { it != "none" }.joinToString(", ")) },
                        leadingContent = { Avatar(o.nick, 36, show = if (o.status.isBlank()) "available" else "away") },
                        trailingContent = { if (o.role == "moderator") Icon(Icons.Filled.Star, "Moderator", tint = MaterialTheme.colorScheme.primary) },
                        modifier = Modifier.clickable { selected = o })
                }
            }
        }
    }
    if (selected != null) {
        val o = selected!!
        AlertDialog(onDismissRequest = { selected = null }, title = { Text(o.nick) }, text = {
            Column {
                Text("Role: ${o.role}\nAffiliation: ${o.affiliation}")
                Spacer(Modifier.height(8.dp))
                if (o.role == "moderator") TextButton(onClick = { vm.core.xmppSession(chat.accountId)?.setRole(chat, o.nick, "participant"); selected = null }) { Text("Remove moderator") }
                else TextButton(onClick = { vm.core.xmppSession(chat.accountId)?.setRole(chat, o.nick, "moderator"); selected = null }) { Text("Make moderator") }
                TextButton(onClick = { vm.core.xmppSession(chat.accountId)?.setRole(chat, o.nick, "visitor"); selected = null }) { Text("Revoke voice") }
                TextButton(onClick = { vm.core.xmppSession(chat.accountId)?.kick(chat, o.nick); selected = null }) { Text("Kick") }
                if (o.jid.isNotBlank()) TextButton(onClick = { vm.core.xmppSession(chat.accountId)?.ban(chat, o.jid); selected = null }) { Text("Ban") }
            }
        }, confirmButton = { TextButton(onClick = { selected = null }) { Text("Close") } })
    }
}

private val pollGson = com.google.gson.Gson()

internal data class ParsedMatrixPoll(
    val question: String,
    val answers: List<Pair<String, String>>,
    val ended: Boolean,
    val undisclosed: Boolean
)

internal fun parseMatrixPoll(rawJson: String, fallbackBody: String): ParsedMatrixPoll? = runCatching {
    val ev = pollGson.fromJson(rawJson, com.google.gson.JsonObject::class.java) ?: return@runCatching null
    val ended = ev.get("poll_ended")?.asBoolean ?: false
    val content = ev.getAsJsonObject("content") ?: return@runCatching null
    val poll = content.getAsJsonObject("org.matrix.msc3381.poll.start")
        ?: content.getAsJsonObject("m.poll.start")
        ?: return@runCatching null
    val kind = poll.get("kind")?.asString.orEmpty()
    val undisclosed = kind.contains("undisclosed", ignoreCase = true)
    val qObj = poll.getAsJsonObject("question")
    val question = qObj?.get("org.matrix.msc1767.text")?.takeIf { it.isJsonPrimitive }?.asString
        ?: qObj?.get("m.text")?.takeIf { it.isJsonPrimitive }?.asString
        ?: qObj?.get("body")?.takeIf { it.isJsonPrimitive }?.asString
        ?: fallbackBody
    val answers = poll.getAsJsonArray("answers")?.mapNotNull { el ->
        val obj = el.asJsonObject
        val id = obj.get("id")?.asString ?: return@mapNotNull null
        val label = obj.get("org.matrix.msc1767.text")?.takeIf { it.isJsonPrimitive }?.asString
            ?: obj.get("m.text")?.takeIf { it.isJsonPrimitive }?.asString
            ?: obj.get("body")?.takeIf { it.isJsonPrimitive }?.asString
            ?: id
        id to label
    } ?: emptyList()
    ParsedMatrixPoll(question, answers, ended, undisclosed)
}.getOrNull()

@Composable
private fun MatrixPollCard(
    rawJson: String,
    fallbackBody: String,
    votes: List<org.ward.android.data.MatrixPollVoteEntity> = emptyList(),
    ownUserId: String = "",
    canClose: Boolean = false,
    onVote: (String) -> Unit,
    onClosePoll: (() -> Unit)? = null
) {
    val parsed = remember(rawJson, fallbackBody) { parseMatrixPoll(rawJson, fallbackBody) }
    val voteCounts = remember(votes) {
        val counts = mutableMapOf<String, Int>()
        votes.forEach { v ->
            val arr = runCatching { pollGson.fromJson(v.answerIdsJson, Array<String>::class.java) }.getOrNull()
            arr?.forEach { ansId -> counts[ansId] = (counts[ansId] ?: 0) + 1 }
        }
        counts
    }
    val persistedOwnVote = remember(votes, ownUserId) {
        if (ownUserId.isBlank()) null else {
            val v = votes.firstOrNull { it.voterUserId == ownUserId }
            v?.let {
                runCatching { pollGson.fromJson(it.answerIdsJson, Array<String>::class.java)?.firstOrNull() }.getOrNull()
            }
        }
    }
    val totalVotes = votes.size
    val ended = parsed?.ended == true
    val undisclosed = parsed?.undisclosed == true
    val showCounts = !undisclosed || ended
    var votedId by remember(persistedOwnVote) { mutableStateOf(persistedOwnVote) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            parsed?.question ?: fallbackBody.ifBlank { "Poll" },
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.bodyMedium
        )
        val answers = parsed?.answers.orEmpty()
        for ((id, label) in answers) {
            val selected = votedId == id
            val count = voteCounts[id] ?: 0
            OutlinedButton(
                enabled = !ended,
                onClick = {
                    votedId = id
                    onVote(id)
                },
                modifier = Modifier.fillMaxWidth(),
                colors = if (selected) ButtonDefaults.outlinedButtonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                ) else ButtonDefaults.outlinedButtonColors()
            ) {
                Text(label, modifier = Modifier.weight(1f))
                if (showCounts && count > 0) {
                    Text("$count", style = MaterialTheme.typography.labelSmall)
                    Spacer(Modifier.width(6.dp))
                }
                if (selected) Icon(Icons.Filled.Check, null, modifier = Modifier.size(16.dp))
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (ended) "Poll closed · $totalVotes vote${if (totalVotes == 1) "" else "s"}"
                else "$totalVotes vote${if (totalVotes == 1) "" else "s"}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (canClose && !ended && onClosePoll != null) {
                TextButton(onClick = onClosePoll) { Text("Close poll") }
            }
        }
    }
}
