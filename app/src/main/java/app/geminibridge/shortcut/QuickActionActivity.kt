package app.geminibridge.shortcut

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import app.geminibridge.log.EventLog
import app.geminibridge.photo.ImageDownscale
import app.geminibridge.service.BridgeService
import app.geminibridge.util.Notifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 빠른 설정 타일·앱 바로가기·홈 버튼이 거치는 투명한 중간 화면.
 * - Live·번역: 서비스에 넘기고 바로 닫는다(서비스가 꺼져 있으면 켠다).
 * - 폰 사진: 기본 카메라 앱으로 찍고 → 1600px 로 줄여 → 서비스가 Live 에 붙여 묻는다.
 */
class QuickActionActivity : ComponentActivity() {
    private var shotPath: String? = null

    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val shot = shotPath?.let(::File)
        if (!ok || shot == null || !shot.exists() || shot.length() == 0L) {
            EventLog.add("quick", "폰 사진 촬영 취소")
            shot?.delete()
            finish()
            return@registerForActivityResult
        }
        lifecycleScope.launch {
            val bytes = withContext(Dispatchers.IO) { ImageDownscale.downscaleJpeg(shot).also { shot.delete() } }
            if (bytes == null) {
                Notifier.notifyAlert(this@QuickActionActivity, "사진을 읽지 못했습니다")
            } else {
                val out = withContext(Dispatchers.IO) {
                    File(sharedDir(), "phone_send_${System.currentTimeMillis()}.jpg").apply { writeBytes(bytes) }
                }
                EventLog.add("quick", "폰 사진 ${bytes.size / 1024}KB 준비 — 서비스로 넘김")
                BridgeService.runQuick(this@QuickActionActivity, QuickAction.PHONE_PHOTO, out.path)
            }
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        shotPath = savedInstanceState?.getString(KEY_SHOT)
        if (savedInstanceState != null) return // 카메라에서 돌아오며 다시 만들어진 경우 — 결과만 기다린다
        val action = QuickAction.fromId(intent.getStringExtra(EXTRA_QUICK))
        if (action == null) {
            finish()
            return
        }
        if (action == QuickAction.PHONE_PHOTO) {
            startCamera()
        } else {
            BridgeService.runQuick(this, action, null)
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_SHOT, shotPath)
    }

    private fun startCamera() {
        val file = File(sharedDir(), "phone_shot_${System.currentTimeMillis()}.jpg")
        shotPath = file.path
        val uri: Uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        runCatching { takePicture.launch(uri) }.onFailure {
            EventLog.add("quick", "카메라 앱 열기 실패: ${it.message}")
            Notifier.notifyAlert(this, "카메라 앱을 열 수 없습니다")
            finish()
        }
    }

    private fun sharedDir(): File = File(cacheDir, "shared").apply { mkdirs() }

    companion object {
        const val EXTRA_QUICK = "quick"
        private const val KEY_SHOT = "shot"

        fun intent(ctx: Context, action: QuickAction): Intent =
            Intent(ctx, QuickActionActivity::class.java)
                .setAction(ACTION_QUICK)
                .putExtra(EXTRA_QUICK, action.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        const val ACTION_QUICK = "app.geminibridge.QUICK"
    }
}
