package app.geminibridge.glasses

import org.junit.Assert.assertEquals
import org.junit.Test

class SystemSoundLevelTest {
    @Test
    fun mapsZeroToTenOntoGlassesRange() {
        // 2026-12-10 실측 안경 시스템 음량 범위 0~16
        assertEquals(0, SystemSoundLevel.toGlasses(0, 0, 16))
        assertEquals(2, SystemSoundLevel.toGlasses(1, 0, 16))
        assertEquals(8, SystemSoundLevel.toGlasses(5, 0, 16))
        assertEquals(16, SystemSoundLevel.toGlasses(10, 0, 16))
        assertEquals(16, SystemSoundLevel.toGlasses(15, 0, 16))
    }
}
