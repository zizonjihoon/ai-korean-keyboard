package com.jihoon.aikoreanboard

import android.content.Intent
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import java.util.ArrayDeque
import java.util.concurrent.Executors

/**
 * 실시간 2단계 AI 한글 오타 수정 키보드 (InputMethodService).
 *
 * 1단계 (오프라인, 즉시): 스페이스/문장부호/엔터 시 단어·구문 오타를 OfflineSpellChecker 로 교정.
 * 2단계 (Gemini, 600ms debounce): 문장이 길어지거나 마침표/스페이스 후 멈추면 커서 앞 문장을
 *         gemini-2.0-flash 로 재교정. API 키 없음/오류 시 1단계 오프라인 규칙 교정으로 자동 폴백.
 *
 * - 입력 중에는 대기 중인 debounce 를 취소하고, 진행 중이던 요청 ID를 무효화한다.
 * - 응답이 왔을 때 '요청 시점의 커서 앞 문장'이 그대로일 때만 치환한다 (경쟁 상태 방지).
 * - 비밀번호/PIN/숫자 입력란에서는 교정과 AI 전송을 자동 중지한다.
 */
class AiKoreanImeService : InputMethodService() {

    private data class UndoEntry(val original: String, val corrected: String)

    private data class SentenceSlice(val full: String, val trimmed: String, val trailing: String)

    private lateinit var prefs: KeyboardPrefs
    private lateinit var corrector: OfflineSpellChecker
    private val gemini = GeminiCorrectionClient()
    private val composer = HangulComposer()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private var keyboardRoot: View? = null
    private var statusText: TextView? = null
    private var panelHangul: View? = null
    private var panelEnglish: View? = null
    private var panelSymbols: View? = null

    private var isEnglishMode = false
    private var isSymbolMode = false
    private var isShift = false
    private var isPrivateField = false
    private var isNumericField = false

    private var latestRequestId = 0L
    private val undoStack = ArrayDeque<UndoEntry>()

    private val koKeys = ArrayList<Pair<TextView, Char>>()
    private val enKeys = ArrayList<Pair<TextView, Char>>()

    private var repeatingBackspace = false
    private val backspaceRepeater = object : Runnable {
        override fun run() {
            if (!repeatingBackspace) return
            handleBackspace()
            mainHandler.postDelayed(this, BACKSPACE_REPEAT_MS)
        }
    }

    private val aiRunnable = Runnable { triggerSentenceCorrection(auto = true) }

    // ---------------------------------------------------------------------
    // 생명주기
    // ---------------------------------------------------------------------

    override fun onCreate() {
        super.onCreate()
        prefs = KeyboardPrefs(this)
        corrector = OfflineSpellChecker { prefs.getMyWords() }
    }

    override fun onCreateInputView(): View {
        val view = layoutInflater.inflate(R.layout.keyboard_view, null)
        keyboardRoot = view
        statusText = view.findViewById<TextView>(R.id.tvStatus)
        panelHangul = view.findViewById<View>(R.id.panelHangul)
        panelEnglish = view.findViewById<View>(R.id.panelEnglish)
        panelSymbols = view.findViewById<View>(R.id.panelSymbols)

        view.findViewById<View>(R.id.btnUndo).setOnClickListener { handleUndo() }
        view.findViewById<View>(R.id.btnFix).setOnClickListener {
            triggerSentenceCorrection(auto = false)
        }
        view.findViewById<View>(R.id.btnSettings).setOnClickListener { openSettings() }

        koKeys.clear()
        enKeys.clear()
        bindKeys(panelHangul)
        bindKeys(panelEnglish)
        bindKeys(panelSymbols)

        updateKeyboardUi()
        updateStatus(idleStatus())
        return view
    }

    override fun onStartInput(editorInfo: EditorInfo?, restarting: Boolean) {
        super.onStartInput(editorInfo, restarting)
        val inputType = editorInfo?.inputType ?: InputType.TYPE_CLASS_TEXT
        val cls = inputType and InputType.TYPE_MASK_CLASS
        isPrivateField = isSensitiveInputType(inputType)
        isNumericField = cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE
        isEnglishMode = false
        isShift = false
        isSymbolMode = isNumericField // 숫자 입력란이면 숫자/기호 패널로 시작

        cancelPendingAi()
        repeatingBackspace = false
        mainHandler.removeCallbacks(backspaceRepeater)
        composer.reset()
        undoStack.clear()

        if (keyboardRoot != null) {
            updateKeyboardUi()
            updateStatus(idleStatus())
        }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val inputType = info?.inputType ?: InputType.TYPE_CLASS_TEXT
        isPrivateField = isSensitiveInputType(inputType)
        if (keyboardRoot != null) {
            updateStatus(idleStatus())
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        cancelPendingAi()
        repeatingBackspace = false
        mainHandler.removeCallbacks(backspaceRepeater)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
        super.onDestroy()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    // ---------------------------------------------------------------------
    // 키 연결
    // ---------------------------------------------------------------------

    private fun bindKeys(root: View?) {
        if (root == null) return
        if (root is TextView && root.tag is String && root.isClickable) {
            val tag = root.tag.toString()
            if (tag.startsWith("ko:")) {
                val key = tag.substringAfter("ko:")[0]
                koKeys.add(root to key)
            } else if (tag.startsWith("en:")) {
                val key = tag.substringAfter("en:")[0]
                enKeys.add(root to key)
            }
            root.setOnClickListener { onKeyViewClick(root, tag) }
            if (tag == "backspace") {
                root.setOnLongClickListener {
                    handleBackspace()
                    repeatingBackspace = true
                    mainHandler.postDelayed(backspaceRepeater, BACKSPACE_LONG_PRESS_MS)
                    true
                }
                root.setOnTouchListener { v, event ->
                    if (event.action == MotionEvent.ACTION_UP || event.action == MotionEvent.ACTION_CANCEL) {
                        repeatingBackspace = false
                        mainHandler.removeCallbacks(backspaceRepeater)
                        v.isPressed = false
                    }
                    false
                }
            }
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                bindKeys(root.getChildAt(i))
            }
        }
    }

    private fun onKeyViewClick(view: TextView, tag: String) {
        when {
            tag.startsWith("ko:") -> {
                val key = tag.substringAfter("ko:")[0]
                val jamo = HangulComposer.mapKeyToJamo(key, isShift) ?: return
                cancelPendingAi()
                val step = composer.inputJamo(jamo)
                applyComposerStep(step)
                if (isShift) {
                    isShift = false
                    updateKeyLabels()
                }
            }

            tag.startsWith("en:") -> {
                val key = tag.substringAfter("en:")[0]
                val ch = if (isShift) key.uppercaseChar() else key.lowercaseChar()
                cancelPendingAi()
                commitComposingIfAny()
                currentInputConnection?.commitText(ch.toString(), 1)
                if (isShift) {
                    isShift = false
                    updateKeyLabels()
                }
                scheduleAiCheck()
            }

            tag == "shift" -> {
                isShift = !isShift
                updateKeyLabels()
            }

            tag == "backspace" -> handleBackspace()

            tag == "space" -> handleSpace()

            tag == "enter" -> handleEnter()

            tag == "lang" -> toggleLanguage()

            tag == "mode_num" -> {
                commitComposingIfAny()
                isSymbolMode = true
                updateKeyboardUi()
            }

            tag == "mode_back" -> {
                isSymbolMode = false
                updateKeyboardUi()
            }

            tag == "punct" || tag == "sym" -> handlePunct(view.text.toString())
        }
    }

    // ---------------------------------------------------------------------
    // 조합/입력 동작
    // ---------------------------------------------------------------------

    private fun applyComposerStep(step: HangulComposer.Step) {
        val ic = currentInputConnection ?: return
        if (step.committed.isNotEmpty()) {
            ic.commitText(step.committed, 1)
        }
        ic.setComposingText(step.composing, 1)
    }

    private fun commitComposingIfAny() {
        if (!isEnglishMode && composer.hasContent()) {
            currentInputConnection?.commitText(composer.currentText(), 1)
            composer.reset()
        }
    }

    private fun handleSpace() {
        val ic = currentInputConnection ?: return
        cancelPendingAi()
        commitComposingIfAny()
        val corrected = performOfflineWordCorrection(allowEnglish = isEnglishMode)
        ic.commitText(" ", 1)
        if (!corrected && !isPrivateField && prefs.isAutoCorrectEnabled()) {
            updateStatus(MSG_IDLE_WORD)
        }
        scheduleAiCheck()
    }

    private fun handlePunct(text: String) {
        if (text.isEmpty()) return
        val ic = currentInputConnection ?: return
        cancelPendingAi()
        commitComposingIfAny()
        performOfflineWordCorrection(allowEnglish = isEnglishMode)
        ic.commitText(text, 1)
        scheduleAiCheck()
    }

    private fun handleEnter() {
        val ic = currentInputConnection ?: return
        cancelPendingAi()
        commitComposingIfAny()
        performOfflineWordCorrection(allowEnglish = isEnglishMode)

        val info = currentInputEditorInfo
        val imeOptions = info?.imeOptions ?: 0
        val action = imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnterAction = (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        val hasAction = action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED
        if (hasAction && !noEnterAction) {
            ic.performEditorAction(action)
        } else {
            ic.commitText("\n", 1)
        }
    }

    private fun handleBackspace() {
        val ic = currentInputConnection ?: return
        cancelPendingAi()
        if (composer.hasContent()) {
            // 한글 조합 중이면 자모 단위로 삭제
            val step = composer.backspace()
            if (step != null) {
                ic.setComposingText(step.composing, 1)
                return
            }
        }
        // 조합 중이 아니면 글자(코드 포인트) 단위 삭제
        ic.deleteSurroundingTextInCodePoints(1, 0)
    }

    private fun toggleLanguage() {
        cancelPendingAi()
        commitComposingIfAny()
        isEnglishMode = !isEnglishMode
        isSymbolMode = false
        isShift = false
        updateKeyboardUi()
        updateStatus(if (isEnglishMode) "영어 모드" else "한글 모드")
    }

    // ---------------------------------------------------------------------
    // 1단계 오프라인 단어 교정 + 되돌리기
    // ---------------------------------------------------------------------

    private fun performOfflineWordCorrection(allowEnglish: Boolean): Boolean {
        if (isPrivateField) return false
        if (!prefs.isAutoCorrectEnabled()) return false
        val ic = currentInputConnection ?: return false
        val before = ic.getTextBeforeCursor(TEXT_WINDOW, 0)?.toString() ?: return false
        if (before.isEmpty()) return false
        val correction = corrector.findTrailingCorrection(before, allowEnglish) ?: return false
        if (correction.original == correction.replacement) return false
        applyReplacement(correction.replacedLength, correction.replacement, correction.original)
        updateStatus("1단계: 단어 교정 완료 (${correction.original} → ${correction.replacement})")
        return true
    }

    private fun applyReplacement(replacedLength: Int, replacement: String, original: String) {
        val ic = currentInputConnection ?: return
        ic.beginBatchEdit()
        if (replacedLength > 0) {
            ic.deleteSurroundingText(replacedLength, 0)
        }
        ic.commitText(replacement, 1)
        ic.endBatchEdit()
        undoStack.push(UndoEntry(original, replacement))
        while (undoStack.size > MAX_UNDO) {
            undoStack.removeLast()
        }
    }

    private fun handleUndo() {
        cancelPendingAi()
        val entry = undoStack.peek()
        if (entry == null) {
            updateStatus("되돌릴 내용이 없어요")
            return
        }
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(entry.corrected.length + 20, 0)?.toString() ?: ""
        if (entry.corrected.isEmpty() || !before.endsWith(entry.corrected)) {
            updateStatus("되돌리기 불가: 커서 위치가 바뀌었어요")
            return
        }
        ic.beginBatchEdit()
        ic.deleteSurroundingText(entry.corrected.length, 0)
        ic.commitText(entry.original, 1)
        ic.endBatchEdit()
        undoStack.pop()
        updateStatus("되돌리기 완료 (직전 수정 취소)")
    }

    // ---------------------------------------------------------------------
    // 2단계 Gemini 문맥 교정 오케스트레이션
    // ---------------------------------------------------------------------

    private fun cancelPendingAi() {
        mainHandler.removeCallbacks(aiRunnable)
        latestRequestId++
    }

    private fun scheduleAiCheck() {
        mainHandler.removeCallbacks(aiRunnable)
        if (isPrivateField) return
        if (!prefs.isAutoCorrectEnabled()) return
        mainHandler.postDelayed(aiRunnable, AI_DEBOUNCE_MS)
    }

    private fun triggerSentenceCorrection(auto: Boolean) {
        mainHandler.removeCallbacks(aiRunnable)
        if (isPrivateField) {
            if (!auto) updateStatus(MSG_PRIVATE)
            return
        }
        val ic = currentInputConnection ?: return
        if (auto && !prefs.isAutoCorrectEnabled()) return

        // 자동 트리거는 조합 중이 아닐 때(스페이스/문장부호 직후)만 동작한다.
        // 수동 [문장 교정] 은 조합 중인 글자를 먼저 확정한다.
        if (composer.hasContent()) {
            if (auto) return
            commitComposingIfAny()
        }

        val before = ic.getTextBeforeCursor(MAX_SENTENCE_WINDOW, 0)?.toString() ?: return
        val slice = extractSentence(before)
        if (slice == null) {
            if (!auto) updateStatus("2단계: 교정할 문장이 없어요")
            return
        }
        val originalTrimmed = slice.trimmed
        val sentenceFull = slice.full
        val trailing = slice.trailing

        if (auto) {
            if (originalTrimmed.length < AUTO_MIN_LENGTH) return
            if (!containsHangul(originalTrimmed)) return
        } else if (originalTrimmed.isEmpty()) {
            updateStatus("2단계: 교정할 문장이 없어요")
            return
        }

        val apiKey = prefs.getApiKey()
        if (apiKey.isBlank()) {
            // API 키가 없으면 1단계 오프라인 규칙 교정으로 폴백
            applyOfflineSentenceFallback(sentenceFull, originalTrimmed, trailing, apiMissing = true)
            return
        }

        val myId = ++latestRequestId
        updateStatus(MSG_STAGE2_ANALYZING)
        executor.execute {
            val result = gemini.correctSentence(apiKey, originalTrimmed)
            mainHandler.post {
                // 입력이 이어져 요청이 무효화되었거나 민감 입력란으로 바뀌면 버린다.
                if (myId != latestRequestId) return@post
                if (isPrivateField) return@post
                val conn = currentInputConnection ?: return@post
                // 경쟁 상태 방지: 요청 시점의 커서 앞 문장이 그대로일 때만 치환한다.
                val currentBefore =
                    conn.getTextBeforeCursor(sentenceFull.length + 40, 0)?.toString() ?: ""
                if (!currentBefore.endsWith(sentenceFull)) {
                    updateStatus("2단계: 입력이 바뀌어 교정을 건너뜀")
                    return@post
                }
                if (result == null) {
                    // 네트워크/HTTP 오류 -> 1단계 오프라인 규칙 교정으로 자동 폴백
                    applyOfflineSentenceFallback(
                        sentenceFull, originalTrimmed, trailing, apiMissing = false
                    )
                    return@post
                }
                val cleaned = result.trim()
                if (cleaned.isEmpty() || cleaned == originalTrimmed) {
                    updateStatus("2단계: AI 교정 완료 (수정할 내용 없음)")
                    return@post
                }
                val newFull = cleaned + trailing
                applyReplacement(sentenceFull.length, newFull, sentenceFull)
                updateStatus(MSG_STAGE2_DONE)
            }
        }
    }

    private fun applyOfflineSentenceFallback(
        sentenceFull: String,
        originalTrimmed: String,
        trailing: String,
        apiMissing: Boolean
    ) {
        val offlineFixed = corrector.correctSentence(originalTrimmed)
        if (offlineFixed != originalTrimmed) {
            val newFull = offlineFixed + trailing
            applyReplacement(sentenceFull.length, newFull, sentenceFull)
            updateStatus(
                if (apiMissing) "1단계: 오프라인 규칙 교정 완료 (API 키 없음)"
                else "2단계 실패 → 1단계 오프라인 교정 적용"
            )
        } else {
            updateStatus(
                if (apiMissing) "1단계: 오프라인 교정 유지 (Gemini API 키 없음)"
                else "2단계 실패 → 1단계 오프라인 교정 유지"
            )
        }
    }

    /** 커서 앞 텍스트에서 마지막 문장 구간을 잘라낸다. */
    private fun extractSentence(before: String): SentenceSlice? {
        if (before.isEmpty()) return null
        var start = 0
        for (i in before.length - 1 downTo 0) {
            val c = before[i]
            if (c == '.' || c == '!' || c == '?' || c == '\n' || c == '。' || c == '…') {
                start = i + 1
                break
            }
        }
        var full = before.substring(start)
        if (full.length > MAX_SENTENCE_LENGTH) {
            full = full.substring(full.length - MAX_SENTENCE_LENGTH)
        }
        val leading = full.trimStart()
        if (leading.isEmpty()) return null
        var trimmedLen = leading.length
        while (trimmedLen > 0 && leading[trimmedLen - 1].isWhitespace()) trimmedLen--
        if (trimmedLen == 0) return null
        val trimmed = leading.substring(0, trimmedLen)
        val trailing = leading.substring(trimmedLen)
        return SentenceSlice(leading, trimmed, trailing)
    }

    private fun containsHangul(text: String): Boolean =
        text.any { it.code in 0xAC00..0xD7A3 || it.code in 0x3131..0x3163 }

    // ---------------------------------------------------------------------
    // UI
    // ---------------------------------------------------------------------

    private fun updateKeyboardUi() {
        panelHangul?.visibility = if (!isSymbolMode && !isEnglishMode) View.VISIBLE else View.GONE
        panelEnglish?.visibility = if (!isSymbolMode && isEnglishMode) View.VISIBLE else View.GONE
        panelSymbols?.visibility = if (isSymbolMode) View.VISIBLE else View.GONE
        updateKeyLabels()
    }

    private fun updateKeyLabels() {
        for ((view, key) in koKeys) {
            val jamo = HangulComposer.mapKeyToJamo(key, isShift)
            if (jamo != null) view.text = jamo.toString()
        }
        for ((view, key) in enKeys) {
            view.text = (if (isShift) key.uppercaseChar() else key.lowercaseChar()).toString()
        }
    }

    private fun updateStatus(message: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            statusText?.text = message
        } else {
            mainHandler.post { statusText?.text = message }
        }
    }

    private fun idleStatus(): String = when {
        isPrivateField -> MSG_PRIVATE
        !prefs.isAutoCorrectEnabled() -> "자동 교정 꺼짐 (설정에서 켤 수 있어요)"
        prefs.hasApiKey() -> "1단계 준비됨 · 2단계 Gemini 준비됨"
        else -> "1단계 준비됨 · 단어 단위 오프라인 교정"
    }

    private fun isSensitiveInputType(inputType: Int): Boolean {
        val cls = inputType and InputType.TYPE_MASK_CLASS
        if (cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE) return true
        if (cls == InputType.TYPE_CLASS_TEXT) {
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            if (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            ) {
                return true
            }
        }
        return false
    }

    private fun openSettings() {
        try {
            val intent = Intent(this, SettingsActivity::class.java)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val AI_DEBOUNCE_MS = 600L
        private const val AUTO_MIN_LENGTH = 6
        private const val MAX_SENTENCE_WINDOW = 400
        private const val MAX_SENTENCE_LENGTH = 240
        private const val TEXT_WINDOW = 300
        private const val MAX_UNDO = 30
        private const val BACKSPACE_LONG_PRESS_MS = 320L
        private const val BACKSPACE_REPEAT_MS = 55L

        private const val MSG_PRIVATE = "🔒 보안 입력란: 자동 교정·AI 전송 중지"
        private const val MSG_IDLE_WORD = "1단계: 오타 없음"
        private const val MSG_STAGE2_ANALYZING = "2단계: 문맥 분석 중..."
        private const val MSG_STAGE2_DONE = "2단계: AI 교정 완료"
    }
}
