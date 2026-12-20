package app.tiviate

import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsFocused
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice

fun SemanticsNodeInteractionsProvider.onAllNodesWithTagExists(tag: String): Boolean =
    onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

fun SemanticsNodeInteractionsProvider.textExists(text: String): Boolean =
    onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

/** TV devices have no touchscreen: activate a control through its click action instead of a tap. */
fun SemanticsNodeInteraction.activate(): SemanticsNodeInteraction = performSemanticsAction(SemanticsActions.OnClick)

/** Remote-control key presses, injected like a real TV remote. */
object Remote {
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    fun press(keyCode: Int, times: Int = 1) = repeat(times) { device.pressKeyCode(keyCode); Thread.sleep(120) }
    fun ok() = press(KeyEvent.KEYCODE_DPAD_CENTER)
    fun up(times: Int = 1) = press(KeyEvent.KEYCODE_DPAD_UP, times)
    fun down(times: Int = 1) = press(KeyEvent.KEYCODE_DPAD_DOWN, times)
    fun left(times: Int = 1) = press(KeyEvent.KEYCODE_DPAD_LEFT, times)
    fun right(times: Int = 1) = press(KeyEvent.KEYCODE_DPAD_RIGHT, times)
    fun back() = press(KeyEvent.KEYCODE_BACK)
    fun menu() = press(KeyEvent.KEYCODE_MENU)
    /** A key held for [holdMs], with the repeats a real remote sends ("input --longpress" is too short for Tiviate). */
    fun hold(keyCode: Int, holdMs: Long = 900) {
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downAt = android.os.SystemClock.uptimeMillis()
        fun key(action: Int, at: Long, repeat: Int) =
            KeyEvent(downAt, at, action, keyCode, repeat, 0, -1, 0, 0, android.view.InputDevice.SOURCE_KEYBOARD)
        ui.injectInputEvent(key(KeyEvent.ACTION_DOWN, downAt, 0), true)
        var repeat = 1
        while (android.os.SystemClock.uptimeMillis() - downAt < holdMs) {
            Thread.sleep(50)
            ui.injectInputEvent(key(KeyEvent.ACTION_DOWN, android.os.SystemClock.uptimeMillis(), repeat++), true)
        }
        ui.injectInputEvent(key(KeyEvent.ACTION_UP, android.os.SystemClock.uptimeMillis(), 0), true)
        Thread.sleep(200)
    }
    /** Two quick presses, well inside the 300 ms a double press may take. */
    fun doublePress(keyCode: Int) {
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        repeat(2) {
            val at = android.os.SystemClock.uptimeMillis()
            fun key(action: Int) = KeyEvent(at, android.os.SystemClock.uptimeMillis(), action, keyCode, 0, 0, -1, 0, 0, android.view.InputDevice.SOURCE_KEYBOARD)
            ui.injectInputEvent(key(KeyEvent.ACTION_DOWN), true)
            ui.injectInputEvent(key(KeyEvent.ACTION_UP), true)
            Thread.sleep(60)
        }
        Thread.sleep(200)
    }
    fun longOk() {
        // A held OK: repeated ACTION_DOWN events over ~700 ms, then ACTION_UP.
        device.executeShellCommand("input keyevent --longpress ${KeyEvent.KEYCODE_DPAD_CENTER}")
        Thread.sleep(200)
    }
}

fun SemanticsNodeInteractionsProvider.onAllNodesWithContentDescriptionExists(text: String): Boolean =
    onAllNodes(androidx.compose.ui.test.hasContentDescription(text)).fetchSemanticsNodes().isNotEmpty()

/** Fullscreen: Left opens the channel list, Left again the categories (with Search and Settings). */
fun androidx.compose.ui.test.junit4.ComposeTestRule.openCategories() {
    // On a busy device a Left pressed while the list is still opening can be missed: press until the categories show.
    repeat(4) {
        if (onAllNodesWithTagExists("categories_rail")) return
        val listOpen = onAllNodesWithTagExists("channel_panel")
        Remote.left()
        runCatching { waitUntil(3_000) { onAllNodesWithTagExists(if (listOpen) "categories_rail" else "channel_panel") } }
    }
    waitUntil(3_000) { onAllNodesWithTagExists("categories_rail") }
}

/** The text a node shows (its own, not merged with others'). */
fun androidx.compose.ui.test.junit4.ComposeTestRule.textOf(tag: String): String =
    onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("")

/** What a phone does on "Easier with your phone": opens the page, then sends [fields] with the TV's code. Returns the answer's status. */
fun androidx.compose.ui.test.junit4.ComposeTestRule.sendFromPhone(vararg fields: Pair<String, String>): Int {
    val address = textOf("phone_address")
    val code = textOf("phone_code")
    val port = address.substringAfterLast(':')
    val http = okhttp3.OkHttpClient()
    val page = http.newCall(okhttp3.Request.Builder().url("http://127.0.0.1:$port/?code=$code").build()).execute().use { it.body!!.string() }
    check(page.contains("name=\"code\"")) { "the phone page" }
    val body = okhttp3.FormBody.Builder().add("code", code).apply { fields.forEach { (k, v) -> add(k, v) } }.build()
    return http.newCall(okhttp3.Request.Builder().url("http://127.0.0.1:$port/send").post(body).build()).execute().use { it.code }
}

/** In the guide's side menu: Down until Settings (Sports, Movies & Series and Recordings sit above it). */
fun androidx.compose.ui.test.junit4.ComposeTestRule.downToRailSettings() = downToRail("rail_settings")

/**
 * In a list or side menu: Down until the entry showing [text] has the focus (the entries above it depend on the
 * playlist and on what is turned on, e.g. the Catch-up group).
 */
fun androidx.compose.ui.test.junit4.ComposeTestRule.downUntilFocused(text: String, tries: Int = 12) {
    val focused = androidx.compose.ui.test.isFocused() and
        (androidx.compose.ui.test.hasText(text, substring = true) or androidx.compose.ui.test.hasAnyDescendant(androidx.compose.ui.test.hasText(text, substring = true)))
    repeat(tries) {
        if (onAllNodes(focused, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) return
        Remote.down()
        waitForIdle()
    }
    throw AssertionError("never reached \"$text\"")
}

/** In the guide's side menu: Down until [tag] has the focus (which entries sit above it depends on the playlist). */
fun androidx.compose.ui.test.junit4.ComposeTestRule.downToRail(tag: String) {
    repeat(9) {
        if (runCatching { onNodeWithTag(tag).assertIsFocused() }.isSuccess) return
        Remote.down()
        waitForIdle()
    }
}

/**
 * An air mouse (TOX3 report #70): a click as Android's own mouse events at the node's centre, the way `input mouse tap`
 * sends them, so the click takes the same path through the app as a real pointer's.
 */
object Mouse {
    fun click(node: SemanticsNodeInteraction) = clickAt(centre(node))

    fun centre(node: SemanticsNodeInteraction): Pair<Float, Float> = node.fetchSemanticsNode().let { n ->
        n.positionOnScreen.x + n.size.width / 2f to n.positionOnScreen.y + n.size.height / 2f
    }

    fun clickAt(point: Pair<Float, Float>) {
        val (x, y) = point
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downAt = android.os.SystemClock.uptimeMillis()
        fun send(action: Int, buttons: Int) {
            val pointer = android.view.MotionEvent.PointerProperties().apply { id = 0; toolType = android.view.MotionEvent.TOOL_TYPE_MOUSE }
            val at = android.view.MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f }
            val e = android.view.MotionEvent.obtain(
                downAt, android.os.SystemClock.uptimeMillis(), action, 1, arrayOf(pointer), arrayOf(at),
                0, buttons, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_MOUSE, 0,
            )
            ui.injectInputEvent(e, true)
            e.recycle()
        }
        send(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.BUTTON_PRIMARY)
        send(android.view.MotionEvent.ACTION_UP, 0)
    }
}

/**
 * A Settings tile by the row the test goes to next: Tiviate's own tile, or the Sedate TV category that now holds that
 * row (Sedate TV groups the sections into eight categories; the rows and their tags are the same).
 */
fun settingsTile(tiviate: String, sedate: String): String = if (BuildConfig.SEDATE) sedate else tiviate

/** Settings: the API keys page. Tiviate has a tile for it; on Sedate TV it opens from Playback, Advanced. */
fun androidx.compose.ui.test.junit4.ComposeTestRule.openApiKeys() {
    if (!BuildConfig.SEDATE) { onNodeWithTag("section_api_keys").activate(); return }
    onNodeWithTag("section_player").activate()
    waitUntil(5_000) { onAllNodesWithTagExists("setting_playback_advanced") }
    if (!onAllNodesWithTagExists("setting_api_keys")) onNodeWithTag("setting_playback_advanced").activate()
    waitUntil(5_000) { onAllNodesWithTagExists("setting_api_keys") }
    onNodeWithTag("setting_api_keys").activate()
}
