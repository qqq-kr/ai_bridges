package app.geminibridge.gemini

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GeminiTargetsTest {
    @Test
    fun resolvesFallbackCandidateWhenOnlyGoogleAppInstalled() {
        assertEquals(
            "com.google.android.googlequicksearchbox",
            GeminiTargets.resolve(setOf("com.google.android.googlequicksearchbox")),
        )
    }

    @Test
    fun prefersPrimaryCandidateWhenBothInstalled() {
        assertEquals(
            "com.google.android.apps.bard",
            GeminiTargets.resolve(
                setOf(
                    "com.google.android.googlequicksearchbox",
                    "com.google.android.apps.bard",
                ),
            ),
        )
    }

    @Test
    fun returnsNullWhenNoCandidateInstalled() {
        assertNull(GeminiTargets.resolve(emptySet()))
    }
}
