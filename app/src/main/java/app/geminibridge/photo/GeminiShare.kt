package app.geminibridge.photo

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import app.geminibridge.log.EventLog
import java.io.File

data class ShareSpec(
    val action: String,
    val type: String,
    val flags: Int,
    val pkg: String,
    val text: String?,
)

object GeminiShare {
    const val ACTION_SEND = "android.intent.action.SEND"
    const val MIME_JPEG = "image/jpeg"
    const val FLAG_GRANT_READ_URI_PERMISSION = 0x00000001
    const val FLAG_ACTIVITY_NEW_TASK = 0x10000000

    fun shareSpec(pkg: String, prompt: String?): ShareSpec = ShareSpec(
        action = ACTION_SEND,
        type = MIME_JPEG,
        flags = FLAG_GRANT_READ_URI_PERMISSION or FLAG_ACTIVITY_NEW_TASK,
        pkg = pkg,
        text = prompt?.takeIf { it.isNotBlank() },
    )

    fun buildIntent(uri: Uri, pkg: String, prompt: String?): Intent {
        val spec = shareSpec(pkg, prompt)
        return Intent(spec.action).apply {
            type = spec.type
            putExtra(Intent.EXTRA_STREAM, uri)
            if (spec.text != null) {
                putExtra(Intent.EXTRA_TEXT, spec.text)
            }
            setPackage(spec.pkg)
            addFlags(spec.flags)
            clipData = ClipData.newRawUri("photo", uri)
        }
    }

    fun saveJpeg(ctx: Context, bytes: ByteArray): Uri {
        val dir = File(ctx.cacheDir, "shared").apply { mkdirs() }
        val file = File(dir, "last.jpg")
        file.writeBytes(bytes)
        return FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
    }

    /**
     * Saves the JPEG into MediaStore (Pictures/GeminiBridge) so Android's Photo Picker
     * immediately shows it as the newest (top-left) photo during an active Gemini Live session.
     */
    /** 사진 선택기가 붙이는 분 표시(예: "오전 11:29")와 같은 형식. */
    fun pickerMinuteLabel(ms: Long): String =
        java.text.SimpleDateFormat("a h:mm", java.util.Locale.KOREAN).format(java.util.Date(ms))

    /** 이 앱이 저장한 사진 중 [ms] 와 같은 '분'에 찍힌 사진 수(선택기 맨 앞에 같은 분 표시가 몇 장 있을지 계산용). */
    fun countOwnPhotosInSameMinute(ctx: Context, ms: Long): Int {
        val start = ms - ms % 60_000L
        return runCatching {
            ctx.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Images.Media._ID),
                "${MediaStore.Images.Media.DATE_TAKEN} >= ? AND ${MediaStore.Images.Media.DATE_TAKEN} < ?",
                arrayOf(start.toString(), (start + 60_000L).toString()),
                null,
            )?.use { it.count } ?: 0
        }.getOrDefault(0)
    }

    fun saveToGallery(ctx: Context, bytes: ByteArray, displayName: String? = null): Uri? {
        val nowMs = System.currentTimeMillis()
        val resolver = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName ?: "glasses_$nowMs.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, MIME_JPEG)
            put(
                MediaStore.Images.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_PICTURES}/GeminiBridge",
            )
            put(MediaStore.Images.Media.DATE_TAKEN, nowMs)
            put(MediaStore.Images.Media.DATE_ADDED, nowMs / 1000L)
            put(MediaStore.Images.Media.DATE_MODIFIED, nowMs / 1000L)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: run {
                resolver.delete(uri, null, null)
                return null
            }
            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            EventLog.add("photo", "갤러리 저장 완료: $uri (${bytes.size} bytes)")
            uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            EventLog.add("photo", "갤러리 저장 실패: ${e.message}")
            null
        }
    }
}
