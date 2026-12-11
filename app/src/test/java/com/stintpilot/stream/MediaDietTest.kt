package com.stintpilot.stream

import com.stintpilot.settings.ResolutionTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaDietTest {

    private val sampleSdp = listOf(
        "v=0",
        "o=- 1 1 IN IP4 127.0.0.1",
        "s=-",
        "t=0 0",
        "m=audio 9 UDP/TLS/RTP/SAVPF 111",
        "a=rtpmap:111 opus/48000/2",
        "a=rtcp-fb:111 nack",
        "a=fmtp:111 minptime=10;useinbandfec=1",
        "a=sendrecv",
        "m=video 9 UDP/TLS/RTP/SAVPF 96 98",
        "b=AS:10000",
        "a=rtpmap:96 H264/90000",
        "a=rtpmap:98 H265/90000",
        "a=rtcp-fb:96 nack",
        "a=rtcp-fb:96 nack pli",
        "a=rtcp-fb:96 ccm fir",
        "a=rtcp-fb:96 transport-cc",
        "a=rtcp-fb:96 goog-remb",
        "a=recvonly",
        "m=application 9 UDP/DTLS/SCTP webrtc-datachannel",
        "a=sctp-port:5000"
    ).joinToString("\r\n")

    @Test
    fun patchSdpLowersBitrateCapReplacesExistingBAsAndStripsVideoRepairOnly() {
        val patched = SignalingClient.patchSdpForCodecAndBitrate(
            sdp = sampleSdp,
            codecPref = 2,
            bitrateCapMbps = 2,
            stripVideoRepair = true
        )
        assertTrue(patched.contains("b=AS:2000"))
        assertFalse(patched.contains("b=AS:10000"))
        assertTrue(patched.contains("m=video 9 UDP/TLS/RTP/SAVPF 96 98"))
        assertFalse(patched.contains("a=rtcp-fb:96 nack\r\n"))
        assertFalse(patched.contains("a=rtcp-fb:96 nack pli"))
        assertFalse(patched.contains("a=rtcp-fb:96 ccm fir"))
        assertTrue(patched.contains("a=rtcp-fb:96 transport-cc"))
        assertTrue(patched.contains("a=rtcp-fb:96 goog-remb"))
        // Audio untouched by patchSdpForCodecAndBitrate
        assertTrue(patched.contains("a=rtcp-fb:111 nack"))
        assertTrue(patched.contains("a=fmtp:111 minptime=10;useinbandfec=1"))
    }

    @Test
    fun patchSdpWithoutVideoSectionDoesNotCorrupt() {
        val audioOnly = listOf(
            "v=0",
            "m=audio 9 UDP/TLS/RTP/SAVPF 111",
            "a=rtpmap:111 opus/48000/2",
            "a=rtcp-fb:111 nack"
        ).joinToString("\r\n")
        assertEquals(audioOnly, SignalingClient.patchSdpForCodecAndBitrate(audioOnly, codecPref = 2, bitrateCapMbps = 2, stripVideoRepair = true))
    }

    @Test
    fun patchSdpForMediaLevel1SetsOpusMinimumAndStripsAudioNack() {
        val patched = SignalingClient.patchSdpForMedia(sampleSdp, mediaLevel = 1, mediaDiet = true)
        assertFalse(patched.contains("a=rtcp-fb:111 nack"))
        assertTrue(patched.contains("maxaveragebitrate=6000;stereo=0;sprop-stereo=0;useinbandfec=0;usedtx=1"))
        assertFalse(patched.contains("a=rtcp-fb:96 nack pli"))
        assertTrue(patched.contains("a=rtcp-fb:96 transport-cc"))
        assertTrue(patched.contains("m=application 9 UDP/DTLS/SCTP webrtc-datachannel"))
    }

    @Test
    fun patchSdpForMediaLevel0SetsAudioAndVideoInactiveLeavingDataChannelUntouched() {
        val patched = SignalingClient.patchSdpForMedia(sampleSdp, mediaLevel = 0, mediaDiet = true)
        val sections = patched.split("m=")
        val audioSec = sections.first { it.startsWith("audio ") }
        val videoSec = sections.first { it.startsWith("video ") }
        val appSec = sections.first { it.startsWith("application ") }

        assertTrue(audioSec.contains("a=inactive"))
        assertFalse(audioSec.contains("a=sendrecv"))
        assertTrue(videoSec.contains("a=inactive"))
        assertFalse(videoSec.contains("a=recvonly"))
        assertFalse(appSec.contains("a=inactive"))
        assertTrue(appSec.contains("a=sctp-port:5000"))
    }

    @Test
    fun streamSessionLadderIsAlways720pWhenMediaDietOn() {
        assertEquals(
            listOf(ResolutionTier.P720),
            StreamSession.buildLadder(ResolutionTier.P1080_HQ_1440, mediaDiet = true)
        )
        assertEquals(
            listOf(ResolutionTier.P1080_HQ_1440, ResolutionTier.P1080, ResolutionTier.P720),
            StreamSession.buildLadder(ResolutionTier.P1080_HQ_1440, mediaDiet = false)
        )
    }

    @Test
    fun mediaLevelFallbackHappensOnceBeforeDrivingAndNeverAfter() {
        val ctrl = MediaLevelController(initialLevel = 0, mediaDiet = true)
        assertEquals(0, ctrl.activeLevel)
        assertNull(ctrl.tryPreDriveTimeoutFallback(14_999L))
        assertEquals(1, ctrl.tryPreDriveTimeoutFallback(15_000L))
        // Never loops a second time automatically
        assertNull(ctrl.tryPreDriveTimeoutFallback(30_000L))

        val drivingCtrl = MediaLevelController(initialLevel = 0, mediaDiet = true)
        drivingCtrl.markDriven()
        assertNull(drivingCtrl.tryPreDriveTimeoutFallback(20_000L))
        // Explicit user tap still steps down one level
        assertEquals(1, drivingCtrl.stepDownOnUserTap())
    }

    @Test
    fun nullFrameLogicUsesPreallocatedFrameAndTracksTimestamp() {
        val logic = NullFrameLogic()
        logic.onInit()
        assertTrue(logic.initialized)
        val ts = logic.onDecode(123_456_789L)
        assertEquals(123_456_789L, ts)
        assertEquals(1L, logic.decodedCount)
        assertEquals(16 * 16, logic.yPlane.capacity())
        logic.onRelease()
        assertTrue(logic.released)
    }
}
