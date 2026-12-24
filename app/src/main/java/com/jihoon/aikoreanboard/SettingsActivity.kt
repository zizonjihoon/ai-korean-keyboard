package com.jihoon.aikoreanboard

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * 설정 화면 (앱 런처 아이콘에서 열림).
 *
 * - 키보드 활성화 / 키보드 선택 바로가기
 * - Gemini API 키 저장 / 삭제
 * - 자동 교정 ON/OFF
 * - 내 단어장(오타 -> 수정어) 직접 등록 / 삭제 (SharedPreferences JSON 저장)
 */
class SettingsActivity : Activity() {

    private lateinit var prefs: KeyboardPrefs

    private lateinit var tvKeyboardStatus: TextView
    private lateinit var btnEnableKeyboard: Button
    private lateinit var btnSelectKeyboard: Button
    private lateinit var tvImeId: TextView

    private lateinit var etApiKey: EditText
    private lateinit var btnSaveKey: Button
    private lateinit var btnClearKey: Button
    private lateinit var tvKeyStatus: TextView

    private lateinit var cbAutoCorrect: CheckBox

    private lateinit var tvWordCount: TextView
    private lateinit var etWrong: EditText
    private lateinit var etRight: EditText
    private lateinit var btnAddWord: Button
    private lateinit var wordListContainer: LinearLayout

    private lateinit var tvDefaultRules: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        prefs = KeyboardPrefs(this)

        tvKeyboardStatus = findViewById(R.id.tvKeyboardStatus)
        btnEnableKeyboard = findViewById(R.id.btnEnableKeyboard)
        btnSelectKeyboard = findViewById(R.id.btnSelectKeyboard)
        tvImeId = findViewById(R.id.tvImeId)

        etApiKey = findViewById(R.id.etApiKey)
        btnSaveKey = findViewById(R.id.btnSaveKey)
        btnClearKey = findViewById(R.id.btnClearKey)
        tvKeyStatus = findViewById(R.id.tvKeyStatus)

        cbAutoCorrect = findViewById(R.id.cbAutoCorrect)

        tvWordCount = findViewById(R.id.tvWordCount)
        etWrong = findViewById(R.id.etWrong)
        etRight = findViewById(R.id.etRight)
        btnAddWord = findViewById(R.id.btnAddWord)
        wordListContainer = findViewById(R.id.wordListContainer)

        tvDefaultRules = findViewById(R.id.tvDefaultRules)

        // --- 키보드 활성화 / 선택 ---
        btnEnableKeyboard.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            } catch (e: Exception) {
                Toast.makeText(this, "키보드 설정 화면을 열 수 없어요: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
        btnSelectKeyboard.setOnClickListener {
            try {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showInputMethodPicker()
            } catch (e: Exception) {
                Toast.makeText(this, "키보드 선택 창을 열 수 없어요", Toast.LENGTH_SHORT).show()
            }
        }
        tvImeId.text = "입력 방법 ID: $packageName/.AiKoreanImeService"

        // --- Gemini API 키 ---
        etApiKey.setText(prefs.getApiKey())
        refreshKeyStatus()
        btnSaveKey.setOnClickListener { saveApiKey() }
        btnClearKey.setOnClickListener { clearApiKey() }

        // --- 자동 교정 ON/OFF ---
        cbAutoCorrect.isChecked = prefs.isAutoCorrectEnabled()
        cbAutoCorrect.setOnCheckedChangeListener { _, isChecked ->
            prefs.setAutoCorrectEnabled(isChecked)
            Toast.makeText(
                this,
                if (isChecked) "자동 교정을 켰어요" else "자동 교정을 껐어요",
                Toast.LENGTH_SHORT
            ).show()
        }

        // --- 내 단어장 ---
        btnAddWord.setOnClickListener { addWord() }
        wordListContainer = findViewById(R.id.wordListContainer)
        refreshWordList()

        tvDefaultRules.text = OfflineSpellChecker.defaultRulesText()
    }

    override fun onResume() {
        super.onResume()
        refreshKeyboardStatus()
        refreshKeyStatus()
    }

    // ---------------------------------------------------------------------
    // API 키
    // ---------------------------------------------------------------------

    private fun saveApiKey() {
        val key = etApiKey.text.toString().trim()
        if (key.isEmpty()) {
            Toast.makeText(this, "Gemini API 키를 입력해 주세요", Toast.LENGTH_SHORT).show()
            return
        }
        prefs.setApiKey(key)
        etApiKey.setText(prefs.getApiKey())
        refreshKeyStatus()
        Toast.makeText(this, "Gemini API 키를 저장했어요", Toast.LENGTH_SHORT).show()
    }

    private fun clearApiKey() {
        prefs.clearApiKey()
        etApiKey.setText("")
        refreshKeyStatus()
        Toast.makeText(this, "저장된 API 키를 삭제했어요 (1단계 오프라인 교정은 계속 동작)", Toast.LENGTH_SHORT).show()
    }

    private fun refreshKeyStatus() {
        val key = prefs.getApiKey()
        if (key.isEmpty()) {
            tvKeyStatus.text = "⚠ Gemini API 키가 비어 있어요. 1단계 오프라인 교정만 동작합니다."
            tvKeyStatus.setTextColor(Color.parseColor("#EF6C00"))
        } else {
            val tail = if (key.length >= 4) key.takeLast(4) else "****"
            tvKeyStatus.text = "✅ Gemini API 키 저장됨 (끝 4자리 $tail) · 2단계 AI 문장 교정 사용 가능"
            tvKeyStatus.setTextColor(Color.parseColor("#2E7D32"))
        }
    }

    // ---------------------------------------------------------------------
    // 내 단어장
    // ---------------------------------------------------------------------

    private fun addWord() {
        val wrong = etWrong.text.toString().trim()
        val right = etRight.text.toString().trim()
        if (wrong.isEmpty() || right.isEmpty()) {
            Toast.makeText(this, "오타와 수정어를 모두 입력해 주세요", Toast.LENGTH_SHORT).show()
            return
        }
        if (wrong == right) {
            Toast.makeText(this, "오타와 수정어가 같아요", Toast.LENGTH_SHORT).show()
            return
        }
        if (!prefs.addWord(wrong, right)) {
            Toast.makeText(this, "단어장에 추가하지 못했어요", Toast.LENGTH_SHORT).show()
            return
        }
        etWrong.setText("")
        etRight.setText("")
        refreshWordList()
        Toast.makeText(this, "추가했어요: $wrong → $right", Toast.LENGTH_SHORT).show()
    }

    private fun refreshWordList() {
        wordListContainer.removeAllViews()
        val words = prefs.getMyWords()
        tvWordCount.text = "4. 내 단어장 (${words.size}개)"

        if (words.isEmpty()) {
            val empty = TextView(this)
            empty.text = "아직 등록한 단어가 없어요. 위에서 '오타 → 수정어'를 추가해 보세요."
            empty.setTextColor(Color.parseColor("#78909C"))
            empty.textSize = 13f
            empty.setPadding(0, dp(4), 0, dp(4))
            wordListContainer.addView(empty)
            return
        }

        for ((wrong, right) in words) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(0, dp(2), 0, dp(2))

            val label = TextView(this)
            label.text = "$wrong  →  $right"
            label.textSize = 15f
            label.setTextColor(Color.parseColor("#263238"))
            row.addView(
                label,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )

            val deleteButton = Button(this)
            deleteButton.text = "삭제"
            deleteButton.textSize = 12f
            deleteButton.setOnClickListener {
                prefs.removeWord(wrong)
                refreshWordList()
                Toast.makeText(this, "삭제했어요: $wrong", Toast.LENGTH_SHORT).show()
            }
            row.addView(
                deleteButton,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )

            wordListContainer.addView(row)
        }
    }

    // ---------------------------------------------------------------------
    // 키보드 상태
    // ---------------------------------------------------------------------

    private fun refreshKeyboardStatus() {
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            val enabled = imm.enabledInputMethodList.any { it.packageName == packageName }
            val defaultId =
                Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: ""
            val isDefault = defaultId.contains(packageName)
            tvKeyboardStatus.text = when {
                isDefault -> "✅ 이 키보드가 현재 기본 키보드로 설정되어 있어요."
                enabled -> "🟡 키보드가 켜져 있어요. [키보드 선택]에서 'AI 한글 키보드'를 골라 주세요."
                else -> "⚪ 아직 키보드가 꺼져 있어요. [키보드 켜기] → 목록에서 'AI 한글 키보드'를 켜 주세요."
            }
        } catch (e: Exception) {
            tvKeyboardStatus.text = "키보드 상태를 확인하지 못했어요."
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
