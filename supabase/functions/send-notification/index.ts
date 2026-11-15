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

// STRICT role separation: only full platform administrators may broadcast or send
// arbitrary administrative announcements.
const PLATFORM_ADMIN_ROLES = new Set(["admin", "super_admin"]);
const MODERATOR_ROLES = new Set([
  "admin",
  "super_admin",
  "moderator",
  "moderation_admin",
  "reports_reviewer",
  "content_moderator",
  "user_moderator",
]);
const SUPPORT_ROLES = new Set([
  "admin",
  "super_admin",
  "chat_support",
  "user_liaison",
  "community_admin",
  "engagement_manager",
]);
const EDITOR_ROLES = new Set([
  "admin",
  "super_admin",
  "content_admin",
  "stories_editor",
  "comics_editor",
  "characters_editor",
]);

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

const APPROVED_ROUTE_PREFIXES = [
  "/",
  "/notifications",
  "/messages",
  "/profile",
  "/artist-profile",
  "/post/",
  "/song/",
  "/comic/",
  "/user/",
  "/search",
  "/explore",
  "/stories",
  "/settings/",
  "/messages/settings",
  "/admin",
];

const RATE_LIMITS: Record<string, { windowSeconds: number; maxRequests: number }> = {
  direct_message: { windowSeconds: 60, maxRequests: 30 },
  song_request: { windowSeconds: 300, maxRequests: 10 },
  contact_match: { windowSeconds: 300, maxRequests: 30 },
  staff_event: { windowSeconds: 60, maxRequests: 40 },
  admin_announcement: { windowSeconds: 300, maxRequests: 20 },
  admin_broadcast: { windowSeconds: 3600, maxRequests: 3 },
};

function jsonResponse(body: Record<string, unknown>, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      ...corsHeaders,
      "Content-Type": "application/json",
      "Cache-Control": "no-store",
    },
  });
}

function normalizeActionUrl(rawUrl: unknown): { ok: true; value: string | null } | { ok: false; error: string } {
  if (rawUrl === null || rawUrl === undefined) {
    return { ok: true, value: null };
  }
  const trimmed = String(rawUrl).trim();
  if (!trimmed) {
    return { ok: true, value: null };
  }
  if (trimmed.length > 500) {
    return { ok: false, error: "actionUrl exceeds maximum length" };
  }

  // Canonicalize legacy fragment-only routes used in Notifications UI
  let normalized = trimmed;
  if (normalized === "#verification-badge-details") {
    normalized = "/notifications#verification-badge-details";
  } else if (normalized === "#open-recovery-phone") {
    normalized = "/notifications#open-recovery-phone";
  }

  if (
    !normalized.startsWith("/") ||
    normalized.startsWith("//") ||
    normalized.includes("\\") ||
    normalized.includes("..") ||
    /[\u0000-\u001F\u007F]/.test(normalized)
  ) {
    return { ok: false, error: "actionUrl must be an approved internal Banterlore route" };
  }

  const lower = normalized.toLowerCase();
  if (
    lower.startsWith("/http:") ||
    lower.startsWith("/https:") ||
    lower.includes("javascript:") ||
    lower.includes("data:") ||
    lower.includes("vbscript:")
  ) {
    return { ok: false, error: "actionUrl contains forbidden scheme" };
  }

  const pathOnly = normalized.split(/[?#]/)[0] || "/";
  const allowed = APPROVED_ROUTE_PREFIXES.some((prefix) =>
    prefix.endsWith("/") ? pathOnly.startsWith(prefix) : pathOnly === prefix || pathOnly.startsWith(`${prefix}/`)
  );

  if (!allowed) {
    return { ok: false, error: `Unsupported internal actionUrl route: ${pathOnly}` };
  }

  return { ok: true, value: normalized };
}

async function resolveCallerContext(authUserId: string): Promise<{
  callerAuthId: string;
  callerProfileId: string | null;
  callerIds: string[];
  roles: string[];
  isPlatformAdmin: boolean;
  isModerator: boolean;
  isSupport: boolean;
  isEditor: boolean;
}> {
  const { data: prof } = await supabaseAdmin
    .from("profiles")
    .select("id, user_id")
    .eq("user_id", authUserId)
    .maybeSingle();

  const callerIds = Array.from(new Set([authUserId, prof?.id].filter(Boolean).map(String)));
  const { data: roleRows } = await supabaseAdmin
    .from("user_roles")
    .select("role")
    .in("user_id", callerIds);

  const roles = Array.from(
    new Set((roleRows || []).map((r: any) => String(r.role || "").trim().toLowerCase()).filter(Boolean))
  );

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

interface ResolvedRecipient {
  inputId: string;
  authUserId: string;
  profileId: string | null;
  allIds: string[];
}

async function resolveAndValidateRecipients(rawIds: string[]): Promise<ResolvedRecipient[]> {
  const uniqueInputs = Array.from(
    new Set(rawIds.map((id) => String(id || "").trim()).filter((id) => UUID_RE.test(id)))
  );
  if (uniqueInputs.length === 0) return [];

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
    if (!matched) continue;
    if (!deduped.has(matched.user_id)) {
      deduped.set(matched.user_id, {
        inputId,
        authUserId: matched.user_id,
        profileId: matched.id,
        allIds: Array.from(new Set([matched.user_id, matched.id].filter(Boolean) as string[])),
      });
    }
  }
  return Array.from(deduped.values());
}

async function isBlockedPair(callerIds: string[], targetIds: string[]): Promise<boolean> {
  const [aRes, bRes] = await Promise.all([
    supabaseAdmin
      .from("blocked_users")
      .select("id")
      .in("blocker_id", targetIds)
      .in("blocked_id", callerIds)
      .limit(1)
      .maybeSingle(),
    supabaseAdmin
      .from("blocked_users")
      .select("id")
      .in("blocker_id", callerIds)
      .in("blocked_id", targetIds)
      .limit(1)
      .maybeSingle(),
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
    case "admin_broadcast": {
      if (!caller.isPlatformAdmin) {
        return { ok: false, status: 403, error: "Only platform administrators may broadcast notifications" };
      }
      return { ok: true, canonicalActionUrl: actionUrl || "/notifications", auditAction: "admin_broadcast" };
    }

    case "admin_announcement": {
      if (!caller.isPlatformAdmin) {
        return { ok: false, status: 403, error: "Only platform administrators may send arbitrary announcements" };
      }
      if (recipients.length === 0) {
        return { ok: false, status: 400, error: "At least one valid recipient is required" };
      }
      return { ok: true, canonicalActionUrl: actionUrl || "/notifications", auditAction: "admin_announcement" };
    }

    case "direct_message": {
      if (recipients.length !== 1) {
        return { ok: false, status: 403, error: "Direct message notifications must target exactly one recipient" };
      }
      const recipient = recipients[0];
      if (caller.callerIds.includes(recipient.authUserId)) {
        return { ok: false, status: 403, error: "Cannot send a DM notification to yourself" };
      }
      if (await isBlockedPair(caller.callerIds, recipient.allIds)) {
        return { ok: false, status: 403, error: "Notification blocked by user privacy rules" };
      }

      const fiveMinAgo = new Date(Date.now() - 5 * 60 * 1000).toISOString();
      let dmQuery = supabaseAdmin
        .from("direct_messages")
        .select("id, sender_id, receiver_id, created_at")
        .in("sender_id", caller.callerIds)
        .in("receiver_id", recipient.allIds)
        .gte("created_at", fiveMinAgo)
        .order("created_at", { ascending: false })
        .limit(1);

      if (eventId && UUID_RE.test(eventId)) {
        dmQuery = supabaseAdmin
          .from("direct_messages")
          .select("id, sender_id, receiver_id, created_at")
          .eq("id", eventId)
          .in("sender_id", caller.callerIds)
          .in("receiver_id", recipient.allIds)
          .limit(1);
      }

      const { data: dmRows, error: dmErr } = await dmQuery;
      if (dmErr || !dmRows || dmRows.length === 0) {
        return { ok: false, status: 403, error: "Verified direct message event not found" };
      }

      if (actionUrl && actionUrl.startsWith("/messages/")) {
        const urlSender = actionUrl.slice("/messages/".length).split(/[/?#]/)[0];
        if (urlSender && !caller.callerIds.includes(urlSender)) {
          return { ok: false, status: 403, error: "Notification sender mismatch" };
        }
      }

      return {
        ok: true,
        canonicalActionUrl: actionUrl || `/messages/${caller.callerAuthId}`,
        auditAction: null,
      };
    }

    case "song_request": {
      if (recipients.length !== 1) {
        return { ok: false, status: 403, error: "Song request notifications must target exactly one artist" };
      }
      const recipient = recipients[0];
      if (caller.callerIds.includes(recipient.authUserId)) {
        return { ok: false, status: 403, error: "Cannot notify yourself for a song request" };
      }
      if (await isBlockedPair(caller.callerIds, recipient.allIds)) {
        return { ok: false, status: 403, error: "Notification blocked by user privacy rules" };
      }

      const fiveMinAgo = new Date(Date.now() - 5 * 60 * 1000).toISOString();
      let srQuery = supabaseAdmin
        .from("song_requests")
        .select("id")
        .in("requester_user_id", caller.callerIds)
        .in("artist_user_id", recipient.allIds)
        .gte("created_at", fiveMinAgo)
        .limit(1);

      if (eventId && UUID_RE.test(eventId)) {
        srQuery = supabaseAdmin
          .from("song_requests")
          .select("id")
          .eq("id", eventId)
          .in("requester_user_id", caller.callerIds)
          .in("artist_user_id", recipient.allIds)
          .limit(1);
      }

      const { data: srRows, error: srErr } = await srQuery;
      if (srErr || !srRows || srRows.length === 0) {
        return { ok: false, status: 403, error: "Verified song request record not found" };
      }

      return {
        ok: true,
        canonicalActionUrl: actionUrl || "/artist-profile?tab=tracks",
        auditAction: null,
      };
    }

    case "contact_match": {
      if (recipients.length !== 1 || recipients[0].authUserId !== caller.callerAuthId) {
        return { ok: false, status: 403, error: "Contact match notifications may only notify the signed-in caller" };
      }
      if (!eventId || !UUID_RE.test(eventId)) {
        return { ok: false, status: 400, error: "Matched contact profile eventId is required" };
      }
      const { data: matchedProf } = await supabaseAdmin
        .from("profiles")
        .select("id, user_id")
        .eq("user_id", eventId)
        .maybeSingle();

      if (!matchedProf || matchedProf.user_id === caller.callerAuthId) {
        return { ok: false, status: 403, error: "Matched contact profile not found" };
      }
      if (await isBlockedPair(caller.callerIds, [String(matchedProf.user_id), String(matchedProf.id)])) {
        return { ok: false, status: 403, error: "Contact is blocked" };
      }

      return {
        ok: true,
        canonicalActionUrl: actionUrl || `/user/${matchedProf.user_id}`,
        auditAction: null,
      };
    }

    case "content_warning": {
      if (!caller.isModerator) {
        return { ok: false, status: 403, error: "Moderator privileges required for content warnings" };
      }
      if (recipients.length !== 1) {
        return { ok: false, status: 400, error: "Content warning requires a single recipient" };
      }
      if (!eventId || !UUID_RE.test(eventId)) {
        return { ok: false, status: 400, error: "A valid content report or content UUID eventId is required" };
      }

      const recipient = recipients[0];
      const [{ data: reportById }, { data: reportByContent }] = await Promise.all([
        supabaseAdmin.from("content_reports").select("id, content_id, content_type").eq("id", eventId).maybeSingle(),
        supabaseAdmin.from("content_reports").select("id, content_id, content_type").eq("content_id", eventId).limit(1).maybeSingle(),
      ]);

      const report = reportById || reportByContent;
      if (!report) {
        return { ok: false, status: 403, error: "Verified content report not found for warning" };
      }

      // If underlying post or comment still exists right before removal, verify recipient owns it
      if (report.content_type === "post" && report.content_id) {
        const { data: post } = await supabaseAdmin
          .from("user_posts")
          .select("user_id")
          .eq("id", report.content_id)
          .maybeSingle();
        if (post && !recipient.allIds.includes(String(post.user_id))) {
          return { ok: false, status: 403, error: "Warning recipient does not own the reported post" };
        }
      } else if (report.content_type === "comment" && report.content_id) {
        const { data: comment } = await supabaseAdmin
          .from("comments")
          .select("user_id")
          .eq("id", report.content_id)
          .maybeSingle();
        if (comment && !recipient.allIds.includes(String(comment.user_id))) {
          return { ok: false, status: 403, error: "Warning recipient does not own the reported comment" };
        }
      }

      return { ok: true, canonicalActionUrl: actionUrl || "/profile", auditAction: null };
    }

    case "release_approved": {
      if (!caller.isEditor) {
        return { ok: false, status: 403, error: "Editorial privileges required for release approval notifications" };
      }
      if (recipients.length !== 1 || !eventId || !UUID_RE.test(eventId)) {
        return { ok: false, status: 400, error: "Release approval requires a single recipient and song eventId" };
      }
      const recipient = recipients[0];
      const { data: song } = await supabaseAdmin
        .from("posted_songs")
        .select("id, user_id, is_active")
        .eq("id", eventId)
        .in("user_id", recipient.allIds)
        .maybeSingle();

      if (!song || song.is_active !== true) {
        return { ok: false, status: 403, error: "Approved release record not found or inactive" };
      }

      return { ok: true, canonicalActionUrl: actionUrl || "/artist-profile?tab=tracks", auditAction: null };
    }

    case "verification_granted": {
      if (!caller.isPlatformAdmin) {
        return { ok: false, status: 403, error: "Platform admin privileges required for verification notifications" };
      }
      if (recipients.length !== 1) {
        return { ok: false, status: 400, error: "Verification notification requires a single recipient" };
      }
      const recipient = recipients[0];
      const [{ data: badge }, { data: reqRow }, { data: prof }] = await Promise.all([
        supabaseAdmin.from("verification_badges").select("id").in("user_id", recipient.allIds).limit(1).maybeSingle(),
        supabaseAdmin
          .from("verification_requests")
          .select("id, status")
          .in("user_id", recipient.allIds)
          .eq("status", "approved")
          .limit(1)
          .maybeSingle(),
        supabaseAdmin.from("profiles").select("is_verified").eq("user_id", recipient.authUserId).maybeSingle(),
      ]);

      if (!badge && !reqRow && prof?.is_verified !== true) {
        return { ok: false, status: 403, error: "Verified badge grant record not found for recipient" };
      }

      return {
        ok: true,
        canonicalActionUrl: actionUrl || "/notifications#verification-badge-details",
        auditAction: null,
      };
    }

    case "support_update": {
      if (!caller.isSupport) {
        return { ok: false, status: 403, error: "Support privileges required for support ticket updates" };
      }
      if (recipients.length !== 1 || !eventId || !UUID_RE.test(eventId)) {
        return { ok: false, status: 400, error: "Support update requires a single recipient and ticket eventId" };
      }
      const recipient = recipients[0];
      const { data: ticket } = await supabaseAdmin
        .from("support_tickets")
        .select("id")
        .eq("id", eventId)
        .in("user_id", recipient.allIds)
        .maybeSingle();

      if (!ticket) {
        return { ok: false, status: 403, error: "Support ticket not found for recipient" };
      }

      return { ok: true, canonicalActionUrl: actionUrl || "/notifications", auditAction: null };
    }

    default:
      return {
        ok: false,
        status: 400,
        error: `Unsupported or missing verified eventType '${eventType}'. Arbitrary notifications are disabled.`,
      };
  }
}

async function fetchAllBroadcastRecipientIds(): Promise<string[]> {
  const PAGE_SIZE = 1000;
  const allIds: string[] = [];
  let lastUserId: string | null = null;

  while (true) {
    let q = supabaseAdmin
      .from("profiles")
      .select("user_id")
      .not("user_id", "is", null)
      .order("user_id", { ascending: true })
      .limit(PAGE_SIZE);

    if (lastUserId) {
      q = q.gt("user_id", lastUserId);
    }

    const { data, error } = await q;
    if (error) {
      throw new Error(`Failed loading broadcast recipients: ${error.message}`);
    }
    if (!data || data.length === 0) {
      break;
    }

    for (const row of data) {
      const uid = row?.user_id ? String(row.user_id) : "";
      if (uid && UUID_RE.test(uid)) {
        allIds.push(uid);
      }
    }

    lastUserId = String(data[data.length - 1].user_id);
    if (data.length < PAGE_SIZE) {
      break;
    }
  }

  return Array.from(new Set(allIds));
}

async function insertBatchWithRetry(rows: Record<string, unknown>[], maxAttempts = 3): Promise<void> {
  let lastError: any = null;
  for (let attempt = 1; attempt <= maxAttempts; attempt++) {
    const { error } = await supabaseAdmin
      .from("user_notifications")
      .upsert(rows, { onConflict: "notification_id,user_id", ignoreDuplicates: true });

    if (!error) return;
    lastError = error;
    if (attempt < maxAttempts) {
      await new Promise((r) => setTimeout(r, 250 * attempt));
    }
  }
  throw new Error(lastError?.message || "Failed inserting notification recipient batch");
}

serve(async (req: Request) => {
  if (req.method === "OPTIONS") {
    return new Response("ok", { headers: corsHeaders });
  }
  if (req.method !== "POST") {
    return jsonResponse({ error: "Method not allowed" }, 405);
  }

  try {
    const authHeader = req.headers.get("Authorization") || "";
    const token = authHeader.replace(/^Bearer\s+/i, "").trim();
    if (!token) {
      return jsonResponse({ error: "Missing authorization token" }, 401);
    }

    const { data: authData, error: authErr } = await supabaseAdmin.auth.getUser(token);
    if (authErr || !authData?.user) {
      return jsonResponse({ error: "Unauthorized caller" }, 401);
    }

    let payload: any;
    try {
      payload = await req.json();
    } catch {
      return jsonResponse({ error: "Invalid JSON payload" }, 400);
    }

    const caller = await resolveCallerContext(authData.user.id);
    const rawTitle = String(payload?.title || "").trim().slice(0, 180);
    const rawMessage = String(payload?.message || "").trim().slice(0, 1000);
    const requestedTargetType = String(payload?.targetType || "specific").trim().toLowerCase();
    const rawEventType = String(payload?.eventType || "").trim().toLowerCase();
    const eventId = payload?.eventId ? String(payload.eventId).trim() : null;
    const rawActionUrl = payload?.actionUrl ?? payload?.action_url ?? null;

    if (!rawTitle || !rawMessage) {
      return jsonResponse({ error: "Notification title and message are required" }, 400);
    }

    const urlCheck = normalizeActionUrl(rawActionUrl);
    if (!urlCheck.ok) {
      return jsonResponse({ error: urlCheck.error }, 400);
    }

    // Explicit separation: broadcasts vs targeted announcements vs event notifications
    const effectiveEventType =
      rawEventType ||
      (requestedTargetType === "all" || requestedTargetType === "broadcast" ? "admin_broadcast" : "");

    if (!effectiveEventType) {
      return jsonResponse(
        { error: "Missing verified eventType. Arbitrary user notifications are prohibited." },
        400
      );
    }

    if (
      (requestedTargetType === "all" || requestedTargetType === "broadcast") &&
      effectiveEventType !== "admin_broadcast"
    ) {
      return jsonResponse({ error: "Broadcast targetType requires eventType 'admin_broadcast'" }, 400);
    }

    const targetUserIdsInput: string[] = Array.isArray(payload?.targetUserIds)
      ? Array.from(new Set(payload.targetUserIds.map((x: unknown) => String(x || "").trim()).filter(Boolean)))
      : [];

    if (effectiveEventType !== "admin_broadcast" && targetUserIdsInput.length > 50) {
      return jsonResponse({ error: "Specific notifications are capped at 50 recipients per request" }, 400);
    }

    const resolvedRecipients =
      effectiveEventType === "admin_broadcast"
        ? []
        : await resolveAndValidateRecipients(targetUserIdsInput);

    if (effectiveEventType !== "admin_broadcast" && resolvedRecipients.length === 0) {
      return jsonResponse({ error: "No valid recipient accounts found" }, 400);
    }

    const authz = await verifyEventAuthorization({
      eventType: effectiveEventType,
      eventId,
      actionUrl: urlCheck.value,
      caller,
      recipients: resolvedRecipients,
    });

    if (!authz.ok) {
      return jsonResponse({ error: authz.error }, authz.status);
    }

    const rateKey =
      effectiveEventType === "admin_broadcast" ||
      effectiveEventType === "admin_announcement" ||
      effectiveEventType === "direct_message" ||
      effectiveEventType === "song_request" ||
      effectiveEventType === "contact_match"
        ? effectiveEventType
        : "staff_event";

    const withinLimit = await checkRateLimit(caller.callerAuthId, rateKey);
    if (!withinLimit) {
      return jsonResponse({ error: "Rate limit exceeded for notifications. Please wait before trying again." }, 429);
    }

    const recipientAuthIds =
      effectiveEventType === "admin_broadcast"
        ? await fetchAllBroadcastRecipientIds()
        : resolvedRecipients.map((r) => r.authUserId);

    if (recipientAuthIds.length === 0) {
      return jsonResponse({ error: "No eligible recipients found" }, 400);
    }

    // Build duplicate-prevention key scoped to caller + event + recipients
    const rawDedupe = payload?.dedupeKey
      ? String(payload.dedupeKey).trim().slice(0, 120)
      : eventId
      ? `${effectiveEventType}:${caller.callerAuthId}:${eventId}:${recipientAuthIds.join(",")}`.slice(0, 200)
      : null;

    if (rawDedupe) {
      const { data: existingNotif } = await supabaseAdmin
        .from("notifications")
        .select("id")
        .eq("dedupe_key", rawDedupe)
        .maybeSingle();

      if (existingNotif?.id) {
        return jsonResponse({
          success: true,
          deduplicated: true,
          notificationId: existingNotif.id,
          recipients: recipientAuthIds.length,
          sent: recipientAuthIds.length,
        });
      }
    }

    // Atomic single-transaction creation for <= 1,000 recipients
    if (recipientAuthIds.length <= 1000) {
      const { data: rpcRes, error: rpcErr } = await supabaseAdmin.rpc("create_notification_atomic", {
        p_title: rawTitle,
        p_message: rawMessage,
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
          const { data: dupRow } = await supabaseAdmin
            .from("notifications")
            .select("id")
            .eq("dedupe_key", rawDedupe)
            .maybeSingle();
          if (dupRow?.id) {
            return jsonResponse({
              success: true,
              deduplicated: true,
              notificationId: dupRow.id,
              recipients: recipientAuthIds.length,
              sent: recipientAuthIds.length,
            });
          }
        }
        throw new Error(rpcErr.message || "Failed atomic notification creation");
      }

      return jsonResponse({
        success: true,
        deduplicated: Boolean(rpcRes?.deduplicated),
        notificationId: rpcRes?.notification_id,
        recipients: Number(rpcRes?.inserted_count || recipientAuthIds.length),
        sent: Number(rpcRes?.inserted_count || recipientAuthIds.length),
      });
    }

    // Large admin_broadcast (> 1,000 users): chunked batch inserts with strict rollback on failure
    const { data: notifRow, error: notifErr } = await supabaseAdmin
      .from("notifications")
      .insert({
        title: rawTitle,
        message: rawMessage,
        original_message: rawMessage,
        action_url: authz.canonicalActionUrl,
        target_type: "all",
        event_type: effectiveEventType,
        event_id: eventId,
        sender_id: caller.callerAuthId,
        dedupe_key: rawDedupe,
      })
      .select("id")
      .single();

    if (notifErr || !notifRow?.id) {
      throw new Error(notifErr?.message || "Failed creating broadcast notification header");
    }

    const BATCH_SIZE = 500;
    try {
      for (let i = 0; i < recipientAuthIds.length; i += BATCH_SIZE) {
        const chunk = recipientAuthIds.slice(i, i + BATCH_SIZE).map((uid) => ({
          user_id: uid,
          notification_id: notifRow.id,
          is_read: false,
          personalized_message: rawMessage,
        }));
        await insertBatchWithRetry(chunk, 3);
      }

      await supabaseAdmin.from("admin_audit_logs").insert({
        actor_id: caller.callerAuthId,
        actor_roles: caller.roles,
        action: "admin_broadcast",
        target_type: "all",
        target_count: recipientAuthIds.length,
        notification_id: notifRow.id,
        title: rawTitle,
        action_url: authz.canonicalActionUrl,
        metadata: { status: "delivered", batch_size: BATCH_SIZE },
      });

      return jsonResponse({
        success: true,
        notificationId: notifRow.id,
        recipients: recipientAuthIds.length,
        sent: recipientAuthIds.length,
      });
    } catch (batchErr: any) {
      // Roll back incomplete notification header + cascaded user_notifications
      await supabaseAdmin.from("notifications").delete().eq("id", notifRow.id);
      await supabaseAdmin.from("admin_audit_logs").insert({
        actor_id: caller.callerAuthId,
        actor_roles: caller.roles,
        action: "admin_broadcast_failed",
        target_type: "all",
        target_count: recipientAuthIds.length,
        notification_id: null,
        title: rawTitle,
        action_url: authz.canonicalActionUrl,
        metadata: { status: "rolled_back", error: batchErr?.message || "Batch insert failed" },
      });
      return jsonResponse(
        { error: "Broadcast delivery failed and was rolled back cleanly", details: batchErr?.message },
        500
      );
    }
  } catch (err: any) {
    console.error("[send-notification] Error:", err);
    return jsonResponse({ error: err?.message || "Internal server error" }, 500);
  }
});
