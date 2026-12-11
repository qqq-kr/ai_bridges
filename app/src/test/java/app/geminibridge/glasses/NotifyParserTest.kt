package app.geminibridge.glasses

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotifyParserTest {
    private fun bytes(vararg values: Int): ByteArray =
        ByteArray(values.size) { index -> values[index].toByte() }

    @Test
    fun parsesAiButtonPress() {
        assertEquals(
            GlassesEvent.AiButton,
            NotifyParser.parse(bytes(0, 0, 0, 0, 0, 0, 0x03, 1)),
        )
    }

    @Test
    fun ignoresAiButtonReleaseOrEcho() {
        assertTrue(NotifyParser.parse(bytes(0, 0, 0, 0, 0, 0, 0x03, 0)) is GlassesEvent.Unknown)
    }

    @Test
    fun handlesTruncatedAiButtonFrameWithoutException() {
        assertTrue(NotifyParser.parse(bytes(0, 0, 0, 0, 0, 0, 0x03)) is GlassesEvent.Unknown)
    }

    @Test
    fun parsesPhotoReady() {
        assertEquals(
            GlassesEvent.PhotoReady,
            NotifyParser.parse(bytes(0, 0, 0, 0, 0, 0, 0x02)),
        )
    }

    @Test
    fun parsesBatteryAndTemperatureEvents() {
        assertTrue(NotifyParser.parse(bytes(0, 0, 0, 0, 0, 0, 0x05, 80)) is GlassesEvent.Battery)
        assertEquals(GlassesEvent.Temperature(35), NotifyParser.parse(bytes(0, 0, 0, 0, 0, 0, 0x0b, 35)))
    }

    @Test
    fun parsesMediaCountReportFromCameraButton() {
        assertEquals(
            GlassesEvent.MediaCount(photos = 10, videos = 0, audio = 2, flag = 1),
            NotifyParser.parse(bytes(188, 115, 8, 0, 75, 199, 1, 10, 0, 0, 0, 2, 0, 1)),
        )
    }

    @Test
    fun parsesWifiIpAndWifiErrorNotifies() {
        assertEquals(
            GlassesEvent.WifiIp("192.168.49.40"),
            NotifyParser.parse(bytes(188, 115, 5, 0, 0, 0, 0x08, 192, 168, 49, 40)),
        )
        assertEquals(
            GlassesEvent.WifiError(255),
            NotifyParser.parse(bytes(188, 115, 2, 0, 0, 0, 0x09, 255)),
        )
    }

    @Test
    fun photoReadyFromAppRequestVersusGlassesOwnAiPhoto() {
        // 2026-12-10 실측: 앱이 요청한 AI 사진은 byte9=1, 녹음 버튼 2회로 안경이 직접 찍은 AI 사진은 byte9=2
        assertEquals(GlassesEvent.PhotoReady, NotifyParser.parse(bytes(188, 115, 5, 0, 205, 147, 2, 0, 13, 1, 0)))
        assertEquals(GlassesEvent.GlassesAiPhoto, NotifyParser.parse(bytes(188, 115, 5, 0, 205, 99, 2, 0, 13, 2, 0)))
        assertEquals(GlassesEvent.PhotoReady, NotifyParser.parse(bytes(188, 115, 1, 0, 0, 0, 2)))
    }

    @Test
    fun returnsNullForShortData() {
        assertNull(NotifyParser.parse(bytes(1, 2, 3)))
        assertNull(NotifyParser.parse(bytes(0, 0, 0, 0, 0, 0)))
    }
}
