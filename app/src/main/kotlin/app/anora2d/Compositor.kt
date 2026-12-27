package app.anora2d

import android.content.Context
import android.graphics.*
import android.media.MediaMetadataRetriever
import android.os.Build
import java.io.File
import kotlin.math.*

object M3 {
    fun id() = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    fun mul(a: FloatArray, b: FloatArray): FloatArray {
        val o = FloatArray(9)
        for (i in 0 until 3) for (j in 0 until 3) { var s = 0f; for (k in 0 until 3) s += a[i * 3 + k] * b[k * 3 + j]; o[i * 3 + j] = s }
        return o
    }
    fun tr(x: Float, y: Float) = floatArrayOf(1f, 0f, x, 0f, 1f, y, 0f, 0f, 1f)
    fun sc(x: Float, y: Float) = floatArrayOf(x, 0f, 0f, 0f, y, 0f, 0f, 0f, 1f)
    fun rot(r: Float): FloatArray { val c = cos(r); val s = sin(r); return floatArrayOf(c, -s, 0f, s, c, 0f, 0f, 0f, 1f) }
    fun inv(m: FloatArray): FloatArray? {
        val a = m[0]; val b = m[1]; val c = m[2]; val d = m[3]; val e = m[4]; val f = m[5]; val g = m[6]; val h = m[7]; val i = m[8]
        val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        if (abs(det) < 1e-12f) return null
        val k = 1f / det
        return floatArrayOf((e * i - f * h) * k, (c * h - b * i) * k, (b * f - c * e) * k,
            (f * g - d * i) * k, (a * i - c * g) * k, (c * d - a * f) * k,
            (d * h - e * g) * k, (b * g - a * h) * k, (a * e - b * d) * k)
    }
    fun apply(m: FloatArray, x: Float, y: Float): FloatArray { val w = m[6] * x + m[7] * y + m[8]; return floatArrayOf((m[0] * x + m[1] * y + m[2]) / w, (m[3] * x + m[4] * y + m[5]) / w) }
}

fun srgbToLin(v: Float) = if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)

/** Monotone cubic (Fritsch-Carlson) 256-entry LUT through the control points (x,y pairs). */
fun curveLut(c: FloatArray): FloatArray {
    val n = c.size / 2
    val out = FloatArray(256) { it / 255f }
    if (n < 2) return out
    val idx = (0 until n).sortedBy { c[2 * it] }
    val X = FloatArray(n) { c[2 * idx[it]] }; val Y = FloatArray(n) { c[2 * idx[it] + 1] }
    val d = FloatArray(n - 1) { (Y[it + 1] - Y[it]) / max(1e-5f, X[it + 1] - X[it]) }
    val m = FloatArray(n); m[0] = d[0]; m[n - 1] = d[n - 2]
    for (i in 1 until n - 1) m[i] = if (d[i - 1] * d[i] <= 0f) 0f else (d[i - 1] + d[i]) / 2f
    for (i in 0 until n - 1) {
        if (d[i] == 0f) { m[i] = 0f; m[i + 1] = 0f } else {
            val a = m[i] / d[i]; val b = m[i + 1] / d[i]; val s = a * a + b * b
            if (s > 9f) { val t = 3f / sqrt(s); m[i] = t * a * d[i]; m[i + 1] = t * b * d[i] }
        }
    }
    for (i in 0 until 256) {
        val x = i / 255f
        if (x <= X[0]) { out[i] = Y[0]; continue }
        if (x >= X[n - 1]) { out[i] = Y[n - 1]; continue }
        var s = 0; while (s < n - 2 && x > X[s + 1]) s++
        val h = X[s + 1] - X[s]; val t = (x - X[s]) / h; val t2 = t * t; val t3 = t2 * t
        out[i] = (2 * t3 - 3 * t2 + 1) * Y[s] + (t3 - 2 * t2 + t) * h * m[s] + (-2 * t3 + 3 * t2) * Y[s + 1] + (t3 - t2) * h * m[s + 1]
    }
    return out
}

class Src(val h: Long, val w: Int, val hh: Int, val key: String = "")

/** Renders a project frame: layers -> effects -> masks -> transform/motion blur -> blend, all in native linear float. */
class Compositor(val ctx: Context, val p: Project) {
    private class Entry(val h: Long, val bytes: Long)
    private val cache = LinkedHashMap<String, Entry>(64, 0.75f, true)
    private var cacheBytes = 0L
    private val retrievers = HashMap<String, MediaMetadataRetriever>()
    private val seqFiles = HashMap<String, List<File>>()
    private val decoders = LinkedHashMap<String, VideoDecoder>(8, 0.75f, true)
    private val noDecoder = HashSet<String>()
    var playback = false

    private fun decoder(l: Layer): VideoDecoder? {
        decoders[l.id]?.let { return it }
        if (l.id in noDecoder) return null
        return try {
            while (decoders.size >= 3) { val k = decoders.keys.first(); decoders.remove(k)?.release() }
            VideoDecoder(l.src).also { decoders[l.id] = it }
        } catch (e: Throwable) { noDecoder.add(l.id); null }
    }
    /** The clip that alone makes up this frame: full canvas, opaque, nothing applied. Null if real compositing is needed. */
    fun plainVideo(frame: Int): Layer? {
        val t = frame.toFloat()
        val l = p.layers.toList().lastOrNull { it.visible && frame >= it.inF && frame < it.outF } ?: return null
        if (l.type != LT.VIDEO || l.natW <= 0 || l.natH <= 0 || l.blend != 0 || l.op.at(t) < 0.999f) return null
        if (l.effects.any { it.enabled } || l.roto || l.masks.isNotEmpty() || l.motionBlur || l.parent.isNotEmpty() || l.linkTrack.isNotEmpty() || hasRoto(l, frame, true)) return null
        if (abs(l.rot.at(t)) > 0.001f) return null
        val fx = p.w.toFloat() / l.natW; val fy = p.h.toFloat() / l.natH
        val x0 = l.px.at(t) - l.ax.at(t) * l.sx.at(t); val y0 = l.py.at(t) - l.ay.at(t) * l.sy.at(t)
        val fills = abs(l.sx.at(t) - fx) < 0.002f * fx && abs(l.sy.at(t) - fy) < 0.002f * fy && abs(fx - fy) < 0.005f * fx && abs(x0) < 1f && abs(y0) < 1f
        return if (fills) l else null
    }
    private fun picture(l: Layer, frame: Int): VideoDecoder.Picture? {
        val sf = l.srcStart + ((frame - l.inF) * l.speed).roundToInt()
        val pic = try { decoder(l)?.picture((sf / p.fps * 1_000_000L).toLong().coerceAtLeast(0), (1_000_000L / p.fps).toLong()) }
                  catch (e: Throwable) { decoders.remove(l.id)?.release(); noDecoder.add(l.id); null }
        return pic?.takeIf { it.bt709 && !it.full }
    }
    fun drawPlain(l: Layer, frame: Int, bmp: Bitmap): Boolean {
        val s = picture(l, frame) ?: return false
        return Native.nYuvToBitmap(bmp, s.y.buffer, s.y.rowStride, s.y.pixelStride, s.u.buffer, s.u.rowStride, s.u.pixelStride,
            s.v.buffer, s.v.rowStride, s.v.pixelStride, s.hi, s.crop.left, s.crop.top, s.crop.width(), s.crop.height(), s.rotation)
    }
    /** Copies the decoded frame straight into an encoder image of the same size. */
    fun copyPlain(l: Layer, frame: Int, out: android.media.Image, w: Int, h: Int): Boolean {
        if (l.natW != w || l.natH != h) return false
        val s = picture(l, frame) ?: return false; val o = out.planes
        return Native.nYuvToYuv(s.y.buffer, s.y.rowStride, s.y.pixelStride, s.u.buffer, s.u.rowStride, s.u.pixelStride,
            s.v.buffer, s.v.rowStride, s.v.pixelStride, s.hi, s.crop.left, s.crop.top, s.crop.width(), s.crop.height(), s.rotation,
            o[0].buffer, o[0].rowStride, o[1].buffer, o[1].rowStride, o[1].pixelStride, o[2].buffer, o[2].rowStride, o[2].pixelStride, w, h)
    }
    private fun cached(l: Layer, frame: Int, scale: Float): Boolean {
        if (l.type != LT.VIDEO) return true
        val smp = sampleFor(max(1, l.natW), max(16f, l.natW * abs(l.sx.at(frame.toFloat())) * scale))
        return cache.containsKey("v:${l.id}:${l.srcStart + ((frame - l.inF) * l.speed).roundToInt()}:$smp")
    }

    fun release() {
        cache.values.forEach { Native.nFree(it.h) }; cache.clear(); cacheBytes = 0
        decoders.values.forEach { it.release() }; decoders.clear(); noDecoder.clear()
        retrievers.values.forEach { try { it.release() } catch (e: Exception) {} }; retrievers.clear()
    }
    /** Requests a cache flush.  It is carried out at the start of the next render (never while another thread holds a handle). */
    @Volatile private var wantInvalidate = false
    fun invalidate() { wantInvalidate = true }
    private fun doInvalidate() { wantInvalidate = false; cache.values.forEach { Native.nFree(it.h) }; cache.clear(); cacheBytes = 0; seqFiles.clear() }

    private fun put(key: String, h: Long, w: Int, hh: Int, c: Int = 4): Src {
        val e = Entry(h, w.toLong() * hh * c * 4)
        cache.put(key, e)?.let { Native.nFree(it.h); cacheBytes -= it.bytes }
        cacheBytes += e.bytes
        val limit = Prefs.cacheMb.toLong() * 1024 * 1024
        val it = cache.entries.iterator()
        while (cacheBytes > limit && cache.size > 2 && it.hasNext()) {
            val en = it.next(); if (en.key == key) continue
            Native.nFree(en.value.h); cacheBytes -= en.value.bytes; it.remove()
        }
        return Src(h, w, hh, key)
    }
    private fun get(key: String): Src? = cache[key]?.let { Src(it.h, Native.nWidth(it.h), Native.nHeight(it.h), key) }

    private fun sampleFor(natW: Int, want: Float): Int { var s = 1; while (natW / (s * 2f) >= want && s < 16) s *= 2; return s }

    private fun seq(l: Layer): List<File> = seqFiles.getOrPut(l.id) {
        val f = File(l.src)
        val dir = if (f.isDirectory) f else f.parentFile
        (dir?.listFiles() ?: emptyArray()).filter { it.isFile && it.extension.lowercase() in setOf("png", "jpg", "jpeg", "exr", "webp") }.sortedBy { it.name }
    }
    private fun exrChannelsFor(pass: String): Array<String> = when {
        pass == "RGBA" -> arrayOf("R", "G", "B", "A")
        else -> arrayOf(pass, pass, pass, "")
    }
    private fun loadFile(f: File, pass: String, natW: Int, want: Float): Src? {
        if (f.extension.equals("exr", true)) {
            val c = exrChannelsFor(pass)
            var h = Native.nLoadExr(f.path, c[0], c[1], c[2], c[3]); if (h == 0L) return null
            var w = Native.nWidth(h)
            while (w / 2f >= want && w > 32) { val n = Native.nDown2(h); Native.nFree(h); h = n; w = Native.nWidth(h) }
            return Src(h, w, Native.nHeight(h))
        }
        val o = BitmapFactory.Options().apply { inSampleSize = sampleFor(natW.coerceAtLeast(1), want); inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val bmp = BitmapFactory.decodeFile(f.path, o) ?: return null
        val h = Native.nCreate(bmp.width, bmp.height, 4)
        val ok = Native.nFromBitmap(h, bmp); val w = bmp.width; val hh = bmp.height; bmp.recycle()
        if (!ok) { Native.nFree(h); return null }
        return Src(h, w, hh)
    }

    /** Cached source buffer for a layer at a frame.  The handle belongs to the cache: clone before editing. */
    fun source(l: Layer, frame: Int, scale: Float): Src? {
        val want = max(16f, l.natW * abs(l.sx.at(frame.toFloat())) * scale)
        val sf = l.srcStart + ((frame - l.inF) * l.speed).roundToInt()
        val smp = sampleFor(max(1, l.natW), want)
        when (l.type) {
            LT.SOLID -> {
                val key = "s:${l.id}:${l.color}:$scale"; get(key)?.let { return it }
                val w = max(2, (p.w * scale).roundToInt()); val h = max(2, (p.h * scale).roundToInt())
                val b = Native.nCreate(w, h, 4)
                Native.nFill(b, srgbToLin(Color.red(l.color) / 255f), srgbToLin(Color.green(l.color) / 255f), srgbToLin(Color.blue(l.color) / 255f), Color.alpha(l.color) / 255f)
                return put(key, b, w, h)
            }
            LT.TEXT, LT.SHAPE -> {
                val key = "t:${l.id}:${l.text}:${l.color}:${l.shape}:$scale:${l.natW}x${l.natH}"; get(key)?.let { return it }
                val w = max(2, (l.natW * scale).roundToInt()); val h = max(2, (l.natH * scale).roundToInt())
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val cv = Canvas(bmp)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = l.color }
                if (l.type == LT.SHAPE) {
                    val m = min(w, h) * 0.1f
                    if (l.shape == 0) cv.drawRoundRect(RectF(m, m, w - m, h - m), m * 0.5f, m * 0.5f, paint) else cv.drawOval(RectF(m, m, w - m, h - m), paint)
                } else {
                    paint.textSize = h * 0.16f; paint.textAlign = Paint.Align.CENTER; paint.isFakeBoldText = true
                    val lines = l.text.split("\n"); var y = h / 2f - (lines.size - 1) * paint.textSize * 0.6f + paint.textSize * 0.35f
                    for (ln in lines) { cv.drawText(ln, w / 2f, y, paint); y += paint.textSize * 1.2f }
                }
                val b = Native.nCreate(w, h, 4); Native.nFromBitmap(b, bmp); bmp.recycle(); return put(key, b, w, h)
            }
            LT.IMAGE -> {
                val key = "i:${l.id}:$smp:${l.exrPass}:${l.src.hashCode()}"; get(key)?.let { return it }
                val s = loadFile(File(l.src), l.exrPass, l.natW, want) ?: return null; return put(key, s.h, s.w, s.hh)
            }
            LT.SEQ -> {
                val files = seq(l); if (files.isEmpty()) return null
                val i = sf.coerceIn(0, files.size - 1)
                val key = "q:${l.id}:$i:$smp:${l.exrPass}"; get(key)?.let { return it }
                val s = loadFile(files[i], l.exrPass, l.natW, want) ?: return null; return put(key, s.h, s.w, s.hh)
            }
            LT.VIDEO -> {
                val key = "v:${l.id}:$sf:$smp"; get(key)?.let { return it }
                val us0 = (sf / p.fps * 1_000_000L).toLong().coerceAtLeast(0)
                decoder(l)?.let { d ->
                    val dw = max(2, l.natW / smp); val dh = max(2, l.natH / smp)
                    val nb = try { d.frame(us0, (1_000_000L / p.fps).toLong(), dw, dh) } catch (e: Throwable) { decoders.remove(l.id)?.release(); noDecoder.add(l.id); 0L }
                    if (nb != 0L) return put(key, nb, dw, dh)
                }
                val r = retrievers.getOrPut(l.id) { MediaMetadataRetriever().also { it.setDataSource(l.src) } }
                val us = (sf / p.fps * 1_000_000L).toLong().coerceAtLeast(0)
                val tw = max(2, l.natW / smp); val th = max(2, l.natH / smp)
                var bmp: Bitmap? = try {
                    if (Build.VERSION.SDK_INT >= 27) r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST, tw, th) else r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST)
                } catch (e: Exception) { null }
                if (bmp == null) return null
                if (bmp.config != Bitmap.Config.ARGB_8888) bmp = bmp.copy(Bitmap.Config.ARGB_8888, false) ?: return null
                val b = Native.nCreate(bmp.width, bmp.height, 4); val ok = Native.nFromBitmap(b, bmp); val w = bmp.width; val hh = bmp.height; bmp.recycle()
                if (!ok) { Native.nFree(b); return null }
                return put(key, b, w, hh)
            }
        }
        return null
    }

    private fun rotoFile(l: Layer, sf: Int, excl: Boolean = false) = File(Repo.roto(ctx, p.id), if (excl) "${l.id}_x$sf.png" else "${l.id}_$sf.png")
    /** Matte for a frame: the subject matte (roto / AI), or with excl=true the "remove these objects" matte. 0 if none. */
    fun rotoMatte(l: Layer, frame: Int, w: Int, h: Int, excl: Boolean = false): Long {
        val sf = l.srcStart + ((frame - l.inF) * l.speed).roundToInt()
        val f = rotoFile(l, sf, excl); if (!f.exists()) return 0L
        val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }) ?: return 0L
        val m = Native.nMatteFromBitmap(bmp); bmp.recycle()
        if (m != 0L && (Native.nWidth(m) != w || Native.nHeight(m) != h)) { val r = Native.nResizeMatte(m, w, h); Native.nFree(m); return r }
        return m
    }
    fun saveRoto(l: Layer, frame: Int, matte: Long, excl: Boolean = false) {
        val sf = l.srcStart + ((frame - l.inF) * l.speed).roundToInt()
        val bmp = Bitmap.createBitmap(Native.nWidth(matte), Native.nHeight(matte), Bitmap.Config.ARGB_8888)
        Native.nMatteToBitmap(matte, bmp)
        rotoFile(l, sf, excl).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }; bmp.recycle()
    }
    fun hasRoto(l: Layer, frame: Int, excl: Boolean = false) = rotoFile(l, l.srcStart + ((frame - l.inF) * l.speed).roundToInt(), excl).exists()

    // ------------------------------------------------------------------ geometry
    private fun trackSim(l: Layer, frame: Int): FloatArray? {
        if (l.linkTrack.isEmpty()) return null
        val t = p.tracks.firstOrNull { it.id == l.linkTrack } ?: return null
        val ref = t.frames[t.startFrame] ?: return null; val cur = t.frames[frame] ?: return null
        val n = min(ref.size, cur.size); if (n < 2) return null
        val s = Native.nSimilarity(ref.copyOf(n), cur.copyOf(n)); val c = cos(s[1]) * s[0]; val sn = sin(s[1]) * s[0]
        val m = floatArrayOf(c, -sn, s[2], sn, c, s[3], 0f, 0f, 1f)
        return if (l.linkMode == 1) M3.inv(m) else m
    }
    private fun rad(d: Float) = Math.toRadians(d.toDouble()).toFloat()
    private fun localM(l: Layer, t: Float): FloatArray = M3.mul(M3.tr(l.px.at(t), l.py.at(t)), M3.mul(M3.rot(rad(l.rot.at(t))),
        M3.mul(M3.sc(l.sx.at(t), l.sy.at(t)), M3.tr(-l.ax.at(t), -l.ay.at(t)))))
    fun parentOf(l: Layer): Layer? = if (l.parent.isEmpty()) null else p.layer(l.parent)
    /** True when [x] is [ancestor] or sits anywhere below it in the parent chain. */
    fun isDescendant(x: Layer, ancestor: Layer): Boolean { var c: Layer? = x; var n = 0; while (c != null && n++ < 64) { if (c.id == ancestor.id) return true; c = parentOf(c) }; return false }
    fun depthOf(l: Layer): Int { var c = parentOf(l); var n = 0; while (c != null && n < 16) { n++; c = parentOf(c) }; return n }
    /** Layer's natural pixels -> project pixels: own transform, then every ancestor's, then its track (hierarchical parenting). */
    fun worldNat(l: Layer, t: Float, withTrack: Boolean = true, depth: Int = 0): FloatArray {
        var m = localM(l, t)
        val par = parentOf(l)
        if (par != null && depth < 16) m = M3.mul(worldNat(par, t, true, depth + 1), m)
        if (withTrack) trackSim(l, t.roundToInt())?.let { m = M3.mul(it, m) }
        return m
    }
    /** Matrix of the parent's space (identity when there is no parent). */
    fun parentWorld(l: Layer, t: Float): FloatArray = parentOf(l)?.let { worldNat(it, t) } ?: M3.id()
    /** Buffer pixels -> project pixels (no preview scale). */
    fun bufToProject(l: Layer, frame: Int, bw: Int, bh: Int, withTrack: Boolean = true): FloatArray {
        var m = M3.mul(worldNat(l, frame.toFloat(), withTrack), M3.sc(l.natW.toFloat() / bw, l.natH.toFloat() / bh))
        pinMatrix(l, frame, bw, bh)?.let { m = it }
        return m
    }
    private fun pinMatrix(l: Layer, frame: Int, bw: Int, bh: Int): FloatArray? {
        val e = l.effects.firstOrNull { it.type == "pin" && it.enabled } ?: return null
        val tr = p.tracks.firstOrNull { it.id == e.ref } ?: return null
        val cur = tr.frames[frame] ?: return null; if (cur.size < 8) return null
        val src = floatArrayOf(0f, 0f, bw.toFloat(), 0f, bw.toFloat(), bh.toFloat(), 0f, bh.toFloat())
        val h = Native.nHomography(src, cur.copyOf(8)); return if (h.size == 9) h else null
    }
    private fun maskPts(m: Mask, t: Float, bw: Int, bh: Int): FloatArray {
        val fl = m.flatten(); val n = fl.size / 2; var cx = 0f; var cy = 0f
        val px = FloatArray(n * 2) { if (it % 2 == 0) fl[it] * bw else fl[it] * bh }
        for (i in 0 until n) { cx += px[2 * i]; cy += px[2 * i + 1] }; cx /= max(1, n); cy /= max(1, n)
        val s = m.scale.at(t); val r = Math.toRadians(m.rot.at(t).toDouble()).toFloat(); val co = cos(r); val si = sin(r)
        val ox = m.ox.at(t) * bw; val oy = m.oy.at(t) * bh
        val o = FloatArray(n * 2)
        for (i in 0 until n) {
            val dx = (px[2 * i] - cx) * s; val dy = (px[2 * i + 1] - cy) * s
            o[2 * i] = cx + dx * co - dy * si + ox; o[2 * i + 1] = cy + dx * si + dy * co + oy
        }
        return o
    }
    private fun applyMasks(l: Layer, work: Long, bw: Int, bh: Int, t: Float) {
        val ms = l.masks.toList(); if (ms.none { it.pts.size >= 6 }) return
        val mask = Native.nCreate(bw, bh, 1)
        if (ms.first().mode != 0) Native.nFill(mask, 1f, 1f, 1f, 1f)
        for (m in ms) if (m.pts.size >= 6) Native.nMaskPoly(mask, maskPts(m, t, bw, bh), m.feather * bw / max(1, l.natW), m.invert, m.mode)
        Native.nMultiplyAlpha(work, mask, false); Native.nFree(mask)
    }

    // ------------------------------------------------------------------ effects
    private fun depthFor(l: Layer, e: Effect, work: Long, frame: Int, scale: Float, bw: Int, bh: Int): Long {
        val dl = p.layer(l.depthRef.ifEmpty { e.ref })
        if (dl != null) {
            val s = source(dl, frame, scale)
            if (s != null) {
                var ch = Native.nChannel(s.h, 0)
                if (s.w != bw || s.hh != bh) { val r = Native.nResizeMatte(ch, bw, bh); Native.nFree(ch); ch = r }
                if (dl.exrPass != "RGBA") Native.nNormalize(ch, false)
                return ch
            }
        }
        val ai = DepthAi.depthBuf(ctx, work, bw, bh, "${l.id}:$frame")
        if (ai != 0L) return ai
        return Native.nDepthGen(work, floatArrayOf(1f, 0.6f, 0.3f, 0f, max(4f, bw / 120f)))
    }
    /** Depth of a layer's source picture (AI model, or classical fallback), as a 1-channel buffer.  Caller frees. */
    fun depthOfLayer(l: Layer, frame: Int, scale: Float): Long {
        val s = source(l, frame, scale) ?: return 0L
        val ai = DepthAi.depthBuf(ctx, s.h, s.w, s.hh, "${l.id}:$frame")
        return if (ai != 0L) ai else Native.nDepthGen(s.h, floatArrayOf(1f, 0.6f, 0.3f, 0f, max(4f, s.w / 120f)))
    }
    fun gradeParams(e: Effect, t: Float): FloatArray {
        val a = FloatArray(16 + 1024)
        a[0] = e.p("ev", t); a[1] = e.p("temp", t); a[2] = e.p("tint", t); a[3] = e.p("con", t); a[4] = e.p("sat", t)
        a[5] = e.p("liftr", t); a[6] = e.p("liftg", t); a[7] = e.p("liftb", t)
        a[8] = e.p("gamr", t); a[9] = e.p("gamg", t); a[10] = e.p("gamb", t)
        a[11] = e.p("gainr", t); a[12] = e.p("gaing", t); a[13] = e.p("gainb", t); a[14] = e.p("mix", t)
        for (k in 0 until 4) curveLut(e.curves[k]).copyInto(a, 16 + 256 * k)
        return a
    }
    /** Runs the effect stack on `work` (in place).  `natScale` = buffer pixels per natural pixel. */
    private fun applyEffects(l: Layer, work: Long, frame: Int, scale: Float, matte: Long) {
        val t = frame.toFloat(); val bw = Native.nWidth(work); val bh = Native.nHeight(work)
        val bs = bw.toFloat() / max(1, l.natW)
        for (e in l.effects.toList()) {
            if (!e.enabled) continue
            when (e.type) {
                "key" -> {
                    val f = floatArrayOf(e.p("screen", t).roundToInt().toFloat(), e.p("tol", t), e.p("cb", t), e.p("cw", t), e.p("despill", t),
                        max(1f, e.p("band", t) * bs), (e.p("refine", t) * bs).roundToInt().toFloat(), e.p("eps", t), (e.p("despeckle", t) * bs).roundToInt().toFloat(), e.p("view", t).roundToInt().toFloat(),
                        if (e.p("custom", t) > 0.5f) 1f else 0f, e.p("sr", t), e.p("sg", t), e.p("sb", t), e.p("hair", t), e.p("mblur", t))
                    val tmp = e.p("temporal", t)
                    val prev = if (tmp > 0.01f && frame - 1 >= l.inF && (!playback || cached(l, frame - 1, scale))) source(l, frame - 1, scale) else null
                    if (prev != null && prev.w == bw && prev.hh == bh) {
                        val ph = if (l.roto) rotoMatte(l, frame - 1, bw, bh) else 0L
                        Native.nKeyTemporal(work, if (l.roto) matte else 0L, f, prev.h, ph, tmp)
                        if (ph != 0L) Native.nFree(ph)
                    } else Native.nEffect(work, 1, f, if (l.roto) matte else 0L)
                }
                "gauss" -> Native.nEffect(work, 2, floatArrayOf(e.p("sigma", t) * bs, e.p("kind", t).roundToInt().toFloat()), 0L)
                "lens" -> {
                    val d = depthFor(l, e, work, frame, scale, bw, bh)
                    Native.nEffect(work, 3, floatArrayOf(e.p("focus", t), e.p("dof", t), e.p("fall", t), e.p("maxr", t) * bs, e.p("blades", t).roundToInt().toFloat(), e.p("rot", t), e.p("hl", t), e.p("samples", t), e.p("kind", t).roundToInt().toFloat()), d)
                    Native.nFree(d)
                }
                "dgauss" -> {
                    val d = depthFor(l, e, work, frame, scale, bw, bh)
                    Native.nEffect(work, 4, floatArrayOf(e.p("focus", t), e.p("dof", t), e.p("fall", t), e.p("sigma", t) * bs), d); Native.nFree(d)
                }
                "grade" -> Native.nEffect(work, 5, gradeParams(e, t), 0L)
                "lut" -> if (e.ref.isNotEmpty()) Native.nApplyLut(work, e.ref, e.p("amount", t))
                "distort" -> Native.nEffect(work, 6, floatArrayOf(e.p("k1", t), e.p("k2", t), e.p("k3", t), e.p("p1", t), e.p("p2", t), e.p("cx", t), e.p("cy", t), e.p("zoom", t), e.p("ca", t), e.p("mode", t)), 0L)
                "dirblur" -> Native.nEffect(work, 7, floatArrayOf(e.p("angle", t), e.p("len", t) * bs), 0L)
                "vecblur" -> {
                    val nx = source(l, frame + 1, scale)
                    if (nx != null && nx.w == bw && nx.hh == bh) { val c = Native.nClone(nx.h); Native.nEffect(work, 8, floatArrayOf(e.p("shutter", t), e.p("samples", t)), c); Native.nFree(c) }
                }
            }
        }
    }

    // ------------------------------------------------------------------ effect-result cache
    private fun rotoStamp(l: Layer, frame: Int, excl: Boolean): Long { val f = rotoFile(l, l.srcStart + ((frame - l.inF) * l.speed).roundToInt(), excl); return if (f.exists()) f.lastModified() xor f.length() else 0L }
    /** Everything that decides the pixels of a layer after effects + mattes + masks, but nothing about its transform.
     *  Moving, scaling or fading a keyed layer, or editing another layer, therefore reuses the finished result instead of re-keying. */
    private fun fxSig(l: Layer, s: Src, frame: Int, scale: Float, t: Float): String {
        val sb = StringBuilder(s.key).append('|').append(s.w).append('x').append(s.hh).append('|')
        for (e in l.effects.toList()) {
            if (!e.enabled) continue
            sb.append(e.type).append(':').append(e.ref).append(':')
            for (pd in Fx.def(e.type).params) sb.append(e.p(pd.key, t)).append(',')
            if (e.type == "grade") for (c in e.curves) sb.append(c.contentHashCode()).append(',')
            when (e.type) {
                "lens", "dgauss" -> { sb.append(l.depthRef).append(Prefs.aiDepth); p.layer(l.depthRef.ifEmpty { e.ref })?.let { dl -> source(dl, frame, scale)?.key?.let { sb.append(it) } } }
                "vecblur" -> source(l, frame + 1, scale)?.key?.let { sb.append(it) }
                "key" -> if (e.p("temporal", t) > 0.01f && frame - 1 >= l.inF) { source(l, frame - 1, scale)?.key?.let { sb.append(it) }; if (l.roto) sb.append(rotoStamp(l, frame - 1, false)) }
            }
            sb.append(';')
        }
        if (l.roto) sb.append("r").append(rotoStamp(l, frame, false))
        sb.append("x").append(rotoStamp(l, frame, true))
        for (m in l.masks.toList()) {
            sb.append("m").append(m.flatten().contentHashCode()).append(m.feather).append(m.invert).append(m.mode)
                .append(m.ox.at(t)).append(m.oy.at(t)).append(m.scale.at(t)).append(m.rot.at(t))
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------ frame
    /** Returns a native comp buffer (caller frees). */
    fun render(frame: Int, scale: Float): Long {
        if (wantInvalidate) doInvalidate()
        val W = max(2, (p.w * scale).roundToInt() and 1.inv()); val H = max(2, (p.h * scale).roundToInt() and 1.inv())
        val sx = W.toFloat() / p.w; val sy = H.toFloat() / p.h
        val comp = Native.nCreate(W, H, 4)
        Native.nFill(comp, srgbToLin(Color.red(p.bg) / 255f), srgbToLin(Color.green(p.bg) / 255f), srgbToLin(Color.blue(p.bg) / 255f), Color.alpha(p.bg) / 255f)
        val t = frame.toFloat()
        for (l in p.layers.toList()) {
            if (!l.visible || frame < l.inF || frame >= l.outF) continue
            if (l.type == LT.ADJ) {
                val tmp = Native.nClone(comp); applyEffects(l, tmp, frame, scale, 0L)
                Native.nBlend(comp, tmp, M3.id(), l.op.at(t).coerceIn(0f, 1f), 0, 0L); Native.nFree(tmp); continue
            }
            val s0 = source(l, frame, scale) ?: continue
            // Layers with nothing to apply are blended straight from the cached source: no copy at all.
            val needFx = l.effects.any { it.enabled && it.type != "pin" } || (l.roto && hasRoto(l, frame)) || l.masks.any { it.pts.size >= 6 } || hasRoto(l, frame, true)
            var work = s0.h
            if (needFx) {
                val fk = "fx:${l.id}:" + fxSig(l, s0, frame, scale, t)
                val hit = get(fk)
                if (hit != null) work = hit.h
                else {
                    val s = source(l, frame, scale) ?: continue   // fxSig may have evicted s0; fetch again
                    val w = Native.nClone(s.h)
                    val matte = if (l.roto) rotoMatte(l, frame, s.w, s.hh) else 0L
                    applyEffects(l, w, frame, scale, matte)
                    if (l.roto && matte != 0L && l.effects.none { it.type == "key" && it.enabled }) Native.nMultiplyAlpha(w, matte, false)
                    if (matte != 0L) Native.nFree(matte)
                    val ex = rotoMatte(l, frame, s.w, s.hh, true)
                    if (ex != 0L) { Native.nMultiplyAlpha(w, ex, true); Native.nFree(ex) }   // objects the user clicked to remove
                    applyMasks(l, w, s.w, s.hh, t)
                    work = put(fk, w, s.w, s.hh).h   // the cache owns it from here on
                }
            }
            val sw = Native.nWidth(work); val shh = Native.nHeight(work)
            val opacity = l.op.at(t).coerceIn(0f, 1f)
            fun inv(f: Float): FloatArray? = M3.inv(M3.mul(M3.sc(sx, sy), bufToProject(l, f.roundToInt(), sw, shh)))
            val moving = l.motionBlur && (l.px.animated() || l.py.animated() || l.rot.animated() || l.sx.animated() || l.sy.animated() || l.linkTrack.isNotEmpty() || l.parent.isNotEmpty())
            if (moving) {
                val f0 = t - l.shutter * 0.5f; val f1 = t + l.shutter * 0.5f
                // matrices evaluated at fractional frames: reuse the nearest-frame track, animated props (and parents) are continuous
                fun mAt(f: Float): FloatArray? {
                    val full = M3.mul(worldNat(l, f), M3.sc(l.natW.toFloat() / sw, l.natH.toFloat() / shh))
                    return M3.inv(M3.mul(M3.sc(sx, sy), full))
                }
                val a = M3.apply(M3.inv(mAt(f0) ?: M3.id()) ?: M3.id(), sw / 2f, shh / 2f); val b = M3.apply(M3.inv(mAt(f1) ?: M3.id()) ?: M3.id(), sw / 2f, shh / 2f)
                val disp = hypot(a[0] - b[0], a[1] - b[1])
                val k = (disp / 2f).toInt().coerceIn(2, 24)
                val acc = Native.nCreate(W, H, 4)
                for (i in 0 until k) { val f = f0 + (f1 - f0) * (i + 0.5f) / k; mAt(f)?.let { Native.nBlend(acc, work, it, 1f / k, 1, 0L) } }
                Native.nBlend(comp, acc, M3.id(), opacity, l.blend, 0L); Native.nFree(acc)
            } else {
                inv(t)?.let { Native.nBlend(comp, work, it, opacity, l.blend, 0L) }
            }
        }
        return comp
    }
}
