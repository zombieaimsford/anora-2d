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
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity

class Palette(val name: String, val bg: Color, val surface: Color, val surfaceHi: Color, val accent: Color, val accent2: Color, val text: Color, val dim: Color)

val PALETTES = listOf(
    Palette("Midnight", Color(0xFF07090F), Color(0xFF12151F), Color(0xFF1B2030), Color(0xFF2F6BFF), Color(0xFF63E6BE), Color(0xFFF2F5FF), Color(0xFF8B93A7)),
    Palette("Neon", Color(0xFF0A0709), Color(0xFF181015), Color(0xFF241820), Color(0xFFFF4FB8), Color(0xFFFFB3E0), Color(0xFFFFF1F8), Color(0xFFA08493)),
    Palette("Emerald", Color(0xFF060A08), Color(0xFF101813), Color(0xFF18241C), Color(0xFF22D37A), Color(0xFFA7F3D0), Color(0xFFEFFFF6), Color(0xFF86A394)),
    Palette("Violet", Color(0xFF09070F), Color(0xFF16121F), Color(0xFF211B30), Color(0xFF9B5CFF), Color(0xFFD8B4FE), Color(0xFFF6F0FF), Color(0xFF9A8FB3)),
    Palette("Amber", Color(0xFF0B0805), Color(0xFF1A140D), Color(0xFF271E13), Color(0xFFFFA726), Color(0xFFFFD699), Color(0xFFFFF7EB), Color(0xFFA89A86)),
    Palette("Mono", Color(0xFF0A0A0A), Color(0xFF171717), Color(0xFF232323), Color(0xFFE8E8E8), Color(0xFF9E9E9E), Color(0xFFFFFFFF), Color(0xFF8A8A8A)),
)

object Prefs {
    private lateinit var sp: SharedPreferences
    var theme by mutableIntStateOf(0)
    var fontScale by mutableFloatStateOf(1f)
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
    var exposure by mutableFloatStateOf(0f)    // EXR/HDR preview exposure (stops)
    var tier = 1                                // measured at start: 0 slow .. 2 fast

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("anora", Context.MODE_PRIVATE)
        theme = sp.getInt("theme", 0); fontScale = sp.getFloat("font", 1f); quality = sp.getInt("quality", 0); threads = sp.getInt("threads", 0)
        cacheMb = sp.getInt("cache", 256); defCodec = sp.getString("codec", "avc") ?: "avc"; defBitrate = sp.getInt("br", 12); defFps = sp.getInt("fps", 30)
        animations = sp.getBoolean("anim", true); showScopes = sp.getBoolean("scopes", true); autosave = sp.getBoolean("autosave", true); exposure = sp.getFloat("exposure", 0f); aiDepth = sp.getBoolean("aidepth", true)
    }
    fun save() {
        sp.edit().putInt("theme", theme).putFloat("font", fontScale).putInt("quality", quality).putInt("threads", threads).putInt("cache", cacheMb)
            .putString("codec", defCodec).putInt("br", defBitrate).putInt("fps", defFps).putBoolean("anim", animations).putBoolean("scopes", showScopes)
            .putBoolean("aidepth", aiDepth).putBoolean("autosave", autosave).putFloat("exposure", exposure).apply()
    }
}

val LocalPal = staticCompositionLocalOf { PALETTES[0] }

@Composable
fun AnoraTheme(content: @Composable () -> Unit) {
    val t = PALETTES[Prefs.theme.coerceIn(0, PALETTES.size - 1)]
    val dur = if (Prefs.animations) 500 else 0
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
    CompositionLocalProvider(LocalPal provides pal, LocalDensity provides Density(d.density, Prefs.fontScale)) {
        MaterialTheme(colorScheme = scheme) { Box(Modifier.fillMaxSize().background(bg)) { content() } }
    }
}

@Composable
fun Modifier.pressable(onClick: () -> Unit, enabled: Boolean = true): Modifier {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed && Prefs.animations) 0.94f else 1f, spring(dampingRatio = 0.5f, stiffness = 600f), label = "press")
    return this.scale(s).alpha(if (enabled) 1f else 0.4f).clickable(interactionSource = src, indication = null, enabled = enabled, onClick = onClick)
}

@Composable
fun Glass(modifier: Modifier = Modifier, corner: Int = 24, glow: Boolean = false, content: @Composable BoxScope.() -> Unit) {
    val p = LocalPal.current
    val shape = RoundedCornerShape(corner.dp)
    val bg = if (glow) Brush.horizontalGradient(listOf(p.accent.copy(alpha = 0.85f), p.accent.copy(alpha = 0.35f)))
             else Brush.verticalGradient(listOf(p.surfaceHi, p.surface))
    Box(modifier.background(bg, shape).border(BorderStroke(1.dp, if (glow) p.accent2.copy(alpha = 0.5f) else Color.White.copy(alpha = 0.07f)), shape), content = content)
}

@Composable
fun Btn(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, primary: Boolean = false, enabled: Boolean = true) {
    val p = LocalPal.current
    val shape = RoundedCornerShape(50)
    Box(modifier.background(if (primary) p.accent else p.surfaceHi, shape).border(1.dp, Color.White.copy(alpha = 0.08f), shape)
        .pressable(onClick, enabled).padding(horizontal = 16.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
        Text(text, color = if (primary) p.bg else p.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1)
    }
}

@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    val p = LocalPal.current
    val bg by animateColorAsState(if (selected) p.accent else p.surfaceHi, tween(200), label = "chip")
    Box(Modifier.background(bg, RoundedCornerShape(50)).pressable(onClick).padding(horizontal = 14.dp, vertical = 8.dp)) {
        Text(text, color = if (selected) p.bg else p.text, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
fun Dim(text: String, modifier: Modifier = Modifier) = Text(text, color = LocalPal.current.dim, fontSize = 12.sp, modifier = modifier)

@Composable
fun Title(text: String, modifier: Modifier = Modifier) = Text(text, color = LocalPal.current.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = modifier)

@Composable
fun LSlider(label: String, value: Float, min: Float, max: Float, onChange: (Float) -> Unit, onDone: () -> Unit = {}, step: Float = 0f,
            extra: @Composable () -> Unit = {}) {
    val p = LocalPal.current
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = p.dim, fontSize = 12.sp, modifier = Modifier.weight(1f))
            Text(if (step >= 1f) value.toInt().toString() else "%.3f".format(value), color = p.text, fontSize = 12.sp)
            extra()
        }
        val steps = if (step >= 1f) ((max - min) / step).toInt() - 1 else 0
        Slider(value = value.coerceIn(min, max), onValueChange = onChange, onValueChangeFinished = onDone, valueRange = min..max, steps = steps.coerceAtLeast(0),
            colors = SliderDefaults.colors(thumbColor = p.accent, activeTrackColor = p.accent, inactiveTrackColor = p.surfaceHi))
    }
}

@Composable
fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    val p = LocalPal.current
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = p.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Switch(checked = value, onCheckedChange = onChange, colors = SwitchDefaults.colors(checkedTrackColor = p.accent, checkedThumbColor = p.bg))
    }
}

@Composable
fun Dot(color: Color, size: Int = 10) = Box(Modifier.size(size.dp).background(color, CircleShape))
