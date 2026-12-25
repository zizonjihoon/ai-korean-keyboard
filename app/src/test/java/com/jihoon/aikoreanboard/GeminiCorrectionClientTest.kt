package com.jihoon.aikoreanboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiCorrectionClientTest {

    @Test
    fun modelChain_startsWithCurrentStableFlashLite() {
        val chain = GeminiCorrectionClient.MODEL_CHAIN
        assertEquals("gemini-3.5-flash-lite", chain.first())
        assertTrue(chain.contains("gemini-3.1-flash-lite"))
        assertTrue(chain.contains("gemini-3.6-flash"))
        assertTrue(chain.contains("gemini-3.8-flash"))
        // v1.1 에서 404/종료로 실패하던 구형 모델은 더 이상 쓰지 않는다.
        assertFalse(chain.contains("gemini-2.0-flash"))
        assertFalse(chain.contains("gemini-2.5-flash"))
        // 중복 없이 5개
        assertEquals(chain.size, chain.toSet().size)
    }

    @Test
    fun endpointFor_buildsV1betaGenerateContentUrl() {
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent",
            GeminiCorrectionClient.endpointFor("gemini-3.5-flash-lite")
        )
    }

    @Test
    fun httpErrorReason_mapsStatusCodesToShortKoreanReasons() {
        assertEquals("오류 400(요청 형식)", GeminiCorrectionClient.httpErrorReason(400))
        assertEquals("오류 401(API 키 확인)", GeminiCorrectionClient.httpErrorReason(401))
        assertEquals("오류 403(API 키 확인)", GeminiCorrectionClient.httpErrorReason(403))
        assertEquals("오류 404(모델 확인)", GeminiCorrectionClient.httpErrorReason(404))
        assertEquals("오류 429(한도 초과)", GeminiCorrectionClient.httpErrorReason(429))
        assertEquals("서버 오류(503)", GeminiCorrectionClient.httpErrorReason(503))
        assertEquals("오류 418", GeminiCorrectionClient.httpErrorReason(418))
    }

    @Test
    fun httpErrorReason_detectsInvalidApiKeyMessageIn400Body() {
        val body =
            "{\"error\":{\"code\":400,\"message\":\"API key not valid. Please pass a valid API key.\",\"status\":\"INVALID_ARGUMENT\"}}"
        assertEquals("오류 400(API 키 확인)", GeminiCorrectionClient.httpErrorReason(400, body))
        // 본문에 키가 담기지 않아도 상태 코드만으로 판별
        assertEquals("오류 403(API 키 확인)", GeminiCorrectionClient.httpErrorReason(403, ""))
    }

    @Test
    fun retryableHttp_onlyForModelMissingQuotaAndServerErrors() {
        assertTrue(GeminiCorrectionClient.isRetryableHttp(404))
        assertTrue(GeminiCorrectionClient.isRetryableHttp(429))
        assertTrue(GeminiCorrectionClient.isRetryableHttp(500))
        assertTrue(GeminiCorrectionClient.isRetryableHttp(503))
        assertFalse(GeminiCorrectionClient.isRetryableHttp(400))
        assertFalse(GeminiCorrectionClient.isRetryableHttp(403))
        // 400 이라도 잘못된 API 키 안내면 폴백해도 소용없다.
        val badKeyBody = "{\"error\":{\"message\":\"API key not valid. Please pass a valid API key.\"}}"
        assertFalse(GeminiCorrectionClient.isRetryableHttp(400, badKeyBody))
    }

    @Test
    fun blankApiKey_returnsNoKeyErrorWithoutNetworkCall() {
        val result = GeminiCorrectionClient().correctSentence("", "안녕하세요")
        assertTrue(result is CorrectionResult.Error)
        val error = result as CorrectionResult.Error
        assertEquals("NO_KEY", error.code)
        assertEquals("키 없음", error.reason)
    }

    @Test
    fun blankSentence_returnsInputError() {
        val result = GeminiCorrectionClient().correctSentence("AIza-test", "   ")
        assertTrue(result is CorrectionResult.Error)
        assertEquals("INPUT", (result as CorrectionResult.Error).code)
    }

    @Test
    fun testConnection_withBlankKey_reportsNoKey() {
        val result = GeminiCorrectionClient().testConnection("")
        assertTrue(result is CorrectionResult.Error)
        assertEquals("키 없음", (result as CorrectionResult.Error).reason)
    }
}
