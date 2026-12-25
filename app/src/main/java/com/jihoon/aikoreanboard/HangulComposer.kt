package com.jihoon.aikoreanboard

/**
 * 두벌식 한글 오토마타.
 *
 * - QWERTY 키 입력을 초성/중성/종성 상태 기계로 조합 (예: q w k s g k -> "안녕" 아니고, d k s s u d -> "안녕")
 * - 겹모음(ㅘ, ㅙ, ㅚ, ㅝ, ㅞ, ㅟ, ㅢ), 겹받침(ㄳ, ㄵ, ㄶ, ㄺ, ㄻ, ㄼ, ㄽ, ㄾ, ㄿ, ㅀ, ㅄ) 지원
 * - 자모 단위 백스페이스 (겹모음/겹받침은 한 자모씩 분리)
 * - 분리된 자모 문자열 합치기 (예: "ㅂㅏㅂ" -> "밥")
 * - 한영 전환 실수 변환 (예: romajaToHangul("dkssud") -> "안녕")
 */
class HangulComposer {

    /** committed: 기존 조합 영역을 확정해 입력할 글자, composing: 새로 조합 중인 글자 */
    data class Step(val committed: String, val composing: String)

    private var cho = -1   // 초성 인덱스 (CHO_STR 기준, -1 = 없음)
    private var jung = -1  // 중성 인덱스 (JUNG_STR 기준, -1 = 없음)
    private var jong = 0   // 종성 인덱스 (JONG_STR 기준, 0 = 받침 없음)

    fun reset() {
        cho = -1
        jung = -1
        jong = 0
    }

    fun hasContent(): Boolean = cho >= 0 || jung >= 0

    fun currentText(): String = buildText()

    private fun buildText(): String = when {
        cho >= 0 && jung >= 0 -> (0xAC00 + cho * 21 * 28 + jung * 28 + jong).toChar().toString()
        cho >= 0 -> CHO_STR[cho].toString()
        jung >= 0 -> JUNG_STR[jung].toString()
        else -> ""
    }

    /** QWERTY 키(예: 'd', 'k')를 자모로 바꿔 입력한다. shift=true면 ㄲ/ㄸ/ㅃ/ㅆ/ㅉ/ㅒ/ㅖ. */
    fun inputQwerty(key: Char, shift: Boolean = false): Step {
        val jamo = mapKeyToJamo(key, shift) ?: return Step("", buildText())
        return inputJamo(jamo)
    }

    /** 자모 한 글자를 조합 상태 기계에 입력한다 (키보드 입력 및 자모 합치기 공용). */
    fun inputJamo(jamo: Char): Step {
        if (isConsonant(jamo)) return inputConsonant(jamo)
        if (isVowel(jamo)) return inputVowel(jamo)
        val jIdx = JONG_STR.indexOf(jamo)
        if (jIdx > 0) {
            // 받침 전용 겹받침 (ㄳ, ㄵ, ㄶ, ㄺ, ㄻ, ㄼ, ㄽ, ㄾ, ㄿ, ㅀ, ㅄ)
            val before = buildText()
            if (cho >= 0 && jung >= 0 && jong == 0) {
                jong = jIdx
                return Step("", buildText())
            }
            if (cho >= 0 && jung >= 0 && jong > 0) {
                val combined = JONG_COMBINE[JONG_STR[jong].toString() + jamo]
                if (combined != null) {
                    jong = JONG_STR.indexOf(combined)
                    return Step("", buildText())
                }
            }
            return Step("", before)
        }
        return Step("", buildText())
    }

    private fun inputConsonant(c: Char): Step {
        val newCho = CHO_STR.indexOf(c)
        if (newCho < 0) return Step("", buildText())
        val before = buildText()

        if (cho < 0) {
            if (jung >= 0) {
                // 단독 모음 뒤 자음: 모음 확정 후 새 자음 시작
                jung = -1
                cho = newCho
                return Step(before, buildText())
            }
            cho = newCho
            return Step("", buildText())
        }

        if (jung < 0) {
            // 단독 자음 다음 자음: 앞 자음 확정 후 새 자음
            cho = newCho
            return Step(before, buildText())
        }

        // cho >= 0 && jung >= 0
        if (jong == 0) {
            val newJong = JONG_STR.indexOf(c)
            if (newJong > 0) {
                jong = newJong
                return Step("", buildText())
            }
            // 받침이 될 수 없는 자음(ㄸ, ㅃ, ㅉ)
            reset()
            cho = newCho
            return Step(before, buildText())
        }

        // 받침이 있는 상태에서 자음 입력: 겹받침 시도
        val combined = JONG_COMBINE[JONG_STR[jong].toString() + c]
        if (combined != null) {
            jong = JONG_STR.indexOf(combined)
            return Step("", buildText())
        }
        reset()
        cho = newCho
        return Step(before, buildText())
    }

    private fun inputVowel(v: Char): Step {
        val newJung = JUNG_STR.indexOf(v)
        if (newJung < 0) return Step("", buildText())
        val before = buildText()

        if (cho < 0 && jung < 0) {
            jung = newJung
            return Step("", buildText())
        }

        if (cho >= 0 && jung < 0) {
            jung = newJung
            return Step("", buildText())
        }

        if (cho < 0 && jung >= 0) {
            // 단독 모음 연속
            val combined = JUNG_COMBINE[JUNG_STR[jung].toString() + v]
            if (combined != null) {
                jung = JUNG_STR.indexOf(combined)
                return Step("", buildText())
            }
            jung = newJung
            return Step(before, buildText())
        }

        // cho >= 0 && jung >= 0
        if (jong == 0) {
            val combined = JUNG_COMBINE[JUNG_STR[jung].toString() + v]
            if (combined != null) {
                jung = JUNG_STR.indexOf(combined)
                return Step("", buildText())
            }
            reset()
            jung = newJung
            return Step(before, buildText())
        }

        // 받침이 있는 상태에서 모음 입력: 받침(마지막 자음)을 다음 음절 초성으로 이동
        val curJong = JONG_STR[jong]
        val split = JONG_SPLIT[curJong]
        if (split != null) {
            jong = JONG_STR.indexOf(split.first)
            val committed = buildText()
            reset()
            cho = CHO_STR.indexOf(split.second)
            jung = newJung
            return Step(committed, buildText())
        }
        // 단순 받침은 다음 음절 초성으로 이동하므로, 앞 음절에서는 받침을 뺀 글자를 확정한다. (예: 간 + ㅏ -> 가 + 나)
        val movedCho = CHO_STR.indexOf(curJong)
        jong = 0
        val committedNoJong = buildText()
        reset()
        cho = movedCho
        jung = newJung
        return Step(committedNoJong, buildText())
    }

    /**
     * 조합 중인 글자에서 자모 한 개를 지운다.
     * 조합 중인 내용이 없으면 null (서비스는 편집기의 앞 글자를 지운다).
     */
    fun backspace(): Step? {
        if (!hasContent()) return null
        if (jong > 0) {
            val split = JONG_SPLIT[JONG_STR[jong]]
            jong = if (split != null) JONG_STR.indexOf(split.first) else 0
        } else if (jung >= 0) {
            val prev = JUNG_SPLIT[JUNG_STR[jung]]
            jung = if (prev != null) JUNG_STR.indexOf(prev) else -1
        } else if (cho >= 0) {
            cho = -1
        }
        return Step("", buildText())
    }

    companion object {
        private const val CHO_STR = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"
        private const val JUNG_STR = "ㅏㅐㅑㅒㅓㅔㅕㅖㅗㅘㅙㅚㅛㅜㅝㅞㅟㅠㅡㅢㅣ"
        private const val JONG_STR = "\u0000ㄱㄲㄳㄴㄵㄶㄷㄹㄺㄻㄼㄽㄾㄿㅀㅁㅂㅄㅅㅆㅇㅈㅊㅋㅌㅍㅎ"

        private val JUNG_COMBINE: Map<String, Char> = mapOf(
            "ㅗㅏ" to 'ㅘ', "ㅗㅐ" to 'ㅙ', "ㅗㅣ" to 'ㅚ',
            "ㅜㅓ" to 'ㅝ', "ㅜㅔ" to 'ㅞ', "ㅜㅣ" to 'ㅟ',
            "ㅡㅣ" to 'ㅢ'
        )

        private val JUNG_SPLIT: Map<Char, Char> = mapOf(
            'ㅘ' to 'ㅗ', 'ㅙ' to 'ㅗ', 'ㅚ' to 'ㅗ',
            'ㅝ' to 'ㅜ', 'ㅞ' to 'ㅜ', 'ㅟ' to 'ㅜ',
            'ㅢ' to 'ㅡ'
        )

        private val JONG_COMBINE: Map<String, Char> = mapOf(
            "ㄱㅅ" to 'ㄳ', "ㄴㅈ" to 'ㄵ', "ㄴㅎ" to 'ㄶ',
            "ㄹㄱ" to 'ㄺ', "ㄹㅁ" to 'ㄻ', "ㄹㅂ" to 'ㄼ', "ㄹㅅ" to 'ㄽ',
            "ㄹㅌ" to 'ㄾ', "ㄹㅍ" to 'ㄿ', "ㄹㅎ" to 'ㅀ',
            "ㅂㅅ" to 'ㅄ'
        )

        private val JONG_SPLIT: Map<Char, Pair<Char, Char>> = mapOf(
            'ㄳ' to ('ㄱ' to 'ㅅ'), 'ㄵ' to ('ㄴ' to 'ㅈ'), 'ㄶ' to ('ㄴ' to 'ㅎ'),
            'ㄺ' to ('ㄹ' to 'ㄱ'), 'ㄻ' to ('ㄹ' to 'ㅁ'), 'ㄼ' to ('ㄹ' to 'ㅂ'),
            'ㄽ' to ('ㄹ' to 'ㅅ'), 'ㄾ' to ('ㄹ' to 'ㅌ'), 'ㄿ' to ('ㄹ' to 'ㅍ'),
            'ㅀ' to ('ㄹ' to 'ㅎ'), 'ㅄ' to ('ㅂ' to 'ㅅ')
        )

        private val KEY_LOWER: Map<Char, Char> = mapOf(
            'q' to 'ㅂ', 'w' to 'ㅈ', 'e' to 'ㄷ', 'r' to 'ㄱ', 't' to 'ㅅ',
            'y' to 'ㅛ', 'u' to 'ㅕ', 'i' to 'ㅑ', 'o' to 'ㅐ', 'p' to 'ㅔ',
            'a' to 'ㅁ', 's' to 'ㄴ', 'd' to 'ㅇ', 'f' to 'ㄹ', 'g' to 'ㅎ',
            'h' to 'ㅗ', 'j' to 'ㅓ', 'k' to 'ㅏ', 'l' to 'ㅣ',
            'z' to 'ㅋ', 'x' to 'ㅌ', 'c' to 'ㅊ', 'v' to 'ㅍ', 'b' to 'ㅠ',
            'n' to 'ㅜ', 'm' to 'ㅡ'
        )

        private val KEY_SHIFT: Map<Char, Char> = mapOf(
            'q' to 'ㅃ', 'w' to 'ㅉ', 'e' to 'ㄸ', 'r' to 'ㄲ', 't' to 'ㅆ',
            'o' to 'ㅒ', 'p' to 'ㅖ'
        )

        fun mapKeyToJamo(key: Char, shift: Boolean = false): Char? {
            val lower = key.lowercaseChar()
            if (shift) {
                val shifted = KEY_SHIFT[lower]
                if (shifted != null) return shifted
            }
            return KEY_LOWER[lower]
        }

        /**
         * 롱프레스(길게 누르기)로 입력할 쌍자음/겹모음.
         * ㄱ/ㄷ/ㅂ/ㅅ/ㅈ -> ㄲ/ㄸ/ㅃ/ㅆ/ㅉ, ㅐ/ㅔ -> ㅒ/ㅖ.
         * 지원하지 않는 키는 null.
         */
        private val KEY_LONG_PRESS: Map<Char, Char> = mapOf(
            'r' to 'ㄲ', 'e' to 'ㄸ', 'q' to 'ㅃ', 't' to 'ㅆ', 'w' to 'ㅉ',
            'o' to 'ㅒ', 'p' to 'ㅖ'
        )

        /** QWERTY 키(예: 'r')를 길게 눌렀을 때 입력할 쌍자음/겹모음. 예: 'r' -> 'ㄲ', 'o' -> 'ㅒ' */
        fun longPressJamo(key: Char): Char? = KEY_LONG_PRESS[key.lowercaseChar()]

        fun isConsonant(c: Char): Boolean = CHO_STR.indexOf(c) >= 0

        fun isVowel(c: Char): Boolean = JUNG_STR.indexOf(c) >= 0

        fun isCompatibilityJamo(c: Char): Boolean = c.code in 0x3131..0x3163

        /** 호환용 자모 중 모음(ㅏ~ㅣ)인지. 자모 합치기 가능 여부 판단에 쓴다. */
        fun isHangulVowelJamo(c: Char): Boolean = c.code in 0x314F..0x3163

        fun isHangulSyllable(c: Char): Boolean = c.code in 0xAC00..0xD7A3

        /** 로마자/영타로 입력된 문자열을 두벌식 한글 자판 기준으로 변환한다. 예: "dkssud" -> "안녕" */
        fun romajaToHangul(input: String): String {
            val composer = HangulComposer()
            val out = StringBuilder()
            for (ch in input) {
                val jamo = mapKeyToJamo(ch, ch.isUpperCase())
                if (jamo == null) {
                    out.append(composer.currentText())
                    composer.reset()
                    out.append(ch)
                    continue
                }
                val step = composer.inputJamo(jamo)
                if (step.committed.isNotEmpty()) out.append(step.committed)
            }
            out.append(composer.currentText())
            return out.toString()
        }

        /**
         * 분리된 호환용 자모 문자열을 음절로 합친다.
         * 예: "ㅂㅏㅂ" -> "밥", "ㅎㅏㄴㄱㅡㄹ" -> "한글"
         * 호환용 자모가 아닌 글자(완성된 한글, 영문, 공백 등)는 그대로 둔다.
         */
        fun mergeJamoText(text: String): String {
            val sb = StringBuilder()
            val run = StringBuilder()
            for (ch in text) {
                if (isCompatibilityJamo(ch)) {
                    run.append(ch)
                } else {
                    if (run.isNotEmpty()) {
                        sb.append(composeJamoSequence(run.toString()))
                        run.setLength(0)
                    }
                    sb.append(ch)
                }
            }
            if (run.isNotEmpty()) sb.append(composeJamoSequence(run.toString()))
            return sb.toString()
        }

        private fun composeJamoSequence(seq: String): String {
            val composer = HangulComposer()
            val out = StringBuilder()
            for (j in seq) {
                val step = composer.inputJamo(j)
                if (step.committed.isNotEmpty()) out.append(step.committed)
            }
            val cur = composer.currentText()
            if (cur.isNotEmpty()) out.append(cur)
            return out.toString()
        }
    }
}
