package com.jihoon.aikoreanboard

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 2단계 문맥 교정용 Gemini API 클라이언트.
 *
 * - REST endpoint: gemini-2.0-flash:generateContent
 * - HttpURLConnection 기반(외부 라이브러리 없음)
 * - API 키가 비었거나, 네트워크/HTTP/파싱 오류가 나면 예외를 던지지 않고 null 반환 -> 호출자가 1단계 오프라인 교정으로 폴백
 * - 반드시 백그라운드 스레드(Executor)에서 호출해야 한다.
 */
class GeminiCorrectionClient {

    fun isConfigured(apiKey: String): Boolean = apiKey.isNotBlank()

    /** 문장을 교정해 돌려준다. 실패 시 null. */
    fun correctSentence(apiKey: String, sentence: String): String? {
        if (apiKey.isBlank() || sentence.isBlank()) return null
        var conn: HttpURLConnection? = null
        try {
            val url = URL(ENDPOINT)
            val connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                useCaches = false
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("x-goog-api-key", apiKey)
            }
            conn = connection
            val body = buildRequestBody(sentence)
            connection.outputStream.use { out ->
                out.write(body.toByteArray(Charsets.UTF_8))
                out.flush()
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                // 오류 본문에는 키가 포함되지 않지만 로그에는 짧게만 남긴다.
                Log.w(TAG, "Gemini HTTP error: $code")
                return null
            }
            val response = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return parseResponse(response)
        } catch (e: Exception) {
            // 네트워크 없음, 타임아웃, JSON 오류 등 -> 절대 크래시 내지 않고 null
            Log.w(TAG, "Gemini request failed: ${e.javaClass.simpleName}")
            return null
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun buildRequestBody(sentence: String): String {
        val root = JSONObject()

        val systemInstruction = JSONObject()
        systemInstruction.put(
            "parts",
            JSONArray().put(JSONObject().put("text", SYSTEM_PROMPT))
        )
        root.put("systemInstruction", systemInstruction)

        val content = JSONObject()
        content.put("role", "user")
        content.put(
            "parts",
            JSONArray().put(JSONObject().put("text", sentence))
        )
        root.put("contents", JSONArray().put(content))

        val generationConfig = JSONObject()
        generationConfig.put("temperature", 0.0)
        generationConfig.put("topP", 0.95)
        generationConfig.put("maxOutputTokens", 256)
        root.put("generationConfig", generationConfig)

        return root.toString()
    }

    private fun parseResponse(response: String): String? {
        try {
            val root = JSONObject(response)
            val candidates = root.optJSONArray("candidates") ?: return null
            if (candidates.length() == 0) return null
            val first = candidates.optJSONObject(0) ?: return null
            val content = first.optJSONObject("content") ?: return null
            val parts = content.optJSONArray("parts") ?: return null
            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                val text = part.optString("text", "")
                if (text.isNotEmpty()) sb.append(text)
            }
            var text = sb.toString().trim()
            text = text.trim('"', '\'', '`', '“', '”', '‘', '’', ' ', '\n')
            text = text.replace("\r", "").replace("\n", " ").trim()
            if (text.isEmpty()) return null
            if (text.length > MAX_OUTPUT_CHARS) text = text.substring(0, MAX_OUTPUT_CHARS)
            return text
        } catch (e: Exception) {
            return null
        }
    }

    companion object {
        private const val TAG = "GeminiCorrection"
        private const val CONNECT_TIMEOUT_MS = 7000
        private const val READ_TIMEOUT_MS = 10000
        private const val MAX_OUTPUT_CHARS = 400

        const val ENDPOINT =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent"

        private const val SYSTEM_PROMPT =
            "당신은 한국어 타이핑 오타 교정기입니다. " +
                "사용자가 입력한 문장에서 오타, 맞춤법, 띄어쓰기만 자연스럽게 고치세요. " +
                "원래 의미와 말투(반말/존댓말), 이모티콘, 신조어, 고유명사는 그대로 유지하세요. " +
                "문장을 새로 쓰거나 내용을 추가하지 마세요. " +
                "설명, 따옴표, 인사말 없이 교정된 문장만 출력하세요. " +
                "고칠 것이 없으면 원문을 그대로 출력하세요."
    }
}
