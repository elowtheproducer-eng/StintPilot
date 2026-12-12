package com.stintpilot.stream

import android.content.Context
import com.stintpilot.latency.NetTuner
import com.stintpilot.settings.DriftSettings
import com.stintpilot.util.Diag
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages libwebrtc PeerConnection lifecycle, SDP/ICE signaling, Xbox DataChannels
 * (`chat`, `controlV1`, `input`, `messageV1`), 1 Hz RTT/ICE-port/video_kbps stats polling,
 * keepalive, and Section 8C media diet ladder (level 0 off, level 1 diet, level 2 full).
 */
class PeerManager(
    private val context: Context,
    private val consoleId: String = "",
    private val onInputChannelReady: (DataChannel) -> Unit = {},
    private val onStatusChanged: (String) -> Unit = {},
    private val onError: (String) -> Unit = {},
    private val onHandshakeCompleted: () -> Unit = {},
    private val onRttUpdated: (Float) -> Unit = {},
    private val onInputMessage: (ByteArray) -> Unit = {},
    private val onMediaLevelChanged: (Int) -> Unit = {},
    private val onVideoKbpsUpdated: (Int) -> Unit = {},
    private val onInputOpen: () -> Unit = {},
    private val isDrivingProvider: () -> Boolean = { false }
) {
    companion object {
        private val webrtcInitialized = AtomicBoolean(false)
    }

    private val lifecycleLock = Any()
    private var eglBase: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var prewarmedDietDecoder: Boolean? = null
    private var peerConnection: PeerConnection? = null
    var controlChannel: ControlChannel? = null
        private set
    var inputChannel: DataChannel? = null
        private set
    private var messageChannel: DataChannel? = null
    private var chatChannel: DataChannel? = null

    private var statsTimer: ScheduledExecutorService? = null
    private val started = AtomicBoolean(false)
    private val remoteDescSet = AtomicBoolean(false)
    private val initialIceSent = AtomicBoolean(false)
    private var iceGatheringLatch = CountDownLatch(1)
    private val gatheredIce = CopyOnWriteArrayList<IceCandidate>()
    private var sentIceCount = 0
    private var activeSource: StreamSource? = null
    private var activeKeepaliveSec: Int = 12
    private val noOpSink = VideoSink { _ -> }

    private var levelController = MediaLevelController(
        initialLevel = if (DriftSettings.mediaDiet) DriftSettings.getConsoleMediaLevel(consoleId) else 2,
        mediaDiet = DriftSettings.mediaDiet
    )
    private var lastVideoBytes: Long = -1L
    private var lastVideoBytesMs: Long = 0L
    private var remoteAudioTrack: AudioTrack? = null
    @Volatile private var streamAudioMuted: Boolean = false

    fun setStreamAudioMuted(muted: Boolean) {
        streamAudioMuted = muted
        val track = remoteAudioTrack ?: return
        val effectiveMute = muted || levelController.activeLevel <= 1
        runCatching {
            track.setVolume(if (effectiveMute) 0.0 else 1.0)
            track.setEnabled(!effectiveMute)
        }
    }

    val activeMediaLevel: Int
        get() = levelController.activeLevel

    fun prewarm(useDietDecoder: Boolean = DriftSettings.mediaDiet) = synchronized(lifecycleLock) {
        if (factory != null && prewarmedDietDecoder == useDietDecoder) return
        if (factory != null) {
            runCatching { peerConnection?.close() }
            runCatching { peerConnection?.dispose() }
            peerConnection = null
            runCatching { factory?.dispose() }
            factory = null
        }
        val appCtx = context.applicationContext
        if (webrtcInitialized.compareAndSet(false, true)) {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(appCtx)
                    .setFieldTrials(SignalingClient.buildFieldTrials(0))
                    .createInitializationOptions()
            )
        }
        val egl = eglBase ?: EglBase.create().also { eglBase = it }
        val adm = AudioSetup.createAudioDeviceModule(appCtx)
        if (useDietDecoder || streamAudioMuted) {
            runCatching { adm.setSpeakerMute(true) }
        }
        val decoderFactory = if (useDietDecoder) {
            NullVideoDecoderFactory(egl.eglBaseContext)
        } else {
            DefaultVideoDecoderFactory(egl.eglBaseContext)
        }
        factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(adm)
            .setVideoDecoderFactory(decoderFactory)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .createPeerConnectionFactory()
        adm.release()
        prewarmedDietDecoder = useDietDecoder
        Diag.log("PeerManager: PeerConnectionFactory pre-warmed (dietDecoder=$useDietDecoder)")
    }

    fun start(source: StreamSource, keepaliveSec: Int = 12) = synchronized(lifecycleLock) {
        if (!started.compareAndSet(false, true)) return
        val initialLevel = if (!DriftSettings.mediaDiet) 2 else DriftSettings.getConsoleMediaLevel(consoleId)
        levelController = MediaLevelController(initialLevel, DriftSettings.mediaDiet)
        activeKeepaliveSec = keepaliveSec
        startInternal(source, keepaliveSec)
    }

    /** Drops one media level (e.g. 0 -> 1) on user tap and reconnects without altering auto-fallback. */
    fun restartWithMediaLevel(newLevel: Int) = synchronized(lifecycleLock) {
        val source = activeSource ?: return
        val clamped = newLevel.coerceIn(0, 2)
        if (consoleId.isNotBlank() && DriftSettings.mediaDiet) {
            DriftSettings.setConsoleMediaLevel(consoleId, clamped)
        }
        levelController = MediaLevelController(clamped, DriftSettings.mediaDiet)
        stopInternal(stopRemoteSession = false)
        if (started.compareAndSet(false, true)) {
            startInternal(source, activeKeepaliveSec)
        }
    }

    private fun startInternal(source: StreamSource, keepaliveSec: Int) {
        activeSource = source
        remoteDescSet.set(false)
        initialIceSent.set(false)
        iceGatheringLatch = CountDownLatch(1)
        gatheredIce.clear()
        sentIceCount = 0
        lastVideoBytes = -1L
        lastVideoBytesMs = 0L

        val level = levelController.activeLevel
        val mediaDiet = DriftSettings.mediaDiet
        val useDiet = mediaDiet && level < 2
        onMediaLevelChanged(level)
        onStatusChanged("Initializing WebRTC (media L$level)...")
        prewarm(useDietDecoder = useDiet)
        val f = factory ?: error("PeerConnectionFactory failed")

        val offerConstraints = MediaConstraints()
        val rtcConfig = PeerConnection.RTCConfiguration(
            listOf(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer())
        ).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
        }
        NetTuner.configureWebRtcDscp(rtcConfig, offerConstraints)

        val pc = f.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onSignalingChange(newState: PeerConnection.SignalingState?) {}

            override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
                when (newState) {
                    PeerConnection.IceConnectionState.CHECKING -> onStatusChanged("Connecting ICE...")
                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED -> {
                        onStatusChanged("Connected")
                        NetTuner.reapplyLive()
                    }
                    PeerConnection.IceConnectionState.FAILED -> onError("WebRTC ICE connection failed (check Wi-Fi/NAT)")
                    PeerConnection.IceConnectionState.DISCONNECTED -> onStatusChanged("ICE disconnected, recovering...")
                    else -> Unit
                }
            }

            override fun onIceConnectionReceivingChange(receiving: Boolean) {}

            override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {
                if (newState == PeerConnection.IceGatheringState.COMPLETE) {
                    iceGatheringLatch.countDown()
                    if (initialIceSent.get() && remoteDescSet.get() && sentIceCount < gatheredIce.size) {
                        sendPendingIceCandidates(source, peerConnection)
                    }
                }
            }

            override fun onIceCandidate(candidate: IceCandidate?) {
                if (candidate == null) {
                    iceGatheringLatch.countDown()
                    return
                }
                gatheredIce.add(candidate)
                if (initialIceSent.get() && remoteDescSet.get()) {
                    sendPendingIceCandidates(source, peerConnection)
                }
            }

            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {}
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(dc: DataChannel?) {}
            override fun onRenegotiationNeeded() {}

            override fun onAddTrack(receiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) {
                val track = receiver?.track() ?: return
                if (track is AudioTrack) {
                    remoteAudioTrack = track
                    if (levelController.activeLevel <= 1 || streamAudioMuted) {
                        runCatching {
                            track.setVolume(0.0)
                            track.setEnabled(false)
                        }
                    } else {
                        runCatching {
                            track.setVolume(1.0)
                            track.setEnabled(true)
                        }
                    }
                } else {
                    track.setEnabled(true)
                    if (track is VideoTrack) {
                        runCatching { track.addSink(noOpSink) }
                    }
                }
            }
        }) ?: error("createPeerConnection returned null")

        peerConnection = pc

        val transceiverDir = if (level == 0) {
            RtpTransceiver.RtpTransceiverDirection.INACTIVE
        } else {
            RtpTransceiver.RtpTransceiverDirection.RECV_ONLY
        }
        pc.addTransceiver(
            MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO,
            RtpTransceiver.RtpTransceiverInit(transceiverDir)
        )
        pc.addTransceiver(
            MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
            RtpTransceiver.RtpTransceiverInit(transceiverDir)
        )

        val chatDc = pc.createDataChannel("chat", DataChannel.Init().apply {
            ordered = true
            protocol = "chatV1"
        })
        chatChannel = chatDc

        val ctrlDc = pc.createDataChannel("control", DataChannel.Init().apply {
            ordered = true
            protocol = "controlV1"
        })
        controlChannel = ControlChannel(ctrlDc)

        val inDc = pc.createDataChannel("input", DataChannel.Init().apply {
            ordered = true
            protocol = "1.0"
        })
        inputChannel = inDc
        // Console -> client reports on the input channel (rumble / vibration)
        inDc.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                if (inDc.state() == DataChannel.State.OPEN) {
                    levelController.markInputOpen()
                    if (DriftSettings.mediaDiet && consoleId.isNotBlank()) {
                        DriftSettings.setConsoleMediaLevel(consoleId, levelController.activeLevel)
                    }
                    onInputOpen()
                }
            }
            override fun onMessage(buffer: DataChannel.Buffer) {
                runCatching {
                    val dup = buffer.data.duplicate()
                    val bytes = ByteArray(dup.remaining())
                    dup.get(bytes)
                    onInputMessage(bytes)
                }
            }
        })
        onInputChannelReady(inDc)

        val msgDc = pc.createDataChannel("message", DataChannel.Init().apply {
            ordered = true
            protocol = "messageV1"
        })
        msgDc.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                if (msgDc.state() == DataChannel.State.OPEN) {
                    val handshake = JSONObject().apply {
                        put("type", "Handshake")
                        put("version", "messageV1")
                        put("id", UUID.randomUUID().toString())
                        put("cv", "")
                    }.toString()
                    sendChannelText(msgDc, handshake)
                }
            }

            override fun onMessage(buffer: DataChannel.Buffer) {
                runCatching {
                    val dup = buffer.data.duplicate()
                    val bytes = ByteArray(dup.remaining())
                    dup.get(bytes)
                    val obj = JSONObject(String(bytes, Charsets.UTF_8))
                    when (obj.optString("type")) {
                        "HandshakeAck" -> {
                            controlChannel?.sendAuthorization()
                            controlChannel?.sendGamepadChanged(0, true)
                            sendMessageConfig(msgDc)
                            onHandshakeCompleted()
                        }
                        "TransactionStart", "Message" -> {
                            val id = obj.optString("id")
                            val target = obj.optString("target")
                            val content = obj.optString("content")
                            if (content.contains("WarningForBeingIdle", ignoreCase = true) ||
                                target.contains("serverInitiatedDisconnect", ignoreCase = true)
                            ) {
                                controlChannel?.sendGamepadChanged(0, true)
                            }
                            if (id.isNotBlank() && obj.optString("type") == "TransactionStart") {
                                val reply = JSONObject().apply {
                                    put("type", "TransactionComplete")
                                    put("id", id)
                                    put("content", "{\"Result\":0}")
                                    put("cv", "")
                                }.toString()
                                sendChannelText(msgDc, reply)
                            }
                        }
                    }
                }
            }
        })
        messageChannel = msgDc

        onStatusChanged("Creating WebRTC offer...")
        pc.createOffer(object : SdpObserverAdapter("createOffer", onError) {
            override fun onCreateSuccess(sdp: SessionDescription) {
                val capMbps = if (useDiet) DriftSettings.videoBitrateCapMbps else 10
                val patchedCodec = SignalingClient.patchSdpForCodecAndBitrate(
                    sdp = sdp.description,
                    codecPref = 2, // H264 lightweight
                    bitrateCapMbps = capMbps,
                    stripVideoRepair = useDiet
                )
                val patched = SignalingClient.patchSdpForMedia(
                    sdp = patchedCodec,
                    mediaLevel = level,
                    mediaDiet = mediaDiet
                )
                val localSdp = SessionDescription(sdp.type, patched)
                pc.setLocalDescription(object : SdpObserverAdapter("setLocalSdp", onError) {
                    override fun onSetSuccess() {
                        Thread {
                            runCatching {
                                onStatusChanged("Exchanging SDP with Xbox...")
                                val answerPayload = source.sendSdpOffer(patched)
                                val ansJson = JSONObject(answerPayload)
                                val answerSdp = ansJson.getString("sdp")
                                pc.setRemoteDescription(
                                    object : SdpObserverAdapter("setRemoteSdp", onError) {
                                        override fun onSetSuccess() {
                                            remoteDescSet.set(true)
                                            exchangeIce(pc, source)
                                        }
                                    },
                                    SessionDescription(SessionDescription.Type.ANSWER, answerSdp)
                                )
                            }.onFailure {
                                val msg = "Signaling SDP failed: ${it.message ?: "unknown"}"
                                Diag.log(msg)
                                onError(msg)
                            }
                        }.start()
                    }
                }, localSdp)
            }
        }, offerConstraints)

        startStatsAndKeepalive(pc, source, keepaliveSec)
    }

    private fun exchangeIce(pc: PeerConnection, source: StreamSource) {
        Thread {
            runCatching {
                onStatusChanged("Gathering ICE candidates...")
                iceGatheringLatch.await(1500L, TimeUnit.MILLISECONDS)
                if (!started.get()) return@Thread
                initialIceSent.set(true)
                sendPendingIceCandidates(source, pc)
            }.onFailure {
                val msg = "ICE exchange error: ${it.message ?: "unknown"}"
                Diag.log(msg)
                onError(msg)
            }
        }.start()
    }

    @Synchronized
    private fun sendPendingIceCandidates(source: StreamSource, pc: PeerConnection?) {
        if (!started.get() || pc == null) return
        val total = gatheredIce.size
        if (total <= sentIceCount && sentIceCount > 0) return

        val arr = JSONArray()
        for (i in sentIceCount until total) {
            val c = gatheredIce[i]
            arr.put(JSONObject().apply {
                put("candidate", c.sdp)
                put("sdpMid", c.sdpMid)
                put("sdpMLineIndex", c.sdpMLineIndex)
            })
        }
        sentIceCount = total
        val remoteJson = source.sendIceCandidates(arr.toString())
        val remoteArr = parseRemoteIceArray(remoteJson)
        for (i in 0 until remoteArr.length()) {
            val obj = remoteArr.optJSONObject(i) ?: continue
            var cand = obj.optString("candidate").trim()
            if (cand.isBlank() || cand.contains("end-of-candidates", ignoreCase = true)) continue
            if (cand.startsWith("a=", ignoreCase = true)) cand = cand.substring(2)
            val mid = obj.optString("sdpMid", "0")
            val idx = obj.optInt("sdpMLineIndex", 0)
            pc.addIceCandidate(IceCandidate(mid, idx, cand))
        }
    }

    private fun parseRemoteIceArray(raw: String): JSONArray {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return JSONArray()
        if (trimmed.startsWith("[")) {
            return runCatching { JSONArray(trimmed) }.getOrDefault(JSONArray())
        }
        if (trimmed.startsWith("{")) {
            val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return JSONArray()
            val arr = obj.optJSONArray("candidates") ?: obj.optJSONArray("candidate")
            if (arr != null) return arr
            if (obj.has("candidate")) return JSONArray().put(obj)
        }
        return JSONArray()
    }

    private fun sendMessageConfig(dc: DataChannel) {
        val msgs = listOf(
            JSONObject().apply {
                put("type", "Message")
                put("target", "/streaming/systemUi/configuration")
                put("content", JSONObject().apply {
                    put("systemUiConfiguration", JSONObject().apply {
                        put("enableNotifications", false)
                        put("enableTitleUnattended", false)
                    })
                }.toString())
                put("cv", "")
                put("id", UUID.randomUUID().toString())
            },
            JSONObject().apply {
                put("type", "Message")
                put("target", "/streaming/properties/clientappinstallidchanged")
                put("content", JSONObject().apply {
                    put("clientAppInstallId", UUID.randomUUID().toString())
                }.toString())
                put("cv", "")
                put("id", UUID.randomUUID().toString())
            },
            JSONObject().apply {
                put("type", "Message")
                put("target", "/streaming/characteristics/orientationchanged")
                put("content", JSONObject().apply {
                    put("orientation", 0)
                }.toString())
                put("cv", "")
                put("id", UUID.randomUUID().toString())
            }
        )
        for (m in msgs) {
            sendChannelText(dc, m.toString())
        }
    }

    private fun sendChannelText(dc: DataChannel, text: String) {
        if (dc.state() != DataChannel.State.OPEN) return
        val bytes = text.toByteArray(Charsets.UTF_8)
        dc.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
    }

    private fun startStatsAndKeepalive(pc: PeerConnection, source: StreamSource, keepaliveSec: Int) {
        statsTimer?.shutdownNow()
        val exec = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "drift-rtc-stats").apply { isDaemon = true }
        }
        statsTimer = exec
        var sec = 0
        val pulse = keepaliveSec.coerceIn(5, 30)
        exec.scheduleWithFixedDelay({
            if (!started.get()) return@scheduleWithFixedDelay
            sec++
            if (isDrivingProvider()) {
                levelController.markDriven()
            } else if (sec >= 15) {
                val nextLevel = levelController.tryPreDriveTimeoutFallback(sec * 1000L)
                if (nextLevel != null) {
                    Diag.log("PeerManager: input not open within 15s, falling back to media level $nextLevel")
                    if (consoleId.isNotBlank() && DriftSettings.mediaDiet) {
                        DriftSettings.setConsoleMediaLevel(consoleId, nextLevel)
                    }
                    Thread {
                        synchronized(lifecycleLock) {
                            if (!started.get()) return@synchronized
                            stopInternal(stopRemoteSession = false)
                            if (started.compareAndSet(false, true)) {
                                startInternal(source, activeKeepaliveSec)
                            }
                        }
                    }.start()
                    return@scheduleWithFixedDelay
                }
            }
            runCatching {
                pc.getStats { report ->
                    var rttMs = 0f
                    var activeLocalPort = 0
                    var videoBytes = -1L
                    val statsMap = report.statsMap
                    var selectedPairId: String? = null
                    for ((_, s) in statsMap) {
                        if (s.type == "transport") {
                            selectedPairId = s.members["selectedCandidatePairId"] as? String
                            if (selectedPairId != null) break
                        }
                    }
                    for ((id, s) in statsMap) {
                        if (s.type == "candidate-pair") {
                            val isSelected = (selectedPairId != null && id == selectedPairId) ||
                                (s.members["selected"] as? Boolean == true) ||
                                (s.members["nominated"] as? Boolean == true && s.members["state"] == "succeeded")
                            if (isSelected) {
                                val rttSec = (s.members["currentRoundTripTime"] as? Number)?.toFloat() ?: 0f
                                if (rttSec > 0f) rttMs = rttSec * 1000f
                                val localCandId = s.members["localCandidateId"] as? String
                                if (localCandId != null) {
                                    val lc = statsMap[localCandId]
                                    val portNum = (lc?.members?.get("port") as? Number)?.toInt() ?: 0
                                    if (portNum > 0) activeLocalPort = portNum
                                }
                            }
                        } else if (s.type == "inbound-rtp") {
                            val kind = (s.members["kind"] ?: s.members["mediaType"]) as? String
                            if (kind == "video") {
                                val bytes = (s.members["bytesReceived"] as? Number)?.toLong() ?: -1L
                                if (bytes >= 0L) videoBytes = bytes
                            }
                        }
                    }
                    if (activeLocalPort > 0 && activeLocalPort != NetTuner.lastIceLocalPort) {
                        NetTuner.onIceConnectedOrUpdated(activeLocalPort)
                    }
                    if (rttMs > 0f) {
                        onRttUpdated(rttMs)
                    }
                    if (videoBytes >= 0L) {
                        val nowMs = System.currentTimeMillis()
                        if (lastVideoBytes >= 0L && nowMs > lastVideoBytesMs && videoBytes >= lastVideoBytes) {
                            val deltaBytes = videoBytes - lastVideoBytes
                            val dtMs = (nowMs - lastVideoBytesMs).coerceAtLeast(1L)
                            val kbps = ((deltaBytes * 8L) / dtMs).toInt().coerceAtLeast(0)
                            onVideoKbpsUpdated(kbps)
                        } else if (lastVideoBytes < 0L) {
                            onVideoKbpsUpdated(0)
                        }
                        lastVideoBytes = videoBytes
                        lastVideoBytesMs = nowMs
                    }
                }
            }
            if (sec % pulse == 0) {
                runCatching { source.sendKeepalive() }
            }
        }, 1L, 1L, TimeUnit.SECONDS)
    }

    fun stop() = synchronized(lifecycleLock) {
        stopInternal(stopRemoteSession = true)
    }

    private fun stopInternal(stopRemoteSession: Boolean) {
        if (!started.getAndSet(false)) return
        statsTimer?.shutdownNow()
        statsTimer = null
        if (stopRemoteSession) {
            runCatching { activeSource?.stopSession() }
            activeSource = null
        }
        runCatching { chatChannel?.close() }
        runCatching { controlChannel?.let { } }
        runCatching { inputChannel?.close() }
        runCatching { messageChannel?.close() }
        runCatching { peerConnection?.close() }
        runCatching { peerConnection?.dispose() }
        peerConnection = null
        controlChannel = null
        inputChannel = null
        messageChannel = null
        chatChannel = null
        NetTuner.reset()
    }

    fun releaseFactory() = synchronized(lifecycleLock) {
        stopInternal(stopRemoteSession = true)
        runCatching { factory?.dispose() }
        factory = null
        prewarmedDietDecoder = null
        runCatching { eglBase?.release() }
        eglBase = null
    }

    private open class SdpObserverAdapter(
        private val tag: String,
        private val onError: (String) -> Unit
    ) : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String) {
            Diag.log("$tag onCreateFailure: $error")
            onError("$tag failed: $error")
        }
        override fun onSetFailure(error: String) {
            Diag.log("$tag onSetFailure: $error")
            onError("$tag failed: $error")
        }
    }
}
