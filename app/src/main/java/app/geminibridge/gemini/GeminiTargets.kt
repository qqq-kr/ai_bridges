package app.geminibridge.gemini

import android.content.pm.PackageManager

object GeminiTargets {
    val CANDIDATES: List<String> = listOf(
        "com.google.android.apps.bard",
        "com.google.android.googlequicksearchbox",
    )

    fun resolve(installed: Set<String>): String? =
        CANDIDATES.firstOrNull { it in installed }

    fun resolveInstalled(pm: PackageManager): String? {
        val installed = CANDIDATES.filterTo(mutableSetOf()) { pkg ->
            pm.getLaunchIntentForPackage(pkg) != null
        }
        return resolve(installed)
    }
}
