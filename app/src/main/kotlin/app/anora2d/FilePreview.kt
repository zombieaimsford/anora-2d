package app.anora2d

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import java.io.File

/** One file in the import browser (device media, project file or a file from the storage explorer). */
class Entry(val uri: Uri, val name: String, val kind: Int, val size: Long, val durMs: Long, val date: Long, val info: String = "") {
    val video get() = kind == LT.VIDEO
    val image get() = kind == LT.IMAGE
    val ext get() = name.substringAfterLast('.', "").lowercase()
}

enum class SortBy(val label: String) { DATE("Date"), NAME("Name"), SIZE("Size"), TYPE("Type") }

fun sortEntries(l: List<Entry>, by: SortBy, asc: Boolean): List<Entry> {
    val c: Comparator<Entry> = when (by) {
        SortBy.DATE -> compareBy { it.date }
        SortBy.NAME -> compareBy { it.name.lowercase() }
        SortBy.SIZE -> compareBy { it.size }
        SortBy.TYPE -> compareBy<Entry> { it.ext }.thenBy { it.name.lowercase() }
    }
    return l.sortedWith(if (asc) c else c.reversed())
}

fun fileEntry(f: File): Entry = Entry(Uri.fromFile(f), f.name, Media.kind(f), f.length(), 0L, f.lastModified())

fun durText(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

/** Thumbnails (first frame of a video, downsampled picture), cached in memory. */
object Thumbs {
    private val cache = object : android.util.LruCache<String, Bitmap>(24 * 1024 * 1024) { override fun sizeOf(k: String, v: Bitmap) = v.byteCount }

    fun load(ctx: Context, uri: Uri, video: Boolean, px: Int): Bitmap? {
        val key = "$uri@$px"; cache.get(key)?.let { return it }
        var b: Bitmap? = null
        try { if (Build.VERSION.SDK_INT >= 29 && uri.scheme == "content") b = ctx.contentResolver.loadThumbnail(uri, android.util.Size(px, px), null) } catch (e: Exception) { }
        if (b == null) b = if (video) VideoScrubber(ctx, uri).use { it.frame(0L, false, px) } else decode(ctx, uri, px)
        if (b != null) cache.put(key, b)
        return b
    }

    fun decode(ctx: Context, uri: Uri, maxPx: Int): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        var s = 1; while (max(o.outWidth, o.outHeight) / (s * 2) >= maxPx) s *= 2
        val o2 = BitmapFactory.Options().apply { inSampleSize = s }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o2) }
    } catch (e: Exception) { null }
    private fun max(a: Int, b: Int) = if (a > b) a else b
}

/** Random access to the frames of a video for thumbnails and the scrub bar.  [exact] = the real frame, otherwise the nearest key frame (much faster while dragging). */
class VideoScrubber(ctx: Context, uri: Uri) : java.io.Closeable {
    private val r = MediaMetadataRetriever()
    private var ok = false
    init { try { r.setDataSource(ctx, uri); ok = true } catch (e: Exception) { } }
    fun durationMs(): Long = if (!ok) 0L else try { r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L } catch (e: Exception) { 0L }
    fun frame(us: Long, exact: Boolean, maxPx: Int): Bitmap? {
        if (!ok) return null
        return try {
            val opt = if (exact) MediaMetadataRetriever.OPTION_CLOSEST else MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            val b = r.getFrameAtTime(us.coerceAtLeast(0L), opt) ?: r.getFrameAtTime(us.coerceAtLeast(0L)) ?: return null
            val m = maxOf(b.width, b.height)
            if (m <= maxPx) b else Bitmap.createScaledBitmap(b, b.width * maxPx / m, b.height * maxPx / m, true).also { if (it !== b) b.recycle() }
        } catch (e: Exception) { null }
    }
    override fun close() { try { r.release() } catch (e: Exception) { } }
}

@Composable
fun EntryThumb(e: Entry, px: Int, modifier: Modifier) {
    val ctx = LocalContext.current; val pal = LocalPal.current
    val bmp by produceState<Bitmap?>(null, e.uri) { value = if (e.kind >= 0) withContext(Dispatchers.IO) { Thumbs.load(ctx, e.uri, e.video, px) } else null }
    Box(modifier.background(pal.bg), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Ico(if (e.video) Ic.Video else if (e.image) Ic.Image else Ic.File, pal.dim, 22.dp)
        if (e.video && e.durMs > 0) Text(durText(e.durMs), color = Color.White, fontSize = 9.sp, modifier = Modifier.align(Alignment.BottomEnd).padding(2.dp).background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(4.dp)).padding(horizontal = 3.dp))
    }
}

/** Grid tile: real thumbnail (first frame for a video), name, check when selected, outline when it is the one being previewed. */
@Composable
fun EntryCell(e: Entry, selected: Boolean, active: Boolean, onTap: () -> Unit) {
    val pal = LocalPal.current; val sh = RoundedCornerShape(9.dp)
    Column(Modifier.clip(sh).background(if (selected) pal.accent.copy(alpha = 0.18f) else Color.Transparent).border(if (active) 1.5.dp else 0.dp, if (active) pal.accent else Color.Transparent, sh).pressable(onTap).padding(3.dp)) {
        Box {
            EntryThumb(e, 256, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(7.dp)))
            if (e.video) Ico(Ic.Video, Color.White, 13.dp, Modifier.align(Alignment.TopStart).padding(3.dp))
            if (selected) Box(Modifier.align(Alignment.TopEnd).padding(3.dp).size(18.dp).background(pal.accent, RoundedCornerShape(9.dp)), contentAlignment = Alignment.Center) { Ico(Ic.Check, Color.White, 12.dp) }
        }
        Text(e.name, color = pal.text, fontSize = 10.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
fun SortBar(by: SortBy, asc: Boolean, onChange: (SortBy, Boolean) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        Dim("Sort")
        SortBy.values().forEach { s -> Chip(s.label + if (s == by) (if (asc) " ↑" else " ↓") else "", s == by) { if (s == by) onChange(s, !asc) else onChange(s, s == SortBy.NAME || s == SortBy.TYPE) } }
    }
}

/** Remembered share of the import window used by the preview pane; shared by both tabs. */
object PreviewPrefs { var frac by mutableFloatStateOf(0.42f); var show by mutableStateOf(true) }

/** List on top, draggable divider, preview below.  Drag the bar to resize; the pane can be hidden with the Preview chip. */
@Composable
fun PreviewSplit(modifier: Modifier, top: @Composable () -> Unit, bottom: @Composable () -> Unit) {
    val pal = LocalPal.current
    BoxWithConstraints(modifier) {
        val total = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(if (PreviewPrefs.show) 1f - PreviewPrefs.frac else 1f)) { top() }
            if (PreviewPrefs.show) {
                Box(Modifier.fillMaxWidth().height(20.dp).pointerInput(Unit) { detectVerticalDragGestures { ch, dy -> ch.consume(); PreviewPrefs.frac = (PreviewPrefs.frac - dy / total).coerceIn(0.15f, 0.8f) } }, contentAlignment = Alignment.Center) {
                    Box(Modifier.width(48.dp).height(4.dp).background(pal.dim, RoundedCornerShape(2.dp)))
                }
                Box(Modifier.weight(PreviewPrefs.frac).fillMaxWidth().background(pal.bg, RoundedCornerShape(10.dp))) { bottom() }
            }
        }
    }
}

/** Preview of the tapped file: a picture, or a video frame with its own timeline to look at the start, middle, end or anywhere. */
@Composable
fun PreviewPane(t: Entry?, selected: Boolean, onToggle: () -> Unit) {
    val ctx = LocalContext.current; val pal = LocalPal.current
    if (t == null) { Box(Modifier.fillMaxSize().padding(10.dp), contentAlignment = Alignment.Center) { Dim("Tap a file to preview it here. For videos, drag the bar to look anywhere inside before you import.") }; return }
    var pos by remember(t.uri) { mutableFloatStateOf(0f) }
    var frame by remember(t.uri) { mutableStateOf<Bitmap?>(null) }
    var dur by remember(t.uri) { mutableLongStateOf(t.durMs) }
    val req = remember(t.uri) { Channel<Pair<Float, Boolean>>(Channel.CONFLATED) }
    LaunchedEffect(t.uri) {
        withContext(Dispatchers.IO) {
            if (t.video) {
                VideoScrubber(ctx, t.uri).use { sc ->
                    if (dur <= 0) dur = sc.durationMs()
                    frame = sc.frame(0L, true, 1000)
                    for ((p, exact) in req) frame = sc.frame((p * dur * 1000f).toLong(), exact, 1000) ?: frame
                }
            } else frame = Thumbs.decode(ctx, t.uri, 1400)
        }
    }
    Column(Modifier.fillMaxSize().padding(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color.Black), contentAlignment = Alignment.Center) {
            val b = frame
            if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) else Dim("Loading…")
        }
        if (t.video) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(durText((pos * dur).toLong()), color = pal.text, fontSize = 10.sp)
                Slider(pos, { pos = it; req.trySend(pos to false) }, Modifier.weight(1f).height(24.dp), onValueChangeFinished = { req.trySend(pos to true) },
                    colors = SliderDefaults.colors(thumbColor = pal.accent, activeTrackColor = pal.accent, inactiveTrackColor = pal.surfaceHi))
                Text(durText(dur), color = pal.dim, fontSize = 10.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Chip("Start", false) { pos = 0f; req.trySend(0f to true) }; Chip("Middle", false) { pos = 0.5f; req.trySend(0.5f to true) }; Chip("End", false) { pos = 0.98f; req.trySend(0.98f to true) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.weight(1f)) { Text(t.name, color = pal.text, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1); Dim(t.info) }
            Btn(if (selected) "✓ Selected" else "Select", onToggle, primary = !selected)
        }
    }
}
