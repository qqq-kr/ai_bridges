package app.geminibridge.gemini

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import app.geminibridge.log.EventLog
import app.geminibridge.util.Notifier

/**
 * 화면이 꺼진 채 잠겨 있으면 시스템이 잠금 해제 요청을 바로 취소한다(2026-12-11 18:11 Seeker: 0.3초 만에 취소).
 * 그때 하려던 WakeActivity 동작을 30초 동안 기억했다가, 사용자가 잠금을 풀면(USER_PRESENT) 다시 실행한다.
 */
object UnlockRetry {
    const val WINDOW_MS = 30_000L
    private val pending = PendingUnlock<Intent>(WINDOW_MS)
    private val main = Handler(Looper.getMainLooper())
    private var receiver: BroadcastReceiver? = null
    private var expire: Runnable? = null

    fun remember(ctx: Context, wakeIntent: Intent) {
        val app = ctx.applicationContext
        pending.set(Intent(wakeIntent), System.currentTimeMillis())
        EventLog.add("wake", "잠금 해제 대기: 풀리면 다시 실행(최대 ${WINDOW_MS / 1000}초)")
        main.post {
            if (receiver == null) {
                val r = object : BroadcastReceiver() {
                    override fun onReceive(c: Context, i: Intent) = onUnlocked(app)
                }
                ContextCompat.registerReceiver(app, r, IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_NOT_EXPORTED)
                receiver = r
            }
            expire?.let(main::removeCallbacks)
            expire = Runnable {
                stop(app)
                pending.clear()
                EventLog.add("wake", "잠금이 ${WINDOW_MS / 1000}초 안에 안 풀려 동작 취소")
            }.also { main.postDelayed(it, WINDOW_MS) }
        }
    }

    private fun onUnlocked(app: Context) {
        val intent = pending.take(System.currentTimeMillis())
        stop(app)
        if (intent == null) return
        EventLog.add("wake", "잠금 해제됨 — 기다리던 동작 다시 실행")
        runCatching { app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Notifier.notifyAlert(app, "동작을 다시 실행하지 못했습니다") }
    }

    private fun stop(app: Context) {
        expire?.let(main::removeCallbacks)
        expire = null
        receiver?.let { runCatching { app.unregisterReceiver(it) } }
        receiver = null
    }
}
