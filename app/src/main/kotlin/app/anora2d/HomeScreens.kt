package app.anora2d

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// ============================================================ project form (new project + mid-project settings)
class Aspect(val name: String, val w: Int, val h: Int)
val ASPECTS = listOf(Aspect("16:9", 16, 9), Aspect("9:16", 9, 16), Aspect("1:1", 1, 1), Aspect("4:5", 4, 5), Aspect("4:3", 4, 3), Aspect("21:9", 21, 9))
val SHORT_SIDES = listOf(480, 720, 1080, 1440, 2160)

class FormState(p: Project?) {
    var name by mutableStateOf(p?.name ?: "My project")
    var aspect by mutableIntStateOf(p?.let { q -> ASPECTS.indexOfFirst { it.w * q.h == it.h * q.w }.takeIf { it >= 0 } } ?: 0)
    var shortSide by mutableIntStateOf(p?.let { min(it.w, it.h) }?.let { s -> SHORT_SIDES.minByOrNull { kotlin.math.abs(it - s) } } ?: 1080)
    var fps by mutableIntStateOf(p?.fps?.roundToInt() ?: Prefs.defFps)
    var codec by mutableStateOf(p?.codec ?: Prefs.defCodec)
    var bitrate by mutableFloatStateOf((p?.bitrate ?: (Prefs.defBitrate * 1_000_000)) / 1_000_000f)
    var mode by mutableIntStateOf(p?.mode ?: 1)
    fun size(): Pair<Int, Int> {
        val a = ASPECTS[aspect]
        return if (a.w >= a.h) Pair(((shortSide * a.w / a.h.toFloat()) / 2).roundToInt() * 2, shortSide)
        else Pair(shortSide, ((shortSide * a.h / a.w.toFloat()) / 2).roundToInt() * 2)
    }
}

@Composable
fun ProjectForm(f: FormState, showMode: Boolean) {
    val p = LocalPal.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(f.name, { f.name = it }, label = { Text("Project name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Dim("Aspect ratio")
        FlowRow2 { ASPECTS.forEachIndexed { i, a -> Chip(a.name, f.aspect == i) { f.aspect = i } } }
        Dim("Resolution (short side)  →  ${f.size().first} × ${f.size().second}")
        FlowRow2 { SHORT_SIDES.forEach { s -> Chip("${s}p", f.shortSide == s) { f.shortSide = s } } }
        Dim("Frame rate")
        FlowRow2 { listOf(24, 25, 30, 50, 60).forEach { s -> Chip("$s", f.fps == s) { f.fps = s } } }
        Dim("Codec")
        FlowRow2 { Chip("H.264 (most compatible)", f.codec == "avc") { f.codec = "avc" }; Chip("HEVC (smaller files)", f.codec == "hevc") { f.codec = "hevc" } }
        LSlider("Bitrate (Mbps)", f.bitrate, 1f, 80f, { f.bitrate = it.roundToInt().toFloat() }, step = 1f)
        if (showMode) { Dim("Start in"); FlowRow2 { Chip("Editor", f.mode == 0) { f.mode = 0 }; Chip("Compositing", f.mode == 1) { f.mode = 1 } } }
    }
}

@Composable
fun FlowRow2(content: @Composable () -> Unit) {
    // simple wrapping row without experimental APIs
    Layout(content = content) { measurables, constraints ->
        val gap = 8.dp.roundToPx(); val ps = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        var x = 0; var y = 0; var rowH = 0; val pos = ArrayList<Pair<Int, Int>>()
        for (pl in ps) { if (x + pl.width > constraints.maxWidth && x > 0) { x = 0; y += rowH + gap; rowH = 0 }; pos.add(Pair(x, y)); x += pl.width + gap; rowH = max(rowH, pl.height) }
        layout(constraints.maxWidth, y + rowH) { ps.forEachIndexed { i, pl -> pl.placeRelative(pos[i].first, pos[i].second) } }
    }
}

// ============================================================ home
@Composable
fun HomeScreen(onOpen: (Project) -> Unit, onSettings: () -> Unit, onFiles: () -> Unit) {
    val ctx = LocalContext.current; val pal = LocalPal.current
    var projects by remember { mutableStateOf(Repo.list(ctx)) }
    var showNew by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Project?>(null) }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).background(Brush.linearGradient(listOf(Color(0xFF1B2124), Color(0xFF070809))), CircleShape).border(1.dp, pal.accent.copy(alpha = 0.55f), CircleShape), contentAlignment = Alignment.Center) {
                Text("a", color = pal.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("ANORA 2D", color = pal.text, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 2.sp)
                Dim("Offline editor + compositor")
            }
            Btn(PALETTES[Prefs.theme].name, { Prefs.theme = (Prefs.theme + 1) % PALETTES.size; Prefs.save() })
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("New project", { showNew = true }, Modifier.weight(1f), primary = true)
            Btn("Files", onFiles); Btn("Settings", onSettings)
        }
        if (projects.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Title("No projects yet"); Dim("Tap “New project” to pick a format and start.")
                }
            }
        } else LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(projects, key = { it.id }) { p ->
                Glass(Modifier.fillMaxWidth().pressable({ onOpen(p) }), corner = 14, glow = p === projects.first()) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).background(Brush.linearGradient(listOf(pal.accent, pal.accent2))), contentAlignment = Alignment.Center) {
                            Ico(if (p.mode == 0) Ic.Cut else Ic.Layers, pal.bg, 18.dp)
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.name, color = pal.text, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1)
                            Dim("${p.w}×${p.h} · ${p.fps.roundToInt()} fps · ${p.layers.size} layers · ${DateFormat.getDateInstance(DateFormat.SHORT).format(Date(p.modified))}")
                        }
                        IconBtn(Ic.Trash, { deleting = p }, size = 30, iconSize = 16)
                    }
                }
            }
        }
    }
    if (showNew) {
        val form = remember { FormState(null) }
        AlertDialog(onDismissRequest = { showNew = false }, containerColor = pal.surface,
            title = { Title("New project") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { ProjectForm(form, true) } },
            confirmButton = { Btn("Create", {
                val (w, h) = form.size(); val p = Project(UUID.randomUUID().toString().take(10))
                p.name = form.name.ifBlank { "Untitled" }; p.w = w; p.h = h; p.fps = form.fps.toFloat(); p.codec = form.codec; p.bitrate = (form.bitrate * 1_000_000).toInt(); p.mode = form.mode; p.dur = (form.fps * 10)
                Repo.save(ctx, p); showNew = false; onOpen(p)
            }, primary = true) },
            dismissButton = { Btn("Cancel", { showNew = false }) })
    }
    deleting?.let { d ->
        AlertDialog(onDismissRequest = { deleting = null }, containerColor = pal.surface, title = { Title("Delete “${d.name}”?") },
            text = { Dim("The project and its imported media are removed from this phone.") },
            confirmButton = { Btn("Delete", { Repo.delete(ctx, d.id); projects = Repo.list(ctx); deleting = null }, primary = true) },
            dismissButton = { Btn("Keep", { deleting = null }) })
    }
}

// ============================================================ file browser (the app's own storage)
@Composable
fun FilesScreen(onBack: () -> Unit, onPick: ((File) -> Unit)?) {
    val ctx = LocalContext.current; val pal = LocalPal.current
    val root = ctx.filesDir
    var dir by remember { mutableStateOf(root) }
    var tick by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<File?>(null) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri: Uri? ->
        val f = selected; if (uri != null && f != null && f.isFile) ctx.contentResolver.openOutputStream(uri)?.use { o -> f.inputStream().use { it.copyTo(o) } }
    }
    var query by remember { mutableStateOf("") }
    val files = remember(dir, tick, query) {
        val all = if (query.isBlank()) (dir.listFiles() ?: emptyArray()).toList() else dir.walkTopDown().filter { it.name.contains(query.trim(), true) && it != dir }.take(400).toList()
        all.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Ic.Back, { if (dir != root && onPick == null) dir = dir.parentFile ?: root else onBack() })
            Spacer(Modifier.width(10.dp)); Title("Files", Modifier.weight(1f))
        }
        SearchField(query, { query = it }, "Search files and folders", Modifier.fillMaxWidth().padding(bottom = 8.dp))
        Dim(dir.path.removePrefix(root.parentFile?.path ?: "") .ifEmpty { "/" }, Modifier.padding(bottom = 8.dp))
        if (dir != root && query.isBlank()) Btn("Up one folder", { dir = dir.parentFile ?: root }, Modifier.padding(bottom = 8.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(files, key = { it.path }) { f ->
                Glass(Modifier.fillMaxWidth().pressable({ if (f.isDirectory) { dir = f; query = "" } else selected = f }), corner = 12) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Ico(if (f.isDirectory) Ic.Folder else when (Media.kind(f)) { LT.VIDEO -> Ic.Video; LT.IMAGE -> Ic.Image; else -> Ic.File }, pal.accent, 20.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) { Text(f.name, color = pal.text, maxLines = 1, fontSize = 14.sp); Dim(if (f.isDirectory) "${f.listFiles()?.size ?: 0} items" else sizeText(f.length())) }
                    }
                }
            }
        }
    }
    selected?.let { f ->
        AlertDialog(onDismissRequest = { selected = null }, containerColor = pal.surface, title = { Title(f.name) }, text = { Dim(sizeText(f.length())) },
            confirmButton = { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onPick != null) Btn("Import", { onPick(f); selected = null }, primary = true)
                else Btn("Save to device", { saver.launch(f.name) }, primary = true)
                Btn("Delete", { f.delete(); selected = null; tick++ }) } },
            dismissButton = { Btn("Close", { selected = null }) })
    }
}
fun sizeText(b: Long): String = if (b > 1 shl 30) "%.1f GB".format(b / 1073741824.0) else if (b > 1 shl 20) "%.1f MB".format(b / 1048576.0) else "${b / 1024} KB"

// ============================================================ settings
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val pal = LocalPal.current
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
        Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) { IconBtn(Ic.Back, { Prefs.save(); onBack() }); Spacer(Modifier.width(10.dp)); Title("Settings") }
        Section("Appearance") {
            Dim("Theme (also on the home screen button)")
            FlowRow2 { PALETTES.forEachIndexed { i, t -> Chip(t.name, Prefs.theme == i) { Prefs.theme = i; Prefs.save() } } }
            LSlider("Interface size (everything)", Prefs.uiScale, 0.3f, 1.4f, { Prefs.uiScale = (it * 20).roundToInt() / 20f }, { Prefs.save() }, 0.05f)
            LSlider("Buttons and icons", Prefs.btnScale, 0.4f, 1.6f, { Prefs.btnScale = (it * 20).roundToInt() / 20f }, { Prefs.save() }, 0.05f)
            LSlider("Hint text", Prefs.hintScale, 0.4f, 1.4f, { Prefs.hintScale = (it * 20).roundToInt() / 20f }, { Prefs.save() }, 0.05f)
            LSlider("Text size", Prefs.fontScale, 0.4f, 1.6f, { Prefs.fontScale = (it * 20).roundToInt() / 20f }, { Prefs.save() }, 0.05f)
            Btn("Reset panel sizes in the editor", { Prefs.resetLayout() })
            Toggle("Smooth animations", Prefs.animations) { Prefs.animations = it; Prefs.save() }
        }
        Section("Performance") {
            Dim("Preview quality (the exported video is always full quality)")
            FlowRow2 { listOf("Auto", "Low", "Medium", "High").forEachIndexed { i, n -> Chip(n, Prefs.quality == i) { Prefs.quality = i; Prefs.save() } } }
            Dim("Auto tier on this phone: ${listOf("light", "balanced", "fast")[Prefs.tier]} — faster phones get sharper previews automatically.")
            LSlider("CPU threads (0 = all cores)", Prefs.threads.toFloat(), 0f, 8f, { Prefs.threads = it.roundToInt() }, { Prefs.save(); applyThreads() }, step = 1f)
            LSlider("Frame cache (MB)", Prefs.cacheMb.toFloat(), 64f, 1024f, { Prefs.cacheMb = (it / 32).roundToInt() * 32 }, { Prefs.save() })
            Toggle("Live scopes in Compositing", Prefs.showScopes) { Prefs.showScopes = it; Prefs.save() }
        }
        Section("New project defaults") {
            Dim("Codec"); FlowRow2 { Chip("H.264", Prefs.defCodec == "avc") { Prefs.defCodec = "avc"; Prefs.save() }; Chip("HEVC", Prefs.defCodec == "hevc") { Prefs.defCodec = "hevc"; Prefs.save() } }
            LSlider("Bitrate (Mbps)", Prefs.defBitrate.toFloat(), 1f, 80f, { Prefs.defBitrate = it.roundToInt() }, { Prefs.save() }, step = 1f)
            Dim("Frame rate"); FlowRow2 { listOf(24, 25, 30, 50, 60).forEach { Chip("$it", Prefs.defFps == it) { Prefs.defFps = it; Prefs.save() } } }
        }
        Section("Project") {
            Toggle("Autosave after every change", Prefs.autosave) { Prefs.autosave = it; Prefs.save() }
            LSlider("HDR / EXR preview exposure (stops)", Prefs.exposure, -6f, 6f, { Prefs.exposure = it }, { Prefs.save() })
        }
        Section("About") { Dim("Anora 2D · everything runs on this device, no network is used.") }
        Spacer(Modifier.height(30.dp))
    }
}

@Composable
fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Glass(Modifier.fillMaxWidth().padding(bottom = 10.dp)) { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) { Title(title); content() } }
}
