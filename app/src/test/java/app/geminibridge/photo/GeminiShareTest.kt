package app.geminibridge.photo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiShareTest {
    @Test
    fun buildsJpegShareSpecWithReadPermissionAndPrompt() {
        val spec = GeminiShare.shareSpec(
            pkg = "com.google.android.apps.bard",
            prompt = "이 사진에 뭐가 있어?",
        )

        assertEquals(GeminiShare.ACTION_SEND, spec.action)
        assertEquals("image/jpeg", spec.type)
        assertTrue((spec.flags and GeminiShare.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        assertTrue((spec.flags and GeminiShare.FLAG_ACTIVITY_NEW_TASK) != 0)
        assertEquals("com.google.android.apps.bard", spec.pkg)
        assertEquals("이 사진에 뭐가 있어?", spec.text)
    }

    @Test
    fun omitsTextWhenPromptIsNullOrBlank() {
        assertNull(GeminiShare.shareSpec("com.google.android.apps.bard", null).text)
        assertNull(GeminiShare.shareSpec("com.google.android.apps.bard", "   ").text)
    }
}
