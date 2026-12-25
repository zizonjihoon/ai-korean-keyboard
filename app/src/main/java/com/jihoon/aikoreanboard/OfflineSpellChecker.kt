package com.jihoon.aikoreanboard

/**
 * 1단계 오프라인 오타 교정기.
 *
 * - 기본 오타 사전 18개 (v1.1 의 15개 + v1.2 보강 3개: 키버드→키보드, 앝아→같아, 또란→또한)
 * - 설정 화면에서 등록한 '내 단어장' (기본 사전보다 우선)
 * - 자모 분리 입력 합치기 (예: "ㅂㅏㅂ" -> "밥")
 * - 한영 전환 실수 변환 (예: "dkssud" -> "안녕")
 *
 * 외부 네트워크나 Gemini 없이 즉시 동작한다.
 */
class OfflineSpellChecker(
    private val customWordsProvider: () -> Map<String, String> = { emptyMap() }
) {

    /** 교정 결과: 커서 앞 replacedLength 글자를 replacement 로 바꾸면 된다. original 은 되돌리기용 원래 문자열. */
    data class Correction(val replacedLength: Int, val original: String, val replacement: String)

    /** 사용자 지정 단어장과 기본 사전을 합친 전체 규칙 (사용자 단어장 우선). */
    fun allRules(): List<Pair<String, String>> {
        val custom = customWordsProvider()
        val result = ArrayList<Pair<String, String>>()
        for ((wrong, right) in custom) {
            if (wrong.isNotBlank() && right.isNotBlank()) result.add(Pair(wrong, right))
        }
        for ((wrong, right) in DEFAULT_RULES) {
            if (!custom.containsKey(wrong)) result.add(Pair(wrong, right))
        }
        return result
    }

    /**
     * 커서 바로 앞 텍스트에서 교정할 부분을 찾는다.
     *
     * 1) 사전 규칙(공백 포함 구문 포함) 중 커서 앞에서 끝나는 가장 긴 항목
     * 2) 마지막 어절에 대한 교정 (정확 일치, 자모 합치기, 영타 -> 한글)
     */
    fun findTrailingCorrection(
        textBeforeCursor: String,
        allowEnglishToHangul: Boolean = false
    ): Correction? {
        if (textBeforeCursor.isEmpty()) return null

        val rules = allRules().sortedByDescending { it.first.length }
        for ((wrong, right) in rules) {
            if (wrong.isEmpty() || wrong == right) continue
            if (!textBeforeCursor.endsWith(wrong)) continue
            val start = textBeforeCursor.length - wrong.length
            // 어절 경계 확인: 앞 글자가 단어 글자면 다른 단어의 일부이므로 건드리지 않는다.
            if (start > 0 && isWordChar(textBeforeCursor[start - 1])) continue
            return Correction(wrong.length, wrong, right)
        }

        val tokenStart = findLastTokenStart(textBeforeCursor)
        val token = textBeforeCursor.substring(tokenStart)
        if (token.isEmpty()) return null
        val fixed = correctWord(token, allowEnglishToHangul) ?: return null
        if (fixed == token) return null
        return Correction(token.length, token, fixed)
    }

    /** 단어 하나를 교정한다. 바꿀 내용이 없으면 null. */
    fun correctWord(word: String, allowEnglishToHangul: Boolean = false): String? {
        if (word.isEmpty()) return null

        // 1) 사전 정확 일치 (내 단어장 우선)
        for ((wrong, right) in allRules()) {
            if (wrong == word) return if (right != word) right else null
        }

        // 2) 자모 분리 합치기: "ㅂㅏㅂ" -> "밥"
        //    'ㅎㄹ' 같은 부분 자모(모음 없음)나 'ㄱㅏㄴㄱ' 처럼 일부만 음절이 되는 경우는
        //    결과가 완성된 한글 음절로만 이루어졌을 때에만 교정한다(반쪽 자모 문자열을 만들지 않음).
        if (word.any { HangulComposer.isCompatibilityJamo(it) }) {
            val hasVowel = word.any { HangulComposer.isHangulVowelJamo(it) }
            if (hasVowel) {
                val merged = HangulComposer.mergeJamoText(word)
                if (merged != word && merged.isNotEmpty() &&
                    merged.all { HangulComposer.isHangulSyllable(it) }
                ) {
                    return merged
                }
            }
        }

        // 3) 한영 전환 실수: "dkssud" -> "안녕"
        if (allowEnglishToHangul && isLatinWord(word)) {
            val lower = word.lowercase()
            if (lower !in ENGLISH_KEEP) {
                val converted = HangulComposer.romajaToHangul(word)
                if (converted != word) {
                    val syllables = converted.count { HangulComposer.isHangulSyllable(it) }
                    val allSyllables = converted.isNotEmpty() && converted.all { HangulComposer.isHangulSyllable(it) }
                    // 자판을 잘못 눌러 생긴 '완성된 한글 음절 2개 이상'만 변환한다.
                    if (allSyllables && syllables >= 2) return converted
                }
            }
        }
        return null
    }

    /** 문장 전체에 기본 사전 + 사용자 단어장 + 자모 합치기를 적용한다 ([문장 교정] 1단계 / API 키 없을 때). */
    fun correctSentence(sentence: String, allowEnglishToHangul: Boolean = false): String {
        var result = sentence
        val rules = allRules().sortedByDescending { it.first.length }
        for ((wrong, right) in rules) {
            if (wrong.isEmpty() || wrong == right) continue
            result = replaceAllWithBoundary(result, wrong, right)
        }

        // 어절 단위 자모 합치기
        val tokenRegex = Regex("[가-힣ㄱ-ㅎㅏ-ㅣA-Za-z]+")
        val sb = StringBuilder()
        var last = 0
        for (m in tokenRegex.findAll(result)) {
            sb.append(result, last, m.range.first)
            val token = m.value
            val fixed = correctWord(token, allowEnglishToHangul = allowEnglishToHangul) ?: token
            sb.append(fixed)
            last = m.range.last + 1
        }
        sb.append(result, last, result.length)
        result = sb.toString()
        return result
    }

    private fun replaceAllWithBoundary(text: String, wrong: String, right: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i <= text.length - wrong.length) {
            val idx = text.indexOf(wrong, i)
            if (idx < 0) break
            val beforeOk = idx == 0 || !isWordChar(text[idx - 1])
            val end = idx + wrong.length
            val afterOk = end >= text.length || !isWordChar(text[end])
            if (beforeOk && afterOk) {
                sb.append(text, i, idx)
                sb.append(right)
                i = end
            } else {
                sb.append(text, i, idx + 1)
                i = idx + 1
            }
        }
        sb.append(text, i, text.length)
        return sb.toString()
    }

    private fun findLastTokenStart(text: String): Int {
        var i = text.length
        while (i > 0 && isWordChar(text[i - 1])) i--
        return i
    }

    private fun isLatinWord(word: String): Boolean =
        word.isNotEmpty() && word.all { it in 'a'..'z' || it in 'A'..'Z' }

    companion object {
        /** v1.1 까지의 기본 오타 사전 15개. */
        val BASE_RULES: List<Pair<String, String>> = listOf(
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
            "할께" to "할게"
        )

        /** v1.2 에서 실제 사용자 스크린샷 문장에서 확인한 오타 3개를 보강. */
        val EXTRA_RULES: List<Pair<String, String>> = listOf(
            "키버드" to "키보드",
            "앝아" to "같아",
            "또란" to "또한"
        )

        /** 기본 오타 사전 = 기존 15개 + v1.2 보강 3개 (총 18개). */
        val DEFAULT_RULES: List<Pair<String, String>> = BASE_RULES + EXTRA_RULES

        fun defaultRulesText(): String =
            DEFAULT_RULES.joinToString("\n") { "• ${it.first}  →  ${it.second}" }

        fun isWordChar(c: Char): Boolean {
            val code = c.code
            return code in 0xAC00..0xD7A3 ||   // 완성 한글
                code in 0x3131..0x3163 ||       // 호환용 자모
                code in 0x41..0x5A ||           // A-Z
                code in 0x61..0x7A              // a-z
        }

        /** 실제 영단어는 한영 전환 오타로 오인하지 않기 위한 최소 목록. */
        private val ENGLISH_KEEP: Set<String> = setOf(
            "the", "and", "for", "you", "are", "but", "not", "with", "this", "that",
            "have", "from", "they", "will", "your", "what", "when", "where", "which",
            "there", "their", "about", "would", "could", "should", "hello", "hi",
            "ok", "okay", "yes", "no", "on", "in", "at", "to", "of", "is", "it",
            "be", "as", "or", "an", "a", "i", "we", "he", "she", "my", "me", "do",
            "go", "so", "if", "up", "by", "all", "can", "get", "one", "out", "was",
            "has", "had", "how", "who", "why", "see", "use", "new", "now", "man",
            "day", "way", "may", "say", "too", "any", "old", "our", "try", "ask",
            "own", "add", "put", "run", "set", "top", "end", "far", "low", "big",
            "red", "hot", "dog", "cat", "car", "bus", "sun", "mom", "dad", "boy",
            "girl", "love", "time", "good", "nice", "best", "test", "text", "word",
            "key", "keyboard", "sorry", "thanks", "thank"
        )
    }
}
