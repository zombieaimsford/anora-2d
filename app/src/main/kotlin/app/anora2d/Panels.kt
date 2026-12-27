package app.anora2d

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.platform.LocalContext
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.*

@Composable
fun RightContent(ws: Workspace, prop: String, onFormat: () -> Unit) {
    val r = ws.rev
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        when (prop) {
            "xform" -> TransformTab(ws); "fx" -> EffectsTab(ws); "masks" -> MasksTab(ws); "track" -> TrackTab(ws); "roto" -> RotoTab(ws)
            "colour" -> ColourTab(ws); "depth" -> DepthTab(ws); "timing" -> TimingTab(ws); "scopes" -> ScopesTab(ws); else -> ProjectTab(ws, onFormat)
        }
    }
}

@Composable
fun PanelHead(title: String, hint: String = "") {
    Title(title); if (hint.isNotEmpty()) Dim(hint)
}

@Composable
fun TimingTab(ws: Workspace) = NeedLayer(ws) { l ->
    val r = ws.rev
    Title("Timing · ${l.name}")
    Dim("Speed")
    FlowRow2 { listOf(0.25f, 0.5f, 1f, 2f, 4f).forEach { s -> Chip("${s}×", abs(l.speed - s) < 0.01f) {
        val len = ((l.outF - l.inF) * l.speed / s).roundToInt().coerceAtLeast(1); l.speed = s; l.outF = l.inF + len; if (l.outF > ws.project.dur) ws.project.dur = l.outF; ws.touch(); ws.commit() } } }
    LSlider("In frame", l.inF.toFloat(), 0f, ws.project.dur.toFloat(), { l.inF = it.roundToInt().coerceAtMost(l.outF - 1); ws.touch() }, { ws.commit() }, 1f)
    LSlider("Out frame", l.outF.toFloat(), 1f, ws.project.dur.toFloat() * 2f, { l.outF = it.roundToInt().coerceAtLeast(l.inF + 1); if (l.outF > ws.project.dur) ws.project.dur = l.outF; ws.touch() }, { ws.commit() }, 1f)
}

@Composable
fun ProjectTab(ws: Workspace, onFormat: () -> Unit) {
    Title("Project")
    Dim("${ws.project.w}×${ws.project.h} · ${ws.project.fps.roundToInt()} fps · ${if (ws.project.codec == "hevc") "HEVC" else "H.264"} · ${ws.project.bitrate / 1_000_000} Mbps")
    Btn("Aspect ratio, resolution, codec, bitrate…", onFormat)
}

@Composable
fun NeedLayer(ws: Workspace, content: @Composable (Layer) -> Unit) {
    val l = ws.layer
    if (l == null) Dim("Select a layer on the timeline first.") else content(l)
}

@Composable
fun KeyBtn(a: Anim, t: Float, onClick: () -> Unit) {
    val p = LocalPal.current
    Text(if (a.hasKey(t)) "◆" else "◇", color = if (a.animated()) p.accent2 else p.dim, fontSize = 15.sp, modifier = Modifier.pressable(onClick).padding(start = 8.dp, end = 2.dp))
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
fun TransformTab(ws: Workspace) = NeedLayer(ws) { l ->
    val r = ws.rev; val p = ws.project
    Title(l.name)
    ParentPicker(ws, l)
    AnimSlider(ws, "Position X", l.px, -p.w.toFloat(), 2f * p.w); AnimSlider(ws, "Position Y", l.py, -p.h.toFloat(), 2f * p.h)
    AnimSlider(ws, "Scale X", l.sx, 0.02f, 6f); AnimSlider(ws, "Scale Y", l.sy, 0.02f, 6f)
    AnimSlider(ws, "Rotation (°)", l.rot, -360f, 360f); AnimSlider(ws, "Opacity", l.op, 0f, 1f)
    AnimSlider(ws, "Anchor X", l.ax, 0f, max(1, l.natW).toFloat()); AnimSlider(ws, "Anchor Y", l.ay, 0f, max(1, l.natH).toFloat())
    Dim("Blend mode"); FlowRow2 { BLEND_NAMES.forEachIndexed { i, n -> Chip(n, l.blend == i) { l.blend = i; ws.touch(); ws.commit() } } }
    Toggle("Motion blur (from layer movement)", l.motionBlur) { l.motionBlur = it; ws.touch(); ws.commit() }
    if (l.motionBlur) LSlider("Shutter (0.5 = 180°)", l.shutter, 0.05f, 1f, { l.shutter = it; ws.touch() }, { ws.commit() })
    Dim("Footage motion blur (from the picture itself) is an effect: Effects → Motion blur (footage).")
}

/** After-Effects-style thin row: click to expand its controls, click again to fold it back to one line. */
@Composable
fun FxCard(title: String, open: Boolean, onToggle: () -> Unit, head: @Composable RowScope.() -> Unit = {}, body: @Composable ColumnScope.() -> Unit) {
    val p = LocalPal.current; val sh = RoundedCornerShape(7.dp)
    Column(Modifier.fillMaxWidth().animateContentSize().background(if (open) p.surface else Color.Transparent, sh).border(1.dp, Color.White.copy(alpha = if (open) 0.08f else 0.04f), sh)) {
        Row(Modifier.fillMaxWidth().height(34.dp).pressable(onToggle).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Ico(if (open) Ic.Down else Ic.Right, if (open) p.accent else p.dim, 12.dp)
            Text(title, color = if (open) p.text else p.dim, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            head()
        }
        if (open) Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 8.dp, top = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp), content = body)
    }
}

private fun hex(e: Effect): String = "#%02X%02X%02X".format((e.p("sr", 0f) * 255).roundToInt(), (e.p("sg", 0f) * 255).roundToInt(), (e.p("sb", 0f) * 255).roundToInt())

/** Round-square swatch of the keyed colour plus its value; shown at the top right of the Keyer. */
@Composable
fun KeySwatch(e: Effect) {
    val p = LocalPal.current; val custom = e.p("custom", 0f) > 0.5f
    val c = Color(e.p("sr", 0f), e.p("sg", 0f), e.p("sb", 0f))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(if (custom) hex(e) else "Auto", color = p.dim, fontSize = 9.sp, maxLines = 1)
        Box(Modifier.size(17.dp).background(if (custom) c else c.copy(alpha = 0.5f), RoundedCornerShape(5.dp)).border(1.dp, Color.White.copy(alpha = 0.45f), RoundedCornerShape(5.dp)))
    }
}

/** Hue / saturation disc + brightness stepper that writes the keyer's screen colour. */
@Composable
fun KeyColourWheel(ws: Workspace, e: Effect) {
    val p = LocalPal.current
    val hsv = FloatArray(3).also { android.graphics.Color.RGBToHSV((e.p("sr", 0f) * 255).roundToInt(), (e.p("sg", 0f) * 255).roundToInt(), (e.p("sb", 0f) * 255).roundToInt(), it) }
    var v by remember { mutableFloatStateOf(hsv[2].coerceIn(0.05f, 1f)) }
    fun apply(h: Float, s: Float, vv: Float) {
        val c = android.graphics.Color.HSVToColor(floatArrayOf(h, s.coerceIn(0f, 1f), vv))
        e.params["sr"]!!.base = android.graphics.Color.red(c) / 255f; e.params["sg"]!!.base = android.graphics.Color.green(c) / 255f; e.params["sb"]!!.base = android.graphics.Color.blue(c) / 255f
        e.params["custom"]!!.base = 1f; ws.touch()
    }
    fun pick(o: Offset, sz: Float) {
        val ux = (o.x - sz / 2) / (sz / 2); val uy = (o.y - sz / 2) / (sz / 2)
        var h = Math.toDegrees(atan2(uy, ux).toDouble()).toFloat(); if (h < 0) h += 360f
        apply(h, hypot(ux, uy), v)
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(Modifier.size(118.dp).pointerInput(Unit) { detectDragGestures(onDragEnd = { ws.commit() }) { ch, _ -> ch.consume(); pick(ch.position, size.width.toFloat()) } }
            .pointerInput(Unit) { detectTapGestures { o -> pick(o, size.width.toFloat()); ws.commit() } }) {
            val rad = size.minDimension / 2f; val ctr = Offset(size.width / 2f, size.height / 2f)
            drawCircle(Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red), ctr), rad, ctr)
            drawCircle(Brush.radialGradient(listOf(Color.White, Color.Transparent), ctr, rad), rad, ctr)
            drawCircle(Color.Black.copy(alpha = 1f - v), rad, ctr)
            drawCircle(Color.White, rad, ctr, style = Stroke(1.5.dp.toPx()))
            if (e.p("custom", 0f) > 0.5f) { val a = Math.toRadians(hsv[0].toDouble()); val pp = Offset(ctr.x + (cos(a) * hsv[1] * rad).toFloat(), ctr.y + (sin(a) * hsv[1] * rad).toFloat())
                drawCircle(Color.Black, 7.dp.toPx(), pp); drawCircle(Color.White, 5.dp.toPx(), pp, style = Stroke(2.dp.toPx())) }
        }
        LSlider("Brightness", v, 0.05f, 1f, { v = it; val h2 = hsv; apply(h2[0], h2[1], v) }, { ws.commit() })
    }
}

@Composable
fun EffectsTab(ws: Workspace) = NeedLayer(ws) { l ->
    val r = ws.rev; val pal = LocalPal.current; val ctx = LocalContext.current
    var lutTarget by remember { mutableStateOf<Effect?>(null) }
    var addOpen by remember { mutableStateOf(false) }
    val lutPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val e = lutTarget
        if (uri != null && e != null) { try { val f = Media.copyIn(ctx, uri, Repo.media(ctx, ws.project.id), Media.displayName(ctx, uri)); e.ref = f.path; ws.touch(); ws.commit() } catch (x: Exception) { ws.toast("Could not read the LUT file") } }
    }
    Box {
        Btn("＋ Add effect ▾", { addOpen = true }, Modifier.fillMaxWidth(), primary = true)
        DropdownMenu(expanded = addOpen, onDismissRequest = { addOpen = false }) {
            Fx.list.forEach { d -> DropdownMenuItem(text = { Text(d.title, fontSize = 13.sp) }, onClick = { ws.addEffect(d.type); addOpen = false }) }
        }
    }
    if (l.effects.isEmpty()) Dim("No effects on this layer.") else Dim("Applied top to bottom. Drag ≡ to reorder.")
    l.effects.toList().forEachIndexed { idx, e ->
        val d = Fx.def(e.type)
        key(e) {
            var open by remember { mutableStateOf(false) }
            var wheel by remember { mutableStateOf(false) }
            FxCard(d.title, open, { open = !open }, head = {
                val changed = ws.rev
                Text("≡", color = pal.dim, fontSize = 17.sp, modifier = Modifier.dragReorder(e, 30f, false, { dir -> ws.moveEffect(l, e, dir) }) { ws.commit() }.padding(horizontal = 8.dp))
                if (e.type == "key") { KeySwatch(e); Ico(Ic.Pipette, if (ws.tool == 5) pal.accent else pal.text, 16.dp, Modifier.pressable({ ws.tool = if (ws.tool == 5) 0 else 5; if (ws.tool == 5) { open = true; ws.eyeX = 0.5f; ws.eyeY = 0.5f } }).padding(4.dp)) }
                IconBtn(if (e.enabled) Ic.Eye else Ic.EyeOff, { e.enabled = !e.enabled; ws.touch(); ws.commit() }, size = 26, iconSize = 15)
                IconBtn(Ic.Trash, { ws.removeEffect(l, e) }, size = 26, iconSize = 15)
            }) {
                if (d.hint.isNotEmpty()) Dim(d.hint)
                if (e.type == "gauss") { Dim("Blur type"); FlowRow2 { Fx.GAUSS_KINDS.forEachIndexed { i, n -> Chip(n, e.p("kind", 0f).roundToInt() == i) { e.params["kind"]!!.base = i.toFloat(); ws.touch(); ws.commit() } } } }
                if (e.type == "lens") { Dim("Blur type (bokeh shape)"); FlowRow2 { Fx.LENS_KINDS.forEachIndexed { i, n -> Chip(n, e.p("kind", 0f).roundToInt() == i) { e.params["kind"]!!.base = i.toFloat(); ws.touch(); ws.commit() } } } }
                if (e.type == "lens" || e.type == "dgauss") {
                    Dim("Depth source"); FlowRow2 {
                        Chip("Auto (generated)", l.depthRef.isEmpty()) { l.depthRef = ""; ws.touch(); ws.commit() }
                        ws.project.layers.filter { it.id != l.id && (it.type == LT.IMAGE || it.type == LT.SEQ) }.forEach { o -> Chip(o.name, l.depthRef == o.id) { l.depthRef = o.id; ws.touch(); ws.commit() } } }
                }
                if (e.type == "key") {
                    FlowRow2 {
                        Btn(if (ws.tool == 5) "✓ Eyedropper on – drag loupe" else "Eyedropper", { ws.tool = if (ws.tool == 5) 0 else 5; ws.eyeX = 0.5f; ws.eyeY = 0.5f }, primary = ws.tool == 5)
                        Btn("Auto colour", { e.params["custom"]!!.base = 0f; ws.touch(); ws.commit() }, enabled = e.p("custom", 0f) > 0.5f)
                        Btn("Remove object…", { ws.tool = 6 })
                    }
                    Row(Modifier.fillMaxWidth().pressable({ wheel = !wheel }), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Ico(if (wheel) Ic.Down else Ic.Right, pal.dim, 12.dp); Text("Choose colour manually", color = pal.dim, fontSize = 11.sp, modifier = Modifier.weight(1f)); KeySwatch(e)
                    }
                    if (wheel) KeyColourWheel(ws, e)
                }
                if (e.type == "lut") { Btn("Choose .cube file…", { lutTarget = e; lutPicker.launch(arrayOf("*/*")) }); Dim(if (e.ref.isEmpty()) "No LUT chosen" else java.io.File(e.ref).name) }
                if (e.type == "pin") { Dim("Track set (needs 4 tracked points)"); FlowRow2 { ws.project.tracks.forEach { tr -> Chip(tr.name, e.ref == tr.id) { e.ref = tr.id; ws.touch(); ws.commit() } } } }
                if (e.type == "grade") { Btn("Open colour tools…", { ws.popups.add("wheels") }) }
                d.params.filter { it.key !in setOf("dummy", "custom", "sr", "sg", "sb", "kind") }.forEach { pd -> val a = e.params[pd.key]!!; AnimSlider(ws, pd.label, a, pd.min, pd.max, pd.step) }
            }
        }
    }
    if (l.effects.isEmpty()) Dim("No effects yet. Try Keyer for green screen, Lens blur for depth of field, Colour grade for looks.")
}

@Composable
fun MasksTab(ws: Workspace) = NeedLayer(ws) { l ->
    val r = ws.rev; val pal = LocalPal.current
    FlowRow2 {
        Btn("✒ Pen pad", { if (l.masks.getOrNull(ws.activeMask) == null) { l.masks.add(Mask()); ws.activeMask = l.masks.size - 1 }
            val m = l.masks[ws.activeMask]; m.sync(); ws.penX = if (m.pts.size >= 2) m.pts[m.pts.size - 2] else 0.5f; ws.penY = if (m.pts.size >= 2) m.pts[m.pts.size - 1] else 0.5f; ws.penCurve = false; ws.tool = 7; ws.touch() }, primary = true)
        Btn("＋ Tap points", { val m = Mask(); l.masks.add(m); ws.activeMask = l.masks.size - 1; ws.tool = 1; ws.touch() })
        Btn("▭ Rectangle", { val m = Mask(); m.pts = mutableListOf(0.2f, 0.2f, 0.8f, 0.2f, 0.8f, 0.8f, 0.2f, 0.8f); l.masks.add(m); ws.activeMask = l.masks.size - 1; ws.tool = 0; ws.touch(); ws.commit() })
        Btn("◯ Ellipse", { val m = Mask(); for (i in 0 until 32) { val a = i / 32f * 6.2831855f; m.pts.add(0.5f + 0.35f * cos(a)); m.pts.add(0.5f + 0.35f * sin(a)) }; l.masks.add(m); ws.activeMask = l.masks.size - 1; ws.tool = 0; ws.touch(); ws.commit() })
    }
    if (ws.tool == 1 || ws.tool == 7) Btn("✓ Done placing points", { ws.tool = 0; ws.commit() }, primary = true)
    l.masks.forEachIndexed { i, m ->
        val act = ws.activeMask == i
        Glass(Modifier.fillMaxWidth().pressable({ ws.activeMask = i; ws.touch() }), corner = 22, glow = act) { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Mask ${i + 1} · ${m.pts.size / 2} points", color = pal.text, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text("✕", color = pal.dim, fontSize = 18.sp, modifier = Modifier.pressable({ ws.edit { l.masks.remove(m) }; ws.activeMask = -1; ws.commit() }).padding(8.dp))
            }
            if (act) {
                FlowRow2 { listOf("Add", "Subtract", "Intersect").forEachIndexed { k, n -> Chip(n, m.mode == k) { m.mode = k; ws.touch(); ws.commit() } }; Chip("Invert", m.invert) { m.invert = !m.invert; ws.touch(); ws.commit() }
                    Btn("✒ Pen pad", { m.sync(); ws.penX = if (m.pts.size >= 2) m.pts[m.pts.size - 2] else 0.5f; ws.penY = if (m.pts.size >= 2) m.pts[m.pts.size - 1] else 0.5f; ws.tool = 7 }); Btn("＋ Tap points", { ws.tool = 1 }); Btn("Clear points", { m.clearPoints(); ws.touch(); ws.commit() }) }
                LSlider("Feather (px)", m.feather, 0f, 200f, { m.feather = it; ws.touch() }, { ws.commit() })
                AnimSlider(ws, "Move X", m.ox, -1f, 1f); AnimSlider(ws, "Move Y", m.oy, -1f, 1f); AnimSlider(ws, "Scale", m.scale, 0.05f, 4f); AnimSlider(ws, "Rotate (°)", m.rot, -360f, 360f)
            }
        } }
    }
    Dim("Pen pad: drag on the pad to move the cursor while you watch the picture, ＋ Add drops a point, ∿ Curve lets the pad bend the current point's tangent handles. Masks live on the layer, can be keyframed with the ◇ buttons, and combine in order.")
}

/** Parent dropdown: pick any other layer of the composition as this layer's parent (hierarchical, one parent can drive many layers). */
@Composable
fun ParentPicker(ws: Workspace, l: Layer) {
    val pal = LocalPal.current; var open by remember { mutableStateOf(false) }
    val cur = ws.project.layer(l.parent); val kids = ws.project.layers.count { it.parent == l.id }
    Dim("Parent" + if (kids > 0) " · drives $kids layer${if (kids > 1) "s" else ""}" else "")
    Box {
        Btn((cur?.name ?: "None") + "  ▾", { open = true }, Modifier.fillMaxWidth())
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.background(pal.surface)) {
            DropdownMenuItem(text = { Text("None (unparent)", color = pal.text, fontSize = 12.sp) }, onClick = { open = false; ws.setParent(l, "") })
            ws.project.layers.asReversed().filter { it.id != l.id && !ws.comp.isDescendant(it, l) }.forEach { o ->
                val d = ws.comp.depthOf(o)
                DropdownMenuItem(text = { Text("  ".repeat(d) + (if (d > 0) "↳ " else "") + o.name, color = if (o.id == l.parent) pal.accent else pal.text, fontSize = 12.sp) }, onClick = { open = false; ws.setParent(l, o.id) })
            }
        }
    }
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
    Title("Rotobrush")
    Toggle("Auto-matte after every stroke", ws.autoMatte) { ws.autoMatte = it }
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
    Title("AI rotobrush (on-device)")
    if (!Ai.hasModel(ctx)) { Btn("Install AI model (one-time, ~15 MB)", { ws.installModel() }, Modifier.fillMaxWidth(), primary = true); Dim("Downloads once, then everything runs offline on your phone.") }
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

private val LOOKS = listOf(
    "Neutral" to mapOf<String, Float>(),
    "Warm" to mapOf("temp" to 0.25f, "tint" to 0.03f),
    "Cool" to mapOf("temp" to -0.25f),
    "Punch" to mapOf("con" to 1.25f, "sat" to 1.2f),
    "Faded" to mapOf("con" to 0.85f, "sat" to 0.8f, "liftr" to 0.05f, "liftg" to 0.05f, "liftb" to 0.05f),
    "Teal+Orange" to mapOf("liftr" to -0.03f, "liftb" to 0.04f, "gainr" to 1.12f, "gainb" to 0.9f, "sat" to 1.1f),
    "B&W" to mapOf("sat" to 0f, "con" to 1.15f))

@Composable
fun ColourTab(ws: Workspace) = NeedLayer(ws) { l ->
    val r = ws.rev; val g = l.effects.lastOrNull { it.type == "grade" }
    if (g == null) { Dim("This layer has no colour grade yet."); Btn("Add colour grade", { ws.addEffect("grade") }, primary = true); return@NeedLayer }
    Title("Colour · ${l.name}")
    FlowRow2 { Btn("Wheels", { ws.popups.add("wheels") }, primary = true); Btn("Curves", { ws.popups.add("curves") }); Btn("Scopes", { ws.popups.add("scopes") }) }
    Dim("These open floating windows over the interface, so the picture stays visible while you grade.")
    Dim("Looks")
    FlowRow2 { LOOKS.forEach { (n, m) -> Chip(n, false) {
        Fx.def("grade").params.forEach { pd -> g.params[pd.key]!!.let { a -> if (a.keys.isEmpty()) a.base = if (pd.key == "mix") 1f else (m[pd.key] ?: pd.def) } }
        ws.touch(); ws.commit() } } }
    for (k in listOf("ev", "temp", "tint", "con", "sat", "mix")) { val pd = Fx.def("grade").params.first { it.key == k }; AnimSlider(ws, pd.label, g.params[k]!!, pd.min, pd.max) }
    Title("LUTs")
    val ctx = LocalContext.current
    var pendingLut by remember { mutableStateOf<Effect?>(null) }
    val lutPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val e = pendingLut
        if (uri != null && e != null) { try { val f = Media.copyIn(ctx, uri, Repo.media(ctx, ws.project.id), Media.displayName(ctx, uri)); e.ref = f.path; ws.touch(); ws.commit() } catch (x: Exception) { ws.toast("Could not read the LUT file") } }
    }
    FlowRow2 {
        Btn("Import .cube LUT…", { ws.addEffect("lut"); pendingLut = l.effects.lastOrNull(); lutPicker.launch(arrayOf("*/*")) })
        Btn("Export grade as .cube", { ws.exportCube(g) })
    }
    Dim("LUTs run in display space (Rec.709 look LUTs). Imported LUTs appear under Effects → LUT.")
}

/** Colour wheel bound to three channel values (R,G,B).  Position = colour cast, the master slider shifts all three. */
@Composable
fun Wheel(ws: Workspace, label: String, a: Array<Anim>, range: Float, lo: Float, hi: Float, dia: androidx.compose.ui.unit.Dp = 96.dp) {
    val r = ws.rev; val t = ws.frame.toFloat(); val pal = LocalPal.current
    val v = FloatArray(3) { a[it].at(t) }; val m = (v[0] + v[1] + v[2]) / 3f
    val c = FloatArray(3) { v[it] - m }
    val px = (c[0] - 0.5f * c[1] - 0.5f * c[2]) / range; val py = 0.866f * (c[1] - c[2]) / range
    val cs = floatArrayOf(1f, -0.5f, -0.5f); val sn = floatArrayOf(0f, 0.866f, -0.866f)
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(dia + 14.dp)) {
        Dim(label)
        fun setFrom(x: Float, y: Float, size: Float) {
            var ux = (x - size / 2f) / (size / 2f); var uy = (y - size / 2f) / (size / 2f)
            val d = hypot(ux, uy); if (d > 1f) { ux /= d; uy /= d }
            val mm = (a[0].at(t) + a[1].at(t) + a[2].at(t)) / 3f
            for (k in 0..2) ws.setProp(a[k], (mm + 2f / 3f * range * (ux * cs[k] + uy * sn[k])).coerceIn(lo, hi))
        }
        Canvas(Modifier.size(dia).pointerInput(Unit) { detectDragGestures(onDragEnd = { ws.commit() }) { ch, _ -> setFrom(ch.position.x, ch.position.y, size.width.toFloat()) } }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { for (k in 0..2) { val base = if (lo < 0f) 0f else 1f; ws.setProp(a[k], base) }; ws.commit() }, onTap = { o -> setFrom(o.x, o.y, size.width.toFloat()); ws.commit() }) }) {
            val rad = size.minDimension / 2f; val ctr = Offset(size.width / 2f, size.height / 2f)
            drawCircle(Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)), rad, ctr)
            drawCircle(Brush.radialGradient(listOf(Color(0xFF808080), Color(0x00808080)), ctr, rad), rad, ctr)
            drawCircle(Color.White, rad, ctr, style = Stroke(1.5.dp.toPx()))
            val pp = Offset(ctr.x + px.coerceIn(-1f, 1f) * rad, ctr.y + py.coerceIn(-1f, 1f) * rad)
            drawCircle(Color.Black, 8.dp.toPx(), pp); drawCircle(Color.White, 6.dp.toPx(), pp, style = Stroke(2.dp.toPx()))
        }
        LSlider("Level", m, lo, hi, { nv -> for (k in 0..2) ws.setProp(a[k], (a[k].at(t) + (nv - (a[0].at(t) + a[1].at(t) + a[2].at(t)) / 3f)).coerceIn(lo, hi)) }, { ws.commit() })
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
fun ScopesTab(ws: Workspace, popup: Boolean = false) {
    val r = ws.rev; val pal = LocalPal.current
    FlowRow2 { listOf("Histogram", "Waveform", "RGB parade", "Vectorscope").forEachIndexed { i, n -> Chip(n, ws.scopeKind == i) { ws.scopeKind = i; ws.requestRender() } } }
    val b = ws.scopeBmp
    if (b != null) androidx.compose.foundation.Image(b, null, Modifier.fillMaxWidth().aspectRatio(2f).clip0(), filterQuality = androidx.compose.ui.graphics.FilterQuality.None)
    else Dim("Scopes update as you edit or play.")
    if (!Prefs.showScopes) Dim("Live scopes are switched off in Settings.")
    Dim("Measured on the final composite, after all layers and effects.")
    if (!popup) Btn("Pop out over the interface", { ws.popups.add("scopes") })
}
