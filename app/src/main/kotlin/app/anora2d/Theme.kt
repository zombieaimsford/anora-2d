package app.anora2d

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity

class Palette(val name: String, val bg: Color, val surface: Color, val surfaceHi: Color, val accent: Color, val accent2: Color, val text: Color, val dim: Color)

val PALETTES = listOf(
    Palette("Frost", Color(0xFF080A0B), Color(0xFF111517), Color(0xFF1A2023), Color(0xFF3DDC97), Color(0xFF9BF2CB), Color(0xFFEEF4F1), Color(0xFF7F8B87)),
    Palette("Midnight", Color(0xFF07090F), Color(0xFF12151F), Color(0xFF1B2030), Color(0xFF2F6BFF), Color(0xFF63E6BE), Color(0xFFF2F5FF), Color(0xFF8B93A7)),
    Palette("Neon", Color(0xFF0A0709), Color(0xFF181015), Color(0xFF241820), Color(0xFFFF4FB8), Color(0xFFFFB3E0), Color(0xFFFFF1F8), Color(0xFFA08493)),
    Palette("Violet", Color(0xFF09070F), Color(0xFF16121F), Color(0xFF211B30), Color(0xFF9B5CFF), Color(0xFFD8B4FE), Color(0xFFF6F0FF), Color(0xFF9A8FB3)),
    Palette("Amber", Color(0xFF0B0805), Color(0xFF1A140D), Color(0xFF271E13), Color(0xFFFFA726), Color(0xFFFFD699), Color(0xFFFFF7EB), Color(0xFFA89A86)),
    Palette("Mono", Color(0xFF0A0A0A), Color(0xFF171717), Color(0xFF232323), Color(0xFFE8E8E8), Color(0xFF9E9E9E), Color(0xFFFFFFFF), Color(0xFF8A8A8A)),
)

object Prefs {
    private lateinit var sp: SharedPreferences
    var theme by mutableIntStateOf(0)
    var fontScale by mutableFloatStateOf(1f)
    var btnScale by mutableFloatStateOf(1f)    // buttons and icons only
    var hintScale by mutableFloatStateOf(1f)   // smallest hint text
    var uiScale by mutableFloatStateOf(0.9f)   // overall size of buttons, sliders and panels
    var dockFrac by mutableFloatStateOf(0.36f) // landscape: width share of the inspector dock
    var dockFracP by mutableFloatStateOf(0.40f) // portrait: height share of the inspector dock
    var tlFrac by mutableFloatStateOf(0.26f)   // height share of the timeline
    var quality by mutableIntStateOf(0)        // 0 auto, 1 low, 2 medium, 3 high
    var threads by mutableIntStateOf(0)        // 0 auto
    var cacheMb by mutableIntStateOf(256)
    var defCodec by mutableStateOf("avc")
    var defBitrate by mutableIntStateOf(12)    // Mbps
    var defFps by mutableIntStateOf(30)
    var animations by mutableStateOf(true)
    var showScopes by mutableStateOf(true)
    var autosave by mutableStateOf(true)
    var aiDepth by mutableStateOf(true)         // Depth Anything V2 Small for depth of field
    var showHud by mutableStateOf(false)        // phone health read-out over the viewer
    var exposure by mutableFloatStateOf(0f)    // EXR/HDR preview exposure (stops)
    val rects = mutableStateMapOf<String, List<Float>>()   // free panel rectangles (fractions of the work area), per orientation
    private val DEF = mapOf(
        "L_left" to listOf(0f, 0f, 0.2f, 0.7f), "L_view" to listOf(0.205f, 0f, 0.59f, 0.7f), "L_right" to listOf(0.8f, 0f, 0.2f, 0.7f), "L_time" to listOf(0f, 0.705f, 1f, 0.295f),
        "P_view" to listOf(0f, 0f, 1f, 0.36f), "P_left" to listOf(0f, 0.365f, 0.4f, 0.33f), "P_right" to listOf(0.405f, 0.365f, 0.595f, 0.33f), "P_time" to listOf(0f, 0.7f, 1f, 0.3f))
    fun rect(id: String, land: Boolean): List<Float> { val k = (if (land) "L_" else "P_") + id; return rects[k] ?: DEF[k] ?: listOf(0f, 0f, 0.5f, 0.5f) }
    fun resize(id: String, land: Boolean, l: Boolean, t: Boolean, r: Boolean, b: Boolean, dx: Float, dy: Float) {
        val c = rect(id, land); var x = c[0]; var y = c[1]; var w = c[2]; var h = c[3]; val mn = 0.12f
        if (l) { val nx = (x + dx).coerceIn(0f, x + w - mn); w += x - nx; x = nx }
        if (r) w = (w + dx).coerceIn(mn, 1f - x)
        if (t) { val ny = (y + dy).coerceIn(0f, y + h - mn); h += y - ny; y = ny }
        if (b) h = (h + dy).coerceIn(mn, 1f - y)
        rects[(if (land) "L_" else "P_") + id] = listOf(x, y, w, h)
    }
    var tier = 1                                // measured at start: 0 slow .. 2 fast

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("anora", Context.MODE_PRIVATE)
        theme = sp.getInt("theme", 0).coerceIn(0, PALETTES.size - 1); fontScale = sp.getFloat("font", 1f); quality = sp.getInt("quality", 0); threads = sp.getInt("threads", 0)
        uiScale = sp.getFloat("ui", 0.9f); btnScale = sp.getFloat("btn", 1f); hintScale = sp.getFloat("hint", 1f); dockFrac = sp.getFloat("dockF", 0.36f); dockFracP = sp.getFloat("dockFP", 0.40f); tlFrac = sp.getFloat("tlF", 0.26f)
        cacheMb = sp.getInt("cache", defaultCache(ctx)); showHud = sp.getBoolean("hud", false); defCodec = sp.getString("codec", "avc") ?: "avc"; defBitrate = sp.getInt("br", 12); defFps = sp.getInt("fps", 30)
        animations = sp.getBoolean("anim", true); showScopes = sp.getBoolean("scopes", true); autosave = sp.getBoolean("autosave", true); aiDepth = sp.getBoolean("aidepth", true); exposure = sp.getFloat("exposure", 0f)
        rects.clear(); (sp.getString("rects", "") ?: "").split("|").forEach { e -> val kv = e.split("="); if (kv.size == 2) { val v = kv[1].split(",").mapNotNull { it.toFloatOrNull() }; if (v.size == 4) rects[kv[0]] = v } }
    }
    fun save() {
        sp.edit().putInt("theme", theme).putFloat("font", fontScale).putInt("quality", quality).putInt("threads", threads).putInt("cache", cacheMb)
            .putFloat("ui", uiScale).putFloat("btn", btnScale).putFloat("hint", hintScale).putFloat("dockF", dockFrac).putFloat("dockFP", dockFracP).putFloat("tlF", tlFrac)
            .putString("codec", defCodec).putInt("br", defBitrate).putInt("fps", defFps).putBoolean("anim", animations).putBoolean("scopes", showScopes)
            .putBoolean("hud", showHud).putBoolean("aidepth", aiDepth).putBoolean("autosave", autosave).putFloat("exposure", exposure)
            .putString("rects", rects.entries.joinToString("|") { it.key + "=" + it.value.joinToString(",") }).apply()
    }
    /** Frame cache default: a tenth of the phone's RAM, between 256 and 768 MB (the cache now also holds finished keyer / effect results). */
    private fun defaultCache(ctx: Context): Int {
        val mi = android.app.ActivityManager.MemoryInfo(); (ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(mi)
        return ((mi.totalMem / 1048576L / 10).toInt() / 32 * 32).coerceIn(256, 768)
    }
    fun resetLayout() { dockFrac = 0.36f; dockFracP = 0.40f; tlFrac = 0.26f; rects.clear(); save() }
}

val LocalPal = staticCompositionLocalOf { PALETTES[0] }

@Composable
fun AnoraTheme(content: @Composable () -> Unit) {
    val t = PALETTES[Prefs.theme.coerceIn(0, PALETTES.size - 1)]
    val dur = if (Prefs.animations) 400 else 0
    val bg by animateColorAsState(t.bg, tween(dur), label = "bg")
    val su by animateColorAsState(t.surface, tween(dur), label = "su")
    val sh by animateColorAsState(t.surfaceHi, tween(dur), label = "sh")
    val ac by animateColorAsState(t.accent, tween(dur), label = "ac")
    val a2 by animateColorAsState(t.accent2, tween(dur), label = "a2")
    val tx by animateColorAsState(t.text, tween(dur), label = "tx")
    val di by animateColorAsState(t.dim, tween(dur), label = "di")
    val pal = Palette(t.name, bg, su, sh, ac, a2, tx, di)
    val d = LocalDensity.current
    val scheme = darkColorScheme(primary = ac, onPrimary = bg, secondary = a2, background = bg, onBackground = tx, surface = su, onSurface = tx,
        surfaceVariant = sh, onSurfaceVariant = di, outline = di)
    CompositionLocalProvider(LocalPal provides pal, LocalDensity provides Density(d.density * Prefs.uiScale.coerceIn(0.3f, 1.4f), Prefs.fontScale.coerceIn(0.4f, 1.6f))) {
        MaterialTheme(colorScheme = scheme) { Box(Modifier.fillMaxSize().background(bg)) { content() } }
    }
}

@Composable
fun Modifier.pressable(onClick: () -> Unit, enabled: Boolean = true): Modifier {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed && Prefs.animations) 0.95f else 1f, spring(dampingRatio = 0.6f, stiffness = 700f), label = "press")
    return this.scale(s).alpha(if (enabled) 1f else 0.38f).clickable(interactionSource = src, indication = null, enabled = enabled, onClick = onClick)
}

/** Frosted surface: soft vertical gradient with a faint light rim. */
@Composable
fun Glass(modifier: Modifier = Modifier, corner: Int = 14, glow: Boolean = false, content: @Composable BoxScope.() -> Unit) {
    val p = LocalPal.current
    val shape = RoundedCornerShape(minOf(corner, 16).dp)
    val bg = if (glow) Brush.horizontalGradient(listOf(p.accent.copy(alpha = 0.30f), p.accent.copy(alpha = 0.10f)))
             else Brush.verticalGradient(listOf(p.surfaceHi, p.surface))
    Box(modifier.background(bg, shape).border(BorderStroke(1.dp, if (glow) p.accent.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.06f)), shape), content = content)
}

@Composable
fun Btn(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, primary: Boolean = false, enabled: Boolean = true) {
    val p = LocalPal.current
    val shape = RoundedCornerShape(8.dp)
    val bs = Prefs.btnScale
    Box(modifier.background(if (primary) p.accent else p.surfaceHi, shape).border(1.dp, Color.White.copy(alpha = if (primary) 0f else 0.07f), shape)
        .pressable(onClick, enabled).padding(horizontal = (11 * bs).dp, vertical = (7 * bs).dp), contentAlignment = Alignment.Center) {
        Text(text, color = if (primary) p.bg else p.text, fontWeight = FontWeight.SemiBold, fontSize = (12 * bs).sp, maxLines = 1)
    }
}

/** Compact square icon button for toolbars. */
@Composable
fun IconBtn(ic: Ic, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, active: Boolean = false, primary: Boolean = false, size: Int = 30, iconSize: Int = 17) {
    val p = LocalPal.current
    val shape = RoundedCornerShape(8.dp)
    val bg = if (primary) p.accent else if (active) p.accent.copy(alpha = 0.22f) else Color.Transparent
    val tint = if (primary) p.bg else if (active) p.accent else p.text
    val bs = Prefs.btnScale
    Box(modifier.size((size * bs).dp).background(bg, shape).pressable(onClick, enabled), contentAlignment = Alignment.Center) { Ico(ic, tint, (iconSize * bs).dp) }
}

@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    val p = LocalPal.current
    val bg by animateColorAsState(if (selected) p.accent else p.surfaceHi, tween(180), label = "chip")
    val bs = Prefs.btnScale
    Box(Modifier.background(bg, RoundedCornerShape(7.dp)).pressable(onClick).padding(horizontal = (10 * bs).dp, vertical = (5 * bs).dp)) {
        Text(text, color = if (selected) p.bg else p.text, fontSize = (11.5 * bs).sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
fun Dim(text: String, modifier: Modifier = Modifier) = Text(text, color = LocalPal.current.dim, fontSize = (8.5f * Prefs.hintScale).sp, lineHeight = (11f * Prefs.hintScale).sp, modifier = modifier)

@Composable
fun Title(text: String, modifier: Modifier = Modifier) = Text(text, color = LocalPal.current.text, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = modifier)

/** Thin professional slider: 4dp track, small thumb, drag anywhere on the row. */
@Composable
fun SlimSlider(value: Float, min: Float, max: Float, onChange: (Float) -> Unit, onDone: () -> Unit = {}, step: Float = 0f, modifier: Modifier = Modifier, height: Int = 22) {
    val p = LocalPal.current
    val cb = rememberUpdatedState(onChange); val dn = rememberUpdatedState(onDone)
    var w by remember { mutableFloatStateOf(1f) }
    fun at(x: Float): Float {
        var v = min + (x / w).coerceIn(0f, 1f) * (max - min)
        if (step >= 1f) v = min + Math.round((v - min) / step) * step
        return v.coerceIn(min, max)
    }
    val frac = if (max > min) ((value - min) / (max - min)).coerceIn(0f, 1f) else 0f
    Box(modifier.height(height.dp).fillMaxWidth()
        .pointerInput(min, max, step) { detectTapGestures { o -> w = size.width.toFloat(); cb.value(at(o.x)); dn.value() } }
        .pointerInput(min, max, step) { detectHorizontalDragGestures(onDragStart = { o -> w = size.width.toFloat(); cb.value(at(o.x)) }, onDragEnd = { dn.value() }, onDragCancel = { dn.value() }) { ch, _ -> w = size.width.toFloat(); cb.value(at(ch.position.x)); ch.consume() } },
        contentAlignment = Alignment.CenterStart) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val cy = size.height / 2f; val th = 3.dp.toPx(); val r = 6.dp.toPx(); val x = r + (size.width - 2 * r) * frac
            drawRoundRect(p.surfaceHi, Offset(0f, cy - th / 2), androidx.compose.ui.geometry.Size(size.width, th), androidx.compose.ui.geometry.CornerRadius(th))
            drawRoundRect(p.accent, Offset(0f, cy - th / 2), androidx.compose.ui.geometry.Size(x, th), androidx.compose.ui.geometry.CornerRadius(th))
            drawCircle(p.text, r, Offset(x, cy)); drawCircle(p.accent, r - 2.5.dp.toPx(), Offset(x, cy))
        }
    }
}

/** Nice step for a range: about 1/100 of it, rounded to 1, 2 or 5 x 10^n. */
private fun niceStep(range: Float): Float {
    val raw = (range / 100f).coerceAtLeast(1e-6f); val e = Math.pow(10.0, Math.floor(Math.log10(raw.toDouble()))).toFloat(); val m = raw / e
    return (if (m < 1.5f) 1f else if (m < 3.5f) 2f else if (m < 7.5f) 5f else 10f) * e
}
private fun fmtNum(v: Float, step: Float): String {
    val d = if (step >= 1f && step % 1f == 0f) 0 else Math.ceil(-Math.log10(step.toDouble())).toInt().coerceIn(2, 4)
    return if (d == 0) Math.round(v).toString() else "%.${d}f".format(v)
}

/** Press-and-hold stepper button: one step on tap, then repeats and speeds up while held. */
@Composable
private fun StepBtn(ic: Ic, dir: Int, cur: () -> Float, min: Float, max: Float, st: Float, onChange: (Float) -> Unit, onDone: () -> Unit) {
    val p = LocalPal.current; val scope = rememberCoroutineScope()
    val cb = rememberUpdatedState(onChange); val dn = rememberUpdatedState(onDone); val cv = rememberUpdatedState(cur)
    Box(Modifier.size((30 * Prefs.btnScale).dp, (28 * Prefs.btnScale).dp).pointerInput(min, max, st) {
        awaitEachGesture {
            val d = awaitFirstDown(); d.consume()
            var acc = cv.value()
            fun go(mult: Int) {
                acc = (Math.round((acc + dir * st * mult - min) / st) * st + min).coerceIn(min, max)
                acc = Math.round(acc * 10000f) / 10000f; cb.value(acc)
            }
            go(1)
            val job = scope.launch { delay(380); var n = 0; while (true) { n++; go(if (n > 45) 10 else if (n > 22) 4 else 1); delay(if (n < 10) 110L else 45L) } }
            waitForUpOrCancellation(); job.cancel(); dn.value()
        }
    }, contentAlignment = Alignment.Center) { Ico(ic, p.text, 15.dp) }
}

/** Numeric picker: − value +. Hold − / + to change fast; tap the number to type an exact value (decimals allowed). */
@Composable
fun LSlider(label: String, value: Float, min: Float, max: Float, onChange: (Float) -> Unit, onDone: () -> Unit = {}, step: Float = 0f,
            extra: @Composable () -> Unit = {}) {
    val p = LocalPal.current
    val st = if (step > 0f) step else niceStep(max - min)
    var edit by remember { mutableStateOf<String?>(null) }
    val shape = RoundedCornerShape(8.dp)
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) { Text(label, color = p.dim, fontSize = 10.sp, modifier = Modifier.weight(1f), maxLines = 1); extra() }
        Row(Modifier.fillMaxWidth().background(p.surfaceHi, shape).border(1.dp, Color.White.copy(alpha = 0.07f), shape), verticalAlignment = Alignment.CenterVertically) {
            StepBtn(Ic.Minus, -1, { value }, min, max, st, onChange, onDone)
            Box(Modifier.weight(1f).height((28 * Prefs.btnScale).dp).background(p.surface).pressable({ edit = fmtNum(value, st) }), contentAlignment = Alignment.Center) {
                Text(fmtNum(value, st), color = p.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
            StepBtn(Ic.Plus, 1, { value }, min, max, st, onChange, onDone)
        }
    }
    edit?.let { t0 ->
        var t by remember { mutableStateOf(t0) }
        val parsed = t.trim().replace(',', '.').toFloatOrNull()
        fun ok() { if (parsed != null) { onChange(parsed.coerceIn(min, max)); onDone() }; edit = null }
        AlertDialog(onDismissRequest = { edit = null }, containerColor = p.surface, title = { Title(label) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(t, { t = it.filter { c -> c.isDigit() || c == '.' || c == ',' || c == '-' } }, singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Text, imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { ok() }), modifier = Modifier.fillMaxWidth())
                Dim("Range ${fmtNum(min, st)} to ${fmtNum(max, st)}. Decimals are fine.")
            } },
            confirmButton = { Btn("Set", { ok() }, primary = true, enabled = parsed != null) }, dismissButton = { Btn("Cancel", { edit = null }) })
    }
}

@Composable
fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    val p = LocalPal.current
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = p.text, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
        Box(Modifier.size(34.dp, 20.dp).background(if (value) p.accent else p.surfaceHi, RoundedCornerShape(10.dp)).pressable({ onChange(!value) }).padding(2.dp)) {
            Box(Modifier.align(if (value) Alignment.CenterEnd else Alignment.CenterStart).size(16.dp).background(if (value) p.bg else p.dim, CircleShape))
        }
    }
}

@Composable
fun Dot(color: Color, size: Int = 10) = Box(Modifier.size(size.dp).background(color, CircleShape))

/** Draggable divider between two resizable regions. vertical = the bar is a vertical line (drag left/right). */
@Composable
fun Splitter(vertical: Boolean, onDrag: (Float) -> Unit, onDone: () -> Unit = {}) {
    val p = LocalPal.current
    val m = if (vertical) Modifier.width(12.dp).fillMaxHeight() else Modifier.height(12.dp).fillMaxWidth()
    Box(m.pointerInput(vertical) { detectDragGestures(onDragEnd = onDone, onDragCancel = onDone) { ch, d -> ch.consume(); onDrag(if (vertical) d.x else d.y) } }, contentAlignment = Alignment.Center) {
        Box((if (vertical) Modifier.width(3.dp).height(36.dp) else Modifier.height(3.dp).width(36.dp)).background(p.dim.copy(alpha = 0.55f), RoundedCornerShape(2.dp)))
    }
}

@Composable
fun SearchField(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier) {
    val p = LocalPal.current
    Row(modifier.background(p.surfaceHi, RoundedCornerShape(9.dp)).border(1.dp, Color.White.copy(alpha = 0.07f), RoundedCornerShape(9.dp)).padding(horizontal = 9.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Ico(Ic.Search, p.dim, 15.dp)
        Spacer(Modifier.width(7.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(hint, color = p.dim, fontSize = 12.5.sp)
            androidx.compose.foundation.text.BasicTextField(value, onChange, singleLine = true, textStyle = androidx.compose.ui.text.TextStyle(color = p.text, fontSize = 12.5.sp),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(p.accent), modifier = Modifier.fillMaxWidth())
        }
        if (value.isNotEmpty()) IconBtn(Ic.Close, { onChange("") }, size = 18, iconSize = 12)
    }
}
