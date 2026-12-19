package app.anora2d

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * On-device neural video matting (Robust Video Matting, ONNX).  The network is recurrent: it carries hidden state from frame
 * to frame, which is what gives it temporal context (stable hair / edges, no flicker).  The model file is bundled by the
 * build (see workflow) or imported by the user; nothing is downloaded at run time.
 */
object Ai {
    const val ASSET = "models/rvm_mobilenetv3_fp32.onnx"
    fun modelFile(ctx: Context): File = File(File(ctx.filesDir, "models").also { it.mkdirs() }, "matting.onnx")
    fun hasModel(ctx: Context): Boolean = modelFile(ctx).exists() || (try { ctx.assets.list("models")?.isNotEmpty() == true } catch (e: Exception) { false })
    fun available(ctx: Context): Boolean {
        val f = modelFile(ctx); if (f.exists() && f.length() > 1000) return true
        return try { ctx.assets.open(ASSET).use { i -> f.outputStream().use { i.copyTo(it) } }; true } catch (e: Exception) { f.delete(); false }
    }

    const val URL = "https://github.com/PeterL1n/RobustVideoMatting/releases/download/v1.0.0/rvm_mobilenetv3_fp32.onnx"
    /** One-time download of the matting model; after this the app works fully offline. */
    fun download(ctx: Context, onProgress: (Float) -> Unit) {
        val tmp = File(modelFile(ctx).path + ".part")
        val c = java.net.URL(URL).openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 30000; c.instanceFollowRedirects = true
        c.inputStream.use { i -> tmp.outputStream().use { o -> val total = c.contentLengthLong.coerceAtLeast(1); var n = 0L; val b = ByteArray(65536)
            while (true) { val r = i.read(b); if (r < 0) break; o.write(b, 0, r); n += r; onProgress((n.toFloat() / total).coerceIn(0f, 1f)) } } }
        if (tmp.length() < 1000) { tmp.delete(); throw IllegalStateException("download incomplete") }
        modelFile(ctx).delete(); tmp.renameTo(modelFile(ctx))
    }

    class Matter(ctx: Context) : AutoCloseable {
        private val env = OrtEnvironment.getEnvironment()
        private val sess: OrtSession
        private val states = arrayOfNulls<FloatArray>(4)
        private val shapes = arrayOfNulls<LongArray>(4)
        init {
            val o = OrtSession.SessionOptions()
            o.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 6))
            sess = env.createSession(modelFile(ctx).path, o)
        }
        private fun mk(data: FloatArray, shape: LongArray): OnnxTensor {
            val bb = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()); val fb = bb.asFloatBuffer(); fb.put(data); fb.rewind()
            return OnnxTensor.createTensor(env, fb, shape)
        }
        /** planar: CHW float RGB 0..1.  Returns the alpha matte (w*h floats). */
        fun run(planar: FloatArray, w: Int, h: Int, ratio: Float = 1f): FloatArray {
            val tensors = ArrayList<OnnxTensor>(); val inputs = HashMap<String, OnnxTensor>()
            try {
                for (n in sess.inputNames) {
                    val t = when {
                        n.startsWith("src") -> mk(planar, longArrayOf(1, 3, h.toLong(), w.toLong()))
                        n.contains("downsample") -> mk(floatArrayOf(ratio), longArrayOf(1))
                        n.length >= 3 && n[0] == 'r' && n[1].isDigit() && n.endsWith("i") -> { val i = (n[1] - '1').coerceIn(0, 3); mk(states[i] ?: floatArrayOf(0f), shapes[i] ?: longArrayOf(1, 1, 1, 1)) }
                        else -> throw IllegalStateException("Unsupported model input: $n")
                    }
                    tensors.add(t); inputs[n] = t
                }
                var pha: FloatArray? = null
                sess.run(inputs).use { res ->
                    for (entry in res) {
                        val t = entry.value as? OnnxTensor ?: continue
                        val fb = t.floatBuffer; val arr = FloatArray(fb.remaining()); fb.get(arr)
                        val key = entry.key
                        if (key.contains("pha")) pha = arr
                        else if (key.length >= 3 && key[0] == 'r' && key[1].isDigit() && key.endsWith("o")) { val i = (key[1] - '1').coerceIn(0, 3); states[i] = arr; shapes[i] = t.info.shape }
                    }
                }
                return pha ?: throw IllegalStateException("Model has no alpha output")
            } finally { tensors.forEach { it.close() } }
        }
        override fun close() { try { sess.close() } catch (e: Exception) {} }
    }
}

/**
 * Depth Anything V2 Small (Apache-2.0, ONNX) - the default depth source for depth of field.  Output convention matches the
 * classical generator: 0 = near, 1 = far.  Weights are bundled by the build; nothing is downloaded at run time.
 */
object DepthAi {
    const val ASSET = "models/depth_anything_v2_small.onnx"
    private fun modelFile(ctx: Context): File = File(File(ctx.filesDir, "models").also { it.mkdirs() }, "depth.onnx")
    fun available(ctx: Context): Boolean {
        val f = modelFile(ctx); if (f.exists() && f.length() > 1000) return true
        return try { ctx.assets.open(ASSET).use { i -> f.outputStream().use { i.copyTo(it) } }; true } catch (e: Exception) { f.delete(); false }
    }
    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private var sess: OrtSession? = null
    private var lo = Float.NaN; private var hi = Float.NaN
    private val cache = object : LinkedHashMap<String, FloatArray>(16, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, FloatArray>?) = size > 12 }
    private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f); private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    @Synchronized private fun infer(ctx: Context, planar: FloatArray, w: Int, h: Int, temporal: Boolean): FloatArray {
        val sn = sess ?: run { val o = OrtSession.SessionOptions(); o.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 6)); env.createSession(modelFile(ctx).path, o).also { sess = it } }
        val plane = w * h
        for (k in 0 until 3) for (i in 0 until plane) planar[k * plane + i] = (planar[k * plane + i] - MEAN[k]) / STD[k]
        val bb = ByteBuffer.allocateDirect(planar.size * 4).order(ByteOrder.nativeOrder()); bb.asFloatBuffer().put(planar)
        val t = OnnxTensor.createTensor(env, bb.asFloatBuffer().also { it.rewind() }, longArrayOf(1, 3, h.toLong(), w.toLong()))
        try {
            sn.run(mapOf(sn.inputNames.first() to t)).use { res ->
                val ot = res.get(0) as OnnxTensor; val fb = ot.floatBuffer; val raw = FloatArray(fb.remaining()); fb.get(raw)
                if (raw.size != plane) throw IllegalStateException("Unexpected depth output size ${raw.size}")
                var mn = Float.MAX_VALUE; var mx = -Float.MAX_VALUE; for (v in raw) { if (v < mn) mn = v; if (v > mx) mx = v }
                if (temporal && !lo.isNaN()) { lo = lo * 0.7f + mn * 0.3f; hi = hi * 0.7f + mx * 0.3f } else { lo = mn; hi = mx }   // steady range between video frames
                val inv = 1f / (hi - lo).coerceAtLeast(1e-6f)
                return FloatArray(plane) { 1f - ((raw[it] - lo) * inv).coerceIn(0f, 1f) }   // model gives near = large; engine wants near = 0
            }
        } finally { t.close() }
    }

    /** Native 1-channel depth buffer (w x hh) for the picture in native buffer [h], or 0 if the model is unavailable. */
    fun depthBuf(ctx: Context, h: Long, w: Int, hh: Int, key: String, temporal: Boolean = true): Long {
        if (!Prefs.aiDepth || !available(ctx)) return 0L
        return try {
            val longSide = if (Prefs.tier >= 2) 700f else 518f; val sc = longSide / max(w, hh)
            val mw = max(14, ((w * sc) / 14f).roundToInt() * 14); val mh = max(14, ((hh * sc) / 14f).roundToInt() * 14)
            val ck = "$key:$mw"
            val d = synchronized(cache) { cache[ck] } ?: infer(ctx, Native.nToPlanar(h, mw, mh), mw, mh, temporal).also { synchronized(cache) { cache[ck] = it } }
            val m = Native.nMatteFromFloats(d, mw, mh); val full = Native.nResizeMatte(m, w, hh); Native.nFree(m); full
        } catch (e: Throwable) { 0L }
    }
    fun clearCache() { synchronized(cache) { cache.clear() }; lo = Float.NaN; hi = Float.NaN }
}
