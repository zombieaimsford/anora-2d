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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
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

private fun MediaItem.toEntry() = Entry(uri, name, kind, size, durMs, date, listOfNotNull(if (kind == LT.VIDEO) durText(durMs) else null, if (w > 0) "${w}×${h}" else null, sizeText(size), folder.ifEmpty { null }).joinToString(" · "))

private fun LazyGridScope.section(title: String, list: List<Entry>, picked: List<Uri>, active: Uri?, onTap: (Entry) -> Unit) {
    if (list.isEmpty()) return
    item(span = { GridItemSpan(maxLineSpan) }, key = "h$title") { Dim("$title · ${list.size}", Modifier.padding(top = 4.dp, start = 2.dp)) }
    gridItems(list, key = { it.uri.toString() }) { e -> EntryCell(e, e.uri in picked, e.uri == active) { onTap(e) } }
}

/**
 * Media explorer: search + filters, real thumbnails (first frame of every video), videos and pictures kept in separate sections, sorting by date / name / size / type,
 * and a resizable preview pane with its own timeline.  Tap a file to preview and select it, then import.
 */
@Composable
fun MediaPanel(ws: Workspace, onBrowse: () -> Unit, onImported: () -> Unit = {}) {
    val ctx = LocalContext.current; val pal = LocalPal.current
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableIntStateOf(0) }   // 0 all, 1 video, 2 image, 3 project
    var granted by remember { mutableStateOf(DeviceMedia.granted(ctx)) }
    var tick by remember { mutableIntStateOf(0) }
    var sort by remember { mutableStateOf(SortBy.DATE) }; var asc by remember { mutableStateOf(false) }
    val picked = remember { mutableStateListOf<Uri>() }
    var active by remember { mutableStateOf<Entry?>(null) }
    val req = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted = DeviceMedia.granted(ctx); tick++ }

    val device by produceState<List<MediaItem>>(emptyList(), query, granted, tick) {
        value = if (granted) { kotlinx.coroutines.delay(150); withContext(Dispatchers.IO) { DeviceMedia.query(ctx, query.trim()) } } else emptyList()
    }
    val projFiles = remember(query, tick, ws.rev) {
        val dirs = listOf(Repo.media(ctx, ws.project.id), Repo.exports(ctx))
        dirs.flatMap { d -> (d.listFiles() ?: emptyArray()).filter { it.isFile } }.filter { it.name.contains(query.trim(), true) }.map { fileEntry(it) }
    }
    val entries = remember(device) { device.map { it.toEntry() } }
    val vids = sortEntries(entries.filter { it.video }, sort, asc)
    val imgs = sortEntries(entries.filter { it.image }, sort, asc)
    val proj = sortEntries(projFiles, sort, asc)
    val toggle: (Entry) -> Unit = { e -> active = e; if (e.uri in picked) picked.remove(e.uri) else picked.add(e.uri) }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SearchField(query, { query = it }, "Search videos, pictures, project files", Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf("All", "Video", "Image", "Project").forEachIndexed { i, n -> Chip(n, filter == i) { filter = i } }
            Spacer(Modifier.weight(1f))
            Chip("Preview", PreviewPrefs.show) { PreviewPrefs.show = !PreviewPrefs.show }
            Btn("All files…", { onBrowse(); onImported() })
        }
        SortBar(sort, asc) { s, a -> sort = s; asc = a }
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
        PreviewSplit(Modifier.weight(1f).fillMaxWidth(), top = {
            LazyVerticalGrid(GridCells.Adaptive(92.dp), Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                if (filter == 0 || filter == 1) section("Videos", vids, picked, active?.uri, toggle)
                if (filter == 0 || filter == 2) section("Pictures", imgs, picked, active?.uri, toggle)
                if (filter == 0 || filter == 3) section("In this project / exports", proj, picked, active?.uri) { e -> if (e.kind >= 0) toggle(e) else ws.toast("${e.name}: not a video or picture") }
                if (filter != 3 && granted && vids.isEmpty() && imgs.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Dim(if (query.isBlank()) "No videos or pictures found." else "Nothing matches “$query”.") }
            }
        }, bottom = { PreviewPane(active, active?.uri in picked) { active?.let { a -> if (a.uri in picked) picked.remove(a.uri) else picked.add(a.uri) } } })
    }
}
