package com.jihoon.aikoreanboard

import android.text.InputType

/**
 * 입력 필드 종류 판별 정책 (v1.3 · 순수 함수라 단위 테스트로 검증한다).
 *
 * - 숫자/전화번호/PIN(TYPE_NUMBER_VARIATION_PASSWORD) 입력란 -> 3×4 숫자 키패드 패널
 * - 비밀번호·웹 비밀번호·이메일 입력란 -> 영문 QWERTY + 상단 숫자줄로 열고 교정/AI 비활성화
 */
object FieldKindPolicy {

    /** TYPE_CLASS_NUMBER(숫자·PIN 포함) 또는 TYPE_CLASS_PHONE */
    fun isNumeric(inputType: Int): Boolean {
        val cls = inputType and InputType.TYPE_MASK_CLASS
        return cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE
    }

    fun isPhone(inputType: Int): Boolean =
        (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_PHONE

    /** TYPE_CLASS_NUMBER + TYPE_NUMBER_VARIATION_PASSWORD (숫자 PIN) */
    fun isNumericPassword(inputType: Int): Boolean =
        (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER &&
            (inputType and InputType.TYPE_MASK_VARIATION) == InputType.TYPE_NUMBER_VARIATION_PASSWORD

    /** 비밀번호 · 보이는 비밀번호 · 웹 비밀번호 · 이메일(웹 이메일 포함) */
    fun isPasswordOrEmail(inputType: Int): Boolean {
        if ((inputType and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return false
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
    }

    /** 교정·AI 전송을 끄는 입력란 (숫자·전화번호·비밀번호·이메일) */
    fun isSensitive(inputType: Int): Boolean = isNumeric(inputType) || isPasswordOrEmail(inputType)

    /** 숫자 키패드 왼쪽 아래 보조 키: 전화번호 입력란이면 *, 그 외 숫자 입력란이면 - */
    fun numpadAuxChar(isPhone: Boolean): String = if (isPhone) "*" else "-"
}
