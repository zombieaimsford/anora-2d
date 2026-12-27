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
    private var current: Picture? = null
    private var prevUs = -1L
    private var sawEos = false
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

    class Picture(val img: Image, val rotation: Int, val bt709: Boolean, val full: Boolean) {
        val y = img.planes[0]; val u = img.planes[1]; val v = img.planes[2]; val crop = img.cropRect
        val hi = if (img.format == 0x36 /* YCBCR_P010 */) 1 else 0
    }

    /** The frame shown at `us`. It stays valid until the next call. Null if it can't be decoded. */
    fun picture(us: Long, frameUs: Long): Picture? {
        val target = firstUs + us; val half = frameUs / 2
        val h = current
        // the held frame still covers this time (footage with a lower frame rate than the project)
        if (h != null && target > prevUs + half && (target <= lastUs + half || (sawEos && target > lastUs))) return h
        if (lastUs < 0 || target <= lastUs + half || target > lastUs + 1_500_000) {
            drop(); codec.flush(); inputDone = false; sawEos = false
            ex.seekTo(target, MediaExtractor.SEEK_TO_PREVIOUS_SYNC); lastUs = -1L; prevUs = -1L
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
                drop(); held = o; prevUs = lastUs; lastUs = info.presentationTimeUs
                if (eos) sawEos = true
                if (lastUs >= target - half || eos) return take()
            } else {
                codec.releaseOutputBuffer(o, false)
                if (eos) { sawEos = true; return take() }          // past the end: show the last frame
            }
        }
        return null
    }

    private fun take(): Picture? {
        current?.let { return it }
        if (held < 0) { lastUs = -1L; return null }
        return codec.getOutputImage(held)?.let { Picture(it, rotation, bt709, full) }.also { current = it }
    }
    private fun drop() { current = null; if (held >= 0) codec.releaseOutputBuffer(held, false); held = -1 }

    /** Native RGBA buffer (w x h, caller owns) of the frame shown at `us`, or 0 if it can't be decoded. */
    fun frame(us: Long, frameUs: Long, w: Int, h: Int): Long {
        val p = picture(us, frameUs) ?: return 0L
        val out = Native.nCreate(w, h, 4)
        Native.nFromYuv(out, p.y.buffer, p.y.rowStride, p.y.pixelStride, p.u.buffer, p.u.rowStride, p.u.pixelStride,
            p.v.buffer, p.v.rowStride, p.v.pixelStride, p.hi, p.crop.left, p.crop.top, p.crop.width(), p.crop.height(), p.rotation, p.bt709, p.full)
        return out
    }

    fun release() { try { codec.stop() } catch (e: Exception) {}; codec.release(); ex.release() }
}
