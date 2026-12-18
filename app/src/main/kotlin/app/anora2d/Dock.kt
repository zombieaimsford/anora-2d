package app.anora2d

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import java.io.File
import androidx.compose.foundation.lazy.items

/**
 * A panel that can be resized by dragging any of its four sides or four corners (grip pills sit on every side, like a bottom sheet).
 * Its rectangle is stored as fractions of the work area, separately for landscape and portrait.
 */
@Composable
fun FloatPanel(id: String, land: Boolean, cw: Float, ch: Float, content: @Composable BoxScope.() -> Unit) {
    val dn = LocalDensity.current; val p = LocalPal.current
    val r = Prefs.rect(id, land)
    Box(Modifier.offset { IntOffset((r[0] * cw).roundToInt(), (r[1] * ch).roundToInt()) }.size(with(dn) { (r[2] * cw).toDp() }, with(dn) { (r[3] * ch).toDp() })) {
        Glass(Modifier.fillMaxSize().padding(5.dp), corner = 12) { Box(Modifier.fillMaxSize().padding(3.dp)) { content() } }
        // edges
        Grip(id, land, cw, ch, l = true, t = false, rr = false, b = false, Modifier.align(Alignment.CenterStart).fillMaxHeight().padding(vertical = 22.dp).width(14.dp), false)
        Grip(id, land, cw, ch, l = false, t = false, rr = true, b = false, Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 22.dp).width(14.dp), false)
        Grip(id, land, cw, ch, l = false, t = true, rr = false, b = false, Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(horizontal = 22.dp).height(14.dp), true)
        Grip(id, land, cw, ch, l = false, t = false, rr = false, b = true, Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 22.dp).height(14.dp), true)
        // corners
        Grip(id, land, cw, ch, true, true, false, false, Modifier.align(Alignment.TopStart).size(22.dp), null)
        Grip(id, land, cw, ch, false, true, true, false, Modifier.align(Alignment.TopEnd).size(22.dp), null)
        Grip(id, land, cw, ch, true, false, false, true, Modifier.align(Alignment.BottomStart).size(22.dp), null)
        Grip(id, land, cw, ch, false, false, true, true, Modifier.align(Alignment.BottomEnd).size(22.dp), null)
    }
}

@Composable
private fun Grip(id: String, land: Boolean, cw: Float, ch: Float, l: Boolean, t: Boolean, rr: Boolean, b: Boolean, m: Modifier, horizontal: Boolean?) {
    val p = LocalPal.current
    Box(m.pointerInput(id, land, cw, ch) {
        detectDragGestures(onDragEnd = { Prefs.save() }, onDragCancel = { Prefs.save() }) { c, d -> c.consume(); Prefs.resize(id, land, l, t, rr, b, d.x / cw, d.y / ch) }
    }, contentAlignment = if (horizontal == null) Alignment.Center else Alignment.Center) {
        when (horizontal) {
            true -> Box(Modifier.size(28.dp, 3.dp).background(p.dim.copy(alpha = 0.7f), RoundedCornerShape(2.dp)))
            false -> Box(Modifier.size(3.dp, 28.dp).background(p.dim.copy(alpha = 0.7f), RoundedCornerShape(2.dp)))
            null -> Box(Modifier.size(7.dp).background(p.dim.copy(alpha = 0.55f), CircleShape))
        }
    }
}

/** Glowing pill row used for the active item, in the style of the reference sidebar. */
@Composable
fun NavRow(label: String, ic: Ic?, active: Boolean, indent: Int = 0, trailing: @Composable RowScope.() -> Unit = {}, onClick: () -> Unit) {
    val p = LocalPal.current; val shape = RoundedCornerShape(16.dp)
    Row(Modifier.fillMaxWidth().padding(start = (indent * 10).dp)
        .then(if (active) Modifier.background(Brush.horizontalGradient(listOf(p.accent.copy(alpha = 0.32f), p.accent.copy(alpha = 0.08f))), shape).border(1.dp, p.accent.copy(alpha = 0.5f), shape) else Modifier)
        .pressable(onClick).padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        if (active) Box(Modifier.size(3.dp, 14.dp).background(p.accent, RoundedCornerShape(2.dp)))
        if (ic != null) Ico(ic, if (active) p.text else p.dim, 15.dp)
        Text(label, color = if (active) p.text else p.dim, fontSize = 12.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, modifier = Modifier.weight(1f))
        trailing()
    }
}

private val GROUPS = listOf("xform" to "Transform", "fx" to "Effects", "masks" to "Masks", "colour" to "Colour", "track" to "Track", "roto" to "Roto / Matte", "depth" to "Depth", "timing" to "Timing")
private fun groupIcon(k: String) = when (k) { "xform" -> Ic.Move; "fx" -> Ic.Fx; "masks" -> Ic.Mask; "colour" -> Ic.Palette; "track" -> Ic.Track; "roto" -> Ic.Roto; "depth" -> Ic.Depth; else -> Ic.Key }

/** Left panel: [Composition] layers with drop-downs that drive the right panel, or [Tools]. */
@Composable
fun LeftPanel(ws: Workspace, prop: String, onProp: (String) -> Unit) {
    val p = LocalPal.current; val r = ws.rev
    var mode by remember { mutableIntStateOf(0) }
    val open = remember { mutableStateListOf<String>() }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth().background(p.bg, RoundedCornerShape(14.dp)).padding(2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            listOf("Composition" to Ic.Layers, "Tools" to Ic.Wand).forEachIndexed { i, (n, ic) ->
                Row(Modifier.weight(1f).background(if (mode == i) p.accent.copy(alpha = 0.25f) else Color.Transparent, RoundedCornerShape(12.dp)).pressable({ mode = i }).padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    Ico(ic, if (mode == i) p.accent else p.dim, 14.dp); Spacer(Modifier.width(4.dp)); Text(n, color = if (mode == i) p.text else p.dim, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (mode == 0) CompositionList(ws, prop, onProp, open) else ToolsList(ws, onProp)
        }
    }
}

@Composable
private fun CompositionList(ws: Workspace, prop: String, onProp: (String) -> Unit, open: MutableList<String>) {
    val p = LocalPal.current
    val pOpen = "project" in open
    NavRow("Project", Ic.Gear, prop == "project" || prop == "scopes", trailing = { Ico(if (pOpen) Ic.Down else Ic.Right, p.dim, 12.dp) }) { if (pOpen) open.remove("project") else open.add("project") }
    if (pOpen) { NavRow("Format & export", null, prop == "project", 1) { onProp("project") }; NavRow("Scopes", null, prop == "scopes", 1) { onProp("scopes") } }
    Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.06f)))
    val layers = ws.project.layers.asReversed()
    if (layers.isEmpty()) Dim("No layers yet. Use Import at the top to bring in footage.", Modifier.padding(6.dp))
    layers.forEach { l ->
        val sel = l.id == ws.selected; val ex = l.id in open
        NavRow(l.name, when (l.type) { LT.VIDEO -> Ic.Video; LT.IMAGE, LT.SEQ -> Ic.Image; LT.TEXT -> Ic.Text; LT.SHAPE -> Ic.Shape; else -> Ic.Layers }, sel && !ex,
            trailing = {
                Ico(if (l.visible) Ic.Eye else Ic.EyeOff, if (l.visible) p.text else p.dim, 14.dp, Modifier.pressable({ l.visible = !l.visible; ws.touch(); ws.commit() }))
                Ico(if (ex) Ic.Down else Ic.Right, p.dim, 12.dp)
            }) { ws.selected = l.id; ws.touch(); if (ex) open.remove(l.id) else open.add(l.id) }
        if (ex) GROUPS.forEach { (k, n) ->
            val cnt = when (k) { "fx" -> l.effects.size; "masks" -> l.masks.size; else -> 0 }
            NavRow(if (cnt > 0) "$n · $cnt" else n, groupIcon(k), sel && prop == k, 1) { ws.selected = l.id; onProp(k); ws.touch() }
        }
    }
}

@Composable
private fun ToolsList(ws: Workspace, onProp: (String) -> Unit) {
    val p = LocalPal.current; var text by remember { mutableStateOf<String?>(null) }
    val l = ws.layer
    fun use(t: Int, panel: String?) {
        if (t != 0 && l == null) { ws.toast("Select a layer first"); return }
        if (t == 1 && l != null && l.masks.getOrNull(ws.activeMask) == null) { l.masks.add(Mask()); ws.activeMask = l.masks.size - 1 }
        ws.tool = if (ws.tool == t && t != 0) 0 else t; if (panel != null) onProp(panel); ws.touch()
    }
    Dim("Viewer tools", Modifier.padding(start = 6.dp, top = 2.dp))
    NavRow("Move", Ic.Cursor, ws.tool == 0) { use(0, null) }
    NavRow("Mask pen", Ic.Mask, ws.tool == 1) { use(1, "masks") }
    NavRow("Track points", Ic.Track, ws.tool == 2) { use(2, "track") }
    NavRow("Rotobrush · subject", Ic.Roto, ws.tool == 3) { use(3, "roto") }
    NavRow("Rotobrush · background", Ic.Roto, ws.tool == 4) { use(4, "roto") }
    NavRow("AI rotobrush (this frame)", Ic.Wand, false) { onProp("roto"); ws.aiMatte(true, 1) }
    NavRow("Eyedropper (key colour)", Ic.Pipette, ws.tool == 5) { use(5, "fx") }
    NavRow("Remove object", Ic.Trash, ws.tool == 6) { use(6, "roto") }
    Dim("Clip", Modifier.padding(start = 6.dp, top = 6.dp))
    NavRow("Split at playhead", Ic.Cut, false) { ws.split() }
    NavRow("Trim start", Ic.Left, false) { ws.trimIn() }
    NavRow("Trim end", Ic.Right, false) { ws.trimOut() }
    NavRow("Duplicate", Ic.Copy, false) { ws.duplicate() }
    NavRow("Delete", Ic.Trash, false) { ws.delete() }
    NavRow("Close gaps", Ic.Fit, false) { ws.rippleClose() }
    Dim("Add", Modifier.padding(start = 6.dp, top = 6.dp))
    NavRow("Text", Ic.Text, false) { text = "Your text" }
    NavRow("Rectangle", Ic.Shape, false) { ws.addShape(false) }
    NavRow("Ellipse", Ic.Shape, false) { ws.addShape(true) }
    NavRow("Solid colour", Ic.Layers, false) { ws.addSolid(0xFF1B2030.toInt()) }
    NavRow("Adjustment layer", Ic.Sliders, false) { ws.addAdjustment() }
    text?.let { t0 -> var t by remember { mutableStateOf(t0) }
        AlertDialog(onDismissRequest = { text = null }, containerColor = p.surface, title = { Title("Text") }, text = { OutlinedTextField(t, { t = it }, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { Btn("Add", { ws.addText(t); text = null }, primary = true) }, dismissButton = { Btn("Cancel", { text = null }) }) }
}

/** Import modal: searchable browser of the phone's media and the project's files, plus the system file picker for everything else. */
@Composable
fun ImportModal(ws: Workspace, onBrowse: () -> Unit, onDismiss: () -> Unit) {
    val p = LocalPal.current
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Glass(Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.92f), corner = 16) {
            Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Ico(Ic.Folder, p.accent, 18.dp); Spacer(Modifier.width(7.dp)); Title("Import", Modifier.weight(1f))
                    IconBtn(Ic.Close, onDismiss)
                }
                var tab by remember { mutableIntStateOf(0) }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { Chip("Photos & videos", tab == 0) { tab = 0 }; Chip("Phone storage", tab == 1) { tab = 1 } }
                Box(Modifier.weight(1f)) { if (tab == 0) MediaPanel(ws, onBrowse, onDismiss) else StorageBrowser(ws, onDismiss) }
            }
        }
    }
}

/** Folder-by-folder explorer of the phone's storage (needs "all files" access) with search; select any files and import them. */
@Composable
fun StorageBrowser(ws: Workspace, onImported: () -> Unit) {
    val ctx = LocalContext.current; val p = LocalPal.current
    val root = remember { android.os.Environment.getExternalStorageDirectory() }
    var dir by remember { mutableStateOf(root) }; var q by remember { mutableStateOf("") }; var tick by remember { mutableIntStateOf(0) }
    val picked = remember { mutableStateListOf<File>() }
    fun access() = if (android.os.Build.VERSION.SDK_INT >= 30) android.os.Environment.isExternalStorageManager() else DeviceMedia.granted(ctx)
    var ok by remember { mutableStateOf(access()) }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { ok = access(); tick++ }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { ok = access(); tick++ }
    val items = remember(dir, q, tick, ok) { (dir.listFiles() ?: emptyArray()).filter { !it.name.startsWith(".") && it.name.contains(q.trim(), true) }.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })) }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SearchField(q, { q = it }, "Search in this folder", Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            IconBtn(Ic.Up, { dir.parentFile?.takeIf { dir != root }?.let { dir = it; q = "" } }, enabled = dir != root, size = 26, iconSize = 15)
            Text(dir.path.removePrefix(root.path).ifEmpty { "/" }.let { "Internal storage$it" }, color = p.dim, fontSize = 10.sp, maxLines = 1, modifier = Modifier.weight(1f))
        }
        if (picked.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Btn("Import ${picked.size}", { ws.importUris(picked.map { android.net.Uri.fromFile(it) }); picked.clear(); onImported() }, primary = true); Btn("Clear", { picked.clear() })
        }
        if (!ok) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Dim("To explore your phone's folders (Downloads, DCIM, SD card…) Android needs you to allow file access. Nothing leaves your phone.")
            Btn("Allow access to files", {
                if (android.os.Build.VERSION.SDK_INT >= 30) settings.launch(android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, android.net.Uri.parse("package:" + ctx.packageName)))
                else perm.launch(DeviceMedia.permissions()) }, primary = true)
        }
        androidx.compose.foundation.lazy.LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            items(items, key = { it.path }) { f ->
                val sel = f in picked; val k = if (f.isDirectory) -2 else Media.kind(f)
                Row(Modifier.fillMaxWidth().background(if (sel) p.accent.copy(alpha = 0.16f) else Color.Transparent, RoundedCornerShape(9.dp))
                    .pressable({ if (f.isDirectory) { dir = f; q = "" } else if (sel) picked.remove(f) else picked.add(f) }).padding(6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Ico(if (f.isDirectory) Ic.Folder else if (k == LT.VIDEO) Ic.Video else if (k == LT.IMAGE) Ic.Image else Ic.File, if (f.isDirectory) p.accent else p.dim, 18.dp)
                    Column(Modifier.weight(1f)) { Text(f.name, color = p.text, fontSize = 12.sp, maxLines = 1); if (!f.isDirectory) Dim(sizeText(f.length())) }
                    if (sel) Ico(Ic.Check, p.accent, 15.dp)
                }
            }
            if (ok && items.isEmpty()) item { Dim("Nothing here.") }
        }
    }
}
