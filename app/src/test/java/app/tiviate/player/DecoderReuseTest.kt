package app.tiviate.player

import org.junit.Assert.assertEquals
import org.junit.Test

/** Sedate live-speed (item 3): an adaptive decoder is set up for at least 1080p, so the next channel can reuse it. */
class DecoderReuseTest {
    private val yes: (Int, Int) -> Boolean = { _, _ -> true }

    @Test
    fun aSmallChannelGetsADecoderBigEnoughForTheNext() {
        assertEquals(1920 to 1080, DecoderReuse.maxSize(adaptive = true, width = 1280, height = 720, supported = yes))
        assertEquals(1920 to 1080, DecoderReuse.maxSize(true, 720, 576, yes))
        assertEquals("a wider SD frame keeps its width", 1920 to 1088, DecoderReuse.maxSize(true, 1440, 1088, yes))
    }

    @Test
    fun bigChannelsAndNonAdaptiveDecodersAreLeftAsMedia3SetsThem() {
        assertEquals(3840 to 2160, DecoderReuse.maxSize(true, 3840, 2160, yes))
        assertEquals(1920 to 1080, DecoderReuse.maxSize(true, 1920, 1080, yes))
        assertEquals("not adaptive: Media3 sizes it for the channel", 1280 to 720, DecoderReuse.maxSize(false, 1280, 720, yes))
        assertEquals("the box cannot decode 1080p", 1280 to 720, DecoderReuse.maxSize(true, 1280, 720) { _, _ -> false })
        assertEquals("size unknown", -1 to -1, DecoderReuse.maxSize(true, -1, -1, yes))
    }

    @Test
    fun aPortraitPictureStaysPortrait() {
        assertEquals(1080 to 1920, DecoderReuse.maxSize(true, 720, 1280, yes))
    }
}
