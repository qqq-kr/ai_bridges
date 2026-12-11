package app.geminibridge.glasses

object NotifyParser {
    fun parse(loadData: ByteArray): GlassesEvent? {
        if (loadData.size <= 6) return null
        return when (val type = loadData[6].toInt() and 0xFF) {
            0x01 -> {
                if (loadData.size >= 13) {
                    GlassesEvent.MediaCount(
                        photos = u16(loadData, 7),
                        videos = u16(loadData, 9),
                        audio = u16(loadData, 11),
                        flag = if (loadData.size > 13) loadData[13].toInt() and 0xFF else 0,
                    )
                } else {
                    GlassesEvent.Unknown(type)
                }
            }
            0x02 -> if (loadData.size > 9 && u8(loadData, 9) == SOURCE_GLASSES_BUTTON) {
                GlassesEvent.GlassesAiPhoto
            } else {
                GlassesEvent.PhotoReady
            }
            0x03 -> {
                if (loadData.size > 7 && (loadData[7].toInt() and 0xFF) == 1) {
                    GlassesEvent.AiButton
                } else {
                    GlassesEvent.Unknown(type)
                }
            }
            0x05 -> GlassesEvent.Battery(loadData.copyOf())
            0x0B -> GlassesEvent.Temperature(if (loadData.size > 7) u8(loadData, 7) else -1)
            0x08 -> {
                if (loadData.size >= 11) {
                    val ip = "${u8(loadData, 7)}.${u8(loadData, 8)}.${u8(loadData, 9)}.${u8(loadData, 10)}"
                    GlassesEvent.WifiIp(ip)
                } else {
                    GlassesEvent.Unknown(type)
                }
            }
            0x09 -> {
                val code = if (loadData.size > 7) u8(loadData, 7) else -1
                GlassesEvent.WifiError(code)
            }
            else -> GlassesEvent.Unknown(type)
        }
    }

    private const val SOURCE_GLASSES_BUTTON = 2

    private fun u8(data: ByteArray, offset: Int): Int = data[offset].toInt() and 0xFF

    private fun u16(data: ByteArray, offset: Int): Int =
        u8(data, offset) or (u8(data, offset + 1) shl 8)
}
