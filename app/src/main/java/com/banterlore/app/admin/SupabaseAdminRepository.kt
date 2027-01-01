package com.banterlore.app.admin

import android.content.Context
import com.banterlore.app.network.NativeSupabaseApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

class SupabaseAdminRepository(context: Context) {
    private val api = NativeSupabaseApi(context)

    suspend fun verifyAdminAccess(): Boolean = withContext(Dispatchers.IO) {
        val uid = api.currentUserId()
        if (uid.isNullOrBlank() || !api.isAuthenticated()) return@withContext false
        val response = api.get("user_roles?select=role&user_id=eq.$uid&limit=10")
        if (!response.ok) return@withContext false
        val roles = NativeSupabaseApi.parseJsonArray(response.body)
        (0 until roles.length()).any { index ->
            val role = roles.optJSONObject(index)?.optString("role", "")?.lowercase().orEmpty()
            role == "admin" || role == "super_admin" || role == "finance_admin"
        }
    }

    fun verifyAdminAccessBlocking(): Boolean = runBlocking(Dispatchers.IO) { verifyAdminAccess() }

    private suspend fun adminAction(action: String, payload: JSONObject = JSONObject()): Result<Unit> =
        withContext(Dispatchers.IO) {
            if (!verifyAdminAccess()) {
                return@withContext Result.failure(IllegalAccessException("Administrator privileges required."))
            }
            payload.put("action", action)
            val response = api.invokeEdgeFunction("admin-mobile-api", payload)
            responseResult(response, "Administrator action failed")
        }

    private fun responseResult(response: com.banterlore.app.network.ApiResponse, fallback: String): Result<Unit> {
        if (!response.ok) {
            return Result.failure(IllegalStateException(
                NativeSupabaseApi.extractErrorMessage(response.body, "$fallback (HTTP ${response.code})")
            ))
        }
        val body = runCatching { JSONObject(response.body) }.getOrNull()
            ?: return Result.failure(IllegalStateException("The server returned an invalid response."))
        if (!body.optBoolean("success", false)) {
            return Result.failure(IllegalStateException(body.optString("error").ifBlank { fallback }))
        }
        return Result.success(Unit)
    }

    suspend fun loadSnapshot(): Result<AdminSnapshot> = withContext(Dispatchers.IO) {
        if (!verifyAdminAccess()) {
            return@withContext Result.failure(IllegalAccessException("Administrator privileges required."))
        }
        try {
            val response = api.invokeEdgeFunction("admin-mobile-api", JSONObject().put("action", "snapshot"))
            if (!response.ok) {
                return@withContext Result.failure(IllegalStateException(
                    NativeSupabaseApi.extractErrorMessage(response.body, "Could not load Admin Center")
                ))
            }
            val root = JSONObject(response.body)
            if (!root.optBoolean("success", false)) {
                return@withContext Result.failure(IllegalStateException(root.optString("error", "Could not load Admin Center")))
            }
            val data = root.optJSONObject("data")
                ?: return@withContext Result.failure(IllegalStateException("Admin snapshot is missing."))
            Result.success(parseSnapshot(data))
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    private fun parseSnapshot(data: JSONObject): AdminSnapshot {
        fun array(name: String) = data.optJSONArray(name) ?: JSONArray()
        val users = mutableListOf<AdminUserRow>()
        val userRows = array("users")
        for (i in 0 until userRows.length()) {
            val row = userRows.optJSONObject(i) ?: continue
            val rolesJson = row.optJSONArray("roles") ?: JSONArray()
            val roles = (0 until rolesJson.length()).mapNotNull { rolesJson.optString(it).takeIf(String::isNotBlank) }
            users.add(AdminUserRow(
                userId = row.optString("userId"),
                username = row.optString("username"),
                displayName = row.optString("displayName", "BanterLore Member"),
                avatarUrl = row.optString("avatarUrl").takeIf { it.isNotBlank() && it != "null" },
                isVerified = row.optBoolean("isVerified"),
                isBurned = row.optBoolean("isBurned"),
                roles = roles
            ))
        }

        val reports = mutableListOf<AdminReportRow>()
        val reportRows = array("reports")
        for (i in 0 until reportRows.length()) {
            val row = reportRows.optJSONObject(i) ?: continue
            reports.add(AdminReportRow(
                id = row.optString("id"),
                contentType = row.optString("contentType", "post"),
                targetId = row.optString("targetId"),
                reason = row.optString("reason", "Content requires review"),
                status = row.optString("status", "review"),
                createdAt = row.optString("createdAt"),
                previewCaption = row.optString("previewCaption"),
                previewMediaUrl = row.optString("previewMediaUrl").takeIf { it.isNotBlank() && it != "null" }
            ))
        }

        val posts = mutableListOf<AdminPostRow>()
        val postRows = array("posts")
        for (i in 0 until postRows.length()) {
            val row = postRows.optJSONObject(i) ?: continue
            posts.add(AdminPostRow(
                id = row.optString("id"),
                userId = row.optString("userId"),
                postType = row.optString("postType", "post"),
                caption = row.optString("caption"),
                mediaUrl = row.optString("mediaUrl").takeIf { it.isNotBlank() && it != "null" },
                moderationStatus = row.optString("moderationStatus", "active"),
                viewsCount = row.optLong("viewsCount"),
                createdAt = row.optString("createdAt")
            ))
        }

        val songs = mutableListOf<AdminSongRow>()
        val songRows = array("songs")
        for (i in 0 until songRows.length()) {
            val row = songRows.optJSONObject(i) ?: continue
            songs.add(AdminSongRow(
                id = row.optString("id"),
                userId = row.optString("userId"),
                title = row.optString("title", "Untitled"),
                artistName = row.optString("artistName", "Artist"),
                audioUrl = row.optString("audioUrl"),
                coverUrl = row.optString("coverUrl").takeIf { it.isNotBlank() && it != "null" },
                isActive = row.optBoolean("isActive"),
                playCount = row.optLong("playCount")
            ))
        }

        val lives = mutableListOf<AdminLiveRow>()
        val liveRows = array("lives")
        for (i in 0 until liveRows.length()) {
            val row = liveRows.optJSONObject(i) ?: continue
            lives.add(AdminLiveRow(
                id = row.optString("id"),
                hostId = row.optString("hostId"),
                title = row.optString("title", "Live Stream"),
                status = row.optString("status", "live"),
                viewerCount = row.optInt("viewerCount"),
                startedAt = row.optString("startedAt")
            ))
        }

        val verifications = mutableListOf<AdminVerificationRow>()
        val verificationRows = array("verifications")
        for (i in 0 until verificationRows.length()) {
            val row = verificationRows.optJSONObject(i) ?: continue
            verifications.add(AdminVerificationRow(
                id = row.optString("id"),
                userId = row.optString("userId"),
                displayName = row.optString("displayName"),
                reason = row.optString("reason"),
                status = row.optString("status", "pending"),
                createdAt = row.optString("createdAt")
            ))
        }

        val payouts = mutableListOf<AdminWithdrawalRow>()
        val payoutRows = array("withdrawals")
        for (i in 0 until payoutRows.length()) {
            val row = payoutRows.optJSONObject(i) ?: continue
            payouts.add(AdminWithdrawalRow(
                id = row.optString("id"),
                userId = row.optString("userId"),
                amount = row.optDouble("amount"),
                currencyCode = row.optString("currencyCode", "USD"),
                payoutMethod = row.optString("payoutMethod", "mpesa"),
                destination = row.optString("destination"),
                status = row.optString("status", "pending"),
                createdAt = row.optString("createdAt")
            ))
        }

        val metricJson = data.optJSONObject("metrics") ?: JSONObject()
        val metrics = AdminMetrics(
            totalUsers = metricJson.optLong("totalUsers"),
            newUsers7d = metricJson.optLong("newUsers7d"),
            totalPosts = metricJson.optLong("totalPosts"),
            totalSongs = metricJson.optLong("totalSongs"),
            activeLives = metricJson.optLong("activeLives"),
            pendingVerifications = metricJson.optLong("pendingVerifications"),
            pendingPayouts = metricJson.optLong("pendingPayouts"),
            burnedUsers = metricJson.optLong("burnedUsers"),
            flaggedPosts = metricJson.optLong("flaggedPosts"),
            activeInviteCampaigns = metricJson.optLong("activeInviteCampaigns"),
            draftInviteCampaigns = metricJson.optLong("draftInviteCampaigns"),
            inviteAttributions = metricJson.optLong("inviteAttributions"),
            creditedInvites = metricJson.optLong("creditedInvites"),
            pendingInviteWinners = metricJson.optLong("pendingInviteWinners"),
            paidPermanentBadges = metricJson.optLong("paidPermanentBadges"),
            pendingBadgeOrders = metricJson.optLong("pendingBadgeOrders"),
            activeBadgeSubscriptions = metricJson.optLong("activeBadgeSubscriptions"),
            pendingBadgeIdentityReviews = metricJson.optLong("pendingBadgeIdentityReviews"),
            permanentBadgeRevenueKes = metricJson.optDouble("permanentBadgeRevenueKes"),
            subscriptionBadgeRevenueKes = metricJson.optDouble("subscriptionBadgeRevenueKes"),
            invitePrizesPaidKes = metricJson.optDouble("invitePrizesPaidKes")
        )

        return AdminSnapshot(
            reports = reports,
            users = users,
            appeals = emptyList(),
            verifications = verifications,
            withdrawals = payouts,
            posts = posts,
            songs = songs,
            lives = lives,
            tickets = emptyList(),
            blockedKeywords = emptyList(),
            metrics = metrics
        )
    }


    private suspend fun currencyAdminAction(payload: JSONObject): Result<JSONObject> = withContext(Dispatchers.IO) {
        if (!verifyAdminAccess()) return@withContext Result.failure(IllegalAccessException("Administrator privileges required."))
        val response = api.invokeEdgeFunction("currency-admin", payload)
        if (!response.ok) return@withContext Result.failure(IllegalStateException(
            NativeSupabaseApi.extractErrorMessage(response.body, "Currency administration failed")
        ))
        runCatching {
            val root = JSONObject(response.body)
            if (!root.optBoolean("success", false)) throw IllegalStateException(root.optString("error", "Currency administration failed"))
            root.optJSONObject("data") ?: JSONObject()
        }
    }

    suspend fun loadCurrencyConfiguration(): Result<JSONObject> =
        currencyAdminAction(JSONObject().put("action", "snapshot"))

    suspend fun updateExchangeRate(
        currencyCode: String, referenceRate: String, configuredRate: String,
        source: String, effectiveAt: String, reason: String
    ): Result<JSONObject> = currencyAdminAction(JSONObject()
        .put("action", "update_rate").put("currency_code", currencyCode.trim().uppercase())
        .put("reference_rate", referenceRate).put("configured_rate", configuredRate)
        .put("source", source.trim()).put("effective_at", effectiveAt.trim())
        .put("reason", reason.trim()).put("finance_confirmation", true))

    /** Super-admin only server-side (admin_adjust_exchange_rate via currency-admin). */
    suspend fun adjustExchangeRate(
        currencyCode: String, adjustmentPercent: String, reason: String
    ): Result<JSONObject> = currencyAdminAction(JSONObject()
        .put("action", "adjust_exchange_rate").put("currency_code", currencyCode.trim().uppercase())
        .put("adjustment_percent", adjustmentPercent.toBigDecimalOrNull() ?: adjustmentPercent.trim())
        .put("reason", reason.trim()).put("finance_confirmation", true))

    suspend fun updateWithdrawalMinimum(
        countryCode: String, currencyCode: String, minimum: String, payoutEnabled: Boolean, reason: String
    ): Result<JSONObject> = currencyAdminAction(JSONObject()
        .put("action", "set_minimum").put("country_code", countryCode.trim().uppercase())
        .put("currency_code", currencyCode.trim().uppercase()).put("minimum", minimum)
        .put("payout_enabled", payoutEnabled).put("reason", reason.trim()).put("finance_confirmation", true))

    suspend fun setCurrencyActive(currencyCode: String, active: Boolean, reason: String): Result<JSONObject> =
        currencyAdminAction(JSONObject().put("action", "set_currency_status")
            .put("currency_code", currencyCode.trim().uppercase()).put("is_active", active)
            .put("reason", reason.trim()).put("finance_confirmation", true))

    suspend fun addSupportedCountry(countryCode: String, currencyCode: String, reason: String): Result<JSONObject> =
        currencyAdminAction(JSONObject().put("action", "add_country")
            .put("country_code", countryCode.trim().uppercase()).put("currency_code", currencyCode.trim().uppercase())
            .put("reason", reason.trim()).put("finance_confirmation", true))

    suspend fun addSupportedCurrency(
        currencyCode: String, currencyName: String, symbol: String, minorUnits: Int, reason: String
    ): Result<JSONObject> = currencyAdminAction(JSONObject()
        .put("action", "add_currency").put("currency_code", currencyCode.trim().uppercase())
        .put("currency_name", currencyName.trim()).put("symbol", symbol.trim())
        .put("minor_units", minorUnits).put("reason", reason.trim()).put("finance_confirmation", true))

    suspend fun updateFinancialPolicy(
        universalWithdrawalLock: Boolean, minimumWithdrawalUsd: String, reason: String
    ): Result<JSONObject> = currencyAdminAction(JSONObject()
        .put("action", "set_policy").put("universal_withdrawal_lock", universalWithdrawalLock)
        .put("minimum_withdrawal_usd", minimumWithdrawalUsd.trim())
        .put("reason", reason.trim()).put("finance_confirmation", true))

    fun buildAiSnapshotJson(snapshot: AdminSnapshot): String {
        val json = JSONObject()
        json.put("platform_metrics", JSONObject()
            .put("total_users", snapshot.metrics.totalUsers)
            .put("new_users_last_7_days", snapshot.metrics.newUsers7d)
            .put("total_posts", snapshot.metrics.totalPosts)
            .put("total_releases", snapshot.metrics.totalSongs)
            .put("active_livestreams", snapshot.metrics.activeLives)
            .put("pending_verifications", snapshot.metrics.pendingVerifications)
            .put("pending_creator_payouts", snapshot.metrics.pendingPayouts)
            .put("flagged_posts", snapshot.metrics.flaggedPosts))
        json.put("pending_safety_review", JSONArray().apply {
            snapshot.reports.take(15).forEach { report ->
                put(JSONObject().put("id", report.id).put("postId", report.targetId)
                    .put("reason", report.reason.take(120)).put("status", report.status))
            }
        })
        json.put("pending_verifications", JSONArray().apply {
            snapshot.verifications.filter { it.status == "pending" }.take(10).forEach { verification ->
                put(JSONObject().put("id", verification.id).put("userId", verification.userId)
                    .put("name", verification.displayName))
            }
        })
        json.put("pending_payouts", JSONArray().apply {
            snapshot.withdrawals.filter { it.status == "pending" }.take(10).forEach { payout ->
                put(JSONObject().put("id", payout.id).put("userId", payout.userId)
                    .put("amount", payout.amount).put("currencyCode", payout.currencyCode).put("method", payout.payoutMethod))
            }
        })
        json.put("live_streams", JSONArray().apply {
            snapshot.lives.take(10).forEach { live ->
                put(JSONObject().put("id", live.id).put("title", live.title).put("viewers", live.viewerCount))
            }
        })
        json.put("recent_posts", JSONArray().apply {
            snapshot.posts.take(12).forEach { post ->
                put(JSONObject().put("id", post.id).put("caption", post.caption.take(100))
                    .put("status", post.moderationStatus))
            }
        })
        json.put("recent_releases", JSONArray().apply {
            snapshot.songs.take(12).forEach { song ->
                put(JSONObject().put("id", song.id).put("title", song.title)
                    .put("artist", song.artistName).put("active", song.isActive))
            }
        })
        json.put("burned_accounts", snapshot.metrics.burnedUsers)
        json.put("invite_campaigns_active", snapshot.metrics.activeInviteCampaigns)
        json.put("invite_attributions", snapshot.metrics.inviteAttributions)
        json.put("credited_invites", snapshot.metrics.creditedInvites)
        json.put("pending_invite_winners", snapshot.metrics.pendingInviteWinners)
        json.put("invite_prizes_paid_kes", snapshot.metrics.invitePrizesPaidKes)
        json.put("permanent_badges_sold", snapshot.metrics.paidPermanentBadges)
        json.put("active_badge_subscriptions", snapshot.metrics.activeBadgeSubscriptions)
        json.put("pending_badge_identity_reviews", snapshot.metrics.pendingBadgeIdentityReviews)
        json.put("permanent_badge_revenue_kes", snapshot.metrics.permanentBadgeRevenueKes)
        json.put("subscription_badge_revenue_kes", snapshot.metrics.subscriptionBadgeRevenueKes)
        return json.toString()
    }

// =====================================================================
    // Algorithm settings (weights / cold-start / boost / kill switch / pin).
    // RPC names are tried in order and only a "function not found" style
    // failure moves to the next candidate, so the tab works against the
    // backend contract without hard-failing before it is deployed.
    // =====================================================================

    private fun isRpcMissing(code: Int, body: String): Boolean =
        code == 404 || code == 400 ||
            body.contains("PGRST202") || body.contains("PGRST204") ||
            body.contains("Could not find the function")

    suspend fun loadAlgorithmSettings(): Result<JSONObject> = withContext(Dispatchers.IO) {
        if (!verifyAdminAccess()) {
            return@withContext Result.failure(IllegalAccessException("Administrator privileges required."))
        }
        val candidates = listOf(
            "get_algorithm_settings",
            "admin_get_algorithm_settings",
            "get_admin_algorithm_settings",
            "algorithm_settings"
        )
        var lastError = "Algorithm settings are not available yet."
        for (name in candidates) {
            val response = api.rpc(name, JSONObject())
            if (response.ok) {
                val parsed = parseAlgorithmSettings(response.body)
                if (parsed != null) return@withContext Result.success(parsed)
                lastError = "Algorithm settings returned an unexpected shape."
                continue
            }
            if (!isRpcMissing(response.code, response.body)) {
                lastError = NativeSupabaseApi.extractErrorMessage(
                    response.body, "Could not load algorithm settings (HTTP ${response.code})"
                )
                return@withContext Result.failure(IllegalStateException(lastError))
            }
        }
        // Last resort: a settings table readable by admins.
        val table = api.get("algorithm_settings?select=*&limit=1")
        if (table.ok) {
            parseAlgorithmSettings(table.body)?.let { return@withContext Result.success(it) }
        }
        Result.failure(IllegalStateException(lastError))
    }

    private fun parseAlgorithmSettings(body: String): JSONObject? {
        val clean = body.trim()
        if (clean.isEmpty() || clean == "null") return null
        return try {
            when {
                clean.startsWith("{") -> {
                    val obj = JSONObject(clean)
                    obj.optJSONObject("settings")
                        ?: obj.optJSONObject("data")
                        ?: obj
                }
                clean.startsWith("[") -> JSONArray(clean).optJSONObject(0)
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun updateAlgorithmSettings(settings: JSONObject): Result<Unit> = withContext(Dispatchers.IO) {
        if (!verifyAdminAccess()) {
            return@withContext Result.failure(IllegalAccessException("Administrator privileges required."))
        }
        val names = listOf(
            "update_algorithm_settings",
            "admin_update_algorithm_settings",
            "set_algorithm_settings",
            "admin_set_algorithm_settings"
        )
        var lastError = "Algorithm settings update is not available yet."
        for (name in names) {
            val payloads = listOf(
                JSONObject().put("p_settings", settings),
                JSONObject().put("settings", settings),
                settings
            )
            for (payload in payloads) {
                val response = api.rpc(name, payload)
                if (response.ok) return@withContext Result.success(Unit)
                if (!isRpcMissing(response.code, response.body)) {
                    lastError = NativeSupabaseApi.extractErrorMessage(
                        response.body, "Could not save algorithm settings (HTTP ${response.code})"
                    )
                    return@withContext Result.failure(IllegalStateException(lastError))
                }
            }
        }
        Result.failure(IllegalStateException(lastError))
    }

    suspend fun setPostPinned(postId: String, pinned: Boolean): Result<Unit> =
        algorithmPostAction(
            names = listOf("admin_pin_post", "pin_post", "admin_set_post_pinned", "set_post_pinned"),
            postId = postId,
            flagKeys = listOf("p_pinned", "pinned"),
            flagValue = pinned,
            fallbackMessage = "Pin is not available yet."
        )

    suspend fun setPostBoosted(postId: String, boosted: Boolean): Result<Unit> =
        algorithmPostAction(
            names = listOf("admin_boost_post", "boost_post", "admin_set_post_boosted", "set_post_boosted"),
            postId = postId,
            flagKeys = listOf("p_boosted", "boosted"),
            flagValue = boosted,
            fallbackMessage = "Boost is not available yet."
        )

    private suspend fun algorithmPostAction(
        names: List<String>,
        postId: String,
        flagKeys: List<String>,
        flagValue: Boolean,
        fallbackMessage: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (postId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Enter a post ID first."))
        }
        if (!verifyAdminAccess()) {
            return@withContext Result.failure(IllegalAccessException("Administrator privileges required."))
        }
        var lastError = fallbackMessage
        for (name in names) {
            for (flagKey in flagKeys) {
                val idKey = if (flagKey.startsWith("p_")) "p_post_id" else "post_id"
                val response = api.rpc(name, JSONObject().put(idKey, postId).put(flagKey, flagValue))
                if (response.ok) return@withContext Result.success(Unit)
                if (!isRpcMissing(response.code, response.body)) {
                    lastError = NativeSupabaseApi.extractErrorMessage(
                        response.body, "Admin action failed (HTTP ${response.code})"
                    )
                    return@withContext Result.failure(IllegalStateException(lastError))
                }
            }
        }
        Result.failure(IllegalStateException(lastError))
    }

    suspend fun moderatePost(postId: String, action: String): Result<Unit> {
        if (action == "delete") return deleteContent(postId, "post")
        if (action == "restore") return clearSafetyFlag(postId)
        val status = if (action == "blur") "blurred" else "active"
        return adminAction("set_post_status", JSONObject().put("postId", postId).put("status", status))
    }

    suspend fun clearSafetyFlag(postId: String): Result<Unit> =
        adminAction("clear_safety_flag", JSONObject().put("postId", postId))

    suspend fun moderateSong(songId: String, action: String): Result<Unit> {
        if (action == "delete") return deleteContent(songId, "song")
        return adminAction("set_song_status", JSONObject()
            .put("songId", songId).put("active", action != "hold"))
    }

    private suspend fun deleteContent(contentId: String, contentType: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            if (!verifyAdminAccess()) {
                return@withContext Result.failure(IllegalAccessException("Administrator privileges required."))
            }
            val response = api.invokeEdgeFunction("delete-post", JSONObject()
                .put("action", "delete").put("postId", contentId).put("contentType", contentType))
            responseResult(response, "Content deletion failed")
        }

    suspend fun setBurnStatus(userId: String, burn: Boolean, reason: String): Result<Unit> =
        adminAction(if (burn) "burn_user" else "unburn_user",
            JSONObject().put("userId", userId).put("reason", reason))

    suspend fun setVerificationBadge(
        userId: String,
        grant: Boolean,
        requestId: String? = null,
        badgeType: String = "verified"
    ): Result<Unit> =
        adminAction("set_verification", JSONObject()
            .put("userId", userId).put("grant", grant)
            .put("requestId", requestId.orEmpty()).put("badgeType", badgeType))

    suspend fun updateWithdrawal(id: String, approve: Boolean): Result<Unit> =
        adminAction("set_payout_status", JSONObject()
            .put("payoutId", id).put("status", if (approve) "approved" else "rejected"))

    suspend fun endLiveStream(streamId: String): Result<Unit> =
        adminAction("end_live", JSONObject().put("streamId", streamId))

    suspend fun endAllLiveStreams(): Result<Unit> = adminAction("end_all_live")

    suspend fun executeAiAction(action: AiProposedAction): Result<String> {
        val targetId = action.targetId.trim()
        // AI Co-Admin gate (gaps migration): server pre-audit BEFORE any
        // execution. Gate defaults DISABLED; if the RPC refuses (gate off,
        // not super-admin, action not allowlisted) nothing executes.
        val auditAction = when (action.actionType) {
            "end_livestream" -> "end_live"
            else -> action.actionType
        }
        val auditReason = action.reason.trim().ifBlank { action.label.trim() }
            .ifBlank { "AI Co-Admin proposed action" }
        val audit = api.rpc("admin_log_ai_coadmin_action", JSONObject()
            .put("p_action", auditAction)
            .put("p_target_type", "ai_coadmin")
            .put("p_target_id", targetId)
            .put("p_reason", if (auditReason.length >= 8) auditReason else "AI Co-Admin: $auditReason")
            .put("p_payload", JSONObject().put("label", action.label).put("riskLevel", action.riskLevel)))
        if (!audit.ok) {
            return Result.failure(IllegalStateException(
                NativeSupabaseApi.extractErrorMessage(audit.body, "AI Co-Admin action refused (HTTP ${audit.code})")))
        }
        return when (action.actionType) {
            "end_livestream" -> endLiveStream(targetId).map { "Ended live stream ${action.targetLabel}" }
            "end_all_live_streams" -> endAllLiveStreams().map { "Ended all active livestreams" }
            "delete_song" -> moderateSong(targetId, "delete").map { "Deleted release ${action.targetLabel}" }
            "hold_song" -> moderateSong(targetId, "hold").map { "Placed release ${action.targetLabel} on hold" }
            "approve_song" -> moderateSong(targetId, "approve").map { "Approved release ${action.targetLabel}" }
            "delete_post" -> moderatePost(targetId, "delete").map { "Deleted post ${action.targetLabel}" }
            "blur_post" -> moderatePost(targetId, "blur").map { "Blurred post ${action.targetLabel}" }
            "restore_post" -> moderatePost(targetId, "restore").map { "Restored post ${action.targetLabel}" }
            "clear_safety_flag" -> clearSafetyFlag(targetId).map { "Cleared safety flag for ${action.targetLabel}" }
            "burn_user" -> setBurnStatus(targetId, true, action.reason).map { "Burned user ${action.targetLabel}" }
            "grant_verification", "revoke_verification" ->
                setVerificationBadge(targetId, action.actionType == "grant_verification")
                    .map { if (action.actionType == "grant_verification") "Granted verification" else "Revoked verification" }
            else -> Result.failure(IllegalArgumentException("This AI action is not available in the mobile Admin Center."))
        }
    }
}
