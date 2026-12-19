package app.anora2d

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/** Floating, draggable, resizable window that sits above the interface without dimming it, so the picture stays visible while adjusting. */
@Composable
fun PopupWindow(title: String, cw: Float, ch: Float, w0: Int, h0: Int, slot: Int, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val pal = LocalPal.current; val dn = LocalDensity.current
    var w by remember { mutableFloatStateOf(w0.toFloat()) }; var h by remember { mutableFloatStateOf(h0.toFloat()) }
    var off by remember { mutableStateOf(androidx.compose.ui.geometry.Offset(cw - with(dn) { w0.dp.toPx() } - 8f - slot * 24f, ch - with(dn) { h0.dp.toPx() } - 8f - slot * 24f)) }
    var folded by remember { mutableStateOf(false) }
    var ghost by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.offset { IntOffset(off.x.roundToInt(), off.y.roundToInt()) }.width(w.dp).then(if (folded) Modifier else Modifier.height(h.dp))
        .alpha(if (ghost) 0.45f else 0.97f).background(pal.surface, shape).border(1.dp, pal.accent.copy(alpha = 0.45f), shape).clip(shape)) {
        Row(Modifier.fillMaxWidth().height(32.dp).background(pal.surfaceHi).pointerInput(cw, ch) {
            detectDragGestures { c, d -> c.consume(); off = androidx.compose.ui.geometry.Offset((off.x + d.x).coerceIn(0f, (cw - 60f).coerceAtLeast(0f)), (off.y + d.y).coerceIn(0f, (ch - 40f).coerceAtLeast(0f))) }
        }.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = pal.text, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1)
            IconBtn(if (ghost) Ic.EyeOff else Ic.Eye, { ghost = !ghost }, size = 24, iconSize = 14, active = ghost)
            IconBtn(if (folded) Ic.Down else Ic.Up, { folded = !folded }, size = 24, iconSize = 14)
            IconBtn(Ic.Close, onClose, size = 24, iconSize = 14)
        }
        if (!folded) Box(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
            Box(Modifier.align(Alignment.BottomEnd).size(26.dp).pointerInput(Unit) {
                detectDragGestures { c, d -> c.consume(); w = (w + d.x / dn.density).coerceIn(200f, 640f); h = (h + d.y / dn.density).coerceIn(120f, 520f) }
            }, contentAlignment = Alignment.BottomEnd) { Box(Modifier.padding(5.dp).size(10.dp).background(pal.dim.copy(alpha = 0.6f), RoundedCornerShape(topStart = 8.dp, bottomEnd = 4.dp))) }
        }
    }
}

@Composable
fun PopupHost(ws: Workspace, cw: Float, ch: Float) {
    val r = ws.rev; val pal = LocalPal.current
    val ids = ws.popups.toList().distinct()
    ids.forEachIndexed { slot, id ->
        key(id) {
            val g = ws.layer?.effects?.lastOrNull { it.type == "grade" }
            when (id) {
                "wheels" -> PopupWindow("Colour wheels", cw, ch, 372, 232, slot, { ws.popups.remove(id) }) {
                    if (g == null) { Dim("Select a layer with a Colour grade effect."); Btn("Add colour grade", { ws.addEffect("grade") }, primary = true) } else {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            Wheel(ws, "Lift (shadows)", arrayOf(g.params["liftr"]!!, g.params["liftg"]!!, g.params["liftb"]!!), 0.12f, -0.3f, 0.3f, 88.dp)
                            Wheel(ws, "Gamma (mids)", arrayOf(g.params["gamr"]!!, g.params["gamg"]!!, g.params["gamb"]!!), 0.5f, 0.3f, 3f, 88.dp)
                            Wheel(ws, "Gain (lights)", arrayOf(g.params["gainr"]!!, g.params["gaing"]!!, g.params["gainb"]!!), 0.5f, 0f, 3f, 88.dp)
                        }
                        Dim("Drag a dot to push colour into that range; double-tap a wheel to reset it.")
                        val tt = ws.frame.toFloat()
                        FlowRow2 {
                            Btn("Reset wheels", { listOf("liftr", "liftg", "liftb").forEach { g.params[it]!!.base = 0f }; listOf("gamr", "gamg", "gamb", "gainr", "gaing", "gainb").forEach { g.params[it]!!.base = 1f }; ws.touch(); ws.commit() })
                            Btn("Key all wheels", { listOf("liftr", "liftg", "liftb", "gamr", "gamg", "gamb", "gainr", "gaing", "gainb").forEach { k -> val a = g.params[k]!!; if (!a.hasKey(tt)) a.toggleKey(tt) }; ws.touch(); ws.commit() })
                            Btn("Curves", { ws.popups.add("curves") }); Btn("Scopes", { ws.popups.add("scopes") })
                        }
                    }
                }
                "curves" -> PopupWindow("Curves", cw, ch, 300, 300, slot, { ws.popups.remove(id) }) {
                    if (g == null) { Dim("Select a layer with a Colour grade effect.") } else {
                        var chn by remember { mutableIntStateOf(0) }
                        FlowRow2 { listOf("Master", "Red", "Green", "Blue").forEachIndexed { i, n -> Chip(n, chn == i) { chn = i } } }
                        CurveEditor(g, chn, ws.rev, onChange = { ws.touch() }, onDone = { ws.commit() })
                        Dim("Tap to add a point, drag to move, long-press a point to remove it.")
                        FlowRow2 { Btn("Reset channel", { g.curves[chn] = floatArrayOf(0f, 0f, 1f, 1f); ws.touch(); ws.commit() }); Btn("Reset all", { for (i in 0..3) g.curves[i] = floatArrayOf(0f, 0f, 1f, 1f); ws.touch(); ws.commit() }) }
                    }
                }
                "scopes" -> PopupWindow("Scopes", cw, ch, 330, 250, slot, { ws.popups.remove(id) }) { ScopesTab(ws, popup = true) }
            }
        }
    }
}
