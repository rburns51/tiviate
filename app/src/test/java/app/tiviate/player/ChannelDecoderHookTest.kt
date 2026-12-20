package app.tiviate.player

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.AppSettings
import app.tiviate.diag.ChannelDecoders
import java.nio.file.Files
import java.util.concurrent.Executor
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode

/** Sedate playback-diag: normal playback takes the decoder chosen for a channel (the one hook in Media3Engine). */
@RunWith(AndroidJUnit4::class)
@LooperMode(LooperMode.Mode.PAUSED)
class ChannelDecoderHookTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Before
    fun setUp() = ChannelDecoders.init(Files.createTempDirectory("hook").toFile(), Executor { it.run() })

    @After
    fun tearDown() = ChannelDecoders.init(Files.createTempDirectory("empty").toFile(), Executor { it.run() })

    private fun Media3Engine.softwareFirst(): Boolean =
        Media3Engine::class.java.getDeclaredField("softwareFirst").apply { isAccessible = true }.getBoolean(this)

    @Test
    fun aChannelsOwnChoiceWinsOverTheSettingAndOnlyForThatChannel() {
        ChannelDecoders.set(3, "xt:1", "News One", ChannelDecoders.Choice.SOFTWARE)
        ChannelDecoders.set(3, "xt:2", "Sports Two", ChannelDecoders.Choice.HARDWARE)
        val engine = Media3Engine(context, OkHttpClient(), AppSettings(preferSoftwareDecoder = false))
        engine.rewindPlaylistId = 3
        engine.play("http://127.0.0.1:9/live/1.ts", emptyMap(), "ua", "xt:1")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("chosen software", true, engine.softwareFirst())
        engine.play("http://127.0.0.1:9/live/3.ts", emptyMap(), "ua", "xt:3")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("no choice: the setting (off)", false, engine.softwareFirst())
        engine.reconfigure(AppSettings(preferSoftwareDecoder = true))
        engine.play("http://127.0.0.1:9/live/2.ts", emptyMap(), "ua", "xt:2")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("chosen hardware beats the setting", false, engine.softwareFirst())
        engine.play("http://127.0.0.1:9/live/3.ts", emptyMap(), "ua", "xt:3")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("no choice: the setting (on)", true, engine.softwareFirst())
        engine.release()
    }
}
