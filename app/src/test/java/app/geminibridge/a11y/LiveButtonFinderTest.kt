package app.geminibridge.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveButtonFinderTest {
    private class FakeNode(
        override val text: String? = null,
        override val desc: String? = null,
        override val viewId: String? = null,
        override val clickable: Boolean = false,
        override val editable: Boolean = false,
        override val className: String? = null,
        override var parent: UiNode? = null,
        children: List<FakeNode> = emptyList(),
    ) : UiNode {
        override val children: List<UiNode> = children

        init {
            children.forEach { it.parent = this }
        }
    }

    @Test
    fun findsClickableNodeMatchingDescLive() {
        val liveBtn = FakeNode(desc = "Live", clickable = true)
        val root = FakeNode(children = listOf(FakeNode(text = "메시지"), liveBtn))

        assertEquals(liveBtn, LiveButtonFinder.find(root, Target.START_LIVE))
    }

    @Test
    fun walksUpToNearestClickableParentWhenTextNodeIsNotClickable() {
        val label = FakeNode(text = "라이브", clickable = false)
        val clickableContainer = FakeNode(clickable = true, children = listOf(label))
        val root = FakeNode(children = listOf(clickableContainer))

        assertEquals(clickableContainer, LiveButtonFinder.find(root, Target.START_LIVE))
    }

    @Test
    fun prefersViewIdMatchOverTextMatch() {
        val textMatch = FakeNode(text = "Live", clickable = true)
        val idMatch = FakeNode(viewId = "com.google.android.apps.bard:id/live_button", clickable = true)
        val root = FakeNode(children = listOf(textMatch, idMatch))

        val found = LiveButtonFinder.find(
            root = root,
            target = Target.START_LIVE,
            startIds = listOf("com.google.android.apps.bard:id/live_button"),
        )
        assertEquals(idMatch, found)
    }

    @Test
    fun findsEndLiveTargetForToggleOff() {
        val endBtn = FakeNode(desc = "Live 모드 종료", clickable = true)
        val root = FakeNode(children = listOf(endBtn))

        assertEquals(endBtn, LiveButtonFinder.find(root, Target.END_LIVE))
        assertNull(LiveButtonFinder.find(root, Target.START_LIVE))

        val endLiveDesc = FakeNode(desc = "End Live", clickable = true)
        val rootEn = FakeNode(children = listOf(FakeNode(desc = "Send", clickable = true), endLiveDesc))
        assertEquals(endLiveDesc, LiveButtonFinder.find(rootEn, Target.END_LIVE))
    }

    @Test
    fun findsSendPhotoButtonOnRealGeminiComposer() {
        val sendIcon = FakeNode(desc = "보내기", clickable = false)
        val sendContainer = FakeNode(clickable = true, children = listOf(sendIcon))
        val root = FakeNode(
            children = listOf(
                FakeNode(desc = "첨부된 사진", clickable = false),
                sendContainer,
            ),
        )

        assertEquals(sendContainer, LiveButtonFinder.find(root, Target.SEND_PHOTO))
        assertNull(LiveButtonFinder.find(root, Target.START_LIVE))
    }

    @Test
    fun findsOpenGeminiLiveButtonOnRealGeminiChat() {
        val liveIcon = FakeNode(desc = "Gemini Live 열기", clickable = false)
        val liveContainer = FakeNode(clickable = true, children = listOf(liveIcon))
        val root = FakeNode(children = listOf(liveContainer))

        assertEquals(liveContainer, LiveButtonFinder.find(root, Target.START_LIVE))
    }

    @Test
    fun findsLiveAttachPlusPhotoAndPickerNodes() {
        val plusBtn = FakeNode(desc = "", clickable = true)
        val liveBar = FakeNode(
            viewId = "com.google.android.googlequicksearchbox:id/assistant_mode_convergence_chat_input_container_conversation_mode",
            children = listOf(
                plusBtn,
                FakeNode(desc = "카메라 전환", clickable = true),
                FakeNode(desc = "마이크 전환", clickable = true),
                FakeNode(desc = "Live 모드 종료", clickable = true),
            ),
        )
        val liveRoot = FakeNode(children = listOf(FakeNode(desc = "옵션 더보기", clickable = true), liveBar))
        assertEquals(plusBtn, LiveButtonFinder.find(liveRoot, Target.LIVE_ATTACH_PLUS))

        val photoItem = FakeNode(clickable = true, children = listOf(FakeNode(text = "사진")))
        val sheetRoot = FakeNode(
            children = listOf(
                FakeNode(clickable = true, children = listOf(FakeNode(text = "카메라"))),
                FakeNode(clickable = true, children = listOf(FakeNode(text = "화면 공유"))),
                photoItem,
            ),
        )
        assertEquals(photoItem, LiveButtonFinder.find(sheetRoot, Target.LIVE_ATTACH_PHOTO))

        val firstPhoto = FakeNode(
            clickable = true,
            children = listOf(FakeNode(desc = "2026. 12. 10. 오전 1:05에 촬영한 사진")),
        )
        val pickerRoot = FakeNode(
            children = listOf(
                FakeNode(
                    desc = "미디어 그리드",
                    children = listOf(
                        FakeNode(clickable = true, children = listOf(FakeNode(text = "닫기"))),
                        firstPhoto,
                        FakeNode(clickable = true, children = listOf(FakeNode(desc = "2026. 12. 9. 오후 10:47에 촬영한 사진"))),
                    ),
                ),
            ),
        )
        assertEquals(firstPhoto, LiveButtonFinder.find(pickerRoot, Target.PICKER_FIRST_PHOTO))

        val doneBtn = FakeNode(clickable = true, children = listOf(FakeNode(text = "완료")))
        val pickerSelectedRoot = FakeNode(children = listOf(doneBtn))
        assertEquals(doneBtn, LiveButtonFinder.find(pickerSelectedRoot, Target.PICKER_DONE))

        val shareScreenItem = FakeNode(clickable = true, children = listOf(FakeNode(text = "화면 공유")))
        assertEquals(shareScreenItem, LiveButtonFinder.find(FakeNode(children = listOf(shareScreenItem)), Target.LIVE_SHARE_SCREEN))

        val startNowBtn = FakeNode(viewId = "android:id/button1", text = "지금 시작", clickable = true)
        assertEquals(startNowBtn, LiveButtonFinder.find(FakeNode(children = listOf(startNowBtn)), Target.PROJECTION_START_NOW))
    }

    @Test
    fun returnsNullWhenNoMatchExists() {
        val root = FakeNode(
            children = listOf(
                FakeNode(text = "전송", desc = "Send", clickable = true),
            ),
        )

        assertNull(LiveButtonFinder.find(root, Target.START_LIVE))
        assertNull(LiveButtonFinder.find(root, Target.END_LIVE))
    }

    @Test
    fun findsLivePromptInputPreferringEditableNode() {
        // 2026-12-10 실기기 Live 화면: 입력칸 content-desc="Gemini에게 물어보기"
        val label = FakeNode(desc = "Gemini에게 물어보기", clickable = true)
        val edit = FakeNode(desc = "Gemini에게 물어보기", editable = true)
        val root = FakeNode(children = listOf(label, FakeNode(children = listOf(edit))))

        assertEquals(edit, LiveButtonFinder.find(root, Target.LIVE_PROMPT_INPUT))
    }

    @Test
    fun livePromptInputFallsBackToAnyEditableField() {
        val edit = FakeNode(text = "", editable = true)
        val root = FakeNode(children = listOf(FakeNode(desc = "첨부파일 추가", clickable = true), edit))

        assertEquals(edit, LiveButtonFinder.find(root, Target.LIVE_PROMPT_INPUT))
    }

    @Test
    fun countsLeadingPickerPhotosWithMinuteLabel() {
        // 2026-12-10 실기기 사진 선택기: content-desc="2026. 12. 10. 오전 11:29에 촬영한 사진"
        fun photo(t: String) = FakeNode(desc = "2026. 12. 10. 오전 ${t}에 촬영한 사진", clickable = true)
        val grid = FakeNode(desc = "미디어 그리드", children = listOf(photo("11:29"), photo("11:29"), photo("11:28"), photo("11:29")))
        val root = FakeNode(children = listOf(FakeNode(desc = "검색"), grid))

        assertEquals(2, LiveButtonFinder.leadingPickerPhotosWith(root, "오전 11:29"))
        assertEquals(0, LiveButtonFinder.leadingPickerPhotosWith(root, "오전 11:30"))
    }

    @Test
    fun detectsAttachmentStillUploading() {
        // 2026-12-10 실측: 첨부 썸네일에 불러오는 중 표시가 떠 있을 때 보내면 Gemini 가 사진을 못 보거나 이전 사진을 설명했다
        val uploading = FakeNode(children = listOf(FakeNode(desc = "첨부된 사진"), FakeNode(className = "android.widget.ProgressBar")))
        val done = FakeNode(children = listOf(FakeNode(desc = "첨부된 사진")))

        assertEquals(true, LiveButtonFinder.isUploading(uploading))
        assertEquals(false, LiveButtonFinder.isUploading(done))
    }

    // 2026-12-11 11:26 Seeker 덤프: 입력창에 사진 칩이 남으면 Live 버튼 자리가 '보내기'로 바뀐다
    private fun stuckTree(extra: List<FakeNode> = emptyList()): Pair<FakeNode, FakeNode> {
        val chipDelete = FakeNode(desc = "이미지 첨부파일 삭제")
        val root = FakeNode(
            children = listOf(
                FakeNode(clickable = true, children = listOf(chipDelete)),
                FakeNode(clickable = true, children = listOf(FakeNode(desc = "보내기"))),
                FakeNode(clickable = true, children = listOf(FakeNode(desc = "첨부파일 추가"))),
            ) + extra,
        )
        return root to chipDelete
    }

    @Test
    fun detectsStuckChipWithSendInsteadOfLive() {
        val (root, chipDelete) = stuckTree()
        assertEquals(true, LiveButtonFinder.isStuckWithAttachment(root))
        assertEquals(chipDelete.parent, LiveButtonFinder.find(root, Target.ATTACHMENT_CHIP_DELETE))
    }

    @Test
    fun notStuckWhenLiveButtonPresent() {
        val (root, _) = stuckTree(listOf(FakeNode(desc = "Gemini Live 열기", clickable = true)))
        assertEquals(false, LiveButtonFinder.isStuckWithAttachment(root))
    }

    @Test
    fun notStuckWithoutChip() {
        val root = FakeNode(children = listOf(FakeNode(clickable = true, children = listOf(FakeNode(desc = "보내기")))))
        assertEquals(false, LiveButtonFinder.isStuckWithAttachment(root))
    }

    /** 2026-12-11 Seeker: 멈춘 번역 세션 화면의 '대화'(모드 전환)를 '실시간 번역'으로 착각해 눌러 대화 모드로 바뀌었다 */
    @Test
    fun translateLiveIgnoresConversationModeButton() {
        val conversation = FakeNode(clickable = true, children = listOf(FakeNode(text = "대화")))
        val mic = FakeNode(clickable = true, children = listOf(FakeNode(desc = "변역 시작")))
        val root = FakeNode(children = listOf(conversation, mic))
        assertEquals(null, LiveButtonFinder.find(root, Target.TRANSLATE_LIVE))
    }

    @Test
    fun translateLiveFindsHomeButton() {
        val live = FakeNode(desc = "실시간 번역", clickable = true)
        val root = FakeNode(children = listOf(FakeNode(desc = "카메라", clickable = true), live))
        assertEquals(live, LiveButtonFinder.find(root, Target.TRANSLATE_LIVE))
    }
}
