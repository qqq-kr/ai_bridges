package app.geminibridge.glasses

/** 앱의 촬영음 크기(0~10)를 안경 시스템 음량 범위(보통 0~16)로 비례 변환. 0 은 항상 최솟값(끔). */
object SystemSoundLevel {
    fun toGlasses(level: Int, min: Int, max: Int): Int {
        val l = level.coerceIn(0, 10)
        if (l == 0 || max <= min) return min
        return (min + Math.round((max - min) * l / 10f)).coerceIn(min + 1, max)
    }
}
