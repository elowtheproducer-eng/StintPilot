package com.stintpilot.stream

/**
 * Pure SDP manipulation helpers for codec ordering (Auto HEVC->H264, HEVC, H264),
 * bitrate cap injection, WebRTC field-trial string assembly, and Section 8C media diet.
 */
object SignalingClient {

    private const val OPUS_DIET_PARAMS =
        "maxaveragebitrate=6000;stereo=0;sprop-stereo=0;useinbandfec=0;usedtx=1"

    fun buildFieldTrials(playoutDelayIdx: Int): String {
        val delayMs = when (playoutDelayIdx) {
            0 -> 0
            1 -> 5
            2 -> 10
            else -> 20
        }
        return "WebRTC-ForcePlayoutDelay/min_ms:$delayMs,max_ms:$delayMs/"
    }

    /**
     * Reorders `m=video` payload types according to codec preference:
     * 0 = Auto (HEVC/H265 -> H264 -> rest), 1 = HEVC, 2 = H264.
     * Injects or replaces `b=AS:<kbps>` when [bitrateCapMbps] is in 1..150.
     * When [stripVideoRepair] is true, removes video `nack`, `nack pli`, and `ccm fir`
     * while keeping `transport-cc` and `goog-remb`.
     */
    fun patchSdpForCodecAndBitrate(
        sdp: String,
        codecPref: Int,
        bitrateCapMbps: Int,
        stripVideoRepair: Boolean = false
    ): String {
        val sep = if (sdp.contains("\r\n")) "\r\n" else "\n"
        val lines = sdp.split(sep).toMutableList()
        val videoIdx = lines.indexOfFirst { it.startsWith("m=video ") }
        if (videoIdx < 0) return sdp

        var nextMediaIdx = (videoIdx + 1 until lines.size)
            .firstOrNull { lines[it].startsWith("m=") } ?: lines.size

        val h265Pts = mutableListOf<String>()
        val h264Pts = mutableListOf<String>()
        val ptRegex = Regex("""^a=rtpmap:(\d+)\s+([A-Za-z0-9\-_]+)/""")

        for (i in (videoIdx + 1) until nextMediaIdx) {
            val m = ptRegex.find(lines[i]) ?: continue
            val pt = m.groupValues[1]
            val name = m.groupValues[2].uppercase()
            when {
                name == "H265" || name == "HEVC" -> h265Pts += pt
                name == "H264" -> h264Pts += pt
            }
        }

        val mParts = lines[videoIdx].split(" ")
        if (mParts.size > 3) {
            val header = mParts.take(3)
            val allPts = mParts.drop(3)
            val preferred = when (codecPref) {
                1 -> h265Pts + h264Pts
                2 -> h264Pts + h265Pts
                else -> h265Pts + h264Pts
            }
            val ordered = (preferred.filter { it in allPts } + allPts.filter { it !in preferred }).distinct()
            lines[videoIdx] = (header + ordered).joinToString(" ")
        }

        if (bitrateCapMbps in 1..150) {
            val kbps = bitrateCapMbps * 1000
            val existingB = (videoIdx + 1 until nextMediaIdx).firstOrNull { lines[it].startsWith("b=AS:") }
            if (existingB != null) {
                lines[existingB] = "b=AS:$kbps"
            } else {
                lines.add(videoIdx + 1, "b=AS:$kbps")
                nextMediaIdx++
            }
        }

        if (stripVideoRepair) {
            removeVideoRepairLines(lines, videoIdx, nextMediaIdx)
        }
        return lines.joinToString(sep)
    }

    /**
     * Applies Section 8C media diet to an SDP offer:
     * - Level 0: sets `a=inactive` on both `m=video` and `m=audio` sections; leaves `m=application` untouched.
     * - Level 1 (or [mediaDiet] active when level != 2): strips video `nack`/`nack pli`/`ccm fir`
     *   (keeping `transport-cc` & `goog-remb`), and if `m=audio` is present, removes audio `nack`
     *   and configures Opus to minimum (`maxaveragebitrate=6000;stereo=0;sprop-stereo=0;useinbandfec=0;usedtx=1`).
     */
    fun patchSdpForMedia(sdp: String, mediaLevel: Int, mediaDiet: Boolean): String {
        val sep = if (sdp.contains("\r\n")) "\r\n" else "\n"
        val lines = sdp.split(sep).toMutableList()

        if (mediaLevel == 0) {
            setSectionInactive(lines, "m=video ")
            setSectionInactive(lines, "m=audio ")
            return lines.joinToString(sep)
        }

        val applyDiet = mediaLevel == 1 || (mediaDiet && mediaLevel != 2)
        if (!applyDiet) return sdp

        val videoIdx = lines.indexOfFirst { it.startsWith("m=video ") }
        if (videoIdx >= 0) {
            val nextMediaIdx = (videoIdx + 1 until lines.size)
                .firstOrNull { lines[it].startsWith("m=") } ?: lines.size
            removeVideoRepairLines(lines, videoIdx, nextMediaIdx)
        }

        val audioIdx = lines.indexOfFirst { it.startsWith("m=audio ") }
        if (audioIdx >= 0) {
            patchAudioDiet(lines, audioIdx)
        }
        return lines.joinToString(sep)
    }

    private fun removeVideoRepairLines(lines: MutableList<String>, videoIdx: Int, nextMediaIdx: Int) {
        val repairRegex = Regex("""^a=rtcp-fb:\S+\s+(nack(\s+pli)?|ccm\s+fir)\s*$""", RegexOption.IGNORE_CASE)
        for (i in (nextMediaIdx - 1) downTo (videoIdx + 1)) {
            if (repairRegex.matches(lines[i])) {
                lines.removeAt(i)
            }
        }
    }

    private fun setSectionInactive(lines: MutableList<String>, prefix: String) {
        val idx = lines.indexOfFirst { it.startsWith(prefix) }
        if (idx < 0) return
        val endIdx = (idx + 1 until lines.size).firstOrNull { lines[it].startsWith("m=") } ?: lines.size
        var replaced = false
        for (i in (idx + 1) until endIdx) {
            val line = lines[i]
            if (line == "a=sendrecv" || line == "a=sendonly" || line == "a=recvonly" || line == "a=inactive") {
                lines[i] = "a=inactive"
                replaced = true
            }
        }
        if (!replaced) {
            lines.add(endIdx, "a=inactive")
        }
    }

    private fun patchAudioDiet(lines: MutableList<String>, audioIdx: Int) {
        var endIdx = (audioIdx + 1 until lines.size).firstOrNull { lines[it].startsWith("m=") } ?: lines.size
        val audioNackRegex = Regex("""^a=rtcp-fb:\S+\s+nack(\s+.*)?$""", RegexOption.IGNORE_CASE)
        for (i in (endIdx - 1) downTo (audioIdx + 1)) {
            if (audioNackRegex.matches(lines[i])) {
                lines.removeAt(i)
                endIdx--
            }
        }

        val opusRegex = Regex("""^a=rtpmap:(\d+)\s+opus/""", RegexOption.IGNORE_CASE)
        val opusPts = mutableListOf<String>()
        for (i in (audioIdx + 1) until endIdx) {
            val m = opusRegex.find(lines[i]) ?: continue
            opusPts += m.groupValues[1]
        }

        val dietKeys = setOf("maxaveragebitrate", "stereo", "sprop-stereo", "useinbandfec", "usedtx")
        for (pt in opusPts) {
            val fmtpPrefix = "a=fmtp:$pt "
            val fmtpIdx = (audioIdx + 1 until endIdx).firstOrNull { lines[it].startsWith(fmtpPrefix) }
            if (fmtpIdx != null) {
                val existing = lines[fmtpIdx].removePrefix(fmtpPrefix)
                    .split(";")
                    .map { it.trim() }
                    .filter { part ->
                        part.isNotEmpty() && dietKeys.none { k -> part.startsWith("$k=", ignoreCase = true) }
                    }
                val merged = (existing + OPUS_DIET_PARAMS.split(";")).joinToString(";")
                lines[fmtpIdx] = "$fmtpPrefix$merged"
            } else {
                val rtpmapIdx = (audioIdx + 1 until endIdx).firstOrNull { lines[it].startsWith("a=rtpmap:$pt ") }
                val insertAt = if (rtpmapIdx != null) rtpmapIdx + 1 else endIdx
                lines.add(insertAt, "$fmtpPrefix$OPUS_DIET_PARAMS")
                endIdx++
            }
        }
    }
}

/**
 * Pure state machine for Section 8C media level ladder:
 * - Level 0: media off (`a=inactive`)
 * - Level 1: media diet (720p, bitrate cap, no video repair, NullVideoDecoder, Opus min + muted)
 * - Level 2: old behaviour (full media)
 *
 * Automatic fallback runs at most once before driving starts if the `input` channel does not open
 * within 15 s. Mid-session fallback only happens on explicit user tap.
 */
class MediaLevelController(
    initialLevel: Int = 0,
    private val mediaDiet: Boolean = true
) {
    var activeLevel: Int = if (!mediaDiet) 2 else initialLevel.coerceIn(0, 2)
        private set
    var autoFallbackUsed: Boolean = false
        private set
    var hasConnectedInput: Boolean = false
        private set
    var hasDriven: Boolean = false
        private set

    fun markInputOpen() {
        hasConnectedInput = true
    }

    fun markDriven() {
        hasDriven = true
    }

    fun tryPreDriveTimeoutFallback(elapsedMs: Long, timeoutMs: Long = 15_000L): Int? {
        if (!mediaDiet) return null
        if (hasConnectedInput || hasDriven || autoFallbackUsed) return null
        if (elapsedMs < timeoutMs || activeLevel >= 2) return null
        autoFallbackUsed = true
        activeLevel = (activeLevel + 1).coerceAtMost(2)
        return activeLevel
    }

    fun stepDownOnUserTap(): Int? {
        if (activeLevel >= 2) return null
        activeLevel = (activeLevel + 1).coerceAtMost(2)
        return activeLevel
    }
}
