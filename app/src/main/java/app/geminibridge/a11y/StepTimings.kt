package app.geminibridge.a11y

import java.util.Locale

/** 단계별 걸린 시간을 한 줄로: "사진 흐름 1.8s: START_LIVE 1.2 / LIVE_ATTACH_PLUS 0.6" */
object StepTimings {
    fun format(label: String, steps: List<Pair<Target, Long>>): String {
        val total = steps.sumOf { it.second }
        val parts = steps.joinToString(" / ") { (t, ms) -> "$t ${sec(ms)}" }
        return "$label ${sec(total)}s:" + if (parts.isEmpty()) "" else " $parts"
    }

    private fun sec(ms: Long): String = String.format(Locale.US, "%.1f", ms / 1000.0)
}
