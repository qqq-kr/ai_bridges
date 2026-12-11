package app.geminibridge.log

import android.util.Log
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

object EventLog {
    private const val MAX_LINES = 200
    private val timeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

    var logcat: (String, String) -> Unit = { tag, msg ->
        Log.i("GeminiBridge/$tag", msg)
    }

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    fun add(tag: String, msg: String) {
        val timestamp = LocalTime.now().format(timeFormatter)
        val formatted = "$timestamp [$tag] $msg"
        _lines.update { current ->
            val next = current + formatted
            if (next.size > MAX_LINES) next.takeLast(MAX_LINES) else next
        }
        runCatching { logcat(tag, msg) }
    }

    fun clear() {
        _lines.value = emptyList()
    }
}
