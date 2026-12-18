package app.anora2d

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.*

@Composable
fun WorkScreen(ws: Workspace, onClose: () -> Unit) {
    val pal = LocalPal.current; val r = ws.rev
    val landscape = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    var showExport by remember { mutableStateOf(false) }
    var showFormat by remember { mutableStateOf(false) }
    var showFiles by remember { mutableStateOf(false) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { ws.importUris(it) }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
            TopBar(ws, onClose, onExport = { showExport = true })
            if (landscape) {
                Row(Modifier.weight(1f).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1.35f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Viewer(ws, Modifier.weight(1f).fillMaxWidth())
                        Transport(ws)
                        Timeline(ws, Modifier.height(150.dp).fillMaxWidth())
                    }
                    Glass(Modifier.weight(1f).fillMaxHeight(), corner = 20) { Panels(ws, { importer.launch(arrayOf("*/*")) }, { showFiles = true }, { showFormat = true }) }
                }
            } else {
                Viewer(ws, Modifier.weight(0.9f).fillMaxWidth().padding(top = 6.dp))
                Transport(ws)
                Timeline(ws, Modifier.height(140.dp).fillMaxWidth())
                Glass(Modifier.weight(1.15f).fillMaxWidth().padding(top = 6.dp), corner = 20) { Panels(ws, { importer.launch(arrayOf("*/*")) }, { showFiles = true }, { showFormat = true }) }
            }
        }
        // busy overlay
        ws.busy?.let { b ->
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).pointerInput(Unit) { detectTapGestures { } }, contentAlignment = Alignment.Center) {
                Glass(Modifier.padding(32.dp)) {
                    Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                Glass(Modifier.pressable({ ws.message = null }), corner = 30, glow = true) { Text(m, color = pal.text, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) }
            }
        }
    }
    if (showExport) ExportDialog(ws, onDismiss = { showExport = false }, onFormat = { showExport = false; showFormat = true })
    if (showFormat) FormatDialog(ws) { showFormat = false }
    if (showFiles) Dialog0(onDismiss = { showFiles = false }) { FilesScreen(onBack = { showFiles = false }, onPick = { ws.importUris(listOf(android.net.Uri.fromFile(it))); showFiles = false }) }
}

@Composable
fun Dialog0(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(LocalPal.current.bg)) { content() }
    }
}

@Composable
fun TopBar(ws: Workspace, onClose: () -> Unit, onExport: () -> Unit) {
    val pal = LocalPal.current; val r = ws.rev
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Btn("‹", onClose)
        Column(Modifier.weight(1f)) {
            Text(ws.project.name, color = pal.text, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
            Dim("${ws.project.w}×${ws.project.h} · ${ws.project.fps.roundToInt()}fps · preview ${ws.renderMs.roundToInt()} ms")
        }
        Btn("↶", { ws.undo() }, enabled = ws.canUndo); Btn("↷", { ws.redo() }, enabled = ws.canRedo)
        Chip("Editor", ws.mode == 0) { ws.mode = 0; ws.project.mode = 0; ws.requestRender() }
        Chip("Compositing", ws.mode == 1) { ws.mode = 1; ws.project.mode = 1; ws.requestRender() }
        Btn("Export", onExport, primary = true)
    }
}

// ============================================================ viewer
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun Viewer(ws: Workspace, modifier: Modifier) {
    val pal = LocalPal.current; val r = ws.rev; val p = ws.project; val t = ws.frame.toFloat()
    val ar = p.w.toFloat() / p.h
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val w = minOf(maxWidth, maxHeight * ar); val h = w / ar
        var size by remember { mutableStateOf(IntSize(1, 1)) }
        val brush = 22f
        var zoomOn by remember { mutableStateOf(false) }
        var zScale by remember { mutableFloatStateOf(1f) }
        var zOff by remember { mutableStateOf(Offset.Zero) }
        fun clampOff(o: Offset, sc: Float): Offset { val mx = (sc - 1f) * size.width / 2f; val my = (sc - 1f) * size.height / 2f; return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my)) }
        Box(Modifier.size(w, h).clip(RoundedCornerShape(12.dp)).onSizeChanged { size = it }
            .then(if (zoomOn) Modifier.pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ -> val ns = (zScale * zoom).coerceIn(1f, 8f); zScale = ns; zOff = clampOff(zOff + pan * ns, ns) }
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
                    else -> detectDragGestures(onDragStart = { o -> ws.addStroke(ws.tool == 3, o.x, o.y, sw, sh, brush) }) { ch, _ -> ws.addStroke(ws.tool == 3, ch.position.x, ch.position.y, sw, sh, brush) }
                }
            }) {
            Canvas(Modifier.fillMaxSize()) {
                val cs = 16.dp.toPx(); var yy = 0f; var row = 0
                while (yy < this.size.height) { var xx = 0f; var col = row % 2
                    while (xx < this.size.width) { drawRect(if (col % 2 == 0) Color(0xFF2A2A2A) else Color(0xFF3A3A3A), Offset(xx, yy), Size(cs, cs)); xx += cs; col++ }
                    yy += cs; row++ }
                ws.preview?.let { drawImage(it, dstSize = androidx.compose.ui.unit.IntSize(this.size.width.roundToInt(), this.size.height.roundToInt()), filterQuality = FilterQuality.Medium) }
                val sx = this.size.width / p.w; val sy = this.size.height / p.h
                val l = ws.layer
                if (l != null && l.natW > 0 && l.type != LT.ADJ) {   // selected layer outline
                    val m = ws.comp.bufToProject(l, ws.frame, l.natW, l.natH)
                    val c = listOf(Pair(0f, 0f), Pair(l.natW.toFloat(), 0f), Pair(l.natW.toFloat(), l.natH.toFloat()), Pair(0f, l.natH.toFloat())).map { M3.apply(m, it.first, it.second) }
                    val path = Path().apply { moveTo(c[0][0] * sx, c[0][1] * sy); for (i in 1..3) lineTo(c[i][0] * sx, c[i][1] * sy); close() }
                    drawPath(path, pal.accent.copy(alpha = 0.8f), style = Stroke(1.5.dp.toPx()))
                    // mask overlay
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
                // saved tracks of the selected layer
                for (tr in p.tracks) { val pts = tr.frames[ws.frame] ?: continue; var k = 0
                    while (k + 1 < pts.size) { drawCircle(Color(0xFFFF9800), 5.dp.toPx(), Offset(pts[k] * sx, pts[k + 1] * sy), style = Stroke(2.dp.toPx())); k += 2 } }
            }
            if (ws.tool != 0) Box(Modifier.align(Alignment.TopCenter).padding(6.dp)) {
                Glass(corner = 20, glow = true) { Text(when (ws.tool) { 1 -> "Tap to add mask points"; 2 -> "Tap to place track points"; 3 -> "Paint over the subject"; 5 -> "Tap the green / blue screen to sample its colour"; 6 -> "Tap an object to key it out"; else -> "Paint over the background" },
                    color = pal.text, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) }
            }
        }
        // magnifier: tap = toggle zoom mode (pinch + drag to inspect), long-press = back to full view
        Box(Modifier.align(Alignment.BottomEnd).padding(8.dp).size(40.dp).clip(RoundedCornerShape(20.dp))
            .background(if (zoomOn) pal.accent else Color(0xAA000000))
            .combinedClickable(onClick = { zoomOn = !zoomOn; if (!zoomOn) { zScale = 1f; zOff = Offset.Zero } },
                onLongClick = { zScale = 1f; zOff = Offset.Zero }), contentAlignment = Alignment.Center) {
            Text("🔍", fontSize = 18.sp)
        }
        }
    }
}

// ============================================================ transport
fun timeText(f: Int, fps: Float): String { val s = f / fps; return "%02d:%02d.%02d".format((s / 60).toInt(), (s % 60).toInt(), (f % fps.roundToInt().coerceAtLeast(1))) }

@Composable
fun Transport(ws: Workspace) {
    val pal = LocalPal.current; val p = ws.project
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Btn("⏮", { ws.seek(0) }); Btn("◀", { ws.seek(ws.frame - 1) })
        Btn(if (ws.playing) "❚❚" else "▶", { ws.togglePlay() }, primary = true)
        Btn("▶", { ws.seek(ws.frame + 1) }); Btn("⏭", { ws.seek(p.dur - 1) })
        Column(Modifier.weight(1f).padding(start = 6.dp)) {
            Text(timeText(ws.frame, p.fps), color = pal.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Dim("frame ${ws.frame} / ${p.dur}")
        }
        Btn("◈ Key", { ws.layer?.let { l -> listOf(l.px, l.py, l.sx, l.sy, l.rot, l.op).forEach { a -> if (!a.hasKey(ws.frame.toFloat())) a.toggleKey(ws.frame.toFloat()) }; ws.touch(); ws.commit() } }, enabled = ws.layer != null)
    }
}

// ============================================================ timeline
@Composable
fun Timeline(ws: Workspace, modifier: Modifier) {
    val pal = LocalPal.current; val rev = ws.rev; val p = ws.project
    var zoom by remember { mutableFloatStateOf(0f) }
    val hs = rememberScrollState(); val sc = rememberCoroutineScope()
    Glass(modifier, corner = 18) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val density = androidx.compose.ui.platform.LocalDensity.current.density
            val viewW = constraints.maxWidth.toFloat()
            val fit = (viewW - 24f) / max(30, p.dur)
            val k = if (zoom == 0f) fit else zoom
            val kState = rememberUpdatedState(k)
            val rulerH = 24f * density; val rowH = 32f * density
            val layers = p.layers.asReversed()
            val contentW = max(viewW, p.dur * k + 40f)
            val contentH = rulerH + rowH * max(1, layers.size)
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).horizontalScroll(hs)) {
                    var dragMode by remember { mutableIntStateOf(0) }    // 1 playhead 2 move 3 trim in 4 trim out
                    var acc by remember { mutableFloatStateOf(0f) }
                    Canvas(Modifier.size(with(androidx.compose.ui.platform.LocalDensity.current) { contentW.toDp() }, with(androidx.compose.ui.platform.LocalDensity.current) { contentH.toDp() })
                        .pointerInput(Unit) { detectTapGestures { o ->
                            val kk = kState.value
                            if (o.y < rulerH) ws.seek((o.x / kk).roundToInt()) else {
                                val i = ((o.y - rulerH) / rowH).toInt(); val ls = ws.project.layers.asReversed()
                                if (i in ls.indices) ws.selected = ls[i].id
                                ws.touch()
                            } } }
                        .pointerInput(Unit) { detectDragGestures(
                            onDragStart = { o ->
                                val kk = kState.value; acc = 0f
                                if (o.y < rulerH) { dragMode = 1; ws.seek((o.x / kk).roundToInt()) } else {
                                    val i = ((o.y - rulerH) / rowH).toInt(); val ls = ws.project.layers.asReversed()
                                    if (i in ls.indices) { val l = ls[i]; ws.selected = l.id
                                        val x0 = l.inF * kk; val x1 = l.outF * kk; val edge = 18f * density
                                        dragMode = if (abs(o.x - x0) < edge) 3 else if (abs(o.x - x1) < edge) 4 else if (o.x in x0..x1) 2 else 1
                                    } else dragMode = 1
                                }
                            },
                            onDragEnd = { if (dragMode in 2..4) ws.commit() },
                            onDrag = { ch, d ->
                                val kk = kState.value
                                if (dragMode == 1) ws.seek((ch.position.x / kk).roundToInt()) else {
                                    val l = ws.layer
                                    if (l != null) { acc += d.x / kk; val n = acc.toInt(); if (n != 0) { acc -= n
                                        when (dragMode) {
                                            2 -> ws.move(l, n)
                                            3 -> { val m = min(n, l.outF - l.inF - 1).let { if (l.inF + it < 0) -l.inF else it }; l.inF += m; l.srcStart += (m * l.speed).roundToInt(); ws.touch() }
                                            4 -> { l.outF = max(l.inF + 1, l.outF + n); if (l.outF > p.dur) p.dur = l.outF; ws.touch() }
                                        } } }
                                }
                            }) }
                    ) {
                        // ruler
                        val fps = p.fps.roundToInt().coerceAtLeast(1)
                        val stepF = listOf(1, 2, 5, 10, fps / 2, fps, fps * 2, fps * 5, fps * 10, fps * 30, fps * 60).map { max(1, it) }.firstOrNull { it * k >= 52f * density } ?: (fps * 60)
                        val paint = android.graphics.Paint().apply { color = 0xFF9AA0B5.toInt(); textSize = 10f * density; isAntiAlias = true }
                        var f = 0
                        while (f <= p.dur) { val x = f * k; drawLine(Color(0x44FFFFFF), Offset(x, rulerH * 0.55f), Offset(x, rulerH), 1f)
                            drawContext.canvas.nativeCanvas.drawText(timeText(f, p.fps).substring(3), x + 3f, rulerH * 0.5f, paint); f += stepF }
                        drawLine(Color(0x33FFFFFF), Offset(0f, rulerH), Offset(contentW, rulerH), 1f)
                        val tp = android.graphics.Paint().apply { color = 0xFFFFFFFF.toInt(); textSize = 11f * density; isAntiAlias = true; isFakeBoldText = true }
                        layers.forEachIndexed { i, l ->
                            val y = rulerH + i * rowH; val x0 = l.inF * k; val x1 = l.outF * k
                            val base = when (l.type) { LT.VIDEO -> Color(0xFF2F6BFF); LT.IMAGE, LT.SEQ -> Color(0xFF22D37A); LT.TEXT -> Color(0xFFFFA726); LT.SHAPE -> Color(0xFFFF4FB8); LT.ADJ -> Color(0xFF9B5CFF); else -> Color(0xFF8A8A8A) }
                            val sel = l.id == ws.selected
                            drawRoundRect(base.copy(alpha = if (!l.visible) 0.25f else if (sel) 0.95f else 0.6f), Offset(x0, y + 3f * density), Size(max(6f, x1 - x0), rowH - 6f * density), androidx.compose.ui.geometry.CornerRadius(8f * density))
                            if (sel) { drawRoundRect(Color.White, Offset(x0, y + 3f * density), Size(max(6f, x1 - x0), rowH - 6f * density), androidx.compose.ui.geometry.CornerRadius(8f * density), style = Stroke(2f))
                                drawRoundRect(Color.White, Offset(x0, y + 8f * density), Size(4f * density, rowH - 16f * density), androidx.compose.ui.geometry.CornerRadius(3f)); drawRoundRect(Color.White, Offset(x1 - 4f * density, y + 8f * density), Size(4f * density, rowH - 16f * density), androidx.compose.ui.geometry.CornerRadius(3f)) }
                            drawContext.canvas.nativeCanvas.save(); drawContext.canvas.nativeCanvas.clipRect(x0, y, x1, y + rowH)
                            drawContext.canvas.nativeCanvas.drawText(l.name, x0 + 10f * density, y + rowH * 0.62f, tp); drawContext.canvas.nativeCanvas.restore()
                            for (a in listOf(l.px, l.py, l.sx, l.sy, l.rot, l.op)) for (kf in a.keys) { val cx = kf.t * k; val cy = y + rowH - 7f * density
                                val d = Path().apply { moveTo(cx, cy - 4f * density); lineTo(cx + 4f * density, cy); lineTo(cx, cy + 4f * density); lineTo(cx - 4f * density, cy); close() }; drawPath(d, Color(0xFFFFEB3B)) }
                        }
                        val hx = ws.frame * k
                        drawLine(pal.accent2, Offset(hx, 0f), Offset(hx, contentH), 2f * density)
                        drawCircle(pal.accent2, 6f * density, Offset(hx, 6f * density))
                    }
                }
                Row(Modifier.fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Dim("Timeline", Modifier.weight(1f).padding(start = 8.dp))
                    Chip("‹", false) { sc.launch { hs.animateScrollTo((hs.value - 300).coerceAtLeast(0)) } }; Chip("›", false) { sc.launch { hs.animateScrollTo(hs.value + 300) } }
                    Chip("−", false) { zoom = max(0.2f, k / 1.5f) }; Chip("＋", false) { zoom = min(60f, k * 1.5f) }; Chip("Fit", zoom == 0f) { zoom = 0f }
                }
            }
        }
    }
}

// ============================================================ dialogs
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
