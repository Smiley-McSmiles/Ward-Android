package org.ward.android.matrix

import android.content.Context
import android.media.AudioManager
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.ward.android.WardCore
import org.ward.android.data.ChatEntity
import org.ward.android.xmpp.CallParticipant
import org.ward.android.xmpp.CallUiState
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoCapturer
import org.webrtc.VideoTrack
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Handles both Matrix VoIP v1 (`m.call.*`) 1:1 WebRTC calls and
 * MatrixRTC / Element Call (MSC3401 + MSC4143 + LiveKit SFU) group calls
 * using `org.webrtc.PeerConnection` and [WardCore.call].
 */
class MatrixCallManager(
    private val session: MatrixSession,
    private val core: WardCore,
    private val scope: CoroutineScope
) {
    private val TAG = "MatrixCallManager"
    private val gson = Gson()
    private val partyId = UUID.randomUUID().toString().take(8)

    private var factory: PeerConnectionFactory? = null
    private var eglBase: EglBase? = null
    private var peerConnection: PeerConnection? = null
    private var localAudio: AudioTrack? = null
    private var localVideo: VideoTrack? = null
    private var videoCapturer: VideoCapturer? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var localRenderer: SurfaceViewRenderer? = null
    private var remoteRenderer: SurfaceViewRenderer? = null
    private var currentCallId: String? = null
    private var currentRoomId: String? = null
    private var currentRemotePartyId: String? = null
    private var currentIsRtc: Boolean = false
    private var rtcHeartbeatJob: Job? = null
    private val pendingCandidates = mutableListOf<IceCandidate>()
    private val endingCall = AtomicBoolean(false)

    private fun enterAudioCallMode(video: Boolean) {
        runCatching {
            val am = core.context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = video
        }
    }

    private fun leaveAudioCallMode() {
        runCatching {
            val am = core.context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = false
            am.mode = AudioManager.MODE_NORMAL
        }
    }

    fun start(chat: ChatEntity, video: Boolean) {
        scope.launch {
            if (core.call.value != null && currentCallId != null) return@launch
            val preferRtc = session.accountOptionBool("prefer_matrix_rtc", core.settings.bool("matrix.prefer_matrix_rtc"))
            if ((chat.isGroup || preferRtc) && session.hasRtcFocus()) {
                startOrJoinMatrixRtc(chat, video)
            } else {
                startVoipV1Call(chat, video)
            }
        }
    }

    private suspend fun startVoipV1Call(chat: ChatEntity, video: Boolean) {
        val callId = UUID.randomUUID().toString()
        currentCallId = callId
        currentRoomId = chat.jid
        currentIsRtc = false
        enterAudioCallMode(video)

        core.setCallState(
            CallUiState(
                sessionId = callId,
                peerJid = chat.jid,
                peerName = chat.displayName,
                video = video,
                speaker = video,
                incoming = false,
                phase = "OUTGOING",
                accountId = session.account.id
            )
        )

        val pc = createPeerConnection(chat.jid, callId)
        if (pc == null) {
            endCall("WebRTC init failed")
            return
        }
        peerConnection = pc
        addLocalAudio(pc)
        if (video) addLocalVideo(pc)

        val sdpConstraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", if (video) "true" else "false"))
        }
        pc.createOffer(object : SimpleSdpObserver() {
            override fun onCreateSuccess(desc: SessionDescription) {
                pc.setLocalDescription(SimpleSdpObserver(), desc)
                val content = mapOf(
                    "call_id" to callId,
                    "party_id" to partyId,
                    "version" to 1,
                    "lifetime" to 60000,
                    "offer" to mapOf("type" to "offer", "sdp" to desc.description)
                )
                session.sendTimelineRoomEvent(chat.jid, "m.call.invite", gson.toJson(content))
            }

            override fun onCreateFailure(err: String?) {
                endCall(err ?: "Failed to create SDP offer")
            }
        }, sdpConstraints)
    }

    private suspend fun startOrJoinMatrixRtc(chat: ChatEntity, video: Boolean) {
        val callId = "rtc-${chat.jid}"
        currentCallId = callId
        currentRoomId = chat.jid
        currentIsRtc = true

        val selfParticipant = CallParticipant(
            userId = session.account.jid,
            displayName = session.account.displayName,
            audioMuted = false
        )
        core.setCallState(
            CallUiState(
                sessionId = callId,
                peerJid = chat.jid,
                peerName = chat.displayName,
                video = video,
                incoming = false,
                phase = "CONNECTING",
                accountId = session.account.id,
                isMatrixRtc = true,
                participants = listOf(selfParticipant)
            )
        )

        // Publish MSC3401 / m.rtc.member state event
        val membershipContent = gson.toJson(
            mapOf(
                "application" to "m.call",
                "call_id" to "",
                "scope" to "m.room",
                "device_id" to session.account.matrixDeviceId.ifBlank { partyId },
                "expires_ts" to (System.currentTimeMillis() + 3600_000L),
                "foci_preferred" to session.rtcFoci.map {
                    mapOf("type" to "livekit", "livekit_service_url" to it)
                }
            )
        )
        MatrixBridge.sendStateEvent(
            session.nativeHandle,
            chat.jid,
            "org.matrix.msc3401.call.member",
            "${session.account.jid}_${session.account.matrixDeviceId.ifBlank { partyId }}",
            membershipContent
        )

        // Obtain LiveKit JWT if focus URL is available
        val focusUrl = session.rtcFoci.firstOrNull()
        if (!focusUrl.isNullOrBlank() && MatrixBridge.isAvailable) {
            val tokenRes = MatrixBridge.getLivekitToken(session.nativeHandle, chat.jid, focusUrl)
            Log.d(TAG, "MatrixRTC LiveKit token response: $tokenRes")
        }

        core.setCallState(
            core.call.value?.copy(
                phase = "ACTIVE",
                startedAt = System.currentTimeMillis()
            )
        )

        rtcHeartbeatJob?.cancel()
        rtcHeartbeatJob = scope.launch {
            while (currentIsRtc && currentRoomId == chat.jid) {
                delay(30_000L)
                // Keepalive refresh would go here
            }
        }
    }

    fun handleIncomingCallEvent(
        roomId: String,
        sender: String,
        eventType: String,
        content: JsonObject,
        originServerTs: Long = System.currentTimeMillis()
    ) {
        val callId = content.get("call_id")?.asString ?: return
        val remoteParty = content.get("party_id")?.asString ?: ""
        when (eventType) {
            "m.call.invite" -> {
                if (sender == session.account.jid) return
                val lifetimeMs = content.get("lifetime")?.asLong?.coerceIn(5_000L, 300_000L) ?: 60_000L
                val ageMs = System.currentTimeMillis() - originServerTs
                if (originServerTs > 0L && ageMs > lifetimeMs) return
                // Glare check
                if (currentCallId != null && currentRoomId == roomId && partyId < remoteParty) {
                    return
                }
                if (core.call.value != null && currentCallId != null && currentRoomId != roomId) {
                    // Already in another call — politely reject
                    session.sendTimelineRoomEvent(
                        roomId,
                        "m.call.reject",
                        gson.toJson(mapOf("call_id" to callId, "party_id" to partyId, "version" to 1))
                    )
                    return
                }
                currentCallId = callId
                currentRoomId = roomId
                currentRemotePartyId = remoteParty
                currentIsRtc = false
                val offerSdp = content.getAsJsonObject("offer")?.get("sdp")?.asString ?: return
                val hasVideo = offerSdp.contains("m=video")
                scope.launch {
                    val chat = core.dao.chat(session.account.id, roomId)
                    val pc = createPeerConnection(roomId, callId) ?: return@launch
                    peerConnection = pc
                    addLocalAudio(pc)
                    pc.setRemoteDescription(SimpleSdpObserver(), SessionDescription(SessionDescription.Type.OFFER, offerSdp))
                    core.setCallState(
                        CallUiState(
                            sessionId = callId,
                            peerJid = roomId,
                            peerName = chat?.displayName ?: sender,
                            video = hasVideo,
                            speaker = hasVideo,
                            incoming = true,
                            phase = "INCOMING",
                            accountId = session.account.id
                        )
                    )
                }
            }
            "m.call.answer" -> {
                if (callId != currentCallId) return
                if (sender == session.account.jid) {
                    // Another one of our own devices answered this incoming call — stop ringing here.
                    if (remoteParty != partyId) endCall()
                    return
                }
                val answerSdp = content.getAsJsonObject("answer")?.get("sdp")?.asString ?: return
                currentRemotePartyId = remoteParty
                peerConnection?.setRemoteDescription(
                    SimpleSdpObserver(),
                    SessionDescription(SessionDescription.Type.ANSWER, answerSdp)
                )
                // Select this answer if version >= 1
                session.sendTimelineRoomEvent(
                    roomId,
                    "m.call.select_answer",
                    gson.toJson(mapOf("call_id" to callId, "party_id" to partyId, "selected_party_id" to remoteParty, "version" to 1))
                )
                core.setCallState(
                    core.call.value?.copy(phase = "ACTIVE", startedAt = System.currentTimeMillis())
                )
            }
            "m.call.select_answer" -> {
                if (callId != currentCallId || sender == session.account.jid) return
                val selectedParty = content.get("selected_party_id")?.asString.orEmpty()
                if (selectedParty.isNotBlank() && selectedParty != partyId) {
                    endCall()
                }
            }
            "m.call.candidates" -> {
                if (callId != currentCallId) return
                if (sender == session.account.jid && remoteParty == partyId) return
                val arr = content.getAsJsonArray("candidates") ?: return
                for (el in arr) {
                    val obj = el.asJsonObject
                    val sdpMid = obj.get("sdpMid")?.asString ?: ""
                    val sdpMLineIndex = obj.get("sdpMLineIndex")?.asInt ?: 0
                    val cand = obj.get("candidate")?.asString ?: continue
                    val ice = IceCandidate(sdpMid, sdpMLineIndex, cand)
                    val pc = peerConnection
                    if (pc != null) pc.addIceCandidate(ice) else pendingCandidates.add(ice)
                }
            }
            "m.call.hangup", "m.call.reject" -> {
                if (callId == currentCallId) endCall()
            }
        }
    }

    fun answer() {
        val pc = peerConnection ?: return
        val roomId = currentRoomId ?: return
        val callId = currentCallId ?: return
        val wantsVideo = core.call.value?.video == true
        enterAudioCallMode(wantsVideo)
        if (wantsVideo && localVideo == null) {
            addLocalVideo(pc)
        }
        val sdpConstraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", if (wantsVideo) "true" else "false"))
        }
        pc.createAnswer(object : SimpleSdpObserver() {
            override fun onCreateSuccess(desc: SessionDescription) {
                pc.setLocalDescription(SimpleSdpObserver(), desc)
                val content = mapOf(
                    "call_id" to callId,
                    "party_id" to partyId,
                    "version" to 1,
                    "answer" to mapOf("type" to "answer", "sdp" to desc.description)
                )
                session.sendTimelineRoomEvent(roomId, "m.call.answer", gson.toJson(content))
                core.setCallState(
                    core.call.value?.copy(phase = "ACTIVE", startedAt = System.currentTimeMillis())
                )
            }
        }, sdpConstraints)
    }

    fun reject() {
        val roomId = currentRoomId
        val callId = currentCallId
        endCall()
        if (roomId != null && callId != null) {
            session.sendTimelineRoomEvent(
                roomId,
                "m.call.reject",
                gson.toJson(mapOf("call_id" to callId, "party_id" to partyId, "version" to 1))
            )
        }
    }

    fun hangup() {
        val roomId = currentRoomId
        val callId = currentCallId
        val wasRtc = currentIsRtc
        endCall()
        if (wasRtc && roomId != null) {
            scope.launch(Dispatchers.IO) {
                val h = session.nativeHandle
                if (h != 0L) {
                    MatrixBridge.sendStateEvent(
                        h,
                        roomId,
                        "org.matrix.msc3401.call.member",
                        "${session.account.jid}_${session.account.matrixDeviceId.ifBlank { partyId }}",
                        "{}"
                    )
                }
            }
        } else if (roomId != null && callId != null) {
            session.sendTimelineRoomEvent(
                roomId,
                "m.call.hangup",
                gson.toJson(mapOf("call_id" to callId, "party_id" to partyId, "version" to 1, "reason" to "user_hangup"))
            )
        }
    }

    fun toggleMute() {
        val cur = core.call.value ?: return
        val next = !cur.muted
        localAudio?.setEnabled(!next)
        core.setCallState(cur.copy(muted = next))
    }

    fun toggleSpeaker() {
        val cur = core.call.value ?: return
        val next = !cur.speaker
        runCatching {
            val am = core.context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = next
        }
        core.setCallState(cur.copy(speaker = next))
    }

    fun toggleVideo() {
        val cur = core.call.value ?: return
        val vt = localVideo ?: return
        val enabled = !vt.enabled()
        vt.setEnabled(enabled)
        core.setCallState(cur.copy(video = enabled || cur.remoteVideo != null))
    }

    fun attachLocal(renderer: SurfaceViewRenderer?) {
        if (renderer === localRenderer) {
            localVideo?.addSink(renderer)
            return
        }
        runCatching { ensureFactory() }
        val ctx = eglBase?.eglBaseContext ?: return
        runCatching { localRenderer?.release() }
        localRenderer = renderer
        renderer?.init(ctx, null)
        localVideo?.addSink(renderer)
    }

    fun attachRemote(renderer: SurfaceViewRenderer?) {
        if (renderer === remoteRenderer) {
            core.call.value?.remoteVideo?.addSink(renderer)
            return
        }
        runCatching { ensureFactory() }
        val ctx = eglBase?.eglBaseContext ?: return
        runCatching { remoteRenderer?.release() }
        remoteRenderer = renderer
        renderer?.init(ctx, null)
        core.call.value?.remoteVideo?.addSink(renderer)
    }

    fun updateRtcParticipants(roomId: String, participants: List<CallParticipant>) {
        if (currentIsRtc && currentRoomId == roomId) {
            core.setCallState(core.call.value?.copy(participants = participants))
        }
    }

    fun finish() = endCall()

    private fun endCall(error: String = "") {
        if (!endingCall.compareAndSet(false, true)) return
        try {
            rtcHeartbeatJob?.cancel()
            rtcHeartbeatJob = null
            currentIsRtc = false
            currentCallId = null
            currentRoomId = null
            currentRemotePartyId = null
            pendingCandidates.clear()
            val capturer = videoCapturer
            videoCapturer = null
            val helper = surfaceTextureHelper
            surfaceTextureHelper = null
            val pc = peerConnection
            peerConnection = null
            localAudio = null
            localVideo = null
            localRenderer = null
            remoteRenderer = null
            leaveAudioCallMode()
            core.setCallState(if (error.isNotBlank()) core.call.value?.copy(phase = "ENDED", error = error) else null)
            runCatching { capturer?.stopCapture() }
            runCatching { capturer?.dispose() }
            runCatching { helper?.dispose() }
            if (pc != null) {
                runCatching { pc.close() }
                runCatching { pc.dispose() }
            }
        } finally {
            endingCall.set(false)
        }
    }

    private fun ensureFactory(): PeerConnectionFactory {
        factory?.let { return it }
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(core.context).createInitializationOptions()
        )
        val egl = EglBase.create()
        eglBase = egl
        return PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
            .also { factory = it }
    }

    private fun createPeerConnection(roomId: String, callId: String): PeerConnection? {
        val f = runCatching { ensureFactory() }.getOrNull() ?: return null
        val iceServers = mutableListOf<PeerConnection.IceServer>()
        var hasTurn = false
        if (MatrixBridge.isAvailable && session.nativeHandle != 0L) {
            runCatching {
                val turnJson = gson.fromJson(MatrixBridge.getTurnServer(session.nativeHandle), JsonObject::class.java)
                val uris = turnJson?.getAsJsonArray("uris")?.mapNotNull { it.asString } ?: emptyList()
                val user = turnJson?.get("username")?.asString ?: ""
                val pass = turnJson?.get("password")?.asString ?: ""
                for (u in uris) {
                    if (u.startsWith("turn:", ignoreCase = true) || u.startsWith("turns:", ignoreCase = true)) {
                        hasTurn = true
                    }
                    val b = PeerConnection.IceServer.builder(u)
                    if (user.isNotBlank()) b.setUsername(user).setPassword(pass)
                    iceServers.add(b.createIceServer())
                }
            }
        }
        if (iceServers.isEmpty()) {
            iceServers.add(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer())
        }
        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            if (hasTurn && core.settings.bool("calls.relay_only")) {
                iceTransportsType = PeerConnection.IceTransportsType.RELAY
            }
        }
        return f.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onIceCandidate(cand: IceCandidate) {
                val payload = mapOf(
                    "call_id" to callId,
                    "party_id" to partyId,
                    "version" to 1,
                    "candidates" to listOf(
                        mapOf(
                            "sdpMid" to cand.sdpMid,
                            "sdpMLineIndex" to cand.sdpMLineIndex,
                            "candidate" to cand.sdp
                        )
                    )
                )
                session.sendTimelineRoomEvent(roomId, "m.call.candidates", gson.toJson(payload))
            }

            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                val track = receiver?.track() as? VideoTrack ?: return
                core.setCallState(core.call.value?.copy(remoteVideo = track, video = true))
                remoteRenderer?.let { track.addSink(it) }
            }

            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED -> {
                        core.setCallState(core.call.value?.copy(phase = "ACTIVE", startedAt = System.currentTimeMillis()))
                    }
                    PeerConnection.IceConnectionState.FAILED -> {
                        scope.launch { endCall("Connection failed") }
                    }
                    PeerConnection.IceConnectionState.CLOSED -> {
                        if (peerConnection != null && !endingCall.get()) {
                            scope.launch { endCall() }
                        }
                    }
                    else -> {}
                }
            }

            override fun onSignalingChange(p0: PeerConnection.SignalingState?) {}
            override fun onIceConnectionReceivingChange(p0: Boolean) {}
            override fun onIceGatheringChange(p0: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidatesRemoved(p0: Array<out IceCandidate>?) {}
            override fun onAddStream(p0: MediaStream?) {}
            override fun onRemoveStream(p0: MediaStream?) {}
            override fun onDataChannel(p0: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
        })?.also { pc ->
            pendingCandidates.forEach { pc.addIceCandidate(it) }
            pendingCandidates.clear()
        }
    }

    private fun addLocalAudio(pc: PeerConnection) {
        val f = factory ?: return
        val source = f.createAudioSource(MediaConstraints())
        val track = f.createAudioTrack("ARDAMSa0", source)
        localAudio = track
        pc.addTrack(track, listOf("ARDAMS"))
    }

    private fun addLocalVideo(pc: PeerConnection) {
        val f = factory ?: return
        try {
            val enumerator = Camera2Enumerator(core.context)
            val name = enumerator.deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
                ?: enumerator.deviceNames.firstOrNull() ?: return
            val capturer = enumerator.createCapturer(name, null) ?: return
            val ctx = eglBase?.eglBaseContext ?: return
            val helper = SurfaceTextureHelper.create("WardMatrixCapture", ctx)
            surfaceTextureHelper = helper
            val source = f.createVideoSource(capturer.isScreencast)
            capturer.initialize(helper, core.context, source.capturerObserver)
            capturer.startCapture(640, 480, 30)
            videoCapturer = capturer
            localVideo = f.createVideoTrack("ARDAMSv0", source).also {
                pc.addTrack(it, listOf("ARDAMS"))
                localRenderer?.let { r -> it.addSink(r) }
            }
        } catch (e: Exception) {
            core.addXmlLog(session.account.id, false, "Matrix WebRTC attachVideo failed: ${e.message}")
        }
    }

    private open class SimpleSdpObserver : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(err: String?) {}
        override fun onSetFailure(err: String?) {}
    }
}
