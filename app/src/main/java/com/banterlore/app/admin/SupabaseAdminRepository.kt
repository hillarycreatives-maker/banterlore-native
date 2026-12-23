package com.banterlore.app.admin

import android.content.Context
import com.banterlore.app.network.NativeSupabaseApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class SupabaseAdminRepository(context: Context) {

    private val api = NativeSupabaseApi(context)

    suspend fun verifyAdminAccess(): Boolean = withContext(Dispatchers.IO) {
        val uid = api.currentUserId()
        if (uid.isNullOrBlank() || !api.isAuthenticated()) return@withContext false
        val res = api.get("user_roles?select=role&user_id=eq.$uid&limit=10")
        if (!res.ok) return@withContext false
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        for (i in 0 until arr.length()) {
            val role = arr.optJSONObject(i)?.optString("role", "")?.lowercase() ?: ""
            if (role == "admin" || role == "super_admin") return@withContext true
        }
        false
    }

    suspend fun loadSnapshot(): Result<AdminSnapshot> = withContext(Dispatchers.IO) {
        if (!verifyAdminAccess()) {
            return@withContext Result.failure(IllegalAccessException("Admin privileges required."))
        }
        try {
            coroutineScope {
                val repDef = async { api.get("content_reports?select=*&order=created_at.desc&limit=60") }
                val burnDef = async { api.get("burned_users?select=user_id,status&status=eq.burned&limit=200") }
                val rolesDef = async { api.get("user_roles?select=user_id,role&limit=200") }
                val usersDef = async { api.get("profiles?select=user_id,username,display_name,avatar_url,is_verified&order=display_name&limit=80") }
                val appealsDef = async { api.get("burn_appeals?select=*&order=created_at.desc&limit=40") }
                val verDef = async { api.get("verification_requests?select=*&order=created_at.desc&limit=40") }
                val withdrawDef = async { api.get("withdrawal_requests?select=*&order=created_at.desc&limit=50") }
                val postsDef = async { api.get("user_posts?select=id,user_id,post_type,caption,media_url,thumbnail_url,moderation_status,views_count,created_at&order=created_at.desc&limit=50") }
                val songsDef = async { api.get("posted_songs?select=id,user_id,title,artist_name,audio_url,cover_url,is_active,play_count&order=created_at.desc&limit=50") }
                val livesDef = async { api.get("live_streams?select=id,host_id,title,status,viewer_count,started_at&order=started_at.desc&limit=30") }
                val ticketsDef = async { api.get("support_tickets?select=id,user_id,subject,status,created_at&order=created_at.desc&limit=40") }
                val kwDef = async { api.get("blocked_keywords?select=keyword&limit=60") }

                val burnedSet = mutableSetOf<String>()
                burnDef.await().let { r ->
                    if (r.ok) {
                        val a = NativeSupabaseApi.parseJsonArray(r.body)
                        for (i in 0 until a.length()) a.optJSONObject(i)?.optString("user_id")?.let { burnedSet.add(it) }
                    }
                }

                val roleMap = HashMap<String, MutableList<String>>()
                rolesDef.await().let { r ->
                    if (r.ok) {
                        val a = NativeSupabaseApi.parseJsonArray(r.body)
                        for (i in 0 until a.length()) {
                            val o = a.optJSONObject(i) ?: continue
                            val uid = o.optString("user_id", "")
                            val role = o.optString("role", "")
                            if (uid.isNotBlank() && role.isNotBlank()) roleMap.getOrPut(uid) { mutableListOf() }.add(role)
                        }
                    }
                }

                val userMap = HashMap<String, String>()
                val users = mutableListOf<AdminUserRow>()
                usersDef.await().let { r ->
                    if (r.ok) {
                        val a = NativeSupabaseApi.parseJsonArray(r.body)
                        for (i in 0 until a.length()) {
                            val o = a.optJSONObject(i) ?: continue
                            val uid = o.optString("user_id", "")
                            if (uid.isBlank()) continue
                            val dn = o.optString("display_name", "").takeIf { it.isNotBlank() && it != "null" }
                                ?: o.optString("username", "").ifBlank { "User" }
                            userMap[uid] = dn
                            users.add(
                                AdminUserRow(
                                    userId = uid,
                                    username = o.optString("username", "").takeIf { it != "null" } ?: "",
                                    displayName = dn,
                                    avatarUrl = o.optString("avatar_url", "").takeIf { it.isNotBlank() && it != "null" },
                                    isVerified = o.optBoolean("is_verified", false),
                                    isBurned = uid in burnedSet,
                                    roles = roleMap[uid]?.distinct() ?: emptyList()
                                )
                            )
                        }
                    }
                }

                val posts = mutableListOf<AdminPostRow>()
                val postById = HashMap<String, AdminPostRow>()
                postsDef.await().let { r ->
                    if (r.ok) {
                        val a = NativeSupabaseApi.parseJsonArray(r.body)
                        for (i in 0 until a.length()) {
                            val o = a.optJSONObject(i) ?: continue
                            val id = o.optString("id", "")
                            if (id.isBlank()) continue
                            val thumb = o.optString("thumbnail_url", "").takeIf { it.isNotBlank() && it != "null" }
                                ?: o.optString("media_url", "").takeIf { it.isNotBlank() && it != "null" }
                            val row = AdminPostRow(
                                id = id,
                                userId = o.optString("user_id", ""),
                                postType = o.optString("post_type", "post"),
                                caption = o.optString("caption", ""),
                                mediaUrl = thumb,
                                moderationStatus = o.optString("moderation_status", "active").takeIf { it.isNotBlank() && it != "null" } ?: "active",
                                viewsCount = o.optLong("views_count", 0L),
                                createdAt = o.optString("created_at", "")
                            )
                            posts.add(row)
                            postById[id] = row
                        }
                    }
                }

                val reports = mutableListOf<AdminReportRow>()
                repDef.await().let { r ->
                    if (r.ok) {
                        val a = NativeSupabaseApi.parseJsonArray(r.body)
                        for (i in 0 until a.length()) {
                            val o = a.optJSONObject(i) ?: continue
                            val targetId = o.optString("target_id", o.optString("post_id", ""))
                            val linkedPost = postById[targetId]
                            reports.add(
                                AdminReportRow(
                                    id = o.optString("id", ""),
                                    contentType = o.optString("content_type", "post"),
                                    targetId = targetId,
                                    reason = o.optString("reason", "Flagged"),
                                    status = o.optString("status", "pending"),
                                    createdAt = o.optString("created_at", ""),
                                    previewCaption = linkedPost?.caption ?: "",
                                    previewMediaUrl = linkedPost?.mediaUrl
                                )
                            )
                        }
                    }
                }

                val appeals = mutableListOf<AdminBurnAppealRow>()
                appealsDef.await().let { r ->
                    if (r.ok) {
                        val a = NativeSupabaseApi.parseJsonArray(r.body)
                        for (i in 0 until a.length()) {
                            val o = a.optJSONObject(i) ?: continue
                            appeals.add(
                                AdminBurnAppealRow(
                                    id = o.optString("id", ""),
                                    userId = o.optString("user_id", ""),
                                    reason = o.optString("reason", o.optString("message", "")),
                                    status = o.optString("status", "pending"),
                                    createdAt = o.optString("created_at", "")
                                )
                            )
                        }
                    }
                }

                val verifications = mutableListOf<AdminVerificationRow>()
                verDef.await().let { r ->
                    if (r.ok) {
                        val a = NativeSupabaseApi.parseJsonArray(r.body)
                        for (i in 0 until a.length()) {
                            val o = a.optJSONObject(i) ?: continue
                            val uid = o.optString("user_id", "")
                            verifications.add(
                                AdminVerificationRow(
                                    id = o.optString("id", ""),
                                    userId = uid,
                                    displayName = userMap[uid] ?: uid.take(8),
                                    reason = o.optString("reason", o.optString("notes", "")),
                                    status = o.optString("status", "pending"),
                                    createdAt = o.optString("created_at", "")
                                )
                            )
                        }
                    }
                }

                val withdrawals = mutableListOf<AdminWithdrawalRow>()
                withdrawDef.await().let { r ->
                    if (r.ok) {
                        val a = NativeSupabaseApi.parseJsonArray(r.body)
                        for (i in 0 until a.length()) {
                            val o = a.optJSONObject(i) ?: continue
                            val details = o.optJSONObject("payout_details")
                            val dest = details?.optString("destination", "") ?: ""
                            withdrawals.add(
                                AdminWithdrawalRow(
                                    id = o.optString("id", ""),
                                    userId = o.optString("user_id", ""),
                                    amountCoins = o.optLong("amount_coins", 0L),
                                    payoutMethod = o.optString("payout_method", "mpesa"),
                                    destination = dest,
                                    status = o.optString("status", "pending"),
                                    createdAt = o.optString("created_at", "")
                                )
                            )
                        }
                    }
                }

                val songs = mutableListOf<AdminSongRow>()
                songsDef.await().let { r ->
                    if (r.ok) {
                        val a = NativeSupabaseApi.parseJsonArray(r.body)
                        for (i in 0 until a.length()) {
                            val o = a.optJSONObject(i) ?: continue
                            songs.add(
                                AdminSongRow(
                                    id = o.optString("id", ""),
                                    userId = o.optString("user_id", ""),
                                    title = o.optString("title", "Untitled"),
                                    artistName = o.optString("artist_name", "Artist"),
                                    audioUrl = o.optString("audio_url", ""),
                                    coverUrl = o.optString("cover_url", "").takeIf { it.isNotBlank() && it != "null" },
                                    isActive = o.optBoolean("is_active", true),
                                    playCount = o.optLong("play_count", 0L)
                                )
                            )
                        }
                    }
                }

                val lives = mutableListOf<AdminLiveRow>()
                livesDef.await().let { r ->
                    if (r.ok) {
                        val a = NativeSupabaseApi.parseJsonArray(r.body)
                        for (i in 0 until a.length()) {
                            val o = a.optJSONObject(i) ?: continue
                            lives.add(
                                AdminLiveRow(
                                    id = o.optString("id", ""),
                                    hostId = o.optString("host_id", ""),
                                    title = o.optString("title", "Live Stream"),
                                    status = o.optString("status", "live"),
                                    viewerCount = o.optInt("viewer_count", 0),
                                    startedAt = o.optString("started_at", "")
                                )
                            )
                        }
                    }
                }

                val tickets = mutableListOf<AdminTicketRow>()
                ticketsDef.await().let { r ->
                    if (r.ok) {
                        val a = NativeSupabaseApi.parseJsonArray(r.body)
                        for (i in 0 until a.length()) {
                            val o = a.optJSONObject(i) ?: continue
                            tickets.add(
                                AdminTicketRow(
                                    id = o.optString("id", ""),
                                    userId = o.optString("user_id", ""),
                                    subject = o.optString("subject", "Support Ticket"),
                                    status = o.optString("status", "open"),
                                    createdAt = o.optString("created_at", "")
                                )
                            )
                        }
                    }
                }

                val keywords = mutableListOf<String>()
                kwDef.await().let { r ->
                    if (r.ok) {
                        val a = NativeSupabaseApi.parseJsonArray(r.body)
                        for (i in 0 until a.length()) {
                            val kw = a.optJSONObject(i)?.optString("keyword", "")?.trim() ?: ""
                            if (kw.isNotBlank()) keywords.add(kw)
                        }
                    }
                }

                Result.success(
                    AdminSnapshot(
                        reports = reports,
                        users = users,
                        appeals = appeals,
                        verifications = verifications,
                        withdrawals = withdrawals,
                        posts = posts,
                        songs = songs,
                        lives = lives,
                        tickets = tickets,
                        blockedKeywords = keywords
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }


    suspend fun loadBadgeAdminOverview(): Result<JSONObject> = withContext(Dispatchers.IO) {
        if (!verifyAdminAccess()) return@withContext Result.failure(IllegalAccessException("Admin privileges required."))
        try {
            val pricing = api.get("badge_pricing_settings?select=permanent_price_kes,monthly_price_kes,monthly_enabled&id=eq.true")
            if (!pricing.ok) throw IllegalStateException(NativeSupabaseApi.extractErrorMessage(pricing.body, "Could not load badge pricing."))
            val applications = api.get("badge_identity_applications?select=id,user_id,legal_name,date_of_birth,handle_at_submission,payment_name,payment_name_match,payment_identity_verified_by_admin,id_document_type,id_document_key,status,submitted_at,reviewer_notes&status=in.(pending,under_review,resubmission_required)&order=submitted_at.asc&limit=100")
            if (!applications.ok) throw IllegalStateException(NativeSupabaseApi.extractErrorMessage(applications.body, "Could not load identity applications."))
            val refunds = api.get("badge_refund_records?select=id,order_id,user_id,paystack_transaction_id,paystack_reference,amount_kes,currency,reason,status,paystack_refund_reference,updated_at&order=updated_at.desc&limit=50")
            if (!refunds.ok) throw IllegalStateException(NativeSupabaseApi.extractErrorMessage(refunds.body, "Could not load badge refund records."))
            Result.success(JSONObject()
                .put("pricing", JSONArray(pricing.body))
                .put("applications", JSONArray(applications.body))
                .put("refunds", JSONArray(refunds.body)))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getBadgeIdentityDocumentUrl(objectKey: String): Result<String> = withContext(Dispatchers.IO) {
        if (!verifyAdminAccess()) return@withContext Result.failure(IllegalAccessException("Admin privileges required."))
        val response = api.invokeEdgeFunction("badge-identity-storage", JSONObject()
            .put("action", "sign-download").put("object_key", objectKey))
        if (!response.ok) return@withContext Result.failure(IllegalStateException(NativeSupabaseApi.extractErrorMessage(response.body, "Could not open identity document.")))
        runCatching {
            JSONObject(response.body).optString("download_url").takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("Private document URL was not returned.")
        }
    }

    suspend fun rejectBadgeIdentityAndRefund(applicationId: String, reason: String): Result<JSONObject> = withContext(Dispatchers.IO) {
        if (!verifyAdminAccess()) return@withContext Result.failure(IllegalAccessException("Admin privileges required."))
        val response = api.invokeEdgeFunction("paystack-badge-webhook", JSONObject()
            .put("action", "admin_reject_and_refund")
            .put("application_id", applicationId)
            .put("reason", reason))
        if (!response.ok) return@withContext Result.failure(IllegalStateException(NativeSupabaseApi.extractErrorMessage(response.body, "Could not reject and refund the badge purchase.")))
        runCatching { JSONObject(response.body) }
    }

    suspend fun reviewBadgeIdentity(applicationId: String, decision: String, notes: String): Result<JSONObject> = withContext(Dispatchers.IO) {
        if (!verifyAdminAccess()) return@withContext Result.failure(IllegalAccessException("Admin privileges required."))
        if (decision !in listOf("approved", "rejected", "resubmission_required")) return@withContext Result.failure(IllegalArgumentException("Invalid identity review decision."))
        val response = api.rpc("badge_admin_review_identity", JSONObject()
            .put("p_application_id", applicationId).put("p_decision", decision).put("p_notes", notes))
        if (!response.ok) return@withContext Result.failure(IllegalStateException(NativeSupabaseApi.extractErrorMessage(response.body, "Could not review identity application.")))
        runCatching { JSONObject(response.body) }
    }

    suspend fun setBadgeMonthlyPrice(priceKes: Double, enabled: Boolean): Result<JSONObject> = withContext(Dispatchers.IO) {
        if (!verifyAdminAccess()) return@withContext Result.failure(IllegalAccessException("Admin privileges required."))
        val response = api.rpc("badge_admin_set_monthly_price", JSONObject()
            .put("p_price_kes", priceKes).put("p_enabled", enabled))
        if (!response.ok) return@withContext Result.failure(IllegalStateException(NativeSupabaseApi.extractErrorMessage(response.body, "Could not update monthly badge pricing.")))
        runCatching { JSONObject(response.body) }
    }

    suspend fun setBadgePermanentPrice(priceKes: Double): Result<JSONObject> = withContext(Dispatchers.IO) {
        if (!verifyAdminAccess()) return@withContext Result.failure(IllegalAccessException("Admin privileges required."))
        val response = api.rpc("badge_admin_set_permanent_price", JSONObject().put("p_price_kes", priceKes))
        if (!response.ok) return@withContext Result.failure(IllegalStateException(NativeSupabaseApi.extractErrorMessage(response.body, "Could not update permanent badge pricing.")))
        runCatching { JSONObject(response.body) }
    }

    suspend fun checkBadgeSystemHealth(): Result<JSONObject> = withContext(Dispatchers.IO) {
        if (!verifyAdminAccess()) return@withContext Result.failure(IllegalAccessException("Admin privileges required."))
        val response = api.invokeEdgeFunction("badge-system-health", JSONObject())
        if (!response.ok) return@withContext Result.failure(IllegalStateException(NativeSupabaseApi.extractErrorMessage(response.body, "Could not check badge system configuration.")))
        runCatching { JSONObject(response.body) }
    }

    suspend fun loadInviteWinOverview(): Result<JSONObject> = withContext(Dispatchers.IO) {
        if (!verifyAdminAccess()) return@withContext Result.failure(IllegalAccessException("Admin privileges required."))
        val response = api.rpc("invite_win_admin_get_overview", JSONObject())
        if (!response.ok) return@withContext Result.failure(IllegalStateException(NativeSupabaseApi.extractErrorMessage(response.body, "Could not load Invite & Win campaign.")))
        try {
            val root = JSONObject(response.body)
            Result.success(root)
        } catch (e: Exception) {
            Result.failure(IllegalStateException("Invite & Win overview returned invalid data.", e))
        }
    }

    suspend fun startInviteWinCampaign(campaignId: String): Result<JSONObject> = withContext(Dispatchers.IO) {
        if (!verifyAdminAccess()) return@withContext Result.failure(IllegalAccessException("Admin privileges required."))
        val response = api.rpc("invite_win_publish_campaign", JSONObject().put("p_campaign_id", campaignId))
        if (!response.ok) return@withContext Result.failure(IllegalStateException(NativeSupabaseApi.extractErrorMessage(response.body, "Could not start Invite & Win.")))
        try {
            Result.success(JSONObject(response.body))
        } catch (e: Exception) {
            Result.failure(IllegalStateException("Campaign start returned invalid data.", e))
        }
    }

    suspend fun setInviteWinPaused(campaignId: String, pause: Boolean): Result<JSONObject> = withContext(Dispatchers.IO) {
        if (!verifyAdminAccess()) return@withContext Result.failure(IllegalAccessException("Admin privileges required."))
        val response = api.rpc("invite_win_pause_campaign", JSONObject()
            .put("p_campaign_id", campaignId).put("p_pause", pause))
        if (!response.ok) return@withContext Result.failure(IllegalStateException(NativeSupabaseApi.extractErrorMessage(response.body, "Could not change campaign status.")))
        runCatching { JSONObject(response.body) }
    }

    suspend fun finalizeInviteWinCampaign(campaignId: String): Result<JSONObject> = withContext(Dispatchers.IO) {
        if (!verifyAdminAccess()) return@withContext Result.failure(IllegalAccessException("Admin privileges required."))
        val response = api.rpc("invite_win_finalize_campaign", JSONObject().put("p_campaign_id", campaignId))
        if (!response.ok) return@withContext Result.failure(IllegalStateException(NativeSupabaseApi.extractErrorMessage(response.body, "Could not finalize campaign winners.")))
        runCatching { JSONObject(response.body) }
    }

    suspend fun reviewInviteWinAttribution(attributionId: String, decision: String, reason: String = ""): Result<JSONObject> = withContext(Dispatchers.IO) {
        if (!verifyAdminAccess()) return@withContext Result.failure(IllegalAccessException("Admin privileges required."))
        if (decision !in listOf("under_review", "rejected")) return@withContext Result.failure(IllegalArgumentException("Invalid referral review decision."))
        val response = api.rpc("invite_win_admin_review_attribution", JSONObject()
            .put("p_attribution_id", attributionId).put("p_decision", decision).put("p_reason", reason))
        if (!response.ok) return@withContext Result.failure(IllegalStateException(NativeSupabaseApi.extractErrorMessage(response.body, "Could not review referral.")))
        runCatching { JSONObject(response.body) }
    }

    suspend fun restoreInviteWinAttribution(attributionId: String): Result<JSONObject> = withContext(Dispatchers.IO) {
        if (!verifyAdminAccess()) return@withContext Result.failure(IllegalAccessException("Admin privileges required."))
        val response = api.rpc("invite_win_admin_restore_attribution", JSONObject().put("p_attribution_id", attributionId))
        if (!response.ok) return@withContext Result.failure(IllegalStateException(NativeSupabaseApi.extractErrorMessage(response.body, "Could not restore referral.")))
        runCatching { JSONObject(response.body) }
    }

    suspend fun setInviteWinPayout(winnerId: String, status: String, reference: String = ""): Result<JSONObject> = withContext(Dispatchers.IO) {
        if (!verifyAdminAccess()) return@withContext Result.failure(IllegalAccessException("Admin privileges required."))
        if (status !in listOf("approved", "paid", "held", "cancelled")) return@withContext Result.failure(IllegalArgumentException("Invalid payout status."))
        if (status == "paid" && reference.isBlank()) return@withContext Result.failure(IllegalArgumentException("A payment reference is required before marking a prize paid."))
        val response = api.rpc("invite_win_admin_set_payout", JSONObject()
            .put("p_winner_id", winnerId).put("p_status", status).put("p_reference", reference))
        if (!response.ok) return@withContext Result.failure(IllegalStateException(NativeSupabaseApi.extractErrorMessage(response.body, "Could not update prize payout.")))
        runCatching { JSONObject(response.body) }
    }

    fun buildAiSnapshotJson(s: AdminSnapshot): String {
        val obj = JSONObject()
        obj.put("pending_reports", JSONArray().apply {
            s.reports.filter { it.status == "pending" }.take(12).forEach { r ->
                put(JSONObject().put("id", r.id).put("targetId", r.targetId).put("type", r.contentType).put("reason", r.reason.take(80)))
            }
        })
        obj.put("pending_verifications", JSONArray().apply {
            s.verifications.filter { it.status == "pending" }.take(10).forEach { v ->
                put(JSONObject().put("id", v.id).put("userId", v.userId).put("name", v.displayName))
            }
        })
        obj.put("pending_withdrawals", JSONArray().apply {
            s.withdrawals.filter { it.status == "pending" }.take(10).forEach { w ->
                put(JSONObject().put("id", w.id).put("userId", w.userId).put("coins", w.amountCoins).put("method", w.payoutMethod))
            }
        })
        obj.put("live_streams", JSONArray().apply {
            s.lives.filter { it.status == "live" }.take(10).forEach { l ->
                put(JSONObject().put("id", l.id).put("title", l.title).put("viewers", l.viewerCount))
            }
        })
        obj.put("recent_posts", JSONArray().apply {
            s.posts.take(12).forEach { p ->
                put(JSONObject().put("id", p.id).put("caption", p.caption.take(70)).put("status", p.moderationStatus))
            }
        })
        obj.put("recent_songs", JSONArray().apply {
            s.songs.take(12).forEach { m ->
                put(JSONObject().put("id", m.id).put("title", m.title).put("artist", m.artistName).put("active", m.isActive))
            }
        })
        obj.put("open_tickets", s.tickets.count { it.status == "open" || it.status == "pending" })
        obj.put("pending_appeals", s.appeals.count { it.status == "pending" })
        return obj.toString()
    }

    suspend fun dismissReport(reportId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val r = api.patch("content_reports?id=eq.$reportId", JSONObject().put("status", "dismissed"), prefer = "return=minimal")
        if (r.ok) Result.success(Unit) else Result.failure(IllegalStateException("Failed to dismiss report"))
    }

    suspend fun moderatePost(postId: String, action: String): Result<Unit> = withContext(Dispatchers.IO) {
        when (action) {
            "delete" -> {
                val fn = api.invokeEdgeFunction("delete-post", JSONObject().put("action", "delete").put("postId", postId).put("contentType", "post"))
                if (fn.ok) return@withContext Result.success(Unit)
                val p = api.patch("user_posts?id=eq.$postId", JSONObject().put("moderation_status", "deleted"), prefer = "return=minimal")
                if (p.ok) Result.success(Unit) else Result.failure(IllegalStateException("Delete post failed"))
            }
            "blur" -> {
                val p = api.patch("user_posts?id=eq.$postId", JSONObject().put("moderation_status", "blurred"), prefer = "return=minimal")
                if (p.ok) Result.success(Unit) else Result.failure(IllegalStateException("Blur post failed"))
            }
            else -> {
                val p = api.patch("user_posts?id=eq.$postId", JSONObject().put("moderation_status", "active"), prefer = "return=minimal")
                if (p.ok) Result.success(Unit) else Result.failure(IllegalStateException("Restore post failed"))
            }
        }
    }

    suspend fun moderateSong(songId: String, action: String): Result<Unit> = withContext(Dispatchers.IO) {
        when (action) {
            "delete" -> {
                api.invokeEdgeFunction("delete-post", JSONObject().put("action", "delete").put("postId", songId).put("contentType", "song"))
                api.delete("posted_songs?id=eq.$songId")
                Result.success(Unit)
            }
            "hold" -> {
                val r = api.patch("posted_songs?id=eq.$songId", JSONObject().put("is_active", false), prefer = "return=minimal")
                if (r.ok) Result.success(Unit) else Result.failure(IllegalStateException("Failed to hold song"))
            }
            else -> {
                val r = api.patch("posted_songs?id=eq.$songId", JSONObject().put("is_active", true), prefer = "return=minimal")
                if (r.ok) Result.success(Unit) else Result.failure(IllegalStateException("Failed to approve song"))
            }
        }
    }

    suspend fun setBurnStatus(userId: String, burn: Boolean, reason: String): Result<Unit> = withContext(Dispatchers.IO) {
        val res = api.invokeEdgeFunction(
            "burn-user",
            JSONObject()
                .put("action", if (burn) "burn" else "unburn")
                .put("user_id", userId)
                .put("reason", reason.ifBlank { "Community guidelines action" })
        )
        if (res.ok) Result.success(Unit) else Result.failure(IllegalStateException(NativeSupabaseApi.extractErrorMessage(res.body, "Burn action failed")))
    }

    suspend fun resolveAppeal(appealId: String, userId: String, approveUnburn: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        if (approveUnburn) setBurnStatus(userId, burn = false, reason = "Appeal approved")
        val r = api.patch(
            "burn_appeals?id=eq.$appealId",
            JSONObject().put("status", if (approveUnburn) "approved" else "rejected"),
            prefer = "return=minimal"
        )
        if (r.ok) Result.success(Unit) else Result.failure(IllegalStateException("Could not update appeal"))
    }

    suspend fun setVerificationBadge(userId: String, grant: Boolean, requestId: String? = null): Result<Unit> = withContext(Dispatchers.IO) {
        val rpc = api.rpc(
            "admin_set_verification_badge",
            JSONObject().put("p_target_user_id", userId).put("p_grant", grant).put("p_badge_type", "verified")
        )
        if (!rpc.ok) {
            if (grant) {
                api.post("verification_badges", JSONObject().put("user_id", userId).put("badge_type", "verified"), prefer = "resolution=ignore-duplicates,return=minimal")
                api.patch("profiles?user_id=eq.$userId", JSONObject().put("is_verified", true), prefer = "return=minimal")
            } else {
                api.delete("verification_badges?user_id=eq.$userId")
                api.patch("profiles?user_id=eq.$userId", JSONObject().put("is_verified", false), prefer = "return=minimal")
            }
        }
        if (!requestId.isNullOrBlank()) {
            api.patch("verification_requests?id=eq.$requestId", JSONObject().put("status", if (grant) "approved" else "rejected"), prefer = "return=minimal")
        }
        Result.success(Unit)
    }

    suspend fun updateWithdrawal(id: String, approve: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        val r = api.patch(
            "withdrawal_requests?id=eq.$id",
            JSONObject().put("status", if (approve) "approved" else "rejected"),
            prefer = "return=minimal"
        )
        if (r.ok) Result.success(Unit) else Result.failure(IllegalStateException("Could not update withdrawal"))
    }

    suspend fun endLiveStream(streamId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val r = api.patch("live_streams?id=eq.$streamId", JSONObject().put("status", "ended"), prefer = "return=minimal")
        if (r.ok) Result.success(Unit) else Result.failure(IllegalStateException("Could not end stream"))
    }

    suspend fun endAllStaleStreams(): Result<Unit> = withContext(Dispatchers.IO) {
        val r = api.patch("live_streams?status=eq.live", JSONObject().put("status", "ended"), prefer = "return=minimal")
        if (r.ok) Result.success(Unit) else Result.failure(IllegalStateException("Could not end streams"))
    }

    suspend fun replyAndUpdateTicket(ticketId: String, replyText: String, closeTicket: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        val adminUid = api.currentUserId() ?: return@withContext Result.failure(IllegalStateException("Sign in required"))
        if (replyText.isNotBlank()) {
            api.post(
                "support_ticket_messages",
                JSONObject()
                    .put("ticket_id", ticketId)
                    .put("sender_id", adminUid)
                    .put("is_admin", true)
                    .put("message", replyText.trim()),
                prefer = "return=minimal"
            )
        }
        val status = if (closeTicket) "closed" else "in_progress"
        val r = api.patch("support_tickets?id=eq.$ticketId", JSONObject().put("status", status), prefer = "return=minimal")
        if (r.ok) Result.success(Unit) else Result.failure(IllegalStateException("Failed to update ticket"))
    }

    suspend fun executeAiAction(action: AiProposedAction): Result<String> = withContext(Dispatchers.IO) {
        val tid = action.targetId.trim()
        when (action.actionType) {
            "end_livestream" -> endLiveStream(tid).map { "Ended live stream ${action.targetLabel}" }
            "end_all_stale_streams" -> endAllStaleStreams().map { "Ended stale live streams" }
            "delete_song" -> moderateSong(tid, "delete").map { "Deleted song ${action.targetLabel}" }
            "hold_song" -> moderateSong(tid, "hold").map { "Put song ${action.targetLabel} on hold" }
            "approve_song" -> moderateSong(tid, "approve").map { "Approved song ${action.targetLabel}" }
            "delete_post" -> moderatePost(tid, "delete").map { "Deleted post ${action.targetLabel}" }
            "blur_post" -> moderatePost(tid, "blur").map { "Blurred post ${action.targetLabel}" }
            "restore_post" -> moderatePost(tid, "restore").map { "Restored post ${action.targetLabel}" }
            "burn_user" -> setBurnStatus(tid, true, action.reason).map { "Burned user ${action.targetLabel}" }
            "dismiss_report" -> dismissReport(tid).map { "Dismissed report" }
            "grant_verification", "grant_artist_verification" -> setVerificationBadge(tid, true).map { "Granted verification to ${action.targetLabel}" }
            "revoke_verification", "revoke_artist_verification" -> setVerificationBadge(tid, false).map { "Revoked verification from ${action.targetLabel}" }
            "delete_artist_claim" -> {
                val rpc = api.rpc("admin_reset_artist_claim", JSONObject().put("p_user_id", tid))
                if (rpc.ok) Result.success("Reset artist claim") else Result.failure(IllegalStateException("Could not reset artist claim"))
            }
            "scan_recent_uploads" -> {
                val r = api.invokeEdgeFunction("historical-library-scan")
                if (r.ok) Result.success("Library safety scan started") else Result.failure(IllegalStateException("Scan failed"))
            }
            else -> Result.success("Acknowledged: ${action.label}")
        }
    }
}
