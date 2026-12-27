package app.anora2d

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.math.*

/** Everything the editor / compositor screens share: the open project, playhead, selection, render loop and actions. */
class Workspace(val ctx: Context, val project: Project, private val scope: CoroutineScope) {
    var rev by mutableIntStateOf(0)
    var frame by mutableIntStateOf(0)
    var playing by mutableStateOf(false)
    var selected by mutableStateOf("")
    var mode by mutableIntStateOf(project.mode)               // 0 editor, 1 compositing
    var preview by mutableStateOf<ImageBitmap?>(null)
    var renderMs by mutableFloatStateOf(0f)
    var previewW by mutableIntStateOf(0)
    var previewH by mutableIntStateOf(0)
    var depthView by mutableStateOf(false)                      // show the selected layer's depth map in the viewer
    var tool by mutableIntStateOf(0)                           // 0 none, 1 mask points, 2 tracker point, 3 roto FG, 4 roto BG
    var message by mutableStateOf<String?>(null)
    var busy by mutableStateOf<String?>(null)
    var progress by mutableFloatStateOf(0f)
    var cancelFlag = false
    val pendingPts = mutableStateListOf<Float>()               // tracker points placed (project px), x,y pairs
    val fgStrokes = mutableStateListOf<Float>()                // roto strokes, buffer px: x,y,r
    val bgStrokes = mutableStateListOf<Float>()
    val strokeDisp = mutableStateListOf<Float>()               // for drawing: x,y (project px), r (project px), isFg
    var activeMask by mutableIntStateOf(-1)
    // pen pad (Alight-Motion-style mask drawing): cursor in normalised layer space, driven by a trackpad area instead of the finger on the picture
    var eyeX by mutableFloatStateOf(0.5f); var eyeY by mutableFloatStateOf(0.5f); var eyeFine by mutableStateOf(false)
    var penX by mutableFloatStateOf(0.5f); var penY by mutableFloatStateOf(0.5f)
    var penCurve by mutableStateOf(false)      // pad moves the current point's Bezier handles instead of the cursor
    var penFine by mutableStateOf(false)       // fine mode: pad moves the cursor at a third of the speed
    val popups = androidx.compose.runtime.mutableStateListOf<String>()   // floating colour windows: wheels, curves, scopes
    var autoMatte by mutableStateOf(true)                       // rotobrush: matte after every stroke
    var scopeKind by mutableIntStateOf(1)
    var scopeBmp by mutableStateOf<ImageBitmap?>(null)
    var lastExport by mutableStateOf<File?>(null)

    val comp = Compositor(ctx, project)
    val lock = Any()
    private val undo = ArrayList<String>(); private var undoIdx = -1
    private val trigger = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var lastTouchNs = 0L
    private var fullMs = 0f
    private var renderErr = 0

    init {
        project.layers.firstOrNull()?.let { selected = it.id }
        commit()
        scope.launch(Dispatchers.Default) { for (u in trigger) renderNow() }
        requestRender()
    }

    val layer: Layer? get() = project.layer(selected)
    fun touch() { lastTouchNs = System.nanoTime(); rev++; requestRender() }
    fun requestRender() { trigger.trySend(Unit) }
    /** Edits never wait for the renderer: it works on snapshots of the layer / effect lists, so the UI thread is never blocked by a render. */
    fun <T> edit(block: () -> T): T { val r = block(); touch(); return r }
    fun toast(s: String) { message = s }

    // ---------------------------------------------------------------- undo / redo / save
    fun commit() {
        val s = project.json().toString()
        if (undoIdx >= 0 && undo[undoIdx] == s) return
        while (undo.size > undoIdx + 1) undo.removeAt(undo.size - 1)
        undo.add(s); if (undo.size > 40) undo.removeAt(0); undoIdx = undo.size - 1
        if (Prefs.autosave) scope.launch(Dispatchers.IO) { try { Repo.save(ctx, project) } catch (e: Exception) {} }
    }
    private fun restore(s: String) {
        val q = Project.load(JSONObject(s))
        project.name = q.name; project.w = q.w; project.h = q.h; project.fps = q.fps; project.dur = q.dur; project.codec = q.codec; project.bitrate = q.bitrate; project.bg = q.bg
        project.layers.clear(); project.layers.addAll(q.layers); project.tracks.clear(); project.tracks.addAll(q.tracks)
        comp.invalidate()
        if (layer == null) selected = project.layers.firstOrNull()?.id ?: ""
        touch()
    }
    fun undo() { if (undoIdx > 0) { undoIdx--; restore(undo[undoIdx]) } }
    fun redo() { if (undoIdx < undo.size - 1) { undoIdx++; restore(undo[undoIdx]) } }
    val canUndo get() = undoIdx > 0
    val canRedo get() = undoIdx < undo.size - 1
    fun saveNow() { project.mode = mode; try { Repo.save(ctx, project) } catch (e: Exception) {} }

    // ---------------------------------------------------------------- rendering
    fun previewScale(): Float {
        val maxW = when (Prefs.quality) { 1 -> 480; 2 -> 960; 3 -> 1440; else -> when (Prefs.tier) { 0 -> 640; 1 -> 960; else -> 1280 } }
        return min(1f, maxW.toFloat() / max(project.w, project.h)).coerceAtLeast(0.1f)
    }
    private class Shot(val img: ImageBitmap, val scale: Float, val w: Int, val h: Int)
    private val shots = object : android.util.LruCache<Int, Shot>((Runtime.getRuntime().maxMemory() / 5 / 1024).toInt()) {
        override fun sizeOf(key: Int, value: Shot) = value.w * value.h * 4 / 1024
    }
    private var shotSig = ""
    private var playDiv = 1f

    private fun renderNow() {
        try {
            val f = frame.coerceIn(0, max(0, project.dur - 1)); val t0 = System.nanoTime()
            val full = previewScale()
            val sig = "$rev|$depthView|$selected|${Prefs.exposure}|$full"
            if (sig != shotSig) { shots.evictAll(); shotSig = sig }
            val hit = shots.get(f)
            if (hit != null && (playing || hit.scale >= full)) { previewW = hit.w; previewH = hit.h; preview = hit.img; renderMs = (System.nanoTime() - t0) / 1e6f; return }
            // while dragging a slider or handle on a heavy frame, draw half size, then refine once idle
            val draft = !playing && fullMs > 45f && (t0 - lastTouchNs) < 220_000_000L
            val scale = if (playing) full * playDiv else if (draft) full * 0.5f else full
            if (draft) scope.launch { delay(260); if (System.nanoTime() - lastTouchNs >= 240_000_000L) requestRender() }
            // untouched clip: decode straight to the screen, skipping the compositor
            if (!depthView && Prefs.exposure == 0f && !(Prefs.showScopes && (mode == 1 || "scopes" in popups) && !playing)) {
                val bw = max(2, (project.w * scale).roundToInt() and 1.inv()); val bh = max(2, (project.h * scale).roundToInt() and 1.inv())
                val direct = synchronized(lock) { comp.plainVideo(f)?.let { l -> Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).takeIf { comp.drawPlain(l, f, it) } } }
                if (direct != null) {
                    val img = direct.asImageBitmap(); shots.put(f, Shot(img, scale, bw, bh))
                    previewW = bw; previewH = bh; preview = img; renderMs = (System.nanoTime() - t0) / 1e6f; renderErr = 0; return
                }
            }
            var h = synchronized(lock) { comp.playback = playing; comp.render(f, scale) }
            if (depthView) layer?.let { l -> synchronized(lock) {
                val d = comp.depthOfLayer(l, f, scale)
                if (d != 0L) { val g = Native.nGrayView(d); Native.nFree(d); Native.nFree(h); h = g }
            } }
            val w = Native.nWidth(h); val hh = Native.nHeight(h)
            val b = Bitmap.createBitmap(w, hh, Bitmap.Config.ARGB_8888)
            Native.nToBitmap(h, b, Prefs.exposure)
            if (Prefs.showScopes && (mode == 1 || "scopes" in popups) && !playing) {
                val W = 256; val Hh = 128; val ints = IntArray(W * Hh); Native.nScope(h, scopeKind, ints, W, Hh)
                scopeBmp = Bitmap.createBitmap(ints, W, Hh, Bitmap.Config.ARGB_8888).asImageBitmap()
            }
            Native.nFree(h)
            val img = b.asImageBitmap()
            shots.put(f, Shot(img, scale, w, hh))
            previewW = w; previewH = hh; preview = img; renderMs = (System.nanoTime() - t0) / 1e6f
            if (playing) {   // trade preview pixels for real-time speed; paused frames and exports stay full quality
                val budget = 1000f / project.fps
                if (renderMs > budget) playDiv = max(0.4f, playDiv * 0.85f) else if (renderMs < budget * 0.5f) playDiv = min(1f, playDiv * 1.1f)
            }
            if (!draft && !playing) fullMs = renderMs
            renderErr = 0
        } catch (e: Throwable) {
            // an edit landing mid-render can briefly leave a list inconsistent: just render again; only report a persistent failure
            if (++renderErr >= 3) { renderErr = 0; message = "Render error: ${e.message}" } else requestRender()
        }
    }

    // ---------------------------------------------------------------- playback
    private var playJob: Job? = null
    fun togglePlay() {
        playing = !playing; playJob?.cancel()
        if (playing) playJob = scope.launch {
            var last = System.nanoTime(); var acc = 0.0
            while (isActive && playing) {
                delay(4)
                val now = System.nanoTime(); acc += (now - last) / 1e9 * project.fps; last = now
                if (acc >= 1.0) { val adv = acc.toInt(); acc -= adv; frame = if (frame + adv >= project.dur) 0 else frame + adv; requestRender() }
            }
        }
        else requestRender()
    }
    fun seek(f: Int) { frame = f.coerceIn(0, max(0, project.dur - 1)); requestRender() }

    // ---------------------------------------------------------------- clip timing
    private val srcLens = HashMap<String, Int>()
    /** Length of the clip's footage in project frames (stills and generated layers are endless). */
    fun sourceLen(l: Layer): Int = when (l.type) {
        LT.VIDEO -> srcLens.getOrPut(l.src) { Media.videoInfo(File(l.src))?.let { (it[2] / 1000f * project.fps).roundToInt() } ?: 1_000_000 }
        LT.SEQ -> srcLens.getOrPut(l.src) { File(l.src).listFiles()?.size ?: 1_000_000 }
        else -> 1_000_000
    }
    fun maxOut(l: Layer): Int = if (l.type == LT.VIDEO || l.type == LT.SEQ) l.inF + max(1, ((sourceLen(l) - l.srcStart) / l.speed).toInt()) else 1_000_000
    private fun grow(out: Int) { if (out > project.dur) project.dur = out }
    fun extendTo(l: Layer, f: Int) {
        if (f > l.outF) {
            val o = min(f, maxOut(l))
            if (o <= l.outF) { toast("No more footage after this clip — use Slow to here"); return }
            l.outF = o; grow(o)
        } else if (f < l.inF) {
            val room = if (l.type == LT.VIDEO || l.type == LT.SEQ) (l.srcStart / l.speed).toInt() else l.inF
            val n = min(l.inF - f, room)
            if (n <= 0) { toast("No more footage before this clip"); return }
            l.inF -= n; l.srcStart = max(0, l.srcStart - (n * l.speed).roundToInt())
        }
        touch(); commit()
    }
    /** Keeps the same footage and changes speed so the clip ends at `end`. */
    fun stretchTo(l: Layer, end: Int) {
        val len = end - l.inF; if (len < 1) return
        val used = (l.outF - l.inF) * l.speed
        l.speed = (used / len).coerceIn(0.05f, 20f); l.outF = l.inF + max(1, (used / l.speed).roundToInt()); grow(l.outF); touch(); commit()
    }
    fun setSpeed(l: Layer, s: Float) {
        val used = (l.outF - l.inF) * l.speed
        l.speed = s.coerceIn(0.05f, 20f); l.outF = l.inF + max(1, (used / l.speed).roundToInt()); grow(l.outF); touch(); commit()
    }
    /** +1 = one step up the stack (drawn later, on top). */
    fun moveLayer(id: String, dir: Int) {
        val i = project.layers.indexOfFirst { it.id == id }; val j = i + dir
        if (i < 0 || j < 0 || j >= project.layers.size) return
        synchronized(lock) { val l = project.layers.removeAt(i); project.layers.add(j, l) }; touch()
    }
    fun moveEffect(l: Layer, e: Effect, dir: Int) {
        val i = l.effects.indexOf(e); val j = i + dir
        if (i < 0 || j < 0 || j >= l.effects.size) return
        synchronized(lock) { l.effects.removeAt(i); l.effects.add(j, e) }; touch()
    }

    // ---------------------------------------------------------------- layers
    private fun newId() = UUID.randomUUID().toString().take(8)
    private fun fit(l: Layer) {
        l.ax.base = l.natW / 2f; l.ay.base = l.natH / 2f; l.px.base = project.w / 2f; l.py.base = project.h / 2f
        val s = min(project.w.toFloat() / l.natW, project.h.toFloat() / l.natH); l.sx.base = s; l.sy.base = s
    }
    private fun place(len: Int): Int = if (mode == 0) project.layers.filter { it.type == LT.VIDEO || it.type == LT.IMAGE || it.type == LT.SEQ }.maxOfOrNull { it.outF } ?: 0 else frame
    private fun addLayer(l: Layer) {
        project.layers.add(l); if (l.outF > project.dur) project.dur = l.outF
        selected = l.id; touch(); commit()
    }
    fun addSolid(color: Int, name: String = "Solid") {
        val l = Layer(newId()); l.name = name; l.type = LT.SOLID; l.color = color; l.natW = project.w; l.natH = project.h
        l.px.base = project.w / 2f; l.py.base = project.h / 2f; l.ax.base = project.w / 2f; l.ay.base = project.h / 2f; l.inF = frame; l.outF = max(project.dur, frame + 90); addLayer(l)
    }
    fun addText(text: String) {
        val l = Layer(newId()); l.name = "Text"; l.type = LT.TEXT; l.text = text; l.color = 0xFFFFFFFF.toInt(); l.natW = project.w; l.natH = project.h
        l.px.base = project.w / 2f; l.py.base = project.h / 2f; l.ax.base = project.w / 2f; l.ay.base = project.h / 2f; l.inF = frame; l.outF = frame + 90; addLayer(l)
    }
    fun addShape(ellipse: Boolean) {
        val l = Layer(newId()); l.name = if (ellipse) "Ellipse" else "Rectangle"; l.type = LT.SHAPE; l.shape = if (ellipse) 1 else 0; l.color = 0xFFFF4FB8.toInt(); l.natW = project.w; l.natH = project.h
        l.px.base = project.w / 2f; l.py.base = project.h / 2f; l.ax.base = project.w / 2f; l.ay.base = project.h / 2f; l.inF = frame; l.outF = frame + 90; addLayer(l)
    }
    fun addAdjustment() {
        val l = Layer(newId()); l.name = "Adjustment"; l.type = LT.ADJ; l.natW = project.w; l.natH = project.h; l.inF = frame; l.outF = max(project.dur, frame + 90); addLayer(l)
    }
    fun addEffect(type: String) {
        val l = layer ?: return; edit { l.effects.add(Effect(type)) }; commit()
    }
    /** Deletes an effect together with everything it was responsible for, so the layer really goes back to how it looked without it. */
    fun removeEffect(l: Layer, e: Effect) {
        edit { l.effects.remove(e) }
        if (e.type == "key" && l.effects.none { it.type == "key" } && l.roto) { l.roto = false; toast("Keyer removed. Its roto / AI matte is switched off too (Roto tab → Use matte brings it back).") }
        if ((e.type == "lens" || e.type == "dgauss") && l.effects.none { it.type == "lens" || it.type == "dgauss" }) l.depthRef = ""

        touch(); commit()
    }
    fun addNull() {
        val l = Layer(newId()); l.name = "Null"; l.type = LT.NULL; l.natW = 200; l.natH = 200; l.ax.base = 100f; l.ay.base = 100f
        l.px.base = project.w / 2f; l.py.base = project.h / 2f; l.inF = frame; l.outF = max(project.dur, frame + 90); addLayer(l)
    }
    /** Hierarchical parenting.  The layer keeps its current place on screen (like After Effects' parent pick-whip), and from then on
     *  follows every move / rotation / scale of its parent.  Children can have children; one parent can drive any number of layers. */
    fun setParent(l: Layer, pid: String, quiet: Boolean = false) {
        val par = if (pid.isEmpty()) null else project.layer(pid)
        if (pid.isNotEmpty() && (par == null || comp.isDescendant(par, l))) { toast("A layer can't be its own parent, or the child of one of its children"); return }
        if (l.parent == pid) return
        val t = frame.toFloat()
        val animated = listOf(l.px, l.py, l.sx, l.sy, l.rot, l.ax, l.ay).any { it.animated() }
        val world = if (animated) null else comp.worldNat(l, t, false)
        l.parent = pid
        if (world != null) {
            val loc = M3.inv(comp.parentWorld(l, t))?.let { M3.mul(it, world) }
            if (loc != null) {
                val ap = M3.apply(loc, l.ax.base, l.ay.base)
                l.px.base = ap[0]; l.py.base = ap[1]
                l.sx.base = hypot(loc[0], loc[3]); l.sy.base = hypot(loc[1], loc[4]) * (if (loc[0] * loc[4] - loc[1] * loc[3] < 0f) -1f else 1f)
                l.rot.base = Math.toDegrees(atan2(loc[3].toDouble(), loc[0].toDouble())).toFloat()
            }
        } else if (!quiet) toast("This layer's transform is keyframed, so it may jump when its parent changes.")
        touch(); commit()
    }
    /** Pen pad: add the cursor position as a new point of the active mask. */
    fun penAdd() {
        val l = layer ?: return; val m = l.masks.getOrNull(activeMask) ?: return
        m.addPoint(penX, penY); touch()
    }

    /** Copies picked files into the project and creates layers (several images with the same extension become a sequence). */
    fun importUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        busy = "Importing…"; progress = 0f
        scope.launch(Dispatchers.IO) {
            try {
                val dir = Repo.media(ctx, project.id)
                val files = uris.mapIndexed { i, u -> val f = Media.copyIn(ctx, u, dir, Media.displayName(ctx, u)); progress = (i + 1f) / uris.size; f }
                val imgs = files.filter { Media.kind(it) == LT.IMAGE }
                val asSeq = imgs.size > 1 && imgs.map { it.extension.lowercase() }.toSet().size == 1
                if (asSeq) {
                    val seqDir = File(dir, "seq_${newId()}").also { it.mkdirs() }
                    val sorted = imgs.sortedBy { it.name }; sorted.forEach { it.renameTo(File(seqDir, it.name)) }
                    val first = File(seqDir, sorted.first().name); val sz = Media.imageSize(first)
                    if (sz != null) withContext(Dispatchers.Main) {
                        val l = Layer(newId()); l.name = "Sequence (${sorted.size})"; l.type = LT.SEQ; l.src = seqDir.path; l.natW = sz[0]; l.natH = sz[1]
                        fit(l); l.inF = place(sorted.size); l.outF = l.inF + sorted.size; addLayer(l)
                    }
                }
                for (f in files) {
                    if (asSeq && Media.kind(f) == LT.IMAGE) continue
                    when (Media.kind(f)) {
                        LT.VIDEO -> { val i = Media.videoInfo(f) ?: continue
                            withContext(Dispatchers.Main) { val l = Layer(newId()); l.name = f.nameWithoutExtension; l.type = LT.VIDEO; l.src = f.path; l.natW = i[0]; l.natH = i[1]
                                fit(l); l.inF = place(0); l.outF = l.inF + max(1, (i[2] / 1000f * project.fps).roundToInt()); addLayer(l) } }
                        LT.IMAGE -> { val sz = Media.imageSize(f) ?: continue
                            withContext(Dispatchers.Main) { val l = Layer(newId()); l.name = f.nameWithoutExtension; l.type = LT.IMAGE; l.src = f.path; l.natW = sz[0]; l.natH = sz[1]
                                fit(l); l.inF = place(0); l.outF = l.inF + 150; addLayer(l) } }
                        else -> withContext(Dispatchers.Main) { toast("Skipped ${f.name}: unsupported type") }
                    }
                }
            } catch (e: Exception) { withContext(Dispatchers.Main) { toast("Import failed: ${e.message}") } }
            finally { busy = null }
        }
    }

    // ---------------------------------------------------------------- editing ops
    fun split() {
        val l = layer ?: return; val f = frame
        if (f <= l.inF || f >= l.outF) { toast("Move the playhead inside the clip to split"); return }
        val c = Layer.load(JSONObject(l.json().toString()).put("id", newId()))
        c.name = l.name; c.inF = f; c.srcStart = l.srcStart + ((f - l.inF) * l.speed).roundToInt()
        l.outF = f; project.layers.add(project.layers.indexOf(l) + 1, c)
        selected = c.id; touch(); commit()
    }
    fun duplicate() { val l = layer ?: return
        val c = Layer.load(JSONObject(l.json().toString()).put("id", newId())); c.name = l.name + " copy"
        project.layers.add(project.layers.indexOf(l) + 1, c); selected = c.id; touch(); commit() }
    fun delete() { val l = layer ?: return
        project.layers.filter { it.parent == l.id }.forEach { setParent(it, l.parent, true) }   // children keep their place and move up one level
        synchronized(lock) { project.layers.remove(l) }; selected = project.layers.lastOrNull()?.id ?: ""; touch(); commit() }
    fun trimIn() { val l = layer ?: return; if (frame <= l.inF || frame >= l.outF) { toast("Move the playhead inside the clip to trim"); return }
        l.srcStart += ((frame - l.inF) * l.speed).roundToInt(); l.inF = frame; touch(); commit() }
    fun trimOut() { val l = layer ?: return; if (frame <= l.inF || frame >= l.outF) { toast("Move the playhead inside the clip to trim"); return }; l.outF = frame; touch(); commit() }
    fun move(l: Layer, df: Int) { val d = max(df, -l.inF); l.inF += d; l.outF += d; if (l.outF > project.dur) project.dur = l.outF; touch() }
    fun reorder(up: Boolean) { val l = layer ?: return; val i = project.layers.indexOf(l); val j = if (up) i + 1 else i - 1
        if (j < 0 || j >= project.layers.size) return; project.layers.removeAt(i); project.layers.add(j, l); touch(); commit() }
    fun rippleClose() {   // close gaps between video clips (editor convenience)
        val clips = project.layers.filter { it.type == LT.VIDEO || it.type == LT.IMAGE || it.type == LT.SEQ }.sortedBy { it.inF }
        var t = 0; for (c in clips) { val len = c.outF - c.inF; c.inF = t; c.outF = t + len; t += len }
        project.dur = max(30, t); touch(); commit()
    }
    fun setKey(a: Anim) { a.toggleKey(frame.toFloat()); touch(); commit() }
    fun setProp(a: Anim, v: Float) { a.write(frame.toFloat(), v); touch() }

    // ---------------------------------------------------------------- geometry helpers for tools
    fun viewToProject(vx: Float, vy: Float, viewW: Float, viewH: Float): FloatArray = floatArrayOf(vx / viewW * project.w, vy / viewH * project.h)
    private fun srcFor(l: Layer, f: Int) = synchronized(lock) { comp.source(l, f, previewScale()) }
    private fun projToBuf(l: Layer, f: Int, s: Src, x: Float, y: Float): FloatArray? {
        val m = M3.inv(comp.bufToProject(l, f, s.w, s.hh, false)) ?: return null; return M3.apply(m, x, y)
    }

    // ---------------------------------------------------------------- tracking
    fun trackRange(forward: Boolean, frames: Int) {
        val l = layer ?: return; if (pendingPts.size < 2) { toast("Tap the viewer to place track points first (Track tool)"); return }
        val n = pendingPts.size / 2; val startF = frame; val startPts = pendingPts.toList().toFloatArray()
        busy = "Tracking…"; progress = 0f
        scope.launch(Dispatchers.Default) {
            try {
                val tr = Track(newId()); tr.name = "Track ${project.tracks.size + 1}"; tr.layerId = l.id; tr.startFrame = startF
                tr.frames[startF] = startPts
                var cur: FloatArray? = null; var refBuf: FloatArray? = null
                var refSrc: Src? = null; var refPyr = 0L; var pyrA = 0L
                synchronized(lock) {
                    val s0 = comp.source(l, startF, previewScale())
                    if (s0 != null) { refSrc = Src(Native.nClone(s0.h), s0.w, s0.hh)
                        val b = FloatArray(n * 2); for (i in 0 until n) { val q = projToBuf(l, startF, s0, startPts[2 * i], startPts[2 * i + 1]) ?: floatArrayOf(0f, 0f); b[2 * i] = q[0]; b[2 * i + 1] = q[1] }
                        cur = b; refBuf = b.copyOf(); refPyr = Native.nPyrBuild(refSrc!!.h, 4); pyrA = Native.nPyrBuild(s0.h, 4) }
                }
                val step = if (forward) 1 else -1
                var f = startF
                for (k in 0 until frames) {
                    if (cancelFlag) break
                    val nf = f + step; if (nf < 0 || nf >= project.dur) break
                    val rs = refSrc; val cb = cur; val rb = refBuf; if (rs == null || cb == null || rb == null) break
                    var ok = true
                    synchronized(lock) {
                        val b = comp.source(l, nf, previewScale())
                        if (b == null || b.w != rs.w || pyrA == 0L) { ok = false } else {
                            val pyrB = Native.nPyrBuild(b.h, 4)
                            val r1 = Native.nTrackPyr(pyrA, pyrB, cb, null, 9)
                            val g = FloatArray(n * 2) { i -> r1[(i / 2) * 4 + (i % 2)] }
                            val r2 = Native.nTrackPyr(refPyr, pyrB, rb, g, 9)       // drift correction against the first frame
                            val next = FloatArray(n * 2); var good = 0
                            for (i in 0 until n) {
                                val use2 = r2[4 * i + 3] > 0.5f && hypot(r2[4 * i] - r1[4 * i], r2[4 * i + 1] - r1[4 * i + 1]) < 3f
                                val src = if (use2) r2 else r1; next[2 * i] = src[4 * i]; next[2 * i + 1] = src[4 * i + 1]; if (src[4 * i + 3] > 0.5f) good++
                            }
                            if (good == 0) ok = false
                            cur = next
                            val pr = FloatArray(n * 2)
                            for (i in 0 until n) { val q = M3.apply(comp.bufToProject(l, nf, b.w, b.hh, false), next[2 * i], next[2 * i + 1]); pr[2 * i] = q[0]; pr[2 * i + 1] = q[1] }
                            tr.frames[nf] = pr
                            Native.nPyrFree(pyrA); pyrA = pyrB
                        }
                    }
                    if (!ok) { withContext(Dispatchers.Main) { toast("Track lost at frame $nf") }; break }
                    f = nf; progress = (k + 1f) / frames
                }
                refSrc?.let { Native.nFree(it.h) }; if (pyrA != 0L) Native.nPyrFree(pyrA); if (refPyr != 0L) Native.nPyrFree(refPyr)
                withContext(Dispatchers.Main) { synchronized(lock) { project.tracks.add(tr) }; pendingPts.clear(); touch(); commit(); toast("${tr.frames.size} frames tracked → ${tr.name}") }
            } finally { busy = null }
        }
    }
    fun attachToTrack(trackId: String, mode: Int) { val l = layer ?: return; l.linkTrack = trackId; l.linkMode = mode; touch(); commit() }

    // ---------------------------------------------------------------- roto
    fun addStroke(fg: Boolean, vx: Float, vy: Float, viewW: Float, viewH: Float, brushPx: Float) {
        val l = layer ?: return; val s = srcFor(l, frame) ?: return
        val pp = viewToProject(vx, vy, viewW, viewH); val q = projToBuf(l, frame, s, pp[0], pp[1]) ?: return
        val m = comp.bufToProject(l, frame, s.w, s.hh, false); val k = sqrt(abs(m[0] * m[4] - m[1] * m[3])).coerceAtLeast(0.01f)
        val r = brushPx / viewW * project.w / k
        (if (fg) fgStrokes else bgStrokes).addAll(listOf(q[0], q[1], r))
        strokeDisp.addAll(listOf(pp[0], pp[1], brushPx / viewW * project.w, if (fg) 1f else 0f))
    }
    fun rotoApply() {
        val l = layer ?: return; if (fgStrokes.isEmpty()) { toast("Paint green strokes on the subject first"); return }
        busy = "Segmenting…"
        val fg = fgStrokes.toList().toFloatArray(); val bg = bgStrokes.toList().toFloatArray()
        scope.launch(Dispatchers.Default) {
            try {
                synchronized(lock) {
                    val s = comp.source(l, frame, previewScale())
                    if (s != null) { val m = Native.nRotoSeg(s.h, fg, bg, 1f, 3f); comp.saveRoto(l, frame, m); Native.nFree(m) }
                }
                withContext(Dispatchers.Main) { l.roto = true; fgStrokes.clear(); bgStrokes.clear(); strokeDisp.clear(); touch(); commit() }
            } finally { busy = null }
        }
    }
    fun rotoPropagate(forward: Boolean, frames: Int, excl: Boolean = false) {
        val l = layer ?: return; if (!comp.hasRoto(l, frame, excl)) { toast(if (excl) "Click an object to remove on this frame first" else "Create a matte on this frame first"); return }
        busy = "Propagating matte…"; progress = 0f; val startF = frame
        scope.launch(Dispatchers.Default) {
            try {
                var f = startF; val step = if (forward) 1 else -1
                for (k in 0 until frames) {
                    if (cancelFlag) break
                    val nf = f + step; if (nf < l.inF || nf >= l.outF) break
                    synchronized(lock) {
                        val a = comp.source(l, f, previewScale()); val b = comp.source(l, nf, previewScale())
                        if (a != null && b != null && a.w == b.w) {
                            val prevM = comp.rotoMatte(l, f, a.w, a.hh, excl)
                            if (prevM != 0L) { val m = Native.nRotoProp(a.h, b.h, prevM, max(3f, a.w / 60f), 3f); comp.saveRoto(l, nf, m, excl); Native.nFree(m); Native.nFree(prevM) }
                        }
                    }
                    f = nf; progress = (k + 1f) / frames
                }
                withContext(Dispatchers.Main) { touch(); commit() }
            } finally { busy = null }
        }
    }
    fun clearStrokes() { fgStrokes.clear(); bgStrokes.clear(); strokeDisp.clear() }
    /** Bakes an auto-generated depth map into a hidden image layer (grey = depth) and links it to the selected layer. */
    fun makeDepthLayer() {
        val l = layer ?: return; busy = "Generating depth map…"
        scope.launch(Dispatchers.Default) {
            try {
                var path: File? = null; var sw = 0; var sh = 0
                synchronized(lock) {
                    val s = comp.source(l, frame, previewScale())
                    if (s != null) {
                        val d = comp.depthOfLayer(l, frame, previewScale()); val g = Native.nGrayView(d)
                        val bmp = Bitmap.createBitmap(s.w, s.hh, Bitmap.Config.ARGB_8888); Native.nToBitmap(g, bmp, 0f)
                        path = File(Repo.media(ctx, project.id), "depth_${newId()}.png"); path!!.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        bmp.recycle(); Native.nFree(g); Native.nFree(d); sw = s.w; sh = s.hh
                    }
                }
                val f = path
                withContext(Dispatchers.Main) {
                    if (f != null) {
                        val d = Layer(newId()); d.name = "Depth of ${l.name}"; d.type = LT.IMAGE; d.src = f.path; d.natW = l.natW; d.natH = l.natH; d.visible = false
                        d.inF = l.inF; d.outF = l.outF; d.px.base = l.px.base; d.py.base = l.py.base; d.ax.base = l.ax.base; d.ay.base = l.ay.base; d.sx.base = l.sx.base; d.sy.base = l.sy.base
                        project.layers.add(project.layers.indexOf(l), d)
                        l.depthRef = d.id; touch(); commit(); toast("Depth layer created (hidden). Toggle its eye in Layers to inspect it.")
                    } else toast("Could not read this layer")
                }
            } finally { busy = null }
        }
    }
    fun rotoClear() { val l = layer ?: return; l.roto = false; Repo.roto(ctx, project.id).listFiles()?.filter { it.name.matches(Regex(Regex.escape(l.id) + "_\\d+\\.png")) }?.forEach { it.delete() }; touch(); commit() }
    fun excludeClear() { val l = layer ?: return; Repo.roto(ctx, project.id).listFiles()?.filter { it.name.startsWith(l.id + "_x") }?.forEach { it.delete() }; touch(); commit() }

    /** Eyedropper: sample the screen colour from the layer's source at the tapped point. */
    fun pickEye() = pickScreen(eyeX, eyeY, 1f, 1f)
    fun pickScreen(vx: Float, vy: Float, viewW: Float, viewH: Float) {
        val l = layer ?: return
        val pp = viewToProject(vx, vy, viewW, viewH)
        var rgb: FloatArray? = null
        synchronized(lock) { val s = comp.source(l, frame, previewScale()); if (s != null) { val q = projToBuf(l, frame, s, pp[0], pp[1]); if (q != null) rgb = Native.nSample(s.h, q[0], q[1], 4) } }
        val c = rgb ?: return
        val e = l.effects.lastOrNull { it.type == "key" }
        if (e == null) { tool = 0; toast("Add the Keyer from “Add effect” first"); return }
        e.params["custom"]!!.base = 1f; e.params["sr"]!!.base = c[0]; e.params["sg"]!!.base = c[1]; e.params["sb"]!!.base = c[2]
        tool = 0; touch(); commit(); toast("Screen colour picked")
    }
    /** Click an unwanted object (tripod, light, rig…) to key it out; its matte can be propagated over frames. */
    fun removeObjectAt(vx: Float, vy: Float, viewW: Float, viewH: Float) {
        val l = layer ?: return; busy = "Selecting object…"
        val pp = viewToProject(vx, vy, viewW, viewH)
        scope.launch(Dispatchers.Default) {
            try {
                synchronized(lock) {
                    val s = comp.source(l, frame, previewScale())
                    if (s != null) {
                        val q = projToBuf(l, frame, s, pp[0], pp[1])
                        if (q != null) {
                            val keep = if (l.roto) comp.rotoMatte(l, frame, s.w, s.hh) else 0L
                            val m = Native.nObjectSelect(s.h, q[0], q[1], max(6f, s.w / 90f), keep)
                            val old = comp.rotoMatte(l, frame, s.w, s.hh, true)
                            if (old != 0L) { Native.nUnion(m, old); Native.nFree(old) }
                            comp.saveRoto(l, frame, m, true); Native.nFree(m); if (keep != 0L) Native.nFree(keep)
                        }
                    }
                }
                withContext(Dispatchers.Main) { touch(); commit() }
            } finally { busy = null }
        }
    }

    // ---------------------------------------------------------------- AI matte (neural, recurrent: remembers earlier frames)
    fun aiMatte(forward: Boolean, frames: Int) {
        val l = layer ?: return
        if (!Ai.available(ctx)) { toast("No AI model installed. Import an RVM .onnx in Roto → AI matte."); return }
        busy = "AI matting…"; progress = 0f; cancelFlag = false; val startF = frame
        scope.launch(Dispatchers.Default) {
            var matter: Ai.Matter? = null
            try {
                matter = Ai.Matter(ctx)
                var f = startF; val step = if (forward) 1 else -1
                for (k in 0 until frames) {
                    if (cancelFlag || f < l.inF || f >= l.outF) break
                    synchronized(lock) {
                        val s = comp.source(l, f, previewScale())
                        if (s != null) {
                            val longSide = if (Prefs.tier >= 2) 768 else 512     // the network sees far more hair detail at this size
                            val sc = min(1f, longSide.toFloat() / max(s.w, s.hh))
                            val mw = max(16, ((s.w * sc) / 16f).roundToInt() * 16); val mh = max(16, ((s.hh * sc) / 16f).roundToInt() * 16)
                            val ratio = (512f / max(mw, mh)).coerceIn(0.4f, 1f)
                            val planar = Native.nToPlanar(s.h, mw, mh)
                            SysMon.aiBegin()
                            val pha = try {
                                if (k == 0) repeat(2) { matter.run(planar, mw, mh, ratio) }   // the recurrent state needs a few passes to settle on the first frame
                                matter.run(planar, mw, mh, ratio)
                            } finally { SysMon.aiEnd() }
                            val m = Native.nMatteFromFloats(pha, mw, mh); val full = Native.nResizeMatte(m, s.w, s.hh)
                            Native.nGuide(s.h, full, max(2, s.w / 220), 1e-3f)              // snap the soft low-res matte to the real picture edges
                            comp.saveRoto(l, f, full); Native.nFree(m); Native.nFree(full)
                        }
                    }
                    f += step; progress = (k + 1f) / frames
                }
                withContext(Dispatchers.Main) { l.roto = true; touch(); commit() }
            } catch (e: Throwable) { withContext(Dispatchers.Main) { toast("AI matting failed: ${e.message}") } }
            finally { matter?.close(); busy = null }
        }
    }
    fun installModel() {
        busy = "Downloading AI model…"; progress = 0f; cancelFlag = false
        scope.launch(Dispatchers.IO) {
            try { Ai.download(ctx) { f -> progress = f }; withContext(Dispatchers.Main) { busy = null; toast("AI model installed") } }
            catch (e: Exception) { withContext(Dispatchers.Main) { busy = null; toast("Download failed (${e.message}). Check your connection, or import a model file.") } }
        }
    }
    fun importModel(uri: Uri) {
        scope.launch(Dispatchers.IO) {
            try { ctx.contentResolver.openInputStream(uri)?.use { i -> Ai.modelFile(ctx).outputStream().use { i.copyTo(it) } }; withContext(Dispatchers.Main) { toast("AI model installed") } }
            catch (e: Exception) { withContext(Dispatchers.Main) { toast("Could not import model: ${e.message}") } }
        }
    }
    fun exportCube(e: Effect) {
        val f = File(Repo.exports(ctx), "${project.name.replace(Regex("[^A-Za-z0-9 _-]"), "_")}_grade_${System.currentTimeMillis() / 1000}.cube")
        scope.launch(Dispatchers.Default) { val ok = Native.nExportCube(comp.gradeParams(e, frame.toFloat()), 33, f.path); withContext(Dispatchers.Main) { toast(if (ok) "LUT saved: ${f.name} (Files → exports)" else "LUT export failed") } }
    }

    // ---------------------------------------------------------------- export
    fun exportVideo() {
        busy = "Rendering video…"; progress = 0f; cancelFlag = false; saveNow()
        scope.launch(Dispatchers.Default) {
            val out = File(Repo.exports(ctx), "${project.name.replace(Regex("[^A-Za-z0-9 _-]"), "_")}_${System.currentTimeMillis() / 1000}.mp4")
            val err = Exporter.encode(ctx, project, out, { cancelFlag }) { progress = it }
            withContext(Dispatchers.Main) { busy = null; if (err == null) { lastExport = out; toast("Export finished: ${out.name}") } else toast("Export failed: $err") }
        }
    }
    /** Export the selected layer's depth map as lossless 16-bit grayscale PNG: one file for an image, a numbered sequence for video. 0 = near, 1 = far (65535). */
    fun exportDepth() {
        val l = layer ?: run { toast("Select a layer first"); return }
        busy = "Exporting depth maps…"; progress = 0f; cancelFlag = false
        scope.launch(Dispatchers.Default) {
            val dir = File(Repo.exports(ctx), "${project.name.replace(Regex("[^A-Za-z0-9 _-]"), "_")}_depth16_${System.currentTimeMillis() / 1000}"); dir.mkdirs()
            val frames = if (l.type == LT.VIDEO || l.type == LT.SEQ) (l.inF until l.outF).toList() else listOf(frame)
            var err: String? = null
            try {
                DepthAi.clearCache()
                for ((i, f) in frames.withIndex()) {
                    if (cancelFlag) break
                    synchronized(lock) {
                        val s = comp.source(l, f, 1f)
                        if (s != null) {
                            val d = DepthAi.depthBuf(ctx, s.h, s.w, s.hh, "exp:${l.id}:$f", true).let { if (it != 0L) it else Native.nDepthGen(s.h, floatArrayOf(1f, 0.6f, 0.3f, 0f, max(4f, s.w / 120f))) }
                            val v = Native.nGetChannel(d, 0); Native.nFree(d)
                            Png16.write(File(dir, "depth_%05d.png".format(f)), s.w, s.hh, v)
                        }
                    }
                    progress = (i + 1f) / frames.size
                }
            } catch (e: Throwable) { err = e.message ?: "error" }
            withContext(Dispatchers.Main) { busy = null; toast(if (err != null) "Depth export failed: $err" else "Depth maps saved to ${dir.name} (Files → exports)") }
        }
    }
    fun exportSequence(exr: Boolean) {
        busy = if (exr) "Writing EXR sequence…" else "Writing PNG sequence…"; progress = 0f; cancelFlag = false
        scope.launch(Dispatchers.Default) {
            val dir = File(Repo.exports(ctx), "${project.name.replace(Regex("[^A-Za-z0-9 _-]"), "_")}_${if (exr) "exr" else "png"}_${System.currentTimeMillis() / 1000}")
            val err = Exporter.sequence(ctx, project, dir, exr, { cancelFlag }) { progress = it }
            withContext(Dispatchers.Main) { busy = null; toast(err ?: "Sequence saved to ${dir.name}") }
        }
    }
    /** Lossless smart export: stream-copies the video clips (in timeline order) without re-rendering. */
    fun exportLossless() {
        val clips = project.layers.filter { it.type == LT.VIDEO }.sortedBy { it.inF }
        if (clips.isEmpty()) { toast("Add a video clip first"); return }
        busy = "Cutting without re-encoding…"; progress = 0f
        scope.launch(Dispatchers.IO) {
            try {
                val segs = clips.map { c ->
                    val keys = Cutter.keyframes(c.src)
                    val s = (c.srcStart / project.fps * 1e6).toLong(); val e = ((c.srcStart + (c.outF - c.inF) * c.speed) / project.fps * 1e6).toLong()
                    Cutter.Seg(c.src, Cutter.snap(keys, s, false), e)
                }
                val out = File(Repo.exports(ctx), "${project.name.replace(Regex("[^A-Za-z0-9 _-]"), "_")}_lossless_${System.currentTimeMillis() / 1000}.mp4")
                val ok = Cutter.cutAndJoin(segs, out.path) { progress = it }
                withContext(Dispatchers.Main) { if (ok) { lastExport = out; toast("Lossless cut saved: ${out.name} (cuts snap to key frames)") } else toast("Lossless cut failed — clips may use different codecs") }
            } finally { busy = null }
        }
    }

    fun release() { playing = false; playJob?.cancel(); trigger.close(); saveNow(); synchronized(lock) { comp.release() } }
}
