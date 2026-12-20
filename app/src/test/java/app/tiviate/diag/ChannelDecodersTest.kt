package app.tiviate.diag

import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Sedate playback-diag: the decoder chosen for a channel, what it overrides, and what overrides it. */
class ChannelDecodersTest {
    private val dir: File = Files.createTempDirectory("decoders").toFile()
    private val direct = Executor { it.run() }

    @Before
    fun setUp() = ChannelDecoders.init(dir, direct)

    @After
    fun cleanUp() { dir.deleteRecursively(); ChannelDecoders.init(Files.createTempDirectory("empty").toFile(), direct) }

    @Test
    fun noChoiceFollowsTheSetting() {
        assertFalse(ChannelDecoders.softwareFirst(3, "xt:1", preferSoftware = false, fallback = false))
        assertTrue(ChannelDecoders.softwareFirst(3, "xt:1", preferSoftware = true, fallback = false))
        assertEquals(DecoderReason.DEFAULT, ChannelDecoders.reason(3, "xt:1", false, false))
        assertEquals(DecoderReason.PREFERENCE, ChannelDecoders.reason(3, "xt:1", true, false))
    }

    @Test
    fun aChannelsChoiceBeatsTheSettingBothWays() {
        ChannelDecoders.set(3, "xt:1", "News One", ChannelDecoders.Choice.SOFTWARE)
        ChannelDecoders.set(3, "xt:2", "Sports Two", ChannelDecoders.Choice.HARDWARE)
        assertTrue(ChannelDecoders.softwareFirst(3, "xt:1", preferSoftware = false, fallback = false))
        assertFalse(ChannelDecoders.softwareFirst(3, "xt:2", preferSoftware = true, fallback = false))
        assertEquals(DecoderReason.REMEMBERED, ChannelDecoders.reason(3, "xt:2", true, false))
        assertFalse("another playlist's channel with the same key", ChannelDecoders.softwareFirst(4, "xt:1", false, false))
    }

    @Test
    fun theAutomaticSwitchAfterAFrozenPictureStillHappens() {
        ChannelDecoders.set(3, "xt:2", "Sports Two", ChannelDecoders.Choice.HARDWARE)
        assertTrue(ChannelDecoders.softwareFirst(3, "xt:2", preferSoftware = false, fallback = true))
        assertEquals(DecoderReason.FALLBACK, ChannelDecoders.reason(3, "xt:2", false, true))
    }

    @Test
    fun catchUpAndCopiesFindTheChannel() {
        ChannelDecoders.set(3, "xt:1", "News One", ChannelDecoders.Choice.SOFTWARE)
        assertEquals("xt:1", ChannelDecoders.stableKeyOf(3, "xt:1@1734567890000"))
        assertEquals("xt:1", ChannelDecoders.stableKeyOf(3, "3:xt:1"))
        assertEquals(ChannelDecoders.Choice.SOFTWARE, ChannelDecoders.choice(3, "xt:1@1734567890000"))
        assertNull("films and recordings", ChannelDecoders.stableKeyOf(3, "vod:99"))
        assertNull(ChannelDecoders.choice(null, "xt:1"))
        assertNull(ChannelDecoders.choice(3, null))
    }

    @Test
    fun choicesSurviveARestartAndCanBeRemoved() {
        ChannelDecoders.set(3, "xt:1", "News \"One\"", ChannelDecoders.Choice.SOFTWARE)
        ChannelDecoders.set(3, "tvg:two", "Sports Two", ChannelDecoders.Choice.HARDWARE)
        ChannelDecoders.init(dir, direct)
        assertEquals(listOf("News \"One\"", "Sports Two"), ChannelDecoders.entries.value.map { it.name })
        ChannelDecoders.forget(3, "xt:1")
        ChannelDecoders.init(dir, direct)
        assertEquals(listOf("tvg:two"), ChannelDecoders.entries.value.map { it.stableKey })
        assertNull(ChannelDecoders.entry(3, "xt:1"))
    }

    @Test
    fun aDamagedFileLosesOnlyItsDamagedLines() {
        ChannelDecoders.set(3, "xt:1", "News One", ChannelDecoders.Choice.SOFTWARE)
        File(dir, ChannelDecoders.FILE).appendText("garbage\n{\"pl\":3}\n{\"pl\":3,\"key\":\"x\",\"name\":\"y\",\"choice\":\"BOTH\"\n")
        ChannelDecoders.init(dir, direct)
        assertEquals(listOf("xt:1"), ChannelDecoders.entries.value.map { it.stableKey })
    }

    @Test
    fun theFileHoldsNoLinks() {
        ChannelDecoders.set(3, "xt:1", "News One", ChannelDecoders.Choice.SOFTWARE)
        val text = File(dir, ChannelDecoders.FILE).readText()
        assertFalse(text.contains("://"))
    }
}
