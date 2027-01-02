package com.banterlore.app.utils

import java.util.Locale
import kotlin.math.round

/**
 * Pure, testable copy/state rules for the creator-dashboard Verification
 * Badge and Invite & Win cards, shared by the dashboard and the badge
 * purchase screen so the two can never describe the same state differently.
 *
 * Money rule (Hillary, 2026-12-30 / 2027-01-01): badge prices come from
 * server config (`badge_get_public_plan_settings`, KES), are *displayed* in
 * the creator's currency when a server exchange rate exists
 * (`get_currency_display_config`), and are always *charged* in KES through
 * Paystack until a USD account exists. A missing rate fails closed to a
 * KSh display — a converted amount is never guessed.
 */
object BadgeInviteUiState {

    /** Fallback only; the campaign's server target wins when it sends one. */
    const val FALLBACK_TARGET_INVITES = 5

    // ---------------------------------------------------------------- badge

    /**
     * Dashboard/purchase review state, derived from server truth only:
     * an active badge row, the latest identity application, and any order
     * already paid but awaiting identity review.
     *
     * Returns one of: approved | under_review | awaiting_payment |
     * identity_approved | needs_new_id | rejected | none.
     *
     * [dashboardState]/[nextAction] are the canonical
     * get_my_verification_badge_status() fields when that RPC is live;
     * they win over the table-derived fallback. Note the backend order:
     * identity upload -> Paystack -> paid_pending_identity = Under
     * review. An awaiting_payment (legacy: pending) identity
     * application is therefore not yet under review.
     */
    fun badgeReviewState(
        isVerified: Boolean,
        applicationStatus: String?,
        hasPaidPendingOrder: Boolean,
        dashboardState: String? = null,
        nextAction: String? = null
    ): String {
        if (isVerified) return "approved"
        val status = applicationStatus?.trim()?.lowercase().orEmpty()
        when (dashboardState?.trim()?.lowercase()) {
            "active" -> return "approved"
            "under_review" -> return "under_review"
            "action_required" -> return when {
                nextAction == "upload_id_again" -> "needs_new_id"
                status == "rejected" -> "rejected"
                else -> "needs_new_id"
            }
            "awaiting_payment" ->
                return if (status == "approved") "identity_approved" else "awaiting_payment"
        }
        return when {
            // Paid and waiting on an admin: never a second payment.
            hasPaidPendingOrder -> "under_review"
            status in listOf("awaiting_payment", "pending", "under_review", "submitted", "in_review") -> "awaiting_payment"
            status == "approved" -> "identity_approved"
            status in listOf(
                "needs_new_id", "request_new_id", "requested_new_id",
                "new_id_requested", "more_info_required", "needs_more_info",
                "resubmission_required", "resubmit"
            ) -> "needs_new_id"
            status in listOf("rejected", "declined", "denied") -> "rejected"
            else -> "none"
        }
    }

    fun badgeReviewTitle(state: String): String = when (state) {
        "approved" -> "Verification badge active"
        "under_review" -> "Under review"
        "identity_approved" -> "Identity approved"
        "awaiting_payment" -> "Complete your payment"
        "needs_new_id" -> "A new ID is needed"
        "rejected" -> "Application not approved"
        else -> "Verification Badge"
    }

    fun badgeReviewMessage(state: String, plan: String?, note: String?): String {
        val planLabel = when (plan?.trim()?.lowercase()) {
            "monthly" -> "monthly "
            "permanent" -> "permanent "
            else -> ""
        }
        val base = when (state) {
            "under_review" ->
                "Your ${planLabel}verification badge application is under review. " +
                    "We will update this card when an administrator approves it. Do not pay again."
            "identity_approved" ->
                "Your identity has been approved. Complete payment to activate your ${planLabel}verification badge."
            "awaiting_payment" ->
                "Your details are uploaded. Complete payment with Paystack — your card will then show Under review until an administrator approves your ${planLabel}verification badge."
            "needs_new_id" ->
                "An administrator asked for a clearer or different ID. Upload a new ID to continue — you do not need to start over."
            "rejected" ->
                "Your ${planLabel}verification badge application was not approved. Read the note below, fix the problem, and you can apply again."
            else -> ""
        }
        val cleanNote = note?.trim()?.takeIf { it.isNotBlank() && it != "null" }
        return if (cleanNote == null) base else "$base\n\nAdministrator note: $cleanNote"
    }

    /** Benefits shown on each tier card, above that tier's Purchase button. */
    fun badgeBenefits(plan: String): List<String> =
        if (plan == "permanent") listOf(
            "Permanent verification badge on your creator profile",
            "Identity verified and linked to your account",
            "Legal-name username protection and permanent username lock",
            "One-time payment — no recurring renewal",
            "Creator onboarding and special BanterLore creator assistance",
            "Boost straight into monetization after 30 days — no 100,000 views, 5,000 followers or 50 subscribers needed",
            "Ownership transfer through new identity review and re-verification"
        ) else listOf(
            "Verification badge while your subscription is active",
            "Identity verified and linked to your account",
            "Verified username protection while the subscription is active",
            "Monthly renewal by card or M-Pesa",
            "Verified-account status while payment remains active"
        )

    /** Long-form badge information tucked behind the Read button. */
    val badgeReadInfo: List<String> = listOf(
        "A verification badge shows everyone that BanterLore has confirmed the person behind this creator profile. It appears beside your display name and username across the app.",
        "Monthly verification stays active while the subscription is paid. Your username is locked while the monthly badge is active; your display name can still be changed. If payment lapses, the badge is removed and you can buy again.",
        "Permanent verification is a one-time purchase with no renewal. It boosts you straight into monetization: 30 days after your permanent badge is approved you are eligible to join monetization, without needing 100,000 organic views in 90 days, 5,000 lifetime followers and 50 subscribers in 90 days. Your dashboard counts the 30 days down for you.",
        "Before you buy: your username/handle should match the name on your ID. With a permanent badge your handle never changes — the only exception is an approved account transfer with a new ID review. If your handle does not match your ID, change it in Settings first; an administrator checks the handle against your ID during review and a mismatch can delay or stop approval.",
        "How buying works: choose a tier and tap Purchase, check the display name and username from your profile, upload a clear government ID, then pay securely with Paystack. Your application then shows as Under review on your dashboard until an administrator approves it.",
        "Your ID is stored privately and is only used to confirm your identity. If the ID is unclear, an administrator can ask you to upload a new one; if the application is not approved, the dashboard card explains why and lets you apply again.",
        "Prices are set by BanterLore and shown in your currency where a rate is available. Payment is charged in Kenyan shillings (KSh) through Paystack, and the exact KSh amount is always shown before you pay."
    )

    /**
     * Warning shown before Purchase and again on Upload details. The
     * handle should match the ID because a permanent handle never
     * changes (approved account transfer with new ID review excepted).
     */
    fun handleIdWarning(plan: String?, username: String?): String {
        val handle = username?.trim()?.removePrefix("@")?.takeIf { it.isNotBlank() }
        val shown = if (handle == null) "your username/handle" else "@$handle"
        return if (plan?.trim()?.lowercase() == "permanent") {
            "Check $shown matches the name on your ID before you continue. " +
                "With a permanent badge your handle never changes — the only exception " +
                "is an approved account transfer with a new ID review. If it does not " +
                "match your ID, change it in Settings first. An administrator checks " +
                "your handle against your ID, and a mismatch can delay or stop approval."
        } else {
            "Check $shown matches the name on your ID before you continue. " +
                "Your username is locked while a monthly badge is active, and an " +
                "administrator checks your handle against your ID during review."
        }
    }

    /** Permanent-badge monetization countdown title (dashboard). */
    fun permanentCountdownTitle(
        daysRemaining: Int?, eligibleNow: Boolean, countdownComplete: Boolean
    ): String = when {
        eligibleNow -> "Monetization unlocked"
        countdownComplete -> "30 days complete — final check"
        daysRemaining == 1 -> "1 day to monetization"
        daysRemaining != null -> "$daysRemaining days to monetization"
        else -> "Your 30-day boost to monetization"
    }

    fun permanentCountdownMessage(
        daysRemaining: Int?, waitDays: Int, eligibleAt: String?,
        eligibleNow: Boolean, countdownComplete: Boolean
    ): String {
        val wait = if (waitDays > 0) waitDays else 30
        val date = eligibleAt?.take(10)?.takeIf { it.isNotBlank() }
        return when {
            eligibleNow ->
                "Your permanent badge boosted you into monetization — you did not " +
                    "need 100,000 views, 5,000 followers or 50 subscribers. " +
                    "Content monetization is active on your account."
            countdownComplete ->
                "Your $wait days with a permanent badge are complete, so you are " +
                    "eligible to join monetization. A final identity/payment check " +
                    "is still pending — no need to reach the standard view, follower " +
                    "or subscriber thresholds."
            else ->
                "Your permanent badge boosts you straight into monetization — no " +
                    "100,000 organic views, 5,000 followers or 50 subscribers needed. " +
                    "You become eligible $wait days after your badge was approved" +
                    (if (date != null) " (on $date)" else "") +
                    (if (daysRemaining != null) " — $daysRemaining day" +
                        (if (daysRemaining == 1) "" else "s") + " to go." else ".")
        }
    }

    fun permanentCountdownFraction(daysElapsed: Int?, waitDays: Int): Float {
        val wait = if (waitDays > 0) waitDays else 30
        return ((daysElapsed ?: 0).toFloat() / wait).coerceIn(0f, 1f)
    }

    // ---------------------------------------------------------------- invite

    fun inviteTarget(serverTarget: Int?): Int =
        serverTarget?.takeIf { it > 0 } ?: FALLBACK_TARGET_INVITES

    fun inviteQualified(referralCount: Int, target: Int): Boolean =
        referralCount >= inviteTarget(target)

    /** The one progress wording used everywhere. */
    fun inviteProgressText(referralCount: Int, target: Int): String {
        val goal = inviteTarget(target)
        val count = referralCount.coerceAtLeast(0)
        return if (count >= goal) "$count/$goal counted invites — qualified"
        else "$count/$goal counted invites to qualify"
    }

    fun inviteProgressFraction(referralCount: Int, target: Int): Float =
        (referralCount.coerceAtLeast(0).toFloat() / inviteTarget(target)).coerceIn(0f, 1f)

    /** Long-form Invite & Win information tucked behind the Read button. */
    fun inviteReadInfo(target: Int): List<String> {
        val goal = inviteTarget(target)
        return listOf(
            "Invite & Win is a monthly referral-rewards leaderboard. Invite people who are new to BanterLore with your personal invite link. You need at least $goal counted invites in the month to qualify for the leaderboard.",
            "An invite counts when a first-time install creates a new BanterLore account on that device and passes the app's integrity checks. One invite counts per device and per account: deleting and reinstalling the app, making another account on the same phone, existing accounts and inviting yourself do not count again. No first post is required.",
            "To spot duplicates we use a hashed device signal (never your phone number, IMEI or raw device ID), stored salted on the server only for Invite & Win checks.",
            "Qualified creators are ranked only by how many counted invites they brought in that month. The dashboard lists the Top 5, and the Top 100 button shows ranks 1–100. If creators tie on counted invites, whoever reached that total first ranks higher, so exactly the Top 5 earn rewards.",
            "At the end of the month, the Top 5 earn referral rewards by rank: KSh 18,000 for rank 1, KSh 13,000 for rank 2, KSh 9,000 for rank 3, and KSh 5,000 each for ranks 4 and 5. Rewards are credited to each creator's monetization balance in the app — the credited amount is shown on the dashboard and in monetization. There is no separate Invite & Win withdrawal.",
            "Keep sharing your link after you qualify: more counted invites can move you up the monthly ranking before the month ends."
        )
    }

    // ---------------------------------------------------------------- money

    /** Display currency resolved from `get_currency_display_config`. */
    data class DisplayCurrency(
        val code: String,
        val symbol: String,
        val minorUnits: Int,
        val ratePerUsd: Double?,
        val kesPerUsd: Double?
    )

    /**
     * Display text for a KES base amount. Converts only when the server
     * sent both rates; otherwise fails closed to the exact KSh amount.
     */
    fun formatKesDisplay(amountKes: Double, currency: DisplayCurrency?): String {
        if (!amountKes.isFinite()) return "KSh —"
        val code = currency?.code?.trim()?.uppercase().orEmpty()
        if (currency == null || code.isBlank() || code == "KES") return formatKes(amountKes)
        val rate = currency.ratePerUsd
        val kesPerUsd = currency.kesPerUsd
        if (rate == null || rate <= 0.0 || kesPerUsd == null || kesPerUsd <= 0.0) {
            return formatKes(amountKes)
        }
        val converted = round(amountKes / kesPerUsd * rate * 100.0) / 100.0
        val digits = currency.minorUnits.coerceIn(0, 3)
        val symbol = currency.symbol.trim().ifBlank { code }
        return "$symbol " + String.format(Locale.US, "%,.${digits}f", converted)
    }

    fun formatKes(amountKes: Double): String =
        if (amountKes.isFinite() && amountKes == round(amountKes)) {
            "KSh " + String.format(Locale.US, "%,d", round(amountKes).toLong())
        } else {
            "KSh " + String.format(Locale.US, "%,.2f", amountKes)
        }

    /** Charge disclosure shown beside every displayed price. */
    fun chargeNote(amountKes: Double): String =
        "Charged in ${formatKes(amountKes)} via Paystack"
}
