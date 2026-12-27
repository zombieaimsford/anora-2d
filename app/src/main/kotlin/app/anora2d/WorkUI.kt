package app.anora2d

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.zIndex
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.*

@Composable
fun WorkScreen(ws: Workspace, onClose: () -> Unit) {
    val pal = LocalPal.current
    val land = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    var showExport by remember { mutableStateOf(false) }
    var showFormat by remember { mutableStateOf(false) }
    var showImport by remember { mutableStateOf(false) }
    var showView by remember { mutableStateOf(false) }
    var prop by remember { mutableStateOf("xform") }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { ws.importUris(it) }
    val browse = { importer.launch(arrayOf("*/*")) }
    LaunchedEffect(ws.selected) { if (ws.selected.isEmpty() && prop != "scopes") prop = "project" }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 3.dp)) {
            TopBar(ws, onClose, onImport = { showImport = true }, onExport = { showExport = true }, onView = { showView = true })
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val cw = constraints.maxWidth.toFloat(); val ch = constraints.maxHeight.toFloat()
                FloatPanel("view", land, cw, ch) { Viewer(ws, Modifier.fillMaxSize()) }
                FloatPanel("time", land, cw, ch) { Column(Modifier.fillMaxSize()) { Transport(ws); Timeline(ws, Modifier.weight(1f).fillMaxWidth()) } }
                FloatPanel("left", land, cw, ch) { LeftPanel(ws, prop) { prop = it } }
                FloatPanel("right", land, cw, ch) {
                    Column(Modifier.fillMaxSize()) {
                        val ttl = when (prop) { "xform" -> "Transform"; "fx" -> "Effects"; "masks" -> "Masks"; "colour" -> "Colour"; "track" -> "Track"; "roto" -> "Roto / Matte"; "depth" -> "Depth"; "timing" -> "Timing"; "scopes" -> "Scopes"; else -> "Project" }
                        Text(ttl + (ws.layer?.let { " · " + it.name } ?: ""), color = pal.text, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp))
                        Box(Modifier.weight(1f)) { RightContent(ws, prop) { showFormat = true } }
                    }
                }
                PopupHost(ws, cw, ch)
                Glass(Modifier.align(Alignment.BottomEnd).padding(10.dp), corner = 12) {
                    Row(Modifier.padding(2.dp)) { IconBtn(Ic.Undo, { ws.undo() }, enabled = ws.canUndo); IconBtn(Ic.Redo, { ws.redo() }, enabled = ws.canRedo) }
                }
            }
        }
        ws.busy?.let { b ->
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).pointerInput(Unit) { detectTapGestures { } }, contentAlignment = Alignment.Center) {
                Glass(Modifier.padding(32.dp)) {
                    Column(Modifier.padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Title(b)
                        if (ws.progress > 0f) LinearProgressIndicator(progress = { ws.progress }, color = pal.accent, trackColor = pal.surfaceHi, modifier = Modifier.width(220.dp))
                        else LinearProgressIndicator(color = pal.accent, trackColor = pal.surfaceHi, modifier = Modifier.width(220.dp))
                        Btn("Cancel", { ws.cancelFlag = true })
                    }
                }
            }
        }
        ws.message?.let { m ->
            LaunchedEffect(m) { delay(4500); if (ws.message == m) ws.message = null }
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp, start = 16.dp, end = 16.dp)) {
                Glass(Modifier.pressable({ ws.message = null }), corner = 14, glow = true) { Text(m, color = pal.text, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)) }
            }
        }
    }
    if (showExport) ExportDialog(ws, onDismiss = { showExport = false }, onFormat = { showExport = false; showFormat = true })
    if (showFormat) FormatDialog(ws) { showFormat = false }
    if (showView) ViewDialog { showView = false }
    if (showImport) ImportModal(ws, browse) { showImport = false }
}

@Composable
fun TopBar(ws: Workspace, onClose: () -> Unit, onImport: () -> Unit, onExport: () -> Unit, onView: () -> Unit) {
    val pal = LocalPal.current; val r = ws.rev
    Row(Modifier.fillMaxWidth().padding(bottom = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        IconBtn(Ic.Home, onClose)
        Row(Modifier.background(Brush.horizontalGradient(listOf(pal.accent, pal.accent2)), RoundedCornerShape(16.dp)).pressable(onImport).padding(horizontal = 9.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Ico(Ic.Plus, pal.bg, 14.dp); Spacer(Modifier.width(4.dp)); Text("Import", color = pal.bg, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        Row(Modifier.background(pal.surface, RoundedCornerShape(9.dp)).padding(2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            listOf("Edit", "Composite").forEachIndexed { i, n ->
                Box(Modifier.background(if (ws.mode == i) pal.accent else Color.Transparent, RoundedCornerShape(7.dp)).pressable({ ws.mode = i; ws.project.mode = i; ws.requestRender() }).padding(horizontal = 8.dp, vertical = 4.dp)) {
                    Text(n, color = if (ws.mode == i) pal.bg else pal.text, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(ws.project.name, color = pal.text, fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1)
            Dim("${ws.project.w}×${ws.project.h} · ${ws.project.fps.roundToInt()}fps · ${ws.renderMs.roundToInt()} ms")
        }
        IconBtn(Ic.Sliders, onView)
        Row(Modifier.background(pal.surfaceHi, RoundedCornerShape(8.dp)).pressable(onExport).padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Ico(Ic.Export, pal.text, 14.dp); Spacer(Modifier.width(4.dp)); Text("Export", color = pal.text, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        IconBtn(Ic.Save, { ws.saveNow(); ws.toast("Saved") }, primary = true)
    }
}

@Composable
fun Dialog0(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(LocalPal.current.bg)) { content() }
    }
}

@Composable
fun ViewDialog(onDismiss: () -> Unit) {
    val pal = LocalPal.current
    AlertDialog(onDismissRequest = onDismiss, containerColor = pal.surface, title = { Title("Interface size") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            LSlider("Everything (overall scale)", Prefs.uiScale, 0.3f, 1.4f, { Prefs.uiScale = (it * 20).roundToInt() / 20f }, { Prefs.save() }, 0.05f)
            LSlider("Buttons and icons", Prefs.btnScale, 0.4f, 1.6f, { Prefs.btnScale = (it * 20).roundToInt() / 20f }, { Prefs.save() }, 0.05f)
            LSlider("Text", Prefs.fontScale, 0.4f, 1.6f, { Prefs.fontScale = (it * 20).roundToInt() / 20f }, { Prefs.save() }, 0.05f)
            LSlider("Hint text", Prefs.hintScale, 0.4f, 1.4f, { Prefs.hintScale = (it * 20).roundToInt() / 20f }, { Prefs.save() }, 0.05f)
            Dim("Drag any side or corner of a panel to resize it.")
            Btn("Reset panel sizes", { Prefs.resetLayout() })
            Btn("Reset interface size", { Prefs.uiScale = 0.9f; Prefs.btnScale = 1f; Prefs.fontScale = 1f; Prefs.hintScale = 1f; Prefs.save() })
        } },
        confirmButton = { Btn("Done", { Prefs.save(); onDismiss() }, primary = true) })
}

// ============================================================ viewer
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun Viewer(ws: Workspace, modifier: Modifier) {
    val pal = LocalPal.current; val r = ws.rev; val p = ws.project
    val ar = p.w.toFloat() / p.h
    var zoomOn by remember { mutableStateOf(false) }; var zScale by remember { mutableFloatStateOf(1f) }; var zOff by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(modifier.padding(vertical = 2.dp), contentAlignment = Alignment.Center) {
        val w = minOf(maxWidth, maxHeight * ar); val h = w / ar
        var size by remember { mutableStateOf(IntSize(1, 1)) }
        val brush = 22f
        // magnifier: tap = zoom mode on/off (pinch + drag to inspect), long-press = back to full view (stays on)
        Glass(Modifier.zIndex(1f).align(Alignment.BottomEnd).padding(6.dp), corner = 10) {
            Box(Modifier.size(34.dp).background(if (zoomOn) pal.accent.copy(alpha = 0.3f) else Color.Transparent, RoundedCornerShape(10.dp))
                .combinedClickable(onClick = { zoomOn = !zoomOn; if (!zoomOn) { zScale = 1f; zOff = Offset.Zero } }, onLongClick = { zScale = 1f; zOff = Offset.Zero }), contentAlignment = Alignment.Center) {
                Ico(Ic.ZoomIn, if (zoomOn) pal.accent else pal.text, 20.dp)
            }
        }
        Box(Modifier.size(w, h).clip(RoundedCornerShape(8.dp)).border(1.dp, Color.White.copy(alpha = 0.07f), RoundedCornerShape(8.dp)).onSizeChanged { size = it }
            .then(if (zoomOn) Modifier.pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ -> val ns = (zScale * zoom).coerceIn(1f, 8f); zScale = ns
                    val mx = (ns - 1f) * size.width / 2f; val my = (ns - 1f) * size.height / 2f
                    zOff = Offset((zOff.x + pan.x * ns).coerceIn(-mx, mx), (zOff.y + pan.y * ns).coerceIn(-my, my)) }
            } else Modifier)) {
        Box(Modifier.fillMaxSize().graphicsLayer { scaleX = zScale; scaleY = zScale; translationX = zOff.x; translationY = zOff.y }
            .pointerInput(ws.tool, ws.mode, zoomOn) {
                if (zoomOn) return@pointerInput
                val sw = size.width.toFloat(); val sh = size.height.toFloat()
                when (ws.tool) {
                    0 -> detectDragGestures(onDragEnd = { ws.commit() }) { _, d ->
                        val l = ws.layer
                        if (l != null) { ws.setProp(l.px, l.px.at(ws.frame.toFloat()) + d.x / size.width * p.w); ws.setProp(l.py, l.py.at(ws.frame.toFloat()) + d.y / size.height * p.h) }
                    }
                    1 -> detectTapGestures { o ->
                        val l = ws.layer; val m = l?.masks?.getOrNull(ws.activeMask)
                        if (l != null && m != null && l.natW > 0) {
                            val inv = M3.inv(ws.comp.bufToProject(l, ws.frame, l.natW, l.natH, false))
                            if (inv != null) { val q = M3.apply(inv, o.x / size.width * p.w, o.y / size.height * p.h); m.pts.add(q[0] / l.natW); m.pts.add(q[1] / l.natH); ws.touch() }
                        }
                    }
                    2 -> detectTapGestures { o -> ws.pendingPts.add(o.x / size.width * p.w); ws.pendingPts.add(o.y / size.height * p.h) }
                    5 -> detectTapGestures { o -> ws.pickScreen(o.x, o.y, sw, sh) }
                    6 -> detectTapGestures { o -> ws.removeObjectAt(o.x, o.y, sw, sh) }
                    else -> detectDragGestures(onDragEnd = { if (ws.autoMatte) ws.rotoApply() }, onDragStart = { o -> ws.addStroke(ws.tool == 3, o.x, o.y, sw, sh, brush) }) { ch, _ -> ws.addStroke(ws.tool == 3, ch.position.x, ch.position.y, sw, sh, brush) }
                }
            }) {
            Canvas(Modifier.fillMaxSize()) {
                val rv = ws.rev; val fr = ws.frame
                val cs = 14.dp.toPx(); var yy = 0f; var row = 0
                while (yy < this.size.height) { var xx = 0f; var col = row % 2
                    while (xx < this.size.width) { drawRect(if (col % 2 == 0) Color(0xFF242424) else Color(0xFF303030), Offset(xx, yy), Size(cs, cs)); xx += cs; col++ }
                    yy += cs; row++ }
                ws.preview?.let { drawImage(it, dstSize = androidx.compose.ui.unit.IntSize(this.size.width.roundToInt(), this.size.height.roundToInt()), filterQuality = FilterQuality.Medium) }
                val sx = this.size.width / p.w; val sy = this.size.height / p.h
                val l = ws.layer
                if (l != null && l.natW > 0 && l.type != LT.ADJ) {   // selected layer outline
                    val m = ws.comp.bufToProject(l, fr, l.natW, l.natH)
                    val c = listOf(Pair(0f, 0f), Pair(l.natW.toFloat(), 0f), Pair(l.natW.toFloat(), l.natH.toFloat()), Pair(0f, l.natH.toFloat())).map { M3.apply(m, it.first, it.second) }
                    val path = Path().apply { moveTo(c[0][0] * sx, c[0][1] * sy); for (i in 1..3) lineTo(c[i][0] * sx, c[i][1] * sy); close() }
                    drawPath(path, pal.accent.copy(alpha = 0.8f), style = Stroke(1.5.dp.toPx()))
                    val mk = l.masks.getOrNull(ws.activeMask)
                    if (mk != null && mk.pts.size >= 2) {
                        val pm = Path(); val n = mk.pts.size / 2
                        for (i in 0 until n) { val q = M3.apply(m, mk.pts[2 * i] * l.natW, mk.pts[2 * i + 1] * l.natH); val X = q[0] * sx; val Y = q[1] * sy
                            if (i == 0) pm.moveTo(X, Y) else pm.lineTo(X, Y); drawCircle(Color(0xFFFFD54F), 4.dp.toPx(), Offset(X, Y)) }
                        if (n >= 3) pm.close(); drawPath(pm, Color(0xFFFFD54F), style = Stroke(1.5.dp.toPx()))
                    }
                }
                var i = 0; while (i + 1 < ws.pendingPts.size) {   // tracker points
                    val o = Offset(ws.pendingPts[i] * sx, ws.pendingPts[i + 1] * sy)
                    drawCircle(Color(0xFF00E5FF), 9.dp.toPx(), o, style = Stroke(2.dp.toPx())); drawLine(Color(0xFF00E5FF), o - Offset(14.dp.toPx(), 0f), o + Offset(14.dp.toPx(), 0f), 1.dp.toPx()); drawLine(Color(0xFF00E5FF), o - Offset(0f, 14.dp.toPx()), o + Offset(0f, 14.dp.toPx()), 1.dp.toPx()); i += 2 }
                i = 0; while (i + 3 < ws.strokeDisp.size) {      // roto strokes
                    drawCircle(if (ws.strokeDisp[i + 3] > 0.5f) Color(0x6600FF55) else Color(0x66FF3344), ws.strokeDisp[i + 2] * sx, Offset(ws.strokeDisp[i] * sx, ws.strokeDisp[i + 1] * sy)); i += 4 }
                for (tr in p.tracks) { val pts = tr.frames[fr] ?: continue; var k = 0
                    while (k + 1 < pts.size) { drawCircle(Color(0xFFFF9800), 5.dp.toPx(), Offset(pts[k] * sx, pts[k + 1] * sy), style = Stroke(2.dp.toPx())); k += 2 } }
            }
        }
            if (ws.tool != 0) Box(Modifier.align(Alignment.TopCenter).padding(6.dp)) {
                Glass(corner = 12, glow = true) { Text(when (ws.tool) { 1 -> "Tap to add mask points"; 2 -> "Tap to place track points"; 3 -> "Paint over the subject"; 5 -> "Tap the green / blue screen to sample its colour"; 6 -> "Tap an object to key it out"; else -> "Paint over the background" },
                    color = pal.text, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)) }
            }
        }
    }
}

// ============================================================ transport
fun timeText(f: Int, fps: Float): String { val s = f / fps; return "%02d:%02d.%02d".format((s / 60).toInt(), (s % 60).toInt(), (f % fps.roundToInt().coerceAtLeast(1))) }

@Composable
fun Transport(ws: Workspace) {
    val pal = LocalPal.current; val p = ws.project
    Column(Modifier.fillMaxWidth().padding(top = 2.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            IconBtn(Ic.First, { ws.seek(0) }); IconBtn(Ic.Prev, { ws.seek(ws.frame - 1) })
            IconBtn(if (ws.playing) Ic.Pause else Ic.Play, { ws.togglePlay() }, primary = true, size = 34, iconSize = 18)
            IconBtn(Ic.Next, { ws.seek(ws.frame + 1) }); IconBtn(Ic.Last, { ws.seek(p.dur - 1) })
            Column(Modifier.weight(1f).padding(start = 6.dp)) {
                Text(timeText(ws.frame, p.fps), color = pal.text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text("frame ${ws.frame} / ${p.dur}", color = pal.dim, fontSize = 9.5.sp, maxLines = 1)
            }
            IconBtn(Ic.Key, { ws.layer?.let { l -> listOf(l.px, l.py, l.sx, l.sy, l.rot, l.op).forEach { a -> if (!a.hasKey(ws.frame.toFloat())) a.toggleKey(ws.frame.toFloat()) }; ws.touch(); ws.commit() } }, enabled = ws.layer != null)
        }
        SlimSlider(ws.frame.toFloat(), 0f, max(1, p.dur - 1).toFloat(), { v -> ws.seek(v.roundToInt()) }, step = 1f, height = 24)
    }
}

// ============================================================ timeline
private const val RULER_DP = 22f
private const val ROW_DP = 30f

/**
 * Multi-track timeline with its own pan / zoom. Drag the ruler or any empty area to scrub; drag a clip to move it, its ends to trim;
 * pinch or two-finger drag to zoom and pan. The layer column on the left is fixed and scrolls vertically with the tracks.
 */
@Composable
fun Timeline(ws: Workspace, modifier: Modifier) {
    val pal = LocalPal.current; val p = ws.project; val rev = ws.rev
    var zoom by remember { mutableFloatStateOf(0f) }        // px per frame; 0 = fit
    var scrollX by remember { mutableFloatStateOf(0f) }
    var cw by remember { mutableFloatStateOf(1f) }
    val vs = rememberScrollState()
    val density = LocalDensity.current.density
    fun fitK() = (cw - 24f * density) / max(30, p.dur)
    fun curK() = if (zoom == 0f) fitK() else zoom
    fun maxScroll() = max(0f, p.dur * curK() + 40f * density - cw)
    fun clampScroll() { scrollX = scrollX.coerceIn(0f, maxScroll()) }
    fun frameAt(x: Float) = ((x + scrollX) / curK()).roundToInt().coerceIn(0, max(0, p.dur - 1))
    val layers = p.layers.asReversed()
    var menuFor by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {   // keep the playhead visible while playing
        snapshotFlow { ws.frame }.collect { f ->
            if (ws.playing && zoom != 0f) { val x = f * curK(); if (x < scrollX || x > scrollX + cw - 30f * density) { scrollX = (x - 30f * density).coerceAtLeast(0f); clampScroll() } }
        }
    }

    menuFor?.let { id -> val l = p.layer(id); if (l != null) ClipMenu(ws, l) { menuFor = null } else menuFor = null }
    Glass(modifier, corner = 12) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val areaH = maxHeight - 28.dp
            val minH = (RULER_DP + ROW_DP * max(1, layers.size)).dp
            val canvasH = if (areaH > minH) areaH else minH
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.weight(1f).fillMaxWidth().verticalScroll(vs)) {
                    // layer column
                    Column(Modifier.width(84.dp)) {
                        Spacer(Modifier.height(RULER_DP.dp))
                        layers.forEach { l ->
                            val sel = l.id == ws.selected
                            key(l.id) { Row(Modifier.height(ROW_DP.dp).fillMaxWidth().dragReorder(l.id, ROW_DP, true, { d -> ws.moveLayer(l.id, -d) }) { ws.commit() }.background(if (sel) pal.accent.copy(alpha = 0.16f) else Color.Transparent).pressable({ ws.selected = l.id; ws.touch() }).padding(start = 3.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(22.dp).pressable({ l.visible = !l.visible; ws.touch(); ws.commit() }), contentAlignment = Alignment.Center) { Ico(if (l.visible) Ic.Eye else Ic.EyeOff, if (l.visible) pal.dim else pal.dim.copy(alpha = 0.4f), 14.dp) }
                                Text(l.name, color = if (sel) pal.text else pal.dim, fontSize = 10.5.sp, maxLines = 1, modifier = Modifier.weight(1f))
                            } }
                        }
                    }
                    Canvas(Modifier.weight(1f).height(canvasH).onSizeChanged { cw = it.width.toFloat(); clampScroll() }
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val d = density; val rulerH = RULER_DP * d; val rowH = ROW_DP * d
                                val kk0 = curK(); val ls = ws.project.layers.asReversed()
                                var hit: Layer? = null; var mode = 1   // 1 scrub, 2 move, 3 trim in, 4 trim out
                                if (down.position.y >= rulerH) {
                                    val i = ((down.position.y - rulerH) / rowH).toInt()
                                    if (i in ls.indices) {
                                        val l = ls[i]; hit = l
                                        val x0 = l.inF * kk0 - scrollX; val x1 = l.outF * kk0 - scrollX; val edge = 16f * d
                                        mode = if (abs(down.position.x - x0) < edge) 3 else if (abs(down.position.x - x1) < edge) 4 else if (down.position.x in x0..x1) 2 else 1
                                    }
                                }
                                // the playhead line can be grabbed anywhere, except on the selected clip's trim handles
                                val onHead = abs(down.position.x - (ws.frame * kk0 - scrollX)) < 14f * d
                                if (onHead && !((mode == 3 || mode == 4) && hit?.id == ws.selected)) mode = 1
                                if (hit != null && mode != 1) { ws.selected = hit.id; ws.touch() }
                                val held = hit
                                if (held != null && mode != 1) {
                                    var lifted = false
                                    val quick = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                                        while (true) {
                                            val ev = awaitPointerEvent(); val c = ev.changes.firstOrNull { it.pressed }
                                            if (c == null) { lifted = true; break }
                                            if (ev.changes.count { it.pressed } > 1 || (c.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                                        }
                                        true
                                    }
                                    if (quick == null) {
                                        menuFor = held.id
                                        do { val ev = awaitPointerEvent(); ev.changes.forEach { it.consume() } } while (ev.changes.any { it.pressed })
                                        return@awaitEachGesture
                                    }
                                    if (lifted) return@awaitEachGesture
                                }
                                if (mode == 1) ws.seek(frameAt(down.position.x))
                                var moved = false; var multi = false; var acc = 0f
                                var lastDist = 0f; var lastMid = 0f
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val pr = ev.changes.filter { it.pressed }
                                    if (pr.isEmpty()) break
                                    if (pr.size >= 2) {
                                        multi = true
                                        val a = pr[0].position; val b = pr[1].position
                                        val dist = max(abs(a.x - b.x), 24f); val mid = (a.x + b.x) / 2f
                                        if (lastDist > 0f) {
                                            val oldK = curK(); val newK = (oldK * dist / lastDist).coerceIn(0.15f * d, 90f * d)
                                            val fUnder = (lastMid + scrollX) / oldK
                                            zoom = newK; scrollX = fUnder * newK - mid; clampScroll()
                                        }
                                        lastDist = dist; lastMid = mid
                                        pr.forEach { it.consume() }
                                        continue
                                    }
                                    val c = pr[0]
                                    if (!moved && abs(c.position.x - down.position.x) + abs(c.position.y - down.position.y) > viewConfiguration.touchSlop) moved = true
                                    if (moved && !multi) {
                                        val dx = c.position.x - c.previousPosition.x
                                        when (mode) {
                                            1 -> ws.seek(frameAt(c.position.x))
                                            else -> { val l = hit
                                                if (l != null) { acc += dx / curK(); val n = acc.toInt(); if (n != 0) { acc -= n
                                                    when (mode) {
                                                        2 -> ws.move(l, n)
                                                        3 -> { var m = min(n, l.outF - l.inF - 1); m = max(m, -l.inF); if (l.type == LT.VIDEO || l.type == LT.SEQ) m = max(m, -(l.srcStart / l.speed).toInt()); l.inF += m; l.srcStart = max(0, l.srcStart + (m * l.speed).roundToInt()); ws.touch() }
                                                        4 -> { l.outF = max(l.inF + 1, min(l.outF + n, max(l.outF, ws.maxOut(l)))); if (l.outF > ws.project.dur) ws.project.dur = l.outF; ws.touch() }
                                                    } } }
                                            }
                                        }
                                        c.consume()
                                    }
                                }
                                if (mode in 2..4 && moved) ws.commit()
                            }
                        }
                    ) {
                        val rv = ws.rev; val fr = ws.frame
                        val k = curK(); val d = density; val rulerH = RULER_DP * d; val rowH = ROW_DP * d
                        val fps = p.fps.roundToInt().coerceAtLeast(1)
                        // alternating row shading
                        layers.forEachIndexed { i, _ -> if (i % 2 == 0) drawRect(Color.White.copy(alpha = 0.025f), Offset(0f, rulerH + i * rowH), Size(size.width, rowH)) }
                        val stepF = listOf(1, 2, 5, 10, fps / 2, fps, fps * 2, fps * 5, fps * 10, fps * 30, fps * 60).map { max(1, it) }.firstOrNull { it * k >= 56f * d } ?: (fps * 60)
                        val paint = android.graphics.Paint().apply { color = 0xFF8D9893.toInt(); textSize = 9.5f * d; isAntiAlias = true }
                        var f = (scrollX / k).toInt() / stepF * stepF
                        while (f <= p.dur && f * k - scrollX < size.width) {
                            val x = f * k - scrollX
                            drawLine(Color(0x44FFFFFF), Offset(x, rulerH * 0.6f), Offset(x, rulerH), 1f)
                            drawContext.canvas.nativeCanvas.drawText(timeText(f, p.fps).substring(3), x + 3f, rulerH * 0.5f, paint); f += stepF
                        }
                        drawLine(Color(0x33FFFFFF), Offset(0f, rulerH), Offset(size.width, rulerH), 1f)
                        val tp = android.graphics.Paint().apply { color = 0xFFFFFFFF.toInt(); textSize = 10f * d; isAntiAlias = true; isFakeBoldText = true }
                        layers.forEachIndexed { i, l ->
                            val y = rulerH + i * rowH; val x0 = l.inF * k - scrollX; val x1 = l.outF * k - scrollX
                            if (x1 < 0f || x0 > size.width) return@forEachIndexed
                            val base = when (l.type) { LT.VIDEO -> Color(0xFF3B7BFF); LT.IMAGE, LT.SEQ -> Color(0xFF2FCB86); LT.TEXT -> Color(0xFFFFA726); LT.SHAPE -> Color(0xFFFF5FBF); LT.ADJ -> Color(0xFF9B6CFF); else -> Color(0xFF8A8F8D) }
                            val sel = l.id == ws.selected
                            val cr = CornerRadius(6f * d)
                            drawRoundRect(base.copy(alpha = if (!l.visible) 0.22f else if (sel) 0.95f else 0.55f), Offset(x0, y + 3f * d), Size(max(6f, x1 - x0), rowH - 6f * d), cr)
                            if (sel) {
                                drawRoundRect(Color.White, Offset(x0, y + 3f * d), Size(max(6f, x1 - x0), rowH - 6f * d), cr, style = Stroke(1.6f * d))
                                drawRoundRect(Color.White, Offset(x0 + 2f * d, y + 9f * d), Size(3f * d, rowH - 18f * d), CornerRadius(2f)); drawRoundRect(Color.White, Offset(x1 - 5f * d, y + 9f * d), Size(3f * d, rowH - 18f * d), CornerRadius(2f))
                            }
                            drawContext.canvas.nativeCanvas.save(); drawContext.canvas.nativeCanvas.clipRect(max(0f, x0), y, min(size.width, x1), y + rowH)
                            drawContext.canvas.nativeCanvas.drawText(l.name, max(x0, 0f) + 10f * d, y + rowH * 0.62f, tp); drawContext.canvas.nativeCanvas.restore()
                            for (a in listOf(l.px, l.py, l.sx, l.sy, l.rot, l.op)) for (kf in a.keys) { val cx = kf.t * k - scrollX; val cy = y + rowH - 7f * d
                                val dm = Path().apply { moveTo(cx, cy - 3.5f * d); lineTo(cx + 3.5f * d, cy); lineTo(cx, cy + 3.5f * d); lineTo(cx - 3.5f * d, cy); close() }; drawPath(dm, Color(0xFFFFEB3B)) }
                        }
                        val hx = fr * k - scrollX
                        drawLine(pal.accent2, Offset(hx, 0f), Offset(hx, size.height), 1.6f * d)
                        val head = Path().apply { moveTo(hx - 6f * d, 0f); lineTo(hx + 6f * d, 0f); lineTo(hx + 6f * d, 8f * d); lineTo(hx, 14f * d); lineTo(hx - 6f * d, 8f * d); close() }
                        drawPath(head, pal.accent2)
                    }
                }
                Row(Modifier.fillMaxWidth().height(28.dp).padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        val l = ws.layer; val fr = ws.frame
                        if (l == null || ws.playing) Dim("Drag the line to scrub · hold a clip for options · pinch to zoom", Modifier.padding(start = 4.dp))
                        else if (fr > l.inF && fr < l.outF) { Chip("✂ Cut", false) { ws.split() }; Chip("Trim start", false) { ws.trimIn() }; Chip("Trim end", false) { ws.trimOut() }; Chip("⋯", false) { menuFor = l.id } }
                        else if (fr >= l.outF) { Chip("⇥ Extend to here", true) { ws.extendTo(l, fr + 1) }; Chip("Slow to here", false) { ws.stretchTo(l, fr + 1) }; Chip("⋯", false) { menuFor = l.id } }
                        else { Chip("⇤ Extend to here", true) { ws.extendTo(l, fr) }; Chip("⋯", false) { menuFor = l.id } }
                    }
                    IconBtn(Ic.Left, { scrollX -= 200f * density; clampScroll() }, size = 24, iconSize = 14); IconBtn(Ic.Right, { scrollX += 200f * density; clampScroll() }, size = 24, iconSize = 14)
                    IconBtn(Ic.Minus, { val kk = curK(); val mid = cw / 2f; val fu = (mid + scrollX) / kk; zoom = max(0.15f * density, kk / 1.5f); scrollX = fu * zoom - mid; clampScroll() }, size = 24, iconSize = 14)
                    IconBtn(Ic.Plus, { val kk = curK(); val mid = cw / 2f; val fu = (mid + scrollX) / kk; zoom = min(90f * density, kk * 1.5f); scrollX = fu * zoom - mid; clampScroll() }, size = 24, iconSize = 14)
                    IconBtn(Ic.Fit, { zoom = 0f; scrollX = 0f }, active = zoom == 0f, size = 24, iconSize = 14)
                }
            }
        }
    }
}

// ============================================================ dialogs
@Composable
fun ClipMenu(ws: Workspace, l: Layer, onDismiss: () -> Unit) {
    val pal = LocalPal.current; val r = ws.rev; val fr = ws.frame
    val inside = fr > l.inF && fr < l.outF
    fun go(a: () -> Unit) { ws.selected = l.id; a(); onDismiss() }
    AlertDialog(onDismissRequest = onDismiss, containerColor = pal.surface, title = { Title(l.name) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (inside) {
                NavRow("Cut at playhead", Ic.Cut, false) { go { ws.split() } }
                NavRow("Trim start to playhead", Ic.Left, false) { go { ws.trimIn() } }
                NavRow("Trim end to playhead", Ic.Right, false) { go { ws.trimOut() } }
            } else NavRow("Extend to playhead", Ic.Fit, false) { go { ws.extendTo(l, if (fr >= l.outF) fr + 1 else fr) } }
            if (fr > l.inF) NavRow("Change speed to end at playhead", Ic.Sliders, false) { go { ws.stretchTo(l, fr + 1) } }
            Dim("Duration ${timeText(l.outF - l.inF, ws.project.fps)} · speed ${"%.2f".format(l.speed)}×")
            FlowRow2 { listOf(0.25f, 0.5f, 1f, 1.5f, 2f, 4f).forEach { s -> Chip("${s}×", abs(l.speed - s) < 0.01f) { ws.setSpeed(l, s) } } }
            LSlider("Duration (frames)", (l.outF - l.inF).toFloat(), 1f, max(600f, (l.outF - l.inF) * 4f), { v -> ws.stretchTo(l, l.inF + v.roundToInt()) }, step = 1f)
            NavRow("Duplicate", Ic.Copy, false) { go { ws.duplicate() } }
            NavRow("Delete", Ic.Trash, false) { go { ws.delete() } }
        } },
        confirmButton = { Btn("Done", onDismiss) })
}

@Composable
fun ExportDialog(ws: Workspace, onDismiss: () -> Unit, onFormat: () -> Unit) {
    val pal = LocalPal.current; val ctx = LocalContext.current; val p = ws.project
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { uri ->
        val f = ws.lastExport; if (uri != null && f != null) ctx.contentResolver.openOutputStream(uri)?.use { o -> f.inputStream().use { it.copyTo(o) } }
    }
    AlertDialog(onDismissRequest = onDismiss, containerColor = pal.surface, title = { Title("Export") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
            Dim("${p.w}×${p.h} · ${p.fps.roundToInt()} fps · ${if (p.codec == "hevc") "HEVC" else "H.264"} · ${p.bitrate / 1_000_000} Mbps")
            Btn("Change format, codec & bitrate…", onFormat, Modifier.fillMaxWidth())
            Btn("Render video (full quality)", { onDismiss(); ws.exportVideo() }, Modifier.fillMaxWidth(), primary = true)
            Dim("Lossless cut keeps the original pixels: no re-render, cuts snap to key frames. Effects and transforms are not applied.")
            Btn("Lossless cut (no re-render)", { onDismiss(); ws.exportLossless() }, Modifier.fillMaxWidth())
            Btn("PNG sequence", { onDismiss(); ws.exportSequence(false) }, Modifier.fillMaxWidth())
            Btn("EXR sequence (16-bit float)", { onDismiss(); ws.exportSequence(true) }, Modifier.fillMaxWidth())
            ws.lastExport?.let { Btn("Save last export (${it.name}) to device", { saver.launch(it.name) }, Modifier.fillMaxWidth()) }
        } },
        confirmButton = { Btn("Close", onDismiss) })
}

@Composable
fun FormatDialog(ws: Workspace, onDismiss: () -> Unit) {
    val pal = LocalPal.current; val p = ws.project
    val form = remember { FormState(p) }
    AlertDialog(onDismissRequest = onDismiss, containerColor = pal.surface, title = { Title("Project format") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { ProjectForm(form, false); Dim("Changing the aspect ratio keeps your layers; reposition them if needed.") } },
        confirmButton = { Btn("Apply", {
            val (w, h) = form.size()
            synchronized(ws.lock) { p.name = form.name; p.w = w; p.h = h; p.fps = form.fps.toFloat(); p.codec = form.codec; p.bitrate = (form.bitrate * 1_000_000).toInt(); ws.comp.invalidate() }
            ws.touch(); ws.commit(); onDismiss() }, primary = true) },
        dismissButton = { Btn("Cancel", onDismiss) })
}
