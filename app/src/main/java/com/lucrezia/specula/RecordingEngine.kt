package com.lucrezia.specula

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.os.Bundle
import android.view.Display
import android.view.Surface
import java.io.File
import kotlin.math.roundToInt

/**
 * Screen + internal-audio recorder.
 *
 * Video: H.264 at the display's native resolution and refresh rate, high
 * bitrate (~0.15 bits per pixel per frame, clamped to encoder limits).
 * Audio: internal playback capture, 48 kHz stereo AAC at 256 kbps.
 * Container: MP4 via MediaMuxer. MediaRecorder cannot take playback-capture
 * audio, which is why this is a manual MediaCodec pipeline.
 *
 * Pause works by dropping encoder output while paused, then requesting a
 * sync frame on resume and shifting video timestamps by the paused span.
 * Audio timestamps come from the fed sample count, so they stay continuous
 * automatically when paused PCM is discarded.
 */
class RecordingEngine(
    private val context: Context,
    private val projection: MediaProjection,
    val outFile: File
) {
    companion object {
        private const val SAMPLE_RATE = 48000
        private const val CHANNELS = 2
        private const val AUDIO_BITRATE = 256_000
        private const val BYTES_PER_SECOND = SAMPLE_RATE * CHANNELS * 2L
    }

    private var videoEncoder: MediaCodec? = null
    private var audioEncoder: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var inputSurface: Surface? = null
    private var audioRecord: AudioRecord? = null
    private var videoThread: Thread? = null
    private var audioThread: Thread? = null

    private val muxerLock = Object()
    private var videoTrack = -1
    private var audioTrack = -1
    @Volatile private var muxerStarted = false

    @Volatile private var running = false
    @Volatile var isRecording = false
        private set
    @Volatile private var paused = false
    @Volatile private var awaitingSync = false
    @Volatile private var stopping = false

    private var startUs = 0L
    private var pauseStartUs = 0L
    @Volatile private var pausedTotalUs = 0L

    private var firstVideoPtsUs = -1L
    private var videoPausedBaseUs = 0L
    private var lastVideoPtsUs = -1L
    private var firstAudioPtsUs = -1L
    private var lastAudioPtsUs = -1L
    private var totalPcmBytes = 0L

    private fun nowUs() = System.nanoTime() / 1000L

    fun start() {
        val dm = context.getSystemService(DisplayManager::class.java)
        val display = dm.getDisplay(Display.DEFAULT_DISPLAY)
        val mode = display.mode
        // Display.Mode reports the panel's NATURAL (portrait) dimensions and
        // never swaps them with rotation. Recording in landscape against a
        // portrait canvas made the system letterbox the mirror to less than
        // half size. WindowMetrics bounds follow the current rotation, so a
        // landscape recording gets a landscape canvas at full resolution.
        val wmgr = context.getSystemService(android.view.WindowManager::class.java)
        val bounds = wmgr.maximumWindowMetrics.bounds
        var width = bounds.width()
        var height = bounds.height()
        var fps = mode.refreshRate.roundToInt().coerceIn(24, 240)
        val dpi = context.resources.displayMetrics.densityDpi
        // The canvas is fixed for the whole file: MP4 tracks cannot change
        // resolution mid-stream. If the phone rotates during the recording,
        // the mirror keeps the full screen visible, aspect-correct, centered
        // with black bars, which is the standard behavior of screen
        // recorders. Starting a recording picks up whatever orientation the
        // phone is in at that moment.

        // Clamp to what the hardware encoder actually supports.
        val caps = findAvcCaps()
        if (caps != null) {
            val vc = caps.videoCapabilities
            val wAlign = vc.widthAlignment.coerceAtLeast(2)
            val hAlign = vc.heightAlignment.coerceAtLeast(2)
            width -= width % wAlign
            height -= height % hAlign
            var guard = 0
            while (!vc.isSizeSupported(width, height) && guard < 8) {
                width = width * 3 / 4
                height = height * 3 / 4
                width -= width % wAlign
                height -= height % hAlign
                guard++
            }
            try {
                val range = vc.getSupportedFrameRatesFor(width, height)
                fps = fps.coerceAtMost(range.upper.toInt().coerceAtLeast(24))
            } catch (e: Exception) {
                // keep requested fps
            }
        } else {
            width -= width % 2
            height -= height % 2
        }

        var bitrate = (width.toLong() * height * fps * 0.15)
            .toLong().coerceIn(6_000_000L, 50_000_000L).toInt()
        caps?.videoCapabilities?.bitrateRange?.let {
            bitrate = bitrate.coerceIn(it.lower, it.upper)
        }

        val vFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
            )
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        try {
            if (caps?.encoderCapabilities?.isBitrateModeSupported(
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
                ) == true
            ) {
                vFormat.setInteger(
                    MediaFormat.KEY_BITRATE_MODE,
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
                )
            }
        } catch (e: Exception) {
            // constant bitrate fallback is fine
        }

        videoEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
            configure(vFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        inputSurface = videoEncoder!!.createInputSurface()
        videoEncoder!!.start()

        virtualDisplay = projection.createVirtualDisplay(
            "Specula", width, height, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            inputSurface, null, null
        )

        // Internal audio: playback capture of media/game/unknown streams.
        val capture = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val audioFormat = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT
        )
        audioRecord = AudioRecord.Builder()
            .setAudioPlaybackCaptureConfig(capture)
            .setAudioFormat(audioFormat)
            .setBufferSizeInBytes((minBuf * 4).coerceAtLeast(64 * 1024))
            .build()

        val aFormat = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNELS
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
        }
        audioEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            configure(aFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            start()
        }

        muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        running = true
        isRecording = true
        startUs = nowUs()
        audioRecord!!.startRecording()
        videoThread = Thread({ videoLoop() }, "specula-video").also { it.start() }
        audioThread = Thread({ audioLoop() }, "specula-audio").also { it.start() }
    }

    private fun findAvcCaps(): MediaCodecInfo.CodecCapabilities? = try {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .firstOrNull { info ->
                info.isEncoder && info.supportedTypes.any {
                    it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true)
                }
            }
            ?.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
    } catch (e: Exception) {
        null
    }

    fun pause() {
        if (!isRecording || paused) return
        pauseStartUs = nowUs()
        paused = true
    }

    fun resume() {
        if (!paused) return
        pausedTotalUs += nowUs() - pauseStartUs
        paused = false
        requestSyncFrame()
    }

    private fun requestSyncFrame() {
        awaitingSync = true
        try {
            val b = Bundle()
            b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            videoEncoder?.setParameters(b)
        } catch (e: Exception) {
            // encoder will emit a sync frame within the i-frame interval anyway
        }
    }

    /** Elapsed recorded time, excluding pauses. */
    fun recordedUs(): Long {
        if (startUs == 0L) return 0L
        val extra = if (paused) nowUs() - pauseStartUs else 0L
        return (nowUs() - startUs - pausedTotalUs - extra).coerceAtLeast(0L)
    }

    fun stop(onDone: (File) -> Unit) {
        if (stopping) return
        stopping = true
        Thread({
            try {
                running = false
                try { audioThread?.join(4000) } catch (e: InterruptedException) { }
                try { videoEncoder?.signalEndOfInputStream() } catch (e: Exception) { }
                try { videoThread?.join(4000) } catch (e: InterruptedException) { }
                try { virtualDisplay?.release() } catch (e: Exception) { }
                try { inputSurface?.release() } catch (e: Exception) { }
                try { audioRecord?.stop() } catch (e: Exception) { }
                try { audioRecord?.release() } catch (e: Exception) { }
                try { videoEncoder?.stop() } catch (e: Exception) { }
                try { videoEncoder?.release() } catch (e: Exception) { }
                try { audioEncoder?.stop() } catch (e: Exception) { }
                try { audioEncoder?.release() } catch (e: Exception) { }
                synchronized(muxerLock) {
                    try { if (muxerStarted) muxer?.stop() } catch (e: Exception) { }
                    try { muxer?.release() } catch (e: Exception) { }
                    muxerStarted = false
                }
            } finally {
                isRecording = false
                onDone(outFile)
            }
        }, "specula-stop").start()
    }

    private fun maybeStartMuxer() {
        var justStarted = false
        synchronized(muxerLock) {
            if (!muxerStarted && videoTrack >= 0 && audioTrack >= 0) {
                muxer!!.start()
                muxerStarted = true
                justStarted = true
            }
        }
        // Start the written stream on a fresh keyframe.
        if (justStarted) requestSyncFrame()
    }

    private fun videoLoop() {
        val enc = videoEncoder ?: return
        val info = MediaCodec.BufferInfo()
        while (true) {
            val idx = try {
                enc.dequeueOutputBuffer(info, 10_000)
            } catch (e: Exception) {
                break
            }
            when {
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(muxerLock) { videoTrack = muxer!!.addTrack(enc.outputFormat) }
                    maybeStartMuxer()
                }
                idx >= 0 -> {
                    val buf = enc.getOutputBuffer(idx)
                    var write = buf != null && info.size > 0 && muxerStarted && !paused &&
                        (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    if (write && awaitingSync) {
                        if ((info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) {
                            awaitingSync = false
                        } else {
                            write = false
                        }
                    }
                    if (write) {
                        if (firstVideoPtsUs < 0) {
                            firstVideoPtsUs = info.presentationTimeUs
                            videoPausedBaseUs = pausedTotalUs
                        }
                        var pts = info.presentationTimeUs - firstVideoPtsUs -
                            (pausedTotalUs - videoPausedBaseUs)
                        if (pts <= lastVideoPtsUs) pts = lastVideoPtsUs + 1
                        lastVideoPtsUs = pts
                        info.presentationTimeUs = pts
                        buf!!.position(info.offset)
                        buf.limit(info.offset + info.size)
                        synchronized(muxerLock) {
                            if (muxerStarted) muxer!!.writeSampleData(videoTrack, buf, info)
                        }
                    }
                    enc.releaseOutputBuffer(idx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
                else -> {
                    // INFO_TRY_AGAIN_LATER: keep polling until EOS after stop()
                }
            }
        }
    }

    private fun audioLoop() {
        val enc = audioEncoder ?: return
        val rec = audioRecord ?: return
        val pcm = ByteArray(8192)
        while (running) {
            val n = rec.read(pcm, 0, pcm.size)
            if (n > 0) {
                if (!paused) feedAudio(enc, pcm, n)
            } else if (n < 0) {
                try { Thread.sleep(10) } catch (e: InterruptedException) { }
            }
            drainAudio(enc, false)
        }
        // End of stream
        try {
            var idx = -1
            var tries = 0
            while (idx < 0 && tries < 50) {
                idx = enc.dequeueInputBuffer(10_000)
                tries++
            }
            if (idx >= 0) {
                enc.queueInputBuffer(
                    idx, 0, 0, ptsForBytes(totalPcmBytes),
                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                )
            }
        } catch (e: Exception) {
        }
        drainAudio(enc, true)
    }

    private fun ptsForBytes(bytes: Long): Long = bytes * 1_000_000L / BYTES_PER_SECOND

    private fun feedAudio(enc: MediaCodec, pcm: ByteArray, len: Int) {
        var off = 0
        while (off < len) {
            val idx = try {
                enc.dequeueInputBuffer(10_000)
            } catch (e: Exception) {
                return
            }
            if (idx < 0) {
                drainAudio(enc, false)
                continue
            }
            val ib = enc.getInputBuffer(idx) ?: return
            ib.clear()
            val chunk = minOf(len - off, ib.capacity())
            ib.put(pcm, off, chunk)
            enc.queueInputBuffer(idx, 0, chunk, ptsForBytes(totalPcmBytes), 0)
            totalPcmBytes += chunk
            off += chunk
        }
    }

    private fun drainAudio(enc: MediaCodec, untilEos: Boolean) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val idx = try {
                enc.dequeueOutputBuffer(info, if (untilEos) 10_000L else 0L)
            } catch (e: Exception) {
                return
            }
            when {
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(muxerLock) { audioTrack = muxer!!.addTrack(enc.outputFormat) }
                    maybeStartMuxer()
                }
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!untilEos) return
                }
                idx >= 0 -> {
                    val buf = enc.getOutputBuffer(idx)
                    val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    if (buf != null && info.size > 0 && muxerStarted && !isConfig) {
                        if (firstAudioPtsUs < 0) firstAudioPtsUs = info.presentationTimeUs
                        var pts = info.presentationTimeUs - firstAudioPtsUs
                        if (pts <= lastAudioPtsUs) pts = lastAudioPtsUs + 1
                        lastAudioPtsUs = pts
                        info.presentationTimeUs = pts
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        synchronized(muxerLock) {
                            if (muxerStarted) muxer!!.writeSampleData(audioTrack, buf, info)
                        }
                    }
                    enc.releaseOutputBuffer(idx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                }
            }
        }
    }
}
