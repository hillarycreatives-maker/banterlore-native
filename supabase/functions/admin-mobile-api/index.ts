import { createClient, type SupabaseClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";

const ALLOWED_ORIGINS = new Set([
  "https://banterlore.app",
  "https://www.banterlore.app",
  "https://appassets.androidplatform.net",
  "http://localhost:5173",
  "http://localhost:8080",
  "http://localhost:3000",
]);

function getCorsHeaders(req: Request): Record<string, string> {
  const origin = req.headers.get("origin") || "";
  return {
    "Access-Control-Allow-Origin": ALLOWED_ORIGINS.has(origin) ? origin : "https://banterlore.app",
    "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
    "Access-Control-Allow-Methods": "POST, OPTIONS",
    "Vary": "Origin",
  };
}

const json = (req: Request, body: Record<string, unknown>, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { ...getCorsHeaders(req), "Content-Type": "application/json", "Cache-Control": "no-store" },
  });

type Client = SupabaseClient<any, "public", any>;

async function writeAudit(
  admin: Client,
  actorId: string,
  roles: string[],
  action: string,
  targetType: string,
  targetId: string | null,
  title: string,
  metadata: Record<string, unknown> = {},
) {
  const { error } = await admin.from("admin_audit_logs").insert({
    actor_id: actorId,
    actor_roles: roles,
    action,
    target_type: targetType,
    target_count: 1,
    title,
    action_url: null,
    metadata: { target_id: targetId, ...metadata },
  });
  if (error) console.error("[admin-mobile-api] audit write failed:", error.message);
}

async function snapshot(admin: Client) {
  const [
    profilesResult, rolesResult, burnedResult, postsResult, flaggedPostsResult, songsResult,
    streamsResult, verificationsResult, payoutsResult,
    usersCount, newUsersCount, postsCount, songsCount, livesCount,
    verificationsCount, payoutsCount, burnedCount, flaggedCount,
    inviteCampaignsCount, draftInviteCampaignsCount, inviteAttributionsCount, creditedInvitesCount, pendingInviteRewardsCount,
    paidPermanentBadgeOrdersCount, pendingBadgeOrdersCount, activeBadgeSubscriptionsCount, pendingBadgeIdentityReviewsCount,
    permanentBadgeRevenueResult, subscriptionBadgeRevenueResult, inviteRewardsCreditedResult,
  ] = await Promise.all([
    admin.from("profiles")
      .select("id,user_id,username,display_name,avatar_url,is_verified,created_at")
      .order("created_at", { ascending: false }).limit(100),
    admin.from("user_roles").select("user_id,role").limit(1000),
    admin.from("burned_users").select("user_id").eq("status", "burned").limit(1000),
    admin.from("user_posts")
      .select("id,user_id,post_type,caption,media_url,thumbnail_url,moderation_status,xenon_status,xenon_reason,views_count,created_at")
      .order("created_at", { ascending: false }).limit(60),
    admin.from("user_posts")
      .select("id,post_type,caption,media_url,thumbnail_url,moderation_status,xenon_status,xenon_reason,created_at")
      .or("xenon_status.eq.flagged,xenon_status.eq.review,xenon_status.eq.held,moderation_status.eq.held,moderation_status.eq.blurred")
      .order("created_at", { ascending: false }).limit(50),
    admin.from("posted_songs")
      .select("id,user_id,title,artist_name,audio_url,cover_art_url,image_url,is_active,plays_count,created_at")
      .order("created_at", { ascending: false }).limit(50),
    admin.from("streams")
      .select("id,user_id,title,is_live,viewer_count,started_at,room_status")
      .eq("is_live", true).order("started_at", { ascending: false }).limit(30),
    admin.from("verification_requests")
      .select("id,user_id,status,created_at,admin_notes,follower_count,subscriber_count,view_count")
      .order("created_at", { ascending: false }).limit(40),
    admin.from("withdrawal_requests")
      .select("id,user_id,amount_local,currency_code,payout_account_id,status,created_at")
      .order("created_at", { ascending: false }).limit(40),
    admin.from("profiles").select("id", { count: "exact", head: true }),
    admin.from("profiles").select("id", { count: "exact", head: true })
      .gte("created_at", new Date(Date.now() - 7 * 86400000).toISOString()),
    admin.from("user_posts").select("id", { count: "exact", head: true }),
    admin.from("posted_songs").select("id", { count: "exact", head: true }),
    admin.from("streams").select("id", { count: "exact", head: true }).eq("is_live", true),
    admin.from("verification_requests").select("id", { count: "exact", head: true }).eq("status", "pending"),
    admin.from("withdrawal_requests").select("id", { count: "exact", head: true }).in("status", ["pending", "processing"]),
    admin.from("burned_users").select("id", { count: "exact", head: true }).eq("status", "burned"),
    admin.from("user_posts").select("id", { count: "exact", head: true })
      .or("xenon_status.eq.flagged,xenon_status.eq.review,xenon_status.eq.held,moderation_status.eq.held,moderation_status.eq.blurred"),
    admin.from("invite_win_campaigns").select("id", { count: "exact", head: true })
      .in("status", ["active", "published", "running"]),
    admin.from("invite_win_campaigns").select("id", { count: "exact", head: true }).eq("status", "draft"),
    admin.from("invite_win_attributions").select("id", { count: "exact", head: true }),
    admin.from("invite_win_attributions").select("id", { count: "exact", head: true }).eq("status", "credited"),
    admin.from("invite_win_winners").select("id", { count: "exact", head: true })
      .in("payout_status", ["pending", "approved", "processing"]),
    admin.from("badge_purchase_orders").select("id", { count: "exact", head: true })
      .eq("status", "paid").eq("plan", "permanent"),
    admin.from("badge_purchase_orders").select("id", { count: "exact", head: true }).in("status", ["pending", "initialized"]),
    admin.from("badge_subscriptions").select("id", { count: "exact", head: true }).eq("status", "active"),
    admin.from("badge_identity_applications").select("id", { count: "exact", head: true }).eq("status", "pending"),
    admin.from("badge_purchase_orders").select("amount_kes").eq("status", "paid").eq("plan", "permanent").limit(5000),
    admin.from("badge_subscription_payments").select("amount_kes").eq("status", "paid").limit(5000),
    admin.from("invite_win_winners").select("prize_amount_kes").eq("payout_status", "paid").limit(1000),
  ]);

  const failures = [
    profilesResult.error, rolesResult.error, burnedResult.error, postsResult.error, flaggedPostsResult.error,
    songsResult.error, streamsResult.error, verificationsResult.error, payoutsResult.error,
    permanentBadgeRevenueResult.error, subscriptionBadgeRevenueResult.error, inviteRewardsCreditedResult.error,
  ].filter(Boolean);
  if (failures.length) {
    throw new Error("Admin data could not be loaded completely: " +
      failures.map((e: any) => e.message).join("; "));
  }

  const rolesByUser = new Map<string, string[]>();
  for (const row of rolesResult.data || []) {
    const list = rolesByUser.get(row.user_id) || [];
    list.push(row.role);
    rolesByUser.set(row.user_id, list);
  }
  const burnedIds = new Set((burnedResult.data || []).map((r: any) => String(r.user_id)));
  const profileByAuthId = new Map((profilesResult.data || []).map((p: any) => [String(p.user_id), p]));
  const profileById = new Map((profilesResult.data || []).map((p: any) => [String(p.id), p]));
  const users = (profilesResult.data || []).map((p: any) => ({
    userId: p.user_id,
    username: p.username || "",
    displayName: p.display_name || p.username || "BanterLore Member",
    avatarUrl: p.avatar_url || null,
    isVerified: !!p.is_verified,
    isBurned: burnedIds.has(String(p.user_id)),
    roles: rolesByUser.get(String(p.user_id)) || [],
  }));

  const reports = (flaggedPostsResult.data || [])
    .map((p: any) => ({
      id: p.id,
      contentType: "post",
      targetId: p.id,
      reason: p.xenon_reason || "Content requires moderator review",
      status: p.xenon_status || p.moderation_status || "review",
      createdAt: p.created_at,
      previewCaption: p.caption || "",
      previewMediaUrl: p.thumbnail_url || p.media_url || null,
    }));

  const posts = (postsResult.data || []).map((p: any) => ({
    id: p.id,
    userId: p.user_id,
    postType: p.post_type || "post",
    caption: p.caption || "",
    mediaUrl: p.thumbnail_url || p.media_url || null,
    moderationStatus: p.moderation_status || "active",
    viewsCount: Number(p.views_count || 0),
    createdAt: p.created_at,
  }));
  const songs = (songsResult.data || []).map((s: any) => ({
    id: s.id,
    userId: s.user_id,
    title: s.title || "Untitled",
    artistName: s.artist_name || "Artist",
    audioUrl: s.audio_url || "",
    coverUrl: s.cover_art_url || s.image_url || null,
    isActive: !!s.is_active,
    playCount: Number(s.plays_count || 0),
  }));
  const lives = (streamsResult.data || []).map((s: any) => ({
    id: s.id,
    hostId: s.user_id,
    title: s.title || "Live Stream",
    status: "live",
    viewerCount: Number(s.viewer_count || 0),
    startedAt: s.started_at || "",
  }));
  const verifications = (verificationsResult.data || []).map((v: any) => {
    const profile: any = profileByAuthId.get(String(v.user_id));
    return {
      id: v.id,
      userId: v.user_id,
      displayName: profile?.display_name || profile?.username || String(v.user_id).slice(0, 8),
      reason: v.admin_notes || "",
      status: v.status || "pending",
      createdAt: v.created_at || "",
    };
  });
  const payoutAccountIds = [...new Set((payoutsResult.data || []).map((p: any) => String(p.payout_account_id || "")).filter(Boolean))];
  const payoutAccountsResult = payoutAccountIds.length
    ? await admin.from("creator_payout_accounts").select("id,provider,masked_destination,country_code,currency_code").in("id", payoutAccountIds)
    : { data: [], error: null };
  if (payoutAccountsResult.error) throw payoutAccountsResult.error;
  const payoutAccountById = new Map((payoutAccountsResult.data || []).map((a: any) => [String(a.id), a]));
  const withdrawals = (payoutsResult.data || []).map((p: any) => {
    const profile: any = profileByAuthId.get(String(p.user_id)) || profileById.get(String(p.user_id));
    const account: any = payoutAccountById.get(String(p.payout_account_id));
    return {
      id: p.id,
      userId: profile?.user_id || p.user_id,
      amount: Number(p.amount_local || 0),
      currencyCode: p.currency_code || account?.currency_code || "USD",
      payoutMethod: account?.provider || "pending",
      destination: account?.masked_destination || "",
      status: p.status || "pending",
      createdAt: p.created_at || "",
    };
  });

  return {
    users, reports, posts, songs, lives, verifications, withdrawals,
    appeals: [], tickets: [], blockedKeywords: [],
    metrics: {
      totalUsers: usersCount.count || 0,
      newUsers7d: newUsersCount.count || 0,
      totalPosts: postsCount.count || 0,
      totalSongs: songsCount.count || 0,
      activeLives: livesCount.count || 0,
      pendingVerifications: verificationsCount.count || 0,
      pendingPayouts: payoutsCount.count || 0,
      burnedUsers: burnedCount.count || 0,
      flaggedPosts: flaggedCount.count || 0,
      activeInviteCampaigns: inviteCampaignsCount.count || 0,
      draftInviteCampaigns: draftInviteCampaignsCount.count || 0,
      inviteAttributions: inviteAttributionsCount.count || 0,
      creditedInvites: creditedInvitesCount.count || 0,
      // Monthly Top 5 referral rewards. Legacy keys alias the same
      // values for older clients; the underlying invite_win_winners
      // table / prize_amount_kes column names are unchanged.
      pendingInviteRewards: pendingInviteRewardsCount.count || 0,
      pendingInviteWinners: pendingInviteRewardsCount.count || 0,
      paidPermanentBadges: paidPermanentBadgeOrdersCount.count || 0,
      pendingBadgeOrders: pendingBadgeOrdersCount.count || 0,
      activeBadgeSubscriptions: activeBadgeSubscriptionsCount.count || 0,
      pendingBadgeIdentityReviews: pendingBadgeIdentityReviewsCount.count || 0,
      permanentBadgeRevenueKes: (permanentBadgeRevenueResult.data || []).reduce((sum: number, row: any) => sum + Number(row.amount_kes || 0), 0),
      subscriptionBadgeRevenueKes: (subscriptionBadgeRevenueResult.data || []).reduce((sum: number, row: any) => sum + Number(row.amount_kes || 0), 0),
      inviteRewardsCreditedKes: (inviteRewardsCreditedResult.data || []).reduce((sum: number, row: any) => sum + Number(row.prize_amount_kes || 0), 0),
      invitePrizesPaidKes: (inviteRewardsCreditedResult.data || []).reduce((sum: number, row: any) => sum + Number(row.prize_amount_kes || 0), 0),
    },
  };
}

async function financeSnapshot(admin: Client) {
  const [withdrawalsResult, permanentResult, subscriptionsResult, rewardsResult] = await Promise.all([
    admin.from("withdrawal_requests")
      .select("id,user_id,amount_local,currency_code,payout_account_id,status,created_at")
      .order("created_at", { ascending: false }).limit(100),
    admin.from("badge_purchase_orders").select("amount_kes")
      .eq("status", "paid").eq("plan", "permanent").limit(5000),
    admin.from("badge_subscription_payments").select("amount_kes")
      .eq("status", "paid").limit(5000),
    admin.from("invite_win_winners").select("prize_amount_kes")
      .eq("payout_status", "paid").limit(1000),
  ]);
  const failures = [withdrawalsResult.error, permanentResult.error, subscriptionsResult.error, rewardsResult.error].filter(Boolean);
  if (failures.length) throw new Error("Finance data could not be loaded completely: " +
    failures.map((e: any) => e.message).join("; "));

  const accountIds = [...new Set((withdrawalsResult.data || [])
    .map((p: any) => String(p.payout_account_id || "")).filter(Boolean))];
  const accountsResult = accountIds.length
    ? await admin.from("creator_payout_accounts")
      .select("id,provider,masked_destination,country_code,currency_code").in("id", accountIds)
    : { data: [], error: null };
  if (accountsResult.error) throw accountsResult.error;
  const accounts = new Map((accountsResult.data || []).map((a: any) => [String(a.id), a]));
  const withdrawals = (withdrawalsResult.data || []).map((p: any) => {
    const account: any = accounts.get(String(p.payout_account_id));
    return {
      id: p.id,
      userId: p.user_id,
      amount: Number(p.amount_local || 0),
      currencyCode: p.currency_code || account?.currency_code || "KES",
      payoutMethod: account?.provider || "pending",
      destination: account?.masked_destination || "",
      countryCode: account?.country_code || null,
      status: p.status || "pending",
      createdAt: p.created_at || "",
    };
  });
  return {
    users: [], reports: [], posts: [], songs: [], lives: [], verifications: [],
    withdrawals, appeals: [], tickets: [], blockedKeywords: [],
    metrics: {
      pendingPayouts: withdrawals.filter((w: any) => ["pending", "processing"].includes(w.status)).length,
      permanentBadgeRevenueKes: (permanentResult.data || []).reduce((sum: number, row: any) => sum + Number(row.amount_kes || 0), 0),
      subscriptionBadgeRevenueKes: (subscriptionsResult.data || []).reduce((sum: number, row: any) => sum + Number(row.amount_kes || 0), 0),
      inviteRewardsCreditedKes: (rewardsResult.data || []).reduce((sum: number, row: any) => sum + Number(row.prize_amount_kes || 0), 0),
      invitePrizesPaidKes: (rewardsResult.data || []).reduce((sum: number, row: any) => sum + Number(row.prize_amount_kes || 0), 0),
    },
  };
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: getCorsHeaders(req) });
  if (req.method !== "POST") return json(req, { error: "Method not allowed" }, 405);

  const url = Deno.env.get("SUPABASE_URL") || "";
  const anon = Deno.env.get("SUPABASE_ANON_KEY") || "";
  const service = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") || "";
  if (!url || !anon || !service) return json(req, { error: "Server configuration missing" }, 500);

  const authorization = req.headers.get("Authorization") || "";
  if (!authorization.startsWith("Bearer ")) return json(req, { error: "Authentication required" }, 401);

  const userClient = createClient(url, anon, {
    global: { headers: { Authorization: authorization } },
    auth: { persistSession: false, autoRefreshToken: false },
  });
  const { data: authData, error: authError } = await userClient.auth.getUser();
  if (authError || !authData?.user) return json(req, { error: "Invalid session" }, 401);

  const admin = createClient(url, service, {
    auth: { persistSession: false, autoRefreshToken: false },
  });
  const { data: roleRows, error: roleError } = await admin
    .from("user_roles").select("role").eq("user_id", authData.user.id);
  if (roleError) return json(req, { error: "Could not verify administrator role" }, 500);
  const roles = (roleRows || []).map((r: any) => String(r.role));
  const isPlatformAdmin = roles.some((r: string) => ["admin", "super_admin"].includes(r));
  const isFinanceAdminOnly = !isPlatformAdmin && roles.includes("finance_admin");
  if (!isPlatformAdmin && !isFinanceAdminOnly) {
    return json(req, { error: "Administrator privileges required" }, 403);
  }

  let payload: Record<string, unknown>;
  try { payload = await req.json(); } catch { return json(req, { error: "Invalid JSON body" }, 400); }
  const action = String(payload.action || "snapshot");

  // Finance administrators receive a separate, read-only snapshot containing
  // only payout and finance totals. They cannot call any platform moderation,
  // verification, account, livestream, or service-role mutation action.
  if (isFinanceAdminOnly) {
    if (action !== "snapshot") {
      return json(req, { error: "Finance administrators have read-only finance access." }, 403);
    }
    try {
      return json(req, { success: true, data: await financeSnapshot(admin) });
    } catch (error) {
      const message = error instanceof Error ? error.message : "Finance data could not be loaded";
      console.error("[admin-mobile-api] finance snapshot failed:", message);
      return json(req, { error: message }, 500);
    }
  }

  try {
    if (action === "snapshot") {
      return json(req, { success: true, data: await snapshot(admin) });
    }

    if (action === "burn_user" || action === "unburn_user") {
      const targetId = String(payload.userId || "");
      if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(targetId)) {
        return json(req, { error: "Invalid user ID" }, 400);
      }
      if (targetId === authData.user.id) return json(req, { error: "You cannot suspend your own administrator account" }, 400);

      const { data: targetRoles, error: targetRoleError } = await admin.from("user_roles")
        .select("role").eq("user_id", targetId);
      if (targetRoleError) throw targetRoleError;
      if ((targetRoles || []).some((r: any) => ["admin", "super_admin"].includes(String(r.role)))) {
        return json(req, { error: "Platform administrator accounts cannot be suspended through this control" }, 403);
      }

      const { data: existing, error: findError } = await admin.from("burned_users")
        .select("id,email,reason,burned_by,scheduled_deletion_at,status")
        .eq("user_id", targetId).maybeSingle();
      if (findError) throw findError;

      if (action === "unburn_user") {
        const { error: removeError } = await admin.from("burned_users").delete().eq("user_id", targetId);
        if (removeError) throw removeError;
        const { error: unbanError } = await admin.auth.admin.updateUserById(targetId, { ban_duration: "none" });
        if (unbanError) {
          if (existing) await admin.from("burned_users").insert({
            user_id: targetId,
            email: existing.email || "",
            reason: existing.reason || "Community guidelines action",
            burned_by: existing.burned_by || authData.user.id,
            scheduled_deletion_at: existing.scheduled_deletion_at,
            status: "burned",
          });
          throw unbanError;
        }
      } else {
        const reason = String(payload.reason || "Community guidelines action").trim().slice(0, 500);
        const { data: target, error: userError } = await admin.auth.admin.getUserById(targetId);
        if (userError || !target?.user) return json(req, { error: "Target account was not found" }, 404);
        const { error: banError } = await admin.auth.admin.updateUserById(targetId, { ban_duration: "2160h" });
        if (banError) throw banError;

        const values = {
          user_id: targetId,
          email: target.user.email || "",
          reason,
          burned_by: authData.user.id,
          status: "burned",
          scheduled_deletion_at: new Date(Date.now() + 90 * 86400000).toISOString(),
        };
        const result = existing?.id
          ? await admin.from("burned_users").update(values).eq("id", existing.id)
          : await admin.from("burned_users").insert(values);
        if (result.error) {
          await admin.auth.admin.updateUserById(targetId, { ban_duration: "none" });
          throw result.error;
        }
      }

      await writeAudit(admin, authData.user.id, roles, action.toUpperCase(), "user", targetId,
        action === "burn_user" ? "Account suspended for 90 days with scheduled deletion review" : "Account restored by administrator",
        { reason: String(payload.reason || "").slice(0, 300) });
      return json(req, { success: true });
    }
    if (action === "set_verification") {
      const targetId = String(payload.userId || "");
      const grant = payload.grant === true;
      const requestId = String(payload.requestId || "");
      const badgeType = String(payload.badgeType || "verified");
      if (!["verified", "blue", "red"].includes(badgeType)) return json(req, { error: "Unsupported badge type" }, 400);
      const { data, error } = await userClient.rpc("admin_set_verification_badge", {
        p_target_user_id: targetId, p_grant: grant, p_badge_type: badgeType,
      });
      if (error) throw error;
      if (requestId) {
        const { data: reviewedRequest, error: requestError } = await admin.from("verification_requests").update({
          status: grant ? "approved" : "rejected",
          reviewed_at: new Date().toISOString(),
          reviewed_by: authData.user.id,
        }).eq("id", requestId).eq("user_id", targetId).select("id");
        if (requestError) throw requestError;
        if (!reviewedRequest?.length) return json(req, { error: "Verification request not found for this user" }, 404);
      }
      await writeAudit(admin, authData.user.id, roles, grant ? "GRANT_VERIFICATION" : "REVOKE_VERIFICATION",
        "user", targetId, grant ? "Verification granted" : "Verification revoked");
      return json(req, { success: true, result: data });
    }

    if (action === "set_payout_status") {
      return json(req, {
        error: "Withdrawal status is controlled by signed payout-provider events. Administrators cannot manually mark a payout successful."
      }, 403);
    }

    if (action === "end_live") {
      const streamId = String(payload.streamId || "");
      const { data, error } = await admin.from("streams")
        .update({ is_live: false, ended_at: new Date().toISOString(), room_status: "ended" })
        .eq("id", streamId).eq("is_live", true).select("id");
      if (error) throw error;
      if (!data?.length) return json(req, { error: "Live stream was not found or has already ended" }, 404);
      await writeAudit(admin, authData.user.id, roles, "END_LIVE_STREAM", "stream", streamId, "Live stream ended");
      return json(req, { success: true });
    }

    if (action === "end_all_live") {
      const { data, error } = await admin.from("streams")
        .update({ is_live: false, ended_at: new Date().toISOString(), room_status: "ended" })
        .eq("is_live", true).select("id");
      if (error) throw error;
      await writeAudit(admin, authData.user.id, roles, "END_ALL_LIVE_STREAMS", "stream", null,
        "All active livestreams ended", { count: data?.length || 0 });
      return json(req, { success: true, endedCount: data?.length || 0 });
    }

    if (action === "set_song_status") {
      const songId = String(payload.songId || "");
      const active = payload.active === true;
      const { data, error } = await admin.from("posted_songs")
        .update({ is_active: active }).eq("id", songId).select("id");
      if (error) throw error;
      if (!data?.length) return json(req, { error: "Release not found" }, 404);
      await writeAudit(admin, authData.user.id, roles, active ? "APPROVE_SONG" : "HOLD_SONG",
        "release", songId, active ? "Release approved" : "Release placed on hold");
      return json(req, { success: true });
    }

    if (action === "set_post_status") {
      const postId = String(payload.postId || "");
      const status = String(payload.status || "");
      if (!["active", "blurred", "held"].includes(status)) return json(req, { error: "Unsupported post status" }, 400);
      const updateValues = status === "blurred"
        ? { moderation_status: "blurred", xenon_status: "flagged_blurred", xenon_reason: String(payload.reason || "Sensitive content — viewer discretion advised").slice(0, 500) }
        : status === "held"
          ? { moderation_status: "held", xenon_status: "flagged", xenon_reason: String(payload.reason || "Held for moderator review").slice(0, 500) }
          : { moderation_status: "active", xenon_status: "clean", xenon_reason: null };
      const { data, error } = await admin.from("user_posts")
        .update(updateValues).eq("id", postId).select("id");
      if (error) throw error;
      if (!data?.length) return json(req, { error: "Post not found" }, 404);
      await writeAudit(admin, authData.user.id, roles, "SET_POST_MODERATION",
        "post", postId, "Post moderation status updated", { status });
      return json(req, { success: true });
    }

    if (action === "clear_safety_flag") {
      const postId = String(payload.postId || "");
      const { data, error } = await admin.from("user_posts")
        .update({ xenon_status: "clean", xenon_reason: null, moderation_status: "active" })
        .eq("id", postId).select("id");
      if (error) throw error;
      if (!data?.length) return json(req, { error: "Flagged post not found" }, 404);
      await writeAudit(admin, authData.user.id, roles, "CLEAR_SAFETY_FLAG",
        "post", postId, "Safety flag cleared");
      return json(req, { success: true });
    }


    return json(req, { error: "Unsupported admin action" }, 400);
  } catch (error) {
    const message = error instanceof Error ? error.message : "Admin action failed";
    console.error("[admin-mobile-api]", action, message);
    return json(req, { error: message }, 500);
  }
});
