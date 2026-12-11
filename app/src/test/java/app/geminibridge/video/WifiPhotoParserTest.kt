package app.geminibridge.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WifiPhotoParserTest {
    private fun ms(stamp: String): Long = WifiPhotoParser.parseTakenTimeMillis(stamp)!!

    @Test
    fun rejectsPhotoOlderThanShutter_realCase20261210() {
        // 실측: 02:33:58 셔터 후 최신으로 고른 파일이 02:13:32 사진이었다(안경 시계 초기화 추정).
        val shutterAt = ms("20261210023358000.jpg")
        org.junit.Assert.assertFalse(
            WifiPhotoParser.isFreshCapture("20261210021332989.jpg", shutterAtMs = shutterAt),
        )
    }

    @Test
    fun acceptsPhotoTakenAroundShutterWithClockSkew() {
        val shutterAt = ms("20261210023358000.jpg")
        org.junit.Assert.assertTrue(WifiPhotoParser.isFreshCapture("20261210023359500.jpg", shutterAtMs = shutterAt))
        // 안경 시계가 폰보다 조금 늦어도 허용 (30초 이내)
        org.junit.Assert.assertTrue(WifiPhotoParser.isFreshCapture("20261210023335000.jpg", shutterAtMs = shutterAt))
    }

    @Test
    fun rejectsUntimestampedNameBecauseFreshnessCannotBeProven() {
        org.junit.Assert.assertFalse(WifiPhotoParser.isFreshCapture("IMG_0010.jpg", shutterAtMs = 0L))
    }

    @Test
    fun selectsNewestTimestampedJpgAndIgnoresOtherMedia() {
        val config = """
            20261209010000100.jpg
            20261209010500999.mp4
            20261209010230500.jpg
            20261209010230200.JPEG
            20261209010900000.opus
        """.trimIndent()

        assertEquals("20261209010230500.jpg", WifiPhotoParser.selectLatestPhoto(config))
    }

    @Test
    fun fallsBackToLexicographicWhenNoTimestamp() {
        val config = """
            IMG_0001.jpg
            IMG_0010.jpg
            IMG_0002.jpg
        """.trimIndent()

        assertEquals("IMG_0010.jpg", WifiPhotoParser.selectLatestPhoto(config))
    }

    @Test
    fun returnsNullWhenNoPhotosPresent() {
        val config = """
            20261209010500999.mp4
            20261209010900000.opus
        """.trimIndent()

        assertNull(WifiPhotoParser.selectLatestPhoto(config))
    }

    @Test
    fun buildsCandidateIpsWithoutPhoneGoIp() {
        assertEquals(
            listOf("192.168.49.1"),
            WifiPhotoParser.buildCandidateIps(
                bleIp = null,
                groupOwnerIp = "192.168.49.1",
                isPhoneGroupOwner = false,
            ),
        )
        assertEquals(
            listOf("192.168.49.55", "192.168.49.1"),
            WifiPhotoParser.buildCandidateIps(
                bleIp = "192.168.49.55",
                groupOwnerIp = "192.168.49.1",
                isPhoneGroupOwner = false,
            ),
        )
        assertEquals(
            listOf("192.168.49.55"),
            WifiPhotoParser.buildCandidateIps(
                bleIp = "192.168.49.55",
                groupOwnerIp = "192.168.49.1",
                isPhoneGroupOwner = true,
            ),
        )
    }
}
