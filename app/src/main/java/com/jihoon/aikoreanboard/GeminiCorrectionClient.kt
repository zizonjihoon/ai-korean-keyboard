package com.jihoon.aikoreanboard

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

/**
 * 2단계 문맥 교정 결과.
 *
 * v1.1 처럼 null 만 돌려주면 실패 원인을 알 수 없어서, 성공/실패를 구분한 결과 객체로 돌려준다.
 * [Error.reason] 은 상태 바에 그대로 표시할 수 있는 짧은 한국어 사유다.
 */
sealed class CorrectionResult {
    /** 교정 성공. model 은 실제로 응답한 Gemini 모델 이름. */
    data class Success(val text: String, val model: String) : CorrectionResult()

    /** 교정 실패. */
    data class Error(
        val code: String,
        val reason: String,
        val httpStatus: Int = 0,
        val retryable: Boolean = false
    ) : CorrectionResult() {
        companion object {
            const val CODE_NO_KEY = "NO_KEY"
            const val CODE_INPUT = "INPUT"
            const val CODE_NETWORK = "NETWORK"
            const val CODE_TIMEOUT = "TIMEOUT"
            const val CODE_HTTP = "HTTP"
            const val CODE_EMPTY = "EMPTY"
            const val CODE_UNKNOWN = "UNKNOWN"
        }
    }
}

/**
 * 2단계 문맥 교정용 Gemini API 클라이언트 (v1.2).
 *
 * - 모델은 2026-12-25 기준 Gemini API 문서(ai.google.dev/gemini-api/docs/models)에서 확인한
 *   현재 안정(stable) Flash 계열을 순서대로 시도하는 폴백 체인을 쓴다.
 *   주 모델 gemini-3.5-flash-lite (stable · 무료 티어 · 기본 thinking minimal 로 초저지연)
 *   → gemini-3.1-flash-lite → gemini-3.6-flash → gemini-3.8-flash → gemini-2.5-flash-lite
 *   (gemini-2.0-flash 는 deprecated, gemini-2.5-flash 는 2026-10-20 종료·자동 라우팅됨)
 * - 결과는 [CorrectionResult] (Success / Error(code, reason)) 로 돌려줘서
 *   상태 바에 실패 원인을 그대로 표시할 수 있다.
 * - HttpURLConnection 기반(외부 라이브러리 없음). 반드시 백그라운드 스레드에서 호출한다.
 */
class GeminiCorrectionClient {

    fun isConfigured(apiKey: String): Boolean = apiKey.isNotBlank()

    /** 문장을 교정한다. 실패해도 예외를 던지지 않고 [CorrectionResult.Error] 를 돌려준다. */
    fun correctSentence(apiKey: String, sentence: String): CorrectionResult {
        if (apiKey.isBlank()) {
            return CorrectionResult.Error(CorrectionResult.Error.CODE_NO_KEY, "키 없음")
        }
        if (sentence.isBlank()) {
            return CorrectionResult.Error(CorrectionResult.Error.CODE_INPUT, "교정할 문장 없음")
        }
        var lastError: CorrectionResult.Error =
            CorrectionResult.Error(CorrectionResult.Error.CODE_UNKNOWN, "알 수 없는 오류")
        for (model in MODEL_CHAIN) {
            val result = requestWithModel(apiKey, sentence, model)
            if (result is CorrectionResult.Success) return result
            val error = result as CorrectionResult.Error
            lastError = error
            if (!error.retryable) return error
            Log.w(TAG, "Gemini model $model failed (${error.reason}); trying next model")
        }
        return lastError
    }

    /** 설정 화면 [연결 테스트] 용: 실제로 짧은 문장을 교정시켜 키·모델이 살아 있는지 확인한다. */
    fun testConnection(apiKey: String): CorrectionResult = correctSentence(apiKey, TEST_SENTENCE)

    private fun requestWithModel(apiKey: String, sentence: String, model: String): CorrectionResult {
        var conn: HttpURLConnection? = null
        try {
            val url = URL(endpointFor(model))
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
                val detail = readErrorDetail(connection)
                Log.w(TAG, "Gemini HTTP error $code ($model): ${detail.take(200)}")
                return CorrectionResult.Error(
                    code = CorrectionResult.Error.CODE_HTTP,
                    reason = httpErrorReason(code, detail),
                    httpStatus = code,
                    retryable = isRetryableHttp(code, detail)
                )
            }
            val response = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val parsed = parseResponse(response)
            if (parsed.isNullOrEmpty()) {
                return CorrectionResult.Error(
                    code = CorrectionResult.Error.CODE_EMPTY,
                    reason = "빈 응답",
                    httpStatus = code,
                    retryable = true
                )
            }
            return CorrectionResult.Success(parsed, model)
        } catch (e: SocketTimeoutException) {
            Log.w(TAG, "Gemini timeout ($model)")
            return CorrectionResult.Error(CorrectionResult.Error.CODE_TIMEOUT, "시간 초과")
        } catch (e: IOException) {
            // 네트워크 없음, DNS 실패, 연결 거부 등
            Log.w(TAG, "Gemini network error: ${e.javaClass.simpleName}")
            return CorrectionResult.Error(CorrectionResult.Error.CODE_NETWORK, "네트워크 오류")
        } catch (e: Exception) {
            Log.w(TAG, "Gemini request failed: ${e.javaClass.simpleName}")
            return CorrectionResult.Error(
                CorrectionResult.Error.CODE_UNKNOWN,
                "오류(${e.javaClass.simpleName})"
            )
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    /** 오류 응답 본문에서 사람이 읽을 수 있는 첫 부분만 짧게 읽는다(키는 들어 있지 않다). */
    private fun readErrorDetail(connection: HttpURLConnection): String {
        return try {
            connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                val buf = CharArray(512)
                val n = reader.read(buf)
                if (n > 0) String(buf, 0, n) else ""
            } ?: ""
        } catch (_: Exception) {
            ""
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

        // Gemini 3.5 Flash-Lite 이후 세대는 temperature/topP 를 deprecated 로 처리한다(문서상 제거 권장).
        // 결정성은 SYSTEM_PROMPT 규칙으로 잡고, 여기서는 출력 토큰 상한만 보낸다.
        val generationConfig = JSONObject()
        generationConfig.put("maxOutputTokens", MAX_OUTPUT_TOKENS)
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
                // thinking 모델이 섞어 보내는 사고 과정(thought) 파트는 답이 아니므로 건너뛴다.
                if (part.optBoolean("thought", false)) continue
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
        private const val READ_TIMEOUT_MS = 12000
        private const val MAX_OUTPUT_CHARS = 400
        private const val MAX_OUTPUT_TOKENS = 1024
        private const val API_BASE = "https://generativelanguage.googleapis.com/v1beta/models/"

        /** 설정 화면 [연결 테스트] 에서 사용하는 짧은 문장. */
        const val TEST_SENTENCE = "키보드가 정말 안눌레"

        /**
         * 2026-12-25 기준 Gemini API 문서의 Gemini 3 · 2.5 모델 목록에서 고른 폴백 체인.
         * 앞 모델이 404(모델 없음)·429(한도 초과)·5xx 일 때만 다음 모델로 넘어간다.
         */
        val MODEL_CHAIN: List<String> = listOf(
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite",
            "gemini-3.6-flash",
            "gemini-3.8-flash",
            "gemini-2.5-flash-lite"
        )

        fun endpointFor(model: String): String = "$API_BASE$model:generateContent"

        /** HTTP 상태 코드(+오류 본문)를 상태 바에 띄울 짧은 사유로 바꾼다. */
        fun httpErrorReason(code: Int, body: String = ""): String {
            val lower = body.lowercase()
            if (lower.contains("api key not valid") ||
                lower.contains("api_key_invalid") ||
                lower.contains("api key expired")
            ) {
                val shown = if (code == 400 || code == 403) code else 403
                return "오류 $shown(API 키 확인)"
            }
            return when {
                code == 400 -> "오류 400(요청 형식)"
                code == 401 -> "오류 401(API 키 확인)"
                code == 403 -> "오류 403(API 키 확인)"
                code == 404 -> "오류 404(모델 확인)"
                code == 429 -> "오류 429(한도 초과)"
                code in 500..599 -> "서버 오류($code)"
                else -> "오류 $code"
            }
        }

        /** 다음 모델로 폴백해 볼 가치가 있는 오류인지. 400/403 은 키·요청 문제라 재시도하지 않는다. */
        fun isRetryableHttp(code: Int, body: String = ""): Boolean {
            if (code == 400 && httpErrorReason(code, body).contains("API 키")) return false
            if (code == 400) return false
            return code == 404 || code == 429 || code in 500..599
        }

        private const val SYSTEM_PROMPT =
            "당신은 한국어 타이핑 오타 교정기입니다. " +
                "사용자가 입력한 문장에서 오타, 맞춤법, 띄어쓰기만 자연스럽게 고치세요. " +
                "원래 의미와 말투(반말/존댓말), 이모티콘, 신조어, 고유명사는 그대로 유지하세요. " +
                "문장을 새로 쓰거나 내용을 추가하지 마세요. " +
                "설명, 따옴표, 인사말 없이 교정된 문장만 출력하세요. " +
                "고칠 것이 없으면 원문을 그대로 출력하세요."
    }
}
