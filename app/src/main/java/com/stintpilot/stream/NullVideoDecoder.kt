package com.stintpilot.stream

import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.EglBase
import org.webrtc.EncodedImage
import org.webrtc.JavaI420Buffer
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoDecoder
import org.webrtc.VideoDecoderFactory
import org.webrtc.VideoFrame
import java.nio.ByteBuffer

/**
 * Pure JVM logic for [NullVideoDecoder]: holds a single preallocated tiny black I420 frame
 * (16x16) and tracks decode calls without any Android or WebRTC dependencies.
 */
class NullFrameLogic {
    companion object {
        const val WIDTH = 16
        const val HEIGHT = 16
        const val CHROMA_WIDTH = 8
        const val CHROMA_HEIGHT = 8
    }

    val yPlane: ByteBuffer = ByteBuffer.allocateDirect(WIDTH * HEIGHT).apply {
        for (i in 0 until WIDTH * HEIGHT) put(i, 16.toByte())
    }
    val uPlane: ByteBuffer = ByteBuffer.allocateDirect(CHROMA_WIDTH * CHROMA_HEIGHT).apply {
        for (i in 0 until CHROMA_WIDTH * CHROMA_HEIGHT) put(i, 0x80.toByte())
    }
    val vPlane: ByteBuffer = ByteBuffer.allocateDirect(CHROMA_WIDTH * CHROMA_HEIGHT).apply {
        for (i in 0 until CHROMA_WIDTH * CHROMA_HEIGHT) put(i, 0x80.toByte())
    }

    var initialized: Boolean = false
        private set
    var released: Boolean = false
        private set
    var decodedCount: Long = 0L
        private set
    var lastTimestampNs: Long = 0L
        private set

    fun onInit() {
        initialized = true
        released = false
    }

    fun onDecode(timestampNs: Long): Long {
        decodedCount++
        lastTimestampNs = timestampNs
        return timestampNs
    }

    fun onRelease() {
        released = true
    }
}

/**
 * No-op [VideoDecoder] for Section 8C media diet (Decision 3d).
 * Hands the WebRTC receive pipeline a preallocated 16x16 black I420 frame with the incoming
 * timestamp so the pipeline stays healthy and never requests keyframes, while skipping hardware decode.
 */
class NullVideoDecoder(
    private val logic: NullFrameLogic = NullFrameLogic()
) : VideoDecoder {
    companion object {
        private val NOOP_RELEASE = Runnable {}
    }

    @Volatile
    private var callback: VideoDecoder.Callback? = null

    override fun initDecode(settings: VideoDecoder.Settings, callback: VideoDecoder.Callback): VideoCodecStatus {
        this.callback = callback
        logic.onInit()
        return VideoCodecStatus.OK
    }

    override fun decode(frame: EncodedImage, info: VideoDecoder.DecodeInfo): VideoCodecStatus {
        if (logic.released) return VideoCodecStatus.OK
        val ts = logic.onDecode(frame.captureTimeNs)
        val cb = callback ?: return VideoCodecStatus.OK
        val buf = JavaI420Buffer.wrap(
            NullFrameLogic.WIDTH,
            NullFrameLogic.HEIGHT,
            logic.yPlane.duplicate(),
            NullFrameLogic.WIDTH,
            logic.uPlane.duplicate(),
            NullFrameLogic.CHROMA_WIDTH,
            logic.vPlane.duplicate(),
            NullFrameLogic.CHROMA_WIDTH,
            NOOP_RELEASE
        )
        val outFrame = VideoFrame(buf, 0, ts)
        cb.onDecodedFrame(outFrame, null, null)
        outFrame.release()
        return VideoCodecStatus.OK
    }

    override fun release(): VideoCodecStatus {
        callback = null
        logic.onRelease()
        return VideoCodecStatus.OK
    }

    override fun getImplementationName(): String = "NullVideoDecoder"
}

/**
 * Wraps [DefaultVideoDecoderFactory] so [getSupportedCodecs] stays identical in the SDP offer
 * while [createDecoder] returns [NullVideoDecoder].
 */
class NullVideoDecoderFactory(eglContext: EglBase.Context?) : VideoDecoderFactory {
    private val delegate = DefaultVideoDecoderFactory(eglContext)

    override fun getSupportedCodecs(): Array<VideoCodecInfo> = delegate.supportedCodecs

    override fun createDecoder(codecInfo: VideoCodecInfo): VideoDecoder = NullVideoDecoder()
}
