import { serve } from "https://deno.land/std@0.177.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.45.4";

const SUPABASE_URL = Deno.env.get("SUPABASE_URL") || "";
const SUPABASE_SERVICE_ROLE_KEY = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") || "";

const supabaseAdmin = createClient(SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY, {
  auth: { persistSession: false, autoRefreshToken: false },
});

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

const PLATFORM_ADMIN_ROLES = new Set(["admin", "super_admin"]);
const MODERATOR_ROLES = new Set(["admin", "super_admin", "moderator", "moderation_admin", "reports_reviewer", "content_moderator", "user_moderator"]);
const SUPPORT_ROLES = new Set(["admin", "super_admin", "chat_support", "user_liaison", "community_admin", "engagement_manager"]);
const EDITOR_ROLES = new Set(["admin", "super_admin", "content_admin", "stories_editor", "comics_editor", "characters_editor"]);
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

const APPROVED_ROUTE_PREFIXES = [
  "/", "/notifications", "/messages", "/profile", "/artist-profile", "/post/", "/song/",
  "/comic/", "/user/", "/hashtag/", "/sound/", "/unavailable-song/", "/search", "/explore",
  "/stories", "/story/", "/live", "/settings/", "/messages/settings", "/admin",
];

const RATE_LIMITS: Record<string, { windowSeconds: number; maxRequests: number }> = {
  direct_message: { windowSeconds: 60, maxRequests: 30 },
  group_message: { windowSeconds: 60, maxRequests: 40 },
  follow: { windowSeconds: 60, maxRequests: 60 },
  friend_connection: { windowSeconds: 60, maxRequests: 60 },
  like: { windowSeconds: 60, maxRequests: 90 },
  comment: { windowSeconds: 60, maxRequests: 40 },
  comment_like: { windowSeconds: 60, maxRequests: 90 },
  comment_reply: { windowSeconds: 60, maxRequests: 40 },
  repost: { windowSeconds: 60, maxRequests: 40 },
  banter_share: { windowSeconds: 60, maxRequests: 40 },
  live_started: { windowSeconds: 300, maxRequests: 10 },
  gift: { windowSeconds: 60, maxRequests: 40 },
  song_request: { windowSeconds: 300, maxRequests: 10 },
  contact_match: { windowSeconds: 300, maxRequests: 30 },
  friend_post: { windowSeconds: 300, maxRequests: 30 },
  friend_activity: { windowSeconds: 300, maxRequests: 30 },
  trend_alert: { windowSeconds: 300, maxRequests: 25 },
  suggestion: { windowSeconds: 300, maxRequests: 25 },
  daily_highlight: { windowSeconds: 3600, maxRequests: 10 },
  staff_event: { windowSeconds: 60, maxRequests: 40 },
  admin_announcement: { windowSeconds: 300, maxRequests: 20 },
  admin_broadcast: { windowSeconds: 3600, maxRequests: 3 },
};

const jsonResponse = (body: Record<string, unknown>, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { ...corsHeaders, "Content-Type": "application/json", "Cache-Control": "no-store" },
  });

function normalizeActionUrl(rawUrl: unknown): { ok: true; value: string | null } | { ok: false; error: string } {
  if (rawUrl === null || rawUrl === undefined) return { ok: true, value: null };
  const trimmed = String(rawUrl).trim();
  if (!trimmed) return { ok: true, value: null };
  if (trimmed.length > 500) return { ok: false, error: "actionUrl exceeds maximum length" };

  let normalized = trimmed;
  if (normalized === "#verification-badge-details") normalized = "/notifications#verification-badge-details";
  else if (normalized === "#open-recovery-phone") normalized = "/notifications#open-recovery-phone";

  if (!normalized.startsWith("/") || normalized.startsWith("//") || normalized.includes("\\") || normalized.includes("..") || /[\u0000-\u001F\u007F]/.test(normalized)) {
    return { ok: false, error: "actionUrl must be an approved internal Banterlore route" };
  }
  const lower = normalized.toLowerCase();
  if (lower.startsWith("/http:") || lower.startsWith("/https:") || lower.includes("javascript:") || lower.includes("data:") || lower.includes("vbscript:")) {
    return { ok: false, error: "actionUrl contains forbidden scheme" };
  }
  const pathOnly = normalized.split(/[?#]/)[0] || "/";
  const allowed = APPROVED_ROUTE_PREFIXES.some((p) => (p.endsWith("/") ? pathOnly.startsWith(p) : pathOnly === p || pathOnly.startsWith(`${p}/`)));
  if (!allowed) return { ok: false, error: `Unsupported internal actionUrl route: ${pathOnly}` };
  return { ok: true, value: normalized };
}

interface ResolvedRecipient {
  inputId: string;
  authUserId: string;
  profileId: string | null;
  allIds: string[];
}

async function resolveCallerContext(authUserId: string) {
  const { data: prof } = await supabaseAdmin.from("profiles").select("id, user_id").eq("user_id", authUserId).maybeSingle();
  const callerIds = Array.from(new Set([authUserId, prof?.id].filter(Boolean).map(String)));
  const { data: roleRows } = await supabaseAdmin.from("user_roles").select("role").in("user_id", callerIds);
  const roles = Array.from(new Set((roleRows || []).map((r: any) => String(r.role || "").trim().toLowerCase()).filter(Boolean)));
  return {
    callerAuthId: authUserId,
    callerProfileId: prof?.id ? String(prof.id) : null,
    callerIds,
    roles,
    isPlatformAdmin: roles.some((r) => PLATFORM_ADMIN_ROLES.has(r)),
    isModerator: roles.some((r) => MODERATOR_ROLES.has(r)),
    isSupport: roles.some((r) => SUPPORT_ROLES.has(r)),
    isEditor: roles.some((r) => EDITOR_ROLES.has(r)),
  };
}

async function resolveAndValidateRecipients(rawIds: string[]): Promise<ResolvedRecipient[]> {
  const uniqueInputs = Array.from(new Set(rawIds.map((id) => String(id || "").trim()).filter((id) => UUID_RE.test(id))));
  if (!uniqueInputs.length) return [];
  const [byUserRes, byProfileRes] = await Promise.all([
    supabaseAdmin.from("profiles").select("id, user_id").in("user_id", uniqueInputs),
    supabaseAdmin.from("profiles").select("id, user_id").in("id", uniqueInputs),
  ]);
  const byAnyId = new Map<string, { id: string | null; user_id: string }>();
  for (const row of [...(byUserRes.data || []), ...(byProfileRes.data || [])]) {
    if (!row?.user_id) continue;
    const rec = { id: row.id ? String(row.id) : null, user_id: String(row.user_id) };
    byAnyId.set(rec.user_id, rec);
    if (rec.id) byAnyId.set(rec.id, rec);
  }
  const deduped = new Map<string, ResolvedRecipient>();
  for (const inputId of uniqueInputs) {
    const matched = byAnyId.get(inputId);
    if (!matched || deduped.has(matched.user_id)) continue;
    deduped.set(matched.user_id, {
      inputId,
      authUserId: matched.user_id,
      profileId: matched.id,
      allIds: Array.from(new Set([matched.user_id, matched.id].filter(Boolean) as string[])),
    });
  }
  return Array.from(deduped.values());
}

async function verifyRecipientsFollowAuthor(
  recipients: ResolvedRecipient[],
  authorIds: string[],
): Promise<{ ok: boolean; unavailable?: boolean }> {
  if (!recipients.length) return { ok: false };
  const recipientAliases = [...new Set(recipients.flatMap((recipient) => recipient.allIds))];
  const { data, error } = await supabaseAdmin
    .from("follows")
    .select("follower_id")
    .in("follower_id", recipientAliases)
    .in("following_id", authorIds);
  if (error) {
    console.error("[send-notification] follower recipient check failed:", error.message);
    return { ok: false, unavailable: true };
  }
  const followerIds = new Set((data || []).map((row) => String(row.follower_id)));
  return { ok: recipients.every((recipient) => recipient.allIds.some((id) => followerIds.has(id))) };
}

async function isBlockedPair(callerIds: string[], targetIds: string[]): Promise<boolean> {
  const [aRes, bRes] = await Promise.all([
    supabaseAdmin.from("blocked_users").select("id").in("blocker_id", targetIds).in("blocked_id", callerIds).limit(1).maybeSingle(),
    supabaseAdmin.from("blocked_users").select("id").in("blocker_id", callerIds).in("blocked_id", targetIds).limit(1).maybeSingle(),
  ]);
  return Boolean(aRes.data || bRes.data);
}

async function checkRateLimit(userId: string, actionKey: string): Promise<boolean> {
  const cfg = RATE_LIMITS[actionKey] || RATE_LIMITS.staff_event;
  const { data, error } = await supabaseAdmin.rpc("consume_notification_rate_limit", {
    p_user_id: userId,
    p_action_key: actionKey,
    p_window_seconds: cfg.windowSeconds,
    p_max_requests: cfg.maxRequests,
  });
  if (error) {
    console.error("[send-notification] rate limit check error:", error.message);
    return false;
  }
  return data === true;
}

async function verifyEventAuthorization(params: {
  eventType: string;
  eventId: string | null;
  actionUrl: string | null;
  caller: Awaited<ReturnType<typeof resolveCallerContext>>;
  recipients: ResolvedRecipient[];
}): Promise<{ ok: true; canonicalActionUrl: string | null; auditAction: string | null } | { ok: false; status: number; error: string }> {
  const { eventType, eventId, actionUrl, caller, recipients } = params;

  switch (eventType) {
    case "admin_broadcast":
      if (!caller.isPlatformAdmin) return { ok: false, status: 403, error: "Only platform administrators may broadcast notifications" };
      return { ok: true, canonicalActionUrl: actionUrl || "/notifications", auditAction: "admin_broadcast" };

    case "admin_announcement":
      if (!caller.isPlatformAdmin) return { ok: false, status: 403, error: "Only platform administrators may send arbitrary announcements" };
      if (!recipients.length) return { ok: false, status: 400, error: "At least one valid recipient is required" };
      return { ok: true, canonicalActionUrl: actionUrl || "/notifications", auditAction: "admin_announcement" };

    case "direct_message": {
      if (recipients.length !== 1) return { ok: false, status: 403, error: "Direct message notifications must target exactly one recipient" };
      const recipient = recipients[0];
      if (caller.callerIds.includes(recipient.authUserId)) return { ok: false, status: 403, error: "Cannot send a DM notification to yourself" };
      if (await isBlockedPair(caller.callerIds, recipient.allIds)) return { ok: false, status: 403, error: "Notification blocked by user privacy rules" };
      const fiveMinAgo = new Date(Date.now() - 5 * 60 * 1000).toISOString();
      const dmQuery = eventId && UUID_RE.test(eventId)
        ? supabaseAdmin.from("direct_messages").select("id").eq("id", eventId).in("sender_id", caller.callerIds).in("receiver_id", recipient.allIds).limit(1)
        : supabaseAdmin.from("direct_messages").select("id").in("sender_id", caller.callerIds).in("receiver_id", recipient.allIds).gte("created_at", fiveMinAgo).order("created_at", { ascending: false }).limit(1);
      const { data: dmRows, error: dmErr } = await dmQuery;
      if (dmErr || !dmRows?.length) return { ok: false, status: 403, error: "Verified direct message event not found" };
      if (actionUrl?.startsWith("/messages/")) {
        const urlSender = actionUrl.slice("/messages/".length).split(/[/?#]/)[0];
        if (urlSender && !caller.callerIds.includes(urlSender)) return { ok: false, status: 403, error: "Notification sender mismatch" };
      }
      return { ok: true, canonicalActionUrl: actionUrl || `/messages/${caller.callerAuthId}`, auditAction: null };
    }

    case "song_request": {
      if (recipients.length !== 1) return { ok: false, status: 403, error: "Song request notifications must target exactly one artist" };
      const recipient = recipients[0];
      if (caller.callerIds.includes(recipient.authUserId)) return { ok: false, status: 403, error: "Cannot notify yourself for a song request" };
      if (await isBlockedPair(caller.callerIds, recipient.allIds)) return { ok: false, status: 403, error: "Notification blocked by user privacy rules" };
      const fiveMinAgo = new Date(Date.now() - 5 * 60 * 1000).toISOString();
      const srQuery = eventId && UUID_RE.test(eventId)
        ? supabaseAdmin.from("song_requests").select("id").eq("id", eventId).in("requester_user_id", caller.callerIds).in("artist_user_id", recipient.allIds).limit(1)
        : supabaseAdmin.from("song_requests").select("id").in("requester_user_id", caller.callerIds).in("artist_user_id", recipient.allIds).gte("created_at", fiveMinAgo).limit(1);
      const { data: srRows, error: srErr } = await srQuery;
      if (srErr || !srRows?.length) return { ok: false, status: 403, error: "Verified song request record not found" };
      return { ok: true, canonicalActionUrl: actionUrl || "/artist-profile?tab=tracks", auditAction: null };
    }

    case "contact_match": {
      if (recipients.length !== 1 || recipients[0].authUserId !== caller.callerAuthId) return { ok: false, status: 403, error: "Contact match notifications may only notify the signed-in caller" };
      if (!eventId || !UUID_RE.test(eventId)) return { ok: false, status: 400, error: "Matched contact profile eventId is required" };
      const { data: matchedProf } = await supabaseAdmin.from("profiles").select("id, user_id").eq("user_id", eventId).maybeSingle();
      if (!matchedProf || matchedProf.user_id === caller.callerAuthId) return { ok: false, status: 403, error: "Matched contact profile not found" };
      if (await isBlockedPair(caller.callerIds, [String(matchedProf.user_id), String(matchedProf.id)])) return { ok: false, status: 403, error: "Contact is blocked" };
      return { ok: true, canonicalActionUrl: actionUrl || `/user/${matchedProf.user_id}`, auditAction: null };
    }

    case "report_received": {
      if (recipients.length !== 1 || recipients[0].authUserId !== caller.callerAuthId) {
        return { ok: false, status: 403, error: "Report receipt notifications may only target the reporting user" };
      }
      return { ok: true, canonicalActionUrl: actionUrl || "/notifications", auditAction: null };
    }

    case "moderation_report": {
      if (!caller.isModerator && !caller.isPlatformAdmin) {
        return { ok: false, status: 403, error: "Moderator privileges required for moderation reports" };
      }
      if (!recipients.length) return { ok: false, status: 400, error: "At least one moderation recipient is required" };
      const recipientAliases = [...new Set(recipients.flatMap((recipient) => recipient.allIds))];
      const { data: roleRows, error: roleError } = await supabaseAdmin
        .from("user_roles")
        .select("user_id, role")
        .in("user_id", recipientAliases);
      if (roleError) return { ok: false, status: 503, error: "Could not verify moderation recipients" };
      const moderatorIds = new Set((roleRows || [])
        .filter((row) => MODERATOR_ROLES.has(String(row.role || "").toLowerCase()))
        .map((row) => String(row.user_id)));
      if (!recipients.every((recipient) => recipient.allIds.some((id) => moderatorIds.has(id)))) {
        return { ok: false, status: 403, error: "Moderation reports may only target moderators" };
      }
      return { ok: true, canonicalActionUrl: actionUrl || "/admin", auditAction: null };
    }

    case "moderation_feedback":
    case "content_warning": {
      if (!caller.isModerator) return { ok: false, status: 403, error: "Moderator privileges required for moderation notifications" };
      if (recipients.length !== 1) return { ok: false, status: 400, error: "Moderation notification requires a single recipient" };
      return { ok: true, canonicalActionUrl: actionUrl || "/notifications", auditAction: null };
    }

    case "release_approved": {
      if (!caller.isEditor) return { ok: false, status: 403, error: "Editorial privileges required for release approval notifications" };
      if (recipients.length !== 1 || !eventId || !UUID_RE.test(eventId)) return { ok: false, status: 400, error: "Release approval requires a single recipient and song eventId" };
      const { data: song } = await supabaseAdmin.from("posted_songs").select("id, user_id, is_active").eq("id", eventId).in("user_id", recipients[0].allIds).maybeSingle();
      if (!song || song.is_active !== true) return { ok: false, status: 403, error: "Approved release record not found or inactive" };
      return { ok: true, canonicalActionUrl: actionUrl || "/artist-profile?tab=tracks", auditAction: null };
    }

    case "verification_granted": {
      if (!caller.isPlatformAdmin) return { ok: false, status: 403, error: "Platform admin privileges required for verification notifications" };
      if (recipients.length !== 1) return { ok: false, status: 400, error: "Verification notification requires a single recipient" };
      const recipient = recipients[0];
      const [{ data: badge }, { data: reqRow }, { data: prof }] = await Promise.all([
        supabaseAdmin.from("verification_badges").select("id").in("user_id", recipient.allIds).limit(1).maybeSingle(),
        supabaseAdmin.from("verification_requests").select("id, status").in("user_id", recipient.allIds).eq("status", "approved").limit(1).maybeSingle(),
        supabaseAdmin.from("profiles").select("is_verified").eq("user_id", recipient.authUserId).maybeSingle(),
      ]);
      if (!badge && !reqRow && prof?.is_verified !== true) return { ok: false, status: 403, error: "Verified badge grant record not found for recipient" };
      return { ok: true, canonicalActionUrl: actionUrl || "/notifications#verification-badge-details", auditAction: null };
    }

    case "support_update": {
      if (!caller.isSupport) return { ok: false, status: 403, error: "Support privileges required for support ticket updates" };
      if (recipients.length !== 1 || !eventId || !UUID_RE.test(eventId)) return { ok: false, status: 400, error: "Support update requires a single recipient and ticket eventId" };
      const { data: ticket } = await supabaseAdmin.from("support_tickets").select("id").eq("id", eventId).in("user_id", recipients[0].allIds).maybeSingle();
      if (!ticket) return { ok: false, status: 403, error: "Support ticket not found for recipient" };
      return { ok: true, canonicalActionUrl: actionUrl || "/notifications", auditAction: null };
    }

    case "group_message": {
      if (!eventId || !UUID_RE.test(eventId)) return { ok: false, status: 400, error: "Group message notification requires a valid group eventId" };
      if (!recipients.length) return { ok: false, status: 400, error: "At least one group recipient is required" };
      const { data: memberRow } = await supabaseAdmin
        .from("group_members")
        .select("id")
        .eq("group_id", eventId)
        .in("user_id", caller.callerIds)
        .limit(1)
        .maybeSingle();
      if (!memberRow) {
        return { ok: false, status: 403, error: "Only current group members may send group notifications" };
      }

      // A valid sender must not be able to fan out a group push to arbitrary accounts.
      const recipientAliases = [...new Set(recipients.flatMap((recipient) => recipient.allIds))];
      const { data: recipientMemberships, error: membershipError } = await supabaseAdmin
        .from("group_members")
        .select("user_id")
        .eq("group_id", eventId)
        .in("user_id", recipientAliases);
      if (membershipError) {
        console.error("[send-notification] group recipient membership check failed:", membershipError.message);
        return { ok: false, status: 503, error: "Could not verify group notification recipients" };
      }
      const groupMemberIds = new Set((recipientMemberships || []).map((row) => String(row.user_id)));
      const allRecipientsAreMembers = recipients.every((recipient) =>
        recipient.allIds.some((id) => groupMemberIds.has(id))
      );
      if (!allRecipientsAreMembers) {
        return { ok: false, status: 403, error: "Every group notification recipient must be a member of the target group" };
      }
      return { ok: true, canonicalActionUrl: actionUrl || `/messages/groups/${eventId}`, auditAction: null };
    }

    case "live_started": {
      if (!recipients.length) return { ok: false, status: 400, error: "At least one live stream recipient is required" };
      if (!eventId || !UUID_RE.test(eventId)) return { ok: false, status: 400, error: "Live alert requires a valid stream eventId" };
      const { data: streamRow } = await supabaseAdmin
        .from("streams")
        .select("id, user_id, is_live")
        .eq("id", eventId)
        .maybeSingle();
      if (!streamRow || !caller.callerIds.includes(String(streamRow.user_id || ""))) {
        if (!caller.isPlatformAdmin) return { ok: false, status: 403, error: "Only the stream host may send live_started alerts" };
      } else {
        const followerCheck = await verifyRecipientsFollowAuthor(recipients, [String(streamRow.user_id)]);
        if (followerCheck.unavailable) return { ok: false, status: 503, error: "Could not verify live alert recipients" };
        if (!followerCheck.ok) return { ok: false, status: 403, error: "Live alerts may only target followers of the stream host" };
      }
      return { ok: true, canonicalActionUrl: actionUrl || `/live?stream=${eventId}&from=push`, auditAction: null };
    }

    case "gift": {
      if (recipients.length !== 1) return { ok: false, status: 403, error: "Gift notifications must target exactly one recipient" };
      const recipient = recipients[0];
      if (caller.callerIds.includes(recipient.authUserId)) return { ok: false, status: 403, error: "Cannot notify yourself for a gift" };
      if (await isBlockedPair(caller.callerIds, recipient.allIds)) return { ok: false, status: 403, error: "Notification blocked by user privacy rules" };
      if (!eventId || !UUID_RE.test(eventId)) return { ok: false, status: 400, error: "Gift notification requires a valid gift transaction eventId" };
      const { data: giftRow, error: giftError } = await supabaseAdmin
        .from("gift_transactions")
        .select("id")
        .eq("id", eventId)
        .in("sender_id", caller.callerIds)
        .in("recipient_id", recipient.allIds)
        .maybeSingle();
      if (giftError || !giftRow) return { ok: false, status: 403, error: "Verified gift transaction not found for recipient" };
      return { ok: true, canonicalActionUrl: actionUrl || "/notifications", auditAction: null };
    }

    case "follow":
    case "friend_connection": {
      if (recipients.length !== 1) return { ok: false, status: 403, error: "Follow notification requires a single recipient" };
      const recipient = recipients[0];
      if (caller.callerIds.includes(recipient.authUserId)) return { ok: false, status: 403, error: "Cannot notify yourself for following" };
      if (await isBlockedPair(caller.callerIds, recipient.allIds)) return { ok: false, status: 403, error: "Notification blocked by user privacy rules" };
      const { data: fRow } = await supabaseAdmin.from("follows").select("id").in("follower_id", caller.callerIds).in("following_id", recipient.allIds).limit(1).maybeSingle();
      if (!fRow) return { ok: false, status: 403, error: "Verified follow record not found" };
      return { ok: true, canonicalActionUrl: actionUrl || `/user/${caller.callerAuthId}`, auditAction: null };
    }

    case "like": {
      if (recipients.length !== 1) return { ok: false, status: 403, error: "Like notification requires a single recipient" };
      const recipient = recipients[0];
      if (caller.callerIds.includes(recipient.authUserId)) return { ok: false, status: 403, error: "Cannot notify yourself for a like" };
      if (!eventId || !UUID_RE.test(eventId)) return { ok: false, status: 400, error: "Like notification requires a valid post or track eventId" };
      if (await isBlockedPair(caller.callerIds, recipient.allIds)) return { ok: false, status: 403, error: "Notification blocked by user privacy rules" };
      const [{ data: r1 }, { data: r2 }, { data: postRow }, { data: songRow }] = await Promise.all([
        supabaseAdmin.from("reactions").select("id").eq("content_id", eventId).in("user_id", caller.callerIds).limit(1).maybeSingle(),
        supabaseAdmin.from("reactions").select("id").eq("post_id", eventId).in("user_id", caller.callerIds).limit(1).maybeSingle(),
        supabaseAdmin.from("user_posts").select("id, user_id").eq("id", eventId).maybeSingle(),
        supabaseAdmin.from("posted_songs").select("id, user_id").eq("id", eventId).maybeSingle(),
      ]);
      const ownerId = postRow?.user_id || songRow?.user_id || null;
      if (!(r1 || r2) || !ownerId || !recipient.allIds.includes(String(ownerId))) {
        return { ok: false, status: 403, error: "Verified like and content owner not found" };
      }
      return { ok: true, canonicalActionUrl: actionUrl || (songRow ? `/song/${eventId}` : `/post/${eventId}`), auditAction: null };
    }

    case "repost": {
      if (recipients.length !== 1) return { ok: false, status: 403, error: "Repost notification requires a single recipient" };
      const recipient = recipients[0];
      if (caller.callerIds.includes(recipient.authUserId)) return { ok: false, status: 403, error: "Cannot notify yourself for a repost" };
      if (!eventId || !UUID_RE.test(eventId)) return { ok: false, status: 400, error: "Repost notification requires a valid post or track eventId" };
      if (await isBlockedPair(caller.callerIds, recipient.allIds)) return { ok: false, status: 403, error: "Notification blocked by user privacy rules" };
      const [{ data: repostRow }, { data: postRow }, { data: songRow }] = await Promise.all([
        supabaseAdmin.from("reposts").select("id").eq("post_id", eventId).in("user_id", caller.callerIds).limit(1).maybeSingle(),
        supabaseAdmin.from("user_posts").select("id, user_id").eq("id", eventId).maybeSingle(),
        supabaseAdmin.from("posted_songs").select("id, user_id").eq("id", eventId).maybeSingle(),
      ]);
      const ownerId = postRow?.user_id || songRow?.user_id || null;
      if (!repostRow || !ownerId || !recipient.allIds.includes(String(ownerId))) {
        return { ok: false, status: 403, error: "Verified repost and content owner not found" };
      }
      return { ok: true, canonicalActionUrl: actionUrl || (songRow ? `/song/${eventId}` : `/post/${eventId}`), auditAction: null };
    }

    case "comment": {
      if (recipients.length !== 1) return { ok: false, status: 403, error: "Comment notification requires a single recipient" };
      const recipient = recipients[0];
      if (caller.callerIds.includes(recipient.authUserId)) return { ok: false, status: 403, error: "Cannot notify yourself for a comment" };
      if (!eventId || !UUID_RE.test(eventId)) return { ok: false, status: 400, error: "Comment notification requires a valid content eventId" };
      if (await isBlockedPair(caller.callerIds, recipient.allIds)) return { ok: false, status: 403, error: "Notification blocked by user privacy rules" };
      const [{ data: c1 }, { data: c2 }, { data: c3 }, { data: c4 }, { data: postRow }, { data: songRow }, { data: storyRow }] = await Promise.all([
        supabaseAdmin.from("comments").select("id, parent_id").eq("post_id", eventId).in("user_id", caller.callerIds).order("created_at", { ascending: false }).limit(1).maybeSingle(),
        supabaseAdmin.from("comments").select("id, parent_id").eq("media_id", eventId).in("user_id", caller.callerIds).order("created_at", { ascending: false }).limit(1).maybeSingle(),
        supabaseAdmin.from("comments").select("id, parent_id").eq("story_id", eventId).in("user_id", caller.callerIds).order("created_at", { ascending: false }).limit(1).maybeSingle(),
        supabaseAdmin.from("comments").select("id, parent_id").eq("song_id", eventId).in("user_id", caller.callerIds).order("created_at", { ascending: false }).limit(1).maybeSingle(),
        supabaseAdmin.from("user_posts").select("id, user_id").eq("id", eventId).maybeSingle(),
        supabaseAdmin.from("posted_songs").select("id, user_id").eq("id", eventId).maybeSingle(),
        supabaseAdmin.from("stories").select("id, user_id, author_id").eq("id", eventId).maybeSingle(),
      ]);
      const cRow = c1 || c2 || c3 || c4;
      if (!cRow) return { ok: false, status: 403, error: "Verified comment record not found" };
      let validRecipient = false;
      const contentOwner = postRow?.user_id || songRow?.user_id || storyRow?.user_id || storyRow?.author_id || null;
      if (contentOwner && recipient.allIds.includes(String(contentOwner))) validRecipient = true;
      else if (cRow.parent_id) {
        const { data: parentComment } = await supabaseAdmin.from("comments").select("user_id").eq("id", cRow.parent_id).maybeSingle();
        if (parentComment?.user_id && recipient.allIds.includes(String(parentComment.user_id))) validRecipient = true;
      }
      if (!validRecipient) return { ok: false, status: 403, error: "Comment recipient is neither content owner nor replied author" };
      const fallbackRoute = songRow ? `/song/${eventId}` : storyRow ? `/messages?story_id=${eventId}` : `/post/${eventId}`;
      return { ok: true, canonicalActionUrl: actionUrl || fallbackRoute, auditAction: null };
    }

    case "comment_like": {
      if (recipients.length !== 1) return { ok: false, status: 403, error: "Comment like notification requires a single recipient" };
      const recipient = recipients[0];
      if (caller.callerIds.includes(recipient.authUserId)) return { ok: false, status: 403, error: "Cannot notify yourself for liking your own comment" };
      if (!eventId || !UUID_RE.test(eventId)) return { ok: false, status: 400, error: "Comment like notification requires a valid eventId" };
      if (await isBlockedPair(caller.callerIds, recipient.allIds)) return { ok: false, status: 403, error: "Notification blocked by user privacy rules" };
      const [{ data: commentRow, error: commentError }, { data: reactionRow, error: reactionError }] = await Promise.all([
        supabaseAdmin.from("comments").select("id, user_id, post_id, media_id, song_id, story_id").eq("id", eventId).maybeSingle(),
        supabaseAdmin.from("reactions").select("id").eq("content_id", eventId).eq("content_type", "comment").in("user_id", caller.callerIds).limit(1).maybeSingle(),
      ]);
      if (commentError || !commentRow) return { ok: false, status: 403, error: "Verified liked comment not found" };
      if (reactionError || !reactionRow) return { ok: false, status: 403, error: "Verified comment reaction not found" };
      if (!recipient.allIds.includes(String(commentRow.user_id))) return { ok: false, status: 403, error: "Recipient does not own the liked comment" };
      const targetPostId = commentRow.post_id || commentRow.media_id || commentRow.song_id || commentRow.story_id || eventId;
      const targetRoute = commentRow.song_id ? "song" : commentRow.story_id ? "story" : "post";
      return { ok: true, canonicalActionUrl: actionUrl || `/${targetRoute}/${targetPostId}?comment=${eventId}`, auditAction: null };
    }

    case "comment_reply": {
      if (recipients.length !== 1) return { ok: false, status: 403, error: "Comment reply notification requires a single recipient" };
      const recipient = recipients[0];
      if (caller.callerIds.includes(recipient.authUserId)) return { ok: false, status: 403, error: "Cannot notify yourself for replying to your own comment" };
      if (!eventId || !UUID_RE.test(eventId)) return { ok: false, status: 400, error: "Comment reply notification requires a valid eventId" };
      if (await isBlockedPair(caller.callerIds, recipient.allIds)) return { ok: false, status: 403, error: "Notification blocked by user privacy rules" };
      const { data: commentRow, error: commentError } = await supabaseAdmin
        .from("comments")
        .select("id, user_id, post_id, media_id, song_id, story_id, parent_id")
        .eq("id", eventId)
        .maybeSingle();
      if (commentError || !commentRow || !commentRow.parent_id) {
        return { ok: false, status: 403, error: "Verified reply comment not found" };
      }
      if (!caller.callerIds.includes(String(commentRow.user_id))) {
        return { ok: false, status: 403, error: "Reply author does not match notification caller" };
      }
      const { data: parentComment, error: parentError } = await supabaseAdmin
        .from("comments")
        .select("id, user_id, post_id, media_id, song_id, story_id")
        .eq("id", commentRow.parent_id)
        .maybeSingle();
      if (parentError || !parentComment || !recipient.allIds.includes(String(parentComment.user_id))) {
        return { ok: false, status: 403, error: "Recipient is not the author of the replied-to comment" };
      }
      if ((commentRow.post_id || null) !== (parentComment.post_id || null)
          || (commentRow.media_id || null) !== (parentComment.media_id || null)
          || (commentRow.song_id || null) !== (parentComment.song_id || null)
          || (commentRow.story_id || null) !== (parentComment.story_id || null)) {
        return { ok: false, status: 403, error: "Reply and parent comment do not belong to the same content" };
      }
      const targetPostId = commentRow.post_id || commentRow.media_id || commentRow.song_id || commentRow.story_id || eventId;
      const targetRoute = commentRow.song_id ? "song" : commentRow.story_id ? "story" : "post";
      return { ok: true, canonicalActionUrl: actionUrl || `/${targetRoute}/${targetPostId}?comment=${eventId}`, auditAction: null };
    }

    case "banter_share": {
      if (recipients.length !== 1) return { ok: false, status: 403, error: "Banter share notification requires the single post owner" };
      const recipient = recipients[0];
      if (caller.callerIds.includes(recipient.authUserId)) return { ok: false, status: 403, error: "Cannot notify yourself when bantering your own post" };
      if (!eventId || !UUID_RE.test(eventId)) return { ok: false, status: 400, error: "Banter share notification requires a valid eventId" };
      if (await isBlockedPair(caller.callerIds, recipient.allIds)) return { ok: false, status: 403, error: "Notification blocked by user privacy rules" };
      const tenMinAgo = new Date(Date.now() - 10 * 60 * 1000).toISOString();
      const [{ data: dmShare, error: dmShareError }, { data: postRow }, { data: songRow }] = await Promise.all([
        supabaseAdmin.from("direct_messages")
          .select("id")
          .in("sender_id", caller.callerIds)
          .in("receiver_id", recipient.allIds)
          .gte("created_at", tenMinAgo)
          .or(`message.ilike.%${eventId}%,media_url.ilike.%${eventId}%`)
          .limit(1)
          .maybeSingle(),
        supabaseAdmin.from("user_posts").select("id, user_id").eq("id", eventId).maybeSingle(),
        supabaseAdmin.from("posted_songs").select("id, user_id").eq("id", eventId).maybeSingle(),
      ]);
      const ownerId = postRow?.user_id || songRow?.user_id || null;
      if (dmShareError || !dmShare || !ownerId || !recipient.allIds.includes(String(ownerId))) {
        return { ok: false, status: 403, error: "Verified share message to the content owner not found" };
      }
      return { ok: true, canonicalActionUrl: actionUrl || (songRow ? `/song/${eventId}` : `/post/${eventId}`), auditAction: null };
    }

    case "friend_post":
    case "friend_activity": {
      if (!recipients.length) return { ok: false, status: 400, error: "At least one recipient is required" };
      const isSelfSync = recipients.length === 1 && recipients[0].authUserId === caller.callerAuthId;
      if (!isSelfSync && !caller.isPlatformAdmin) {
        if (!eventId || !UUID_RE.test(eventId)) return { ok: false, status: 400, error: "friend_post requires a valid post or song eventId" };
        const [{ data: postRow }, { data: songRow }] = await Promise.all([
          supabaseAdmin.from("user_posts").select("id, user_id").eq("id", eventId).maybeSingle(),
          supabaseAdmin.from("posted_songs").select("id, user_id").eq("id", eventId).maybeSingle(),
        ]);
        const ownerId = postRow?.user_id || songRow?.user_id || null;
        if (!ownerId || !caller.callerIds.includes(String(ownerId))) {
          return { ok: false, status: 403, error: "Only the post author may broadcast friend_post alerts to followers" };
        }
        const followerCheck = await verifyRecipientsFollowAuthor(recipients, caller.callerIds);
        if (followerCheck.unavailable) return { ok: false, status: 503, error: "Could not verify friend activity recipients" };
        if (!followerCheck.ok) return { ok: false, status: 403, error: "Friend activity recipients must follow the author" };
      }
      return { ok: true, canonicalActionUrl: actionUrl || (eventId && UUID_RE.test(eventId) ? `/post/${eventId}` : "/notifications"), auditAction: null };
    }

    case "trend_alert": {
      if (!recipients.length) return { ok: false, status: 400, error: "At least one recipient is required" };
      const isSelfSync = recipients.length === 1 && recipients[0].authUserId === caller.callerAuthId;
      if (!isSelfSync && !caller.isPlatformAdmin) return { ok: false, status: 403, error: "Trend alerts may only target the signed-in user or be sent by admins" };
      if (eventId && UUID_RE.test(eventId) && recipients.length === 1) {
        const { data: watchedRow } = await supabaseAdmin.from("post_views").select("id").eq("post_id", eventId).in("viewer_id", recipients[0].allIds).limit(1).maybeSingle();
        if (watchedRow) return { ok: false, status: 409, error: "Recipient has already watched this trending post" };
      }
      return { ok: true, canonicalActionUrl: actionUrl || (eventId && UUID_RE.test(eventId) ? `/post/${eventId}` : "/search"), auditAction: null };
    }

    case "suggestion":
    case "daily_highlight": {
      if (!recipients.length) return { ok: false, status: 400, error: "At least one recipient is required" };
      const isSelfSync = recipients.length === 1 && recipients[0].authUserId === caller.callerAuthId;
      if (!isSelfSync && !caller.isPlatformAdmin) return { ok: false, status: 403, error: "Suggestion/highlight alerts may only target the signed-in user or be sent by admins" };
      const isGeneric = !actionUrl || actionUrl === "/notifications" || actionUrl === "/notifications/link";
      return { ok: true, canonicalActionUrl: isGeneric ? "/" : actionUrl, auditAction: null };
    }

    default:
      return { ok: false, status: 400, error: `Unsupported or missing verified eventType '${eventType}'.` };
  }
}

async function fetchAllBroadcastRecipientIds(): Promise<string[]> {
  const PAGE_SIZE = 1000;
  const allIds: string[] = [];
  let lastUserId: string | null = null;
  while (true) {
    let q = supabaseAdmin.from("profiles").select("user_id").not("user_id", "is", null).order("user_id", { ascending: true }).limit(PAGE_SIZE);
    if (lastUserId) q = q.gt("user_id", lastUserId);
    const { data, error } = await q;
    if (error) throw new Error(`Failed loading broadcast recipients: ${error.message}`);
    if (!data?.length) break;
    for (const row of data) {
      const uid = row?.user_id ? String(row.user_id) : "";
      if (uid && UUID_RE.test(uid)) allIds.push(uid);
    }
    lastUserId = String(data[data.length - 1].user_id);
    if (data.length < PAGE_SIZE) break;
  }
  return Array.from(new Set(allIds));
}

async function insertBatchWithRetry(rows: Record<string, unknown>[], maxAttempts = 3): Promise<void> {
  let lastError: any = null;
  for (let attempt = 1; attempt <= maxAttempts; attempt++) {
    const { error } = await supabaseAdmin.from("user_notifications").upsert(rows, { onConflict: "notification_id,user_id", ignoreDuplicates: true });
    if (!error) return;
    lastError = error;
    if (attempt < maxAttempts) await new Promise((r) => setTimeout(r, 250 * attempt));
  }
  throw new Error(lastError?.message || "Failed inserting notification recipient batch");
}

function base64UrlEncode(input: Uint8Array | string): string {
  const bytes = typeof input === "string" ? new TextEncoder().encode(input) : input;
  let binary = "";
  for (let i = 0; i < bytes.length; i++) binary += String.fromCharCode(bytes[i]);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

function pemToArrayBuffer(pem: string): ArrayBuffer {
  const clean = pem.replace(/-----BEGIN [A-Z ]+-----/g, "").replace(/-----END [A-Z ]+-----/g, "").replace(/\s+/g, "");
  const binary = atob(clean);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
  return bytes.buffer;
}

async function getFcmAccessToken(sa: { client_email: string; private_key: string; token_uri?: string }): Promise<string> {
  const now = Math.floor(Date.now() / 1000);
  const signingInput = `${base64UrlEncode(JSON.stringify({ alg: "RS256", typ: "JWT" }))}.${base64UrlEncode(JSON.stringify({
    iss: sa.client_email,
    scope: "https://www.googleapis.com/auth/firebase.messaging",
    aud: sa.token_uri || "https://oauth2.googleapis.com/token",
    exp: now + 3600,
    iat: now,
  }))}`;
  const key = await crypto.subtle.importKey("pkcs8", pemToArrayBuffer(sa.private_key), { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
  const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(signingInput));
  const jwt = `${signingInput}.${base64UrlEncode(new Uint8Array(sig))}`;
  const tokenResp = await fetch(sa.token_uri || "https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion: jwt }),
  });
  const tokenJson = await tokenResp.json();
  if (!tokenResp.ok || !tokenJson?.access_token) throw new Error(`FCM OAuth error: ${JSON.stringify(tokenJson)}`);
  return String(tokenJson.access_token);
}

async function sendFcmBackgroundPushes(params: {
  recipientAuthIds: string[];
  title: string;
  body: string;
  route: string;
  eventType: string;
  notificationId?: string | null;
  dedupKey?: string | null;
  imageUrl?: string | null;
  actorId?: string | null;
  groupId?: string | null;
}): Promise<void> {
  const rawSa = Deno.env.get("FCM_SERVICE_ACCOUNT_JSON");
  if (!rawSa?.trim() || !params.recipientAuthIds.length) return;
  let sa: { project_id?: string; client_email?: string; private_key?: string; token_uri?: string };
  try { sa = JSON.parse(rawSa); } catch (e) { console.warn("[send-notification] Invalid FCM_SERVICE_ACCOUNT_JSON:", e); return; }
  if (!sa.project_id || !sa.client_email || !sa.private_key) return;

  const targetIds = params.recipientAuthIds.slice(0, 500);
  const [{ data: primaryTokenRows }, { data: legacyTokenRows }, { data: profileRows }] = await Promise.all([
    supabaseAdmin.from("user_fcm_tokens").select("id, user_id, fcm_token, account_email, account_handle, account_name").in("user_id", targetIds),
    supabaseAdmin.from("fcm_tokens").select("id, user_id, token").in("user_id", targetIds),
    supabaseAdmin.from("profiles").select("user_id, username, display_name").in("user_id", targetIds),
  ]);

  const seenTok = new Set<string>();
  const tokenRows: any[] = [];
  for (const row of primaryTokenRows || []) {
    const tk = String(row?.fcm_token || "").trim();
    if (!tk || seenTok.has(`${row.user_id}:${tk}`)) continue;
    seenTok.add(`${row.user_id}:${tk}`);
    tokenRows.push({ ...row, _source: "primary" });
  }
  for (const row of legacyTokenRows || []) {
    const tk = String(row?.token || "").trim();
    if (!tk || seenTok.has(`${row.user_id}:${tk}`)) continue;
    seenTok.add(`${row.user_id}:${tk}`);
    tokenRows.push({ id: row.id, user_id: row.user_id, fcm_token: tk, account_email: "", account_handle: "", account_name: "", _source: "legacy" });
  }
  if (!tokenRows.length) return;

  const profileByUid = new Map<string, { username: string; display_name: string }>();
  for (const p of profileRows || []) {
    if (p?.user_id) profileByUid.set(String(p.user_id), { username: String(p.username || ""), display_name: String(p.display_name || "") });
  }

  let accessToken: string;
  try { accessToken = await getFcmAccessToken({ client_email: sa.client_email, private_key: sa.private_key, token_uri: sa.token_uri }); }
  catch (e) { console.warn("[send-notification] Failed obtaining FCM access token:", e); return; }

  const endpoint = `https://fcm.googleapis.com/v1/projects/${sa.project_id}/messages:send`;
  const stalePrimaryIds: string[] = [];
  const staleLegacyIds: string[] = [];

  await Promise.all(
    tokenRows.map(async (row: any) => {
      const uid = String(row.user_id || "");
      const prof = profileByUid.get(uid);
      const dataPayload: Record<string, string> = {
        title: params.title,
        body: params.body,
        route: params.route || "/notifications",
        type: params.eventType || "activity",
        target_user_id: uid,
      };
      const handle = String(row.account_handle || prof?.username || "");
      const displayName = String(row.account_name || prof?.display_name || "");
      const email = String(row.account_email || "");
      if (handle) dataPayload.target_handle = handle;
      if (displayName) dataPayload.target_display_name = displayName;
      if (email) dataPayload.target_email = email;
      if (params.notificationId) dataPayload.notification_id = String(params.notificationId);
      if (params.dedupKey) dataPayload.dedup_key = String(params.dedupKey);
      if (params.imageUrl) dataPayload.image_url = String(params.imageUrl);
      if (params.actorId) dataPayload.actor_id = String(params.actorId);
      if (params.groupId) dataPayload.group_id = String(params.groupId);

      const androidTtl = params.eventType === "live_started" ? "300s" : "86400s";

      try {
        const resp = await fetch(endpoint, {
          method: "POST",
          headers: { Authorization: `Bearer ${accessToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ message: { token: row.fcm_token, android: { priority: "HIGH", ttl: androidTtl }, data: dataPayload } }),
        });
        if (!resp.ok) {
          const errText = await resp.text();
          if (errText.includes("UNREGISTERED") || errText.includes("INVALID_ARGUMENT")) {
            (row._source === "legacy" ? staleLegacyIds : stalePrimaryIds).push(String(row.id));
          } else {
            console.warn("[send-notification] FCM push warning:", resp.status, errText);
          }
        }
      } catch (err) {
        console.warn("[send-notification] FCM network warning:", err);
      }
    })
  );

  if (stalePrimaryIds.length) await supabaseAdmin.from("user_fcm_tokens").delete().in("id", stalePrimaryIds);
  if (staleLegacyIds.length) await supabaseAdmin.from("fcm_tokens").delete().in("id", staleLegacyIds);
}

function formatGroupedActorsServer(names: string[], totalCount: number): string {
  const clean = Array.from(new Set(names.map((n) => String(n || "").trim()).filter(Boolean)));
  const count = Math.max(totalCount, clean.length, 1);
  if (!clean.length) return count > 1 ? `${count} people` : "Someone";
  if (count === 1 || clean.length === 1) return count > 1 ? `${clean[0]} and ${count - 1} ${count - 1 === 1 ? "other" : "others"}` : clean[0];
  if (count === 2 && clean.length >= 2) return `${clean[0]} and ${clean[1]}`;
  if (count === 3 && clean.length >= 3) return `${clean[0]}, ${clean[1]} and ${clean[2]}`;
  if (clean.length >= 3) { const o = Math.max(1, count - 3); return `${clean[0]}, ${clean[1]}, ${clean[2]} and ${o} ${o === 1 ? "other" : "others"}`; }
  const o = Math.max(1, count - 2);
  return `${clean[0]}, ${clean[1]} and ${o} ${o === 1 ? "other" : "others"}`;
}

const extractPostIdFromRoute = (route: string | null) => route?.match(/\/(?:post|song|comic)\/([0-9a-f-]{36})/i)?.[1] || null;
const extractCommentIdFromRoute = (route: string | null) => route?.match(/[?&]comment=([0-9a-f-]{36})/i)?.[1] || null;

async function filterOutMutedRecipients(params: {
  recipientAuthIds: string[];
  eventType: string;
  callerIds: string[];
  eventId: string | null;
  actionUrl: string | null;
}): Promise<string[]> {
  const { recipientAuthIds, eventType, callerIds, eventId, actionUrl } = params;
  if (!recipientAuthIds.length || eventType === "admin_broadcast" || eventType === "admin_announcement") return recipientAuthIds;
  try {
    const { data: muteRows, error: muteError } = await supabaseAdmin.from("user_notification_mutes").select("user_id, mute_type, target_id").in("user_id", recipientAuthIds);
    if (muteError) {
      console.warn("[send-notification] Could not verify mute preferences; suppressing dispatch:", muteError.message);
      return [];
    }
    if (!muteRows?.length) return recipientAuthIds;
    const postId = extractPostIdFromRoute(actionUrl) || (eventId && UUID_RE.test(eventId) ? eventId : null);
    const commentId = extractCommentIdFromRoute(actionUrl) || ((eventType === "comment_like" || eventType === "comment_reply") && eventId && UUID_RE.test(eventId) ? eventId : null);
    const aliases = new Set<string>([eventType.toLowerCase()]);
    if (eventType === "direct_message" || eventType === "group_message") aliases.add("message");
    if (eventType === "live_started") aliases.add("live");
    if (eventType === "trend_topic") aliases.add("trend");
    if (eventType === "friend_post" || eventType === "friend_activity") aliases.add("friend");
    if (eventType === "suggestion" || eventType === "daily_highlight") aliases.add("suggest");
    if (eventType === "friend_connection") aliases.add("follow");
    if (eventType === "release_approved" || eventType === "verification_granted" ||
        eventType === "moderation_feedback" || eventType === "content_warning" ||
        eventType === "report_received" || eventType === "moderation_report" ||
        eventType === "support_update" || eventType === "payout" ||
        eventType === "withdrawal" || eventType === "unlock") aliases.add("system");
    if (eventType === "repost" || eventType === "banter_share") aliases.add("share");
    if (eventType === "friend_post") aliases.add("friend_activity");
    if (eventType === "friend_activity") aliases.add("friend_post");
    const muted = new Set<string>();
    for (const row of muteRows) {
      const uid = String(row.user_id || ""), mType = String(row.mute_type || "").toLowerCase(), tId = String(row.target_id || "").trim();
      if (!uid || !tId) continue;
      if (mType === "category" && (aliases.has(tId.toLowerCase()) || tId.toLowerCase() === "all")) muted.add(uid);
      else if (mType === "user" && callerIds.includes(tId)) muted.add(uid);
      else if (mType === "post" && postId && tId === postId) muted.add(uid);
      else if (mType === "comment" && commentId && tId === commentId) muted.add(uid);
    }
    return recipientAuthIds.filter((id) => !muted.has(id));
  } catch (e) {
    console.warn("[send-notification] Mute filter warning; suppressing dispatch:", e);
    return [];
  }
}

async function resolveGroupedSocialCopy(params: {
  eventType: string;
  eventId: string | null;
  recipientAuthId: string;
  callerAuthId: string;
  fallbackTitle: string;
  fallbackMessage: string;
  actionUrl: string | null;
}) {
  const { eventType, eventId, recipientAuthId, callerAuthId, fallbackTitle, fallbackMessage, actionUrl } = params;
  if (!new Set(["like", "comment", "comment_like", "comment_reply", "repost", "follow"]).has(eventType)) {
    return { isGrouped: false, title: fallbackTitle, message: fallbackMessage, groupTargetKey: null as string | null };
  }
  try {
    let actorIds: string[] = [callerAuthId];
    let actionPhrase = "interacted with your post";
    let headerLabel = "New Activity";
    let targetKey = eventId || recipientAuthId;

    if (eventType === "like" && eventId && UUID_RE.test(eventId)) {
      const [{ data: a }, { data: b }] = await Promise.all([
        supabaseAdmin.from("reactions").select("user_id").eq("content_id", eventId).order("created_at", { ascending: false }).limit(200),
        supabaseAdmin.from("reactions").select("user_id").eq("post_id", eventId).order("created_at", { ascending: false }).limit(200),
      ]);
      actorIds = [callerAuthId, ...[...(a || []), ...(b || [])].map((r: any) => String(r.user_id || "")).filter((id) => id && id !== recipientAuthId)];
      actionPhrase = actionUrl?.startsWith("/song/") ? "liked your track" : "liked your post";
      headerLabel = "Post Likes";
    } else if (eventType === "comment" && eventId && UUID_RE.test(eventId)) {
      const [{ data: a }, { data: b }] = await Promise.all([
        supabaseAdmin.from("comments").select("user_id").eq("post_id", eventId).order("created_at", { ascending: false }).limit(200),
        supabaseAdmin.from("comments").select("user_id").eq("media_id", eventId).order("created_at", { ascending: false }).limit(200),
      ]);
      actorIds = [callerAuthId, ...[...(a || []), ...(b || [])].map((r: any) => String(r.user_id || "")).filter((id) => id && id !== recipientAuthId)];
      actionPhrase = "commented on your post";
      headerLabel = "Post Comments";
    } else if (eventType === "comment_like" && eventId && UUID_RE.test(eventId)) {
      const { data: a } = await supabaseAdmin.from("reactions").select("user_id").eq("content_id", eventId).order("created_at", { ascending: false }).limit(200);
      actorIds = [callerAuthId, ...(a || []).map((r: any) => String(r.user_id || "")).filter((id) => id && id !== recipientAuthId)];
      actionPhrase = "liked your comment";
      headerLabel = "Comment Likes";
    } else if (eventType === "comment_reply" && eventId && UUID_RE.test(eventId)) {
      const { data: a } = await supabaseAdmin.from("comments").select("user_id").eq("parent_id", eventId).order("created_at", { ascending: false }).limit(200);
      actorIds = [callerAuthId, ...(a || []).map((r: any) => String(r.user_id || "")).filter((id) => id && id !== recipientAuthId)];
      actionPhrase = "replied to your comment";
      headerLabel = "Comment Replies";
    } else if (eventType === "repost" && eventId && UUID_RE.test(eventId)) {
      const { data: a } = await supabaseAdmin.from("reposts").select("user_id").eq("post_id", eventId).order("created_at", { ascending: false }).limit(200);
      actorIds = [callerAuthId, ...(a || []).map((r: any) => String(r.user_id || "")).filter((id) => id && id !== recipientAuthId)];
      actionPhrase = "reposted your post";
      headerLabel = "Reposts";
    } else if (eventType === "follow") {
      targetKey = recipientAuthId;
      const since = new Date(Date.now() - 24 * 3600 * 1000).toISOString();
      const { data: a } = await supabaseAdmin.from("follows").select("follower_id").eq("following_id", recipientAuthId).gte("created_at", since).order("created_at", { ascending: false }).limit(200);
      actorIds = [callerAuthId, ...(a || []).map((r: any) => String(r.follower_id || "")).filter((id) => id && id !== recipientAuthId)];
      actionPhrase = "started following you";
      headerLabel = "New Followers";
    }

    const uniqueActors = Array.from(new Set(actorIds.filter(Boolean)));
    if (uniqueActors.length <= 1) {
      return { isGrouped: false, title: fallbackTitle, message: fallbackMessage, groupTargetKey: `${eventType}:${recipientAuthId}:${targetKey}` };
    }

    const topIds = uniqueActors.slice(0, 6);
    const [{ data: byUid }, { data: byPid }] = await Promise.all([
      supabaseAdmin.from("profiles").select("id, user_id, display_name, username").in("user_id", topIds),
      supabaseAdmin.from("profiles").select("id, user_id, display_name, username").in("id", topIds),
    ]);
    const nameMap = new Map<string, string>();
    for (const p of [...(byUid || []), ...(byPid || [])]) {
      const nm = String(p?.display_name || p?.username || "").trim();
      if (!nm) continue;
      if (p?.user_id) nameMap.set(String(p.user_id), nm);
      if (p?.id) nameMap.set(String(p.id), nm);
    }
    const orderedNames: string[] = [];
    for (const id of uniqueActors) {
      const nm = nameMap.get(id);
      if (nm && !orderedNames.includes(nm)) orderedNames.push(nm);
      if (orderedNames.length >= 3) break;
    }
    return {
      isGrouped: true,
      title: headerLabel,
      message: `${formatGroupedActorsServer(orderedNames, uniqueActors.length)} ${actionPhrase}.`,
      groupTargetKey: `${eventType}:${recipientAuthId}:${targetKey}`,
    };
  } catch (e) {
    console.warn("[send-notification] Grouped actor resolution warning:", e);
    return { isGrouped: false, title: fallbackTitle, message: fallbackMessage, groupTargetKey: null as string | null };
  }
}

serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: corsHeaders });
  if (req.method !== "POST") return jsonResponse({ error: "Method not allowed" }, 405);

  try {
    const token = (req.headers.get("Authorization") || "").replace(/^Bearer\s+/i, "").trim();
    if (!token) return jsonResponse({ error: "Missing authorization token" }, 401);
    const { data: authData, error: authErr } = await supabaseAdmin.auth.getUser(token);
    if (authErr || !authData?.user) return jsonResponse({ error: "Unauthorized caller" }, 401);

    let payload: any;
    try { payload = await req.json(); } catch { return jsonResponse({ error: "Invalid JSON payload" }, 400); }

    const caller = await resolveCallerContext(authData.user.id);
    const rawTitle = String(payload?.title || "").trim().slice(0, 180);
    const rawMessage = String(payload?.message || "").trim().slice(0, 1000);
    const requestedTargetType = String(payload?.targetType || "specific").trim().toLowerCase();
    const rawEventType = String(payload?.eventType || "").trim().toLowerCase();
    const eventId = payload?.eventId ? String(payload.eventId).trim() : null;
    const rawActionUrl = payload?.actionUrl ?? payload?.action_url ?? null;

    if (!rawTitle || !rawMessage) return jsonResponse({ error: "Notification title and message are required" }, 400);
    const urlCheck = normalizeActionUrl(rawActionUrl);
    if (!urlCheck.ok) return jsonResponse({ error: urlCheck.error }, 400);

    const effectiveEventType = rawEventType || (requestedTargetType === "all" || requestedTargetType === "broadcast" ? "admin_broadcast" : "");
    if (!effectiveEventType) return jsonResponse({ error: "Missing verified eventType." }, 400);
    if ((requestedTargetType === "all" || requestedTargetType === "broadcast") && effectiveEventType !== "admin_broadcast") {
      return jsonResponse({ error: "Broadcast targetType requires eventType 'admin_broadcast'" }, 400);
    }

    const targetUserIdsInput: string[] = Array.isArray(payload?.targetUserIds)
      ? Array.from(new Set(payload.targetUserIds.map((x: unknown) => String(x || "").trim()).filter(Boolean)))
      : [];
    if (effectiveEventType !== "admin_broadcast" && targetUserIdsInput.length > 50) {
      return jsonResponse({ error: "Specific notifications are capped at 50 recipients per request" }, 400);
    }

    const resolvedRecipients = effectiveEventType === "admin_broadcast" ? [] : await resolveAndValidateRecipients(targetUserIdsInput);
    if (effectiveEventType !== "admin_broadcast" && !resolvedRecipients.length) {
      return jsonResponse({ error: "No valid recipient accounts found" }, 400);
    }

    const authz = await verifyEventAuthorization({ eventType: effectiveEventType, eventId, actionUrl: urlCheck.value, caller, recipients: resolvedRecipients });
    if (!authz.ok) return jsonResponse({ error: authz.error }, authz.status);

    const rateKey = RATE_LIMITS[effectiveEventType] ? effectiveEventType : "staff_event";
    if (!(await checkRateLimit(caller.callerAuthId, rateKey))) {
      return jsonResponse({ error: "Rate limit exceeded for notifications. Please wait before trying again." }, 429);
    }

    const initialRecipientIds = effectiveEventType === "admin_broadcast"
      ? await fetchAllBroadcastRecipientIds()
      : resolvedRecipients.map((r) => r.authUserId);

    const recipientAuthIds = await filterOutMutedRecipients({
      recipientAuthIds: initialRecipientIds,
      eventType: effectiveEventType,
      callerIds: caller.callerIds,
      eventId,
      actionUrl: authz.canonicalActionUrl,
    });
    if (!recipientAuthIds.length) return jsonResponse({ success: true, muted: true, recipients: 0, sent: 0 });

    let finalTitle = rawTitle;
    let finalMessage = rawMessage;
    let groupSummaryKey: string | null = null;

    if (recipientAuthIds.length === 1) {
      const grouped = await resolveGroupedSocialCopy({
        eventType: effectiveEventType,
        eventId,
        recipientAuthId: recipientAuthIds[0],
        callerAuthId: caller.callerAuthId,
        fallbackTitle: rawTitle,
        fallbackMessage: rawMessage,
        actionUrl: authz.canonicalActionUrl,
      });
      finalTitle = grouped.title;
      finalMessage = grouped.message;
      groupSummaryKey = grouped.groupTargetKey;

      if (grouped.isGrouped && groupSummaryKey) {
        const groupDedupe = `group:${groupSummaryKey}`.slice(0, 180);
        const { data: existingGroupNotif } = await supabaseAdmin.from("notifications").select("id").eq("dedupe_key", groupDedupe).maybeSingle();
        if (existingGroupNotif?.id) {
          const nowIso = new Date().toISOString();
          await Promise.all([
            supabaseAdmin.from("notifications").update({ title: finalTitle, message: finalMessage, original_message: finalMessage, action_url: authz.canonicalActionUrl, sender_id: caller.callerAuthId, created_at: nowIso }).eq("id", existingGroupNotif.id),
            supabaseAdmin.from("user_notifications").upsert(
              recipientAuthIds.map((userId) => ({
                user_id: userId,
                notification_id: existingGroupNotif.id,
                is_read: false,
                personalized_message: finalMessage,
                created_at: nowIso,
              })),
              { onConflict: "notification_id,user_id" },
            ),
          ]);
          await sendFcmBackgroundPushes({
            recipientAuthIds,
            title: finalTitle,
            body: finalMessage,
            route: authz.canonicalActionUrl || "/notifications",
            eventType: effectiveEventType,
            notificationId: String(existingGroupNotif.id),
            dedupKey: `group_${groupSummaryKey}_${Date.now()}`,
            imageUrl: payload?.imageUrl ? String(payload.imageUrl) : null,
            actorId: caller.callerAuthId,
          });
          return jsonResponse({ success: true, grouped: true, notificationId: existingGroupNotif.id, recipients: recipientAuthIds.length, sent: recipientAuthIds.length });
        }
      }
    }

    const isRepeatableSocial = effectiveEventType === "follow" || effectiveEventType === "comment" || effectiveEventType === "comment_reply";
    const isSocialBumpable = isRepeatableSocial || effectiveEventType === "like" || effectiveEventType === "comment_like" || effectiveEventType === "repost";

    const rawDedupe =
      groupSummaryKey && finalTitle !== rawTitle
        ? `group:${groupSummaryKey}`.slice(0, 180)
        : effectiveEventType === "banter_share" && eventId
        ? `banter_share:${caller.callerAuthId}:${eventId}:${recipientAuthIds.join(",")}`.slice(0, 200)
        : payload?.dedupeKey
        ? String(payload.dedupeKey).trim().slice(0, 120)
        : payload?.dedupe_key
        ? String(payload.dedupe_key).trim().slice(0, 120)
        : isRepeatableSocial
        ? `${effectiveEventType}:${caller.callerAuthId}:${eventId || recipientAuthIds[0]}:${Date.now()}`.slice(0, 200)
        : eventId
        ? `${effectiveEventType}:${caller.callerAuthId}:${eventId}:${recipientAuthIds.join(",")}`.slice(0, 200)
        : null;

    // Reuse any matching social alert created within the last 30s by our SQL triggers (no duplicate Alert Center row!)
    if (isSocialBumpable && recipientAuthIds.length === 1) {
      const recentIso = new Date(Date.now() - 30 * 1000).toISOString();
      let recentQ = supabaseAdmin.from("notifications").select("id").eq("event_type", effectiveEventType).eq("sender_id", caller.callerAuthId).gte("created_at", recentIso).order("created_at", { ascending: false }).limit(1);
      if (effectiveEventType !== "follow" && eventId) recentQ = recentQ.eq("event_id", eventId);
      const { data: recentTrg } = await recentQ.maybeSingle();
      if (recentTrg?.id) {
        const nowIso = new Date().toISOString();
        try {
          await supabaseAdmin.from("user_notifications").upsert({ user_id: recipientAuthIds[0], notification_id: recentTrg.id, is_read: false, personalized_message: finalMessage, created_at: nowIso }, { onConflict: "notification_id,user_id" });
        } catch (_) {}
        await sendFcmBackgroundPushes({
          recipientAuthIds,
          title: finalTitle,
          body: finalMessage,
          route: authz.canonicalActionUrl || "/notifications",
          eventType: effectiveEventType,
          notificationId: String(recentTrg.id),
          dedupKey: `notif_${recentTrg.id}_${Date.now()}`,
          imageUrl: payload?.imageUrl ? String(payload.imageUrl) : null,
          actorId: caller.callerAuthId,
        });
        return jsonResponse({ success: true, deduplicated: true, notificationId: recentTrg.id, recipients: 1, sent: 1 });
      }
    }

    if (rawDedupe) {
      const { data: existingNotif } = await supabaseAdmin.from("notifications").select("id, created_at").eq("dedupe_key", rawDedupe).maybeSingle();
      if (existingNotif?.id) {
        const nowIso = new Date().toISOString();
        if (isSocialBumpable) {
          try {
            await Promise.all([
              supabaseAdmin.from("notifications").update({ title: finalTitle, message: finalMessage, original_message: finalMessage, action_url: authz.canonicalActionUrl, sender_id: caller.callerAuthId, created_at: nowIso }).eq("id", existingNotif.id),
              supabaseAdmin.from("user_notifications").upsert(recipientAuthIds.map((uid) => ({ user_id: uid, notification_id: existingNotif.id, is_read: false, personalized_message: finalMessage, created_at: nowIso })), { onConflict: "notification_id,user_id" }),
            ]);
          } catch (_) {}
        }
        const createdMs = existingNotif.created_at ? new Date(existingNotif.created_at).getTime() : 0;
        const justCreatedByTrigger = createdMs > 0 && Date.now() - createdMs < 90 * 1000;
        if (payload?.dispatchFcm === true || justCreatedByTrigger || isSocialBumpable) {
          await sendFcmBackgroundPushes({
            recipientAuthIds,
            title: finalTitle,
            body: finalMessage,
            route: authz.canonicalActionUrl || "/notifications",
            eventType: effectiveEventType,
            notificationId: String(existingNotif.id),
            dedupKey: `notif_${existingNotif.id}_${Date.now()}`,
            imageUrl: payload?.imageUrl ? String(payload.imageUrl) : null,
            actorId: caller.callerAuthId,
          });
        }
        return jsonResponse({ success: true, deduplicated: true, notificationId: existingNotif.id, recipients: recipientAuthIds.length, sent: recipientAuthIds.length });
      }
    }

    if (recipientAuthIds.length <= 1000) {
      const { data: rpcRes, error: rpcErr } = await supabaseAdmin.rpc("create_notification_atomic", {
        p_title: finalTitle,
        p_message: finalMessage,
        p_action_url: authz.canonicalActionUrl,
        p_target_type: effectiveEventType === "admin_broadcast" ? "all" : "specific",
        p_target_user_ids: effectiveEventType === "admin_broadcast" ? null : recipientAuthIds,
        p_recipient_user_ids: recipientAuthIds,
        p_event_type: effectiveEventType,
        p_event_id: eventId,
        p_sender_id: caller.callerAuthId,
        p_dedupe_key: rawDedupe,
        p_audit_actor_roles: authz.auditAction ? caller.roles : null,
      });

      if (rpcErr) {
        if (String(rpcErr.code) === "23505" && rawDedupe) {
          const { data: dupRow } = await supabaseAdmin.from("notifications").select("id").eq("dedupe_key", rawDedupe).maybeSingle();
          if (dupRow?.id) return jsonResponse({ success: true, deduplicated: true, notificationId: dupRow.id, recipients: recipientAuthIds.length, sent: recipientAuthIds.length });
        }
        throw new Error(rpcErr.message || "Failed atomic notification creation");
      }

      const fcmNotificationId = rpcRes?.notification_id ? String(rpcRes.notification_id) : null;
      const wasDedup = Boolean(rpcRes?.deduplicated);
      if (!wasDedup) {
        await sendFcmBackgroundPushes({
          recipientAuthIds,
          title: finalTitle,
          body: finalMessage,
          route: authz.canonicalActionUrl || "/notifications",
          eventType: effectiveEventType,
          notificationId: fcmNotificationId,
          dedupKey: effectiveEventType === "direct_message" && eventId ? `dm_${eventId}` : fcmNotificationId ? `notif_${fcmNotificationId}` : rawDedupe,
          imageUrl: payload?.imageUrl ? String(payload.imageUrl) : null,
          actorId: caller.callerAuthId,
          groupId: effectiveEventType === "group_message" ? eventId : null,
        });
      }
      return jsonResponse({ success: true, deduplicated: wasDedup, notificationId: rpcRes?.notification_id, recipients: Number(rpcRes?.inserted_count || recipientAuthIds.length), sent: Number(rpcRes?.inserted_count || recipientAuthIds.length) });
    }

    // Large admin_broadcast (> 1,000 users)
    const { data: notifRow, error: notifErr } = await supabaseAdmin
      .from("notifications")
      .insert({ title: rawTitle, message: rawMessage, original_message: rawMessage, action_url: authz.canonicalActionUrl, target_type: "all", event_type: effectiveEventType, event_id: eventId, sender_id: caller.callerAuthId, dedupe_key: rawDedupe })
      .select("id")
      .single();
    if (notifErr || !notifRow?.id) throw new Error(notifErr?.message || "Failed creating broadcast notification header");

    const BATCH_SIZE = 500;
    try {
      for (let i = 0; i < recipientAuthIds.length; i += BATCH_SIZE) {
        const chunk = recipientAuthIds.slice(i, i + BATCH_SIZE).map((uid) => ({ user_id: uid, notification_id: notifRow.id, is_read: false, personalized_message: rawMessage }));
        await insertBatchWithRetry(chunk, 3);
      }
      await supabaseAdmin.from("admin_audit_logs").insert({ actor_id: caller.callerAuthId, actor_roles: caller.roles, action: "admin_broadcast", target_type: "all", target_count: recipientAuthIds.length, notification_id: notifRow.id, title: rawTitle, action_url: authz.canonicalActionUrl, metadata: { status: "delivered", batch_size: BATCH_SIZE } });
      await sendFcmBackgroundPushes({ recipientAuthIds, title: rawTitle, body: rawMessage, route: authz.canonicalActionUrl || "/notifications", eventType: effectiveEventType, notificationId: String(notifRow.id), dedupKey: `notif_${notifRow.id}`, imageUrl: payload?.imageUrl ? String(payload.imageUrl) : null });
      return jsonResponse({ success: true, notificationId: notifRow.id, recipients: recipientAuthIds.length, sent: recipientAuthIds.length });
    } catch (batchErr: any) {
      await supabaseAdmin.from("notifications").delete().eq("id", notifRow.id);
      await supabaseAdmin.from("admin_audit_logs").insert({ actor_id: caller.callerAuthId, actor_roles: caller.roles, action: "admin_broadcast_failed", target_type: "all", target_count: recipientAuthIds.length, notification_id: null, title: rawTitle, action_url: authz.canonicalActionUrl, metadata: { status: "rolled_back", error: batchErr?.message || "Batch insert failed" } });
      return jsonResponse({ error: "Broadcast delivery failed and was rolled back cleanly", details: batchErr?.message }, 500);
    }
  } catch (err: any) {
    console.error("[send-notification] Error:", err);
    return jsonResponse({ error: err?.message || "Internal server error" }, 500);
  }
});
