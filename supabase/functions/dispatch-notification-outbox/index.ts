import { serve } from "https://deno.land/std@0.177.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.45.4";

const SUPABASE_URL = Deno.env.get("SUPABASE_URL") || "";
const SERVICE_ROLE_KEY = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") || "";
const DISPATCH_SECRET = Deno.env.get("PUSH_DISPATCH_SECRET") || "";
const supabaseAdmin = createClient(SUPABASE_URL, SERVICE_ROLE_KEY, {
  auth: { persistSession: false, autoRefreshToken: false },
});

const ACTOR_AVATAR_EVENT_TYPES = new Set([
  "direct_message", "group_message", "follow", "friend_connection", "like", "comment",
  "comment_like", "comment_reply", "repost", "banter_share", "friend_post", "friend_activity",
  "live_started", "gift", "song_request",
]);

const json = (body: Record<string, unknown>, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store" },
  });

function constantTimeEqual(a: string, b: string): boolean {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

async function verifyDispatchSignature(secret: string, timestamp: string, rawBody: string, signature: string): Promise<boolean> {
  if (!/^\d{10,}$/.test(timestamp) || !/^[0-9a-f]{64}$/i.test(signature)) return false;
  const timestampSeconds = Number(timestamp);
  if (!Number.isFinite(timestampSeconds) || Math.abs(Date.now() / 1000 - timestampSeconds) > 300) return false;
  const key = await crypto.subtle.importKey(
    "raw",
    new TextEncoder().encode(secret),
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign"],
  );
  const digest = new Uint8Array(await crypto.subtle.sign(
    "HMAC",
    key,
    new TextEncoder().encode(`${timestamp}.${rawBody}`),
  ));
  const expected = Array.from(digest).map((byte) => byte.toString(16).padStart(2, "0")).join("");
  return constantTimeEqual(expected, signature.toLowerCase());
}

function base64UrlEncode(value: string | Uint8Array): string {
  const bytes = typeof value === "string" ? new TextEncoder().encode(value) : value;
  let binary = "";
  for (let i = 0; i < bytes.length; i++) binary += String.fromCharCode(bytes[i]);
  return btoa(binary).replace(/=/g, "").replace(/\+/g, "-").replace(/\//g, "_");
}

function pemToArrayBuffer(pem: string): ArrayBuffer {
  const clean = pem.replace(/-----BEGIN [A-Z ]+-----/g, "").replace(/-----END [A-Z ]+-----/g, "").replace(/\s+/g, "");
  const binary = atob(clean);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
  return bytes.buffer;
}

async function getFcmAccessToken(sa: {
  client_email: string;
  private_key: string;
  token_uri?: string;
}): Promise<string> {
  const now = Math.floor(Date.now() / 1000);
  const signingInput = `${base64UrlEncode(JSON.stringify({ alg: "RS256", typ: "JWT" }))}.${base64UrlEncode(JSON.stringify({
    iss: sa.client_email,
    scope: "https://www.googleapis.com/auth/firebase.messaging",
    aud: sa.token_uri || "https://oauth2.googleapis.com/token",
    exp: now + 3600,
    iat: now,
  }))}`;
  const key = await crypto.subtle.importKey(
    "pkcs8",
    pemToArrayBuffer(sa.private_key),
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["sign"],
  );
  const signature = await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5",
    key,
    new TextEncoder().encode(signingInput),
  );
  const jwt = `${signingInput}.${base64UrlEncode(new Uint8Array(signature))}`;
  const tokenResponse = await fetch(sa.token_uri || "https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion: jwt,
    }),
  });
  const tokenJson = await tokenResponse.json();
  if (!tokenResponse.ok || !tokenJson?.access_token) {
    throw new Error(`FCM OAuth error: ${JSON.stringify(tokenJson)}`);
  }
  return String(tokenJson.access_token);
}

serve(async (req: Request) => {
  if (req.method !== "POST") return json({ error: "Method not allowed" }, 405);
  if (!SUPABASE_URL || !SERVICE_ROLE_KEY) {
    return json({ error: "Supabase service configuration is missing" }, 500);
  }

  const timestamp = req.headers.get("x-timestamp") || "";
  const signature = req.headers.get("x-signature") || "";
  const rawBody = await req.text();
  if (!DISPATCH_SECRET || !(await verifyDispatchSignature(DISPATCH_SECRET, timestamp, rawBody, signature))) {
    return json({ error: "Unauthorized dispatcher" }, 401);
  }

  let batchSize = 100;
  try {
    const body = JSON.parse(rawBody);
    batchSize = Math.max(1, Math.min(500, Number(body?.batch_size) || 100));
  } catch {
    // Empty body uses the safe default batch size.
  }

  const { data: claimed, error: claimError } = await supabaseAdmin.rpc(
    "claim_notification_push_outbox",
    { p_batch_size: batchSize },
  );
  if (claimError) {
    console.error("[push-outbox] claim failed:", claimError.message);
    return json({ error: "Could not claim push jobs" }, 500);
  }
  const jobs = (claimed || []) as Array<{
    outbox_id: string;
    user_notification_id: string;
    user_id: string;
    notification_id: string;
    attempts: number;
  }>;
  if (!jobs.length) return json({ success: true, claimed: 0, sent: 0 });

  const userNotificationIds = jobs.map((j) => j.user_notification_id);
  const notificationUserIds = Array.from(new Set(jobs.map((j) => j.user_id)));

  try {
    const [{ data: alertRows, error: alertError }, { data: profilesById, error: profileIdError },
      { data: profilesByAuthId, error: profileAuthError }] = await Promise.all([
      supabaseAdmin.from("user_notifications")
        .select("id,user_id,notification_id,push_dispatched_at,personalized_message,notifications(id,title,message,action_url,event_type,event_id,sender_id)")
        .in("id", userNotificationIds),
      supabaseAdmin.from("profiles")
        .select("id,user_id,username,display_name")
        .in("id", notificationUserIds),
      supabaseAdmin.from("profiles")
        .select("id,user_id,username,display_name")
        .in("user_id", notificationUserIds),
    ]);

    if (alertError || profileIdError || profileAuthError) {
      throw new Error(alertError?.message || profileIdError?.message || profileAuthError?.message || "Could not resolve notification recipients");
    }

    const profileRows = Array.from(new Map(
      [...(profilesById || []), ...(profilesByAuthId || [])]
        .filter((profile: any) => profile?.user_id)
        .map((profile: any) => [String(profile.user_id), profile])
    ).values()) as Array<any>;
    const actorIds = Array.from(new Set((alertRows || [])
      .map((row: any) => String(row?.notifications?.sender_id || "").trim())
      .filter((id: string) => id.length > 0)));
    let actorProfileRows: any[] = [];
    if (actorIds.length) {
      const [actorsById, actorsByAuthId] = await Promise.all([
        supabaseAdmin.from("profiles").select("id,user_id,avatar_url").in("id", actorIds),
        supabaseAdmin.from("profiles").select("id,user_id,avatar_url").in("user_id", actorIds),
      ]);
      if (actorsById.error || actorsByAuthId.error) {
        console.warn("[push-outbox] Actor avatar lookup warning:", actorsById.error?.message || actorsByAuthId.error?.message);
      } else {
        actorProfileRows = [...(actorsById.data || []), ...(actorsByAuthId.data || [])];
      }
    }
    const actorAvatarById = new Map<string, string>();
    for (const actorProfile of actorProfileRows) {
      const avatar = String(actorProfile?.avatar_url || "").trim();
      if (!avatar) continue;
      if (actorProfile.user_id) actorAvatarById.set(String(actorProfile.user_id), avatar);
      if (actorProfile.id) actorAvatarById.set(String(actorProfile.id), avatar);
    }
    const authIdByNotificationUserId = new Map<string, string>();
    for (const profile of profileRows) {
      const authId = String(profile.user_id);
      authIdByNotificationUserId.set(authId, authId);
      if (profile.id) authIdByNotificationUserId.set(String(profile.id), authId);
    }
    const recipientAuthIds = Array.from(new Set(
      notificationUserIds.map((id) => authIdByNotificationUserId.get(id) || id),
    ));

    const [{ data: primaryTokens, error: primaryError },
      { data: legacyTokens, error: legacyError }, { data: profiles, error: profileError }] = await Promise.all([
      supabaseAdmin.from("user_fcm_tokens")
        .select("id,user_id,fcm_token,account_email,account_handle,account_name")
        .in("user_id", recipientAuthIds),
      supabaseAdmin.from("fcm_tokens")
        .select("id,user_id,token")
        .in("user_id", recipientAuthIds),
      supabaseAdmin.from("profiles")
        .select("user_id,username,display_name")
        .in("user_id", recipientAuthIds),
    ]);

    if (primaryError || legacyError || profileError) {
      throw new Error(primaryError?.message || legacyError?.message || profileError?.message || "FCM token lookup failed");
    }

    const alertById = new Map<string, any>();
    for (const row of alertRows || []) alertById.set(String(row.id), row);

    const profileByUid = new Map<string, any>();
    for (const profile of profiles || []) {
      if (profile?.user_id) profileByUid.set(String(profile.user_id), profile);
    }

    const tokenRows: Array<any> = [];
    const seenTokens = new Set<string>();
    for (const row of primaryTokens || []) {
      const token = String(row?.fcm_token || "").trim();
      const uid = String(row?.user_id || "");
      if (!token || !uid || seenTokens.has(`${uid}:${token}`)) continue;
      seenTokens.add(`${uid}:${token}`);
      tokenRows.push({ ...row, fcm_token: token, source: "primary" });
    }
    for (const row of legacyTokens || []) {
      const token = String(row?.token || "").trim();
      const uid = String(row?.user_id || "");
      if (!token || !uid || seenTokens.has(`${uid}:${token}`)) continue;
      seenTokens.add(`${uid}:${token}`);
      tokenRows.push({ id: row.id, user_id: uid, fcm_token: token, source: "legacy" });
    }

    const rawServiceAccount = Deno.env.get("FCM_SERVICE_ACCOUNT_JSON") || "";
    if (!rawServiceAccount.trim()) throw new Error("FCM_SERVICE_ACCOUNT_JSON is not configured");
    const serviceAccount = JSON.parse(rawServiceAccount);
    if (!serviceAccount.project_id || !serviceAccount.client_email || !serviceAccount.private_key) {
      throw new Error("FCM service account JSON is incomplete");
    }
    const accessToken = await getFcmAccessToken(serviceAccount);
    const endpoint = `https://fcm.googleapis.com/v1/projects/${serviceAccount.project_id}/messages:send`;

    const sentOutboxIds = new Set<string>();
    const skippedAlreadySent: string[] = [];
    const skippedNoToken: string[] = [];
    const skippedActorCap: string[] = [];
    const failedOutbox = new Map<string, string>();
    const stalePrimaryIds: string[] = [];
    const staleLegacyIds: string[] = [];
    const sentUserNotificationIds: string[] = [];

    for (const job of jobs) {
      const alert = alertById.get(job.user_notification_id);
      if (!alert || !alert.notifications) {
        skippedNoToken.push(job.outbox_id);
        continue;
      }
      if (alert.push_dispatched_at) {
        skippedAlreadySent.push(job.outbox_id);
        continue;
      }

      const notification = alert.notifications;
      const recipientAuthId = authIdByNotificationUserId.get(job.user_id) || job.user_id;
      const userTokens = tokenRows.filter((row) => String(row.user_id) === recipientAuthId);
      if (!userTokens.length) {
        skippedNoToken.push(job.outbox_id);
        continue;
      }

      let actorQuotaReserved = false;
      const { data: actorQuotaAllowed, error: actorQuotaError } = await supabaseAdmin.rpc(
        "reserve_notification_actor_push_slot",
        { p_outbox_id: job.outbox_id, p_actor_limit: 3 },
      );
      if (actorQuotaError && actorQuotaError.code !== "PGRST202") {
        throw new Error(`Notification actor quota check failed: ${actorQuotaError.message}`);
      }
      if (actorQuotaError) {
        // Let delivery continue during an ordered rollout if the schema migration
        // is not yet present; the outbox remains the single push-delivery path.
        console.warn("[push-outbox] Actor quota RPC is not available yet; allowing this push");
      } else if (actorQuotaAllowed !== true) {
        skippedActorCap.push(job.outbox_id);
        continue;
      } else {
        actorQuotaReserved = true;
      }

      const profile = profileByUid.get(recipientAuthId);
      const title = String(notification.title || "BanterLore").trim().slice(0, 180);
      const message = String(alert.personalized_message || notification.message || "You have a new update.")
        .trim().slice(0, 1000);
      const routeRaw = String(notification.action_url || "/notifications").trim();
      const route = routeRaw.startsWith("/") && !routeRaw.startsWith("//") ? routeRaw : "/notifications";
      const eventType = String(notification.event_type || "activity");
      const eventId = String(notification.event_id || "");
      const actorId = String(notification.sender_id || "");
      const dedupKey = `notif_${job.user_notification_id}`;
      const androidTtl = eventType === "live_started" ? "300s" : "86400s";

      let userSent = false;
      let userFailed = false;
      for (const row of userTokens) {
        const token = String(row.fcm_token || "");
        const dataPayload: Record<string, string> = {
          title,
          body: message,
          route,
          type: eventType,
          target_user_id: recipientAuthId,
          notification_id: String(job.notification_id),
          dedup_key: dedupKey,
        };
        const handle = String(row.account_handle || profile?.username || "");
        const displayName = String(row.account_name || profile?.display_name || "");
        const email = String(row.account_email || "");
        if (handle) dataPayload.target_handle = handle;
        if (displayName) dataPayload.target_display_name = displayName;
        if (email) dataPayload.target_email = email;
        if (actorId) dataPayload.actor_id = actorId;
        const actorAvatarUrl = ACTOR_AVATAR_EVENT_TYPES.has(eventType) ? actorAvatarById.get(actorId) : null;
        if (actorAvatarUrl) dataPayload.image_url = actorAvatarUrl;
        if (eventType === "group_message" && eventId) dataPayload.group_id = eventId;

        try {
          const response = await fetch(endpoint, {
            method: "POST",
            headers: { Authorization: `Bearer ${accessToken}`, "Content-Type": "application/json" },
            body: JSON.stringify({
              message: {
                token,
                android: { priority: "HIGH", ttl: androidTtl },
                data: dataPayload,
              },
            }),
          });
          if (response.ok) {
            userSent = true;
          } else {
            const errorText = await response.text();
            if (errorText.includes("UNREGISTERED") || errorText.includes("INVALID_ARGUMENT")) {
              if (row.source === "legacy") staleLegacyIds.push(String(row.id));
              else stalePrimaryIds.push(String(row.id));
            } else {
              userFailed = true;
              console.warn("[push-outbox] FCM warning:", response.status, errorText);
            }
          }
        } catch (error) {
          userFailed = true;
          console.warn("[push-outbox] FCM request failed:", error);
        }
      }

      if (actorQuotaReserved) {
        const { error: quotaFinishError } = await supabaseAdmin.rpc(
          "complete_notification_actor_push_slot",
          { p_outbox_id: job.outbox_id, p_succeeded: userSent },
        );
        if (quotaFinishError) console.warn("[push-outbox] Actor quota completion warning:", quotaFinishError.message);
      }

      if (userSent) {
        sentOutboxIds.add(job.outbox_id);
        sentUserNotificationIds.push(job.user_notification_id);
      } else if (userFailed) {
        failedOutbox.set(job.outbox_id, "All available FCM sends failed");
      } else {
        skippedNoToken.push(job.outbox_id);
      }
    }

    if (stalePrimaryIds.length) {
      await supabaseAdmin.from("user_fcm_tokens").delete().in("id", stalePrimaryIds);
    }
    if (staleLegacyIds.length) {
      await supabaseAdmin.from("fcm_tokens").delete().in("id", staleLegacyIds);
    }
    if (sentUserNotificationIds.length) {
      await supabaseAdmin.from("user_notifications")
        .update({ push_dispatched_at: new Date().toISOString() })
        .in("id", sentUserNotificationIds);
    }
    if (sentOutboxIds.size) {
      await supabaseAdmin.from("push_notification_outbox")
        .update({ status: "sent", sent_at: new Date().toISOString(), updated_at: new Date().toISOString(), last_error: null })
        .in("id", Array.from(sentOutboxIds));
    }
    if (skippedAlreadySent.length) {
      await supabaseAdmin.from("push_notification_outbox")
        .update({ status: "skipped_already_sent", updated_at: new Date().toISOString() })
        .in("id", skippedAlreadySent);
    }
    if (skippedActorCap.length) {
      await supabaseAdmin.from("push_notification_outbox")
        .update({ status: "skipped_actor_cap", updated_at: new Date().toISOString() })
        .in("id", skippedActorCap);
    }
    if (skippedNoToken.length) {
      await supabaseAdmin.from("push_notification_outbox")
        .update({ status: "skipped_no_token", updated_at: new Date().toISOString() })
        .in("id", skippedNoToken);
    }
    for (const [id, reason] of failedOutbox) {
      const job = jobs.find((j) => j.outbox_id === id);
      const attempts = job?.attempts || 1;
      await supabaseAdmin.from("push_notification_outbox")
        .update({
          status: attempts >= 10 ? "failed" : "pending",
          next_attempt_at: new Date(Date.now() + Math.min(attempts * 30_000, 10 * 60_000)).toISOString(),
          updated_at: new Date().toISOString(),
          last_error: reason,
        })
        .eq("id", id);
    }

    return json({
      success: true,
      claimed: jobs.length,
      sent: sentOutboxIds.size,
      skipped: skippedAlreadySent.length + skippedNoToken.length + skippedActorCap.length,
      failed: failedOutbox.size,
    });
  } catch (error) {
    const message = error instanceof Error ? error.message : String(error);
    console.error("[push-outbox] dispatch failed:", message);
    await Promise.all(jobs.map((job) =>
      supabaseAdmin.from("push_notification_outbox")
        .update({
          status: job.attempts >= 10 ? "failed" : "pending",
          next_attempt_at: new Date(Date.now() + 60_000).toISOString(),
          updated_at: new Date().toISOString(),
          last_error: message.slice(0, 1000),
        })
        .eq("id", job.outbox_id)
    ));
    return json({ error: "Push dispatch failed", details: message }, 500);
  }
});
