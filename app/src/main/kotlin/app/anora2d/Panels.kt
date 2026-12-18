package app.anora2d

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.*

val TABS = listOf("Layers", "Transform", "Effects", "Masks", "Track", "Roto", "Colour", "Depth & passes", "Scopes")

@Composable
fun Panels(ws: Workspace, onImport: () -> Unit, onFiles: () -> Unit, onFormat: () -> Unit) {
    val r = ws.rev
    if (ws.mode == 0) EditorPanel(ws, onImport, onFiles, onFormat) else CompPanel(ws, onImport, onFiles)
}

// ============================================================ editor mode
@Composable
fun EditorPanel(ws: Workspace, onImport: () -> Unit, onFiles: () -> Unit, onFormat: () -> Unit) {
    val r = ws.rev; val l = ws.layer; val pal = LocalPal.current
    var text by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Title("Edit")
        Dim("Pick a clip on the timeline, move the playhead, then cut. Drag a clip to move it, drag its ends to trim.")
        FlowRow2 {
            Btn("＋ Import", onImport, primary = true); Btn("Files", onFiles)
            Btn("✂ Split here", { ws.split() }, enabled = l != null); Btn("⇤ Trim start", { ws.trimIn() }, enabled = l != null); Btn("⇥ Trim end", { ws.trimOut() }, enabled = l != null)
            Btn("⧉ Duplicate", { ws.duplicate() }, enabled = l != null); Btn("🗑 Delete", { ws.delete() }, enabled = l != null); Btn("Close gaps", { ws.rippleClose() })
        }
        Title("Add")
        FlowRow2 { Btn("Text", { text = "Your text" }); Btn("Rectangle", { ws.addShape(false) }); Btn("Ellipse", { ws.addShape(true) }); Btn("Colour", { ws.addSolid(0xFF1B2030.toInt()) }) }
        if (l != null) {
            Title("Selected: ${l.name}")
            Dim("Speed")
            FlowRow2 { listOf(0.25f, 0.5f, 1f, 2f, 4f).forEach { s -> Chip("${s}×", abs(l.speed - s) < 0.01f) {
                val len = ((l.outF - l.inF) * l.speed / s).roundToInt().coerceAtLeast(1); l.speed = s; l.outF = l.inF + len; if (l.outF > ws.project.dur) ws.project.dur = l.outF; ws.touch(); ws.commit() } } }
            AnimSlider(ws, "Opacity", l.op, 0f, 1f)
            AnimSlider(ws, "Scale", l.sx, 0.05f, 4f, also = l.sy)
            AnimSlider(ws, "Position X", l.px, -ws.project.w.toFloat(), 2f * ws.project.w)
            AnimSlider(ws, "Position Y", l.py, -ws.project.h.toFloat(), 2f * ws.project.h)
            Dim("Fade, zoom and move with the ◇ keyframe button beside each slider.")
        }
        Title("Project format")
        Dim("${ws.project.w}×${ws.project.h} · ${ws.project.fps.roundToInt()} fps · ${if (ws.project.codec == "hevc") "HEVC" else "H.264"} · ${ws.project.bitrate / 1_000_000} Mbps — change any time.")
        Btn("Aspect ratio, resolution, codec, bitrate…", onFormat)
        Dim("Export from the button at the top: re-rendered video, lossless cut without re-rendering, or PNG / EXR sequences.")
    }
    text?.let { t0 -> var t by remember { mutableStateOf(t0) }
        AlertDialog(onDismissRequest = { text = null }, containerColor = pal.surface, title = { Title("Text") },
            text = { OutlinedTextField(t, { t = it }, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { Btn("Add", { ws.addText(t); text = null }, primary = true) }, dismissButton = { Btn("Cancel", { text = null }) }) }
}

// ============================================================ compositing mode
@Composable
fun CompPanel(ws: Workspace, onImport: () -> Unit, onFiles: () -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TABS.forEachIndexed { i, n -> Chip(n, tab == i) { tab = i; ws.tool = 0 } }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (tab) {
                0 -> LayersTab(ws, onImport, onFiles)
                1 -> TransformTab(ws)
                2 -> EffectsTab(ws)
                3 -> MasksTab(ws)
                4 -> TrackTab(ws)
                5 -> RotoTab(ws)
                6 -> ColourTab(ws)
                7 -> DepthTab(ws)
                8 -> ScopesTab(ws)
            }
        }
    }
}

@Composable
fun NeedLayer(ws: Workspace, content: @Composable (Layer) -> Unit) {
    val l = ws.layer
    if (l == null) Dim("Select a layer on the timeline first.") else content(l)
}

@Composable
fun KeyBtn(a: Anim, t: Float, onClick: () -> Unit) {
    val p = LocalPal.current
    Text(if (a.hasKey(t)) "◆" else "◇", color = if (a.animated()) p.accent2 else p.dim, fontSize = 20.sp, modifier = Modifier.pressable(onClick).padding(start = 8.dp, end = 2.dp))
}

/** Slider bound to an animatable value; the diamond adds / removes a keyframe at the playhead. */
@Composable
fun AnimSlider(ws: Workspace, label: String, a: Anim, min: Float, max: Float, step: Float = 0f, also: Anim? = null) {
    val r = ws.rev; val t = ws.frame.toFloat()
    LSlider(label, a.at(t), min, max, { v -> ws.setProp(a, v); also?.let { ws.setProp(it, v) } }, { ws.commit() }, step) {
        KeyBtn(a, t) { ws.setKey(a); also?.let { if (it.hasKey(t) != a.hasKey(t)) it.toggleKey(t) } }
    }
}

@Composable
fun LayersTab(ws: Workspace, onImport: () -> Unit, onFiles: () -> Unit) {
    val r = ws.rev; val pal = LocalPal.current; var text by remember { mutableStateOf<String?>(null) }
    FlowRow2 {
        Btn("＋ Import", onImport, primary = true); Btn("Files", onFiles); Btn("Solid", { ws.addSolid(0xFF2F6BFF.toInt()) }); Btn("Text", { text = "Your text" })
        Btn("Shape", { ws.addShape(false) }); Btn("Adjustment", { ws.addAdjustment() })
    }
    Dim("Import many images of the same type at once to get an image / EXR sequence layer.")
    for (l in ws.project.layers.asReversed()) {
        val sel = l.id == ws.selected
        Glass(Modifier.fillMaxWidth().pressable({ ws.selected = l.id; ws.touch() }), corner = 26, glow = sel) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (l.visible) "👁" else "—", fontSize = 18.sp, modifier = Modifier.pressable({ l.visible = !l.visible; ws.touch(); ws.commit() }).padding(4.dp))
                Column(Modifier.weight(1f)) { Text(l.name, color = pal.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Dim(listOf("Solid", "Image", "Video", "Sequence", "Text", "Shape", "Adjustment")[l.type] + " · " + BLEND_NAMES[l.blend] + if (l.effects.isNotEmpty()) " · ${l.effects.size} fx" else "") }
                Text("▲", color = pal.dim, modifier = Modifier.pressable({ ws.selected = l.id; ws.reorder(true) }).padding(6.dp))
                Text("▼", color = pal.dim, modifier = Modifier.pressable({ ws.selected = l.id; ws.reorder(false) }).padding(6.dp))
            }
        }
    }
    text?.let { t0 -> var t by remember { mutableStateOf(t0) }
        AlertDialog(onDismissRequest = { text = null }, containerColor = pal.surface, title = { Title("Text") }, text = { OutlinedTextField(t, { t = it }, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { Btn("Add", { ws.addText(t); text = null }, primary = true) }, dismissButton = { Btn("Cancel", { text = null }) }) }
}

@Composable
fun TransformTab(ws: Workspace) = NeedLayer(ws) { l ->
    val r = ws.rev; val p = ws.project
    Title(l.name)
    AnimSlider(ws, "Position X", l.px, -p.w.toFloat(), 2f * p.w); AnimSlider(ws, "Position Y", l.py, -p.h.toFloat(), 2f * p.h)
    AnimSlider(ws, "Scale X", l.sx, 0.02f, 6f); AnimSlider(ws, "Scale Y", l.sy, 0.02f, 6f)
    AnimSlider(ws, "Rotation (°)", l.rot, -360f, 360f); AnimSlider(ws, "Opacity", l.op, 0f, 1f)
    AnimSlider(ws, "Anchor X", l.ax, 0f, max(1, l.natW).toFloat()); AnimSlider(ws, "Anchor Y", l.ay, 0f, max(1, l.natH).toFloat())
    Dim("Blend mode"); FlowRow2 { BLEND_NAMES.forEachIndexed { i, n -> Chip(n, l.blend == i) { l.blend = i; ws.touch(); ws.commit() } } }
    Toggle("Motion blur (from layer movement)", l.motionBlur) { l.motionBlur = it; ws.touch(); ws.commit() }
    if (l.motionBlur) LSlider("Shutter (0.5 = 180°)", l.shutter, 0.05f, 1f, { l.shutter = it; ws.touch() }, { ws.commit() })
    Dim("Footage motion blur (from the picture itself) is an effect: Effects → Motion blur (footage).")
}

@Composable
fun EffectsTab(ws: Workspace) = NeedLayer(ws) { l ->
    val r = ws.rev; val pal = LocalPal.current; val ctx = LocalContext.current
    var lutTarget by remember { mutableStateOf<Effect?>(null) }
    val lutPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val e = lutTarget
        if (uri != null && e != null) { try { val f = Media.copyIn(ctx, uri, Repo.media(ctx, ws.project.id), Media.displayName(ctx, uri)); e.ref = f.path; ws.touch(); ws.commit() } catch (x: Exception) { ws.toast("Could not read the LUT file") } }
    }
    Dim("Add effect"); FlowRow2 { Fx.list.forEach { d -> Chip(d.title, false) { ws.addEffect(d.type) } } }
    l.effects.toList().forEachIndexed { idx, e ->
        val d = Fx.def(e.type)
        Glass(Modifier.fillMaxWidth(), corner = 22) { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(d.title, color = pal.text, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Switch(e.enabled, { e.enabled = it; ws.touch(); ws.commit() }, colors = SwitchDefaults.colors(checkedTrackColor = pal.accent, checkedThumbColor = pal.bg))
                Text("✕", color = pal.dim, fontSize = 18.sp, modifier = Modifier.pressable({ ws.edit { l.effects.remove(e) }; ws.commit() }).padding(8.dp))
            }
            if (d.hint.isNotEmpty()) Dim(d.hint)
            if (e.type == "lens" || e.type == "dgauss") {
                Dim("Depth source"); FlowRow2 {
                    Chip("Auto (generated)", l.depthRef.isEmpty()) { l.depthRef = ""; ws.touch(); ws.commit() }
                    ws.project.layers.filter { it.id != l.id && (it.type == LT.IMAGE || it.type == LT.SEQ) }.forEach { o -> Chip(o.name, l.depthRef == o.id) { l.depthRef = o.id; ws.touch(); ws.commit() } } }
            }
            if (e.type == "key") FlowRow2 {
                Btn("◎ Pick screen colour", { ws.tool = 5 }, primary = ws.tool == 5)
                Btn("Auto colour", { e.params["custom"]!!.base = 0f; ws.touch(); ws.commit() }, enabled = e.p("custom", 0f) > 0.5f)
                Btn("Click object to remove…", { ws.tool = 6 })
            }
            if (e.type == "lut") { Btn("Choose .cube file…", { lutTarget = e; lutPicker.launch(arrayOf("*/*")) }); Dim(if (e.ref.isEmpty()) "No LUT chosen" else java.io.File(e.ref).name) }
            if (e.type == "pin") { Dim("Track set (needs 4 tracked points)"); FlowRow2 { ws.project.tracks.forEach { tr -> Chip(tr.name, e.ref == tr.id) { e.ref = tr.id; ws.touch(); ws.commit() } } } }
            d.params.filter { it.key !in setOf("dummy", "custom", "sr", "sg", "sb", "kind") }.forEach { pd -> val a = e.params[pd.key]!!; AnimSlider(ws, pd.label, a, pd.min, pd.max, pd.step) }
        } }
    }
    if (l.effects.isEmpty()) Dim("No effects yet. Try Keyer for green screen, Lens blur for depth of field, Colour grade for looks.")
}

@Composable
fun MasksTab(ws: Workspace) = NeedLayer(ws) { l ->
    val r = ws.rev; val pal = LocalPal.current
    FlowRow2 {
        Btn("＋ Draw mask", { val m = Mask(); l.masks.add(m); ws.activeMask = l.masks.size - 1; ws.tool = 1; ws.touch() }, primary = true)
        Btn("▭ Rectangle", { val m = Mask(); m.pts = mutableListOf(0.2f, 0.2f, 0.8f, 0.2f, 0.8f, 0.8f, 0.2f, 0.8f); l.masks.add(m); ws.activeMask = l.masks.size - 1; ws.tool = 0; ws.touch(); ws.commit() })
        Btn("◯ Ellipse", { val m = Mask(); for (i in 0 until 32) { val a = i / 32f * 6.2831855f; m.pts.add(0.5f + 0.35f * cos(a)); m.pts.add(0.5f + 0.35f * sin(a)) }; l.masks.add(m); ws.activeMask = l.masks.size - 1; ws.tool = 0; ws.touch(); ws.commit() })
    }
    if (ws.tool == 1) Btn("✓ Done placing points", { ws.tool = 0; ws.commit() }, primary = true)
    l.masks.forEachIndexed { i, m ->
        val act = ws.activeMask == i
        Glass(Modifier.fillMaxWidth().pressable({ ws.activeMask = i; ws.touch() }), corner = 22, glow = act) { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Mask ${i + 1} · ${m.pts.size / 2} points", color = pal.text, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text("✕", color = pal.dim, fontSize = 18.sp, modifier = Modifier.pressable({ ws.edit { l.masks.remove(m) }; ws.activeMask = -1; ws.commit() }).padding(8.dp))
            }
            if (act) {
                FlowRow2 { listOf("Add", "Subtract", "Intersect").forEachIndexed { k, n -> Chip(n, m.mode == k) { m.mode = k; ws.touch(); ws.commit() } }; Chip("Invert", m.invert) { m.invert = !m.invert; ws.touch(); ws.commit() }
                    Btn("＋ points", { ws.tool = 1 }); Btn("Clear points", { m.pts.clear(); ws.touch(); ws.commit() }) }
                LSlider("Feather (px)", m.feather, 0f, 200f, { m.feather = it; ws.touch() }, { ws.commit() })
                AnimSlider(ws, "Move X", m.ox, -1f, 1f); AnimSlider(ws, "Move Y", m.oy, -1f, 1f); AnimSlider(ws, "Scale", m.scale, 0.05f, 4f); AnimSlider(ws, "Rotate (°)", m.rot, -360f, 360f)
            }
        } }
    }
    Dim("Masks live on the layer, can be keyframed with the ◇ buttons, and combine in order.")
}

@Composable
fun TrackTab(ws: Workspace) = NeedLayer(ws) { l ->
    val r = ws.rev; val pal = LocalPal.current; var n by remember { mutableIntStateOf(60) }
    Title("Motion tracking & match-move")
    Dim("1. Select the footage layer and go to the first frame.  2. Place 1–4 points on high-contrast spots.  3. Track.  4. Attach another layer to the track, or stabilise the footage.")
    FlowRow2 { Btn(if (ws.tool == 2) "✓ Placing points" else "◎ Place points", { ws.tool = if (ws.tool == 2) 0 else 2 }, primary = ws.tool == 2); Btn("Clear points (${ws.pendingPts.size / 2})", { ws.pendingPts.clear() }) }
    Dim("Frames to track"); FlowRow2 { listOf(15, 30, 60, 120, 300).forEach { Chip("$it", n == it) { n = it } } }
    FlowRow2 { Btn("Track forward ▶", { ws.tool = 0; ws.trackRange(true, n) }, primary = true); Btn("◀ Track backward", { ws.tool = 0; ws.trackRange(false, n) }) }
    ws.project.tracks.toList().forEach { tr ->
        Glass(Modifier.fillMaxWidth(), corner = 22, glow = l.linkTrack == tr.id) { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${tr.name} · ${tr.frames.size} frames · ${(tr.frames[tr.startFrame]?.size ?: 0) / 2} pts", color = pal.text, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text("✕", color = pal.dim, fontSize = 18.sp, modifier = Modifier.pressable({ ws.edit { ws.project.tracks.remove(tr); ws.project.layers.forEach { x -> if (x.linkTrack == tr.id) x.linkTrack = "" } }; ws.commit() }).padding(8.dp))
            }
            FlowRow2 {
                Btn("Match-move “${l.name}”", { ws.attachToTrack(tr.id, 0) }, primary = l.linkTrack == tr.id && l.linkMode == 0)
                Btn("Stabilise “${l.name}”", { ws.attachToTrack(tr.id, 1) }, primary = l.linkTrack == tr.id && l.linkMode == 1)
                Btn("Corner pin", { ws.addEffect("pin"); l.effects.lastOrNull()?.ref = tr.id; ws.touch(); ws.commit() })
                if (l.linkTrack == tr.id) Btn("Detach", { ws.attachToTrack("", 0) })
            }
        } }
    }
    Dim("Tracking drift-corrects against the first frame. Use 4 points (corners of a screen/sign) for a corner pin; 2+ points give rotation and scale too.")
}

@Composable
fun RotoTab(ws: Workspace) = NeedLayer(ws) { l ->
    val r = ws.rev; var n by remember { mutableIntStateOf(30) }
    Title("Rotoscoping")
    Dim("Paint green over the subject and red over the background, then Create matte. Propagate carries the matte across frames using motion estimation, re-fitting to edges each frame. (Classical algorithm — not a neural network.)")
    FlowRow2 { Btn("● Subject", { ws.tool = 3 }, primary = ws.tool == 3); Btn("● Background", { ws.tool = 4 }, primary = ws.tool == 4); Btn("Stop painting", { ws.tool = 0 }); Btn("Clear strokes", { ws.clearStrokes() }) }
    Btn("Create matte on this frame", { ws.tool = 0; ws.rotoApply() }, Modifier.fillMaxWidth(), primary = true)
    Dim("Propagate for N frames"); FlowRow2 { listOf(10, 30, 60, 120).forEach { Chip("$it", n == it) { n = it } } }
    FlowRow2 { Btn("Forward ▶", { ws.rotoPropagate(true, n) }); Btn("◀ Backward", { ws.rotoPropagate(false, n) }) }
    Toggle("Use matte on this layer", l.roto) { l.roto = it; ws.touch(); ws.commit() }
    Dim("With a Keyer effect on the layer the matte becomes its hint (best edges on green screen); without one it cuts the layer out directly.")
    Btn("Delete mattes of this layer", { ws.rotoClear() })

    val ctx = LocalContext.current
    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) ws.importModel(uri) }
    Title("AI matte (neural network)")
    Dim(if (Ai.hasModel(ctx)) "Matting model installed. It is recurrent: it remembers the previous frames, so hair and edges stay stable. Trained on people." else "No model installed. The GitHub build bundles one automatically; or import any Robust Video Matting .onnx below.")
    Dim("Run it, then add a Keyer to the layer: the AI matte becomes the keyer's hint (AI shape + physical screen unmixing).")
    FlowRow2 {
        Btn("AI matte this frame", { ws.aiMatte(true, 1) }, primary = true)
        Btn("Forward ▶ $n", { ws.aiMatte(true, n) }); Btn("◀ Backward $n", { ws.aiMatte(false, n) })
        Btn("Import model…", { modelPicker.launch(arrayOf("*/*")) })
    }
    Title("Remove unwanted objects")
    Dim("Tap a tripod, light stand, rig or anything else that is not the subject. It is keyed out; use Propagate to follow it through the shot. If the layer has a subject matte, the subject is protected.")
    FlowRow2 {
        Btn(if (ws.tool == 6) "✓ Tap objects…" else "☝ Tap object to remove", { ws.tool = if (ws.tool == 6) 0 else 6 }, primary = ws.tool == 6)
        Btn("Propagate ▶ $n", { ws.tool = 0; ws.rotoPropagate(true, n, true) }); Btn("◀ Propagate $n", { ws.tool = 0; ws.rotoPropagate(false, n, true) })
        Btn("Restore all", { ws.excludeClear() })
    }
}

@Composable
fun ColourTab(ws: Workspace) = NeedLayer(ws) { l ->
    val r = ws.rev; val g = l.effects.lastOrNull { it.type == "grade" }
    if (g == null) { Dim("This layer has no colour grade yet."); Btn("Add colour grade", { ws.addEffect("grade") }, primary = true); return@NeedLayer }
    var ch by remember { mutableIntStateOf(0) }
    FlowRow2 { listOf("Master", "Red", "Green", "Blue").forEachIndexed { i, n -> Chip(n, ch == i) { ch = i } } }
    CurveEditor(g, ch, r, onChange = { ws.touch() }, onDone = { ws.commit() })
    Dim("Tap the graph to add a point, drag to move, long-press a point to remove it.")
    Btn("Reset curve", { g.curves[ch] = floatArrayOf(0f, 0f, 1f, 1f); ws.touch(); ws.commit() })
    for (k in listOf("ev", "temp", "tint", "con", "sat", "mix")) { val pd = Fx.def("grade").params.first { it.key == k }; AnimSlider(ws, pd.label, g.params[k]!!, pd.min, pd.max) }
    Title("Colour wheels")
    Dim("Drag the dot to push colour into shadows (lift), midtones (gamma) or highlights (gain). Sliders below each wheel change that range's brightness.")
    val tt = ws.frame.toFloat()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        Wheel(ws, "Lift", arrayOf(g.params["liftr"]!!, g.params["liftg"]!!, g.params["liftb"]!!), 0.12f, -0.3f, 0.3f)
        Wheel(ws, "Gamma", arrayOf(g.params["gamr"]!!, g.params["gamg"]!!, g.params["gamb"]!!), 0.5f, 0.3f, 3f)
        Wheel(ws, "Gain", arrayOf(g.params["gainr"]!!, g.params["gaing"]!!, g.params["gainb"]!!), 0.5f, 0f, 3f)
    }
    FlowRow2 { Btn("Key all wheels", { listOf("liftr", "liftg", "liftb", "gamr", "gamg", "gamb", "gainr", "gaing", "gainb").forEach { k -> val a = g.params[k]!!; if (!a.hasKey(tt)) a.toggleKey(tt) }; ws.touch(); ws.commit() }) }
    Title("LUTs")
    val ctx = LocalContext.current
    var pendingLut by remember { mutableStateOf<Effect?>(null) }
    val lutPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val e = pendingLut
        if (uri != null && e != null) { try { val f = Media.copyIn(ctx, uri, Repo.media(ctx, ws.project.id), Media.displayName(ctx, uri)); e.ref = f.path; ws.touch(); ws.commit() } catch (x: Exception) { ws.toast("Could not read the LUT file") } }
    }
    FlowRow2 {
        Btn("Import .cube LUT…", { ws.addEffect("lut"); pendingLut = l.effects.lastOrNull(); lutPicker.launch(arrayOf("*/*")) })
        Btn("Export this grade as .cube", { ws.exportCube(g) })
    }
    Dim("LUTs run in display space (Rec.709 look LUTs). Imported LUTs appear under Effects → LUT with an amount slider.")
}

/** Colour wheel bound to three channel values (R,G,B).  Position = colour cast, the master slider shifts all three. */
@Composable
fun Wheel(ws: Workspace, label: String, a: Array<Anim>, range: Float, lo: Float, hi: Float) {
    val r = ws.rev; val t = ws.frame.toFloat(); val pal = LocalPal.current
    val v = FloatArray(3) { a[it].at(t) }; val m = (v[0] + v[1] + v[2]) / 3f
    val c = FloatArray(3) { v[it] - m }
    val px = (c[0] - 0.5f * c[1] - 0.5f * c[2]) / range; val py = 0.866f * (c[1] - c[2]) / range
    val cs = floatArrayOf(1f, -0.5f, -0.5f); val sn = floatArrayOf(0f, 0.866f, -0.866f)
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(108.dp)) {
        Dim(label)
        fun setFrom(x: Float, y: Float, size: Float) {
            var ux = (x - size / 2f) / (size / 2f); var uy = (y - size / 2f) / (size / 2f)
            val d = hypot(ux, uy); if (d > 1f) { ux /= d; uy /= d }
            val mm = (a[0].at(t) + a[1].at(t) + a[2].at(t)) / 3f
            for (k in 0..2) ws.setProp(a[k], (mm + 2f / 3f * range * (ux * cs[k] + uy * sn[k])).coerceIn(lo, hi))
        }
        Canvas(Modifier.size(96.dp).pointerInput(Unit) { detectDragGestures(onDragEnd = { ws.commit() }) { ch, _ -> setFrom(ch.position.x, ch.position.y, size.width.toFloat()) } }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { for (k in 0..2) { val base = if (lo < 0f) 0f else 1f; ws.setProp(a[k], base) }; ws.commit() }, onTap = { o -> setFrom(o.x, o.y, size.width.toFloat()); ws.commit() }) }) {
            val rad = size.minDimension / 2f; val ctr = Offset(size.width / 2f, size.height / 2f)
            drawCircle(Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)), rad, ctr)
            drawCircle(Brush.radialGradient(listOf(Color(0xFF808080), Color(0x00808080)), ctr, rad), rad, ctr)
            drawCircle(Color.White, rad, ctr, style = Stroke(1.5.dp.toPx()))
            val pp = Offset(ctr.x + px.coerceIn(-1f, 1f) * rad, ctr.y + py.coerceIn(-1f, 1f) * rad)
            drawCircle(Color.Black, 8.dp.toPx(), pp); drawCircle(Color.White, 6.dp.toPx(), pp, style = Stroke(2.dp.toPx()))
        }
        Slider(m, { nv -> for (k in 0..2) ws.setProp(a[k], (a[k].at(t) + (nv - (a[0].at(t) + a[1].at(t) + a[2].at(t)) / 3f)).coerceIn(lo, hi)) }, onValueChangeFinished = { ws.commit() }, valueRange = lo..hi,
            colors = SliderDefaults.colors(thumbColor = pal.accent, activeTrackColor = pal.accent, inactiveTrackColor = pal.surfaceHi))
    }
}

@Composable
fun CurveEditor(e: Effect, ch: Int, rev: Int, onChange: () -> Unit, onDone: () -> Unit) {
    val pal = LocalPal.current
    val col = listOf(Color.White, Color(0xFFFF5252), Color(0xFF69F0AE), Color(0xFF40C4FF))[ch]
    var dragIdx by remember { mutableIntStateOf(-1) }
    Canvas(Modifier.fillMaxWidth().aspectRatio(1.4f).clip0().background(pal.bg)
        .pointerInput(ch) {
            fun findNear(o: Offset): Int { val c = e.curves[ch]; var best = -1; var bd = 40f * density
                for (i in 0 until c.size / 2) { val d = hypot(c[2 * i] * size.width - o.x, (1 - c[2 * i + 1]) * size.height - o.y); if (d < bd) { bd = d; best = i } }; return best }
            detectDragGestures(onDragStart = { o ->
                var i = findNear(o)
                if (i < 0) { val c = e.curves[ch]; val nx = (o.x / size.width).coerceIn(0f, 1f); val ny = (1 - o.y / size.height).coerceIn(0f, 1f)
                    e.curves[ch] = (c.toList() + listOf(nx, ny)).toFloatArray(); sortPts(e, ch); i = findNear(o) }
                dragIdx = i
            }, onDragEnd = { dragIdx = -1; onDone() }, onDragCancel = { dragIdx = -1 }) { change, _ ->
                val c = e.curves[ch]; val i = dragIdx
                if (i >= 0 && i < c.size / 2) {
                    var nx = (change.position.x / size.width).coerceIn(0f, 1f); val ny = (1 - change.position.y / size.height).coerceIn(0f, 1f)
                    if (i == 0) nx = 0f; if (i == c.size / 2 - 1) nx = 1f
                    c[2 * i] = nx; c[2 * i + 1] = ny; sortPts(e, ch); dragIdx = nearestIdx(e.curves[ch], nx, ny); onChange()
                }
            }
        }
        .pointerInput(ch) { detectTapGestures(onLongPress = { o: Offset ->
            val c = e.curves[ch]; var best = -1; var bd = 40f * density
            for (i in 1 until c.size / 2 - 1) { val d = hypot(c[2 * i] * size.width - o.x, (1 - c[2 * i + 1]) * size.height - o.y); if (d < bd) { bd = d; best = i } }
            if (best > 0) { val l = c.toMutableList(); l.removeAt(2 * best + 1); l.removeAt(2 * best); e.curves[ch] = l.toFloatArray(); onChange(); onDone() } }) }
    ) {
        for (i in 1..3) { val x = size.width * i / 4; val y = size.height * i / 4; drawLine(Color(0x22FFFFFF), Offset(x, 0f), Offset(x, size.height)); drawLine(Color(0x22FFFFFF), Offset(0f, y), Offset(size.width, y)) }
        drawLine(Color(0x33FFFFFF), Offset(0f, size.height), Offset(size.width, 0f))
        val lut = curveLut(e.curves[ch]); val path = Path()
        for (i in 0 until 256) { val x = i / 255f * size.width; val y = (1 - lut[i].coerceIn(0f, 1f)) * size.height; if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
        drawPath(path, col, style = Stroke(2.dp.toPx()))
        val c = e.curves[ch]; for (i in 0 until c.size / 2) drawCircle(col, 7.dp.toPx(), Offset(c[2 * i] * size.width, (1 - c[2 * i + 1]) * size.height), style = Stroke(2.dp.toPx()))
    }
}
private fun Modifier.clip0(): Modifier = this.clip(RoundedCornerShape(12.dp))
private fun sortPts(e: Effect, ch: Int) {
    val c = e.curves[ch]; val n = c.size / 2; val idx = (0 until n).sortedBy { c[2 * it] }
    val o = FloatArray(c.size); idx.forEachIndexed { k, i -> o[2 * k] = c[2 * i]; o[2 * k + 1] = c[2 * i + 1] }; e.curves[ch] = o
}
private fun nearestIdx(c: FloatArray, x: Float, y: Float): Int { var b = 0; var bd = Float.MAX_VALUE
    for (i in 0 until c.size / 2) { val d = hypot(c[2 * i] - x, c[2 * i + 1] - y); if (d < bd) { bd = d; b = i } }; return b }

@Composable
fun DepthTab(ws: Workspace) = NeedLayer(ws) { l ->
    val r = ws.rev; val pal = LocalPal.current
    Title("AI depth (Depth Anything V2 Small)")
    val ctx0 = androidx.compose.ui.platform.LocalContext.current
    Toggle("Use AI depth for depth of field", Prefs.aiDepth) { Prefs.aiDepth = it; Prefs.save(); DepthAi.clearCache(); ws.touch() }
    if (!DepthAi.available(ctx0)) Dim("AI depth model not bundled in this build - depth falls back to the classical estimator.")
    Toggle("Show depth map in viewer", ws.depthView) { ws.depthView = it; ws.requestRender() }
    Btn("Export depth map(s) – 16-bit PNG", { ws.exportDepth() }, Modifier.fillMaxWidth())
    Dim("Images export one PNG, video exports a numbered PNG sequence (near = black, far = white) to Files → exports.")
    Title("Depth map")
    Dim("Generate a depth map for this layer (haze, ground-plane and sharpness cues, edge-aware). It becomes a hidden layer that Lens blur and Depth gaussian blur use as their depth source. Or import a depth image / EXR Z pass as a layer and pick it in the effect.")
    Btn("Generate depth map from this layer", { ws.makeDepthLayer() }, Modifier.fillMaxWidth(), primary = true)
    Dim("For moving footage keep the effect on “Auto”, which regenerates depth on every frame.")
    Title("Render passes (OpenEXR)")
    val isExr = (l.type == LT.IMAGE && l.src.endsWith(".exr", true)) || l.type == LT.SEQ
    if (!isExr) Dim("Select an EXR layer to choose between its passes.") else {
        val path = if (l.type == LT.SEQ) java.io.File(l.src).listFiles()?.sortedBy { it.name }?.firstOrNull { it.extension.equals("exr", true) }?.path else l.src
        val names = remember(path) { if (path == null) emptyList() else Native.nExrChannels(path).drop(2) }
        if (names.isEmpty()) Dim("No channels found (tiled and multipart EXRs are not supported yet).") else {
            Dim("Beauty or any single channel (shown as grey, e.g. depth.Z, N.X, AO)")
            FlowRow2 { Chip("Beauty RGBA", l.exrPass == "RGBA") { l.exrPass = "RGBA"; ws.touch(); ws.commit() }
                names.filter { it !in listOf("R", "G", "B", "A") }.forEach { n -> Chip(n, l.exrPass == n) { l.exrPass = n; ws.touch(); ws.commit() } } }
            Dim("Channels: ${names.joinToString(", ")}")
        }
        Dim("Preview exposure for HDR values is in Settings.")
    }
}

@Composable
fun ScopesTab(ws: Workspace) {
    val r = ws.rev; val pal = LocalPal.current
    FlowRow2 { listOf("Histogram", "Waveform", "RGB parade", "Vectorscope").forEachIndexed { i, n -> Chip(n, ws.scopeKind == i) { ws.scopeKind = i; ws.requestRender() } } }
    val b = ws.scopeBmp
    if (b != null) androidx.compose.foundation.Image(b, null, Modifier.fillMaxWidth().aspectRatio(2f).clip0(), filterQuality = androidx.compose.ui.graphics.FilterQuality.None)
    else Dim("Scopes update as you edit or play.")
    if (!Prefs.showScopes) Dim("Live scopes are switched off in Settings.")
    Dim("Measured on the final composite, after all layers and effects.")
}
