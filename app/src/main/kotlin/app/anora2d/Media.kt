package app.anora2d

import android.content.Context
import android.graphics.BitmapFactory
import android.media.*
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

object Media {
    fun displayName(ctx: Context, uri: Uri): String {
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (i >= 0 && c.moveToFirst()) return c.getString(i)
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "file"
    }
    fun copyIn(ctx: Context, uri: Uri, dir: File, name: String): File {
        var f = File(dir, name.replace(Regex("[^A-Za-z0-9._ -]"), "_")); var n = 1
        while (f.exists()) { f = File(dir, "${f.nameWithoutExtension}_$n.${f.extension}"); n++ }
        ctx.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
        return f
    }
    fun kind(f: File): Int = when (f.extension.lowercase()) {
        "mp4", "mov", "m4v", "3gp", "mkv", "webm" -> LT.VIDEO
        "png", "jpg", "jpeg", "webp", "exr", "bmp", "gif" -> LT.IMAGE
        else -> -1
    }
    fun videoInfo(f: File): IntArray? = try {   // w, h, durationMs, rotation
        val r = MediaMetadataRetriever(); r.setDataSource(f.path)
        val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: 0
        val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: 0
        val d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toInt() ?: 0
        val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0
        r.release()
        if (rot == 90 || rot == 270) intArrayOf(h, w, d, rot) else intArrayOf(w, h, d, rot)
    } catch (e: Exception) { null }
    fun imageSize(f: File): IntArray? {
        if (f.extension.equals("exr", true)) {
            val a = Native.nExrChannels(f.path); if (a.size < 2) return null
            return intArrayOf(a[0].toInt(), a[1].toInt())
        }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(f.path, o)
        return if (o.outWidth > 0) intArrayOf(o.outWidth, o.outHeight) else null
    }
}

// ====================================================================== lossless cutting
object Cutter {
    class Seg(val path: String, val startUs: Long, val endUs: Long)

    /** Timestamps (µs) of every sync (key) frame in the first video track. */
    fun keyframes(path: String): List<Long> {
        val ex = MediaExtractor(); val out = ArrayList<Long>()
        try {
            ex.setDataSource(path)
            val vt = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video") == true } ?: return out
            ex.selectTrack(vt)
            while (true) { if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) out.add(ex.sampleTime); if (!ex.advance()) break }
        } catch (e: Exception) {} finally { ex.release() }
        return out
    }
    fun snap(keys: List<Long>, us: Long, forward: Boolean): Long {
        if (keys.isEmpty()) return us
        return if (forward) (keys.firstOrNull { it >= us } ?: keys.last()) else (keys.lastOrNull { it <= us } ?: keys.first())
    }

    private fun videoRotation(path: String) = Media.videoInfo(File(path))?.get(3) ?: 0

    /** Stream-copies segments (no decode / no re-encode) into one MP4.  Cuts land on key frames. Returns true on success. */
    fun cutAndJoin(segs: List<Seg>, outPath: String, onProgress: (Float) -> Unit = {}): Boolean {
        if (segs.isEmpty()) return false
        val muxer = MediaMuxer(outPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var started = false
        val outTrack = HashMap<String, Int>()     // by "video"/"audio"
        var base = 0L
        val buf = ByteBuffer.allocateDirect(16 * 1024 * 1024); val info = MediaCodec.BufferInfo()
        try {
            // keep phone footage the right way up
            videoRotation(segs[0].path).let { if (it != 0) muxer.setOrientationHint(it) }
            for ((si, s) in segs.withIndex()) {
                val ex = MediaExtractor(); ex.setDataSource(s.path)
                val map = HashMap<Int, Int>()    // extractor track -> muxer track
                for (i in 0 until ex.trackCount) {
                    val f = ex.getTrackFormat(i); val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                    val kind = if (mime.startsWith("video")) "video" else if (mime.startsWith("audio")) "audio" else continue
                    if (!started) outTrack[kind] = muxer.addTrack(f)
                    val mt = outTrack[kind] ?: continue
                    map[i] = mt; ex.selectTrack(i)
                }
                if (!started) { muxer.start(); started = true }
                ex.seekTo(s.startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val first = ex.sampleTime.coerceAtLeast(0); var end = 0L
                val done = HashSet<Int>()
                while (done.size < map.size) {
                    val ti = ex.sampleTrackIndex; if (ti < 0) break
                    val ts = ex.sampleTime
                    val mt = map[ti]
                    // B-frames arrive out of order, so allow some slack past the end before giving up on a track
                    if (ts > s.endUs + 500_000) done.add(ti)
                    if (mt != null && ti !in done && ts >= first && ts < s.endUs) {
                        buf.clear(); val n = ex.readSampleData(buf, 0); if (n < 0) break
                        info.set(0, n, base + ts - first, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        muxer.writeSampleData(mt, buf, info)
                        end = max(end, ts - first)
                    }
                    if (!ex.advance()) break
                    onProgress((si + ((ts - first).toFloat() / max(1L, s.endUs - first)).coerceIn(0f, 1f)) / segs.size)
                }
                base += end + 33_000
                ex.release()
            }
            return true
        } catch (e: Exception) { return false }
        finally { try { if (started) muxer.stop() } catch (e: Exception) {}; try { muxer.release() } catch (e: Exception) {} }
    }
}

/** Copies the clips' AAC sound, untouched, to where they sit on the timeline. Speed-changed clips stay silent. */
private class AudioCopy(private val p: Project) {
    private val clips = p.layers.filter { it.type == LT.VIDEO && it.visible && kotlin.math.abs(it.speed - 1f) < 0.001f }.sortedBy { it.inF }
    private fun open(path: String): Pair<MediaExtractor, MediaFormat>? {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(path)
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME) == "audio/mp4a-latm") { ex.selectTrack(i); return ex to f }
            }
        } catch (e: Exception) {}
        ex.release(); return null
    }
    val format: MediaFormat? = clips.firstNotNullOfOrNull { c -> open(c.src)?.let { (ex, f) -> ex.release(); f } }

    fun write(muxer: MediaMuxer, track: Int) {
        val want = format ?: return
        val buf = ByteBuffer.allocateDirect(1 shl 20); val info = MediaCodec.BufferInfo()
        var lastPts = -1L; var endF = 0
        for (c in clips) {
            val from = max(c.inF, endF); val to = minOf(c.outF, p.dur); if (to <= from) continue
            val (ex, f) = open(c.src) ?: continue
            try {
                if (listOf(MediaFormat.KEY_SAMPLE_RATE, MediaFormat.KEY_CHANNEL_COUNT).any { f.getInteger(it) != want.getInteger(it) }) continue
                val start = ((c.srcStart + from - c.inF) / p.fps * 1e6).toLong()
                val len = ((to - from) / p.fps * 1e6).toLong(); val offset = (from / p.fps * 1e6).toLong()
                ex.seekTo(start, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                while (true) {
                    val ts = ex.sampleTime; if (ts < 0 || ts >= start + len) break
                    val n = ex.readSampleData(buf, 0); if (n < 0) break
                    val pts = offset + ts - start
                    if (pts >= 0 && pts > lastPts) { info.set(0, n, pts, MediaCodec.BUFFER_FLAG_KEY_FRAME); muxer.writeSampleData(track, buf, info); lastPts = pts }
                    if (!ex.advance()) break
                }
                endF = to
            } finally { ex.release() }
        }
    }
}

// ====================================================================== rendered export (MediaCodec)
object Exporter {
    fun supportsHevc(): Boolean = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { it.isEncoder && it.supportedTypes.any { t -> t.equals("video/hevc", true) } }

    /** Renders every frame at full project resolution and encodes it.  Returns null on success, else an error message. */
    fun encode(ctx: Context, p: Project, outFile: File, cancel: () -> Boolean, onProgress: (Float) -> Unit): String? {
        val comp = Compositor(ctx, p)
        val W = p.w and 1.inv(); val H = p.h and 1.inv()
        val mime = if (p.codec == "hevc" && supportsHevc()) "video/hevc" else "video/avc"
        val fmt = MediaFormat.createVideoFormat(mime, W, H).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, p.bitrate); setInteger(MediaFormat.KEY_FRAME_RATE, p.fps.roundToInt().coerceAtLeast(1))
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            // say what the pixels are, so players don't shift the colours
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        val codec = try { MediaCodec.createEncoderByType(mime) } catch (e: Exception) { return "No encoder for $mime" }
        try { codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE) } catch (e: Exception) { codec.release(); return "Encoder rejected these settings: ${e.message}" }
        codec.start()
        val muxer = MediaMuxer(outFile.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1; var started = false; val info = MediaCodec.BufferInfo()
        val sound = AudioCopy(p); var audioTrack = -1
        fun drain(eos: Boolean) {
            while (true) {
                val i = codec.dequeueOutputBuffer(info, if (eos) 10_000 else 0)
                when {
                    i == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!eos) return
                    i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { track = muxer.addTrack(codec.outputFormat); sound.format?.let { audioTrack = muxer.addTrack(it) }; muxer.start(); started = true }
                    i >= 0 -> {
                        val b = codec.getOutputBuffer(i)
                        if (b != null && info.size > 0 && started && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) muxer.writeSampleData(track, b, info)
                        codec.releaseOutputBuffer(i, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }
        var err: String? = null
        try {
            val total = p.dur
            for (f in 0 until total) {
                if (cancel()) { err = "Cancelled"; break }
                var idx = codec.dequeueInputBuffer(10_000)
                while (idx < 0) { drain(false); idx = codec.dequeueInputBuffer(10_000) }
                val img = codec.getInputImage(idx)
                if (img == null) { err = "Encoder gave no input image"; break }
                val plain = comp.plainVideo(f)
                if (plain == null || !comp.copyPlain(plain, f, img, W, H)) {
                    val h = comp.render(f, 1f); val pl = img.planes
                    Native.nToYuv(h, pl[0].buffer, pl[0].rowStride, pl[1].buffer, pl[1].rowStride, pl[1].pixelStride, pl[2].buffer, pl[2].rowStride, pl[2].pixelStride)
                    Native.nFree(h)
                }
                codec.queueInputBuffer(idx, 0, W * H * 3 / 2, (f * 1_000_000L / p.fps).toLong(), 0)
                drain(false); onProgress((f + 1f) / total)
            }
            if (err == null) {
                var idx = codec.dequeueInputBuffer(10_000); while (idx < 0) { drain(false); idx = codec.dequeueInputBuffer(10_000) }
                codec.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); drain(true)
                if (audioTrack >= 0) sound.write(muxer, audioTrack)
            }
        } catch (e: Exception) { err = e.message ?: "Export failed" }
        finally {
            try { codec.stop() } catch (e: Exception) {}; codec.release()
            try { if (started) muxer.stop() } catch (e: Exception) {}; try { muxer.release() } catch (e: Exception) {}
            comp.release()
        }
        if (err != null) outFile.delete()
        return err
    }

    /** PNG / EXR sequence export (EXR keeps linear float, so HDR/graded values survive). */
    fun sequence(ctx: Context, p: Project, dir: File, exr: Boolean, cancel: () -> Boolean, onProgress: (Float) -> Unit): String? {
        dir.mkdirs(); val comp = Compositor(ctx, p)
        try {
            for (f in 0 until p.dur) {
                if (cancel()) return "Cancelled"
                val h = comp.render(f, 1f); val name = "frame_%05d".format(f)
                if (exr) { if (!Native.nSaveExr(h, File(dir, "$name.exr").path, true)) { Native.nFree(h); return "EXR write failed: ${Native.nLastError()}" } }
                else {
                    val bmp = android.graphics.Bitmap.createBitmap(Native.nWidth(h), Native.nHeight(h), android.graphics.Bitmap.Config.ARGB_8888)
                    Native.nToBitmap(h, bmp, 0f); File(dir, "$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bmp.recycle()
                }
                Native.nFree(h); onProgress((f + 1f) / p.dur)
            }
        } finally { comp.release() }
        return null
    }
}
