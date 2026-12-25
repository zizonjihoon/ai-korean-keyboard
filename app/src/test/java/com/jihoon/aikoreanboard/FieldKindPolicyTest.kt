package com.jihoon.aikoreanboard

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FieldKindPolicyTest {

    @Test
    fun numericClass_includesNumberPhoneAndPin() {
        assertTrue(FieldKindPolicy.isNumeric(InputType.TYPE_CLASS_NUMBER))
        assertTrue(FieldKindPolicy.isNumeric(InputType.TYPE_CLASS_PHONE))
        assertTrue(
            FieldKindPolicy.isNumeric(
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            )
        )
        assertFalse(FieldKindPolicy.isNumeric(InputType.TYPE_CLASS_TEXT))
    }

    @Test
    fun pin_isNumericPassword() {
        assertTrue(
            FieldKindPolicy.isNumericPassword(
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            )
        )
        assertFalse(FieldKindPolicy.isNumericPassword(InputType.TYPE_CLASS_NUMBER))
        assertFalse(FieldKindPolicy.isNumericPassword(InputType.TYPE_CLASS_PHONE))
    }

    @Test
    fun passwordAndEmailTextVariations_openEnglishQwerty() {
        assertTrue(
            FieldKindPolicy.isPasswordOrEmail(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            )
        )
        assertTrue(
            FieldKindPolicy.isPasswordOrEmail(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            )
        )
        assertTrue(
            FieldKindPolicy.isPasswordOrEmail(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            )
        )
        assertTrue(
            FieldKindPolicy.isPasswordOrEmail(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            )
        )
        assertTrue(
            FieldKindPolicy.isPasswordOrEmail(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
            )
        )
        assertFalse(FieldKindPolicy.isPasswordOrEmail(InputType.TYPE_CLASS_TEXT))
        assertFalse(
            FieldKindPolicy.isPasswordOrEmail(
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            )
        )
    }

    @Test
    fun sensitive_disablesCorrectionForNumericPasswordAndEmail() {
        assertTrue(FieldKindPolicy.isSensitive(InputType.TYPE_CLASS_NUMBER))
        assertTrue(FieldKindPolicy.isSensitive(InputType.TYPE_CLASS_PHONE))
        assertTrue(
            FieldKindPolicy.isSensitive(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            )
        )
        assertTrue(
            FieldKindPolicy.isSensitive(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            )
        )
        assertFalse(FieldKindPolicy.isSensitive(InputType.TYPE_CLASS_TEXT))
    }

    @Test
    fun numpadAuxChar_isStarForPhoneAndDashForNumber() {
        assertEquals("*", FieldKindPolicy.numpadAuxChar(isPhone = true))
        assertEquals("-", FieldKindPolicy.numpadAuxChar(isPhone = false))
    }
}
