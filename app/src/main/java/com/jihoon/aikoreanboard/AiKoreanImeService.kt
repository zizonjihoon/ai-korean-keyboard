package com.jihoon.aikoreanboard

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.PopupWindow
import android.widget.TextView
import java.util.ArrayDeque
import java.util.concurrent.Executors

/**
 * 수동 [문장 교정] 2단계 AI 한글 오타 수정 키보드 (InputMethodService).
 *
 * - 입력 중(타자/스페이스/문장부호/엔터)에는 오타 검사·정규식·Gemini 호출·debounce 예약을 전혀 하지 않고
 *   글자 입력만 즉시 처리한다 (setComposingText 로 한글 조합).
 * - 상단 [문장 교정] 버튼을 눌렀을 때만 커서 앞 문장을 교정한다.
 *   1단계 (오프라인, 즉시): OfflineSpellChecker 로 교정해 바로 적용.
 *   2단계 (Gemini): API 키가 있으면 1단계 결과 문장을 gemini-2.0-flash 로 문맥 교정.
 *   API 키가 없거나 실패하면 1단계 결과를 유지한다.
 * - [되돌리기]: 교정 전 원래 문장으로 복구 (1단계+2단계가 연달아 적용돼도 한 번에 복구).
 * - 자음 ㄱ/ㄷ/ㅂ/ㅅ/ㅈ, 모음 ㅐ/ㅔ 를 270ms 이상 길게 누르면 ㄲ/ㄸ/ㅃ/ㅆ/ㅉ, ㅒ/ㅖ 입력
 *   (12ms 진동 + 키 위 미리보기 PopupWindow, 손 떼면 즉시 dismiss, 중복 입력 방지).
 * - 비밀번호/PIN/숫자 입력란에서는 교정과 AI 전송을 하지 않는다.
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

    /** 진행 중인 [문장 교정] 요청 ID. 새 요청/되돌리기/입력 시작 시 증가시켜 오래된 응답을 버린다. */
    private var correctionRequestId = 0L
    private val undoStack = ArrayDeque<UndoEntry>()

    private val koKeys = ArrayList<Pair<TextView, Char>>()
    private val enKeys = ArrayList<Pair<TextView, Char>>()

    // --- 롱프레스(쌍자음) 상태 ---
    private var longPressView: TextView? = null
    private var longPressTriggered = false
    private var longPressCancelled = false
    private var longPressRunnable: Runnable? = null
    private var longPressPreview: PopupWindow? = null

    private var repeatingBackspace = false
    private val backspaceRepeater = object : Runnable {
        override fun run() {
            if (!repeatingBackspace) return
            handleBackspace()
            mainHandler.postDelayed(this, BACKSPACE_REPEAT_MS)
        }
    }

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
            triggerSentenceCorrection()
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

        invalidateCorrectionRequest()
        cancelLongPress()
        dismissLongPressPreview()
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
        // 입력 타입은 뷰가 뜰 때 한 번만 계산해 캐싱한다 (타이핑 중 재계산 없음).
        val inputType = info?.inputType ?: InputType.TYPE_CLASS_TEXT
        val cls = inputType and InputType.TYPE_MASK_CLASS
        isPrivateField = isSensitiveInputType(inputType)
        isNumericField = cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE
        if (keyboardRoot != null) {
            updateStatus(idleStatus())
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        invalidateCorrectionRequest()
        cancelLongPress()
        dismissLongPressPreview()
        repeatingBackspace = false
        mainHandler.removeCallbacks(backspaceRepeater)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        dismissLongPressPreview()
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
            if (tag.startsWith("ko:") && HangulComposer.longPressJamo(tag.substringAfter("ko:")[0]) != null) {
                // 쌍자음 롱프레스 지원 키: 터치 이벤트로 탭/롱프레스를 직접 구분한다.
                root.setOnTouchListener(longPressTouchListener)
            } else {
                root.setOnClickListener { onKeyViewClick(root, tag) }
            }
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

    /** ㄱ/ㄷ/ㅂ/ㅅ/ㅈ, ㅐ/ㅔ 키 전용 터치 처리: 짧은 탭은 일반 자음, 270ms 이상 누르면 쌍자음. */
    private val longPressTouchListener = View.OnTouchListener { v, event ->
        val view = v as? TextView
        val tag = view?.tag?.toString()
        if (view == null || tag == null || !tag.startsWith("ko:")) {
            false
        } else {
            val key = tag.substringAfter("ko:")[0]
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelLongPress()
                    dismissLongPressPreview()
                    longPressTriggered = false
                    longPressCancelled = false
                    longPressView = view
                    view.isPressed = true
                    val runnable = Runnable {
                        if (longPressView === view && !longPressCancelled) {
                            longPressTriggered = true
                            performLongPressInput(view, key)
                        }
                    }
                    longPressRunnable = runnable
                    mainHandler.postDelayed(runnable, LONG_PRESS_MS)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (longPressView === view && !longPressTriggered && !longPressCancelled) {
                        val inside = event.x >= 0 && event.y >= 0 &&
                            event.x <= view.width && event.y <= view.height
                        if (!inside) {
                            // 손가락이 키 밖으로 벗어나면 롱프레스 취소 (손 텐 때 입력 없음)
                            longPressCancelled = true
                            cancelLongPress()
                            view.isPressed = false
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    val triggered = longPressTriggered
                    val cancelled = longPressCancelled
                    cancelLongPress()
                    dismissLongPressPreview()
                    view.isPressed = false
                    clearLongPressState()
                    // 롱프레스로 이미 쌍자음이 들어갔거나 취소된 경우 일반 자음을 중복 입력하지 않는다.
                    if (!triggered && !cancelled) {
                        onKeyViewClick(view, tag)
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    cancelLongPress()
                    dismissLongPressPreview()
                    view.isPressed = false
                    clearLongPressState()
                    true
                }

                else -> false
            }
        }
    }

    private fun cancelLongPress() {
        longPressRunnable?.let { mainHandler.removeCallbacks(it) }
        longPressRunnable = null
    }

    private fun clearLongPressState() {
        longPressView = null
        longPressTriggered = false
        longPressCancelled = false
    }

    private fun performLongPressInput(view: TextView, key: Char) {
        val jamo = HangulComposer.longPressJamo(key) ?: return
        vibrateShort()
        showLongPressPreview(view, jamo)
        val step = composer.inputJamo(jamo)
        applyComposerStep(step)
        if (isShift) {
            isShift = false
            updateKeyLabels()
        }
    }

    // ---------------------------------------------------------------------
    // 롱프레스 피드백 (진동 + 미리보기 팝업)
    // ---------------------------------------------------------------------

    private fun vibrateShort() {
        try {
            val vibrator = getSystemService(Vibrator::class.java) ?: return
            if (!vibrator.hasVibrator()) return
            vibrator.vibrate(
                VibrationEffect.createOneShot(LONG_PRESS_VIBRATE_MS, VibrationEffect.DEFAULT_AMPLITUDE)
            )
        } catch (_: Exception) {
            // 진동 권한/하드웨어가 없어도 입력은 계속 진행한다.
        }
    }

    private fun showLongPressPreview(anchor: TextView, jamo: Char) {
        dismissLongPressPreview()
        try {
            val w = dp(54)
            val h = dp(64)
            val preview = TextView(this).apply {
                text = jamo.toString()
                setTextColor(Color.WHITE)
                textSize = 24f
                gravity = Gravity.CENTER
                includeFontPadding = false
                setBackgroundResource(R.drawable.key_preview_bg)
            }
            val popup = PopupWindow(preview, w, h, false).apply {
                isOutsideTouchable = false
                isTouchable = false
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            }
            val loc = IntArray(2)
            anchor.getLocationOnScreen(loc)
            val x = loc[0] + (anchor.width - w) / 2
            val y = (loc[1] - h - dp(6)).coerceAtLeast(0)
            popup.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
            longPressPreview = popup
        } catch (_: Exception) {
            // 팝업을 띄울 수 없는 환경이어도 키 입력은 정상 동작해야 한다.
        }
    }

    private fun dismissLongPressPreview() {
        try {
            longPressPreview?.dismiss()
        } catch (_: Exception) {
        }
        longPressPreview = null
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    // ---------------------------------------------------------------------
    // 키 동작 (입력 중에는 오직 글자 입력만 — 검사/네트워크/예약 없음)
    // ---------------------------------------------------------------------

    private fun onKeyViewClick(view: TextView, tag: String) {
        when {
            tag.startsWith("ko:") -> {
                val key = tag.substringAfter("ko:")[0]
                val jamo = HangulComposer.mapKeyToJamo(key, isShift) ?: return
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
                commitComposingIfAny()
                currentInputConnection?.commitText(ch.toString(), 1)
                if (isShift) {
                    isShift = false
                    updateKeyLabels()
                }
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
        commitComposingIfAny()
        ic.commitText(" ", 1)
    }

    private fun handlePunct(text: String) {
        if (text.isEmpty()) return
        val ic = currentInputConnection ?: return
        commitComposingIfAny()
        ic.commitText(text, 1)
    }

    private fun handleEnter() {
        val ic = currentInputConnection ?: return
        commitComposingIfAny()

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
        commitComposingIfAny()
        isEnglishMode = !isEnglishMode
        isSymbolMode = false
        isShift = false
        updateKeyboardUi()
        updateStatus(if (isEnglishMode) "영어 모드 · [문장 교정] 수동" else MSG_IDLE_MANUAL)
    }

    // ---------------------------------------------------------------------
    // 수동 [문장 교정]: 1단계 오프라인 → 2단계 Gemini + 되돌리기
    // ---------------------------------------------------------------------

    private fun invalidateCorrectionRequest() {
        correctionRequestId++
    }

    private fun applyReplacement(
        replacedLength: Int,
        replacement: String,
        original: String,
        mergeIntoTopIfCorrectedIs: String? = null
    ) {
        val ic = currentInputConnection ?: return
        ic.beginBatchEdit()
        if (replacedLength > 0) {
            ic.deleteSurroundingText(replacedLength, 0)
        }
        ic.commitText(replacement, 1)
        ic.endBatchEdit()

        val top = undoStack.peek()
        if (mergeIntoTopIfCorrectedIs != null && top != null && top.corrected == mergeIntoTopIfCorrectedIs) {
            // 1단계 교체 뒤 2단계 교체가 이어지면, 되돌리기 한 번으로 원래 문장까지 복구되게 합친다.
            undoStack.pop()
            undoStack.push(UndoEntry(original = top.original, corrected = replacement))
        } else {
            undoStack.push(UndoEntry(original, replacement))
        }
        while (undoStack.size > MAX_UNDO) {
            undoStack.removeLast()
        }
    }

    private fun handleUndo() {
        invalidateCorrectionRequest()
        val entry = undoStack.peek()
        if (entry == null) {
            updateStatus(MSG_UNDO_EMPTY)
            return
        }
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(entry.corrected.length + 20, 0)?.toString() ?: ""
        if (entry.corrected.isEmpty() || !before.endsWith(entry.corrected)) {
            updateStatus(MSG_UNDO_MOVED)
            return
        }
        ic.beginBatchEdit()
        ic.deleteSurroundingText(entry.corrected.length, 0)
        ic.commitText(entry.original, 1)
        ic.endBatchEdit()
        undoStack.pop()
        updateStatus(MSG_UNDO_DONE)
    }

    /**
     * [문장 교정] 버튼을 눌렀을 때만 호출된다.
     * 1단계 오프라인 규칙 교정은 즉시 적용하고, API 키가 있으면 2단계 Gemini 문맥 교정을 이어서 보낸다.
     * API 키 없음/실패 시에는 1단계 결과를 그대로 유지한다.
     */
    private fun triggerSentenceCorrection() {
        if (isPrivateField) {
            updateStatus(MSG_PRIVATE)
            return
        }
        val ic = currentInputConnection ?: return
        if (composer.hasContent()) {
            commitComposingIfAny()
        }

        val before = ic.getTextBeforeCursor(MAX_SENTENCE_WINDOW, 0)?.toString() ?: return
        val slice = extractSentence(before)
        if (slice == null) {
            updateStatus(MSG_NOTHING)
            return
        }
        val originalSentence = slice.full
        val originalTrimmed = slice.trimmed
        val trailing = slice.trailing

        // --- 1단계: 오프라인 규칙 교정 (즉시 적용) ---
        val offlineFixed = corrector.correctSentence(originalTrimmed, allowEnglishToHangul = isEnglishMode)
        var stage1Applied = false
        var sentenceAfterStage1 = originalSentence
        if (offlineFixed != originalTrimmed) {
            sentenceAfterStage1 = offlineFixed + trailing
            applyReplacement(originalSentence.length, sentenceAfterStage1, originalSentence)
            stage1Applied = true
        }

        // --- API 키는 [문장 교정]을 누른 이 시점에만 읽는다 ---
        val apiKey = prefs.getApiKey()
        if (apiKey.isBlank()) {
            updateStatus(if (stage1Applied) MSG_OFFLINE_NO_KEY else MSG_OFFLINE_NO_KEY_UNCHANGED)
            return
        }

        // --- 2단계: Gemini 문맥 교정 ---
        val requestId = ++correctionRequestId
        updateStatus(if (stage1Applied) MSG_STAGE2_AFTER_STAGE1 else MSG_STAGE2_ANALYZING)
        val sentenceForAi = sentenceAfterStage1
        val trimmedForAi = offlineFixed

        executor.execute {
            val result = gemini.correctSentence(apiKey, trimmedForAi)
            mainHandler.post {
                if (requestId != correctionRequestId) return@post
                if (isPrivateField) return@post
                val conn = currentInputConnection ?: return@post
                // 경쟁 상태 방지: 요청 시점의 커서 앞 문장이 그대로일 때만 치환한다.
                val currentBefore =
                    conn.getTextBeforeCursor(sentenceForAi.length + 40, 0)?.toString() ?: ""
                if (!currentBefore.endsWith(sentenceForAi)) {
                    updateStatus(MSG_INPUT_CHANGED)
                    return@post
                }
                if (result == null) {
                    // 네트워크/HTTP 오류 -> 1단계 오프라인 교정 결과 유지
                    updateStatus(if (stage1Applied) MSG_STAGE2_FAIL_APPLIED else MSG_STAGE2_FAIL_KEPT)
                    return@post
                }
                val cleaned = result.trim()
                if (cleaned.isEmpty() || cleaned == trimmedForAi) {
                    updateStatus(MSG_AI_DONE_UNCHANGED)
                    return@post
                }
                val newFull = cleaned + trailing
                applyReplacement(
                    sentenceForAi.length,
                    newFull,
                    originalSentence,
                    mergeIntoTopIfCorrectedIs = if (stage1Applied) sentenceForAi else null
                )
                updateStatus(MSG_AI_DONE)
            }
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
        else -> MSG_IDLE_MANUAL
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
        private const val MAX_SENTENCE_WINDOW = 400
        private const val MAX_SENTENCE_LENGTH = 240
        private const val MAX_UNDO = 30
        private const val BACKSPACE_LONG_PRESS_MS = 320L
        private const val BACKSPACE_REPEAT_MS = 55L
        private const val LONG_PRESS_MS = 270L
        private const val LONG_PRESS_VIBRATE_MS = 12L

        private const val MSG_IDLE_MANUAL = "수동 모드 · [문장 교정]을 누르세요"
        private const val MSG_PRIVATE = "🔒 보안 입력란: 문장 교정·AI 전송 꺼짐"
        private const val MSG_NOTHING = "교정할 문장이 없어요"
        private const val MSG_STAGE2_ANALYZING = "2단계 문맥 분석 중..."
        private const val MSG_STAGE2_AFTER_STAGE1 = "1단계 교정 적용 / 2단계 문맥 분석 중..."
        private const val MSG_AI_DONE = "AI 문맥 교정 완료"
        private const val MSG_AI_DONE_UNCHANGED = "AI 문맥 교정 완료 (수정할 내용 없음)"
        private const val MSG_OFFLINE_NO_KEY = "오프라인 교정 완료 (API 키 없음)"
        private const val MSG_OFFLINE_NO_KEY_UNCHANGED = "오프라인 교정 완료 (수정할 내용 없음 · API 키 없음)"
        private const val MSG_STAGE2_FAIL_APPLIED = "2단계 실패 → 1단계 오프라인 교정 적용"
        private const val MSG_STAGE2_FAIL_KEPT = "2단계 실패 → 1단계 오프라인 교정 유지"
        private const val MSG_INPUT_CHANGED = "입력이 바뀌어 교정을 건너뜀"
        private const val MSG_UNDO_EMPTY = "되돌릴 내용이 없어요"
        private const val MSG_UNDO_MOVED = "되돌리기 불가: 커서 위치가 바뀌었어요"
        private const val MSG_UNDO_DONE = "되돌리기 완료 (교정 전 문장 복구)"
    }
}
