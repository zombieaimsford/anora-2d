package app.anora2d

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

class MediaItem(val uri: Uri, val name: String, val kind: Int, val size: Long, val durMs: Long, val folder: String, val date: Long, val w: Int, val h: Int)

/** Searchable list of the videos and pictures on the phone (needs the media permission; other file types go through "Browse files"). */
object DeviceMedia {
    fun permissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_IMAGES)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    fun granted(ctx: Context) = permissions().all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun query(ctx: Context, text: String, limit: Int = 600): List<MediaItem> {
        val out = ArrayList<MediaItem>()
        val like = "%" + text.replace("%", "").replace("_", "") + "%"
        fun run(base: Uri, kind: Int) {
            val vid = kind == LT.VIDEO
            val proj = if (vid) arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.Video.Media.DURATION,
                    MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT, MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                else arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED,
                    MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT, MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            try {
                ctx.contentResolver.query(base, proj, MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?", arrayOf(like), MediaStore.MediaColumns.DATE_ADDED + " DESC")?.use { c ->
                    var n = 0
                    while (c.moveToNext() && n < limit) {
                        val id = c.getLong(0)
                        val o = if (vid) 1 else 0
                        out.add(MediaItem(ContentUris.withAppendedId(base, id), c.getString(1) ?: "file", kind, c.getLong(2), if (vid) c.getLong(3) else 0L,
                            c.getString(6 + o) ?: "", c.getLong(3 + o) * 1000, c.getInt(4 + o), c.getInt(5 + o)))
                        n++
                    }
                }
            } catch (e: Exception) { }
        }
        run(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, LT.VIDEO)
        run(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, LT.IMAGE)
        return out.sortedByDescending { it.date }.take(limit)
    }
}

private fun durText(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }

@Composable
private fun Thumb(item: MediaItem) {
    val ctx = LocalContext.current; val pal = LocalPal.current
    val bmp by produceState<Bitmap?>(null, item.uri) {
        value = withContext(Dispatchers.IO) {
            try { if (Build.VERSION.SDK_INT >= 29) ctx.contentResolver.loadThumbnail(item.uri, android.util.Size(160, 160), null) else null } catch (e: Exception) { null }
        }
    }
    Box(Modifier.size(46.dp).clip(RoundedCornerShape(7.dp)).background(pal.bg), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Ico(if (item.kind == LT.VIDEO) Ic.Video else Ic.Image, pal.dim, 20.dp)
    }
}

/**
 * Media explorer: search bar + filters over the phone's videos and pictures, the project's own files, and a system picker for any other file type.
 * Tap items to select them, then import.
 */
@Composable
fun MediaPanel(ws: Workspace, onBrowse: () -> Unit, onImported: () -> Unit = {}) {
    val ctx = LocalContext.current; val pal = LocalPal.current
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableIntStateOf(0) }   // 0 all, 1 video, 2 image, 3 project
    var granted by remember { mutableStateOf(DeviceMedia.granted(ctx)) }
    var tick by remember { mutableIntStateOf(0) }
    val picked = remember { mutableStateListOf<Uri>() }
    var viewing by remember { mutableStateOf<MediaItem?>(null) }
    viewing?.let { v -> PreviewDialog(listOf(Viewable(v.uri, v.name, v.size)), 0) { viewing = null } }
    val req = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted = DeviceMedia.granted(ctx); tick++ }

    val device by produceState<List<MediaItem>>(emptyList(), query, granted, tick) {
        value = if (granted) { kotlinx.coroutines.delay(150); withContext(Dispatchers.IO) { DeviceMedia.query(ctx, query.trim()) } } else emptyList()
    }
    val projFiles = remember(query, tick, ws.rev) {
        val dirs = listOf(Repo.media(ctx, ws.project.id), Repo.exports(ctx))
        dirs.flatMap { d -> (d.listFiles() ?: emptyArray()).filter { it.isFile } }.filter { it.name.contains(query.trim(), true) }.sortedByDescending { it.lastModified() }
    }
    val shown = device.filter { filter == 0 || (filter == 1 && it.kind == LT.VIDEO) || (filter == 2 && it.kind == LT.IMAGE) }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        SearchField(query, { query = it }, "Search videos, pictures, project files", Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf("All", "Video", "Image", "Project").forEachIndexed { i, n -> Chip(n, filter == i) { filter = i } }
            Spacer(Modifier.weight(1f))
            Btn("All files…", { onBrowse(); onImported() })
        }
        if (picked.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Btn("Import ${picked.size}", { ws.importUris(picked.toList()); picked.clear(); onImported() }, primary = true)
            Btn("Clear", { picked.clear() })
            Dim("Several images of one type become a sequence.")
        }
        if (filter != 3 && !granted) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Dim("Allow access to photos and videos to browse and search them here. Nothing leaves your phone.")
                Btn("Allow access", { req.launch(DeviceMedia.permissions()) }, primary = true)
                Dim("Or use the folder button to pick any file (including EXR, .cube and models) with the system picker.")
            }
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            if (filter != 3) items(shown, key = { it.uri.toString() }) { m ->
                val sel = m.uri in picked
                Row(Modifier.fillMaxWidth().background(if (sel) pal.accent.copy(alpha = 0.16f) else Color.Transparent, RoundedCornerShape(9.dp))
                    .pressable({ if (sel) picked.remove(m.uri) else picked.add(m.uri) }).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Thumb(m); Spacer(Modifier.width(9.dp))
                    Column(Modifier.weight(1f)) {
                        Text(m.name, color = pal.text, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        Dim(listOfNotNull(if (m.kind == LT.VIDEO) durText(m.durMs) else null, if (m.w > 0) "${m.w}×${m.h}" else null, sizeText(m.size), m.folder.ifEmpty { null }).joinToString(" · "))
                    }
                    if (sel) Ico(Ic.Check, pal.accent, 16.dp)
                    IconBtn(Ic.Eye, { viewing = m }, size = 30, iconSize = 16)
                }
            }
            if (filter == 0 || filter == 3) {
                if (projFiles.isNotEmpty()) item { Dim("In this project / exports", Modifier.padding(top = 6.dp)) }
                items(projFiles, key = { "p" + it.path }) { f ->
                    val k = Media.kind(f)
                    Row(Modifier.fillMaxWidth().pressable({ if (k >= 0) { ws.importUris(listOf(Uri.fromFile(f))); onImported() } else ws.toast("${f.name}: not a video or picture") }).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(46.dp).background(pal.bg, RoundedCornerShape(7.dp)), contentAlignment = Alignment.Center) { Ico(if (k == LT.VIDEO) Ic.Video else if (k == LT.IMAGE) Ic.Image else Ic.File, pal.dim, 20.dp) }
                        Spacer(Modifier.width(9.dp))
                        Column(Modifier.weight(1f)) { Text(f.name, color = pal.text, fontSize = 12.sp, maxLines = 1); Dim(sizeText(f.length()) + " · " + DateFormat.getDateInstance(DateFormat.SHORT).format(Date(f.lastModified()))) }
                    }
                }
            }
            if (filter != 3 && granted && shown.isEmpty()) item { Dim(if (query.isBlank()) "No videos or pictures found." else "Nothing matches “$query”.") }
        }
    }
}
