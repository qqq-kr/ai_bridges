package app.geminibridge.video

import java.text.SimpleDateFormat
import java.util.Locale

object WifiPhotoParser {
    fun parsePhotoFileNames(mediaConfig: String): List<String> =
        mediaConfig
            .lineSequence()
            .map { it.trim() }
            .filter { line ->
                line.isNotEmpty() &&
                    (line.endsWith(".jpg", ignoreCase = true) || line.endsWith(".jpeg", ignoreCase = true))
            }
            .toList()

    fun parseTakenTimeMillis(fileName: String): Long? {
        val baseName = fileName.substringAfterLast('/')
        val digits = baseName.takeWhile { it.isDigit() }
        if (digits.length < 14) return null
        return runCatching {
            val base = digits.substring(0, 14)
            val sdf = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { isLenient = false }
            val date = sdf.parse(base) ?: return null
            val ms = digits.substring(14).take(3).toIntOrNull() ?: 0
            date.time + ms
        }.getOrNull()
    }

    /** 안경 시계가 폰보다 늦을 수 있는 허용치. */
    const val CLOCK_SKEW_TOLERANCE_MS = 30_000L

    /**
     * 파일명의 촬영 시각이 셔터 시점(폰 시계) 이후인지 확인한다.
     * 안경 시계가 초기화되면 "가장 늦은 파일명"이 방금 찍은 사진이 아닐 수 있다(2026-12-10 실측:
     * 02:33:58 셔터 후 02:13:32 사진을 가져옴). 시각을 증명할 수 없으면 신선하지 않은 것으로 본다.
     */
    fun isFreshCapture(fileName: String, shutterAtMs: Long): Boolean {
        val taken = parseTakenTimeMillis(fileName) ?: return false
        return taken >= shutterAtMs - CLOCK_SKEW_TOLERANCE_MS
    }

    fun selectLatestPhoto(mediaConfig: String): String? {
        val photos = parsePhotoFileNames(mediaConfig)
        if (photos.isEmpty()) return null
        return photos.maxWithOrNull(
            compareBy<String> { parseTakenTimeMillis(it) ?: Long.MIN_VALUE }
                .thenBy { it },
        )
    }

    fun buildCandidateIps(bleIp: String?, groupOwnerIp: String?, isPhoneGroupOwner: Boolean): List<String> {
        val result = LinkedHashSet<String>()
        fun addIfValid(ip: String?) {
            val trimmed = ip?.trim().orEmpty()
            if (trimmed.isNotEmpty() && trimmed != "0.0.0.0" && trimmed.startsWith("192.168.")) {
                result.add(trimmed)
            }
        }
        addIfValid(bleIp)
        if (!isPhoneGroupOwner) {
            addIfValid(groupOwnerIp)
        }
        if (result.isEmpty()) {
            addIfValid("192.168.49.1")
        }
        return result.toList()
    }
}
