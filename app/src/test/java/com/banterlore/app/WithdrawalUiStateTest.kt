package com.banterlore.app

import com.banterlore.app.utils.WithdrawalUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Withdrawal rules: per-country lock (locked by default, fail closed),
 * KSh 1,200 minimum converted into the user's currency, form
 * validation (phone / name on phone / date of birth / amount), saved
 * detail masking, and request status copy.
 */
class WithdrawalUiStateTest {

    private val today: LocalDate = LocalDate.of(2027, 1, 1)

    @Test
    fun everyCountryIsLockedByDefault_andMissingStatusFailsClosed() {
        assertEquals(
            WithdrawalUiState.Gate.COUNTRY_LOCKED,
            WithdrawalUiState.gate(countryUnlocked = false)
        )
        assertEquals(
            WithdrawalUiState.Gate.STATUS_UNAVAILABLE,
            WithdrawalUiState.gate(countryUnlocked = null)
        )
        assertTrue(
            WithdrawalUiState.lockedMessage(
                WithdrawalUiState.Gate.COUNTRY_LOCKED, null
            ).contains("not open in your country yet")
        )
        assertEquals(
            "Withdrawals are locked in Kenya",
            WithdrawalUiState.lockedTitle(WithdrawalUiState.Gate.COUNTRY_LOCKED, "Kenya")
        )
    }

    @Test
    fun adminLockedMessageWins_andUnlockOpensForm() {
        assertEquals(
            "Opening in Kenya soon.",
            WithdrawalUiState.lockedMessage(
                WithdrawalUiState.Gate.COUNTRY_LOCKED, "Opening in Kenya soon."
            )
        )
        assertEquals(
            WithdrawalUiState.Gate.OPEN,
            WithdrawalUiState.gate(countryUnlocked = true)
        )
    }

    @Test
    fun minimumIsKsh1200ConvertedIntoUserCurrency() {
        assertEquals(1200.0, WithdrawalUiState.MIN_AMOUNT_KES, 0.0)
        // KSh 1,200 at 131 KES/USD is about $9.16.
        val usd = WithdrawalUiState.convertKes(
            amountKes = 1200.0, serverConverted = null,
            kesPerUsd = 131.0, ratePerUsd = 1.0
        )
        assertEquals(9.16, usd!!, 0.001)
        assertEquals(
            "Minimum withdrawal: $ 9.16 (KSh 1,200)",
            WithdrawalUiState.minimumLabel(1200.0, usd, "$", "USD")
        )
        // Server-converted value is preferred over local math.
        assertEquals(
            9.20,
            WithdrawalUiState.convertKes(1200.0, 9.20, 131.0, 1.0)!!, 0.0
        )
        // No trustworthy rate: never guess a conversion.
        assertNull(WithdrawalUiState.convertKes(1200.0, null, null, 1.0))
        assertEquals(
            "Minimum withdrawal: KSh 1,200",
            WithdrawalUiState.minimumLabel(1200.0, null, "$", "USD")
        )
        assertEquals(
            "Minimum withdrawal: KSh 1,200",
            WithdrawalUiState.minimumLabel(1200.0, 1200.0, "KSh", "KES")
        )
    }

    @Test
    fun validFormPasses() {
        val errors = WithdrawalUiState.validateForm(
            phone = "+254 712 345 678",
            accountName = "Hillary Werunga",
            dateOfBirthInput = "01/01/1990",
            amountLocal = "1500.00",
            minAmountLocal = 1200.0,
            balanceLocal = 5000.0,
            currencySymbol = "KSh",
            currencyCode = "KES",
            today = today
        )
        assertTrue(errors.isValid)
    }

    @Test
    fun formRejectsBadPhoneNameDobAndAmounts() {
        fun errors(
            phone: String = "+254712345678",
            name: String = "Hillary Werunga",
            dob: String = "01/01/1990",
            amount: String = "1500"
        ) = WithdrawalUiState.validateForm(
            phone, name, dob, amount,
            minAmountLocal = 1200.0, balanceLocal = 5000.0,
            currencySymbol = "KSh", currencyCode = "KES", today = today
        )

        assertTrue(errors(phone = "").phone != null)
        assertTrue(errors(phone = "0712").phone != null)
        assertTrue(errors(phone = "call me").phone != null)
        assertTrue(errors(name = "").accountName != null)
        assertTrue(errors(name = "Hillary123").accountName != null)
        assertTrue(errors(dob = "").dateOfBirth != null)
        assertTrue(errors(dob = "31/02/1990").dateOfBirth != null)
        assertTrue(errors(dob = "01/01/2020").dateOfBirth!!.contains("18 or older"))
        assertTrue(errors(dob = "01/01/2030").dateOfBirth != null)
        assertTrue(errors(amount = "").amount != null)
        assertTrue(errors(amount = "1199.99").amount!!.contains("Minimum withdrawal"))
        assertTrue(errors(amount = "5000.01").amount!!.contains("more than your"))
        assertTrue(errors(amount = "1500.001").amount != null)
        assertFalse(errors(amount = "1200").isValid.not())
    }

    @Test
    fun amountBlockedWhenConvertedMinimumUnknown() {
        val errors = WithdrawalUiState.validateForm(
            phone = "+254712345678",
            accountName = "Hillary Werunga",
            dateOfBirthInput = "01/01/1990",
            amountLocal = "10",
            minAmountLocal = null,
            balanceLocal = 100.0,
            currencySymbol = "$",
            currencyCode = "USD",
            today = today
        )
        assertTrue(errors.amount != null)
    }

    @Test
    fun dateOfBirthRoundTripsBetweenFormAndServer() {
        assertEquals("01/01/1990", WithdrawalUiState.formatDobTyping("01011990"))
        assertEquals("01/01", WithdrawalUiState.formatDobTyping("0101"))
        assertEquals("1990-01-01", WithdrawalUiState.dobForServer("01/01/1990"))
        assertEquals("01/01/1990", WithdrawalUiState.dobForInput("1990-01-01"))
        assertNull(WithdrawalUiState.dobForServer("not a date"))
    }

    @Test
    fun savedDetailsAreMaskedForDisplay() {
        assertEquals("+254 ••• ••• 678", WithdrawalUiState.maskPhone("+254712345678"))
        assertEquals("•••", WithdrawalUiState.maskPhone("12"))
        assertEquals("••/••/1990", WithdrawalUiState.maskDateOfBirth("1990-01-01"))
        assertEquals("+254712345678", WithdrawalUiState.normalizePhone("+254 712-345-678"))
        assertNull(WithdrawalUiState.normalizePhone("+254abc"))
    }

    @Test
    fun requestStatusesHaveClearLabelsAndMessages() {
        assertEquals("Pending review", WithdrawalUiState.statusLabel("pending_review"))
        assertEquals("Approved", WithdrawalUiState.statusLabel("approved"))
        assertEquals("Processing", WithdrawalUiState.statusLabel("processing"))
        assertEquals("Paid", WithdrawalUiState.statusLabel("paid"))
        assertEquals("Rejected", WithdrawalUiState.statusLabel("rejected"))
        assertTrue(WithdrawalUiState.isOpenStatus("pending_review"))
        assertFalse(WithdrawalUiState.isOpenStatus("paid"))
        assertTrue(
            WithdrawalUiState.statusMessage("rejected", "Name does not match.")
                .contains("back in your balance")
        )
        assertTrue(
            WithdrawalUiState.statusMessage("rejected", "Name does not match.")
                .contains("Name does not match.")
        )
        assertTrue(
            WithdrawalUiState.statusMessage("pending_review", null)
                .contains("notify you")
        )
    }
}
