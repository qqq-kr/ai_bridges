package app.geminibridge.photo

import org.junit.Assert.assertEquals
import org.junit.Test

class ImageDownscaleTest {
    @Test
    fun smallImageKeepsSize() = assertEquals(1200 to 900, ImageDownscale.targetSize(1200, 900, 1600))

    @Test
    fun landscapeLongSideCapped() = assertEquals(1600 to 1200, ImageDownscale.targetSize(4000, 3000, 1600))

    @Test
    fun portraitLongSideCapped() = assertEquals(1200 to 1600, ImageDownscale.targetSize(3000, 4000, 1600))

    @Test
    fun sampleSizeIsPowerOfTwoNotBelowTarget() {
        assertEquals(2, ImageDownscale.sampleSize(4000, 3000, 1600))
        assertEquals(1, ImageDownscale.sampleSize(1600, 1200, 1600))
        assertEquals(4, ImageDownscale.sampleSize(8000, 6000, 1600))
    }
}
