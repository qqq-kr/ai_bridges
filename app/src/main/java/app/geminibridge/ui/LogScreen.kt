package app.geminibridge.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.geminibridge.log.EventLog

/** 로그 전용 화면: 최근 줄이 위, 지우기·공유(텍스트) */
@Composable
fun LogScreen(lines: List<String>, padding: PaddingValues, context: Context) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("이벤트 로그 (${lines.size}/200)", style = MaterialTheme.typography.titleMedium)
                Row {
                    TextButton(onClick = { shareLog(context, lines) }, enabled = lines.isNotEmpty()) { Text("공유") }
                    TextButton(onClick = { EventLog.clear() }) { Text("지우기") }
                }
            }
        }
        if (lines.isEmpty()) {
            item { Text("아직 기록된 이벤트가 없습니다.", style = MaterialTheme.typography.bodySmall) }
        } else {
            items(lines.asReversed()) { line ->
                Text(line, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp)
            }
        }
    }
}

private fun shareLog(context: Context, lines: List<String>) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "Gemini Bridge 로그")
        putExtra(Intent.EXTRA_TEXT, lines.joinToString("\n"))
    }
    context.startActivity(Intent.createChooser(send, "로그 공유").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
