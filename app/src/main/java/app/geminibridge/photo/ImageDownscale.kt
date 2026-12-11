package app.geminibridge.photo

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 폰 카메라 원본(수 MB, 4000px 이상)을 긴 변 maxSide 로 줄인 JPEG 로 만든다.
 * 메뉴·간판 글자를 읽기엔 1600px 이면 충분하고, 갤러리 저장과 Gemini 업로드가 빨라진다.
 */
object ImageDownscale {
    const val DEFAULT_MAX_SIDE = 1600

    /** 긴 변이 maxSide 를 넘지 않게 비율을 지켜 줄인 크기(작으면 그대로) */
    fun targetSize(w: Int, h: Int, maxSide: Int): Pair<Int, Int> {
        val long = maxOf(w, h)
        if (long <= maxSide) return w to h
        val scale = maxSide.toDouble() / long
        return Math.round(w * scale).toInt() to Math.round(h * scale).toInt()
    }

    /** 디코딩할 때 쓸 2의 거듭제곱 축소 배수 — 줄인 뒤에도 긴 변이 maxSide 이상이 되게 한다 */
    fun sampleSize(w: Int, h: Int, maxSide: Int): Int {
        val long = maxOf(w, h)
        var s = 1
        while (long / (s * 2) >= maxSide) s *= 2
        return s
    }

    /** 실패하면 null. EXIF 회전을 픽셀에 반영한다(카메라 원본은 회전 정보만 달고 옆으로 누운 경우가 많다). */
    fun downscaleJpeg(file: File, maxSide: Int = DEFAULT_MAX_SIDE, quality: Int = 85): ByteArray? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxSide) }
        val decoded = BitmapFactory.decodeFile(file.path, opts) ?: return null
        val (tw, th) = targetSize(decoded.width, decoded.height, maxSide)
        val scaled = if (tw == decoded.width && th == decoded.height) decoded else Bitmap.createScaledBitmap(decoded, tw, th, true)
        val degrees = when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        val upright = if (degrees == 0f) scaled else Bitmap.createBitmap(scaled, 0, 0, scaled.width, scaled.height, Matrix().apply { postRotate(degrees) }, true)
        ByteArrayOutputStream().use { out ->
            upright.compress(Bitmap.CompressFormat.JPEG, quality, out)
            out.toByteArray()
        }
    }.getOrNull()
}
