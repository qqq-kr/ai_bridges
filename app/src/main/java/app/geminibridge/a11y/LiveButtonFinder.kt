package app.geminibridge.a11y

enum class Target {
    START_LIVE,
    END_LIVE,
    SEND_PHOTO,
    LIVE_ATTACH_PLUS,
    LIVE_ATTACH_PHOTO,
    PICKER_FIRST_PHOTO,
    PICKER_DONE,
    /** Live 화면 입력칸 — 클릭이 아니라 글자를 넣는다(ACTION_SET_TEXT). */
    LIVE_PROMPT_INPUT,
    LIVE_SHARE_SCREEN,
    PROJECTION_SINGLE_APP_SPINNER,
    PROJECTION_ENTIRE_SCREEN_OPTION,
    PROJECTION_START_NOW,
    /** 구글 번역 앱 첫 화면의 '실시간 번역'(대화 통역) 버튼 */
    TRANSLATE_LIVE,
    /** 실시간 번역 설정 화면의 '시작' */
    TRANSLATE_START,
    /** 번역 세션 종료 확인 창의 '저장하지 않고 종료' */
    TRANSLATE_END_CONFIRM,
    /** 화면 요소가 아니라 시스템 뒤로/홈 동작 */
    GLOBAL_BACK,
    GLOBAL_HOME,
    /** 번역 세션 화면 오른쪽 아래 일시정지/마이크 토글(이름표 없음 — 위치로 찾음) */
    TRANSLATE_MIC_TOGGLE,
    /** 번역 앱 진입: 첫 화면이면 '실시간 번역'(→시작), 멈춘 세션 화면이면 마이크 토글로 재개 */
    TRANSLATE_ENTRY,
    /** 입력창에 남은 사진 칩의 '이미지 첨부파일 삭제'(X) — 칩이 있으면 Live 버튼이 '보내기'로 바뀐다 */
    ATTACHMENT_CHIP_DELETE,
}

object LiveButtonFinder {
    private const val LIVE_CONTROL_BAR_ID =
        "com.google.android.googlequicksearchbox:id/assistant_mode_convergence_chat_input_container_conversation_mode"

    // 실기기 Gemini UI 덤프(Seeker, 한국어)로 확인된 실제 content-desc / text 반영
    val START_TEXTS: List<String> = listOf("Gemini Live 열기", "Open Gemini Live", "Live", "라이브")
    val START_IDS: List<String> = listOf()
    val END_TEXTS: List<String> = listOf("Live 모드 종료", "End Live", "종료", "End", "끝내기")
    val END_IDS: List<String> = listOf()
    val SEND_TEXTS: List<String> = listOf("보내기", "전송", "Send", "Submit")
    val SEND_IDS: List<String> = listOf()

    private val END_EXCLUSION_KEYWORDS: List<String> = listOf("종료", "End", "끝내기", "Close", "Stop")
    private val LIVE_PLUS_TEXTS: List<String> = listOf("입력 메뉴 열기", "첨부파일 추가", "파일 추가", "미디어 추가", "Add attachment", "Attach")
    private val LIVE_OTHER_BAR_KEYWORDS: List<String> = listOf("카메라", "화면 공유", "마이크", "종료", "Camera", "Screen", "Mic", "End")
    private val LIVE_PHOTO_TEXTS: List<String> = listOf("사진", "Photos", "Photo", "이미지", "갤러리")
    private val LIVE_SHARE_SCREEN_TEXTS: List<String> = listOf("화면 공유", "화면 공유 전환", "Share screen", "Toggle screen share")
    private val PROJECTION_SINGLE_APP_TEXTS: List<String> = listOf("단일 앱 공유", "단일 앱", "Share a single app", "A single app")
    private val PROJECTION_ENTIRE_SCREEN_TEXTS: List<String> = listOf("전체 화면 공유", "전체 화면", "Share entire screen", "Entire screen")
    private val PROJECTION_START_TEXTS: List<String> = listOf("지금 시작", "시작", "화면 공유", "Start now", "Start", "Share screen")
    private val PICKER_GRID_DESCS: List<String> = listOf("미디어 그리드", "Media grid")
    private val PICKER_PHOTO_KEYWORDS: List<String> = listOf("촬영한 사진", "Photo taken", "사진,", "Image taken")
    private val PROMPT_INPUT_TEXTS: List<String> = listOf("Gemini에게 물어보기", "Ask Gemini", "Gemini에게 메시지 보내기")
    // '대화'·'Conversation' 은 넣지 않는다: 멈춘 세션 화면의 모드 전환 버튼이라 누르면 '듣기'(한 방향)가 '대화'로 바뀐다(2026-12-11 Seeker)
    private val TRANSLATE_LIVE_TEXTS: List<String> = listOf("실시간 번역", "Live translate")
    private val CHIP_DELETE_TEXTS: List<String> = listOf("이미지 첨부파일 삭제", "첨부파일 삭제", "Remove attachment")
    private val PICKER_DONE_TEXTS: List<String> = listOf("완료", "추가", "Done", "Add")

    /**
     * 멈춘 상태: Live 버튼이 없고 입력창에 사진 칩이 남아 있다(2026-12-11 11:26 Seeker).
     * 이때는 칩을 지워야 Live 버튼이 돌아온다.
     */
    fun isStuckWithAttachment(root: UiNode): Boolean =
        find(root, Target.START_LIVE) == null && find(root, Target.ATTACHMENT_CHIP_DELETE) != null

    fun find(
        root: UiNode,
        target: Target,
        startIds: List<String> = START_IDS,
        endIds: List<String> = END_IDS,
        sendIds: List<String> = SEND_IDS,
        startTexts: List<String> = START_TEXTS,
        endTexts: List<String> = END_TEXTS,
        sendTexts: List<String> = SEND_TEXTS,
    ): UiNode? = when (target) {
        Target.START_LIVE -> findByRules(
            root = root,
            ids = startIds,
            texts = startTexts,
            exclude = { node ->
                val combined = "${node.desc.orEmpty()} ${node.text.orEmpty()}"
                END_EXCLUSION_KEYWORDS.any { matchesContains(combined, it) }
            },
        )
        Target.END_LIVE -> findByRules(root, endIds, endTexts)
        Target.SEND_PHOTO -> findByRules(root, sendIds, sendTexts)
        Target.LIVE_ATTACH_PLUS -> findLiveAttachPlus(root)
        Target.LIVE_ATTACH_PHOTO -> findByRules(root, emptyList(), LIVE_PHOTO_TEXTS)
        Target.PICKER_FIRST_PHOTO -> findPickerFirstPhoto(root)
        Target.PICKER_DONE -> findByRules(root, emptyList(), PICKER_DONE_TEXTS)
        Target.LIVE_PROMPT_INPUT -> findPromptInput(root)
        Target.TRANSLATE_LIVE -> findByRules(root, emptyList(), TRANSLATE_LIVE_TEXTS)
        Target.TRANSLATE_START -> findByRules(root, emptyList(), listOf("시작", "Start"))
        Target.TRANSLATE_END_CONFIRM -> findByRules(root, emptyList(), listOf("저장하지 않고 종료", "Exit without saving", "Don't save"))
        Target.GLOBAL_BACK, Target.GLOBAL_HOME, Target.TRANSLATE_MIC_TOGGLE, Target.TRANSLATE_ENTRY -> null
        Target.LIVE_SHARE_SCREEN -> findByRules(root, emptyList(), LIVE_SHARE_SCREEN_TEXTS)
        Target.ATTACHMENT_CHIP_DELETE -> findByRules(root, emptyList(), CHIP_DELETE_TEXTS)
        Target.PROJECTION_SINGLE_APP_SPINNER -> findByRules(root, emptyList(), PROJECTION_SINGLE_APP_TEXTS)
        Target.PROJECTION_ENTIRE_SCREEN_OPTION -> findByRules(root, emptyList(), PROJECTION_ENTIRE_SCREEN_TEXTS)
        Target.PROJECTION_START_NOW -> findByRules(
            root = root,
            ids = listOf("android:id/button1"),
            texts = PROJECTION_START_TEXTS,
        )
    }

    private fun findLiveAttachPlus(root: UiNode): UiNode? {
        val allNodes = flatten(root)
        val liveBar = allNodes.firstOrNull { it.viewId == LIVE_CONTROL_BAR_ID }
        if (liveBar != null) {
            val barNodes = flatten(liveBar)
            barNodes.firstNotNullOfOrNull { node ->
                val desc = node.desc?.trim().orEmpty()
                if (desc.isNotEmpty() && LIVE_PLUS_TEXTS.any { matchesContains(desc, it) }) {
                    nearestClickable(node)
                } else {
                    null
                }
            }?.let { return it }

            barNodes.firstOrNull { node ->
                if (!node.clickable || node === liveBar) return@firstOrNull false
                val combined = collectDescAndText(node)
                LIVE_OTHER_BAR_KEYWORDS.none { matchesContains(combined, it) }
            }?.let { return it }
        }
        return findByRules(root, emptyList(), LIVE_PLUS_TEXTS)
    }

    private fun findPromptInput(root: UiNode): UiNode? {
        val all = flatten(root)
        fun labelled(n: UiNode): Boolean {
            val combined = "${n.desc.orEmpty()} ${n.text.orEmpty()}"
            return PROMPT_INPUT_TEXTS.any { matchesContains(combined, it) }
        }
        return all.firstOrNull { it.editable && labelled(it) }
            ?: all.firstOrNull { it.editable }
            ?: all.firstOrNull { labelled(it) }
    }

    /** 사진 선택기 맨 앞에서부터 [label](예: "오전 11:29")이 붙은 사진이 연속으로 몇 장인지. 방금 저장한 사진이 반영됐는지 확인용. */
    fun leadingPickerPhotosWith(root: UiNode, label: String): Int {
        val all = flatten(root)
        val grid = all.firstOrNull { n -> PICKER_GRID_DESCS.any { n.desc?.trim().equals(it, ignoreCase = true) } } ?: root
        val photos = flatten(grid).filter { n ->
            val d = n.desc.orEmpty()
            d.isNotEmpty() && PICKER_PHOTO_KEYWORDS.any { d.contains(it, ignoreCase = true) }
        }
        return photos.takeWhile { it.desc.orEmpty().contains(label) }.size
    }

    /** 화면에 불러오는 중 표시(ProgressBar)가 있으면 첨부 사진이 아직 올라가는 중이다. */
    fun isUploading(root: UiNode): Boolean =
        flatten(root).any { it.className?.contains("ProgressBar") == true }

    private fun findPickerFirstPhoto(root: UiNode): UiNode? {
        val allNodes = flatten(root)
        val grid = allNodes.firstOrNull { node ->
            val d = node.desc?.trim().orEmpty()
            d.isNotEmpty() && PICKER_GRID_DESCS.any { d.equals(it, ignoreCase = true) }
        } ?: root

        val gridNodes = flatten(grid)
        return gridNodes.firstNotNullOfOrNull { node ->
            val desc = node.desc.orEmpty()
            if (desc.isNotEmpty() && PICKER_PHOTO_KEYWORDS.any { desc.contains(it, ignoreCase = true) }) {
                nearestClickable(node)
            } else {
                null
            }
        }
    }

    private fun findByRules(
        root: UiNode,
        ids: List<String>,
        texts: List<String>,
        exclude: (UiNode) -> Boolean = { false },
    ): UiNode? {
        val allNodes = flatten(root)

        // 1. viewId 정확 일치
        if (ids.isNotEmpty()) {
            allNodes.firstNotNullOfOrNull { node ->
                val id = node.viewId
                if (id != null && !exclude(node) && ids.any { it == id }) nearestClickable(node) else null
            }?.let { return it }
        }

        // 2. desc 정확 일치 (대소문자 무시)
        allNodes.firstNotNullOfOrNull { node ->
            val desc = node.desc?.trim()
            if (!desc.isNullOrEmpty() && !exclude(node) && texts.any { desc.equals(it, ignoreCase = true) }) {
                nearestClickable(node)
            } else {
                null
            }
        }?.let { return it }

        // 3. text 정확 일치 (대소문자 무시)
        allNodes.firstNotNullOfOrNull { node ->
            val text = node.text?.trim()
            if (!text.isNullOrEmpty() && !exclude(node) && texts.any { text.equals(it, ignoreCase = true) }) {
                nearestClickable(node)
            } else {
                null
            }
        }?.let { return it }

        // 4. desc 포함 (대소문자 무시; 영문 키워드는 단어 경계 일치로 Send/End 오탐 방지)
        allNodes.firstNotNullOfOrNull { node ->
            val desc = node.desc
            if (!desc.isNullOrEmpty() && !exclude(node) && texts.any { matchesContains(desc, it) }) {
                nearestClickable(node)
            } else {
                null
            }
        }?.let { return it }

        return null
    }

    private fun collectDescAndText(node: UiNode): String =
        flatten(node)
            .flatMap { listOfNotNull(it.desc, it.text) }
            .joinToString(" ")

    private fun matchesContains(haystack: String, needle: String): Boolean {
        val isAsciiWord = needle.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' }
        return if (isAsciiWord) {
            Regex("\\b${Regex.escape(needle)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(haystack)
        } else {
            haystack.contains(needle, ignoreCase = true)
        }
    }

    private fun flatten(root: UiNode): List<UiNode> {
        val result = ArrayList<UiNode>()
        val queue = ArrayDeque<UiNode>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            result.add(current)
            current.children.forEach { queue.addLast(it) }
        }
        return result
    }

    private fun nearestClickable(node: UiNode): UiNode? {
        var cursor: UiNode? = node
        while (cursor != null) {
            if (cursor.clickable) return cursor
            cursor = cursor.parent
        }
        return null
    }
}
