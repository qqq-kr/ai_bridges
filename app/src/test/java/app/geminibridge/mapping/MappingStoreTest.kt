package app.geminibridge.mapping

import org.junit.Assert.assertEquals
import org.junit.Test

class MappingStoreTest {
    @Test
    fun nullBecomesTravelDefault() =
        assertEquals(MappingStore.DEFAULT_PHOTO_PROMPT, MappingStore.migratePrompt(null))

    @Test
    fun oldDefaultBecomesTravelDefault() =
        assertEquals(MappingStore.DEFAULT_PHOTO_PROMPT, MappingStore.migratePrompt("이 사진을 설명해 줘"))

    @Test
    fun userPromptKept() =
        assertEquals("가격만 읽어 줘", MappingStore.migratePrompt("가격만 읽어 줘"))

    @Test
    fun defaultIsShortPrompt() = assertEquals("사진을 설명해 줘", MappingStore.DEFAULT_PHOTO_PROMPT)

    @Test
    fun longTravelPromptBecomesShortDefault() = assertEquals(
        MappingStore.DEFAULT_PHOTO_PROMPT,
        MappingStore.migratePrompt("사진에 글자가 있으면 한국어로 번역해서 읽어 줘. 메뉴면 음식이 어떤 요리인지 짧게 설명해 줘. 글자가 없으면 무엇이 보이는지 설명해 줘."),
    )
}
