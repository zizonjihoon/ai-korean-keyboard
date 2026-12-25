package com.jihoon.aikoreanboard

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * 키보드 설정 저장소 (SharedPreferences).
 * - Gemini API 키
 * - 내 단어장(오타 -> 수정어) : JSON 배열 문자열로 저장
 * - 클립보드 히스토리 (v1.2): 최근 복사한 텍스트 최대 20개, JSON 배열 문자열로 저장
 *
 * 입력 중에는 읽지 않고, [문장 교정] 버튼이나 [📋] 클립보드 패널을 연 시점에만 읽는다.
 */
class KeyboardPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // ---------- Gemini API 키 ----------
    fun getApiKey(): String = prefs.getString(KEY_API, "")?.trim() ?: ""

    fun setApiKey(key: String) {
        prefs.edit().putString(KEY_API, key.trim()).apply()
    }

    fun clearApiKey() {
        prefs.edit().remove(KEY_API).apply()
    }

    fun hasApiKey(): Boolean = getApiKey().isNotEmpty()

    // ---------- 내 단어장 ----------
    /** 등록 순서를 유지한 '오타 -> 수정어' 목록. */
    fun getMyWords(): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        val raw = prefs.getString(KEY_MY_WORDS, "[]") ?: "[]"
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val wrong = obj.optString("from", "")
                val right = obj.optString("to", "")
                if (wrong.isNotEmpty() && right.isNotEmpty()) result[wrong] = right
            }
        } catch (e: Exception) {
            // 손상된 JSON 은 무시하고 빈 단어장으로 처리 (크래시 방지)
        }
        return result
    }

    /** 단어장에 추가(같은 오타가 있으면 수정어를 덮어쓴다). 빈 값이면 false. */
    fun addWord(wrongRaw: String, rightRaw: String): Boolean {
        val wrong = wrongRaw.trim()
        val right = rightRaw.trim()
        if (wrong.isEmpty() || right.isEmpty()) return false
        val words = LinkedHashMap(getMyWords())
        words[wrong] = right
        saveMyWords(words)
        return true
    }

    fun removeWord(wrong: String) {
        val words = LinkedHashMap(getMyWords())
        if (words.remove(wrong) != null) saveMyWords(words)
    }

    private fun saveMyWords(words: Map<String, String>) {
        val arr = JSONArray()
        for ((wrong, right) in words) {
            val obj = JSONObject()
            obj.put("from", wrong)
            obj.put("to", right)
            arr.put(obj)
        }
        prefs.edit().putString(KEY_MY_WORDS, arr.toString()).apply()
    }

    // ---------- 클립보드 히스토리 (최신순, 최대 20개) ----------
    fun getClipboardHistory(): List<String> {
        val result = ArrayList<String>()
        val raw = prefs.getString(KEY_CLIPBOARD, "[]") ?: "[]"
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "")
                if (s.isNotEmpty()) result.add(s)
            }
        } catch (e: Exception) {
            // 손상된 JSON 은 무시
        }
        return result
    }

    /** 항목을 맨 앞에 추가한다. 같은 내용이 이미 있으면 앞으로 끌어올린다(중복 제거). */
    fun addClipboardItem(text: String): List<String> {
        val trimmed = text.trim()
        val current = ArrayList(getClipboardHistory())
        if (trimmed.isEmpty()) return current
        current.remove(trimmed)
        current.add(0, trimmed)
        while (current.size > MAX_CLIPBOARD_HISTORY) {
            current.removeAt(current.size - 1)
        }
        saveClipboard(current)
        return current
    }

    fun clearClipboardHistory() {
        prefs.edit().remove(KEY_CLIPBOARD).apply()
    }

    private fun saveClipboard(items: List<String>) {
        val arr = JSONArray()
        for (s in items) arr.put(s)
        prefs.edit().putString(KEY_CLIPBOARD, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "ai_korean_keyboard_prefs"
        private const val KEY_API = "gemini_api_key"
        private const val KEY_MY_WORDS = "my_words_json"
        private const val KEY_CLIPBOARD = "clipboard_history_json"
        const val MAX_CLIPBOARD_HISTORY = 20
    }
}
