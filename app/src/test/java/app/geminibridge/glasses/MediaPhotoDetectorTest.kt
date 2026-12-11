package app.geminibridge.glasses

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaPhotoDetectorTest {
    @Test
    fun detectsIncrementedPhotoCountAfterSeed() {
        val detector = MediaPhotoDetector()
        detector.seed(photos = 9, videos = 0, audio = 2)

        assertTrue(detector.onMediaCount(GlassesEvent.MediaCount(photos = 10, videos = 0, audio = 2, flag = 1)))
        // Same count repeated should not trigger again
        assertFalse(detector.onMediaCount(GlassesEvent.MediaCount(photos = 10, videos = 0, audio = 2, flag = 1)))
        // Video count change without photo increment should not trigger
        assertFalse(detector.onMediaCount(GlassesEvent.MediaCount(photos = 10, videos = 1, audio = 2, flag = 1)))
        // Next photo press triggers
        assertTrue(detector.onMediaCount(GlassesEvent.MediaCount(photos = 11, videos = 1, audio = 2, flag = 1)))
    }

    @Test
    fun detectsFirstCameraPhotoWhenNotSeededYet() {
        val detector = MediaPhotoDetector()
        assertTrue(detector.onMediaCount(GlassesEvent.MediaCount(photos = 10, videos = 0, audio = 2, flag = 1)))
        assertFalse(detector.onMediaCount(GlassesEvent.MediaCount(photos = 10, videos = 0, audio = 2, flag = 1)))
    }
}
