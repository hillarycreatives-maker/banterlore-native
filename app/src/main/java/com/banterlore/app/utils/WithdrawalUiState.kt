package com.banterlore.app.utils

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.Period
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import kotlin.math.round

/**
 * Pure withdrawal rules/copy for the Monetization page.
 *
 * Server truth comes from `withdrawal_get_state()` (see the package
 * README for the exact contract). This object only decides how that
 * state is presented and validates the form before it is sent; the
 * server re-checks the country lock, the KSh 1,200 minimum, the
 * balance and the exchange rate on `withdrawal_submit_request(...)`,
 * and derives the KSh amount itself. Nothing here can unlock a
 * country or move money.
 *
 * Fail-closed by design: every country starts locked, and a missing
 * or unreadable status is treated as locked, never as unlocked.
 */
object WithdrawalUiState {

    /** Minimum withdrawal, in Kenyan shillings, before conversion. */
    const val MIN_AMOUNT_KES: Double = 1200.0

    const val LOCKED_TITLE = "Withdrawals are locked in your country"
    const val LOCKED_MESSAGE =
        "Withdrawals are not open in your country yet. Your balance keeps " +
            "growing safely in BanterLore, and we will notify you as soon as " +
            "withdrawals unlock for your country."
    const val STATUS_UNAVAILABLE_MESSAGE =
        "We could not confirm whether withdrawals are open in your country, " +
            "so they stay locked for now. Pull to refresh and try again."

    // Notification types the server creates (in-app + push). They already
    // route to the SYSTEM / "Account & Verification" category in
    // NativeNotificationsModels (payout/withdraw wording), and their
    // action_url is "/dashboard" so a tap lands on the Creator Dashboard.
    const val NOTIFY_SUBMITTED = "withdrawal_submitted"
    const val NOTIFY_APPROVED = "withdrawal_approved"
    const val NOTIFY_REJECTED = "withdrawal_rejected"
    const val NOTIFY_PAID = "withdrawal_paid"
    const val NOTIFY_COUNTRY_UNLOCKED = "withdrawal_country_unlocked"

    enum class Gate {
        /** Country locked (the default for every country). */
        COUNTRY_LOCKED,

        /** Status could not be loaded; fail closed. */
        STATUS_UNAVAILABLE,

        /** Form may open; amount is still checked against min/balance. */
        OPEN
    }

    /**
     * Decide what tapping "Withdrawal" does. The per-country lock is
     * the gate: every country starts locked, an admin unlocks it, and
     * only then does the form open. [countryUnlocked] is null when the
     * status RPC did not answer, which fails closed. Balance/minimum
     * are checked on the amount, not by locking the form.
     */
    fun gate(countryUnlocked: Boolean?): Gate = when {
        countryUnlocked == null -> Gate.STATUS_UNAVAILABLE
        !countryUnlocked -> Gate.COUNTRY_LOCKED
        else -> Gate.OPEN
    }

    fun lockedTitle(gate: Gate, countryName: String?): String = when (gate) {
        Gate.COUNTRY_LOCKED ->
            if (countryName.isNullOrBlank()) LOCKED_TITLE
            else "Withdrawals are locked in $countryName"
        Gate.STATUS_UNAVAILABLE -> LOCKED_TITLE
        Gate.OPEN -> ""
    }

    fun lockedMessage(gate: Gate, serverMessage: String?): String {
        val fromServer = serverMessage?.trim().orEmpty()
        return when (gate) {
            // An admin-written per-country message wins when the server
            // sends one; otherwise the standard locked message shows.
            Gate.COUNTRY_LOCKED -> fromServer.ifBlank { LOCKED_MESSAGE }
            Gate.STATUS_UNAVAILABLE -> STATUS_UNAVAILABLE_MESSAGE
            Gate.OPEN -> ""
        }
    }

    // ---------------------------------------------------------------- money

    /**
     * Convert a KSh amount into the user's currency.
     *
     * Prefers the server's already-converted [serverConverted] value.
     * Otherwise converts only when the server sent both rates
     * ([kesPerUsd] and [ratePerUsd]); with no trustworthy rate it
     * returns null so the UI shows the exact KSh amount instead of a
     * guessed conversion.
     */
    fun convertKes(
        amountKes: Double,
        serverConverted: Double?,
        kesPerUsd: Double?,
        ratePerUsd: Double?
    ): Double? {
        if (serverConverted != null && serverConverted.isFinite() && serverConverted > 0.0) {
            return serverConverted
        }
        if (!amountKes.isFinite() || amountKes < 0.0) return null
        if (kesPerUsd == null || kesPerUsd <= 0.0 || ratePerUsd == null || ratePerUsd <= 0.0) {
            return null
        }
        return round(amountKes / kesPerUsd * ratePerUsd * 100.0) / 100.0
    }

    fun formatMoney(symbol: String, code: String, amount: Double, minorUnits: Int = 2): String {
        if (!amount.isFinite()) return "—"
        val digits = minorUnits.coerceIn(0, 3)
        val label = symbol.trim().ifBlank { code.trim().uppercase() }
        return "$label " + String.format(Locale.US, "%,.${digits}f", amount)
    }

    fun formatKes(amountKes: Double): String =
        if (amountKes.isFinite() && amountKes == round(amountKes)) {
            "KSh " + String.format(Locale.US, "%,d", round(amountKes).toLong())
        } else {
            "KSh " + String.format(Locale.US, "%,.2f", amountKes)
        }

    /**
     * Minimum-withdrawal line, e.g. "Minimum withdrawal: $9.16 (KSh 1,200)".
     * Falls back to the exact KSh minimum when no conversion is known.
     */
    fun minimumLabel(
        minAmountKes: Double,
        minAmountLocal: Double?,
        currencySymbol: String,
        currencyCode: String,
        minorUnits: Int = 2
    ): String {
        val kes = if (minAmountKes > 0.0) minAmountKes else MIN_AMOUNT_KES
        val code = currencyCode.trim().uppercase()
        if (minAmountLocal == null || code.isBlank() || code == "KES") {
            return "Minimum withdrawal: ${formatKes(kes)}"
        }
        val local = formatMoney(currencySymbol, code, minAmountLocal, minorUnits)
        return "Minimum withdrawal: $local (${formatKes(kes)})"
    }

    // ------------------------------------------------------------ validation

    data class FormErrors(
        val phone: String? = null,
        val accountName: String? = null,
        val dateOfBirth: String? = null,
        val amount: String? = null
    ) {
        val isValid: Boolean
            get() = phone == null && accountName == null && dateOfBirth == null && amount == null
    }

    /**
     * Validate the withdrawal form. [amountLocal] is what the user typed
     * in their own currency; [minAmountLocal] is the converted KSh 1,200
     * minimum in that currency and [balanceLocal] the withdrawable
     * balance. When the converted minimum is unknown the amount cannot
     * be checked locally, so the form stays blocked rather than
     * guessing — the server would reject it anyway.
     */
    fun validateForm(
        phone: String,
        accountName: String,
        dateOfBirthInput: String,
        amountLocal: String,
        minAmountLocal: Double?,
        balanceLocal: Double?,
        currencySymbol: String,
        currencyCode: String,
        today: LocalDate = LocalDate.now()
    ): FormErrors {
        val phoneError = when {
            phone.isBlank() -> "Enter the phone number that will receive the money."
            normalizePhone(phone) == null ->
                "Enter a valid phone number, including the country code (for example +254…)."
            else -> null
        }
        val nameError = when {
            accountName.isBlank() -> "Enter the name on the phone number."
            accountName.trim().length < 3 -> "Enter the full name on the phone number."
            accountName.any { it.isDigit() } -> "The name on the phone should not contain numbers."
            else -> null
        }
        val dob = parseDateOfBirth(dateOfBirthInput)
        val dobError = when {
            dateOfBirthInput.isBlank() -> "Enter your date of birth."
            dob == null -> "Enter your date of birth as DD/MM/YYYY."
            dob.isAfter(today) -> "Date of birth cannot be in the future."
            Period.between(dob, today).years < 18 ->
                "You must be 18 or older to withdraw."
            Period.between(dob, today).years > 120 ->
                "Check your date of birth and try again."
            else -> null
        }
        val amount = amountLocal.trim().toBigDecimalOrNull()
        val amountError = when {
            amountLocal.isBlank() -> "Enter the amount you want to withdraw."
            amount == null || amount <= BigDecimal.ZERO ->
                "Enter a valid amount."
            amount.scale() > 2 -> "Use at most two decimal places."
            minAmountLocal == null ->
                "The minimum in your currency is still loading. Try again in a moment."
            amount < BigDecimal.valueOf(minAmountLocal).setScale(2, RoundingMode.HALF_UP) ->
                "Minimum withdrawal is " +
                    formatMoney(currencySymbol, currencyCode, minAmountLocal) +
                    " (${formatKes(MIN_AMOUNT_KES)})."
            balanceLocal != null &&
                amount > BigDecimal.valueOf(balanceLocal).setScale(2, RoundingMode.HALF_UP) ->
                "That is more than your withdrawable balance of " +
                    formatMoney(currencySymbol, currencyCode, balanceLocal) + "."
            else -> null
        }
        return FormErrors(phoneError, nameError, dobError, amountError)
    }

    /** Digits with an optional leading +, 7–15 digits (E.164 bounds). */
    fun normalizePhone(raw: String): String? {
        val cleaned = raw.trim().replace(" ", "").replace("-", "")
            .replace("(", "").replace(")", "")
        if (cleaned.isEmpty()) return null
        val digits = cleaned.removePrefix("+")
        if (digits.isEmpty() || !digits.all { it.isDigit() }) return null
        if (digits.length !in 7..15) return null
        return if (cleaned.startsWith("+")) "+$digits" else digits
    }

    private val dobInputFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("dd/MM/uuuu").withResolverStyle(ResolverStyle.STRICT)
    private val dobIsoFormatter: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    /** Accepts DD/MM/YYYY (what the form shows) or YYYY-MM-DD (server). */
    fun parseDateOfBirth(input: String): LocalDate? {
        val value = input.trim()
        if (value.isEmpty()) return null
        return runCatching { LocalDate.parse(value, dobInputFormatter) }.getOrNull()
            ?: runCatching { LocalDate.parse(value, dobIsoFormatter) }.getOrNull()
    }

    /** DD/MM/YYYY for display in the form, from a server ISO date. */
    fun dobForInput(isoOrInput: String?): String {
        val parsed = parseDateOfBirth(isoOrInput.orEmpty()) ?: return ""
        return parsed.format(dobInputFormatter)
    }

    /** YYYY-MM-DD for the RPC, from the DD/MM/YYYY form value. */
    fun dobForServer(input: String): String? =
        parseDateOfBirth(input)?.format(dobIsoFormatter)

    /** Auto-insert slashes while typing: 01011990 -> 01/01/1990. */
    fun formatDobTyping(raw: String): String {
        val digits = raw.filter { it.isDigit() }.take(8)
        return when {
            digits.length <= 2 -> digits
            digits.length <= 4 -> digits.substring(0, 2) + "/" + digits.substring(2)
            else -> digits.substring(0, 2) + "/" + digits.substring(2, 4) + "/" + digits.substring(4)
        }
    }

    // ------------------------------------------------------- saved details

    /** +254 ••• ••• 678 — enough to recognise, never the full number. */
    fun maskPhone(phone: String?): String {
        val normalized = normalizePhone(phone.orEmpty()) ?: return "•••"
        val digits = normalized.removePrefix("+")
        if (digits.length <= 4) return "•••"
        val prefix = if (normalized.startsWith("+")) "+" + digits.take(3) + " " else ""
        return prefix + "••• ••• " + digits.takeLast(3)
    }

    /** ••/••/1990 — year only in lists and saved-detail cards. */
    fun maskDateOfBirth(isoOrInput: String?): String {
        val parsed = parseDateOfBirth(isoOrInput.orEmpty()) ?: return "••/••/••••"
        return "••/••/" + parsed.year.toString()
    }

    // ------------------------------------------------------------ requests

    /** Human label for a withdrawal request status from the server. */
    fun statusLabel(status: String?): String = when (status?.trim()?.lowercase()) {
        "pending", "pending_review", "submitted", "requested" -> "Pending review"
        "approved" -> "Approved"
        "processing", "in_progress", "sending" -> "Processing"
        "paid", "completed", "complete", "sent", "success" -> "Paid"
        "rejected", "declined", "failed" -> "Rejected"
        "cancelled", "canceled" -> "Cancelled"
        else -> status?.trim()?.replace('_', ' ')
            ?.replaceFirstChar { it.uppercase() }?.ifBlank { "Pending review" }
            ?: "Pending review"
    }

    /** True while the request still holds money / blocks a new request. */
    fun isOpenStatus(status: String?): Boolean =
        statusLabel(status) in setOf("Pending review", "Approved", "Processing")

    fun statusMessage(status: String?, adminNote: String?): String {
        val note = adminNote?.trim().orEmpty()
        val base = when (statusLabel(status)) {
            "Pending review" ->
                "We received your request and it is waiting for review. " +
                    "We will notify you when anything changes."
            "Approved" ->
                "Your request was approved and is being prepared for payment. " +
                    "We will notify you when it is sent."
            "Processing" ->
                "Your payment is being sent to your phone. " +
                    "We will notify you when it arrives."
            "Paid" -> "This withdrawal was paid to your phone."
            "Rejected" ->
                "This request was not approved and the amount is back in your balance."
            "Cancelled" -> "This request was cancelled and the amount is back in your balance."
            else -> "We will notify you when anything changes."
        }
        return if (note.isBlank()) base else "$base Note: $note"
    }
}
