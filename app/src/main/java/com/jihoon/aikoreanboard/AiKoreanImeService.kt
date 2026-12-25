package com.jihoon.aikoreanboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import java.util.ArrayDeque
import java.util.concurrent.Executors

/**
 * 수동 [문장 교정] 2단계 AI 한글 오타 수정 키보드 (InputMethodService) · v1.3.
 *
 * v1.3 핵심 변경 (삼성 키보드식 배열·비율·숫자 키패드)
 * 0) 삼성 One UI 라이트 키보드 톤
 *    - 한글·영문·기호 패널 맨 위에 상단 숫자줄(1 2 3 4 5 6 7 8 9 0 · 40dp), 문자행 50dp.
 *    - 하단 행 [!#1] / [한/영] / [,] / [스페이스] / [.] / [엔터], Shift·백스페이스 1.5 비율.
 *    - 비밀번호·이메일 입력란은 영문 QWERTY + 상단 숫자줄로 열고, [!#1] 기호 첫 줄에
 *      비밀번호용 특수문자(! @ # $ % ^ & * ( ) - _ = +)를 1탭으로 배치. 교정/AI 는 기존대로 비활성화.
 *    - 숫자·전화번호·PIN 입력란은 3×4 숫자 키패드(panel_numpad.xml)를 자동으로 띄운다.
 *
 * v1.2 핵심 변경 (유지)
 * 1) 키 입력 민감도/씹힘
 *    - 키 배경 여백은 drawable inset 으로만 주고, View 터치 영역은 키가 빈틈없이 맞닿는다(데드존 제거).
 *    - 일반 키(자모/모음/영문/숫자/기호/스페이스/엔터/시프트/한영/123)는 ACTION_DOWN 즉시 입력 + pressed + 가벼운 햅틱.
 *    - 롱프레스 7키(ㄱㄷㅂㅅㅈㅐㅔ)는 slop 40dp 안에서는 절대 취소하지 않고, 270ms 이상이면 쌍자음(12ms 진동 + 팝업),
 *      그 전에 떼면(ACTION_UP) 무조건 일반 자음을 입력한다(중복 입력 차단 유지).
 * 2) 지우기(Backspace)
 *    - ACTION_DOWN 즉시 1회 삭제, 360ms 이상 누르면 50ms 간격 연속 삭제(UP/CANCEL 에서 즉시 정지).
 * 3) 클립보드(📋)
 *    - 상단 [📋] → 키보드 영역에 클립보드 패널 토글(현재 클립보드 + 최근 복사 최대 20개, 항목 탭 → 커서에 붙여넣기, 비우기, 닫기).
 * 4) 문장 교정 2단계 실패 원인 표시
 *    - GeminiCorrectionClient 가 CorrectionResult(Success/Error) 를 돌려주고, 상태 바에
 *      "오류 404(모델 확인) → 오프라인 교정" 처럼 사유를 그대로 표시한다(2줄까지 보이며 말줄임으로 원인이 가려지지 않음).
 *
 * - 입력 중(타자/스페이스/문장부호/엔터)에는 오타 검사·정규식·Gemini 호출·debounce 예약을 전혀 하지 않고
 *   글자 입력만 즉시 처리한다 (setComposingText 로 한글 조합).
 * - [문장 교정]을 눌렀을 때만 커서 앞 문장을 교정한다(1단계 오프라인 → 2단계 Gemini).
 * - [되돌리기]: 교정 전 원래 문장으로 복구 (1단계+2단계가 연달아 적용돼도 한 번에 복구).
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
    private var panelNumpad: View? = null
    private var npAuxKey: TextView? = null
    private var npEnterKey: TextView? = null

    // --- 클립보드 ---
    private var clipboardManager: ClipboardManager? = null
    private var clipboardPanel: View? = null
    private var clipboardTitle: TextView? = null
    private var clipboardListContainer: LinearLayout? = null
    private var suppressClipboardCapture = false
    private val clipboardListener =
        ClipboardManager.OnPrimaryClipChangedListener { onSystemClipboardChanged() }

    private var isEnglishMode = false
    private var isSymbolMode = false
    private var isShift = false
    private var isPrivateField = false
    private var isNumericField = false
    private var isPhoneField = false
    private var isPasswordField = false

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

    // --- 백스페이스 연속 삭제 상태 ---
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

        // 서비스가 살아 있는 동안 복사된 내용을 히스토리로 모은다(기본 IME 는 클립보드 읽기 허용).
        try {
            clipboardManager = getSystemService(ClipboardManager::class.java)
            clipboardManager?.addPrimaryClipChangedListener(clipboardListener)
        } catch (_: Exception) {
            clipboardManager = null
        }
    }

    override fun onCreateInputView(): View {
        val view = layoutInflater.inflate(R.layout.keyboard_view, null)
        keyboardRoot = view
        statusText = view.findViewById<TextView>(R.id.tvStatus)
        panelHangul = view.findViewById<View>(R.id.panelHangul)
        panelEnglish = view.findViewById<View>(R.id.panelEnglish)
        panelSymbols = view.findViewById<View>(R.id.panelSymbols)
        panelNumpad = view.findViewById<View>(R.id.panelNumpad)
        npAuxKey = view.findViewById<TextView>(R.id.np_aux)
        npEnterKey = view.findViewById<TextView>(R.id.np_enter)

        clipboardPanel = view.findViewById<View>(R.id.clipboardPanel)
        clipboardTitle = view.findViewById<TextView>(R.id.tvClipboardTitle)
        clipboardListContainer = view.findViewById<LinearLayout>(R.id.clipboardList)

        // 상태 바 버튼은 손을 뗄 때(ACTION_UP) 확실히 동작하도록 직접 터치를 처리한다.
        attachStatusButton(view.findViewById<TextView>(R.id.btnUndo), "undo")
        attachStatusButton(view.findViewById<TextView>(R.id.btnFix), "fix")
        attachStatusButton(view.findViewById<TextView>(R.id.btnClip), "clip")
        attachStatusButton(view.findViewById<TextView>(R.id.btnSettings), "settings")

        view.findViewById<View>(R.id.btnClipClear).setOnClickListener { clearClipboard() }
        view.findViewById<View>(R.id.btnClipClose).setOnClickListener { hideClipboardPanel() }

        koKeys.clear()
        enKeys.clear()
        bindKeys(panelHangul)
        bindKeys(panelEnglish)
        bindKeys(panelSymbols)
        bindKeys(panelNumpad)

        updateKeyboardUi()
        updateStatus(idleStatus())
        return view
    }

    override fun onStartInput(editorInfo: EditorInfo?, restarting: Boolean) {
        super.onStartInput(editorInfo, restarting)
        val inputType = editorInfo?.inputType ?: InputType.TYPE_CLASS_TEXT
        isPhoneField = FieldKindPolicy.isPhone(inputType)
        isNumericField = FieldKindPolicy.isNumeric(inputType)
        isPasswordField = FieldKindPolicy.isPasswordOrEmail(inputType)
        isPrivateField = isSensitiveInputType(inputType)
        isEnglishMode = isPasswordField // 비밀번호·이메일은 영문 QWERTY + 상단 숫자줄로 시작
        isShift = false
        isSymbolMode = false // 숫자·전화번호·PIN 입력란은 panel_numpad 를 자동으로 띄운다

        invalidateCorrectionRequest()
        cancelLongPress()
        dismissLongPressPreview()
        stopBackspaceRepeat()
        composer.reset()
        undoStack.clear()

        if (clipboardPanel?.visibility == View.VISIBLE) {
            clipboardPanel?.visibility = View.GONE
        }

        if (keyboardRoot != null) {
            updateNumpadLabels(editorInfo)
            updateKeyboardUi()
            updateStatus(idleStatus())
        }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        // 입력 타입은 뷰가 뜰 때 한 번만 계산해 캐싱한다 (타이핑 중 재계산 없음).
        val inputType = info?.inputType ?: InputType.TYPE_CLASS_TEXT
        isPhoneField = FieldKindPolicy.isPhone(inputType)
        isNumericField = FieldKindPolicy.isNumeric(inputType)
        isPasswordField = FieldKindPolicy.isPasswordOrEmail(inputType)
        isPrivateField = isSensitiveInputType(inputType)
        if (isPasswordField) {
            // 비밀번호·이메일 입력란은 항상 영문 QWERTY + 상단 숫자줄로 연다.
            isEnglishMode = true
            isSymbolMode = false
        }
        if (keyboardRoot != null) {
            updateNumpadLabels(info)
            updateKeyboardUi()
            updateStatus(idleStatus())
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        invalidateCorrectionRequest()
        cancelLongPress()
        dismissLongPressPreview()
        stopBackspaceRepeat()
        if (clipboardPanel?.visibility == View.VISIBLE) {
            clipboardPanel?.visibility = View.GONE
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        dismissLongPressPreview()
        try {
            clipboardManager?.removePrimaryClipChangedListener(clipboardListener)
        } catch (_: Exception) {
        }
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
            when {
                tag.startsWith("ko:") -> {
                    val key = tag.substringAfter("ko:")[0]
                    koKeys.add(root to key)
                    if (HangulComposer.longPressJamo(key) != null) {
                        // 쌍자음 롱프레스 지원 키: 탭/롱프레스를 직접 구분한다.
                        root.setOnTouchListener(longPressTouchListener)
                    } else {
                        // 일반 키: ACTION_DOWN 즉시 입력
                        root.setOnTouchListener(immediateTouchListener)
                    }
                }

                tag.startsWith("en:") -> {
                    val key = tag.substringAfter("en:")[0]
                    enKeys.add(root to key)
                    root.setOnTouchListener(immediateTouchListener)
                }

                else -> {
                    // 기능 키(shift/backspace/space/enter/lang/mode_num/mode_back)와 숫자·기호 키
                    root.setOnTouchListener(immediateTouchListener)
                }
            }
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                bindKeys(root.getChildAt(i))
            }
        }
    }

    /** 일반 키: ACTION_DOWN 즉시 입력 + pressed 시각 피드백 + 가벼운 햅틱. 백스페이스는 누르고 있으면 연속 삭제. */
    private val immediateTouchListener = View.OnTouchListener { v, event ->
        val view = v as? TextView
        val tag = view?.tag?.toString()
        if (view == null || tag == null) {
            false
        } else {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.isPressed = true
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    if (tag == "backspace") {
                        handleBackspace()          // DOWN 즉시 1회 삭제
                        startBackspaceRepeat()
                    } else {
                        onKeyViewClick(view, tag)
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.isPressed = false
                    if (tag == "backspace") stopBackspaceRepeat()
                    true
                }

                else -> true
            }
        }
    }

    /**
     * ㄱ/ㄷ/ㅂ/ㅅ/ㅈ, ㅐ/ㅔ 키 전용 터치 처리: 짧은 탭은 일반 자음, 270ms 이상 누르면 쌍자음.
     * - ACTION_MOVE: slop(40dp) 안에서는 절대 취소하지 않는다. 크게 벗어났을 때만 롱프레스를 막는다.
     * - ACTION_UP: 롱프레스로 쌍자음을 넣은 경우가 아니면 무조건 일반 자음을 입력한다(씹힘 방지).
     */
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
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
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
                    if (longPressView === view && !longPressTriggered) {
                        val slop = dp(LONG_PRESS_SLOP_DP)
                        val outside = event.x < -slop || event.y < -slop ||
                            event.x > view.width + slop || event.y > view.height + slop
                        longPressCancelled = outside
                        view.isPressed = !outside
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    val triggered = longPressTriggered
                    cancelLongPress()
                    dismissLongPressPreview()
                    view.isPressed = false
                    clearLongPressState()
                    // 롱프레스로 이미 쌍자음이 들어갔으면 일반 자음을 중복 입력하지 않는다.
                    // 그 외에는(미세하게 흔들린 경우 포함) 무조건 일반 자음을 입력한다.
                    if (!triggered) {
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

                else -> true
            }
        }
    }

    /** 상태 바 버튼([📋]/[되돌리기]/[문장 교정]/[⚙]): ACTION_UP 에서 확실히 동작하도록 직접 처리. */
    private fun attachStatusButton(view: TextView, tag: String) {
        val slop = dp(STATUS_BUTTON_SLOP_DP).toFloat()
        var cancelled = false
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelled = false
                    v.isPressed = true
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val outside = event.x < -slop || event.y < -slop ||
                        event.x > v.width + slop || event.y > v.height + slop
                    cancelled = outside
                    v.isPressed = !outside
                    true
                }

                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    if (!cancelled) onKeyViewClick(view, tag)
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    true
                }

                else -> true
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
            tag == "undo" -> handleUndo()
            tag == "fix" -> triggerSentenceCorrection()
            tag == "clip" -> toggleClipboardPanel()
            tag == "settings" -> openSettings()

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

            // 상단 숫자줄·숫자 키패드 숫자 : 짧게 탭하면 숫자 즉시 입력
            tag.startsWith("num:") -> handlePunct(tag.substringAfter("num:"))

            // 숫자 키패드 왼쪽 아래 보조 키 : 전화번호면 *, 숫자 입력란이면 -
            tag == "numpad_aux" -> handlePunct(FieldKindPolicy.numpadAuxChar(isPhoneField))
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

    private fun startBackspaceRepeat() {
        stopBackspaceRepeat()
        repeatingBackspace = true
        mainHandler.postDelayed(backspaceRepeater, BACKSPACE_LONG_PRESS_MS)
    }

    private fun stopBackspaceRepeat() {
        repeatingBackspace = false
        mainHandler.removeCallbacks(backspaceRepeater)
    }

    private fun toggleLanguage() {
        commitComposingIfAny()
        isEnglishMode = !isEnglishMode
        isSymbolMode = false
        isShift = false
        updateKeyboardUi()
        updateStatus(if (isEnglishMode) MSG_ENGLISH else MSG_IDLE_MANUAL)
    }

    // ---------------------------------------------------------------------
    // 클립보드 패널 (📋)
    // ---------------------------------------------------------------------

    private fun toggleClipboardPanel() {
        val panel = clipboardPanel ?: return
        if (panel.visibility == View.VISIBLE) {
            hideClipboardPanel()
        } else {
            showClipboardPanel()
        }
    }

    private fun showClipboardPanel() {
        val panel = clipboardPanel ?: return
        // 현재 시스템 클립보드 내용을 히스토리 맨 앞에 즉시 반영한다.
        captureClipboardFromSystem(addToHistory = true)
        refreshClipboardPanel()
        panel.visibility = View.VISIBLE
        updateKeyboardUi()
    }

    private fun hideClipboardPanel() {
        clipboardPanel?.visibility = View.GONE
        updateKeyboardUi()
    }

    private fun onSystemClipboardChanged() {
        if (suppressClipboardCapture) return
        val text = captureClipboardFromSystem(addToHistory = true)
        if (text.isNotBlank() && clipboardPanel?.visibility == View.VISIBLE) {
            refreshClipboardPanel()
        }
    }

    /** 시스템 클립보드의 현재 텍스트를 읽고(가능하면) 히스토리에 추가한 뒤 돌려준다. */
    private fun captureClipboardFromSystem(addToHistory: Boolean): String {
        val cm = clipboardManager ?: return ""
        val text = readSystemClipboard(cm)
        if (addToHistory && text.isNotBlank()) {
            prefs.addClipboardItem(text)
        }
        return text
    }

    private fun readSystemClipboard(cm: ClipboardManager): String {
        return try {
            val clip = cm.primaryClip ?: return ""
            if (clip.itemCount == 0) return ""
            val item = clip.getItemAt(0)
            val text = item.text?.toString() ?: item.coerceToText(this)?.toString() ?: ""
            text.trim()
        } catch (_: Exception) {
            ""
        }
    }

    private fun refreshClipboardPanel() {
        val container = clipboardListContainer ?: return
        val items = prefs.getClipboardHistory()
        clipboardTitle?.text = "📋 클립보드 (${items.size})"
        container.removeAllViews()

        if (items.isEmpty()) {
            val empty = TextView(this).apply {
                text = "복사한 내용이 없어요.\n다른 앱에서 글자를 복사하면 여기에 모여요."
                setTextColor(Color.parseColor("#78909C"))
                textSize = 13f
                setPadding(dp(8), dp(12), dp(8), dp(12))
            }
            container.addView(empty)
            return
        }

        for (item in items) {
            val row = TextView(this).apply {
                text = item.replace("\n", " ⏎ ")
                textSize = 14f
                setTextColor(Color.parseColor("#263238"))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(10), dp(10), dp(10))
                setBackgroundResource(R.drawable.clip_item_bg)
                setOnClickListener { pasteClipboardItem(item) }
            }
            container.addView(
                row,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
            )
        }
    }

    /** 클립보드 항목을 현재 커서 위치에 즉시 붙여넣는다. */
    private fun pasteClipboardItem(text: String) {
        val ic = currentInputConnection ?: return
        commitComposingIfAny()
        ic.commitText(text, 1)
        hideClipboardPanel()
        updateStatus("붙여넣기 완료 (${text.length}자)")
    }

    private fun clearClipboard() {
        suppressClipboardCapture = true
        try {
            val cm = clipboardManager
            if (cm != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    cm.clearPrimaryClip()
                } else {
                    cm.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            }
        } catch (_: Exception) {
        } finally {
            suppressClipboardCapture = false
        }
        prefs.clearClipboardHistory()
        refreshClipboardPanel()
        updateStatus(MSG_CLIPBOARD_CLEARED)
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
     * API 키 없음/실패 시에는 1단계 결과를 그대로 유지하고, 실패 사유를 상태 바에 그대로 보여 준다.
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
                when (result) {
                    is CorrectionResult.Error -> {
                        // 실패 사유를 그대로 보여 준다 (예: "오류 404(모델 확인) → 오프라인 교정").
                        updateStatus(stage2FailStatus(result.reason, stage1Applied))
                    }

                    is CorrectionResult.Success -> {
                        val conn = currentInputConnection ?: return@post
                        // 경쟁 상태 방지: 요청 시점의 커서 앞 문장이 그대로일 때만 치환한다.
                        val currentBefore =
                            conn.getTextBeforeCursor(sentenceForAi.length + 40, 0)?.toString() ?: ""
                        if (!currentBefore.endsWith(sentenceForAi)) {
                            updateStatus(MSG_INPUT_CHANGED)
                            return@post
                        }
                        val cleaned = result.text.trim()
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
        }
    }

    private fun stage2FailStatus(reason: String, stage1Applied: Boolean): String =
        if (stage1Applied) "$reason → 오프라인 교정" else "$reason → 변경 없음"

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
        val clipboardOpen = clipboardPanel?.visibility == View.VISIBLE
        val numpad = isNumericField
        panelNumpad?.visibility =
            if (!clipboardOpen && numpad) View.VISIBLE else View.GONE
        panelHangul?.visibility =
            if (!clipboardOpen && !numpad && !isSymbolMode && !isEnglishMode) View.VISIBLE else View.GONE
        panelEnglish?.visibility =
            if (!clipboardOpen && !numpad && !isSymbolMode && isEnglishMode) View.VISIBLE else View.GONE
        panelSymbols?.visibility =
            if (!clipboardOpen && !numpad && isSymbolMode) View.VISIBLE else View.GONE
        updateKeyLabels()
    }

    /** 숫자 키패드의 보조 키(* 또는 -)와 완료/엔터 라벨을 현재 입력란에 맞춘다. */
    private fun updateNumpadLabels(info: EditorInfo?) {
        npAuxKey?.text = FieldKindPolicy.numpadAuxChar(isPhoneField)
        npEnterKey?.text = imeActionLabel(info)
    }

    private fun imeActionLabel(info: EditorInfo?): String {
        val imeOptions = info?.imeOptions ?: 0
        val action = imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnterAction = (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        if (noEnterAction) return "엔터"
        return when (action) {
            EditorInfo.IME_ACTION_DONE -> "완료"
            EditorInfo.IME_ACTION_GO -> "이동"
            EditorInfo.IME_ACTION_SEARCH -> "검색"
            EditorInfo.IME_ACTION_SEND -> "보내기"
            EditorInfo.IME_ACTION_NEXT -> "다음"
            EditorInfo.IME_ACTION_PREVIOUS -> "이전"
            else -> "엔터"
        }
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

    private fun isSensitiveInputType(inputType: Int): Boolean = FieldKindPolicy.isSensitive(inputType)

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
        private const val BACKSPACE_LONG_PRESS_MS = 360L
        private const val BACKSPACE_REPEAT_MS = 50L
        private const val LONG_PRESS_MS = 270L
        private const val LONG_PRESS_VIBRATE_MS = 12L
        private const val LONG_PRESS_SLOP_DP = 40
        private const val STATUS_BUTTON_SLOP_DP = 20

        // 상태 바 문구는 짧고 원인이 앞에 오게 쓴다(2줄까지 보이고, 앞부분은 절대 잘리지 않는다).
        private const val MSG_IDLE_MANUAL = "수동 모드 · [문장 교정]"
        private const val MSG_ENGLISH = "영어 모드 · [문장 교정]"
        private const val MSG_PRIVATE = "🔒 보안 입력란: 교정·AI 꺼짐"
        private const val MSG_NOTHING = "교정할 문장이 없어요"
        private const val MSG_STAGE2_ANALYZING = "2단계 문맥 분석 중..."
        private const val MSG_STAGE2_AFTER_STAGE1 = "1단계 적용 · 2단계 분석 중..."
        private const val MSG_AI_DONE = "AI 교정 완료"
        private const val MSG_AI_DONE_UNCHANGED = "AI 교정 완료 (변경 없음)"
        private const val MSG_OFFLINE_NO_KEY = "키 없음 → 오프라인 교정"
        private const val MSG_OFFLINE_NO_KEY_UNCHANGED = "키 없음 → 오프라인(변경 없음)"
        private const val MSG_INPUT_CHANGED = "입력이 바뀌어 교정 취소"
        private const val MSG_UNDO_EMPTY = "되돌릴 내용이 없어요"
        private const val MSG_UNDO_MOVED = "되돌리기 불가: 커서 이동됨"
        private const val MSG_UNDO_DONE = "되돌리기 완료"
        private const val MSG_CLIPBOARD_CLEARED = "클립보드 비움"
    }
}
