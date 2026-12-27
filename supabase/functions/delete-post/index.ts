// Supabase Edge Function: delete-post
// Permanently deletes a post or song from Supabase (row + related tables)
// AND wipes all associated media objects from Cloudflare R2.
// Also supports `action: "reconcile"` to purge posts deleted on the app
// that still exist in Supabase / R2 / Website.
//
// Required Supabase Secrets (Dashboard -> Edge Functions -> Secrets):
//   SUPABASE_URL                (auto-provided by Supabase)
//   SUPABASE_ANON_KEY           (auto-provided by Supabase)
//   SUPABASE_SERVICE_ROLE_KEY   (auto-provided by Supabase)
//   R2_ACCOUNT_ID               (Cloudflare Account ID)
//   R2_ACCESS_KEY_ID            (Cloudflare R2 S3 Access Key ID)
//   R2_SECRET_ACCESS_KEY        (Cloudflare R2 S3 Secret Access Key)
//   R2_BUCKET_NAME              (Cloudflare R2 Bucket Name, e.g. banterlore-media)

import { createClient, type SupabaseClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";

type AnySupabaseClient = SupabaseClient<any, "public", any>;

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
  const allowedOrigin = ALLOWED_ORIGINS.has(origin) ? origin : "https://banterlore.app";
  return {
    "Access-Control-Allow-Origin": allowedOrigin,
    "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
    "Access-Control-Allow-Methods": "POST, OPTIONS",
    "Vary": "Origin",
  };
}

function jsonResponse(req: Request, body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      ...getCorsHeaders(req),
      "Content-Type": "application/json",
    },
  });
}

// Extract a clean Cloudflare R2 object key (never starts with "/", no "..", no query string)
function extractR2Key(rawUrl: unknown): string | null {
  if (typeof rawUrl !== "string") return null;
  let cleaned = rawUrl.split("?")[0].split("#")[0].trim();
  if (!cleaned) return null;
  if (cleaned.startsWith("private://")) cleaned = cleaned.slice("private://".length);

  // Only accept R2 / BuzzBee CDN URLs or relative media keys — ignore external URLs (e.g. YouTube/Apple/Unsplash)
  if (cleaned.startsWith("http://") || cleaned.startsWith("https://")) {
    try {
      const parsed = new URL(cleaned);
      const host = parsed.hostname.toLowerCase();
      const isOurR2 =
        host === "assets.buzzbee.company" ||
        host.endsWith(".r2.dev") ||
        host.endsWith(".r2.cloudflarestorage.com");
      if (!isOurR2) return null;
      cleaned = parsed.pathname;
    } catch {
      return null;
    }
  }

  // Strip Cloudflare image transform prefix & leading slashes
  cleaned = cleaned.replace(/^\/+/, "");
  cleaned = cleaned.replace(/^cdn-cgi\/image\/[^/]+\//, "");
  cleaned = cleaned.replace(/^\/+/, "");

  // Reject path traversal or empty keys
  if (!cleaned || cleaned.includes("..") || cleaned.startsWith("/") || cleaned.includes("\0")) {
    return null;
  }

  // Normalize avatars/ and covers/ shortcuts if stored under media-uploads/
  return cleaned;
}

function collectSupabaseStoragePaths(row: Record<string, unknown>): string[] {
  const values: string[] = [];
  for (const field of ["media_url", "video_url", "thumbnail_url", "audio_url", "audio_snippet_url", "image_url", "cover_art_url", "full_audio_url", "preview_url", "storage_path"]) {
    const value = row[field];
    if (typeof value === "string" && value.trim()) values.push(value.trim());
  }
  const many = row.media_urls;
  if (Array.isArray(many)) for (const value of many) if (typeof value === "string") values.push(value);
  if (typeof many === "string" && many.trim().startsWith("[")) {
    try { const parsed = JSON.parse(many); if (Array.isArray(parsed)) for (const value of parsed) if (typeof value === "string") values.push(value); } catch { /* ignore malformed legacy JSON */ }
  }
  const paths = new Set<string>();
  for (const value of values) {
    try {
      const url = new URL(value);
      const marker = "/storage/v1/object/";
      const at = url.pathname.indexOf(marker);
      if (at < 0) continue;
      const tail = decodeURIComponent(url.pathname.slice(at + marker.length));
      const match = tail.match(/^(?:public|sign|authenticated)\/media-uploads\/(.+)$/);
      if (match?.[1] && !match[1].split("/").includes("..")) paths.add(match[1]);
    } catch { /* not a URL; legacy storage paths handled below */ }
  }
  return [...paths];
}

function collectMediaKeysFromRow(row: Record<string, unknown>): string[] {
  const rawUrls: string[] = [];
  for (const field of ["media_url", "video_url", "thumbnail_url", "audio_url", "audio_snippet_url", "image_url", "cover_art_url", "full_audio_url", "preview_url", "storage_path"]) {
    const val = row[field];
    if (typeof val === "string" && val.trim()) rawUrls.push(val);
  }
  const mediaUrls = row["media_urls"];
  if (Array.isArray(mediaUrls)) {
    for (const item of mediaUrls) {
      if (typeof item === "string" && item.trim()) rawUrls.push(item);
    }
  } else if (typeof mediaUrls === "string" && mediaUrls.trim().startsWith("[")) {
    try {
      const parsed = JSON.parse(mediaUrls);
      if (Array.isArray(parsed)) {
        for (const item of parsed) {
          if (typeof item === "string" && item.trim()) rawUrls.push(item);
        }
      }
    } catch {
      // ignore malformed JSON
    }
  }

  const keys = new Set<string>();
  for (const url of rawUrls) {
    const key = extractR2Key(url);
    if (key) {
      keys.add(key);
      // Also handle legacy avatars/... or covers/... stored inside media-uploads/
      if (key.startsWith("avatars/") || key.startsWith("covers/")) {
        keys.add(`media-uploads/${key}`);
      }
    }
  }
  return Array.from(keys);
}

function isPrivateMusicKey(key: string): boolean {
  return (
    (key.startsWith("audio-uploads/") && key.split("/")[2] === "artist-tracks") ||
    key.startsWith("media-uploads/songs/masters/") ||
    key.startsWith("media-uploads/songs/videos/") ||
    key.startsWith("media-uploads/music_videos/")
  );
}

// --- Pure WebCrypto AWS Signature V4 DELETE for Cloudflare R2 ---
const encoder = new TextEncoder();

function toHex(buffer: ArrayBuffer): string {
  return Array.from(new Uint8Array(buffer))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

async function sha256Hex(data: string): Promise<string> {
  const hash = await crypto.subtle.digest("SHA-256", encoder.encode(data));
  return toHex(hash);
}

async function hmacSha256(key: ArrayBuffer | Uint8Array, message: string): Promise<ArrayBuffer> {
  const keyBytes = key instanceof ArrayBuffer ? new Uint8Array(key) : key;
  const keyCopy = new Uint8Array(keyBytes.byteLength);
  keyCopy.set(keyBytes);
  const cryptoKey = await crypto.subtle.importKey(
    "raw",
    keyCopy.buffer,
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign"],
  );
  return crypto.subtle.sign("HMAC", cryptoKey, encoder.encode(message));
}

async function getSigningKey(secretKey: string, dateStamp: string, region: string, service: string): Promise<ArrayBuffer> {
  const kDate = await hmacSha256(encoder.encode("AWS4" + secretKey), dateStamp);
  const kRegion = await hmacSha256(kDate, region);
  const kService = await hmacSha256(kRegion, service);
  return hmacSha256(kService, "aws4_request");
}

function encodeR2Path(key: string): string {
  return key
    .split("/")
    .map((segment) => encodeURIComponent(segment))
    .join("/");
}

async function deleteObjectFromR2(objectKey: string): Promise<{ ok: boolean; status?: number; error?: string }> {
  const accountId = Deno.env.get("R2_ACCOUNT_ID") || "";
  const accessKeyId = Deno.env.get("R2_ACCESS_KEY_ID") || "";
  const secretAccessKey = Deno.env.get("R2_SECRET_ACCESS_KEY") || "";
  const publicBucketName = Deno.env.get("R2_BUCKET_NAME") || "";
  const privateBucketName = Deno.env.get("R2_MUSIC_PRIVATE_BUCKET") || "banterlore-music-private";
  const bucketName = isPrivateMusicKey(objectKey) ? privateBucketName : publicBucketName;

  if (!accountId || !accessKeyId || !secretAccessKey || !bucketName) {
    return { ok: false, error: "R2 environment secrets are not configured" };
  }

  const host = `${accountId}.r2.cloudflarestorage.com`;
  const canonicalUri = `/${encodeURIComponent(bucketName)}/${encodeR2Path(objectKey)}`;
  const endpointUrl = `https://${host}${canonicalUri}`;

  const now = new Date();
  const amzDate = now.toISOString().replace(/[:-]|\.\d{3}/g, "");
  const dateStamp = amzDate.slice(0, 8);
  const region = "auto";
  const service = "s3";

  const payloadHash = await sha256Hex("");
  const canonicalHeaders =
    `host:${host}\n` +
    `x-amz-content-sha256:${payloadHash}\n` +
    `x-amz-date:${amzDate}\n`;
  const signedHeaders = "host;x-amz-content-sha256;x-amz-date";

  const canonicalRequest = [
    "DELETE",
    canonicalUri,
    "",
    canonicalHeaders,
    signedHeaders,
    payloadHash,
  ].join("\n");

  const credentialScope = `${dateStamp}/${region}/${service}/aws4_request`;
  const stringToSign = [
    "AWS4-HMAC-SHA256",
    amzDate,
    credentialScope,
    await sha256Hex(canonicalRequest),
  ].join("\n");

  const signingKey = await getSigningKey(secretAccessKey, dateStamp, region, service);
  const signature = toHex(await hmacSha256(signingKey, stringToSign));

  const authorization =
    `AWS4-HMAC-SHA256 Credential=${accessKeyId}/${credentialScope}, ` +
    `SignedHeaders=${signedHeaders}, Signature=${signature}`;

  const res = await fetch(endpointUrl, {
    method: "DELETE",
    headers: {
      "x-amz-date": amzDate,
      "x-amz-content-sha256": payloadHash,
      Authorization: authorization,
    },
  });

  // S3/R2 returns 204 No Content on delete (or 404 if already gone)
  if (res.ok || res.status === 204 || res.status === 404) {
    return { ok: true, status: res.status };
  }
  const errText = await res.text().catch(() => "");
  return { ok: false, status: res.status, error: errText.slice(0, 200) };
}

async function isCallerAdmin(
  adminClient: AnySupabaseClient,
  userId: string,
): Promise<boolean> {
  try {
    const { data } = await adminClient
      .from("user_roles")
      .select("role")
      .eq("user_id", userId)
      .in("role", ["admin", "super_admin", "content_admin", "moderation_admin"])
      .limit(1);
    return Array.isArray(data) && data.length > 0;
  } catch {
    return false;
  }
}

async function wipeSingleRecord(
  adminClient: AnySupabaseClient,
  table: "user_posts" | "posted_songs",
  row: Record<string, unknown>,
): Promise<{ deletedId: string; r2Deleted: string[]; r2Failed: string[] }> {
  const id = String(row.id);
  const r2Keys = collectMediaKeysFromRow(row);
  const storagePaths = collectSupabaseStoragePaths(row);
  const r2Deleted: string[] = [];
  const r2Failed: string[] = [];
  const linkedVideoRows: Record<string, unknown>[] = [];
  const linkedVideoIds: string[] = [];

  // A music release can own one or more linked feed video posts. Load the full
  // media manifest and delete each child through the same retry-safe cleanup path.
  if (table === "posted_songs") {
    const { data: linkedPosts, error: linkedError } = await adminClient
      .from("user_posts")
      .select("id, user_id, video_url, media_url, thumbnail_url, audio_url, audio_snippet_url, media_urls, moderation_status, caption")
      .eq("music_release_id", id);
    if (linkedError) throw new Error(`Could not load linked music-video posts: ${linkedError.message}`);
    for (const post of linkedPosts || []) {
      linkedVideoRows.push(post as Record<string, unknown>);
      linkedVideoIds.push(String(post.id));
    }
  }
  const cleanupIds = [id, ...linkedVideoIds];

  for (const key of r2Keys) {
    const r = await deleteObjectFromR2(key);
    if (r.ok) r2Deleted.push(key);
    else r2Failed.push(`${key} (${r.error || r.status})`);
  }

  if (r2Failed.length > 0) {
    throw new Error(`R2 cleanup incomplete; content row retained for safe retry: ${r2Failed.join(", ")}`);
  }

  if (storagePaths.length > 0) {
    const { error: storageError } = await adminClient.storage.from("media-uploads").remove(storagePaths);
    if (storageError) throw new Error(`Supabase Storage cleanup incomplete; content row retained for safe retry: ${storageError.message}`);
  }

  // Child video posts are deleted before the parent song. If any child cleanup
  // fails, retain the parent release so the operation can be retried safely.
  for (const linkedVideo of linkedVideoRows) {
    const linkedResult = await wipeSingleRecord(adminClient, "user_posts", linkedVideo);
    r2Deleted.push(...linkedResult.r2Deleted);
    r2Failed.push(...linkedResult.r2Failed);
  }

  // Remove all known dependent records. Any database error stops the parent deletion,
  // so callers never receive a false success while references remain.
  const cleanup = await Promise.all([
    adminClient.from("reactions").delete().in("content_id", cleanupIds),
    adminClient.from("reactions").delete().in("post_id", cleanupIds),
    adminClient.from("comments").delete().in("media_id", cleanupIds),
    adminClient.from("comments").delete().in("post_id", cleanupIds),
    adminClient.from("comments").delete().in("song_id", cleanupIds),
    adminClient.from("post_views").delete().in("post_id", cleanupIds),
    adminClient.from("reposts").delete().in("post_id", cleanupIds),
    adminClient.from("reposts").delete().in("song_id", cleanupIds),
    adminClient.from("post_favorites").delete().in("post_id", cleanupIds),
    adminClient.from("post_hashtags").delete().in("post_id", cleanupIds),
    adminClient.from("notifications").delete().in("event_id", cleanupIds),
    adminClient.from("video_view_events").delete().in("content_id", cleanupIds),
    adminClient.from("music_video_unlocks").delete().in("post_id", cleanupIds),
    adminClient.from("profiles").update({
      pinned_content_id: null,
      pinned_content_type: null,
    }).in("pinned_content_id", cleanupIds),
  ]);
  const cleanupError = cleanup.find((result) => result.error)?.error;
  if (cleanupError) throw new Error(`Related-record cleanup failed: ${cleanupError.message}`);

  if (table === "posted_songs") {
    const { error: unlockError } = await adminClient.from("song_unlocks").delete().eq("song_id", id);
    if (unlockError) throw new Error(`Song unlock cleanup failed: ${unlockError.message}`);
  }

  const { error: deleteErr } = await adminClient.from(table).delete().eq("id", id);
  if (deleteErr) {
    throw new Error(`Database delete failed for ${table}/${id}: ${deleteErr.message}`);
  }

  return { deletedId: id, r2Deleted, r2Failed };
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") {
    return new Response("ok", { headers: getCorsHeaders(req) });
  }

  if (req.method !== "POST") {
    return jsonResponse(req, { success: false, error: "Method not allowed" }, 405);
  }

  const supabaseUrl = Deno.env.get("SUPABASE_URL") || "";
  const supabaseAnonKey = Deno.env.get("SUPABASE_ANON_KEY") || "";
  const supabaseServiceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") || "";

  if (!supabaseUrl || !supabaseAnonKey || !supabaseServiceKey) {
    return jsonResponse(req, { success: false, error: "Server configuration missing" }, 500);
  }

  const authHeader = req.headers.get("Authorization") || "";
  if (!authHeader.startsWith("Bearer ")) {
    return jsonResponse(req, { success: false, error: "Missing authorization token" }, 401);
  }

  // Verify caller's JWT with Supabase Auth
  const userClient: AnySupabaseClient = createClient(supabaseUrl, supabaseAnonKey, {
    global: { headers: { Authorization: authHeader } },
  });
  const { data: authData, error: authErr } = await userClient.auth.getUser();
  if (authErr || !authData?.user) {
    return jsonResponse(req, { success: false, error: "Unauthorized" }, 401);
  }
  const caller = authData.user;

  // Service-role client used ONLY after strict ownership/admin verification
  const adminClient: AnySupabaseClient = createClient(supabaseUrl, supabaseServiceKey);
  const callerIsAdmin = await isCallerAdmin(adminClient, caller.id);

  let payload: Record<string, unknown>;
  try {
    payload = await req.json();
  } catch {
    return jsonResponse(req, { success: false, error: "Invalid JSON body" }, 400);
  }

  const action = typeof payload.action === "string" ? payload.action : "delete";

  // ---------------------------------------------------------------------------
  // ACTION: "reconcile"
  // Purges posts deleted on the app (or left soft-deleted with moderation_status='deleted')
  // that still remain in Supabase / R2 / Website.
  // ---------------------------------------------------------------------------
  if (action === "reconcile") {
    const rawIds = Array.isArray(payload.deletedIds) ? payload.deletedIds : [];
    const candidateIds = rawIds
      .filter((x): x is string => typeof x === "string" && x.trim().length > 0 && x.length <= 128)
      .slice(0, 200);

    const purgedPostIds: string[] = [];
    const purgedSongIds: string[] = [];
    const r2DeletedTotal: string[] = [];
    const r2FailedTotal: string[] = [];

    // 1. Find posts in user_posts matching deletedIds OR soft-deleted status
    const postRowsMap = new Map<string, Record<string, unknown>>();
    const reconcileErrors: string[] = [];
    let callerProfileId: string | null = null;
    if (!callerIsAdmin) {
      const { data: callerProfile, error: profileError } = await adminClient
        .from("profiles").select("id").eq("user_id", caller.id).maybeSingle();
      if (profileError) return jsonResponse(req, { success: false, error: "Unable to verify profile ownership" }, 500);
      if (!callerProfile?.id) return jsonResponse(req, { success: false, error: "Profile not found" }, 404);
      callerProfileId = String(callerProfile.id);
    }

    if (candidateIds.length > 0) {
      let q = adminClient
        .from("user_posts")
        .select("id, user_id, video_url, media_url, thumbnail_url, audio_url, audio_snippet_url, media_urls, moderation_status, caption")
        .in("id", candidateIds);
      if (callerProfileId) q = q.eq("user_id", callerProfileId);
      const { data: matchedPosts, error: matchedPostsError } = await q;
      if (matchedPostsError) reconcileErrors.push(`Unable to load candidate posts: ${matchedPostsError.message}`);
      for (const row of matchedPosts || []) {
        postRowsMap.set(String(row.id), row as Record<string, unknown>);
      }
    }

    // Also pick up any leftover soft-deleted rows ("deleted" / "[deleted]") still sitting on the website
    let softQ = adminClient
      .from("user_posts")
      .select("id, user_id, video_url, media_url, thumbnail_url, audio_url, audio_snippet_url, media_urls, moderation_status, caption")
      .or("moderation_status.eq.deleted,caption.eq.[deleted]")
      .limit(100);
    if (callerProfileId) softQ = softQ.eq("user_id", callerProfileId);
    const { data: softDeletedPosts, error: softPostsError } = await softQ;
    if (softPostsError) reconcileErrors.push(`Unable to load soft-deleted posts: ${softPostsError.message}`);
    for (const row of softDeletedPosts || []) {
      postRowsMap.set(String(row.id), row as Record<string, unknown>);
    }

    for (const row of postRowsMap.values()) {
      try {
        const res = await wipeSingleRecord(adminClient, "user_posts", row);
        purgedPostIds.push(res.deletedId);
        r2DeletedTotal.push(...res.r2Deleted);
        r2FailedTotal.push(...res.r2Failed);
      } catch (e) {
        const message = e instanceof Error ? e.message : "Unknown post cleanup failure";
        reconcileErrors.push(`Post ${String(row.id)}: ${message}`);
        console.error("[delete-post reconcile] post wipe error:", e);
      }
    }

    // 2. Find songs in posted_songs matching deletedIds OR soft-deleted status
    const songRowsMap = new Map<string, Record<string, unknown>>();
    if (candidateIds.length > 0) {
      let sq = adminClient
        .from("posted_songs")
        .select("*")
        .in("id", candidateIds);
      if (callerProfileId) sq = sq.eq("user_id", callerProfileId);
      const { data: matchedSongs, error: matchedSongsError } = await sq;
      if (matchedSongsError) reconcileErrors.push(`Unable to load candidate songs: ${matchedSongsError.message}`);
      for (const row of matchedSongs || []) {
        songRowsMap.set(String(row.id), row as Record<string, unknown>);
      }
    }

    for (const row of songRowsMap.values()) {
      try {
        const res = await wipeSingleRecord(adminClient, "posted_songs", row);
        purgedSongIds.push(res.deletedId);
        r2DeletedTotal.push(...res.r2Deleted);
        r2FailedTotal.push(...res.r2Failed);
      } catch (e) {
        const message = e instanceof Error ? e.message : "Unknown song cleanup failure";
        reconcileErrors.push(`Song ${String(row.id)}: ${message}`);
        console.error("[delete-post reconcile] song wipe error:", e);
      }
    }

    return jsonResponse(req, {
      success: reconcileErrors.length === 0 && r2FailedTotal.length === 0,
      partial: reconcileErrors.length > 0 || r2FailedTotal.length > 0,
      purgedPostIds,
      purgedSongIds,
      r2DeletedCount: r2DeletedTotal.length,
      r2FailedCount: r2FailedTotal.length,
      errors: reconcileErrors,
    }, reconcileErrors.length === 0 && r2FailedTotal.length === 0 ? 200 : 207);
  }

  // ---------------------------------------------------------------------------
  // ACTION: "delete" (default)
  // Permanently deletes a single post or song from Supabase + Cloudflare R2.
  // ---------------------------------------------------------------------------
  const postId = typeof payload.postId === "string" ? payload.postId.trim() : "";
  const contentType = payload.contentType === "song" ? "song" : "post";

  if (!postId || postId.length > 128) {
    return jsonResponse(req, { success: false, error: "Missing or invalid postId" }, 400);
  }

  const table: "user_posts" | "posted_songs" = contentType === "song" ? "posted_songs" : "user_posts";
  const { data: existingRow, error: fetchErr } = await adminClient
    .from(table)
    .select("*")
    .eq("id", postId)
    .maybeSingle();

  if (fetchErr) {
    return jsonResponse(req, { success: false, error: fetchErr.message }, 500);
  }

  if (!existingRow) {
    // Already deleted on the server — return success cleanly
    return jsonResponse(req, {
      success: true,
      alreadyDeleted: true,
      deletedId: postId,
      r2Deleted: [],
      r2Failed: [],
    });
  }

  // Enforce strict ownership check (owner or admin only)
  const ownerId = String((existingRow as Record<string, unknown>).user_id || "");
  const { data: ownerProfile, error: ownerProfileError } = await adminClient
    .from("profiles").select("user_id").eq("id", ownerId).maybeSingle();
  if (ownerProfileError) {
    return jsonResponse(req, { success: false, error: "Unable to verify content ownership" }, 500);
  }
  const isOwner = ownerId === caller.id || ownerProfile?.user_id === caller.id;
  if (!isOwner && !callerIsAdmin) {
    return jsonResponse(req, { success: false, error: "You do not have permission to delete this content" }, 403);
  }

  try {
    const result = await wipeSingleRecord(adminClient, table, existingRow as Record<string, unknown>);
    if (callerIsAdmin) {
      const { data: actorRoleRows, error: actorRoleError } = await adminClient
        .from("user_roles").select("role").eq("user_id", caller.id);
      if (!actorRoleError) {
        const actorRoles = (actorRoleRows || []).map((row: any) => String(row.role));
        const { error: auditError } = await adminClient.from("admin_audit_logs").insert({
          actor_id: caller.id,
          actor_roles: actorRoles,
          action: contentType === "song" ? "DELETE_RELEASE" : "DELETE_POST",
          target_type: contentType === "song" ? "release" : "post",
          target_count: 1,
          title: contentType === "song" ? "Music release permanently deleted" : "Post permanently deleted",
          action_url: null,
          metadata: {
            target_id: postId,
            r2_objects_deleted: result.r2Deleted.length,
            r2_objects_failed: result.r2Failed.length,
          },
        });
        if (auditError) console.warn("[delete-post] admin audit log failed:", auditError.message);
      }
    }
    return jsonResponse(req, { success: true, ...result });
  } catch (err) {
    const message = err instanceof Error ? err.message : "Failed to delete post";
    return jsonResponse(req, { success: false, error: message }, 500);
  }
});
