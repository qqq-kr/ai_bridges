package app.geminibridge.a11y

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import app.geminibridge.gemini.GeminiTargets
import app.geminibridge.log.EventLog
import app.geminibridge.util.Notifier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class LiveClickerService : AccessibilityService() {
    private data class QueuedStep(
        val target: Target,
        val minDelayMs: Long,
        val timeoutMs: Long,
        /** LIVE_PROMPT_INPUT 단계에서 입력칸에 넣을 글 */
        val text: String? = null,
        /** 보내기 전에 첨부 사진 업로드(불러오는 중 표시)가 끝나길 기다린다 */
        val waitUpload: Boolean = false,
        /** PICKER_FIRST_PHOTO: 방금 저장한 사진의 분 표시(예: "오전 11:29")와, 맨 앞에 그 표시가 최소 몇 장 있어야 하는지 */
        val pickerLabel: String? = null,
        val pickerMinCount: Int = 0,
        /** 이 시간 안에 대상이 안 보이면 오류 없이 남은 단계를 건너뛰고 끝낸다(갤럭시 Live 엔 입력칸이 없다, 12:46 실측) */
        val skipRestIfMissingMs: Long = 0L,
        /** 이 단계 전에 Live 화면('Live 종료' 버튼)이 보여야 한다 — 안 켜졌으면 채팅에 사진이 붙는다(사용자 보고) */
        val requireLive: Boolean = false,
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val stepQueue = ArrayDeque<QueuedStep>()
    private var activeStep: QueuedStep? = null
    private var activeNotBeforeMs: Long = 0L
    private var activeDeadlineMs: Long = 0L
    private var onSequenceCompleted: (() -> Unit)? = null
    private var pollRunnable: Runnable? = null
    private var uploadSeen = false
    private var attachOnlyFinished = false

    /** 지금 START_LIVE 단계에서 사진 칩 삭제를 이미 눌렀는지(한 단계에 한 번만 누른다) */
    private var chipCleared = false

    /** 단계별 걸린 시간(시퀀스가 끝나면 한 줄로 로그) */
    private val stepTimings = mutableListOf<Pair<Target, Long>>()
    private var stepStartedAtMs = 0L

    /** 지금 시퀀스 전체(재시도 때 어디서부터 다시 할지 고르는 데 쓴다)와 남은 재시도 횟수 */
    private var sequenceSteps: List<QueuedStep> = emptyList()
    private var retriesLeft = 0
    private var liveRetriesLeft = 0

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        EventLog.add("a11y", "LiveClickerService 연결됨 (flags=${serviceInfo?.flags})")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString()
        if (pkg == packageName && event.className?.toString()?.contains("WakeActivity") == true) {
            return
        }
        val isGemini = pkg != null && pkg in GeminiTargets.CANDIDATES
        val isPicker = pkg != null && pkg in PHOTO_PICKER_PACKAGES
        val isSystemUi = pkg == SYSTEM_UI_PACKAGE

        if (pkg == TRANSLATE_PACKAGE && event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            checkTranslateRepeat()
        }

        if (pkg != null && !isGemini && !isPicker && !isSystemUi) {
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && !isMultiStepFlowInProgress()) {
                _liveActive.value = false
            }
            return
        }

        if (activeStep == null) {
            // 할 일이 없으면 화면 읽기를 줄인다. Live 음성 애니메이션이 내용 변경 이벤트를 쏟아내고, 화면 읽기는
            // Gemini 가 바쁘면 호출마다 오래 멈춰 메인 스레드를 붙잡았다(2026-12-11 13:15~16 사진 버튼 12초 지연).
            if (!isGemini) return
            val now = SystemClock.elapsedRealtime()
            if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && now - lastIdleScanMs < IDLE_SCAN_INTERVAL_MS) return
            lastIdleScanMs = now
        }

        val rootInfo = rootInActiveWindow ?: return
        val wrappedRoot = AccessibilityUiNode(rootInfo, parent = null)

        if (isGemini && !isMultiStepFlowInProgress()) {
            val endButton = LiveButtonFinder.find(wrappedRoot, Target.END_LIVE)
            _liveActive.value = endButton != null
        }

        tryAdvanceStep(wrappedRoot, currentPkg = rootInfo.packageName?.toString())
    }

    override fun onInterrupt() {
        EventLog.add("a11y", "LiveClickerService 중단됨")
    }

    override fun onDestroy() {
        clearPending()
        if (instance === this) {
            instance = null
        }
        _liveActive.value = false
        EventLog.add("a11y", "LiveClickerService 종료됨")
        super.onDestroy()
    }

    private fun isMultiStepFlowInProgress(): Boolean {
        val current = activeStep?.target ?: return false
        return current != Target.START_LIVE && current != Target.END_LIVE
    }

    private fun scheduleSteps(steps: List<QueuedStep>, onDone: (() -> Unit)? = null, retries: Int = 0) {
        mainHandler.post {
            clearPending()
            if (steps.isEmpty()) {
                onDone?.invoke()
                return@post
            }
            onSequenceCompleted = onDone
            sequenceSteps = steps
            retriesLeft = retries
            steps.forEach { stepQueue.addLast(it) }
            activateNextStep()
        }
    }

    private fun activateNextStep() {
        stopPoll()
        activeStep?.let { done -> stepTimings += done.target to (SystemClock.elapsedRealtime() - stepStartedAtMs) }
        val next = stepQueue.removeFirstOrNull()
        if (next == null) {
            activeStep = null
            if (stepTimings.isNotEmpty()) {
                val label = if (stepTimings.any { it.first == Target.LIVE_ATTACH_PLUS }) "사진 흐름" else "동작 흐름"
                EventLog.add("a11y", StepTimings.format(label, stepTimings))
                stepTimings.clear()
            }
            val callback = onSequenceCompleted
            onSequenceCompleted = null
            if (callback != null) {
                mainHandler.postDelayed({ callback.invoke() }, 700L)
            }
            return
        }
        val now = SystemClock.elapsedRealtime()
        uploadSeen = false
        chipCleared = false
        stepStartedAtMs = now
        activeStep = next
        activeNotBeforeMs = now + next.minDelayMs
        activeDeadlineMs = now + next.timeoutMs
        EventLog.add(
            "a11y",
            "클릭 대기 시작: ${next.target} (지연 ${next.minDelayMs}ms, 최대 ${next.timeoutMs}ms)",
        )

        if (next.minDelayMs == 0L) {
            rootInActiveWindow?.let { root ->
                if (tryAdvanceStep(AccessibilityUiNode(root, parent = null), root.packageName?.toString())) {
                    return
                }
            }
        }
        startPoll()
    }

    private fun startPoll() {
        stopPoll()
        val runnable = object : Runnable {
            override fun run() {
                val step = activeStep ?: return
                val rootInfo = rootInActiveWindow
                val root = rootInfo?.let { AccessibilityUiNode(it, parent = null) }
                if (SystemClock.elapsedRealtime() > activeDeadlineMs) {
                    handleTimeout(root, step.target)
                    return
                }
                val effectiveRoot = root ?: EMPTY_ROOT
                if (tryAdvanceStep(effectiveRoot, rootInfo?.packageName?.toString())) {
                    return
                }
                mainHandler.postDelayed(this, POLL_INTERVAL_MS)
            }
        }
        pollRunnable = runnable
        mainHandler.postDelayed(runnable, POLL_INTERVAL_MS)
    }

    private fun stopPoll() {
        pollRunnable?.let { mainHandler.removeCallbacks(it) }
        pollRunnable = null
    }

    private fun tryAdvanceStep(root: UiNode, currentPkg: String?): Boolean {
        val step = activeStep ?: return false
        val now = SystemClock.elapsedRealtime()
        if (now < activeNotBeforeMs) return false
        if (now > activeDeadlineMs) {
            handleTimeout(root, step.target)
            return true
        }

        // 화면 공유 시퀀스: 이미 Live 화면이라면 START_LIVE 단계를 건너뛰고 바로 다음 단계로
        if (step.target == Target.START_LIVE && stepQueue.isNotEmpty() &&
            LiveButtonFinder.find(root, Target.END_LIVE) != null
        ) {
            EventLog.add("a11y", "이미 Live 화면 활성 상태 — START_LIVE 생략")
            _liveActive.value = true
            activateNextStep()
            return true
        }

        // 멈춘 상태: 입력창에 사진 칩이 남아 Live 버튼이 '보내기'로 바뀌었다 — 칩을 지우면 Live 버튼이 돌아온다.
        // 사진 흐름이면 큐에 남은 첨부 단계가 Live 안에서 같은 사진(갤러리 맨 앞)을 다시 붙인다.
        if (step.target == Target.START_LIVE && !chipCleared && LiveButtonFinder.isStuckWithAttachment(root)) {
            val del = LiveButtonFinder.find(root, Target.ATTACHMENT_CHIP_DELETE) as? AccessibilityUiNode
            if (del != null) {
                chipCleared = true
                val ok = clickableOf(del.nodeInfo).performAction(AccessibilityNodeInfo.ACTION_CLICK)
                EventLog.add("a11y", "멈춘 상태 감지: 입력창에 사진 칩 — 지우고 Live 켜기 (클릭 ok=$ok)")
                activeDeadlineMs += CLICK_TIMEOUT_MS
                return true
            }
        }

        // LIVE_ATTACH_PLUS 단계에서 '화면 공유 전환' 버튼이 이미 바로 보이면 '+' 생략
        if (step.target == Target.LIVE_ATTACH_PLUS &&
            stepQueue.firstOrNull()?.target == Target.LIVE_SHARE_SCREEN &&
            LiveButtonFinder.find(root, Target.LIVE_SHARE_SCREEN) != null
        ) {
            EventLog.add("a11y", "화면 공유 버튼이 바로 보임 — LIVE_ATTACH_PLUS 생략")
            activateNextStep()
            return true
        }

        // Android 14/15 SystemUI MediaProjection 팝업 처리:
        // '단일 앱 공유'가 선택돼 있으면 먼저 드롭다운 → '전체 화면 공유'로 바꾼 뒤 '지금 시작' 클릭
        if (step.target == Target.PROJECTION_START_NOW) {
            if (currentPkg != SYSTEM_UI_PACKAGE) return false

            val entireOption = LiveButtonFinder.find(root, Target.PROJECTION_ENTIRE_SCREEN_OPTION)
            val singleAppSpinner = LiveButtonFinder.find(root, Target.PROJECTION_SINGLE_APP_SPINNER)
            if (singleAppSpinner is AccessibilityUiNode && entireOption == null) {
                val clicked = singleAppSpinner.nodeInfo.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                EventLog.add("a11y", "화면공유 범위 드롭다운 클릭 (단일 앱 -> 전체 화면 전환): ok=$clicked")
                activeNotBeforeMs = SystemClock.elapsedRealtime() + 350L
                return false
            }
            if (entireOption is AccessibilityUiNode && singleAppSpinner == null) {
                // 드롭다운 목록에서 '전체 화면 공유' 항목이 열려 있는지 확인 (android:id/button1 과 별개)
                val startBtn = LiveButtonFinder.find(root, Target.PROJECTION_START_NOW)
                if (startBtn == null) {
                    val clicked = entireOption.nodeInfo.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    EventLog.add("a11y", "전체 화면 공유 옵션 선택: ok=$clicked")
                    activeNotBeforeMs = SystemClock.elapsedRealtime() + 350L
                    return false
                }
            }
        }

        if (step.target == Target.TRANSLATE_ENTRY) {
            val live = LiveButtonFinder.find(root, Target.TRANSLATE_LIVE) ?: findInAllWindows(Target.TRANSLATE_LIVE)
            if (live is AccessibilityUiNode && live.nodeInfo.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                EventLog.add("a11y", "번역 첫 화면 — '실시간 번역' 클릭")
                stepQueue.addFirst(QueuedStep(target = Target.TRANSLATE_START, minDelayMs = 700L, timeoutMs = 6_000L))
                activateNextStep()
                return true
            }
            val mic = findTranslateMicToggle()
            if (mic != null && translatePaused() == false) {
                EventLog.add("a11y", "번역이 이미 돌고 있음 — 재개 클릭 생략")
                activateNextStep()
                return true
            }
            if (mic != null && translatePaused() == true) {
                val ok = mic.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                EventLog.add("a11y", "번역 세션 화면 — 마이크(재개) 클릭 ok=$ok")
                if (ok) { activateNextStep(); return true }
            }
            return false
        }

        if (step.target == Target.TRANSLATE_MIC_TOGGLE) {
            val mic = findTranslateMicToggle() ?: return false
            if (translatePaused() == true) {
                EventLog.add("a11y", "번역이 이미 멈춰 있음 — 일시정지 클릭 생략")
                activateNextStep()
                return true
            }
            val ok = mic.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            EventLog.add("a11y", "번역 일시정지(마이크 토글) 클릭 ok=$ok")
            if (ok) { activateNextStep(); return true }
            return false
        }

        if (step.target == Target.GLOBAL_BACK || step.target == Target.GLOBAL_HOME) {
            val ok = performGlobalAction(
                if (step.target == Target.GLOBAL_BACK) GLOBAL_ACTION_BACK else GLOBAL_ACTION_HOME,
            )
            EventLog.add("a11y", "시스템 동작 ${step.target} ok=$ok")
            activateNextStep()
            return true
        }

        if (step.requireLive) {
            val liveVisible = LiveButtonFinder.find(root, Target.END_LIVE) != null || findInAllWindows(Target.END_LIVE) != null
            if (!liveVisible) {
                if (now - activeNotBeforeMs < LIVE_CONFIRM_WAIT_MS) return false
                if (liveRetriesLeft > 0) {
                    liveRetriesLeft--
                    EventLog.add("a11y", "실패 감지: Live 가 안 켜진 채 ${step.target} 차례 — 채팅에 붙지 않게 Live 켜기부터 다시 (남은 ${liveRetriesLeft}번)")
                    stepQueue.addFirst(step)
                    stepQueue.addFirst(QueuedStep(target = Target.START_LIVE, minDelayMs = 0L, timeoutMs = CLICK_TIMEOUT_MS))
                    activateNextStep()
                    return true
                }
                EventLog.add("a11y", "실패 감지: Live 켜기를 다시 해도 Live 화면이 안 보임 — 멈춤")
                clearPending()
                onSequenceFailed?.invoke()
                Notifier.notifyAlert(this, "Live 가 켜지지 않아 사진 첨부를 멈췄습니다")
                return true
            }
        }

        if (step.target == Target.PICKER_FIRST_PHOTO && step.pickerLabel != null) {
            val fresh = LiveButtonFinder.leadingPickerPhotosWith(root, step.pickerLabel)
            if (fresh < step.pickerMinCount) {
                if (now - activeNotBeforeMs < PICKER_FRESH_WAIT_MS) return false
                EventLog.add("a11y", "선택기에 새 사진 미반영(${step.pickerLabel} ${fresh}/${step.pickerMinCount}장) — 첫 칸을 그대로 누름")
            } else {
                EventLog.add("a11y", "선택기에 새 사진 확인(${step.pickerLabel} ${fresh}/${step.pickerMinCount}장, +${now - activeNotBeforeMs}ms)")
            }
        }

        if (step.waitUpload) {
            if (LiveButtonFinder.isUploading(root)) {
                if (!uploadSeen) {
                    uploadSeen = true
                    EventLog.add("a11y", "첨부 사진 업로드 중 — 끝나면 보냄")
                }
                if (now - activeNotBeforeMs < UPLOAD_WAIT_MS) return false
                EventLog.add("a11y", "업로드 표시가 ${UPLOAD_WAIT_MS}ms 넘게 남음 — 그대로 보냄")
            } else if (uploadSeen) {
                EventLog.add("a11y", "첨부 사진 업로드 끝 (+${now - activeNotBeforeMs}ms)")
            }
        }

        if (step.target == Target.LIVE_PROMPT_INPUT) {
            val field = LiveButtonFinder.find(root, Target.LIVE_PROMPT_INPUT) as? AccessibilityUiNode
            if (field == null) {
                if (step.skipRestIfMissingMs > 0 && now - activeNotBeforeMs > step.skipRestIfMissingMs) {
                    // 갤럭시 Live 는 첨부 사진을 '다음 말과 함께 보낼 사진'으로 대기시킨다 — 여기서 Live 를 껐다 켜면
                    // 대기 사진이 채팅 입력칸으로 빠져 Live 를 다시 못 켰다(13:06 실측). 그래서 첨부만 하고 끝낸다.
                    EventLog.add("a11y", "Live 화면에 입력칸 없음 — 사진만 첨부하고 끝냄(질문은 말로)")
                    attachOnlyFinished = true
                    stepQueue.clear()
                    activateNextStep()
                    return true
                }
                return false
            }
            if (!field.nodeInfo.isEditable) {
                // 아직 글자 입력칸이 아니라 '물어보기' 자리표시만 있으면 눌러서 입력칸을 연다
                field.nodeInfo.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                activeNotBeforeMs = SystemClock.elapsedRealtime() + 300L
                return false
            }
            val args = android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, step.text.orEmpty())
            }
            val ok = field.nodeInfo.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            EventLog.add("a11y", "입력칸에 질문 넣기 ok=$ok text=${step.text}")
            if (ok) {
                activateNextStep()
                return true
            }
            return false
        }

        // 확인 창(다이얼로그)은 별도 창이라 rootInActiveWindow 에 안 보일 수 있다 — 모든 창에서 찾는다(12:12 실측)
        val match = LiveButtonFinder.find(root, step.target)
            ?: findInAllWindows(step.target)
        if (match is AccessibilityUiNode) {
            val clicked = match.nodeInfo.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            EventLog.add(
                "a11y",
                "버튼 클릭 시도 target=${step.target} ok=$clicked desc=${match.desc} text=${match.text} id=${match.viewId}",
            )
            if (clicked) {
                when (step.target) {
                    Target.START_LIVE -> {
                        _liveActive.value = true
                        lastStartLiveClickAtMs = System.currentTimeMillis()
                    }
                    Target.PICKER_DONE, Target.PROJECTION_START_NOW -> _liveActive.value = true
                    Target.END_LIVE -> {
                        _liveActive.value = false
                        lastEndLiveClickAtMs = System.currentTimeMillis()
                    }
                    else -> Unit
                }
                activateNextStep()
                return true
            }
        }
        return false
    }

    private fun findInAllWindows(target: Target): UiNode? =
        runCatching {
            val ws = windows
            ws.firstNotNullOfOrNull { w ->
                w.root?.let { LiveButtonFinder.find(AccessibilityUiNode(it, parent = null), target) }
            } ?: run {
                // 대화상자 안쪽은 트리를 훑어도 안 보일 때가 있다(12:17:49 실측) — 글자 검색으로 앱에 직접 묻는다
                val texts = TEXT_SEARCH[target] ?: return@run null
                ws.firstNotNullOfOrNull { w ->
                    val root = w.root ?: return@firstNotNullOfOrNull null
                    texts.firstNotNullOfOrNull { t ->
                        root.findAccessibilityNodeInfosByText(t)
                            ?.firstOrNull { it.text?.toString()?.trim() == t || it.contentDescription?.toString()?.trim() == t }
                            ?.let { clickableOf(it) }
                            ?.let { AccessibilityUiNode(it, parent = null) }
                    }
                }
            }
        }.getOrNull()

    /**
     * 번역 세션 화면 오른쪽 아래의 일시정지/마이크 버튼. 이름표가 없어(12:19 실측: desc·text·id 모두 빈 값)
     * 번역 앱 창에서 '화면 아래 15% · 오른쪽 절반'에 있는 클릭 가능한 요소로 찾는다.
     */
    private fun findTranslateMicToggle(): AccessibilityNodeInfo? = runCatching {
        val dm = resources.displayMetrics
        val roots = buildList {
            rootInActiveWindow?.let { add(it) }
            windows.mapNotNullTo(this) { it.root }
        }.filter { it.packageName?.toString() == TRANSLATE_PACKAGE }
        val r = android.graphics.Rect()
        roots.firstNotNullOfOrNull { root ->
            val q = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
            var hit: AccessibilityNodeInfo? = null
            while (q.isNotEmpty() && hit == null) {
                val n = q.removeFirst()
                if (n.isClickable) {
                    n.getBoundsInScreen(r)
                    if (r.centerY() > dm.heightPixels * 0.85 && r.centerX() > dm.widthPixels * 0.55 && r.width() < dm.widthPixels / 2) hit = n
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { q.addLast(it) }
            }
            hit
        }
    }.getOrNull()

    /** 번역 세션 화면이 멈춘 상태인지: '마이크를 탭하세요' 안내가 보이면 true, 세션 화면인데 없으면 false, 판단 불가면 null. */
    private fun translatePaused(): Boolean? = runCatching {
        val roots = buildList {
            rootInActiveWindow?.let { add(it) }
            windows.mapNotNullTo(this) { it.root }
        }.filter { it.packageName?.toString() == TRANSLATE_PACKAGE }
        if (roots.isEmpty()) return@runCatching null
        val texts = mutableListOf<String>()
        roots.forEach { r ->
            val q = ArrayDeque<AccessibilityNodeInfo>().apply { add(r) }
            while (q.isNotEmpty() && texts.size < 40) {
                val n = q.removeFirst()
                listOfNotNull(n.text?.toString(), n.contentDescription?.toString()).filter { it.isNotBlank() }.forEach { texts += it.take(30) }
                for (i in 0 until n.childCount) n.getChild(i)?.let { q.addLast(it) }
            }
        }
        val paused = texts.any { t -> PAUSED_HINTS.any { t.contains(it) } }
        EventLog.add("a11y", "번역 화면 글자(${texts.size}): ${texts.joinToString(" / ")} → 멈춤=$paused")
        paused
    }.getOrNull()

    private var lastIdleScanMs = 0L

    private val translateRepeat = TranslateRepeatDetector()
    private var lastTranslateScanMs = 0L

    /** 번역 화면 글을 1초에 한 번 읽어 같은 말이 반복되면 번역을 멈췄다 다시 켠다(설계 5.5). */
    private fun checkTranslateRepeat() {
        if (activeStep != null) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastTranslateScanMs < TRANSLATE_SCAN_INTERVAL_MS) return
        lastTranslateScanMs = now
        val lines = runCatching {
            val root = rootInActiveWindow?.takeIf { it.packageName?.toString() == TRANSLATE_PACKAGE } ?: return
            val out = mutableListOf<String>()
            val q = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
            while (q.isNotEmpty() && out.size < 200) {
                val n = q.removeFirst()
                n.text?.toString()?.trim()?.takeIf { it.length >= 2 }?.let { out += it }
                for (i in 0 until n.childCount) n.getChild(i)?.let { q.addLast(it) }
            }
            out
        }.getOrNull() ?: return
        if (translateRepeat.onTranscript(lines, System.currentTimeMillis())) {
            EventLog.add("translate", "번역 반복 감지 → 재시작 (반복 문장: ${lines.lastOrNull()?.take(30)})")
            scheduleSteps(
                listOf(
                    QueuedStep(target = Target.TRANSLATE_MIC_TOGGLE, minDelayMs = 0L, timeoutMs = 5_000L),
                    QueuedStep(target = Target.TRANSLATE_ENTRY, minDelayMs = 1_200L, timeoutMs = 6_000L),
                ),
                onDone = { EventLog.add("translate", "번역 재시작 완료") },
            )
        }
    }

    private fun clickableOf(node: AccessibilityNodeInfo): AccessibilityNodeInfo {
        var cur: AccessibilityNodeInfo? = node
        while (cur != null && !cur.isClickable) cur = cur.parent
        return cur ?: node
    }

    private fun handleTimeout(root: UiNode?, target: Target) {
        if (tryRecover(target)) return
        clearPending()
        onSequenceFailed?.invoke()
        cleanUpAfterFailure()
        val summary = root?.let { summarizeTree(it) } ?: "(창 노드 없음)"
        EventLog.add("a11y", "클릭 타임아웃 target=$target nodes=$summary")
        runCatching {
            val ws = windows
            EventLog.add("a11y", "열린 창 ${ws.size}개: " + ws.joinToString(" | ") { w ->
                val r = w.root
                val found = r?.findAccessibilityNodeInfosByText("종료")?.size
                "${w.type}/${w.title}/${r?.packageName}/자식=${r?.childCount}/'종료'검색=$found/" +
                    (r?.let { summarizeTree(AccessibilityUiNode(it, parent = null), maxItems = 8) } ?: "-")
            })
        }.onFailure { EventLog.add("a11y", "창 목록 읽기 실패: ${it.message}") }
        val msg = when (target) {
            Target.SEND_PHOTO -> "사진 전송 버튼을 찾지 못했습니다(Gemini 화면이 바뀌었을 수 있음)"
            Target.LIVE_SHARE_SCREEN,
            Target.PROJECTION_SINGLE_APP_SPINNER,
            Target.PROJECTION_ENTIRE_SCREEN_OPTION,
            Target.PROJECTION_START_NOW,
            -> "Live 화면 공유 버튼을 찾지 못했습니다($target)"
            Target.LIVE_ATTACH_PLUS,
            Target.LIVE_ATTACH_PHOTO,
            Target.PICKER_FIRST_PHOTO,
            Target.PICKER_DONE,
            Target.LIVE_PROMPT_INPUT,
            -> "Live 중 사진 첨부 버튼을 찾지 못했습니다($target)"
            Target.START_LIVE, Target.END_LIVE, Target.ATTACHMENT_CHIP_DELETE -> "Live 버튼을 찾지 못했습니다(Gemini 화면이 바뀌었을 수 있음)"
            Target.TRANSLATE_LIVE, Target.TRANSLATE_START, Target.TRANSLATE_END_CONFIRM,
            Target.GLOBAL_BACK, Target.GLOBAL_HOME, Target.TRANSLATE_MIC_TOGGLE, Target.TRANSLATE_ENTRY,
            -> "번역 앱 버튼을 찾지 못했습니다($target)"
        }
        Notifier.notifyAlert(this, msg)
    }

    /** 끝내 실패했을 때 잘못된 화면을 남기지 않는다: 열린 사진 선택기는 닫고, 입력창에 남은 사진 칩은 지운다. */
    private fun cleanUpAfterFailure() = runCatching {
        val roots = listOfNotNull(rootInActiveWindow) + windows.mapNotNull { it.root }
        if (roots.any { it.packageName?.toString() in PHOTO_PICKER_PACKAGES }) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            EventLog.add("a11y", "실패 정리: 사진 선택기 닫기")
            return@runCatching
        }
        val chip = roots.firstNotNullOfOrNull {
            LiveButtonFinder.find(AccessibilityUiNode(it, parent = null), Target.ATTACHMENT_CHIP_DELETE) as? AccessibilityUiNode
        }
        if (chip != null) {
            val ok = clickableOf(chip.nodeInfo).performAction(AccessibilityNodeInfo.ACTION_CLICK)
            EventLog.add("a11y", "실패 정리: 입력창 사진 칩 지우기 ok=$ok")
        }
    }

    /** 시간 안에 못 끝난 단계를 한 번 더 해 본다. 다시 하기로 했으면 true. */
    private fun tryRecover(target: Target): Boolean {
        val steps = sequenceSteps
        val onDone = onSequenceCompleted
        val left = retriesLeft
        if (left <= 0 || steps.isEmpty()) return false
        var idx = RetryPlan.restartIndex(target, steps.map { it.target }) ?: return false
        val pickerOpen = runCatching {
            (listOfNotNull(rootInActiveWindow) + windows.mapNotNull { it.root })
                .any { it.packageName?.toString() in PHOTO_PICKER_PACKAGES }
        }.getOrDefault(false)
        if (target == Target.PICKER_DONE && !pickerOpen) {
            // 완료 버튼을 못 찾았는데 선택기가 이미 닫혀 있으면 사진은 붙은 것으로 보고 다음 단계로 간다(다시 붙이면 두 장이 된다)
            idx = steps.indexOfFirst { it.target == Target.PICKER_DONE } + 1
            EventLog.add("a11y", "완료 버튼 없이 선택기가 닫힘 — 첨부된 것으로 보고 계속")
        }
        val rest = steps.drop(idx)
        EventLog.add(
            "a11y",
            "실패 감지: $target 시간 초과 — ${rest.firstOrNull()?.target ?: "끝"} 부터 다시 (선택기 열림=$pickerOpen, 남은 재시도 ${left - 1}번)",
        )
        clearPending()
        if (pickerOpen && target != Target.PICKER_DONE) performGlobalAction(GLOBAL_ACTION_BACK)
        if (target == Target.START_LIVE) {
            app.geminibridge.gemini.WakeActivity.launch(this, app.geminibridge.mapping.BridgeAction.OPEN_GEMINI)
        }
        if (target == Target.TRANSLATE_ENTRY || target == Target.TRANSLATE_START) {
            packageManager.getLaunchIntentForPackage(TRANSLATE_PACKAGE)?.let {
                runCatching { startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
        }
        mainHandler.postDelayed({ scheduleSteps(rest, onDone, retries = left - 1) }, RECOVER_DELAY_MS)
        return true
    }

    /**
     * 사진 시퀀스가 끝난 뒤 Live 가 정말 켜져 있는지 본다. 꺼져 있으면(사진은 붙었는데 Live 가 아님)
     * Live 켜기를 한 번 더 누르고, 그래도 아니면 알림으로 알린다.
     */
    private fun verifyLiveAfterPhoto(attempt: Int = 0) {
        mainHandler.postDelayed({
            if (activeStep != null) return@postDelayed // 그 사이 다른 동작이 시작됨
            val pm = getSystemService(android.os.PowerManager::class.java)
            if (pm?.isInteractive != true) {
                EventLog.add("a11y", "사진 후 Live 확인 — 화면이 꺼져 있어 확인 생략")
                return@postDelayed
            }
            if (isLiveScreenVisible()) {
                EventLog.add("a11y", "사진 후 Live 확인 — 켜져 있음")
                _liveActive.value = true
                return@postDelayed
            }
            if (attempt >= 1) {
                EventLog.add("a11y", "실패 감지: 사진 후 Live 다시 켜기도 실패 — 알림")
                Notifier.notifyAlert(this, "사진은 첨부됐지만 Live 가 꺼져 있습니다 — 녹음 버튼으로 Live 를 켜 주세요")
                return@postDelayed
            }
            EventLog.add("a11y", "실패 감지: 사진 후 Live 가 꺼져 있음 (앞 화면=${foregroundPackage()}) — Live 다시 켬")
            if (foregroundPackage() !in GeminiTargets.CANDIDATES) {
                app.geminibridge.gemini.WakeActivity.launch(this, app.geminibridge.mapping.BridgeAction.OPEN_GEMINI)
            }
            scheduleSteps(
                listOf(QueuedStep(target = Target.START_LIVE, minDelayMs = 300L, timeoutMs = CLICK_TIMEOUT_MS)),
                onDone = { verifyLiveAfterPhoto(attempt + 1) },
            )
        }, LIVE_VERIFY_DELAY_MS)
    }

    private fun clearPending() {
        stopPoll()
        stepTimings.clear()
        stepQueue.clear()
        activeStep = null
        activeNotBeforeMs = 0L
        activeDeadlineMs = 0L
        onSequenceCompleted = null
        sequenceSteps = emptyList()
        retriesLeft = 0
    }

    private fun summarizeTree(root: UiNode, maxItems: Int = 25): String {
        val items = mutableListOf<String>()
        val queue = ArrayDeque<UiNode>()
        queue.add(root)
        while (queue.isNotEmpty() && items.size < maxItems) {
            val node = queue.removeFirst()
            if (!node.text.isNullOrBlank() || !node.desc.isNullOrBlank() || !node.viewId.isNullOrBlank()) {
                items.add(
                    "{id=${node.viewId ?: "-"},desc=${node.desc ?: "-"},text=${node.text ?: "-"},click=${node.clickable}}",
                )
            }
            node.children.forEach { queue.addLast(it) }
        }
        return items.joinToString("; ")
    }

    private object EMPTY_ROOT : UiNode {
        override val text: String? = null
        override val desc: String? = null
        override val viewId: String? = null
        override val clickable: Boolean = false
        override val parent: UiNode? = null
        override val children: List<UiNode> = emptyList()
    }

    private class AccessibilityUiNode(
        val nodeInfo: AccessibilityNodeInfo,
        override val parent: UiNode?,
    ) : UiNode {
        override val text: String?
            get() = nodeInfo.text?.toString()

        override val desc: String?
            get() = nodeInfo.contentDescription?.toString()

        override val viewId: String?
            get() = nodeInfo.viewIdResourceName

        override val clickable: Boolean
            get() = nodeInfo.isClickable

        override val editable: Boolean
            get() = nodeInfo.isEditable

        override val className: String?
            get() = nodeInfo.className?.toString()

        override val children: List<UiNode> by lazy {
            val count = nodeInfo.childCount
            if (count <= 0) {
                emptyList()
            } else {
                buildList(count) {
                    for (i in 0 until count) {
                        val child = nodeInfo.getChild(i)
                        if (child != null) {
                            add(AccessibilityUiNode(child, this@AccessibilityUiNode))
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        private const val TRANSLATE_PACKAGE = "com.google.android.apps.translate"
        private val PAUSED_HINTS = listOf("마이크를 탭하세요", "Tap the mic")
        private val TEXT_SEARCH: Map<Target, List<String>> = mapOf(
            Target.TRANSLATE_END_CONFIRM to listOf("저장하지 않고 종료", "Exit without saving"),
            Target.TRANSLATE_LIVE to listOf("실시간 번역"),
            Target.TRANSLATE_START to listOf("시작"),
        )
        private val PHOTO_PICKER_PACKAGES = setOf(
            "com.google.android.photopicker",
            "com.android.providers.media.module",
        )
        private const val CLICK_TIMEOUT_MS = 5_000L
        private const val SEND_TIMEOUT_MS = 8_000L
        private const val POST_SEND_LIVE_TIMEOUT_MS = 20_000L
        private const val LIVE_ATTACH_STEP_TIMEOUT_MS = 7_000L
        private const val PROJECTION_TIMEOUT_MS = 10_000L
        private const val POLL_INTERVAL_MS = 350L
        private const val PICKER_FRESH_WAIT_MS = 4_500L
        private const val UPLOAD_WAIT_MS = 12_000L
        private const val LIVE_CONFIRM_WAIT_MS = 2_500L
        private const val RECOVER_DELAY_MS = 600L
        private const val LIVE_VERIFY_DELAY_MS = 1_500L
        private const val PHOTO_SEQUENCE_RETRIES = 2
        private const val TRANSLATE_SCAN_INTERVAL_MS = 1_000L
        private const val IDLE_SCAN_INTERVAL_MS = 1_500L

        @Volatile
        private var instance: LiveClickerService? = null

        /** 단계 시퀀스가 재시도 없이 끝내 실패했을 때(메인 스레드에서 호출) */
        @Volatile
        var onSequenceFailed: (() -> Unit)? = null

        private val _liveActive = MutableStateFlow(false)
        val liveActive: StateFlow<Boolean> = _liveActive.asStateFlow()

        fun isEnabled(ctx: Context): Boolean {
            if (instance != null) return true
            val enabled = Settings.Secure.getInt(
                ctx.contentResolver,
                Settings.Secure.ACCESSIBILITY_ENABLED,
                0,
            ) == 1
            if (!enabled) return false
            val rawServices = Settings.Secure.getString(
                ctx.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            val component = ComponentName(ctx, LiveClickerService::class.java)
            val full = component.flattenToString()
            val short = component.flattenToShortString()
            return rawServices.split(':').any { entry ->
                entry.equals(full, ignoreCase = true) || entry.equals(short, ignoreCase = true)
            }
        }

        fun request(target: Target, timeoutMs: Long = CLICK_TIMEOUT_MS) {
            val svc = instance
            if (svc == null) {
                EventLog.add("a11y", "LiveClickerService 미연결 — 요청 무시: $target")
                return
            }
            svc.scheduleSteps(
                listOf(QueuedStep(target = target, minDelayMs = 0L, timeoutMs = timeoutMs)),
            )
        }

        fun requestShareAndLive() {
            val svc = instance
            if (svc == null) {
                EventLog.add("a11y", "LiveClickerService 미연결 — 사진 전송+Live 시퀀스 무시")
                return
            }
            svc.scheduleSteps(
                listOf(
                    QueuedStep(target = Target.SEND_PHOTO, minDelayMs = 500L, timeoutMs = SEND_TIMEOUT_MS),
                    QueuedStep(target = Target.START_LIVE, minDelayMs = 1_200L, timeoutMs = POST_SEND_LIVE_TIMEOUT_MS),
                ),
            )
        }

        fun requestAttachInLive() {
            val svc = instance
            if (svc == null) {
                EventLog.add("a11y", "LiveClickerService 미연결 — Live 사진 첨부 시퀀스 무시")
                return
            }
            svc.scheduleSteps(
                listOf(
                    QueuedStep(target = Target.LIVE_ATTACH_PLUS, minDelayMs = 200L, timeoutMs = LIVE_ATTACH_STEP_TIMEOUT_MS),
                    QueuedStep(target = Target.LIVE_ATTACH_PHOTO, minDelayMs = 350L, timeoutMs = LIVE_ATTACH_STEP_TIMEOUT_MS),
                    QueuedStep(target = Target.PICKER_FIRST_PHOTO, minDelayMs = 700L, timeoutMs = LIVE_ATTACH_STEP_TIMEOUT_MS),
                    QueuedStep(target = Target.PICKER_DONE, minDelayMs = 350L, timeoutMs = LIVE_ATTACH_STEP_TIMEOUT_MS),
                ),
            )
        }

        /** Live 일시정지 상태(채팅 화면)에서: + → 사진 → 방금 사진 → 완료 → 보내기 → Live 재개. */
        fun requestAttachSendAndResumeLive(onCompleted: () -> Unit) {
            val svc = instance
            if (svc == null) {
                EventLog.add("a11y", "LiveClickerService 미연결 — 첨부·전송·재개 시퀀스 무시")
                return
            }
            svc.scheduleSteps(
                listOf(
                    QueuedStep(target = Target.LIVE_ATTACH_PLUS, minDelayMs = 300L, timeoutMs = LIVE_ATTACH_STEP_TIMEOUT_MS),
                    QueuedStep(target = Target.LIVE_ATTACH_PHOTO, minDelayMs = 350L, timeoutMs = LIVE_ATTACH_STEP_TIMEOUT_MS),
                    QueuedStep(target = Target.PICKER_FIRST_PHOTO, minDelayMs = 700L, timeoutMs = LIVE_ATTACH_STEP_TIMEOUT_MS),
                    QueuedStep(target = Target.PICKER_DONE, minDelayMs = 350L, timeoutMs = LIVE_ATTACH_STEP_TIMEOUT_MS),
                    QueuedStep(target = Target.SEND_PHOTO, minDelayMs = 500L, timeoutMs = SEND_TIMEOUT_MS),
                    QueuedStep(target = Target.START_LIVE, minDelayMs = 1_000L, timeoutMs = POST_SEND_LIVE_TIMEOUT_MS),
                ),
                onDone = onCompleted,
            )
        }

        /**
         * 채팅 화면(Live 꺼짐/일시정지)에서: Live 켜기 → 첨부파일 추가 → 사진 → 방금 사진 → 완료 → 입력칸에 질문 → 보내기.
         * Live 안에서 사진+질문을 보내야 Gemini 가 음성으로 설명한다(채팅에 보내면 글로만 답함, 2026-12-10 사용자 확인).
         */
        /** 마지막 Live 사진 시퀀스가 입력칸이 없어 '첨부만' 하고 끝났는지(갤럭시). */
        val lastAttachOnly: Boolean get() = instance?.attachOnlyFinished == true

        fun requestLiveAttachAndAsk(
            prompt: String,
            pickerLabel: String? = null,
            pickerMinCount: Int = 0,
            onCompleted: () -> Unit,
        ) {
            val svc = instance
            if (svc == null) {
                EventLog.add("a11y", "LiveClickerService 미연결 — Live 사진 질문 시퀀스 무시")
                return
            }
            svc.attachOnlyFinished = false
            svc.liveRetriesLeft = 2
            svc.scheduleSteps(
                listOf(
                    QueuedStep(target = Target.START_LIVE, minDelayMs = 200L, timeoutMs = POST_SEND_LIVE_TIMEOUT_MS),
                    QueuedStep(target = Target.LIVE_ATTACH_PLUS, minDelayMs = 400L, timeoutMs = LIVE_ATTACH_STEP_TIMEOUT_MS, requireLive = true),
                    QueuedStep(target = Target.LIVE_ATTACH_PHOTO, minDelayMs = 350L, timeoutMs = LIVE_ATTACH_STEP_TIMEOUT_MS),
                    QueuedStep(
                        target = Target.PICKER_FIRST_PHOTO,
                        minDelayMs = 300L,
                        timeoutMs = LIVE_ATTACH_STEP_TIMEOUT_MS,
                        pickerLabel = pickerLabel,
                        pickerMinCount = pickerMinCount,
                    ),
                    QueuedStep(target = Target.PICKER_DONE, minDelayMs = 250L, timeoutMs = LIVE_ATTACH_STEP_TIMEOUT_MS),
                    QueuedStep(
                        target = Target.LIVE_PROMPT_INPUT,
                        minDelayMs = 300L,
                        timeoutMs = LIVE_ATTACH_STEP_TIMEOUT_MS,
                        text = prompt,
                        skipRestIfMissingMs = 1_000L, // Seeker 입력칸은 완료 후 0.5초 안에 뜬다(11:36 실측)
                    ),
                    QueuedStep(target = Target.SEND_PHOTO, minDelayMs = 300L, timeoutMs = UPLOAD_WAIT_MS + SEND_TIMEOUT_MS, waitUpload = true),
                ),
                onDone = {
                    onCompleted()
                    svc.verifyLiveAfterPhoto()
                },
                retries = PHOTO_SEQUENCE_RETRIES,
            )
        }

        /** 앱이 마지막으로 Live 켜기를 누른 시각 — 그 직후 삼성이 스스로 끊는 통화는 버튼으로 보지 않는다. */
        @Volatile
        var lastStartLiveClickAtMs: Long = 0L
            private set

        /** 앱이 마지막으로 Live 의 X(종료)를 누른 시각 — 그 직후의 통화 끊김은 버튼으로 보지 않는다. */
        @Volatile
        var lastEndLiveClickAtMs: Long = 0L
            private set

        /** 화면에 Gemini Live 가 떠 있는지('Live 모드 종료' 버튼이 보이면 true). */
        fun isLiveScreenVisible(): Boolean = runCatching {
            val svc = instance ?: return@runCatching false
            val roots = buildList {
                svc.rootInActiveWindow?.let { add(it) }
                svc.windows.mapNotNullTo(this) { it.root }
            }.filter { it.packageName?.toString() in GeminiTargets.CANDIDATES }
            roots.any { LiveButtonFinder.find(AccessibilityUiNode(it, parent = null), Target.END_LIVE) != null }
        }.getOrDefault(false)

        /** 화면에 Live 가 떠 있는지로 Live 상태 기억을 맞춘다(화면을 못 읽으면 그대로 둔다). */
        fun syncLiveFromScreen() {
            val svc = instance ?: return
            // 화면이 꺼져 있거나 잠겨 있으면 Live 화면을 읽을 수 없다 — 기억을 덮어쓰지 않는다
            val pm = svc.getSystemService(android.os.PowerManager::class.java)
            val km = svc.getSystemService(android.app.KeyguardManager::class.java)
            if (pm?.isInteractive != true || km?.isKeyguardLocked == true) return
            val visible = isLiveScreenVisible()
            if (visible != _liveActive.value) {
                EventLog.add("a11y", "Live 상태 기억을 화면에 맞춤: ${_liveActive.value} → $visible")
                _liveActive.value = visible
            }
        }

        /** 지금 화면 앞 앱(접근성 대상 앱일 때만 보임, 그 밖이면 null). */
        fun foregroundPackage(): String? =
            runCatching { instance?.rootInActiveWindow?.packageName?.toString() }.getOrNull()

        /** 구글 번역 앱이 뜨면 '실시간 번역'을 누른다. */
        fun requestTranslateLive() {
            val svc = instance
            if (svc == null) {
                EventLog.add("a11y", "LiveClickerService 미연결 — 번역 앱 실시간 번역 클릭 생략")
                return
            }
            svc.scheduleSteps(
                listOf(QueuedStep(target = Target.TRANSLATE_ENTRY, minDelayMs = 600L, timeoutMs = 8_000L)),
                onDone = { EventLog.add("translate", "실시간 번역 시작됨") },
                retries = 1,
            )
        }

        /**
         * 번역 앱이 앞에 뜬 뒤: 일시정지(오른쪽 아래) → 홈. 뒤로가기의 '세션 종료' 확인 창은 접근성에 버튼이
         * 안 보여 누를 수 없었다(12:18 실측). 일시정지만으로 통화 음성(SCO)이 바로 꺼진다(12:20:15 실측).
         */
        fun requestTranslateStop() {
            val svc = instance
            if (svc == null) {
                EventLog.add("a11y", "LiveClickerService 미연결 — 번역 종료 생략")
                return
            }
            svc.scheduleSteps(
                listOf(
                    QueuedStep(target = Target.TRANSLATE_MIC_TOGGLE, minDelayMs = 900L, timeoutMs = 5_000L),
                    QueuedStep(target = Target.GLOBAL_HOME, minDelayMs = 400L, timeoutMs = 3_000L),
                ),
                onDone = { EventLog.add("translate", "실시간 번역 종료됨") },
            )
        }

        fun requestLiveScreenShare(alreadyInLive: Boolean, onCompleted: () -> Unit) {
            val svc = instance
            if (svc == null) {
                EventLog.add("a11y", "LiveClickerService 미연결 — Live 화면 공유 시퀀스 무시")
                return
            }
            val steps = buildList {
                if (!alreadyInLive) {
                    add(QueuedStep(target = Target.START_LIVE, minDelayMs = 300L, timeoutMs = LIVE_ATTACH_STEP_TIMEOUT_MS))
                }
                add(QueuedStep(target = Target.LIVE_ATTACH_PLUS, minDelayMs = 600L, timeoutMs = LIVE_ATTACH_STEP_TIMEOUT_MS))
                add(QueuedStep(target = Target.LIVE_SHARE_SCREEN, minDelayMs = 350L, timeoutMs = LIVE_ATTACH_STEP_TIMEOUT_MS))
                add(QueuedStep(target = Target.PROJECTION_START_NOW, minDelayMs = 500L, timeoutMs = PROJECTION_TIMEOUT_MS))
            }
            svc.scheduleSteps(steps, onDone = onCompleted)
        }
    }
}
