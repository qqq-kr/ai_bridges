package app.geminibridge.gemini

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import app.geminibridge.a11y.ClickStep
import app.geminibridge.a11y.LiveClickPlan
import app.geminibridge.a11y.LiveClickerService
import app.geminibridge.log.EventLog
import app.geminibridge.mapping.BridgeAction
import app.geminibridge.photo.GeminiShare
import app.geminibridge.util.Notifier

class WakeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val keyguardManager = getSystemService(KeyguardManager::class.java)
        if (keyguardManager != null && keyguardManager.isKeyguardLocked) {
            EventLog.add("wake", "잠금 해제 요청")
            keyguardManager.requestDismissKeyguard(
                this,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() {
                        EventLog.add("wake", "잠금 해제 성공")
                        proceedAfterUnlock()
                    }

                    override fun onDismissCancelled() {
                        Notifier.notifyAlert(this@WakeActivity, "폰 잠금을 풀어 주세요")
                        UnlockRetry.remember(this@WakeActivity, intent)
                        finish()
                    }

                    override fun onDismissError() {
                        Notifier.notifyAlert(this@WakeActivity, "폰 잠금을 풀어 주세요")
                        UnlockRetry.remember(this@WakeActivity, intent)
                        finish()
                    }
                },
            )
        } else {
            proceedAfterUnlock()
        }
    }

    private fun proceedAfterUnlock() {
        if (intent.getStringExtra(EXTRA_ACTION) == BridgeAction.OPEN_TRANSLATE.name) {
            val stop = intent.getBooleanExtra(EXTRA_TRANSLATE_STOP, false)
            val launch = packageManager.getLaunchIntentForPackage(TRANSLATE_PKG)
            if (launch == null) {
                Notifier.notifyAlert(this, "구글 번역 앱이 설치되어 있지 않습니다")
            } else {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (stop) LiveClickerService.requestTranslateStop() else LiveClickerService.requestTranslateLive()
                runCatching { startActivity(launch) }
                    .onSuccess { EventLog.add("translate", if (stop) "구글 번역 앞으로 → 종료" else "구글 번역 실행 → 실시간 번역 → 시작") }
                    .onFailure { EventLog.add("translate", "구글 번역 실행 실패: ${it.message}") }
            }
            finish()
            return
        }
        val pkg = GeminiTargets.resolveInstalled(packageManager)
        if (pkg == null) {
            Notifier.notifyAlert(this, "Gemini 앱을 찾을 수 없습니다")
            finish()
            return
        }

        if (intent.getBooleanExtra(EXTRA_ATTACH_IN_LIVE, false)) {
            val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
            if (launchIntent == null) {
                Notifier.notifyAlert(this, "Gemini 앱을 찾을 수 없습니다")
                finish()
                return
            }
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            LiveClickerService.requestAttachInLive()
            runCatching {
                startActivity(launchIntent)
                EventLog.add("photo", "Live 중 사진 첨부 시퀀스 실행: pkg=$pkg")
            }.onFailure { error ->
                EventLog.add("photo", "Gemini Live 복귀 실패: ${error.message}")
            }
            finish()
            return
        }

        val shareUriString = intent.getStringExtra(EXTRA_SHARE_URI)
        if (!shareUriString.isNullOrBlank()) {
            val uri = Uri.parse(shareUriString)
            val prompt = intent.getStringExtra(EXTRA_SHARE_PROMPT)
            val shareIntent = GeminiShare.buildIntent(uri, pkg, prompt)
            grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)

            val a11yEnabled = LiveClickerService.isEnabled(this)
            val shareSteps = LiveClickPlan.planShare(a11yEnabled, liveActive = false)
            if (shareSteps.isNotEmpty()) {
                LiveClickerService.requestShareAndLive()
            } else {
                Notifier.notifyAlert(this, "접근성 서비스를 켜 주세요")
            }

            runCatching {
                startActivity(shareIntent)
                EventLog.add("photo", "Gemini 사진 공유 실행: pkg=$pkg steps=$shareSteps")
            }.onFailure { error ->
                EventLog.add("photo", "Gemini 사진 공유 실패: ${error.message}")
                Notifier.notifyAlert(this, "Gemini 앱으로 사진을 공유하지 못했습니다")
            }
            finish()
            return
        }

        val actionName = intent.getStringExtra(EXTRA_ACTION)
        val action = runCatching { BridgeAction.valueOf(actionName.orEmpty()) }
            .getOrDefault(BridgeAction.OPEN_GEMINI)

        val a11yEnabled = LiveClickerService.isEnabled(this)
        val liveActive = LiveClickerService.liveActive.value
        val step = LiveClickPlan.plan(action, a11yEnabled = a11yEnabled, liveActive = liveActive)

        if (action == BridgeAction.TOGGLE_LIVE && !a11yEnabled) {
            Notifier.notifyAlert(this, "접근성 서비스를 켜 주세요")
        }

        val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
        if (launchIntent == null) {
            Notifier.notifyAlert(this, "Gemini 앱을 찾을 수 없습니다")
            finish()
            return
        }
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        if (step is ClickStep.Click) {
            LiveClickerService.request(step.target)
        }

        runCatching {
            startActivity(launchIntent)
            EventLog.add("gemini", "Gemini 실행: pkg=$pkg action=$action step=$step")
        }.onFailure { error ->
            EventLog.add("gemini", "Gemini 실행 실패: ${error.message}")
            Notifier.notifyAlert(this, "Gemini 앱을 열지 못했습니다")
        }
        finish()
    }

    companion object {
        const val EXTRA_ACTION = "action"
        const val TRANSLATE_PKG = "com.google.android.apps.translate"
        const val EXTRA_TRANSLATE_STOP = "translate_stop"

        fun launchTranslate(ctx: Context, stop: Boolean) {
            val intent = Intent(ctx, WakeActivity::class.java).apply {
                putExtra(EXTRA_ACTION, BridgeAction.OPEN_TRANSLATE.name)
                putExtra(EXTRA_TRANSLATE_STOP, stop)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            ctx.startActivity(intent)
        }
        const val EXTRA_SHARE_URI = "share_uri"
        const val EXTRA_SHARE_PROMPT = "share_prompt"
        const val EXTRA_ATTACH_IN_LIVE = "attach_in_live"

        fun launch(ctx: Context, action: BridgeAction) {
            val intent = Intent(ctx, WakeActivity::class.java).apply {
                putExtra(EXTRA_ACTION, action.name)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            ctx.startActivity(intent)
        }

        fun launchShare(ctx: Context, uri: Uri, prompt: String?) {
            val intent = Intent(ctx, WakeActivity::class.java).apply {
                putExtra(EXTRA_SHARE_URI, uri.toString())
                if (!prompt.isNullOrBlank()) {
                    putExtra(EXTRA_SHARE_PROMPT, prompt)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            ctx.startActivity(intent)
        }

        fun launchAttachInLive(ctx: Context) {
            val intent = Intent(ctx, WakeActivity::class.java).apply {
                putExtra(EXTRA_ATTACH_IN_LIVE, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            ctx.startActivity(intent)
        }
    }
}
