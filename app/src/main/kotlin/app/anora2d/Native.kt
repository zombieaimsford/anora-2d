package app.anora2d

import android.graphics.Bitmap

/** JNI surface of the C++ compositing engine (see src/main/cpp). Handles are native Buf pointers. */
object Native {
    init { System.loadLibrary("anora") }

    @JvmStatic external fun nSetThreads(n: Int)
    @JvmStatic external fun nCreate(w: Int, h: Int, c: Int): Long
    @JvmStatic external fun nFree(h: Long)
    @JvmStatic external fun nClone(h: Long): Long
    @JvmStatic external fun nWidth(h: Long): Int
    @JvmStatic external fun nHeight(h: Long): Int
    @JvmStatic external fun nFill(h: Long, r: Float, g: Float, b: Float, a: Float)
    @JvmStatic external fun nDown2(h: Long): Long
    @JvmStatic external fun nFromBitmap(h: Long, bmp: Bitmap): Boolean
    @JvmStatic external fun nToBitmap(h: Long, bmp: Bitmap, exposure: Float): Boolean
    @JvmStatic external fun nToYuv(h: Long, y: java.nio.ByteBuffer, ys: Int, u: java.nio.ByteBuffer, us: Int, up: Int, v: java.nio.ByteBuffer, vs: Int, vp: Int)
    @JvmStatic external fun nExrChannels(path: String): Array<String>
    @JvmStatic external fun nLoadExr(path: String, r: String, g: String, b: String, a: String): Long
    @JvmStatic external fun nSaveExr(h: Long, path: String, half: Boolean): Boolean
    @JvmStatic external fun nLastError(): String
    @JvmStatic external fun nBlend(dst: Long, src: Long, inv: FloatArray, opacity: Float, mode: Int, mask: Long)
    @JvmStatic external fun nMaskPoly(mask: Long, pts: FloatArray, feather: Float, invert: Boolean, mode: Int)
    @JvmStatic external fun nMultiplyAlpha(img: Long, matte: Long, invert: Boolean)
    @JvmStatic external fun nResizeMatte(h: Long, w: Int, hh: Int): Long
    @JvmStatic external fun nMatteToBitmap(h: Long, bmp: Bitmap): Boolean
    @JvmStatic external fun nMatteFromBitmap(bmp: Bitmap): Long
    @JvmStatic external fun nChannel(h: Long, ch: Int): Long
    @JvmStatic external fun nNormalize(h: Long, invert: Boolean)
    @JvmStatic external fun nEffect(h: Long, id: Int, params: FloatArray, aux: Long)
    @JvmStatic external fun nDepthGen(h: Long, params: FloatArray): Long
    @JvmStatic external fun nGrayView(depth: Long): Long
    @JvmStatic external fun nTrack(a: Long, b: Long, pts: FloatArray, guess: FloatArray?, win: Int, levels: Int): FloatArray
    @JvmStatic external fun nPyrBuild(h: Long, levels: Int): Long
    @JvmStatic external fun nPyrFree(p: Long)
    @JvmStatic external fun nTrackPyr(a: Long, b: Long, pts: FloatArray, guess: FloatArray?, win: Int): FloatArray
    @JvmStatic external fun nGuide(img: Long, matte: Long, r: Int, eps: Float)
    @JvmStatic external fun nSimilarity(a: FloatArray, b: FloatArray): FloatArray
    @JvmStatic external fun nHomography(s: FloatArray, d: FloatArray): FloatArray
    @JvmStatic external fun nRotoSeg(h: Long, fg: FloatArray, bg: FloatArray, edge: Float, refine: Float): Long
    @JvmStatic external fun nRotoProp(prev: Long, next: Long, alpha: Long, band: Float, refine: Float): Long
    @JvmStatic external fun nScope(h: Long, kind: Int, out: IntArray, w: Int, hh: Int)
    @JvmStatic external fun nKeyTemporal(h: Long, hint: Long, params: FloatArray, prev: Long, prevHint: Long, strength: Float)
    @JvmStatic external fun nSample(h: Long, x: Float, y: Float, rad: Int): FloatArray
    @JvmStatic external fun nObjectSelect(h: Long, x: Float, y: Float, r: Float, keep: Long): Long
    @JvmStatic external fun nUnion(a: Long, b: Long)
    @JvmStatic external fun nApplyLut(h: Long, path: String, amount: Float): Boolean
    @JvmStatic external fun nExportCube(params: FloatArray, n: Int, path: String): Boolean
    @JvmStatic external fun nToPlanar(h: Long, w: Int, hh: Int): FloatArray
    @JvmStatic external fun nGetChannel(h: Long, ch: Int): FloatArray
    @JvmStatic external fun nMatteFromFloats(data: FloatArray, w: Int, hh: Int): Long
    @JvmStatic external fun nBench(): Float
    @JvmStatic external fun nYuvToBitmap(bmp: Bitmap, y: java.nio.ByteBuffer, ys: Int, yp: Int, u: java.nio.ByteBuffer, us: Int, up: Int, v: java.nio.ByteBuffer, vs: Int, vp: Int,
                                     hi: Int, cropL: Int, cropT: Int, sw: Int, sh: Int, rot: Int): Boolean
    @JvmStatic external fun nYuvToYuv(y: java.nio.ByteBuffer, ys: Int, yp: Int, u: java.nio.ByteBuffer, us: Int, up: Int, v: java.nio.ByteBuffer, vs: Int, vp: Int,
                                     hi: Int, cropL: Int, cropT: Int, sw: Int, sh: Int, rot: Int,
                                     oy: java.nio.ByteBuffer, oys: Int, ou: java.nio.ByteBuffer, ous: Int, oup: Int, ov: java.nio.ByteBuffer, ovs: Int, ovp: Int, dw: Int, dh: Int): Boolean
    @JvmStatic external fun nFromYuv(h: Long, y: java.nio.ByteBuffer, ys: Int, yp: Int, u: java.nio.ByteBuffer, us: Int, up: Int, v: java.nio.ByteBuffer, vs: Int, vp: Int,
                                     hi: Int, cropL: Int, cropT: Int, sw: Int, sh: Int, rot: Int, bt709: Boolean, full: Boolean)
}
