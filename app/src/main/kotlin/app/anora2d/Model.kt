package app.anora2d

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

object LT { const val SOLID = 0; const val IMAGE = 1; const val VIDEO = 2; const val SEQ = 3; const val TEXT = 4; const val SHAPE = 5; const val ADJ = 6; const val NULL = 7 }
val BLEND_NAMES = listOf("Normal", "Add", "Multiply", "Screen", "Overlay", "Soft light", "Difference", "Darken", "Lighten")
val EASE_NAMES = listOf("Hold", "Linear", "Ease in", "Ease out", "Smooth")

fun easeFn(k: Int, x: Float): Float = when (k) { 2 -> x * x; 3 -> 1 - (1 - x) * (1 - x); 4 -> x * x * (3 - 2 * x); else -> x }

class Key(var t: Float, var v: Float, var ease: Int = 4)

/** An animatable number: a base value, or keyframes with easing. */
class Anim(var base: Float) {
    val keys = mutableListOf<Key>()
    fun at(t: Float): Float {
        if (keys.isEmpty()) return base
        if (t <= keys.first().t) return keys.first().v
        if (t >= keys.last().t) return keys.last().v
        for (i in 0 until keys.size - 1) {
            val a = keys[i]; val b = keys[i + 1]
            if (t >= a.t && t <= b.t) {
                if (a.ease == 0) return a.v
                return a.v + (b.v - a.v) * easeFn(a.ease, (t - a.t) / (b.t - a.t))
            }
        }
        return keys.last().v
    }
    /** Writes a value: animated properties get/update a key at t, static ones change their base. */
    fun write(t: Float, v: Float) {
        if (keys.isEmpty()) { base = v; return }
        val k = keys.firstOrNull { abs(it.t - t) < 0.5f }
        if (k != null) k.v = v else { keys.add(Key(t, v)); keys.sortBy { it.t } }
    }
    fun hasKey(t: Float) = keys.any { abs(it.t - t) < 0.5f }
    fun animated() = keys.isNotEmpty()
    fun toggleKey(t: Float) {
        val k = keys.firstOrNull { abs(it.t - t) < 0.5f }
        if (k != null) { keys.remove(k); if (keys.isEmpty()) base = k.v }
        else { keys.add(Key(t, at(t))); keys.sortBy { it.t } }
    }
    fun json(): JSONObject = JSONObject().put("b", base.toDouble()).put("k", JSONArray().also { a ->
        keys.forEach { a.put(JSONArray().put(it.t.toDouble()).put(it.v.toDouble()).put(it.ease)) } })
    fun load(o: JSONObject) {
        base = o.optDouble("b", base.toDouble()).toFloat(); keys.clear()
        val a = o.optJSONArray("k") ?: return
        for (i in 0 until a.length()) { val r = a.getJSONArray(i); keys.add(Key(r.getDouble(0).toFloat(), r.getDouble(1).toFloat(), r.optInt(2, 4))) }
    }
}

// ------------------------------------------------------------------ effects
class ParamDef(val key: String, val label: String, val min: Float, val max: Float, val def: Float, val step: Float = 0f)
class FxDef(val type: String, val title: String, val id: Int, val params: List<ParamDef>, val hint: String = "")

object Fx {
    val GAUSS_KINDS = listOf("Gaussian", "Box", "Disc", "Hexagon", "Lens bokeh", "Ring", "Square")
    val LENS_KINDS = listOf("Lens (iris)", "Flat disc", "Box", "Gaussian", "Ring (mirror lens)")
    val list = listOf(
        FxDef("key", "Keyer (screen unmix)", 1, listOf(
            ParamDef("screen", "Screen: 0 auto, 1 green, 2 blue", 0f, 2f, 0f, 1f),
            ParamDef("tol", "Spill tolerance", 0f, 0.5f, 0.05f), ParamDef("cb", "Clip black", 0f, 1f, 0.05f), ParamDef("cw", "Clip white", 0f, 1f, 0.95f),
            ParamDef("despill", "Despill", 0f, 1f, 0.8f), ParamDef("band", "Edge band (px)", 1f, 60f, 12f, 1f),
            ParamDef("refine", "Edge refine radius", 0f, 32f, 4f, 1f), ParamDef("eps", "Refine softness", 0.0001f, 0.05f, 0.001f),
            ParamDef("hair", "Hair / fine detail", 0f, 1f, 0.75f), ParamDef("mblur", "Motion-blur edge width", 0f, 1f, 0.3f),
            ParamDef("despeckle", "Despeckle", 0f, 12f, 2f, 1f), ParamDef("view", "View: 0 result, 1 matte, 2 foreground", 0f, 2f, 0f, 1f),
            ParamDef("temporal", "Temporal stability (uses previous frame)", 0f, 1f, 0.6f),
            ParamDef("custom", "custom", 0f, 1f, 0f, 1f), ParamDef("sr", "sr", 0f, 1f, 0.02f), ParamDef("sg", "sg", 0f, 1f, 0.65f), ParamDef("sb", "sb", 0f, 1f, 0.05f)),
            "Uses the layer's roto / AI matte as a hint. Pick the screen colour with the eyedropper for tricky lighting."),
        FxDef("gauss", "Blur", 2, listOf(ParamDef("sigma", "Radius", 0f, 80f, 8f), ParamDef("kind", "kind", 0f, 6f, 0f, 1f)), "Choose the blur type: gaussian, box, or a camera-lens style disc, hexagon, bokeh, ring or square."),
        FxDef("lens", "Lens blur (depth of field)", 3, listOf(
            ParamDef("focus", "Focus depth", 0f, 1f, 0.3f), ParamDef("dof", "In-focus range", 0f, 0.5f, 0.05f), ParamDef("fall", "Falloff", 0.05f, 1f, 0.4f),
            ParamDef("maxr", "Max blur radius", 0f, 60f, 16f), ParamDef("blades", "Aperture blades (0 = round)", 0f, 9f, 0f, 1f),
            ParamDef("rot", "Blade rotation", 0f, 6.28f, 0f), ParamDef("hl", "Highlight bloom (Lens type)", 0f, 6f, 1.5f), ParamDef("samples", "Quality (samples)", 8f, 128f, 32f, 1f),
            ParamDef("kind", "kind", 0f, 4f, 0f, 1f)),
            "Depth comes from the Depth layer picked below, or is generated automatically."),
        FxDef("dgauss", "Depth gaussian blur", 4, listOf(
            ParamDef("focus", "Focus depth", 0f, 1f, 0.3f), ParamDef("dof", "In-focus range", 0f, 0.5f, 0.05f), ParamDef("fall", "Falloff", 0.05f, 1f, 0.4f),
            ParamDef("sigma", "Max blur", 0f, 60f, 14f))),
        FxDef("grade", "Colour grade", 5, listOf(
            ParamDef("ev", "Exposure (stops)", -4f, 4f, 0f), ParamDef("temp", "Temperature", -1f, 1f, 0f), ParamDef("tint", "Tint", -1f, 1f, 0f),
            ParamDef("con", "Contrast", 0.2f, 2.5f, 1f), ParamDef("sat", "Saturation", 0f, 3f, 1f),
            ParamDef("liftr", "Lift R", -0.3f, 0.3f, 0f), ParamDef("liftg", "Lift G", -0.3f, 0.3f, 0f), ParamDef("liftb", "Lift B", -0.3f, 0.3f, 0f),
            ParamDef("gamr", "Gamma R", 0.3f, 3f, 1f), ParamDef("gamg", "Gamma G", 0.3f, 3f, 1f), ParamDef("gamb", "Gamma B", 0.3f, 3f, 1f),
            ParamDef("gainr", "Gain R", 0f, 3f, 1f), ParamDef("gaing", "Gain G", 0f, 3f, 1f), ParamDef("gainb", "Gain B", 0f, 3f, 1f),
            ParamDef("mix", "Amount", 0f, 1f, 1f)), "Curves are edited in the Colour tab."),
        FxDef("distort", "Lens distortion", 6, listOf(
            ParamDef("k1", "Radial k1", -0.6f, 0.6f, 0f), ParamDef("k2", "Radial k2", -0.4f, 0.4f, 0f), ParamDef("k3", "Radial k3", -0.3f, 0.3f, 0f),
            ParamDef("p1", "Tangential p1", -0.1f, 0.1f, 0f), ParamDef("p2", "Tangential p2", -0.1f, 0.1f, 0f),
            ParamDef("cx", "Centre X", 0f, 1f, 0.5f), ParamDef("cy", "Centre Y", 0f, 1f, 0.5f), ParamDef("zoom", "Zoom", 0.5f, 2f, 1f),
            ParamDef("ca", "Chromatic aberration", -0.05f, 0.05f, 0f), ParamDef("mode", "Mode: 0 remove, 1 add", 0f, 1f, 0f, 1f))),
        FxDef("dirblur", "Directional blur", 7, listOf(ParamDef("angle", "Angle", 0f, 6.28f, 0f), ParamDef("len", "Length (px)", 0f, 120f, 20f))),
        FxDef("vecblur", "Motion blur (footage)", 8, listOf(ParamDef("shutter", "Shutter (0.5 = 180°)", 0f, 1.5f, 0.5f), ParamDef("samples", "Max samples", 2f, 48f, 16f, 1f)),
            "Estimates motion between frames and blurs along it."),
        FxDef("lut", "LUT (.cube)", 9, listOf(ParamDef("amount", "Amount", 0f, 1f, 1f)), "Pick a .cube file below."),
        FxDef("pin", "Corner pin (from 4 tracks)", 0, listOf(ParamDef("dummy", "Uses tracks T1–T4 of the linked track set", 0f, 1f, 0f))),
    )
    fun def(type: String) = list.first { it.type == type }
}

class Effect(val type: String) {
    val params = HashMap<String, Anim>()
    var ref = ""            // depth layer id / track id
    var enabled = true
    val curves = Array(4) { floatArrayOf(0f, 0f, 1f, 1f) }   // master, R, G, B control points (x,y pairs)
    init { Fx.def(type).params.forEach { params[it.key] = Anim(it.def) } }
    fun p(k: String, t: Float) = params[k]?.at(t) ?: 0f
    fun json(): JSONObject = JSONObject().put("type", type).put("ref", ref).put("on", enabled)
        .put("p", JSONObject().also { o -> params.forEach { (k, v) -> o.put(k, v.json()) } })
        .put("c", JSONArray().also { a -> curves.forEach { c -> a.put(JSONArray().also { r -> c.forEach { f -> r.put(f.toDouble()) } }) } })
    companion object {
        fun load(o: JSONObject): Effect? {
            val e = try { Effect(o.getString("type")) } catch (ex: Exception) { return null }
            e.ref = o.optString("ref"); e.enabled = o.optBoolean("on", true)
            o.optJSONObject("p")?.let { p -> e.params.forEach { (k, v) -> p.optJSONObject(k)?.let { v.load(it) } } }
            o.optJSONArray("c")?.let { a -> for (i in 0 until minOf(4, a.length())) { val r = a.getJSONArray(i); e.curves[i] = FloatArray(r.length()) { r.getDouble(it).toFloat() } } }
            return e
        }
    }
}

/** Polygon mask in layer space (normalised 0..1), with animatable transform. mode 0 add, 1 subtract, 2 intersect. */
class Mask {
    var pts = mutableListOf<Float>()
    /** Bezier tangent handles per point, as offsets (normalised, same space as pts).  0,0 = a sharp corner. */
    var hin = mutableListOf<Float>(); var hout = mutableListOf<Float>()
    var feather = 0f; var invert = false; var mode = 0
    fun sync() { while (hin.size < pts.size) hin.add(0f); while (hin.size > pts.size) hin.removeAt(hin.size - 1)
        while (hout.size < pts.size) hout.add(0f); while (hout.size > pts.size) hout.removeAt(hout.size - 1) }
    fun addPoint(x: Float, y: Float) { sync(); pts.add(x); pts.add(y); hin.add(0f); hin.add(0f); hout.add(0f); hout.add(0f) }
    fun removeLastPoint() { sync(); if (pts.size >= 2) { repeat(2) { pts.removeAt(pts.size - 1); hin.removeAt(hin.size - 1); hout.removeAt(hout.size - 1) } } }
    fun clearPoints() { pts.clear(); hin.clear(); hout.clear() }
    fun curved() = hin.any { it != 0f } || hout.any { it != 0f }
    /** Outline as a polygon (normalised): straight edges stay straight, handled edges are flattened cubic Beziers. */
    fun flatten(): FloatArray {
        sync(); val n = pts.size / 2
        if (n < 2 || !curved()) return pts.toFloatArray()
        val o = ArrayList<Float>()
        for (i in 0 until n) {
            val j = (i + 1) % n
            val x0 = pts[2 * i]; val y0 = pts[2 * i + 1]; val x3 = pts[2 * j]; val y3 = pts[2 * j + 1]
            val x1 = x0 + hout[2 * i]; val y1 = y0 + hout[2 * i + 1]; val x2 = x3 + hin[2 * j]; val y2 = y3 + hin[2 * j + 1]
            val straight = hout[2 * i] == 0f && hout[2 * i + 1] == 0f && hin[2 * j] == 0f && hin[2 * j + 1] == 0f
            o.add(x0); o.add(y0)
            if (!straight) for (k in 1 until 16) { val t = k / 16f; val u = 1 - t
                o.add(u * u * u * x0 + 3 * u * u * t * x1 + 3 * u * t * t * x2 + t * t * t * x3); o.add(u * u * u * y0 + 3 * u * u * t * y1 + 3 * u * t * t * y2 + t * t * t * y3) }
        }
        return o.toFloatArray()
    }
    val ox = Anim(0f); val oy = Anim(0f); val scale = Anim(1f); val rot = Anim(0f)
    fun json(): JSONObject = JSONObject().put("pts", JSONArray().also { a -> pts.forEach { a.put(it.toDouble()) } })
        .put("hi", JSONArray().also { a -> sync(); hin.forEach { a.put(it.toDouble()) } }).put("ho", JSONArray().also { a -> hout.forEach { a.put(it.toDouble()) } })
        .put("f", feather.toDouble()).put("inv", invert).put("mode", mode)
        .put("ox", ox.json()).put("oy", oy.json()).put("sc", scale.json()).put("rot", rot.json())
    companion object {
        fun load(o: JSONObject): Mask { val m = Mask()
            o.optJSONArray("pts")?.let { a -> for (i in 0 until a.length()) m.pts.add(a.getDouble(i).toFloat()) }
            o.optJSONArray("hi")?.let { a -> for (i in 0 until a.length()) m.hin.add(a.getDouble(i).toFloat()) }
            o.optJSONArray("ho")?.let { a -> for (i in 0 until a.length()) m.hout.add(a.getDouble(i).toFloat()) }
            m.sync()
            m.feather = o.optDouble("f", 0.0).toFloat(); m.invert = o.optBoolean("inv"); m.mode = o.optInt("mode")
            o.optJSONObject("ox")?.let { m.ox.load(it) }; o.optJSONObject("oy")?.let { m.oy.load(it) }
            o.optJSONObject("sc")?.let { m.scale.load(it) }; o.optJSONObject("rot")?.let { m.rot.load(it) }
            return m }
    }
}

class Layer(val id: String) {
    var name = "Layer"; var type = LT.SOLID; var src = ""
    var color = 0xFF3355FF.toInt(); var text = "Text"; var shape = 0
    var inF = 0; var outF = 150; var srcStart = 0; var speed = 1f
    var blend = 0; var visible = true; var motionBlur = false; var shutter = 0.5f
    var natW = 0; var natH = 0
    var exrPass = "RGBA"; var depthRef = ""
    var linkTrack = ""; var linkMode = 0       // 0 match-move, 1 stabilise
    var roto = false
    var parent = ""                          // id of the parent layer (hierarchical parenting); transforms are relative to it
    val px = Anim(0f); val py = Anim(0f); val sx = Anim(1f); val sy = Anim(1f); val rot = Anim(0f); val op = Anim(1f)
    val ax = Anim(0f); val ay = Anim(0f)
    val effects = mutableListOf<Effect>(); val masks = mutableListOf<Mask>()
    private val anims get() = mapOf("px" to px, "py" to py, "sx" to sx, "sy" to sy, "rot" to rot, "op" to op, "ax" to ax, "ay" to ay)
    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("type", type).put("src", src).put("color", color)
        .put("text", text).put("shape", shape).put("in", inF).put("out", outF).put("ss", srcStart).put("speed", speed.toDouble())
        .put("blend", blend).put("vis", visible).put("mb", motionBlur).put("shut", shutter.toDouble()).put("nw", natW).put("nh", natH)
        .put("par", parent).put("pass", exrPass).put("dref", depthRef).put("lt", linkTrack).put("lm", linkMode).put("roto", roto)
        .put("a", JSONObject().also { o -> anims.forEach { (k, v) -> o.put(k, v.json()) } })
        .put("fx", JSONArray().also { a -> effects.forEach { a.put(it.json()) } })
        .put("masks", JSONArray().also { a -> masks.forEach { a.put(it.json()) } })
    companion object {
        fun load(o: JSONObject): Layer { val l = Layer(o.getString("id"))
            l.name = o.optString("name", "Layer"); l.type = o.optInt("type"); l.src = o.optString("src"); l.color = o.optInt("color", l.color)
            l.text = o.optString("text", "Text"); l.shape = o.optInt("shape"); l.inF = o.optInt("in"); l.outF = o.optInt("out", 150)
            l.srcStart = o.optInt("ss"); l.speed = o.optDouble("speed", 1.0).toFloat(); l.blend = o.optInt("blend"); l.visible = o.optBoolean("vis", true)
            l.motionBlur = o.optBoolean("mb"); l.shutter = o.optDouble("shut", 0.5).toFloat(); l.natW = o.optInt("nw"); l.natH = o.optInt("nh")
            l.exrPass = o.optString("pass", "RGBA"); l.depthRef = o.optString("dref"); l.linkTrack = o.optString("lt"); l.linkMode = o.optInt("lm"); l.roto = o.optBoolean("roto"); l.parent = o.optString("par")
            o.optJSONObject("a")?.let { a -> l.anims.forEach { (k, v) -> a.optJSONObject(k)?.let { v.load(it) } } }
            o.optJSONArray("fx")?.let { a -> for (i in 0 until a.length()) Effect.load(a.getJSONObject(i))?.let { l.effects.add(it) } }
            o.optJSONArray("masks")?.let { a -> for (i in 0 until a.length()) l.masks.add(Mask.load(a.getJSONObject(i))) }
            return l }
    }
}

/** Tracked points: per frame, a flat x,y list in project pixels. */
class Track(val id: String) {
    var name = "Track"; var layerId = ""; var startFrame = 0
    val frames = HashMap<Int, FloatArray>()
    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("layer", layerId).put("start", startFrame)
        .put("f", JSONObject().also { o -> frames.forEach { (k, v) -> o.put(k.toString(), JSONArray().also { a -> v.forEach { f -> a.put(f.toDouble()) } }) } })
    companion object {
        fun load(o: JSONObject): Track { val t = Track(o.getString("id")); t.name = o.optString("name"); t.layerId = o.optString("layer"); t.startFrame = o.optInt("start")
            o.optJSONObject("f")?.let { f -> f.keys().forEach { k -> val a = f.getJSONArray(k); t.frames[k.toInt()] = FloatArray(a.length()) { i -> a.getDouble(i).toFloat() } } }
            return t }
    }
}

class Project(val id: String) {
    var name = "Untitled"; var w = 1920; var h = 1080; var fps = 30f; var dur = 300
    var codec = "avc"; var bitrate = 12_000_000; var bg = 0xFF000000.toInt(); var mode = 0
    val layers = mutableListOf<Layer>()   // index 0 = bottom
    val tracks = mutableListOf<Track>()
    var modified = 0L
    fun layer(id: String) = layers.firstOrNull { it.id == id }
    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("w", w).put("h", h).put("fps", fps.toDouble()).put("dur", dur)
        .put("codec", codec).put("br", bitrate).put("bg", bg).put("mode", mode).put("mod", modified)
        .put("layers", JSONArray().also { a -> layers.forEach { a.put(it.json()) } })
        .put("tracks", JSONArray().also { a -> tracks.forEach { a.put(it.json()) } })
    companion object {
        fun load(o: JSONObject): Project { val p = Project(o.getString("id"))
            p.name = o.optString("name"); p.w = o.optInt("w", 1920); p.h = o.optInt("h", 1080); p.fps = o.optDouble("fps", 30.0).toFloat(); p.dur = o.optInt("dur", 300)
            p.codec = o.optString("codec", "avc"); p.bitrate = o.optInt("br", 12_000_000); p.bg = o.optInt("bg", 0xFF000000.toInt()); p.mode = o.optInt("mode"); p.modified = o.optLong("mod")
            o.optJSONArray("layers")?.let { a -> for (i in 0 until a.length()) p.layers.add(Layer.load(a.getJSONObject(i))) }
            o.optJSONArray("tracks")?.let { a -> for (i in 0 until a.length()) p.tracks.add(Track.load(a.getJSONObject(i))) }
            return p }
    }
}

object Repo {
    fun root(ctx: Context) = File(ctx.filesDir, "projects").also { it.mkdirs() }
    fun dir(ctx: Context, id: String) = File(root(ctx), id).also { it.mkdirs() }
    fun media(ctx: Context, id: String) = File(dir(ctx, id), "media").also { it.mkdirs() }
    fun roto(ctx: Context, id: String) = File(dir(ctx, id), "roto").also { it.mkdirs() }
    fun exports(ctx: Context) = File(ctx.filesDir, "exports").also { it.mkdirs() }
    fun save(ctx: Context, p: Project) {
        p.modified = System.currentTimeMillis()
        val f = File(dir(ctx, p.id), "project.json"); val tmp = File(f.path + ".tmp")
        tmp.writeText(p.json().toString()); tmp.renameTo(f)
    }
    fun load(ctx: Context, id: String): Project? = try { Project.load(JSONObject(File(dir(ctx, id), "project.json").readText())) } catch (e: Exception) { null }
    fun list(ctx: Context): List<Project> = (root(ctx).listFiles() ?: emptyArray()).mapNotNull { load(ctx, it.name) }.sortedByDescending { it.modified }
    fun delete(ctx: Context, id: String) { dir(ctx, id).deleteRecursively() }
}
