package app.anora2d

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Small built-in line-icon set drawn on a 24x24 grid, so the UI needs no icon font or image assets. */
enum class Ic {
    Play, Pause, Prev, Next, First, Last, Undo, Redo, Plus, Minus, Close, Search, Folder, Layers, Move, Fx, Mask, Track, Roto, Palette,
    Depth, Scope, Gear, Export, Back, Eye, EyeOff, Cut, Key, Text, Shape, Image, Video, Trash, Copy, Fit, Edit, Up, Down, File, Left, Right, Check, Sliders, Home, Save, ZoomIn, Wand, Cursor, Pipette
}

@Composable
fun Ico(ic: Ic, tint: Color, size: Dp = 18.dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) { drawIc(ic, tint) }
}

private fun DrawScope.drawIc(ic: Ic, c: Color) {
    val s = size.minDimension / 24f
    val st = Stroke(width = 1.7f * s, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun o(x: Float, y: Float) = Offset(x * s, y * s)
    fun ln(a: Float, b: Float, x: Float, y: Float) = drawLine(c, o(a, b), o(x, y), 1.7f * s, StrokeCap.Round)
    fun poly(closed: Boolean, fill: Boolean, vararg v: Float) {
        val p = Path(); p.moveTo(v[0] * s, v[1] * s)
        var i = 2; while (i + 1 < v.size) { p.lineTo(v[i] * s, v[i + 1] * s); i += 2 }
        if (closed) p.close()
        drawPath(p, c, style = if (fill) Fill else st)
    }
    fun circ(x: Float, y: Float, r: Float, fill: Boolean = false) = drawCircle(c, r * s, o(x, y), style = if (fill) Fill else st)
    fun rect(x: Float, y: Float, w: Float, h: Float, r: Float = 2f, fill: Boolean = false) =
        drawRoundRect(c, o(x, y), Size(w * s, h * s), CornerRadius(r * s), style = if (fill) Fill else st)
    when (ic) {
        Ic.Play -> poly(true, true, 7f, 4.5f, 19f, 12f, 7f, 19.5f)
        Ic.Pause -> { rect(6f, 5f, 4f, 14f, 1f, true); rect(14f, 5f, 4f, 14f, 1f, true) }
        Ic.Prev -> { poly(true, true, 17f, 5f, 8f, 12f, 17f, 19f); ln(6f, 5f, 6f, 19f) }
        Ic.Next -> { poly(true, true, 7f, 5f, 16f, 12f, 7f, 19f); ln(18f, 5f, 18f, 19f) }
        Ic.First -> { poly(true, true, 18f, 5f, 10f, 12f, 18f, 19f); ln(6f, 5f, 6f, 19f) }
        Ic.Last -> { poly(true, true, 6f, 5f, 14f, 12f, 6f, 19f); ln(18f, 5f, 18f, 19f) }
        Ic.Undo -> { poly(false, false, 9f, 7f, 4f, 12f, 9f, 17f); poly(false, false, 4f, 12f, 14f, 12f, 19f, 14f, 20f, 19f) }
        Ic.Redo -> { poly(false, false, 15f, 7f, 20f, 12f, 15f, 17f); poly(false, false, 20f, 12f, 10f, 12f, 5f, 14f, 4f, 19f) }
        Ic.Plus -> { ln(12f, 5f, 12f, 19f); ln(5f, 12f, 19f, 12f) }
        Ic.Minus -> ln(5f, 12f, 19f, 12f)
        Ic.Close -> { ln(6f, 6f, 18f, 18f); ln(18f, 6f, 6f, 18f) }
        Ic.Search -> { circ(10.5f, 10.5f, 6f); ln(15f, 15f, 20f, 20f) }
        Ic.Folder -> poly(true, false, 3f, 7f, 9f, 7f, 11f, 9f, 21f, 9f, 21f, 19f, 3f, 19f)
        Ic.Layers -> { poly(true, false, 12f, 4f, 21f, 9f, 12f, 14f, 3f, 9f); poly(false, false, 3f, 13f, 12f, 18f, 21f, 13f) }
        Ic.Move -> { ln(12f, 3f, 12f, 21f); ln(3f, 12f, 21f, 12f); poly(false, false, 9f, 6f, 12f, 3f, 15f, 6f); poly(false, false, 9f, 18f, 12f, 21f, 15f, 18f); poly(false, false, 6f, 9f, 3f, 12f, 6f, 15f); poly(false, false, 18f, 9f, 21f, 12f, 18f, 15f) }
        Ic.Fx -> { poly(true, false, 12f, 3f, 14f, 10f, 21f, 12f, 14f, 14f, 12f, 21f, 10f, 14f, 3f, 12f, 10f, 10f) }
        Ic.Mask -> { circ(12f, 12f, 8f); circ(12f, 12f, 3f, true) }
        Ic.Track -> { circ(12f, 12f, 6f); ln(12f, 2f, 12f, 7f); ln(12f, 17f, 12f, 22f); ln(2f, 12f, 7f, 12f); ln(17f, 12f, 22f, 12f) }
        Ic.Roto -> { poly(true, false, 5f, 19f, 7f, 14f, 17f, 4f, 20f, 7f, 10f, 17f); ln(14f, 7f, 17f, 10f) }
        Ic.Palette -> { circ(12f, 12f, 8.5f); circ(8.5f, 10f, 1.2f, true); circ(12f, 7.5f, 1.2f, true); circ(15.5f, 10f, 1.2f, true) }
        Ic.Depth -> { poly(false, false, 3f, 19f, 9f, 8f, 13f, 14f, 16f, 10f, 21f, 19f); ln(3f, 19f, 21f, 19f) }
        Ic.Scope -> poly(false, false, 3f, 13f, 7f, 13f, 9f, 6f, 12f, 19f, 15f, 9f, 17f, 13f, 21f, 13f)
        Ic.Gear -> { circ(12f, 12f, 3f); circ(12f, 12f, 8f) ; ln(12f, 2f, 12f, 4f); ln(12f, 20f, 12f, 22f); ln(2f, 12f, 4f, 12f); ln(20f, 12f, 22f, 12f) }
        Ic.Sliders -> { ln(4f, 8f, 20f, 8f); ln(4f, 16f, 20f, 16f); circ(9f, 8f, 2.4f, true); circ(15f, 16f, 2.4f, true) }
        Ic.Export -> { ln(12f, 15f, 12f, 4f); poly(false, false, 7f, 9f, 12f, 4f, 17f, 9f); poly(false, false, 5f, 14f, 5f, 20f, 19f, 20f, 19f, 14f) }
        Ic.Back -> poly(false, false, 15f, 5f, 8f, 12f, 15f, 19f)
        Ic.Left -> poly(false, false, 15f, 6f, 9f, 12f, 15f, 18f)
        Ic.Right -> poly(false, false, 9f, 6f, 15f, 12f, 9f, 18f)
        Ic.Up -> poly(false, false, 6f, 15f, 12f, 9f, 18f, 15f)
        Ic.Down -> poly(false, false, 6f, 9f, 12f, 15f, 18f, 9f)
        Ic.Eye -> { poly(true, false, 2f, 12f, 7f, 6.5f, 17f, 6.5f, 22f, 12f, 17f, 17.5f, 7f, 17.5f); circ(12f, 12f, 2.6f, true) }
        Ic.EyeOff -> { poly(true, false, 2f, 12f, 7f, 6.5f, 17f, 6.5f, 22f, 12f, 17f, 17.5f, 7f, 17.5f); ln(4f, 20f, 20f, 4f) }
        Ic.Cut -> { circ(7f, 17f, 2.6f); circ(17f, 17f, 2.6f); ln(8.5f, 15f, 17f, 4f); ln(15.5f, 15f, 7f, 4f) }
        Ic.Key -> poly(true, true, 12f, 4f, 19f, 12f, 12f, 20f, 5f, 12f)
        Ic.Text -> { ln(5f, 6f, 19f, 6f); ln(12f, 6f, 12f, 19f); ln(9f, 19f, 15f, 19f) }
        Ic.Shape -> { rect(3.5f, 11f, 9f, 9f, 1.5f); circ(15f, 9f, 5f) }
        Ic.Image -> { rect(3f, 4f, 18f, 16f, 2.5f); circ(9f, 10f, 1.8f, true); poly(false, false, 4f, 18f, 10f, 13f, 14f, 16f, 17f, 13f, 20f, 16f) }
        Ic.Video -> { rect(3f, 6f, 13f, 12f, 2.5f); poly(true, true, 16f, 10f, 21f, 7f, 21f, 17f, 16f, 14f) }
        Ic.Trash -> { ln(4f, 7f, 20f, 7f); poly(true, false, 6f, 7f, 7f, 20f, 17f, 20f, 18f, 7f); ln(9f, 4f, 15f, 4f) }
        Ic.Copy -> { rect(8f, 8f, 12f, 12f, 2f); poly(false, false, 16f, 8f, 16f, 5f, 5f, 5f, 5f, 16f, 8f, 16f) }
        Ic.Fit -> { poly(false, false, 4f, 9f, 4f, 4f, 9f, 4f); poly(false, false, 15f, 4f, 20f, 4f, 20f, 9f); poly(false, false, 20f, 15f, 20f, 20f, 15f, 20f); poly(false, false, 9f, 20f, 4f, 20f, 4f, 15f) }
        Ic.Edit -> { poly(true, false, 5f, 19f, 6f, 15f, 16f, 5f, 19f, 8f, 9f, 18f) }
        Ic.File -> { poly(true, false, 6f, 3f, 14f, 3f, 19f, 8f, 19f, 21f, 6f, 21f); poly(false, false, 14f, 3f, 14f, 8f, 19f, 8f) }
        Ic.Check -> poly(false, false, 5f, 12.5f, 10f, 17.5f, 19f, 7f)
        Ic.Home -> { poly(true, false, 4f, 10.5f, 12f, 4f, 20f, 10.5f, 20f, 20f, 4f, 20f); poly(false, false, 9.5f, 14.5f, 12f, 16.5f, 14.5f, 14.5f) }
        Ic.Save -> { rect(4f, 4f, 16f, 16f, 3f); poly(false, false, 8f, 4f, 8f, 9f, 15f, 9f, 15f, 4f); rect(8f, 13.5f, 8f, 6.5f, 1f) }
        Ic.ZoomIn -> { circ(10.5f, 10.5f, 6f); ln(15f, 15f, 20f, 20f); ln(10.5f, 8f, 10.5f, 13f); ln(8f, 10.5f, 13f, 10.5f) }
        Ic.Wand -> { ln(4f, 20f, 14f, 10f); ln(16f, 3.5f, 16f, 8.5f); ln(13.5f, 6f, 18.5f, 6f); ln(19.5f, 11f, 19.5f, 15f); ln(17.5f, 13f, 21.5f, 13f) }
        Ic.Pipette -> { poly(true, false, 14f, 4f, 20f, 10f, 17.5f, 12.5f, 11.5f, 6.5f); ln(12f, 8.5f, 5f, 15.5f); poly(false, false, 5f, 15.5f, 4f, 20f, 8.5f, 19f); ln(8.5f, 19f, 15.5f, 12f) }
        Ic.Cursor -> poly(true, false, 6f, 3.5f, 18f, 12f, 12f, 13.2f, 9f, 20f)
    }
}
