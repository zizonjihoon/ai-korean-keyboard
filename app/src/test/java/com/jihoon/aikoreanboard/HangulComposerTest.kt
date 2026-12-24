package com.jihoon.aikoreanboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HangulComposerTest {

    private fun typeAll(keys: String): String {
        val composer = HangulComposer()
        val out = StringBuilder()
        for (ch in keys) {
            val step = composer.inputQwerty(ch)
            out.append(step.committed)
        }
        out.append(composer.currentText())
        return out.toString()
    }

    @Test
    fun qwertyTyping_makesSyllables() {
        assertEquals("안녕", typeAll("dkssud"))
        assertEquals("한글", typeAll("gksrmf"))
        assertEquals("내다", typeAll("soek"))
        assertEquals("밥", typeAll("qkq"))
        assertEquals("과", typeAll("rhk"))
    }

    @Test
    fun compoundFinal_movesToNextSyllableWhenVowelComes() {
        val composer = HangulComposer()
        for (ch in "rkfr") {
            composer.inputQwerty(ch)
        }
        assertEquals("갉", composer.currentText())

        val step = composer.inputQwerty('h') // ㅗ
        assertEquals("갈", step.committed)
        assertEquals("고", step.composing)
    }

    @Test
    fun backspace_deletesJamoByJamo() {
        val composer = HangulComposer()
        composer.inputQwerty('q') // ㅂ
        composer.inputQwerty('k') // ㅏ
        composer.inputQwerty('q') // ㅂ (받침)
        assertEquals("밥", composer.currentText())

        assertEquals("바", composer.backspace()?.composing)
        assertEquals("ㅂ", composer.backspace()?.composing)
        assertEquals("", composer.backspace()?.composing)
        assertNull(composer.backspace())
    }

    @Test
    fun backspace_splitsCompoundVowel() {
        val composer = HangulComposer()
        composer.inputQwerty('r') // ㄱ
        composer.inputQwerty('h') // ㅗ
        composer.inputQwerty('k') // ㅏ -> 과
        assertEquals("과", composer.currentText())
        assertEquals("고", composer.backspace()?.composing)
        assertEquals("ㄱ", composer.backspace()?.composing)
        assertEquals("", composer.backspace()?.composing)
    }

    @Test
    fun doubleConsonant_usesShift() {
        val composer = HangulComposer()
        val first = composer.inputQwerty('q', shift = true)
        assertEquals("ㅃ", first.composing)
        val second = composer.inputQwerty('k', shift = false)
        assertEquals("빠", second.composing)
    }

    @Test
    fun mergeJamoText_combinesSeparatedJamo() {
        assertEquals("밥", HangulComposer.mergeJamoText("ㅂㅏㅂ"))
        assertEquals("한글", HangulComposer.mergeJamoText("ㅎㅏㄴㄱㅡㄹ"))
        assertEquals("안녕", HangulComposer.mergeJamoText("ㅇㅏㄴㄴㅕㅇ"))
        assertEquals("밥 먹었어", HangulComposer.mergeJamoText("ㅂㅏㅂ 먹었어"))
    }

    @Test
    fun romajaToHangul_convertsEnglishKeystrokes() {
        assertEquals("안녕", HangulComposer.romajaToHangul("dkssud"))
        assertEquals("한글", HangulComposer.romajaToHangul("gksrmf"))
        assertEquals("가나다", HangulComposer.romajaToHangul("rkskek"))
    }
}
