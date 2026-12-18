package app.anora2d

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/** Minimal lossless 16-bit grayscale PNG writer (Android's Bitmap/BitmapFactory only handle 8 bits per channel). */
object Png16 {
    fun write(file: File, w: Int, h: Int, v: FloatArray) {
        val raw = ByteArrayOutputStream(h * (w * 2 + 1))
        val line = ByteArray(w * 2)
        for (y in 0 until h) {
            for (x in 0 until w) { val q = (v[y * w + x].coerceIn(0f, 1f) * 65535f + 0.5f).toInt(); line[2 * x] = (q ushr 8).toByte(); line[2 * x + 1] = q.toByte() }
            raw.write(0); raw.write(line)
        }
        val z = ByteArrayOutputStream(); DeflaterOutputStream(z, Deflater(6)).use { it.write(raw.toByteArray()) }
        DataOutputStream(file.outputStream().buffered()).use { o ->
            o.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            fun chunk(type: String, data: ByteArray) { o.writeInt(data.size); val t = type.toByteArray(); o.write(t); o.write(data)
                val c = CRC32(); c.update(t); c.update(data); o.writeInt(c.value.toInt()) }
            val ihdr = ByteArrayOutputStream(); DataOutputStream(ihdr).apply { writeInt(w); writeInt(h); writeByte(16); writeByte(0); writeByte(0); writeByte(0); writeByte(0) }
            chunk("IHDR", ihdr.toByteArray()); chunk("IDAT", z.toByteArray()); chunk("IEND", ByteArray(0))
        }
    }
}
