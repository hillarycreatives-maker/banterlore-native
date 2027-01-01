package com.banterlore.app.utils

/**
 * Single client-side reading of a `verification_badges` row, shared by the
 * creator dashboard and the verification purchase screen so the two can
 * never disagree about whether the signed-in creator already holds a badge.
 *
 * Backend truth (migration 20270101190000_verify_both_backend.sql):
 * a badge is held while its row exists with status 'active' and
 * (expires_at IS NULL OR expires_at > now()). That covers every holder:
 *   - the 11 legacy holders (entitlement_type 'legacy', no expiry),
 *   - manually/admin-granted badges (default to 'legacy', no expiry;
 *     an admin may also grant 'monthly' with an expiry, or 'permanent'),
 *   - purchased monthly badges (expires_at in the future),
 *   - purchased permanent badges (no expiry).
 * Removal sets status 'revoked' (the row is kept for history) and a lapsed
 * monthly badge becomes 'expired' / passes its expires_at — in both cases
 * the holder no longer counts as verified and buying becomes available
 * again. Entitlement type therefore never decides *whether* a badge is
 * held, only how it is labelled.
 */
object VerificationBadgeState {

    /**
     * @param status row status; null/blank means the pre-status-column
     *   fallback query was used, so expiry alone decides (the old schema
     *   deleted revoked rows instead of marking them).
     * @param expiresAtMs parsed expires_at, or null for no expiry
     *   (legacy, manual and permanent badges).
     */
    fun isActive(status: String?, expiresAtMs: Long?, nowMs: Long): Boolean {
        val normalizedStatus = status?.trim()?.lowercase().orEmpty()
        if (normalizedStatus.isNotEmpty() && normalizedStatus != "active") return false
        if (expiresAtMs != null && expiresAtMs <= nowMs) return false
        return true
    }

    /**
     * Existing already-have-a-badge copy (same wording as the web
     * BadgePurchaseCard): legacy/manual holders get the plain message,
     * purchased holders get their plan named.
     */
    fun alreadyHaveMessage(entitlementType: String?): String =
        when (entitlementType?.trim()?.lowercase()) {
            "monthly" -> "You have a monthly verification badge."
            "permanent" -> "You have a permanent verification badge."
            else -> "You have a verification badge."
        }

    /** Label for the held badge on the verification screen. */
    fun heldBadgeLabel(entitlementType: String?): String =
        when (entitlementType?.trim()?.lowercase()) {
            "monthly" -> "Monthly verification"
            "permanent" -> "Permanent verification"
            else -> "Verification badge"
        }

    /**
     * Parse a PostgREST timestamptz value. Accepts both the 'Z' form and
     * the offset form (e.g. 2027-02-01T00:00:00+00:00) that Instant.parse
     * alone rejects. Returns null for missing/'null'/unparseable values,
     * which callers treat as "no expiry recorded".
     */
    fun parseExpiresAtMs(raw: String?): Long? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() && it != "null" } ?: return null
        runCatching { java.time.Instant.parse(text).toEpochMilli() }.getOrNull()?.let { return it }
        return runCatching { java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()
    }
}
