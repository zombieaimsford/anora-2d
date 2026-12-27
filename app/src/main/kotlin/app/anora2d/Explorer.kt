package app.anora2d

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class Viewable(val uri: Uri, val name: String, val size: Long)

private val VIDEO_EXT = setOf("mp4", "mov", "m4v", "3gp", "mkv", "webm", "ts", "avi")
private val AUDIO_EXT = setOf("mp3", "wav", "m4a", "aac", "ogg", "flac", "opus", "amr")
private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "webp", "bmp", "gif", "heic", "heif")
private val TEXT_EXT = setOf("txt", "log", "json", "xml", "md", "csv", "srt", "cube", "kt", "java", "ini", "cfg", "yml", "yaml", "html", "css", "js", "py")
private val ZIP_EXT = setOf("zip", "jar", "apk", "cbz")
private fun ext(n: String) = n.substringAfterLast('.', "").lowercase()

/** Cut / copy clipboard, kept while moving between folders and screens. */
private object Clip { var files by mutableStateOf<List<File>>(emptyList()); var cut by mutableStateOf(false) }

private fun volumes(ctx: Context): List<Pair<String, File>> {
    val main = Environment.getExternalStorageDirectory()
    val found = LinkedHashSet<File>()
    ctx.getExternalFilesDirs(null).filterNotNull().forEach { found.add(File(it.path.substringBefore("/Android/"))) }
    File("/storage").listFiles()?.filter { it.name != "emulated" && it.name != "self" && it.canRead() }?.let { found.addAll(it) }
    found.remove(main)
    return listOf("Internal" to main) + found.map { "SD / USB ${it.name}" to it } + ("App files" to ctx.filesDir)
}

private fun freeName(dir: File, name: String): File {
    var f = File(dir, name); var n = 1
    val base = if (name.contains('.')) name.substringBeforeLast('.') else name
    val e = if (name.contains('.')) "." + name.substringAfterLast('.') else ""
    while (f.exists()) { f = File(dir, "$base ($n)$e"); n++ }
    return f
}
private fun inside(child: File, parent: File) = child.canonicalPath == parent.canonicalPath || child.canonicalPath.startsWith(parent.canonicalPath + File.separator)

private fun paste(dir: File) {
    for (src in Clip.files) {
        if (!src.exists()) continue
        if (src.isDirectory && inside(dir, src)) error("Can't put a folder inside itself")
        if (Clip.cut && src.parentFile == dir) continue
        val dst = freeName(dir, src.name)
        if (Clip.cut && src.renameTo(dst)) continue
        if (!src.copyRecursively(dst)) error("Copy failed for ${src.name}")
        if (Clip.cut) src.deleteRecursively()
    }
    if (Clip.cut) Clip.files = emptyList()
}

private fun zip(files: List<File>, out: File) {
    ZipOutputStream(out.outputStream().buffered()).use { z ->
        for (root in files) root.walkTopDown().filter { it.isFile && it != out }.forEach { f ->
            z.putNextEntry(ZipEntry(f.relativeTo(root.parentFile!!).invariantSeparatorsPath))
            f.inputStream().use { it.copyTo(z, 1 shl 16) }
            z.closeEntry()
        }
    }
}
private fun unzip(src: File, dest: File) {
    ZipFile(src).use { z ->
        for (e in z.entries()) {
            val f = File(dest, e.name)
            if (!inside(f, dest)) error("Unsafe path in archive: ${e.name}")
            if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); z.getInputStream(e).use { i -> f.outputStream().use { i.copyTo(it, 1 shl 16) } } }
        }
    }
}

/** Full file manager over internal storage, SD cards, USB drives and the app's own files. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileExplorer(ws: Workspace?, onDone: () -> Unit) {
    val ctx = LocalContext.current; val p = LocalPal.current; val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    val vols = remember(tick) { volumes(ctx) }
    var root by remember { mutableStateOf(vols.first().second) }
    var dir by remember { mutableStateOf(root) }
    var query by remember { mutableStateOf("") }
    var sort by remember { mutableIntStateOf(0) }           // name, newest, largest, type
    var hidden by remember { mutableStateOf(false) }
    val sel = remember { mutableStateListOf<File>() }
    var viewing by remember { mutableStateOf<Int?>(null) }
    var naming by remember { mutableStateOf<File?>(null) }  // file to rename; dir itself = new folder
    var confirmDelete by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }

    fun access() = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else DeviceMedia.granted(ctx)
    var ok by remember { mutableStateOf(access()) }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { ok = access(); tick++ }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { ok = access(); tick++ }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { u -> if (u.isNotEmpty() && ws != null) { ws.importUris(u); onDone() } }

    val list by produceState<List<File>>(emptyList(), dir, query, sort, hidden, tick, ok) {
        if (query.isNotBlank()) delay(200)
        value = withContext(Dispatchers.IO) {
            val q = query.trim()
            val all = if (q.isEmpty()) (dir.listFiles() ?: emptyArray()).toList()
                      else dir.walkTopDown().onEnter { hidden || it == dir || !it.name.startsWith(".") }.filter { it != dir && it.name.contains(q, true) }.take(500).toList()
            val by: Comparator<File> = when (sort) { 1 -> compareByDescending { it.lastModified() }; 2 -> compareByDescending { it.length() }; 3 -> compareBy({ ext(it.name) }, { it.name.lowercase() }); else -> compareBy { it.name.lowercase() } }
            all.filter { hidden || !it.name.startsWith(".") }.sortedWith(compareBy<File> { !it.isDirectory }.then(by))
        }
    }
    fun open(d: File) { dir = d; query = ""; note = "" }
    fun run(block: () -> Unit) {
        busy = true; note = ""
        scope.launch {
            val err = withContext(Dispatchers.IO) { try { block(); null } catch (e: Exception) { e.message ?: "Failed" } }
            busy = false; note = err ?: "Done"; sel.clear(); tick++
        }
    }
    fun toggle(f: File) { if (f in sel) sel.remove(f) else sel.add(f) }
    BackHandler(enabled = sel.isNotEmpty() || dir != root) { if (sel.isNotEmpty()) sel.clear() else open(dir.parentFile ?: root) }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            vols.forEach { (n, f) -> Chip(n, root == f) { root = f; sel.clear(); open(f) } }
            Chip("⟳", false) { tick++ }
        }
        if (root == vols.first().second) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            listOf("Download", "DCIM", "Movies", "Pictures", "Music", "Documents").forEach { n -> Chip(n, dir == File(root, n)) { if (File(root, n).isDirectory) open(File(root, n)) } }
        }
        SearchField(query, { query = it }, "Search this folder and below", Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            IconBtn(Ic.Up, { open(dir.parentFile ?: root) }, enabled = dir != root, size = 28, iconSize = 15)
            Text(dir.path.removePrefix(root.path).ifEmpty { "/" }, color = p.dim, fontSize = 11.sp, maxLines = 1, modifier = Modifier.weight(1f))
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Chip("Sort: " + listOf("name", "newest", "size", "type")[sort], false) { sort = (sort + 1) % 4 }
            Chip("Hidden", hidden) { hidden = !hidden }
            Chip("New folder", false) { naming = dir }
            Chip("Select all", false) { sel.clear(); sel.addAll(list) }
            if (ws != null) Chip("System picker", false) { picker.launch(arrayOf("*/*")) }
            if (Clip.files.isNotEmpty()) { Chip("Paste ${Clip.files.size}", true) { run { paste(dir) } }; Chip("Cancel paste", false) { Clip.files = emptyList() } }
        }
        if (sel.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Chip("✕ ${sel.size}", true) { sel.clear() }
            if (ws != null) Chip("Import", true) { ws.importUris(sel.filter { it.isFile }.map { Uri.fromFile(it) }); sel.clear(); onDone() }
            Chip("Copy", false) { Clip.files = sel.toList(); Clip.cut = false; sel.clear() }
            Chip("Move", false) { Clip.files = sel.toList(); Clip.cut = true; sel.clear() }
            if (sel.size == 1) Chip("Rename", false) { naming = sel[0] }
            Chip("Zip", false) { val s = sel.toList(); val d = dir; run { zip(s, freeName(d, if (s.size == 1) s[0].name + ".zip" else "archive.zip")) } }
            if (sel.any { ext(it.name) in ZIP_EXT }) Chip("Extract", false) { val s = sel.filter { ext(it.name) in ZIP_EXT }; val d = dir; run { s.forEach { unzip(it, freeName(d, it.nameWithoutExtension)) } } }
            Chip("Delete", false) { confirmDelete = true }
        }
        if (!ok) Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Dim("Allow “All files access” to browse phone storage, SD cards and USB drives.")
            Btn("Allow access", {
                if (Build.VERSION.SDK_INT >= 30) settings.launch(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + ctx.packageName)))
                else perm.launch(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE))
            }, primary = true)
        }
        if (busy) Dim("Working…") else if (note.isNotEmpty()) Dim(note)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            items(list, key = { it.path }) { f ->
                val on = f in sel; val e = ext(f.name)
                Row(Modifier.fillMaxWidth().background(if (on) p.accent.copy(alpha = 0.18f) else Color.Transparent, RoundedCornerShape(9.dp))
                    .combinedClickable(onLongClick = { toggle(f) }, onClick = { if (sel.isNotEmpty()) toggle(f) else if (f.isDirectory) open(f) else viewing = list.indexOf(f) })
                    .padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Ico(if (f.isDirectory) Ic.Folder else if (e in VIDEO_EXT) Ic.Video else if (e in IMAGE_EXT) Ic.Image else Ic.File, if (f.isDirectory) p.accent else p.dim, 22.dp)
                    Column(Modifier.weight(1f)) {
                        Text(f.name, color = p.text, fontSize = 12.5.sp, maxLines = 1)
                        Dim((if (f.isDirectory) "Folder" else sizeText(f.length())) + " · " + DateFormat.getDateInstance(DateFormat.SHORT).format(Date(f.lastModified())))
                    }
                    if (on) Ico(Ic.Check, p.accent, 16.dp)
                }
            }
            if (ok && list.isEmpty()) item { Dim("Nothing here.") }
        }
        Dim("Tap to preview · hold to select")
    }

    viewing?.let { at ->
        val files = list.filter { it.isFile }
        val start = list.getOrNull(at)?.let { files.indexOf(it) } ?: -1
        if (start >= 0) PreviewDialog(files.map { Viewable(Uri.fromFile(it), it.name, it.length()) }, start) { viewing = null } else viewing = null
    }
    naming?.let { target ->
        val creating = target == dir
        var name by remember(target) { mutableStateOf(if (creating) "New folder" else target.name) }
        AlertDialog(onDismissRequest = { naming = null }, containerColor = p.surface, title = { Title(if (creating) "New folder" else "Rename") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = { Btn("OK", {
                val n = name.trim()
                if (n.isNotEmpty() && !n.contains('/') && n != "." && n != "..") {
                    val dst = File(if (creating) dir else target.parentFile, n)
                    if (dst.exists()) note = "That name is already used"
                    else if (!(if (creating) dst.mkdir() else target.renameTo(dst))) note = "Android refused that change"
                }
                naming = null; sel.clear(); tick++
            }, primary = true) },
            dismissButton = { Btn("Cancel", { naming = null }) })
    }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, containerColor = p.surface, title = { Title("Delete ${sel.size} item(s)?") },
        text = { Dim("This is permanent.") },
        confirmButton = { Btn("Delete", { confirmDelete = false; val s = sel.toList(); run { s.forEach { if (!it.deleteRecursively()) error("Could not delete ${it.name}") } } }, primary = true) },
        dismissButton = { Btn("Cancel", { confirmDelete = false }) })
}

// ============================================================ preview window
@Composable
fun PreviewDialog(items: List<Viewable>, start: Int, onClose: () -> Unit) {
    var i by remember { mutableIntStateOf(start.coerceIn(0, items.size - 1)) }
    val cur = items.getOrNull(i) ?: return
    val p = LocalPal.current; val e = ext(cur.name)
    Dialog0(onClose) {
        Column(Modifier.fillMaxSize().padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                IconBtn(Ic.Close, onClose)
                Column(Modifier.weight(1f)) { Text(cur.name, color = p.text, fontSize = 13.sp, maxLines = 1); Dim("${sizeText(cur.size)} · ${i + 1} of ${items.size}") }
                IconBtn(Ic.Left, { i-- }, enabled = i > 0); IconBtn(Ic.Right, { i++ }, enabled = i < items.size - 1)
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                key(cur.uri) {
                    when (e) {
                        in VIDEO_EXT, in AUDIO_EXT -> Player(cur.uri)
                        in IMAGE_EXT -> Picture(cur.uri)
                        in TEXT_EXT, in ZIP_EXT -> Listing(cur.uri, e in ZIP_EXT)
                        else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Dim("No preview for .$e files.") }
                    }
                }
            }
        }
    }
}

@Composable
private fun Player(uri: Uri) {
    val p = LocalPal.current
    var view by remember { mutableStateOf<VideoView?>(null) }
    var mp by remember { mutableStateOf<MediaPlayer?>(null) }
    var dur by remember { mutableIntStateOf(0) }
    var pos by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    var speed by remember { mutableFloatStateOf(1f) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(view) { while (true) { view?.let { v -> if (v.isPlaying) pos = v.currentPosition; playing = v.isPlaying }; delay(30) } }
    DisposableEffect(Unit) { onDispose { view?.stopPlayback() } }
    fun seek(ms: Int) {
        val t = ms.coerceIn(0, dur); pos = t
        try { mp?.seekTo(t.toLong(), MediaPlayer.SEEK_CLOSEST) } catch (e: IllegalStateException) {}
    }
    fun rate() { try { mp?.let { m -> m.playbackParams = m.playbackParams.setSpeed(speed) } } catch (e: Exception) {} }
    fun toggle() { view?.let { v -> if (v.isPlaying) v.pause() else { v.start(); rate() } } }
    fun clock(ms: Int) = "%d:%02d.%02d".format(ms / 60000, ms / 1000 % 60, ms % 1000 / 10)
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth().pressable({ toggle() }), contentAlignment = Alignment.Center) {
            if (failed) Dim("This phone can't play this format.")
            else AndroidView(factory = { c ->
                VideoView(c).also { v ->
                    v.setOnPreparedListener { m -> mp = m; dur = m.duration.coerceAtLeast(0); v.start() }
                    v.setOnCompletionListener { pos = dur }
                    v.setOnErrorListener { _, _, _ -> failed = true; true }
                    v.setVideoURI(uri); view = v
                }
            })
        }
        SlimSlider(pos.toFloat(), 0f, dur.coerceAtLeast(1).toFloat(), { seek(it.toInt()) }, height = 36)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${clock(pos)} / ${clock(dur)}", color = p.text, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Chip("−5s", false) { seek(pos - 5000) }
            IconBtn(if (playing) Ic.Pause else Ic.Play, { toggle() }, primary = true, size = 40, iconSize = 20)
            Chip("+5s", false) { seek(pos + 5000) }
            Chip("${speed}×", speed != 1f) { speed = when (speed) { 1f -> 1.5f; 1.5f -> 2f; 2f -> 0.5f; else -> 1f }; if (playing) rate() }
        }
    }
}

@Composable
private fun Picture(uri: Uri) {
    val ctx = LocalContext.current
    var z by remember { mutableFloatStateOf(1f) }; var x by remember { mutableFloatStateOf(0f) }; var y by remember { mutableFloatStateOf(0f) }
    val bmp by produceState<Bitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            try {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
                var s = 1; while (maxOf(o.outWidth, o.outHeight) / s > 2560) s *= 2
                ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s }) }
            } catch (e: Exception) { null }
        }
    }
    Box(Modifier.fillMaxSize().clipToBounds().pointerInput(Unit) { detectTransformGestures { _, pan, zoom, _ -> z = (z * zoom).coerceIn(1f, 10f); if (z == 1f) { x = 0f; y = 0f } else { x += pan.x; y += pan.y } } }, contentAlignment = Alignment.Center) {
        bmp?.let { b -> Image(b.asImageBitmap(), null, Modifier.fillMaxSize().graphicsLayer { scaleX = z; scaleY = z; translationX = x; translationY = y }) }
    }
}

@Composable
private fun Listing(uri: Uri, archive: Boolean) {
    val ctx = LocalContext.current; val p = LocalPal.current
    val text by produceState("Loading…", uri) {
        value = withContext(Dispatchers.IO) {
            try {
                if (archive) ZipFile(File(uri.path!!)).use { z -> z.entries().asSequence().take(600).joinToString("\n") { "${it.name}   ${if (it.isDirectory) "" else sizeText(it.size)}" } }
                else ctx.contentResolver.openInputStream(uri)!!.use { s -> val b = ByteArray(65536); var n = 0; while (n < b.size) { val r = s.read(b, n, b.size - n); if (r < 0) break; n += r }; String(b, 0, n) }
            } catch (e: Exception) { "Could not read this file: ${e.message}" }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(8.dp)) { Text(text, color = p.text, fontSize = 11.sp) }
}
