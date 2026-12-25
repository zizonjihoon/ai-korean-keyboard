package com.jihoon.aikoreanboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfflineSpellCheckerTest {

    private val checker = OfflineSpellChecker()

    @Test
    fun defaultDictionary_containsAll15RequiredRules() {
        // v1.1 의 기본 15개는 그대로 유지되고, v1.2 보강 3개가 더해져 18개다.
        assertEquals(15, OfflineSpellChecker.BASE_RULES.size)
        assertEquals(3, OfflineSpellChecker.EXTRA_RULES.size)
        assertEquals(18, OfflineSpellChecker.DEFAULT_RULES.size)
        val expected = mapOf(
            "내다" to "내가",
            "헨즈천" to "핸드폰",
            "ㅎ내드촌" to "핸드폰",
            "뭉장" to "문장",
            "처지먄" to "쳐지면",
            "계솓" to "계속",
            "수정햐" to "수정해",
            "주는더야" to "주는 거야",
            "집아낼" to "잡아낼",
            "스다 없어" to "수가 없어",
            "타자칠때" to "타자 칠 때",
            "중 수" to "줄 수",
            "되요" to "돼요",
            "됬어" to "됐어",
            "할께" to "할게",
            // v1.2 보강 (실제 스크린샷 문장에서 확인)
            "키버드" to "키보드",
            "앝아" to "같아",
            "또란" to "또한"
        )
        for ((wrong, right) in expected) {
            assertEquals(right, checker.findTrailingCorrection(wrong)?.replacement ?: "(없음) [$wrong]")
        }
    }

    @Test
    fun v12ScreenshotCases_areCorrectedInSentences() {
        assertEquals("키보드", checker.correctSentence("키버드"))
        assertEquals("낮은 거 같아", checker.correctSentence("낮은거 앝아"))
        assertEquals("또한", checker.correctSentence("또란"))
        assertEquals(
            "키보드 수정 또한",
            checker.correctSentence("키버드 수정 또란")
        )
        // 문장 끝 어절에서도 잡힌다.
        assertEquals("키보드", checker.findTrailingCorrection("이거 키버드")?.replacement)
        assertEquals("같아", checker.findTrailingCorrection("낮은거 앝아")?.replacement)
    }

    @Test
    fun partialJamo_isNotCorrupted() {
        // 'ㅎㄹ' 처럼 모음이 없는 부분 자모는 바꾸지 않는다.
        assertNull(checker.findTrailingCorrection("ㅎㄹ"))
        assertNull(checker.findTrailingCorrection("ㄱㄷㅂ"))
        assertEquals("ㅎㄹ", checker.correctSentence("ㅎㄹ"))
        // 일부만 음절이 되는 입력도 반쪽 자모 문자열을 만들지 않고 그대로 둔다.
        assertEquals("ㅎㄹㅏ", checker.correctSentence("ㅎㄹㅏ"))
        assertEquals("가ㄴ", checker.correctSentence("가ㄴ"))
        // 완성 음절로만 이루어진 자모 분리 입력은 계속 합친다.
        assertEquals("한", checker.correctSentence("ㅎㅏㄴ"))
        assertEquals("밥", checker.correctSentence("ㅂㅏㅂ"))
    }

    @Test
    fun phraseRules_matchAtEndOfLongerSentence() {
        val c1 = checker.findTrailingCorrection("나는 스다 없어")
        assertEquals("수가 없어", c1?.replacement ?: "")
        assertEquals(5, c1?.replacedLength ?: -1)

        assertEquals("타자 칠 때", checker.findTrailingCorrection("오늘은 타자칠때")?.replacement)
        // '중 수' 는 앞에 공백이 있어야 구문 규칙으로 동작한다.
        assertEquals("줄 수", checker.findTrailingCorrection("할 중 수")?.replacement)
        assertEquals("주는 거야", checker.findTrailingCorrection("이건 주는더야")?.replacement)
    }

    @Test
    fun wordBoundary_isRespected() {
        // '아내다' 안의 '내다'를 건드리면 안 된다.
        assertNull(checker.findTrailingCorrection("아내다"))
        // 이미 올바른 문장은 바꾸지 않는다.
        assertNull(checker.findTrailingCorrection("안녕하세요"))
    }

    @Test
    fun jamoMerge_correctsSeparatedJamoWord() {
        val c = checker.findTrailingCorrection("ㅂㅏㅂ")
        assertEquals("밥", c?.replacement ?: "")
        assertEquals(3, c?.replacedLength ?: -1)
    }

    @Test
    fun englishKeystrokes_convertedToHangul() {
        assertEquals("안녕", checker.findTrailingCorrection("dkssud", allowEnglishToHangul = true)?.replacement)
        // 한국어 모드에서는 영타->한글 변환을 하지 않는다.
        assertNull(checker.findTrailingCorrection("dkssud", allowEnglishToHangul = false))
        // 실제 영단어는 유지
        assertNull(checker.findTrailingCorrection("hello", allowEnglishToHangul = true))
        assertNull(checker.findTrailingCorrection("the", allowEnglishToHangul = true))
    }

    @Test
    fun customWordList_overridesDefault() {
        val custom = OfflineSpellChecker { mapOf("갓새" to "갓생", "되요" to "돼용") }
        assertEquals("갓생", custom.findTrailingCorrection("갓새")?.replacement)
        assertEquals("돼용", custom.findTrailingCorrection("되요")?.replacement)
        // 기본 18개 중 '되요' 하나를 덮어쓰고 '갓새'가 더해져 19개
        assertEquals(19, custom.allRules().size)
    }

    @Test
    fun correctSentence_fixesMultiplePlaces() {
        assertEquals("나는 수가 없어", checker.correctSentence("나는 스다 없어"))
        assertEquals("오늘은 타자 칠 때 불편해요", checker.correctSentence("오늘은 타자칠때 불편해요"))
        assertEquals("그거 돼요", checker.correctSentence("그거 되요"))
        assertEquals("계속 수정해", checker.correctSentence("계솓 수정햐"))
        assertEquals("할 줄 수 있어", checker.correctSentence("할 중 수 있어"))
        assertEquals("밥 먹었어", checker.correctSentence("ㅂㅏㅂ 먹었어"))
        assertEquals("안녕하세요 반가워요", checker.correctSentence("안녕하세요 반가워요"))
    }

    @Test
    fun correctSentence_convertsEnglishKeystrokesOnlyWhenAllowed() {
        // [문장 교정]을 영어 모드에서 누르면 영타 -> 한글 변환을 적용한다.
        assertEquals("안녕", checker.correctSentence("dkssud", allowEnglishToHangul = true))
        // 기본값은 꿄다.
        assertEquals("dkssud", checker.correctSentence("dkssud"))
        // 실제 영단어는 그대로 둔다.
        assertEquals("hello", checker.correctSentence("hello", allowEnglishToHangul = true))
    }
}
