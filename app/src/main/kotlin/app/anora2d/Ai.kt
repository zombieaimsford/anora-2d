package app.anora2d

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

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
