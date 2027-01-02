package com.banterlore.app.dashboard

import android.content.Context
import com.banterlore.app.network.NativeSupabaseApi
import com.banterlore.app.utils.BadgeInviteUiState
import com.banterlore.app.utils.VerificationBadgeState
import com.banterlore.app.utils.WithdrawalUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject

class SupabaseDashboardRepository(context: Context) {

    private val api = NativeSupabaseApi(context)

    fun isAuthenticated(): Boolean = api.isAuthenticated()

    suspend fun loadDashboard(): Result<DashboardBundle> = withContext(Dispatchers.IO) {
        val uid = api.currentUserId()
        if (uid.isNullOrBlank() || !api.isAuthenticated()) {
            return@withContext Result.failure(IllegalStateException("Please sign in to open your Creator Dashboard."))
        }

        val analyticsSince = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }.format(java.util.Date(System.currentTimeMillis() - 365L * 24L * 60L * 60L * 1000L))

        try {
            // Content ownership can be stored under profiles.id rather than auth.users.id.
            // Match the same identity aliases used by the web dashboard and other native repositories.
            val ownerIds = (api.getMyAllIds() + uid).filter { it.isNotBlank() }.distinct()
            val ownerFilter = "in.(${ownerIds.joinToString(",")})"
            coroutineScope {
                val walletDef = async { api.get("wallets?select=balance&user_id=$ownerFilter&limit=1") }
                val earningsDef = async { api.rpc("creator_get_earnings_summary", JSONObject()) }
                val profDef = async { api.get("profiles?select=user_id,username,display_name,created_at,is_verified,subscription_price_ksh,subscribers_free_all_content,apple_music_artist_id&user_id=eq.$uid&limit=1") }
                val statsDef = async { api.rpc("get_creator_view_counts", JSONObject()) }
                val monetizationDef = async { api.rpc("get_creator_monetizable_view_count", JSONObject()) }
                val dailyAnalyticsDef = async { api.rpc("get_creator_daily_analytics", JSONObject().put("p_days", 365)) }
                val allContentIdsDef = async {
                    val posts = api.get("user_posts?select=id&user_id=$ownerFilter&limit=500")
                    val songs = api.get("posted_songs?select=id&user_id=$ownerFilter&limit=500")
                    val ids = mutableListOf<String>()
                    if (posts.ok) {
                        val rows = NativeSupabaseApi.parseJsonArray(posts.body)
                        for (i in 0 until rows.length()) rows.optJSONObject(i)?.optString("id")?.takeIf { it.isNotBlank() }?.let(ids::add)
                    }
                    if (songs.ok) {
                        val rows = NativeSupabaseApi.parseJsonArray(songs.body)
                        for (i in 0 until rows.length()) rows.optJSONObject(i)?.optString("id")?.takeIf { it.isNotBlank() }?.let(ids::add)
                    }
                    ids.distinct().take(200)
                }
                val followerEventsDef = async { api.get("follows?select=id,created_at&following_id=$ownerFilter&created_at=gte.$analyticsSince&limit=10000") }
                val subscriberEventsDef = async { api.get("subscriptions?select=id,created_at&subscribed_to_id=$ownerFilter&created_at=gte.$analyticsSince&limit=10000") }
                val giftEventsDef = async { api.get("gift_transactions?select=id,receiver_share,created_at&receiver_id=$ownerFilter&created_at=gte.$analyticsSince&limit=10000") }
                val earningEventsDef = async { api.get("coin_transactions?select=id,amount,transaction_type,created_at&user_id=$ownerFilter&created_at=gte.$analyticsSince&limit=10000") }
                val reactionEventsDef = async {
                    val ids = allContentIdsDef.await()
                    if (ids.isEmpty()) null else {
                        val filter = ids.joinToString(",")
                        api.get("reactions?select=id,created_at,content_id,post_id&or=(content_id.in.($filter),post_id.in.($filter))&created_at=gte.$analyticsSince&limit=10000")
                    }
                }
                val commentEventsDef = async {
                    val ids = allContentIdsDef.await()
                    if (ids.isEmpty()) null else {
                        val filter = ids.joinToString(",")
                        api.get("comments?select=id,created_at,media_id,post_id&or=(media_id.in.($filter),post_id.in.($filter))&created_at=gte.$analyticsSince&limit=10000")
                    }
                }
                val criteriaDef = async { api.get("monetization_criteria?select=*&limit=1") }
                val economyDef = async { api.get("platform_economy_settings?select=*&limit=1") }
                val followDef = async { api.rpc("get_follow_counts", JSONObject().put("p_user_id", uid)) }
                val subsDef = async { api.get("subscriptions?select=id&subscribed_to_id=$ownerFilter&limit=10000") }
                // Held-badge state: fetch the badge row(s) with the fields that
                // decide whether a badge is currently held. Identity aliases
                // (profiles.id vs auth id) can return more than one row, so
                // take a few and let VerificationBadgeState pick an active one.
                // The fallback without `status` keeps older backends (before
                // the status column landed) working: expiry alone decides.
                val verBadgeDef = async {
                    val withStatus = api.get("verification_badges?select=id,entitlement_type,status,expires_at&user_id=$ownerFilter&limit=10")
                    if (withStatus.ok) withStatus
                    else api.get("verification_badges?select=id,entitlement_type,expires_at&user_id=$ownerFilter&limit=10")
                }
                val verReqDef = async { api.get("verification_requests?select=status&user_id=$ownerFilter&order=created_at.desc&limit=1") }
                // Canonical own-badge status (badge-dashboard-state backend
                // package). Preferred when deployed; every field also has
                // the table-read fallback below, so an older backend — or
                // this RPC not being live yet — changes nothing.
                val badgeStatusDef = async { api.rpc("get_my_verification_badge_status", JSONObject()) }
                // Latest identity application + any order already paid and
                // awaiting identity review. Together they decide the
                // dashboard card's Under review / new-ID / rejected state.
                // reviewer_notes is read when the column grant allows it,
                // with a narrower retry so a missing grant never blanks
                // the card state.
                val identityAppDef = async {
                    val withNote = api.get("badge_identity_applications?select=status,requested_plan,submitted_at,reviewer_notes&user_id=eq.$uid&order=submitted_at.desc&limit=1")
                    if (withNote.ok) withNote
                    else api.get("badge_identity_applications?select=status,requested_plan,submitted_at&user_id=eq.$uid&order=submitted_at.desc&limit=1")
                }
                val paidOrderDef = async {
                    val withPlan = api.get("badge_purchase_orders?select=id,status,plan&user_id=eq.$uid&status=eq.paid_pending_identity&limit=1")
                    if (withPlan.ok) withPlan
                    else api.get("badge_purchase_orders?select=id,status&user_id=eq.$uid&status=eq.paid_pending_identity&limit=1")
                }
                val inviteWinDef = async { api.rpc("invite_win_get_dashboard", JSONObject()) }
                val giftsDef = async { api.get("gift_transactions?select=receiver_share&receiver_id=$ownerFilter&limit=200") }
                val songTxDef = async { api.get("coin_transactions?select=amount&user_id=$ownerFilter&transaction_type=eq.song_unlock_earning&limit=200") }
                val boostsDef = async { api.get("post_boosts?select=id,post_id,status,goal,niche,budget_coins,spent_coins,views_gained,followers_gained,engagement_gained,created_at,completed_at&user_id=$ownerFilter&order=created_at.desc&limit=100") }
                val postsDef = async {
                    api.get(
                        "user_posts?select=id,caption,post_type,views_count,likes_count,comments_count,shares_count,created_at" +
                            "&user_id=$ownerFilter&order=created_at.desc&limit=400"
                    )
                }
                val postsCountDef = async { api.countExact("user_posts?select=id&user_id=$ownerFilter") }
                val songsCountDef = async { api.countExact("posted_songs?select=id&user_id=$ownerFilter") }
                val songsDef = async {
                    api.get("posted_songs?select=id,title,caption,plays_count,view_count,created_at&user_id=$ownerFilter&order=created_at.desc&limit=400")
                }
                val withdrawDef = async {
                    api.get("withdrawal_requests?select=id,amount_local,currency_code,payout_account_id,status,created_at&user_id=eq.$uid&order=created_at.desc&limit=20")
                }
                // Withdrawal state: country lock (locked by default),
                // balance, converted KSh 1,200 minimum, saved payout
                // details and request history. A failure here never
                // unlocks anything; the UI fails closed to locked.
                val withdrawalStatusDef = async { api.rpc("withdrawal_get_state", JSONObject()) }
                val withdrawalListDef = async {
                    api.rpc(
                        "withdrawal_list_my_requests",
                        JSONObject().put("p_limit", 20).put("p_offset", 0)
                    )
                }

                val walletResponse = walletDef.await()
                if (!walletResponse.ok) throw IllegalStateException(NativeSupabaseApi.extractErrorMessage(walletResponse.body, "Could not load creator wallet"))
                val walletRow = NativeSupabaseApi.parseJsonArray(walletResponse.body).optJSONObject(0)
                val profRow = profDef.await().let { if (it.ok) NativeSupabaseApi.parseJsonArray(it.body).optJSONObject(0) else null }
                val statsObj = statsDef.await().let { r ->
                    if (!r.ok) null
                    else when {
                        r.body.trim().startsWith("[") -> NativeSupabaseApi.parseJsonArray(r.body).optJSONObject(0)
                        r.body.trim().startsWith("{") -> JSONObject(r.body)
                        else -> null
                    }
                }
                val criteriaRow = criteriaDef.await().let { if (it.ok) NativeSupabaseApi.parseJsonArray(it.body).optJSONObject(0) else null }
                val dailyAnalytics = mutableListOf<CreatorDailyMetric>()
                var analyticsError: String? = null
                dailyAnalyticsDef.await().let { response ->
                    if (response.ok) {
                        val rows = NativeSupabaseApi.parseJsonArray(response.body)
                        for (i in 0 until rows.length()) {
                            val row = rows.optJSONObject(i) ?: continue
                            dailyAnalytics.add(
                                CreatorDailyMetric(
                                    day = row.optString("activity_day", ""),
                                    organicViews = row.optLong("organic_views", 0L),
                                    boostedViews = row.optLong("boosted_views", 0L),
                                    newFollowers = row.optLong("new_followers", 0L),
                                    newSubscribers = row.optLong("new_subscribers", 0L)
                                )
                            )
                        }
                    } else {
                        analyticsError = NativeSupabaseApi.extractErrorMessage(response.body, "Analytics are temporarily unavailable")
                    }
                }
                val extraByDay = mutableMapOf<String, LongArray>()
                fun addCount(response: com.banterlore.app.network.ApiResponse?, slot: Int, amountField: String? = null) {
                    if (response == null || !response.ok) return
                    val rows = NativeSupabaseApi.parseJsonArray(response.body)
                    val seen = mutableSetOf<String>()
                    for (i in 0 until rows.length()) {
                        val row = rows.optJSONObject(i) ?: continue
                        val id = row.optString("id", "$slot-$i")
                        if (!seen.add(id)) continue
                        val day = row.optString("created_at").take(10)
                        if (day.length != 10) continue
                        val bucket = extraByDay.getOrPut(day) { LongArray(6) }
                        if (amountField == "amount" && !row.optString("transaction_type").lowercase().contains("earning")) continue
                        bucket[slot] += if (amountField == null) 1L else row.optLong(amountField, 0L)
                    }
                }
                addCount(reactionEventsDef.await(), 0)
                addCount(commentEventsDef.await(), 1)
                addCount(giftEventsDef.await(), 2)
                addCount(giftEventsDef.await(), 3, "receiver_share")
                addCount(earningEventsDef.await(), 3, "amount")
                addCount(followerEventsDef.await(), 4)
                addCount(subscriberEventsDef.await(), 5)
                val dailyBase = dailyAnalytics.associateBy { it.day }
                val allDays = (dailyBase.keys + extraByDay.keys).sorted()
                val mergedDaily = allDays.map { day ->
                    val base = dailyBase[day]
                    val extra = extraByDay[day] ?: LongArray(6)
                    CreatorDailyMetric(
                        day = day,
                        organicViews = base?.organicViews ?: 0L,
                        boostedViews = base?.boostedViews ?: 0L,
                        newFollowers = maxOf(base?.newFollowers ?: 0L, extra[4]),
                        newSubscribers = maxOf(base?.newSubscribers ?: 0L, extra[5]),
                        reactions = extra[0],
                        comments = extra[1],
                        gifts = extra[2],
                        earningsCoins = extra[3].toDouble()
                    )
                }
                dailyAnalytics.clear()
                dailyAnalytics.addAll(mergedDaily)
                val ninetyDaySince = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply {
                    timeZone = java.util.TimeZone.getTimeZone("UTC")
                }.format(java.util.Date(System.currentTimeMillis() - 89L * 24L * 60L * 60L * 1000L))
                val dailyNinetyDay = dailyAnalytics.filter { it.day >= ninetyDaySince }
                val organicViewsFromDaily = dailyNinetyDay.sumOf { it.organicViews }
                val subscribersFromDaily = dailyNinetyDay.sumOf { it.newSubscribers }

                val monetizationObj = monetizationDef.await().let { r ->
                    if (!r.ok) null else when {
                        r.body.trim().startsWith("[") -> NativeSupabaseApi.parseJsonArray(r.body).optJSONObject(0)
                        r.body.trim().startsWith("{") -> JSONObject(r.body)
                        else -> null
                    }
                }
                val economyRow = economyDef.await().let { if (it.ok) NativeSupabaseApi.parseJsonArray(it.body).optJSONObject(0) else null }
                val followObj = followDef.await().let { r ->
                    if (!r.ok) null
                    else when {
                        r.body.trim().startsWith("[") -> NativeSupabaseApi.parseJsonArray(r.body).optJSONObject(0)
                        r.body.trim().startsWith("{") -> JSONObject(r.body)
                        else -> null
                    }
                }
                val subsArr = subsDef.await().let { if (it.ok) NativeSupabaseApi.parseJsonArray(it.body) else null }
                // An active, unexpired badge row is the truth: it covers the
                // legacy holders, admin-granted badges and purchased
                // monthly/permanent badges alike, and it stops counting the
                // moment the badge is removed (status 'revoked') or a monthly
                // badge expires, so the purchase prompt returns. The profile
                // flag is only a fallback when the badge read itself failed,
                // so a stale flag can neither hide the purchase prompt after
                // removal nor offer a duplicate purchase on a read error.
                val badgeResponse = verBadgeDef.await()
                val activeBadgeRow = if (!badgeResponse.ok) null else {
                    val rows = NativeSupabaseApi.parseJsonArray(badgeResponse.body)
                    val nowMs = System.currentTimeMillis()
                    (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }.firstOrNull { row ->
                        VerificationBadgeState.isActive(
                            status = row.optString("status").takeIf { it.isNotBlank() && it != "null" },
                            expiresAtMs = VerificationBadgeState.parseExpiresAtMs(row.optString("expires_at")),
                            nowMs = nowMs
                        )
                    }
                }
                val hasActiveBadge = activeBadgeRow != null
                val verReqRow = verReqDef.await().let { if (it.ok) NativeSupabaseApi.parseJsonArray(it.body).optJSONObject(0) else null }
                // Prefer the canonical status RPC; fall back to the badge
                // table read above when it is absent or errors.
                val badgeStatusRow = badgeStatusDef.await().let { response ->
                    if (!response.ok) null else runCatching {
                        val parsed = if (response.body.trim().startsWith("[")) {
                            NativeSupabaseApi.parseJsonArray(response.body).optJSONObject(0)
                        } else JSONObject(response.body)
                        parsed?.takeIf { it.has("active") }
                    }.getOrNull()
                }
                val resolvedIsVerified = badgeStatusRow?.optBoolean("active", false)
                    ?: if (badgeResponse.ok) hasActiveBadge
                    else (profRow?.optBoolean("is_verified", false) ?: false)
                val resolvedEntitlement = badgeStatusRow?.optString("entitlement_type")
                    ?.takeIf { it.isNotBlank() && it != "null" }
                    ?: badgeStatusRow?.optString("tier")?.takeIf { it.isNotBlank() && it != "null" }
                    ?: activeBadgeRow?.optString("entitlement_type")?.takeIf { it.isNotBlank() && it != "null" }
                val resolvedExpiresAt = badgeStatusRow?.optString("expires_at")
                    ?.takeIf { it.isNotBlank() && it != "null" }
                    ?: activeBadgeRow?.optString("expires_at")?.takeIf { it.isNotBlank() && it != "null" }
                val identityAppRow = identityAppDef.await().let {
                    if (it.ok) NativeSupabaseApi.parseJsonArray(it.body).optJSONObject(0) else null
                }
                val paidOrderRow = paidOrderDef.await().let {
                    if (it.ok) NativeSupabaseApi.parseJsonArray(it.body).optJSONObject(0) else null
                }
                val rpcApplication = badgeStatusRow?.optJSONObject("application")
                val badgeReviewState = BadgeInviteUiState.badgeReviewState(
                    isVerified = resolvedIsVerified,
                    applicationStatus = rpcApplication?.optString("status")
                        ?.takeIf { it.isNotBlank() && it != "null" }
                        ?: identityAppRow?.optString("status"),
                    hasPaidPendingOrder = paidOrderRow != null,
                    dashboardState = badgeStatusRow?.optString("dashboard_state"),
                    nextAction = badgeStatusRow?.optString("next_action")
                )
                val badgeReviewPlan = rpcApplication?.optString("requested_plan")
                    ?.takeIf { it.isNotBlank() && it != "null" }
                    ?: identityAppRow?.optString("requested_plan")
                        ?.takeIf { it.isNotBlank() && it != "null" }
                    ?: paidOrderRow?.optString("plan")?.takeIf { it.isNotBlank() && it != "null" }
                val monetizationCountdown = badgeStatusRow?.optJSONObject("monetization")
                val badgeReviewNote = rpcApplication?.optString("reviewer_notes")
                    ?.takeIf { it.isNotBlank() && it != "null" }
                    ?: identityAppRow?.optString("reviewer_notes")
                        ?.takeIf { it.isNotBlank() && it != "null" }
                val earningsSummary = earningsDef.await().let { response ->
                    if (!response.ok) null else runCatching {
                        val root = if (response.body.trim().startsWith("[")) NativeSupabaseApi.parseJsonArray(response.body).optJSONObject(0) ?: JSONObject() else JSONObject(response.body)
                        val entitlement = root.optJSONObject("entitlement") ?: JSONObject()
                        CreatorEarningsSummary(
                            currencyCode = root.optString("currency_code", "USD"), currencySymbol = root.optString("currency_symbol", "$"),
                            totalEarned = root.optDouble("total_earned", 0.0), lockedBalance = root.optDouble("locked_balance", 0.0),
                            withdrawableBalance = root.optDouble("withdrawable_balance", 0.0), pendingWithdrawal = root.optDouble("pending_withdrawal", 0.0),
                            completedWithdrawals = root.optDouble("completed_withdrawals", 0.0), postVideoGifts = root.optDouble("post_video_gifts", 0.0),
                            livestreamGifts = root.optDouble("livestream_gifts", 0.0), creatorSubscriptions = root.optDouble("creator_subscriptions", 0.0),
                            songUnlocks = if (root.isNull("song_unlocks")) null else root.optDouble("song_unlocks"),
                            contentMonetization = root.optDouble("content_monetization", 0.0), minimumWithdrawal = root.optDouble("minimum_withdrawal", 0.0),
                            rateAvailable = root.optBoolean("rate_available", true),
                            monetizationUnlocked = root.optBoolean("monetization_unlocked", false), withdrawalsLocked = root.optBoolean("withdrawals_locked", true),
                            artistProfileClaimed = root.optBoolean("artist_profile_claimed", false), entitlementPathway = entitlement.optString("pathway", ""),
                            entitlementStatus = entitlement.optString("status", ""), unlocksAt = entitlement.optString("unlocks_at").takeIf { it.isNotBlank() && it != "null" }
                        )
                    }.getOrNull()
                }
                val inviteWin = inviteWinDef.await().let { response ->
                    if (!response.ok || response.body.isBlank()) null else runCatching {
                        val root = if (response.body.trim().startsWith("[") ) {
                            NativeSupabaseApi.parseJsonArray(response.body).optJSONObject(0)
                        } else JSONObject(response.body)
                        val campaign = root?.optJSONObject("campaign")
                        // Monthly Top 5 referral rewards. "rewards" is
                        // the current key; "prizes" is the legacy key for
                        // the same rank rows.
                        val rewardArray = campaign?.optJSONArray("rewards")
                            ?: campaign?.optJSONArray("prizes")
                            ?: root?.optJSONArray("rewards")
                        val rewards = (0 until (rewardArray?.length() ?: 0)).mapNotNull { index ->
                            val reward = rewardArray?.optJSONObject(index) ?: return@mapNotNull null
                            InviteReward(
                                rank = reward.optInt("rank", 0),
                                amountKsh = reward.optDouble("amount_kes", reward.optDouble("reward_kes", 0.0)).toLong()
                            ).takeIf { it.rank in 1..5 && it.amountKsh >= 0L }
                        }.sortedBy { it.rank }
                        // Backend contract: qualifiers_top100 (= monthly
                        // leaderboard) and qualifiers_top5 (rank <= 5 by
                        // counted invites, minimum 5 to qualify; ties may
                        // list more than five people).
                        val leaderboardArray = root?.optJSONArray("qualifiers_top100")
                            ?: root?.optJSONArray("leaderboard")
                        val leaderboard = (0 until (leaderboardArray?.length() ?: 0)).mapNotNull { index ->
                            val entry = leaderboardArray?.optJSONObject(index) ?: return@mapNotNull null
                            InviteLeaderboardEntry(
                                userId = entry.optString("user_id", "").takeUnless { it == "null" }.orEmpty(),
                                rank = entry.optInt("rank", index + 1),
                                displayName = entry.optString("display_name", "").takeUnless { it == "null" }.orEmpty(),
                                username = entry.optString("username", "").takeUnless { it == "null" }.orEmpty(),
                                referrals = entry.optInt("referrals", 0)
                            )
                        }
                        // Monthly leaderboard config / reward recipients
                        // are read defensively: the current payload
                        // carries status, reward rows, referral_count,
                        // rank and leaderboard; target, total rewards,
                        // qualified count and reward-credit fields are
                        // picked up the moment the RPC sends them, with
                        // the agreed defaults (minimum 5 counted invites,
                        // total = sum of the Top 5 rewards) until then.
                        // Legacy prize/winner keys are accepted as
                        // fallbacks for the same values.
                        fun firstInt(vararg keys: String): Int? {
                            for (key in keys) {
                                val fromCampaign = campaign?.takeIf { it.has(key) && !it.isNull(key) }?.optInt(key)
                                if (fromCampaign != null && fromCampaign > 0) return fromCampaign
                                val fromRoot = root?.takeIf { it.has(key) && !it.isNull(key) }?.optInt(key)
                                if (fromRoot != null && fromRoot > 0) return fromRoot
                            }
                            return null
                        }
                        fun firstLong(vararg keys: String): Long? {
                            for (key in keys) {
                                val fromCampaign = campaign?.takeIf { it.has(key) && !it.isNull(key) }?.optDouble(key)?.toLong()
                                if (fromCampaign != null && fromCampaign > 0L) return fromCampaign
                                val fromRoot = root?.takeIf { it.has(key) && !it.isNull(key) }?.optDouble(key)?.toLong()
                                if (fromRoot != null && fromRoot > 0L) return fromRoot
                            }
                            return null
                        }
                        val top5Array = root?.optJSONArray("qualifiers_top5")
                        val top5Leaderboard = (0 until (top5Array?.length() ?: 0)).mapNotNull { index ->
                            val entry = top5Array?.optJSONObject(index) ?: return@mapNotNull null
                            InviteLeaderboardEntry(
                                userId = entry.optString("user_id", "").takeUnless { it == "null" }.orEmpty(),
                                rank = entry.optInt("rank", index + 1),
                                displayName = entry.optString("display_name", "").takeUnless { it == "null" }.orEmpty(),
                                username = entry.optString("username", "").takeUnless { it == "null" }.orEmpty(),
                                referrals = entry.optInt("referrals", 0)
                            )
                        }
                        val recipientsArray = root?.optJSONArray("reward_recipients")
                            ?: root?.optJSONArray("top5_rewards")
                            ?: root?.optJSONArray("winners")
                            ?: campaign?.optJSONArray("winners")
                        val rewardRecipients = (0 until (recipientsArray?.length() ?: 0)).mapNotNull { index ->
                            val entry = recipientsArray?.optJSONObject(index) ?: return@mapNotNull null
                            InviteRewardRecipient(
                                rank = entry.optInt("rank", index + 1),
                                displayName = entry.optString("display_name", "").takeUnless { it == "null" }.orEmpty(),
                                username = entry.optString("username", "").takeUnless { it == "null" }.orEmpty(),
                                amountKsh = entry.optDouble("amount_kes", entry.optDouble("reward_kes", entry.optDouble("prize_kes", 0.0))).toLong(),
                                status = entry.optString("payout_status", entry.optString("status", ""))
                                    .takeUnless { it == "null" }.orEmpty()
                            )
                        }.sortedBy { it.rank }
                        val myReward = root?.optJSONObject("my_reward") ?: root?.optJSONObject("my_prize") ?: root?.optJSONObject("my_winner")
                        InviteWinSummary(
                            campaignStatus = campaign?.optString("status", "draft") ?: "draft",
                            referralCount = root?.optInt("referral_count", 0) ?: 0,
                            rank = if (root?.has("rank") == true && !root.isNull("rank")) root.optInt("rank") else null,
                            rewards = rewards,
                            leaderboard = leaderboard,
                            campaignEndsAt = campaign?.optString("ends_at")?.takeUnless { it.isBlank() || it == "null" },
                            targetInvites = BadgeInviteUiState.inviteTarget(
                                firstInt("target_invites", "referral_target", "target_referrals", "required_referrals", "target")
                            ),
                            totalRewardKsh = firstLong("total_reward_kes", "total_rewards_kes", "total_prize_kes", "prize_pool_kes", "total_prizes_kes", "prize_pool")
                                ?: rewards.sumOf { it.amountKsh }.takeIf { it > 0L },
                            qualifiedCount = firstInt("qualified_count", "qualifiers_count", "qualified_participants"),
                            campaignName = campaign?.optString("name", "")?.takeUnless { it == "null" }.orEmpty(),
                            campaignStartsAt = campaign?.optString("starts_at")?.takeUnless { it.isBlank() || it == "null" },
                            top5Leaderboard = top5Leaderboard,
                            leaderboardState = (root?.optString("leaderboard_state")?.takeUnless { it.isBlank() || it == "null" }
                                ?: root?.optString("draw_state")?.takeUnless { it.isBlank() || it == "null" }),
                            rewardRecipients = rewardRecipients,
                            myRewardKsh = myReward?.let {
                                it.optDouble("amount_kes", it.optDouble("reward_kes", it.optDouble("prize_kes", 0.0))).toLong().takeIf { amount -> amount > 0L }
                            } ?: firstLong("my_reward_kes", "my_prize_kes"),
                            myRewardStatus = myReward?.optString("payout_status", myReward.optString("status"))
                                ?.takeUnless { it.isBlank() || it == "null" }
                                ?: root?.optString("my_reward_status")?.takeUnless { it.isBlank() || it == "null" }
                                ?: root?.optString("my_prize_status")?.takeUnless { it.isBlank() || it == "null" }
                        )
                    }.getOrNull()
                }

                var giftCoins = 0L
                giftsDef.await().let { r ->
                    if (r.ok) {
                        val a = NativeSupabaseApi.parseJsonArray(r.body)
                        for (i in 0 until a.length()) giftCoins += a.optJSONObject(i)?.optLong("receiver_share", 0L) ?: 0L
                    }
                }
                var songCoins = 0L
                songTxDef.await().let { r ->
                    if (r.ok) {
                        val a = NativeSupabaseApi.parseJsonArray(r.body)
                        for (i in 0 until a.length()) songCoins += a.optJSONObject(i)?.optLong("amount", 0L) ?: 0L
                    }
                }

                val topPosts = mutableListOf<DashboardPostMetric>()
                val postsResponse = postsDef.await()
                val songsResponse = songsDef.await()
                fun addContentRows(response: com.banterlore.app.network.ApiResponse, defaultType: String, titleField: String) {
                    if (!response.ok) return
                    val rows = NativeSupabaseApi.parseJsonArray(response.body)
                    for (i in 0 until rows.length()) {
                        val row = rows.optJSONObject(i) ?: continue
                        val contentId = row.optString("id", "")
                        if (contentId.isBlank()) continue
                        val title = row.optString("caption", "").ifBlank { row.optString(titleField, "") }
                        val count = listOf("views_count", "view_count", "plays_count", "play_count")
                            .maxOfOrNull { row.optLong(it, 0L) } ?: 0L
                        topPosts.add(
                            DashboardPostMetric(
                                id = contentId,
                                caption = title,
                                postType = defaultType,
                                viewsCount = count,
                                createdAt = row.optString("created_at", ""),
                                likesCount = row.optLong("likes_count", 0L),
                                commentsCount = row.optLong("comments_count", 0L),
                                sharesCount = row.optLong("shares_count", 0L)
                            )
                        )
                    }
                }
                addContentRows(postsResponse, "post", "caption")
                addContentRows(songsResponse, "song", "title")
                topPosts.sortByDescending { it.createdAt }
                val publishedContentCount = (postsCountDef.await() ?: topPosts.count { it.postType != "song" }.toLong()) +
                    (songsCountDef.await() ?: topPosts.count { it.postType == "song" }.toLong())
                val contentError = if (topPosts.isEmpty() && !postsResponse.ok && !songsResponse.ok) {
                    NativeSupabaseApi.extractErrorMessage(postsResponse.body, "Your content could not be loaded")
                } else if (topPosts.isEmpty() && (!postsResponse.ok || !songsResponse.ok)) {
                    NativeSupabaseApi.extractErrorMessage(
                        if (!postsResponse.ok) postsResponse.body else songsResponse.body,
                        "Your content could not be loaded"
                    )
                } else null

                val boostCampaigns = mutableListOf<DashboardBoostCampaign>()
                var boostsError: String? = null
                boostsDef.await().let { r ->
                    if (r.ok) {
                        val a = NativeSupabaseApi.parseJsonArray(r.body)
                        val postIds = (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("post_id")?.takeIf { it.isNotBlank() } }.distinct()
                        val titles = mutableMapOf<String, String>()
                        if (postIds.isNotEmpty()) {
                            val idFilter = postIds.joinToString(",")
                            val postRows = api.get("user_posts?select=id,caption,post_type&id=in.($idFilter)")
                            if (postRows.ok) {
                                val rows = NativeSupabaseApi.parseJsonArray(postRows.body)
                                for (i in 0 until rows.length()) {
                                    val row = rows.optJSONObject(i) ?: continue
                                    titles[row.optString("id")] = row.optString("caption").ifBlank { "Post" }
                                }
                            }
                            val songRows = api.get("posted_songs?select=id,title&id=in.($idFilter)")
                            if (songRows.ok) {
                                val rows = NativeSupabaseApi.parseJsonArray(songRows.body)
                                for (i in 0 until rows.length()) {
                                    val row = rows.optJSONObject(i) ?: continue
                                    titles[row.optString("id")] = row.optString("title").ifBlank { "Song" }
                                }
                            }
                        }
                        for (i in 0 until a.length()) {
                            val row = a.optJSONObject(i) ?: continue
                            val postId = row.optString("post_id", "")
                            boostCampaigns.add(
                                DashboardBoostCampaign(
                                    id = row.optString("id", i.toString()),
                                    postId = postId,
                                    postTitle = titles[postId] ?: "Boosted content",
                                    status = row.optString("status", "unknown"),
                                    goal = row.optString("goal", ""),
                                    niche = row.optString("niche", ""),
                                    budgetCoins = row.optLong("budget_coins", 0L),
                                    spentCoins = row.optLong("spent_coins", 0L),
                                    viewsGained = row.optLong("views_gained", 0L),
                                    followersGained = row.optLong("followers_gained", 0L),
                                    engagementGained = row.optLong("engagement_gained", 0L),
                                    createdAt = row.optString("created_at", ""),
                                    completedAt = row.optString("completed_at", "")
                                )
                            )
                        }
                    } else {
                        boostsError = NativeSupabaseApi.extractErrorMessage(r.body, "Boost campaigns are temporarily unavailable")
                    }
                }

                var withdrawalStatus: WithdrawalStatus? = null
                var withdrawalError: String? = null
                withdrawalStatusDef.await().let { r ->
                    if (r.ok) {
                        withdrawalStatus = parseWithdrawalStatus(r.body)
                        if (withdrawalStatus == null) {
                            withdrawalError = "Withdrawal status could not be read"
                        }
                    } else {
                        withdrawalError = NativeSupabaseApi.extractErrorMessage(
                            r.body, "Withdrawal status could not be loaded"
                        )
                    }
                }

                val withdrawals = mutableListOf<WithdrawalHistoryItem>()
                var withdrawalsError: String? = null
                withdrawDef.await().let { r ->
                    if (r.ok) {
                        val a = NativeSupabaseApi.parseJsonArray(r.body)
                        for (i in 0 until a.length()) {
                            val o = a.optJSONObject(i) ?: continue
                            withdrawals.add(
                                WithdrawalHistoryItem(
                                    id = o.optString("id", i.toString()),
                                    amountLocal = o.optDouble("amount_local", 0.0),
                                    currencyCode = o.optString("currency_code", "USD"),
                                    payoutMethod = "payout",
                                    status = o.optString("status", "pending"),
                                    createdAt = o.optString("created_at", "")
                                )
                            )
                        }
                    } else {
                        withdrawalsError = NativeSupabaseApi.extractErrorMessage(r.body, "Withdrawal history could not be loaded")
                    }
                }
                // Request history RPC carries richer rows (KSh amount,
                // masked phone, failure reason); prefer it, then any
                // requests embedded in the state payload, then the
                // withdrawal_requests table fallback.
                var listedWithdrawals: List<WithdrawalHistoryItem> = emptyList()
                withdrawalListDef.await().let { r ->
                    if (r.ok) listedWithdrawals = parseWithdrawalRequests(r.body)
                }
                val effectiveWithdrawals = listedWithdrawals.takeIf { it.isNotEmpty() }
                    ?: withdrawalStatus?.requests?.takeIf { it.isNotEmpty() }
                    ?: withdrawals

                val rate = economyRow?.optDouble("payout_ksh_per_coin", 0.0)?.takeIf { it > 0.0 }
                    ?: economyRow?.optDouble("coin_value_ksh", 0.0)?.takeIf { it > 0.0 }
                    ?: 0.0

                val rpcFollowers = followObj?.optLong("followers_count", 0L) ?: 0L
                val exactFollowers = if (followObj == null || rpcFollowers == 0L) {
                    api.countExact("follows?select=id&following_id=$ownerFilter") ?: rpcFollowers
                } else {
                    rpcFollowers
                }
                val rpcViews = statsObj?.optLong("total_views", statsObj.optLong("views", 0L)) ?: 0L
                val effectiveViews = maxOf(rpcViews, topPosts.sumOf { it.viewsCount })
                val exactSubs = if (subsArr != null) {
                    subsArr.length().toLong()
                } else {
                    api.countExact("subscriptions?select=id&subscribed_to_id=eq.$uid") ?: 0L
                }

                Result.success(
                    DashboardBundle(
                        walletCoins = walletRow?.optLong("balance", 0L) ?: 0L,
                        coinRateKsh = rate,
                        minWithdrawalCoins = economyRow?.optLong("min_withdrawal_coins", 100L)?.coerceAtLeast(10L) ?: 100L,
                        followersCount = exactFollowers,
                        subscribersCount = exactSubs,
                        views90d = effectiveViews,
                        organicViews90d = maxOf(monetizationObj?.optLong("organic_views_90d", 0L) ?: 0L, organicViewsFromDaily),
                        subscribers90d = maxOf(monetizationObj?.optLong("subscribers_90d", 0L) ?: 0L, subscribersFromDaily),
                        monetizableViews = if (monetizationObj?.optBoolean("is_eligible", false) == true && monetizationObj?.has("monetizable_views") == true && monetizationObj?.isNull("monetizable_views") == false) monetizationObj.optLong("monetizable_views") else null,
                        isMonetizationEligible = monetizationObj?.optBoolean("is_eligible", false) ?: false,
                        giftEarningsCoins = giftCoins,
                        songEarningsCoins = songCoins,
                        minOrganicViews = 100_000L,
                        minFollowers = 5_000L,
                        minSubscribers = 50L,
                        isVerified = resolvedIsVerified,
                        badgeEntitlementType = resolvedEntitlement,
                        badgeExpiresAt = resolvedExpiresAt,
                        badgeReviewState = badgeReviewState,
                        badgeReviewPlan = badgeReviewPlan,
                        badgeReviewNote = badgeReviewNote,
                        verificationStatus = verReqRow?.optString("status", "none")?.takeIf { it.isNotBlank() && it != "null" } ?: "none",
                        subscriptionPriceKsh = profRow?.optInt("subscription_price_ksh", 0) ?: 0,
                        subscribersFreeAllContent = profRow?.optBoolean("subscribers_free_all_content", false) ?: false,
                        topPosts = topPosts,
                        publishedContentCount = publishedContentCount,
                        withdrawals = effectiveWithdrawals,
                        inviteWin = inviteWin,
                        dailyAnalytics = dailyAnalytics,
                        accountDisplayName = profRow?.optString("display_name", "") ?: "",
                        accountUsername = profRow?.optString("username", "") ?: "",
                        accountCreatedAt = profRow?.optString("created_at", "") ?: "",
                        accountUserId = uid,
                        boostCampaigns = boostCampaigns,
                        analyticsError = analyticsError,
                        boostsError = boostsError,
                        contentError = contentError,
                        withdrawalsError = withdrawalsError,
                        earnings = earningsSummary,
                        withdrawal = withdrawalStatus,
                        withdrawalError = withdrawalError,
                        hasClaimedArtistProfile = profRow?.optString("apple_music_artist_id").orEmpty().isNotBlank(),
                        monetizationPathway = monetizationCountdown?.optString("pathway", "") ?: "",
                        monetizationWaitDays = monetizationCountdown?.optInt("wait_days", 30)?.takeIf { it > 0 } ?: 30,
                        monetizationDaysElapsed = monetizationCountdown?.takeIf { it.has("days_elapsed") && !it.isNull("days_elapsed") }?.optInt("days_elapsed"),
                        monetizationDaysRemaining = monetizationCountdown?.takeIf { it.has("days_remaining") && !it.isNull("days_remaining") }?.optInt("days_remaining"),
                        monetizationEligibleAt = monetizationCountdown?.optString("eligible_at")?.takeIf { it.isNotBlank() && it != "null" },
                        monetizationCountdownComplete = monetizationCountdown?.optBoolean("countdown_complete", false) ?: false,
                        monetizationEligibleNow = monetizationCountdown?.optBoolean("eligible_now", false) ?: false
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Submit a withdrawal request: save the payout details first
     * (`withdrawal_save_payout_details`), then submit the amount
     * (`withdrawal_submit_request`) with an idempotency key kept
     * across retries of the same attempt.
     *
     * The server is the authority: it re-checks the per-country lock,
     * balance and the converted KSh 1,200 minimum, derives and
     * snapshots the KSh amount and rate itself, holds the amount,
     * and creates the in-app/push notification. A replayed
     * idempotency key returns the original request instead of
     * creating a second one; only one open request per creator.
     */
    suspend fun submitWithdrawalRequest(
        phoneNumber: String,
        accountName: String,
        dateOfBirthInput: String,
        amountLocal: String,
        currencyCode: String,
        idempotencyKey: String
    ): Result<WithdrawalSubmitResult> = withContext(Dispatchers.IO) {
        val phone = WithdrawalUiState.normalizePhone(phoneNumber)
            ?: return@withContext Result.failure(
                IllegalArgumentException("Enter a valid phone number, including the country code.")
            )
        if (accountName.isBlank()) {
            return@withContext Result.failure(
                IllegalArgumentException("Enter the name on the phone number.")
            )
        }
        val dateOfBirth = WithdrawalUiState.dobForServer(dateOfBirthInput)
            ?: return@withContext Result.failure(
                IllegalArgumentException("Enter your date of birth as DD/MM/YYYY.")
            )
        val amount = amountLocal.trim().toBigDecimalOrNull()
        if (amount == null || amount <= java.math.BigDecimal.ZERO || amount.scale() > 2) {
            return@withContext Result.failure(
                IllegalArgumentException("Enter a valid withdrawal amount with up to two decimal places.")
            )
        }
        val saveRes = api.rpc(
            "withdrawal_save_payout_details",
            JSONObject().apply {
                put("p_phone", phone)
                put("p_phone_name", accountName.trim())
                put("p_date_of_birth", dateOfBirth)
            }
        )
        if (!saveRes.ok) {
            return@withContext Result.failure(
                IllegalStateException(
                    NativeSupabaseApi.extractErrorMessage(
                        saveRes.body, "Could not save your payout details"
                    )
                )
            )
        }
        val body = JSONObject().apply {
            // BigDecimal serialises as a JSON number without binary
            // rounding; currency/country come from the profile.
            put("p_amount_local", amount)
            put("p_idempotency_key", idempotencyKey)
        }
        val res = api.rpc("withdrawal_submit_request", body)
        if (!res.ok) {
            return@withContext Result.failure(
                IllegalStateException(
                    NativeSupabaseApi.extractErrorMessage(res.body, "Withdrawal request failed")
                )
            )
        }
        val root = rpcRootObject(res.body)
            ?: return@withContext Result.failure(
                IllegalStateException("Withdrawal request failed. Please try again.")
            )
        val error = root.optString("error").takeIf { it.isNotBlank() && it != "null" }
            ?: root.optString("message").takeIf {
                root.optBoolean("success", true) == false && it.isNotBlank() && it != "null"
            }
        if (error != null) {
            return@withContext Result.failure(IllegalStateException(error))
        }
        Result.success(
            WithdrawalSubmitResult(
                requestId = root.optString("withdrawal_id", root.optString("request_id", root.optString("id", ""))),
                status = root.optString("status", "pending"),
                amountLocal = root.optDoubleOrNull("amount_local"),
                currencyCode = root.optString("currency_code", currencyCode),
                amountKes = root.optDoubleOrNull("amount_kes"),
                message = root.optString("message").takeIf { it.isNotBlank() && it != "null" }
            )
        )
    }

    suspend fun updateSubscriptionPricing(priceKsh: Int, subscribersFreeAll: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        if (priceKsh !in setOf(50, 100, 300, 600, 1200)) {
            return@withContext Result.failure(IllegalArgumentException("Choose one of the supported monthly prices"))
        }
        val uid = api.currentUserId() ?: return@withContext Result.failure(IllegalStateException("Sign in required"))
        val fnRes = api.invokeEdgeFunction(
            "set-subscription-price",
            JSONObject()
                .put("subscription_price_ksh", priceKsh)
                .put("subscribers_free_all_content", subscribersFreeAll)
        )
        if (fnRes.ok) return@withContext Result.success(Unit)

        val patch = api.patch(
            "profiles?user_id=eq.$uid",
            JSONObject()
                .put("subscription_price_ksh", priceKsh)
                .put("subscribers_free_all_content", subscribersFreeAll),
            prefer = "return=minimal"
        )
        if (patch.ok) Result.success(Unit) else Result.failure(IllegalStateException("Could not save pricing"))
    }
    // ---------------------------------------------------- withdrawal parsing

    private fun rpcRootObject(body: String): JSONObject? = runCatching {
        val trimmed = body.trim()
        when {
            trimmed.startsWith("[") ->
                NativeSupabaseApi.parseJsonArray(trimmed).optJSONObject(0)
            trimmed.startsWith("{") -> JSONObject(trimmed)
            else -> null
        }
    }.getOrNull()

    private fun JSONObject.optDoubleOrNull(key: String): Double? =
        if (!has(key) || isNull(key)) null
        else optDouble(key, Double.NaN).takeIf { it.isFinite() }

    private fun JSONObject.optStringOrNull(vararg keys: String): String? {
        for (key in keys) {
            val value = optString(key).trim()
            if (value.isNotBlank() && value != "null") return value
        }
        return null
    }

    private fun JSONObject.optBooleanOrNull(vararg keys: String): Boolean? {
        for (key in keys) {
            if (has(key) && !isNull(key)) return optBoolean(key, false)
        }
        return null
    }

    /**
     * Parse `withdrawal_get_state()`. Defensive about nesting/aliases
     * while the backend contract is aligned, strict about the lock:
     * only an explicit `country_unlocked: true` (or `unlocked: true` /
     * `locked: false`) unlocks; anything missing stays locked.
     */
    private fun parseWithdrawalStatus(body: String): WithdrawalStatus? {
        val root = rpcRootObject(body) ?: return null
        val country = root.optJSONObject("country") ?: JSONObject()
        val currency = root.optJSONObject("currency") ?: JSONObject()
        val saved = root.optJSONObject("saved_details")
            ?: root.optJSONObject("saved_payout_details")
        val countryUnlocked = root.optBooleanOrNull(
                "withdrawals_unlocked", "country_unlocked", "unlocked"
            )
            ?: country.optBooleanOrNull("unlocked")
            ?: root.optBooleanOrNull("locked")?.let { !it }
            ?: country.optBooleanOrNull("locked")?.let { !it }
            ?: false
        val requestsArray = root.optJSONArray("requests")
            ?: root.optJSONArray("withdrawal_requests")
            ?: root.optJSONArray("history")
        val requests = mutableListOf<WithdrawalHistoryItem>()
        if (requestsArray != null) {
            for (i in 0 until requestsArray.length()) {
                val o = requestsArray.optJSONObject(i) ?: continue
                requests.add(
                    WithdrawalHistoryItem(
                        id = o.optStringOrNull("withdrawal_id", "id", "request_id") ?: i.toString(),
                        amountLocal = o.optDoubleOrNull("amount_local")
                            ?: o.optDoubleOrNull("amount") ?: 0.0,
                        currencyCode = o.optStringOrNull("currency_code") ?: "KES",
                        payoutMethod = o.optStringOrNull("payout_method") ?: "phone",
                        status = o.optStringOrNull("status") ?: "pending",
                        createdAt = o.optStringOrNull("created_at", "submitted_at") ?: "",
                        amountKes = o.optDoubleOrNull("amount_kes"),
                        currencySymbol = o.optStringOrNull("currency_symbol") ?: "",
                        phoneMasked = o.optStringOrNull("phone_masked", "masked_phone")
                            ?: o.optStringOrNull("phone_number")
                                ?.let { WithdrawalUiState.maskPhone(it) },
                        accountName = o.optStringOrNull("phone_name", "account_name", "name_on_phone"),
                        adminNote = o.optStringOrNull(
                            "failure_reason", "admin_note", "reviewer_note",
                            "rejection_reason", "note"
                        ),
                        updatedAt = o.optStringOrNull("updated_at", "reviewed_at", "paid_at")
                    )
                )
            }
        }
        return WithdrawalStatus(
            countryCode = root.optStringOrNull("country_code")
                ?: country.optStringOrNull("code", "country_code") ?: "",
            countryName = root.optStringOrNull("country_name")
                ?: country.optStringOrNull("name", "country_name") ?: "",
            countryUnlocked = countryUnlocked,
            lockedMessage = root.optStringOrNull("locked_reason", "locked_message", "lock_message")
                ?: country.optStringOrNull("locked_message", "message"),
            currencyCode = root.optStringOrNull("currency_code")
                ?: currency.optStringOrNull("code", "currency_code") ?: "KES",
            currencySymbol = root.optStringOrNull("currency_symbol")
                ?: currency.optStringOrNull("symbol", "currency_symbol")
                ?: if ((root.optStringOrNull("currency_code") ?: "KES") == "KES") "KSh" else "",
            minorUnits = root.optInt(
                "minor_units", currency.optInt("minor_units", 2)
            ).coerceIn(0, 3),
            balanceLocal = root.optDoubleOrNull("available_local")
                ?: root.optDoubleOrNull("balance_local")
                ?: root.optDoubleOrNull("withdrawable_balance"),
            balanceKes = root.optDoubleOrNull("available_kes")
                ?: root.optDoubleOrNull("balance_kes"),
            minAmountKes = root.optDoubleOrNull("minimum_kes")
                ?: root.optDoubleOrNull("min_amount_kes")
                ?: WithdrawalUiState.MIN_AMOUNT_KES,
            minAmountLocal = root.optDoubleOrNull("minimum_local")
                ?: root.optDoubleOrNull("min_amount_local"),
            kesPerUsd = root.optDoubleOrNull("kes_rate")
                ?: root.optDoubleOrNull("kes_per_usd"),
            ratePerUsd = root.optDoubleOrNull("exchange_rate")
                ?: root.optDoubleOrNull("rate_per_usd"),
            pendingMonthlyDispatchLocal =
                root.optDoubleOrNull("pending_monthly_dispatch_local"),
            monthlyDispatchRule = root.optStringOrNull("monthly_dispatch_rule"),
            savedDetails = saved?.let { details ->
                val phone = details.optStringOrNull("phone_number", "phone")
                val masked = details.optStringOrNull("masked_phone", "phone_masked")
                val name = details.optStringOrNull(
                    "phone_name", "account_name", "name_on_phone", "name"
                )
                val dob = details.optStringOrNull("date_of_birth", "dob")
                if (phone == null && masked == null && name == null && dob == null) null
                else SavedWithdrawalDetails(
                    phoneNumber = phone ?: "",
                    phoneMasked = masked
                        ?: phone?.let { WithdrawalUiState.maskPhone(it) } ?: "",
                    accountName = name ?: "",
                    dateOfBirth = dob ?: "",
                    dateOfBirthSet = details.optBooleanOrNull("date_of_birth_set")
                        ?: (dob != null),
                    countryCode = details.optStringOrNull("country_code") ?: ""
                )
            },
            requests = requests
        )
    }
    /** Parse `withdrawal_list_my_requests()` (array, or wrapped object). */
    private fun parseWithdrawalRequests(body: String): List<WithdrawalHistoryItem> {
        val array = runCatching {
            val trimmed = body.trim()
            when {
                trimmed.startsWith("[") -> NativeSupabaseApi.parseJsonArray(trimmed)
                trimmed.startsWith("{") -> {
                    val root = JSONObject(trimmed)
                    root.optJSONArray("requests")
                        ?: root.optJSONArray("withdrawals")
                        ?: root.optJSONArray("items")
                }
                else -> null
            }
        }.getOrNull() ?: return emptyList()
        val items = mutableListOf<WithdrawalHistoryItem>()
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            items.add(
                WithdrawalHistoryItem(
                    id = o.optStringOrNull("withdrawal_id", "id", "request_id")
                        ?: i.toString(),
                    amountLocal = o.optDoubleOrNull("received_amount_local")
                        ?: o.optDoubleOrNull("amount_local")
                        ?: o.optDoubleOrNull("amount") ?: 0.0,
                    currencyCode = o.optStringOrNull(
                        "received_currency_code", "currency_code"
                    ) ?: "KES",
                    payoutMethod = o.optStringOrNull("payout_method") ?: "phone",
                    status = o.optStringOrNull("status") ?: "pending",
                    createdAt = o.optStringOrNull("created_at", "submitted_at") ?: "",
                    amountKes = o.optDoubleOrNull("amount_kes"),
                    currencySymbol = o.optStringOrNull("currency_symbol") ?: "",
                    phoneMasked = o.optStringOrNull("masked_phone", "phone_masked"),
                    accountName = o.optStringOrNull(
                        "phone_name", "account_name", "name_on_phone"
                    ),
                    adminNote = o.optStringOrNull(
                        "failure_reason", "admin_note", "rejection_reason", "note"
                    ) ?: o.optStringOrNull("manual_reference")
                        ?.let { "Reference: $it" },
                    updatedAt = o.optStringOrNull(
                        "dispatched_at", "updated_at", "reviewed_at"
                    )
                )
            )
        }
        return items
    }
}
