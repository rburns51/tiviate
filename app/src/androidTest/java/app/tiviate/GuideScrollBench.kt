package app.tiviate

import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.SyncProgress
import app.tiviate.ui.guide.GuideProbe
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Sedate TV: measures the TV guide with thousands of channels and a big guide (GuideBenchFixtures). Not a pass or
 * fail test: it writes its numbers to logcat (tag GuideBench). Run it alone on an emulator:
 * `am instrument -w -e class app.tiviate.GuideScrollBench app.tiviate.test/app.tiviate.TiviateTestRunner`.
 */
@RunWith(AndroidJUnit4::class)
class GuideScrollBench {

    // No compose test rule: under one the app's frames follow the test clock, and nothing recomposes while a key is held.
    private val device get() = androidx.test.uiautomator.UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private lateinit var fixtures: FixtureServer
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private val pkg get() = InstrumentationRegistry.getInstrumentation().targetContext.packageName

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        val started = SystemClock.uptimeMillis()
        runBlocking {
            val id = graph.playlists.addM3uUrl("Huge", fixtures.url("/huge.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update {
                it.copy(activePlaylistId = id, startFullscreen = false, uiStyle = app.tiviate.data.UiStyle.MINIMALIST, animations = animationsOn())
            }
        }
        log("setup: sync took ${SystemClock.uptimeMillis() - started} ms; animations=${animationsOn()}")
        scenario = ActivityScenario.launch(MainActivity::class.java)
        device.wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.text("Huge 1")), 30_000)
        Thread.sleep(8_000) // the logo prefetch and first loads settle
    }

    private fun animationsOn() = InstrumentationRegistry.getArguments().getString("animations") != "off"

    @After
    fun tearDown() {
        GuideProbe.on = false
        scenario.close()
        fixtures.shutdown()
    }

    private fun log(line: String) {
        Log.i("GuideBench", line)
        println("GuideBench: $line")
    }

    private fun shell(cmd: String): String {
        val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
        return android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().decodeToString() }
    }

    /** Holds [keyCode] for [holdMs] with a remote's repeats (every 50 ms); returns the uptime of the key going up. */
    private fun hold(keyCode: Int, holdMs: Long): Long {
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downAt = SystemClock.uptimeMillis()
        fun key(action: Int, at: Long, repeat: Int) =
            KeyEvent(downAt, at, action, keyCode, repeat, 0, -1, 0, 0, android.view.InputDevice.SOURCE_KEYBOARD)
        ui.injectInputEvent(key(KeyEvent.ACTION_DOWN, downAt, 0), true)
        var repeat = 1
        while (SystemClock.uptimeMillis() - downAt < holdMs) {
            Thread.sleep(50)
            ui.injectInputEvent(key(KeyEvent.ACTION_DOWN, SystemClock.uptimeMillis(), repeat++), true)
        }
        val up = SystemClock.uptimeMillis()
        ui.injectInputEvent(key(KeyEvent.ACTION_UP, up, 0), true)
        return up
    }

    private fun median(xs: List<Long>) = xs.sorted().let { if (it.isEmpty()) -1 else it[it.size / 2] }
    private fun pct(xs: List<Long>, p: Double) = xs.sorted().let { if (it.isEmpty()) -1 else it[((it.size - 1) * p).toInt()] }

    private fun counters(label: String, presses: Int) {
        val lat = synchronized(GuideProbe.latencies) { GuideProbe.latencies.toList() }
        log(
            "$label: presses=$presses screen=${GuideProbe.screen.get()} rows=${GuideProbe.rows.get()} tiles=${GuideProbe.tiles.get()} " +
                "queries=${GuideProbe.queries.get()} queriedRows=${GuideProbe.queriedRows.get()} " +
                "perPress screen=%.2f rows=%.1f tiles=%.1f queries=%.2f".format(
                    GuideProbe.screen.get() / presses.toFloat(), GuideProbe.rows.get() / presses.toFloat(),
                    GuideProbe.tiles.get() / presses.toFloat(), GuideProbe.queries.get() / presses.toFloat(),
                ) +
                " placeholderRows=${GuideProbe.placeholderRows.get()} loadedAfterWait=${lat.size} latency median=${median(lat)} p90=${pct(lat, 0.9)} max=${lat.maxOrNull() ?: -1}",
        )
    }

    private fun gfx(label: String) {
        val text = shell("dumpsys gfxinfo $pkg")
        val keep = text.lines().filter { line ->
            listOf("Total frames rendered", "Janky frames", "50th percentile", "90th percentile", "95th percentile", "99th percentile",
                "Number Missed Vsync", "Number High input latency", "Number Slow UI thread", "Number Slow bitmap uploads", "Number Slow issue draw commands",
                "Number Frame deadline missed").any { line.trim().startsWith(it) }
        }.take(12)
        log("$label gfx: " + keep.joinToString(" | ") { it.trim() })
    }

    /** The app's own work per frame (UI thread: input, composition, layout, recording the drawing), from framestats. */
    private fun frameWork(label: String) {
        var header: List<String>? = null
        val ui = ArrayList<Long>()
        val whole = ArrayList<Long>()
        for (line in shell("dumpsys gfxinfo $pkg framestats").lines()) {
            if (line.startsWith("Flags,")) { header = line.split(","); continue }
            val h = header ?: continue
            if (line.startsWith("---")) { header = null; continue }
            val f = line.split(",")
            if (f.size < h.size - 1) continue
            fun col(n: String) = f.getOrNull(h.indexOf(n))?.trim()?.toLongOrNull() ?: 0L
            if (col("Flags") != 0L) continue
            val start = col("HandleInputStart").takeIf { it > 0 } ?: col("AnimationStart")
            if (start <= 0 || col("SyncQueued") <= 0) continue
            ui += (col("SyncQueued") - start) / 100_000 // tenths of a millisecond
            whole += (col("FrameCompleted") - col("IntendedVsync")) / 100_000
        }
        fun ms(x: Long) = "%.1f".format(x / 10f)
        log("$label frames: ${ui.size} recent frames; UI thread median=${ms(median(ui))} p90=${ms(pct(ui, 0.9))} max=${ms(ui.maxOrNull() ?: 0)} ms; whole frame median=${ms(median(whole))} p90=${ms(pct(whole, 0.9))} ms")
    }

    private fun flight(label: String, keyCode: Int, holdMs: Long) {
        GuideProbe.reset()
        shell("dumpsys gfxinfo $pkg reset")
        val fromRow = GuideProbe.focusRow
        val up = hold(keyCode, holdMs)
        Thread.sleep(150)
        val atUp = GuideProbe.focusRow
        val logosAtLand = logosInMemory()
        var settle = -1L
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (GuideProbe.focusLoadedAt >= up) { settle = GuideProbe.focusLoadedAt - up; break }
            Thread.sleep(5)
        }
        Thread.sleep(1_500)
        val later = GuideProbe.focusRow
        gfx(label)
        frameWork(label)
        counters(label, 1)
        log("$label: rows moved=${atUp - fromRow} (from $fromRow to $atUp), row 1.6 s after release=$later (overshoot ${later - atUp}), focused row drawn with programmes ${settle} ms after release (-1: it already had them); logos in memory 150 ms after release $logosAtLand, 1.6 s after ${logosInMemory()}")
    }

    /** Sedate TV (ui-fix): how many rows wholly on screen have their logo in memory (Huge n is row n - 1, logo_n.png). */
    private fun logosInMemory(): String {
        val first = GuideProbe.shownFirst
        val last = GuideProbe.shownLast
        if (first < 0 || last < first) return "n/a"
        val keys = coil3.SingletonImageLoader.get(ApplicationProvider.getApplicationContext()).memoryCache?.keys?.map { it.key }.orEmpty()
        val have = (first..last).count { r -> keys.any { it.endsWith("/logo_${r + 1}.png") } }
        return "$have/${last - first + 1}"
    }

    /**
     * Sedate TV (ui-fix): quick single presses, as sent to the Google TV Streamer (48 Down presses in 3.4 s, 14 a second).
     * Samples every 10 ms whether the focus row is wholly on screen, and after the last press how many logos are ready.
     */
    private fun rapid(label: String, presses: Int = 48, gapMs: Long = 70) {
        GuideProbe.reset()
        shell("dumpsys gfxinfo $pkg reset")
        val fromRow = GuideProbe.focusRow
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        var samples = 0
        var off = 0
        var longestOffMs = 0L
        var offSince = -1L
        val sampler = Thread {
            while (running.get()) {
                val row = GuideProbe.focusRow
                val inView = row in GuideProbe.shownFirst..GuideProbe.shownLast
                val now = SystemClock.uptimeMillis()
                samples++
                if (!inView) { off++; if (offSince < 0) offSince = now; longestOffMs = maxOf(longestOffMs, now - offSince) } else offSince = -1L
                Thread.sleep(10)
            }
        }.apply { start() }
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        val pressedFrom = SystemClock.uptimeMillis()
        repeat(presses) { i ->
            // Straight key events at the Streamer's pace (UiDevice.pressKeyCode takes about 250 ms a press here).
            val at = SystemClock.uptimeMillis()
            fun key(action: Int) = KeyEvent(at, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_DPAD_DOWN, 0, 0, -1, 0, 0, android.view.InputDevice.SOURCE_KEYBOARD)
            ui.injectInputEvent(key(KeyEvent.ACTION_DOWN), false)
            ui.injectInputEvent(key(KeyEvent.ACTION_UP), false)
            val next = pressedFrom + (i + 1) * gapMs
            (next - SystemClock.uptimeMillis()).takeIf { it > 0 }?.let(Thread::sleep)
        }
        val lastAt = SystemClock.uptimeMillis()
        Thread.sleep(100)
        val logosAt100 = logosInMemory()
        Thread.sleep(400)
        running.set(false)
        sampler.join()
        val logosAt500 = logosInMemory()
        device.takeScreenshot(java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "$label.png"))
        Thread.sleep(1_000)
        gfx(label)
        frameWork(label)
        counters(label, presses)
        log("$label: rows moved=${GuideProbe.focusRow - fromRow}; focus row off screen in $off of $samples samples (%.1f%%), longest %d ms; logos in memory on landing +100 ms %s, +500 ms %s (presses took %d ms; focus row %d, rows %d to %d wholly shown)".format(100f * off / samples.coerceAtLeast(1), longestOffMs, logosAt100, logosAt500, lastAt - pressedFrom, GuideProbe.focusRow, GuideProbe.shownFirst, GuideProbe.shownLast))
    }

    /** Not a measurement: opens the guide and waits (-e minutes N, default 5) while keys are sent with adb, for recordings. */
    @Test
    fun holdOpen() {
        val minutes = InstrumentationRegistry.getArguments().getString("minutes")?.toLongOrNull() ?: 5L
        log("holdOpen: the guide is open for $minutes min")
        Thread.sleep(minutes * 60_000)
    }

    @Test
    fun measure() {
        GuideProbe.on = true
        // Single presses: one row each, a remote's pace.
        GuideProbe.reset()
        shell("dumpsys gfxinfo $pkg reset")
        val presses = 40
        repeat(presses) { Remote.down(); Thread.sleep(250) }
        Thread.sleep(1_500)
        gfx("press")
        frameWork("press")
        counters("press", presses)

        // Sedate TV (ui-fix): quick presses, as on the Streamer.
        Thread.sleep(1_000)
        rapid("rapid48")
        Thread.sleep(1_000)

        flight("holdDown5s", KeyEvent.KEYCODE_DPAD_DOWN, 5_000)
        Thread.sleep(1_000)
        flight("holdUp3s", KeyEvent.KEYCODE_DPAD_UP, 3_000)
        Thread.sleep(1_000)
        flight("holdDown1s", KeyEvent.KEYCODE_DPAD_DOWN, 1_000)

        // Left and Right still step programme by programme while held.
        GuideProbe.reset()
        hold(KeyEvent.KEYCODE_DPAD_RIGHT, 1_500)
        Thread.sleep(500)
        counters("holdRight1.5s", 1)
        shell("screencap -p /sdcard/guide-bench-end.png")
    }
}
