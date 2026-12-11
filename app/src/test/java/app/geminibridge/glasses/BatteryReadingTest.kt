package app.geminibridge.glasses

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BatteryReadingTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun parsesSeekerFrame() =
        assertEquals(BatteryReading(27, false), BatteryReading.fromNotify(bytes(188, 115, 3, 0, 107, 49, 5, 27, 0)))

    @Test
    fun chargingByte() =
        assertEquals(BatteryReading(80, true), BatteryReading.fromNotify(bytes(188, 115, 3, 0, 0, 0, 5, 80, 1)))

    @Test
    fun shortFrameIsNull() = assertNull(BatteryReading.fromNotify(bytes(0, 0, 0, 0, 0, 0, 5, 80)))

    @Test
    fun overHundredIsNull() = assertNull(BatteryReading.fromNotify(bytes(0, 0, 0, 0, 0, 0, 5, 101, 0)))
}
