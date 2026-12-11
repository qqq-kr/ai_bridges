package app.geminibridge.glasses

/**
 * 안경 배터리. BLE notify 0x05: raw[7] = 배터리 %, raw[8] = 충전 중(0 아니면 true).
 * 근거: 참고 앱 CyanBridge DeviceConnectionCoordinator, 2026-12-11 Seeker 로그(39→21% 감소).
 */
data class BatteryReading(val percent: Int, val charging: Boolean) {
    companion object {
        fun fromNotify(raw: ByteArray): BatteryReading? {
            if (raw.size < 9) return null
            val pct = raw[7].toInt() and 0xFF
            if (pct > 100) return null
            return BatteryReading(pct, (raw[8].toInt() and 0xFF) != 0)
        }
    }
}
