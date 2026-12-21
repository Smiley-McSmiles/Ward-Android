package org.ward.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.viewinterop.AndroidView
import org.webrtc.SurfaceViewRenderer
import org.ward.android.xmpp.CallUiState

@Composable
fun CallOverlay(vm: AppViewModel) {
    val state by vm.core.call.collectAsState()
    val callState = state ?: return
    val session = vm.core.session(callState.accountId)
    val xmppCall = (session as? org.ward.android.xmpp.XmppSession)?.call
    val matrixCall = (session as? org.ward.android.matrix.MatrixSession)?.call
    if (session == null || (xmppCall == null && matrixCall == null)) {
        Box(Modifier.fillMaxSize().background(Color(0xFF101010))) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(callState.peerName.ifBlank { "Call" }, style = MaterialTheme.typography.headlineSmall, color = Color.White)
                Spacer(Modifier.height(8.dp))
                Text("Reconnecting…", color = Color(0xFFCCCCCC))
            }
            Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 40.dp)) {
                CallButton(Icons.Filled.CallEnd, "Hang up", Color(0xFFE01B24)) { vm.core.setCallState(null) }
            }
        }
        return
    }
    fun doAnswer() {
        xmppCall?.answer() ?: matrixCall?.answer()
    }
    fun doReject() {
        xmppCall?.reject() ?: matrixCall?.reject()
    }
    fun doHangup() {
        xmppCall?.hangup() ?: matrixCall?.hangup()
    }
    fun doToggleMute() {
        xmppCall?.toggleMute() ?: matrixCall?.toggleMute()
    }
    fun doToggleSpeaker() {
        xmppCall?.toggleSpeaker() ?: matrixCall?.toggleSpeaker()
    }
    val context = LocalContext.current
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        val micOk = androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val camOk = !callState.video || androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (micOk && camOk) doAnswer()
        else {
            android.widget.Toast.makeText(context, "Microphone/camera permission required for calls", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    fun answerCall() {
        val needed = if (callState.video) arrayOf(android.Manifest.permission.RECORD_AUDIO, android.Manifest.permission.CAMERA)
            else arrayOf(android.Manifest.permission.RECORD_AUDIO)
        val missing = needed.filter { androidx.core.content.ContextCompat.checkSelfPermission(context, it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) doAnswer() else permissions.launch(missing.toTypedArray())
    }
    Box(Modifier.fillMaxSize().background(Color(0xFF101010))) {
        if (callState.isMatrixRtc && callState.participants.isNotEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(top = 48.dp, bottom = 120.dp, start = 16.dp, end = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(callState.peerName, style = MaterialTheme.typography.titleLarge, color = Color.White)
                Spacer(Modifier.height(4.dp))
                Text(
                    "${callState.participants.size} participant(s) • MatrixRTC",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFFCCCCCC)
                )
                Spacer(Modifier.height(16.dp))
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(140.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(callState.participants.distinctBy { it.userId }, key = { it.userId }) { p ->
                        Surface(
                            color = Color(0xFF1E1E1E),
                            shape = RoundedCornerShape(16.dp),
                            border = if (p.speaking) BorderStroke(2.dp, Color(0xFF2EC27E)) else null
                        ) {
                            Column(
                                Modifier.padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Avatar(p.displayName, 64, show = "available")
                                Spacer(Modifier.height(8.dp))
                                Text(p.displayName, color = Color.White, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                                if (p.audioMuted) {
                                    Spacer(Modifier.height(4.dp))
                                    Icon(Icons.Filled.MicOff, "Muted", tint = Color(0xFFFFAAAA), modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
        } else if (callState.video && callState.remoteVideo != null && callState.phase == "ACTIVE" && (xmppCall != null || matrixCall != null)) {
            AndroidView(
                factory = { ctx ->
                    SurfaceViewRenderer(ctx).also {
                        xmppCall?.attachRemote(it) ?: matrixCall?.attachRemote(it)
                    }
                },
                onRelease = { runCatching { it.release() } },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) {
                Avatar(callState.peerName, 110, show = "available")
                Spacer(Modifier.height(16.dp))
                Text(callState.peerName, style = MaterialTheme.typography.headlineSmall, color = Color.White)
                Spacer(Modifier.height(6.dp))
                Text(when (callState.phase) {
                    "INCOMING" -> if (callState.video) "Incoming video call" else "Incoming audio call"
                    "OUTGOING", "RINGING" -> "Calling…"
                    "CONNECTING" -> "Connecting…"
                    "ACTIVE" -> "Connected"
                    else -> callState.phase.lowercase().replaceFirstChar { it.uppercase() }
                }, color = Color(0xFFCCCCCC))
                if (callState.error.isNotBlank()) {
                    Spacer(Modifier.height(8.dp)); Text(callState.error, color = Color(0xFFFFAAAA))
                }
            }
        }
        if (callState.video && callState.phase == "ACTIVE" && (xmppCall != null || matrixCall != null)) {
            AndroidView(
                factory = { ctx ->
                    SurfaceViewRenderer(ctx).also {
                        xmppCall?.attachLocal(it) ?: matrixCall?.attachLocal(it)
                    }
                },
                onRelease = { runCatching { it.release() } },
                modifier = Modifier.align(Alignment.TopEnd).padding(16.dp).size(110.dp, 150.dp)
                    .clip(RoundedCornerShape(12.dp))
            )
        }
        Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 40.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            if (callState.phase == "INCOMING") {
                CallButton(Icons.Filled.CallEnd, "Decline", Color(0xFFE01B24)) { doReject() }
                CallButton(Icons.Filled.Call, "Answer", Color(0xFF2EC27E)) { answerCall() }
            } else {
                CallButton(if (callState.muted) Icons.Filled.MicOff else Icons.Filled.Mic, "Mute", Color(0xFF444444)) { doToggleMute() }
                if (callState.video && (xmppCall != null || matrixCall != null)) {
                    CallButton(Icons.Filled.Videocam, "Camera", Color(0xFF444444)) {
                        xmppCall?.toggleVideo() ?: matrixCall?.toggleVideo()
                    }
                }
                CallButton(if (callState.speaker) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff, "Speaker", Color(0xFF444444)) { doToggleSpeaker() }
                CallButton(Icons.Filled.CallEnd, "Hang up", Color(0xFFE01B24)) { doHangup() }
            }
        }
    }
}

@Composable
private fun CallButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, color: Color, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledIconButton(onClick = onClick, modifier = Modifier.size(58.dp), shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = color, contentColor = Color.White)) {
            Icon(icon, label)
        }
        Spacer(Modifier.height(4.dp))
        Text(label, color = Color.White, style = MaterialTheme.typography.labelSmall)
    }
}
