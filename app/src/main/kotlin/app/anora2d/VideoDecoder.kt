package app.anora2d

import android.media.*

/** A video file held open: playing forward just decodes the next frames; it only seeks when jumping backwards or far ahead. */
class VideoDecoder(path: String) {
    private val ex = MediaExtractor()
    private val codec: MediaCodec
    private val info = MediaCodec.BufferInfo()
    private var lastUs = -1L
    private var inputDone = false
    private var held = -1
    private var rotation = 0
    private var bt709 = true
    private var full = false
    private val firstUs: Long

    init {
        try {
            ex.setDataSource(path)
            val t = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }
            ex.selectTrack(t)
            val f = ex.getTrackFormat(t)
            firstUs = ex.sampleTime.coerceAtLeast(0)
            rotation = Media.videoInfo(java.io.File(path))?.get(3) ?: 0
            bt709 = (if (f.containsKey(MediaFormat.KEY_HEIGHT)) f.getInteger(MediaFormat.KEY_HEIGHT) else 720) >= 720
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            codec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME)!!)
            try { codec.configure(f, null, null, 0); codec.start() } catch (e: Throwable) { codec.release(); throw e }
        } catch (e: Throwable) { ex.release(); throw e }
    }

    /** Native RGBA buffer (w x h, caller owns) of the frame shown at `us`, or 0 if it can't be decoded. */
    fun frame(us: Long, frameUs: Long, w: Int, h: Int): Long {
        val target = firstUs + us
        if (lastUs < 0 || target <= lastUs + frameUs / 2 || target > lastUs + 1_500_000) {
            held = -1; codec.flush(); inputDone = false
            ex.seekTo(target, MediaExtractor.SEEK_TO_PREVIOUS_SYNC); lastUs = -1L
        }
        val deadline = System.currentTimeMillis() + 4000
        while (System.currentTimeMillis() < deadline) {
            if (!inputDone) {
                val i = codec.dequeueInputBuffer(0)
                if (i >= 0) {
                    val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                    if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                    else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                }
            }
            val o = codec.dequeueOutputBuffer(info, 2000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val f = codec.outputFormat
                if (f.containsKey(MediaFormat.KEY_COLOR_STANDARD)) bt709 = f.getInteger(MediaFormat.KEY_COLOR_STANDARD) == MediaFormat.COLOR_STANDARD_BT709
                if (f.containsKey(MediaFormat.KEY_COLOR_RANGE)) full = f.getInteger(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL
                continue
            }
            if (o < 0) continue
            val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            if (info.size > 0) {
                if (held >= 0) codec.releaseOutputBuffer(held, false)
                held = o; lastUs = info.presentationTimeUs
                if (lastUs >= target - frameUs / 2 || eos) return take(w, h, eos)
            } else {
                codec.releaseOutputBuffer(o, false)
                if (eos) return take(w, h, true)          // past the end: show the last frame
            }
        }
        return 0L
    }

    private fun take(w: Int, h: Int, eos: Boolean): Long {
        val i = held; if (i < 0) { lastUs = -1L; return 0L }
        var out = 0L
        codec.getOutputImage(i)?.let { img ->
            val p = img.planes; val c = img.cropRect
            val hi = if (img.format == 0x36 /* YCBCR_P010 */) 1 else 0
            out = Native.nCreate(w, h, 4)
            Native.nFromYuv(out, p[0].buffer, p[0].rowStride, p[0].pixelStride, p[1].buffer, p[1].rowStride, p[1].pixelStride,
                p[2].buffer, p[2].rowStride, p[2].pixelStride, hi, c.left, c.top, c.width(), c.height(), rotation, bt709, full)
            img.close()
        }
        codec.releaseOutputBuffer(i, false); held = -1
        if (eos) lastUs = -1L
        return out
    }

    fun release() { try { codec.stop() } catch (e: Exception) {}; codec.release(); ex.release() }
}
