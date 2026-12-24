package com.jihoon.aikoreanboard

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * 키보드 설정 저장소 (SharedPreferences).
 * - Gemini API 키
 * - 내 단어장(오타 -> 수정어) : JSON 배열 문자열로 저장
 * - 자동 교정 ON/OFF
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

    // ---------- 자동 교정 ON/OFF ----------
    fun isAutoCorrectEnabled(): Boolean = prefs.getBoolean(KEY_AUTO, true)

    fun setAutoCorrectEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO, enabled).apply()
    }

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

    companion object {
        private const val PREFS_NAME = "ai_korean_keyboard_prefs"
        private const val KEY_API = "gemini_api_key"
        private const val KEY_MY_WORDS = "my_words_json"
        private const val KEY_AUTO = "auto_correct_enabled"
    }
}
