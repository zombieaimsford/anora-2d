package app.anora2d

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import kotlin.math.roundToInt

/**
 * Phone health monitor for the optional on-screen read-out (View settings -> "Show phone health monitor").
 * Everything is read from public Android APIs: memory, this app's CPU share, battery + temperature, the system's thermal status,
 * and how long the last frame took.  Android has no public NPU / GPU load counter, so "AI" reports what this app is actually
 * doing with its neural models (running / idle, last run time) rather than guessing at hardware utilisation.
 */
object SysMon {
    enum class Level(val label: String, val argb: Int) {
        GOOD("GOOD", 0xFF4CAF50.toInt()), FAIR("FAIR", 0xFFCDDC39.toInt()), RISKY("RISKY", 0xFFFFB300.toInt()), BAD("BAD", 0xFFFF7043.toInt()), CRITICAL("CRITICAL", 0xFFFF1744.toInt())
    }
    class Item(val name: String, val text: String, val level: Level)
    class Snap(val items: List<Item>, val overall: Level)

    private var aiRunning = 0; private var aiStartNs = 0L; @Volatile private var aiLastMs = 0L
    @Synchronized fun aiBegin() { if (aiRunning++ == 0) aiStartNs = System.nanoTime() }
    @Synchronized fun aiEnd() { if (--aiRunning <= 0) { aiRunning = 0; aiLastMs = (System.nanoTime() - aiStartNs) / 1_000_000L } }
    @Synchronized private fun aiBusy() = aiRunning > 0

    private var lastCpu = -1L; private var lastWall = 0L

    private fun worst(a: Level, b: Level) = if (b.ordinal > a.ordinal) b else a

    fun sample(ctx: Context, renderMs: Float, fps: Float): Snap {
        val items = ArrayList<Item>()
        // RAM
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo(); am.getMemoryInfo(mi)
        val freePct = (mi.availMem * 100f / mi.totalMem.coerceAtLeast(1L))
        val appMb = ((Debug.getNativeHeapAllocatedSize() + Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }) / 1048576L)
        val ramL = when { mi.lowMemory || freePct < 6f -> Level.CRITICAL; freePct < 12f -> Level.BAD; freePct < 20f -> Level.RISKY; freePct < 35f -> Level.FAIR; else -> Level.GOOD }
        items.add(Item("RAM", "${(100 - freePct).roundToInt()}% used · app ${appMb}MB", ramL))
        // CPU (this app's share of all cores)
        val cpu = Process.getElapsedCpuTime(); val wall = SystemClock.elapsedRealtime()
        var pct = 0
        if (lastCpu >= 0 && wall > lastWall) pct = ((cpu - lastCpu) * 100f / ((wall - lastWall) * Runtime.getRuntime().availableProcessors().coerceAtLeast(1))).roundToInt().coerceIn(0, 100)
        lastCpu = cpu; lastWall = wall
        items.add(Item("CPU", "$pct%", when { pct < 70 -> Level.GOOD; pct < 90 -> Level.FAIR; else -> Level.RISKY }))
        // battery + temperature
        val b = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (b != null) {
            val lvl = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / b.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            val st = b.getIntExtra(BatteryManager.EXTRA_STATUS, -1); val charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
            val temp = b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f
            var l = if (charging) Level.GOOD else when { lvl < 5 -> Level.CRITICAL; lvl <= 10 -> Level.BAD; lvl <= 20 -> Level.RISKY; lvl <= 40 -> Level.FAIR; else -> Level.GOOD }
            l = worst(l, when { temp >= 48f -> Level.CRITICAL; temp >= 45f -> Level.BAD; temp >= 42f -> Level.RISKY; temp >= 38f -> Level.FAIR; else -> Level.GOOD })
            items.add(Item("BAT", "$lvl%${if (charging) "⚡" else ""} ${"%.0f".format(temp)}°C", l))
        }
        // thermal throttling state reported by the system
        if (Build.VERSION.SDK_INT >= 29) {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            val ts = pm.currentThermalStatus
            val (n, l) = when { ts <= PowerManager.THERMAL_STATUS_LIGHT -> "cool" to Level.GOOD; ts == PowerManager.THERMAL_STATUS_MODERATE -> "warm" to Level.RISKY
                ts == PowerManager.THERMAL_STATUS_SEVERE -> "throttling" to Level.BAD; else -> "overheating" to Level.CRITICAL }
            items.add(Item("HEAT", n, l))
        }
        // neural models (matting / depth): what the app is doing, not hardware load
        val busy = aiBusy()
        items.add(Item("AI", if (busy) "running" else if (aiLastMs > 0) "idle · last ${aiLastMs}ms" else "idle", if (!busy && aiLastMs > 4000) Level.RISKY else Level.GOOD))
        // preview speed against the project frame time
        val budget = 1000f / fps.coerceAtLeast(1f)
        items.add(Item("VIEW", "${renderMs.roundToInt()}ms", when { renderMs <= budget -> Level.GOOD; renderMs <= budget * 3 -> Level.FAIR; renderMs <= budget * 8 -> Level.RISKY; else -> Level.BAD }))
        var all = Level.GOOD; items.forEach { all = worst(all, it.level) }
        return Snap(items, all)
    }
}
