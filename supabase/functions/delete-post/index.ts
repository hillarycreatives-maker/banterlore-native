// Supabase Edge Function: delete-post
// Permanently deletes a post or song from Supabase (row + related tables)
// AND wipes all associated media objects from Cloudflare R2.
// Also supports `action: "reconcile"` to purge posts deleted on the app
// that still exist in Supabase / R2 / Website, and to retry storage purge
// for tombstones whose R2/Storage cleanup is still pending.
//
// v13 (screenshot fix B): the DB delete is now ONE transaction via the
// delete_content_everywhere RPC (migration 20270101170000): tombstone +
// every copy/reference + row + owner notification + admin audit commit
// together, then this function purges R2/Storage. A deleted song therefore
// cannot come back on profile/feed/catalog-sync even if storage purge has
// to be retried. Root cause of the Artist Hub non-2xx toast was
// isCallerAdmin filtering the app_role enum with non-enum values
// ('content_admin','moderation_admin') -> Postgres 22P02 -> error swallowed
// -> every caller treated as non-admin -> 403 for admin deletes of songs
// owned by another profile.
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
  // Enum-safe: user_roles.role is the app_role enum
  // (admin|moderator|user|super_admin). NEVER filter it with values that
  // are not in the enum - Postgres raises 22P02, PostgREST returns an
  // error, and every caller silently becomes "not admin" (the Artist Hub
  // delete-song 403). Fetch the caller's roles and compare as text.
  const { data, error } = await adminClient
    .from("user_roles")
    .select("role")
    .eq("user_id", userId);
  if (error) {
    console.error("[delete-post] admin role lookup failed:", error.message);
    return false;
  }
  return (data || []).some((row: any) =>
    ["admin", "super_admin"].includes(String(row.role))
  );
}

interface DeleteResult {
  deleted_id: string;
  content_type: string;
  already_deleted: boolean;
  tombstone_exists: boolean;
  title?: string | null;
  owner_profile_id?: string | null;
  notified_owner: boolean;
  media_urls: string[];
  linked_post_ids: string[];
}

// Purge R2 objects + Supabase Storage objects for the media URLs the RPC
// captured before deleting the row. External URLs (YouTube/iTunes/Unsplash)
// and ref_preview: references are ignored by extractR2Key.
async function purgeStorageForUrls(
  adminClient: AnySupabaseClient,
  mediaUrls: string[],
): Promise<{ r2Deleted: string[]; r2Failed: string[] }> {
  const row: Record<string, unknown> = { media_urls: mediaUrls };
  // collectMediaKeysFromRow / collectSupabaseStoragePaths read named fields
  // plus media_urls; feed every URL through media_urls.
  const r2Keys = collectMediaKeysFromRow(row);
  const storagePaths = collectSupabaseStoragePaths(row);
  const r2Deleted: string[] = [];
  const r2Failed: string[] = [];

  for (const key of r2Keys) {
    const r = await deleteObjectFromR2(key);
    if (r.ok) r2Deleted.push(key);
    else r2Failed.push(`${key} (${r.error || r.status})`);
  }

  if (storagePaths.length > 0) {
    const { error: storageError } = await adminClient.storage
      .from("media-uploads")
      .remove(storagePaths);
    if (storageError) {
      r2Failed.push(`supabase-storage (${storageError.message})`);
    }
  }

  return { r2Deleted, r2Failed };
}

async function markStorageCleaned(
  adminClient: AnySupabaseClient,
  contentId: string,
): Promise<void> {
  const { error } = await adminClient
    .from("deleted_content_tombstones")
    .update({
      storage_cleanup_pending: false,
      storage_cleaned_at: new Date().toISOString(),
      updated_at: new Date().toISOString(),
    })
    .eq("content_id", contentId);
  if (error) {
    console.warn("[delete-post] could not mark storage cleaned:", error.message);
  }
}

// One atomic DB delete (tombstone + all copies + row + owner notification +
// audit) via RPC, then storage purge. If storage purge fails the song is
// already gone everywhere and cannot resurrect; the tombstone stays
// storage_cleanup_pending and reconcile retries the purge.
async function deleteEverywhere(
  adminClient: AnySupabaseClient,
  contentId: string,
  contentType: "song" | "post",
  actorAuthId: string,
): Promise<{
  result: DeleteResult;
  r2Deleted: string[];
  r2Failed: string[];
  storagePending: boolean;
}> {
  const { data, error } = await adminClient.rpc("delete_content_everywhere", {
    p_content_id: contentId,
    p_content_type: contentType,
    p_actor_auth_id: actorAuthId,
  });
  if (error) {
    // 42501 = not owner and not admin (raised inside the RPC).
    const status = (error as any).code === "42501" ? 403 : 500;
    const err = new Error(
      status === 403
        ? "You do not have permission to delete this content"
        : `Database delete failed: ${error.message}`,
    ) as Error & { status?: number };
    err.status = status;
    throw err;
  }

  const result = data as DeleteResult;
  const mediaUrls = Array.isArray(result.media_urls) ? result.media_urls : [];
  const { r2Deleted, r2Failed } = await purgeStorageForUrls(adminClient, mediaUrls);
  const storagePending = r2Failed.length > 0;
  if (!storagePending && result.tombstone_exists) {
    await markStorageCleaned(adminClient, contentId);
  }
  if (storagePending) {
    console.error(
      `[delete-post] storage purge pending for ${contentType} ${contentId}:`,
      r2Failed.join(", "),
    );
  }
  return { result, r2Deleted, r2Failed, storagePending };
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
  // (enforced again inside delete_content_everywhere).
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
  // Purges posts/songs deleted on the app that still remain in Supabase / R2,
  // and retries storage purge for tombstones still pending cleanup.
  // Non-admin callers can only reconcile their own content (the RPC enforces
  // owner-or-admin per item); pending-storage retry is admin-only because
  // tombstone media lists span owners.
  // ---------------------------------------------------------------------------
  if (action === "reconcile") {
    const rawIds = Array.isArray(payload.deletedIds) ? payload.deletedIds : [];
    const candidateIds = rawIds
      .filter((x): x is string =>
        typeof x === "string" &&
        /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(x.trim())
      )
      .map((x) => x.trim())
      .slice(0, 200);

    const purgedPostIds: string[] = [];
    const purgedSongIds: string[] = [];
    const r2DeletedTotal: string[] = [];
    const r2FailedTotal: string[] = [];
    const reconcileErrors: string[] = [];

    // Which candidate ids are songs vs posts (admin client read; the RPC
    // still enforces ownership before deleting anything).
    const songIds = new Set<string>();
    if (candidateIds.length > 0) {
      const { data: songRows, error: songErr } = await adminClient
        .from("posted_songs").select("id").in("id", candidateIds);
      if (songErr) reconcileErrors.push(`Unable to load candidate songs: ${songErr.message}`);
      for (const row of songRows || []) songIds.add(String(row.id));
    }

    for (const id of candidateIds) {
      const contentType = songIds.has(id) ? "song" : "post";
      try {
        const { result, r2Deleted, r2Failed } =
          await deleteEverywhere(adminClient, id, contentType, caller.id);
        if (!result.already_deleted) {
          if (contentType === "song") purgedSongIds.push(id);
          else purgedPostIds.push(id);
        }
        r2DeletedTotal.push(...r2Deleted);
        r2FailedTotal.push(...r2Failed);
      } catch (e) {
        const message = e instanceof Error ? e.message : "Unknown cleanup failure";
        reconcileErrors.push(`${contentType} ${id}: ${message}`);
        console.error("[delete-post reconcile] wipe error:", e);
      }
    }

    // Retry storage purge for tombstones left pending by an earlier delete.
    if (callerIsAdmin) {
      const { data: pending, error: pendingErr } = await adminClient
        .from("deleted_content_tombstones")
        .select("content_id, media_urls")
        .eq("storage_cleanup_pending", true)
        .limit(100);
      if (pendingErr) {
        reconcileErrors.push(`Unable to load pending storage cleanup: ${pendingErr.message}`);
      }
      for (const tomb of pending || []) {
        const urls = Array.isArray(tomb.media_urls) ? tomb.media_urls : [];
        const { r2Deleted, r2Failed } = await purgeStorageForUrls(adminClient, urls);
        r2DeletedTotal.push(...r2Deleted);
        r2FailedTotal.push(...r2Failed);
        if (r2Failed.length === 0) {
          await markStorageCleaned(adminClient, String(tomb.content_id));
        }
      }
    }

    const ok = reconcileErrors.length === 0 && r2FailedTotal.length === 0;
    return jsonResponse(req, {
      success: ok,
      partial: !ok,
      purgedPostIds,
      purgedSongIds,
      r2DeletedCount: r2DeletedTotal.length,
      r2FailedCount: r2FailedTotal.length,
      errors: reconcileErrors,
    }, ok ? 200 : 207);
  }

  // ---------------------------------------------------------------------------
  // ACTION: "delete" (default)
  // Permanently deletes a single post or song everywhere: tombstone, linked
  // feed copies, all references, the row, owner notification (songs deleted
  // by an admin), then R2/Storage media purge.
  // ---------------------------------------------------------------------------
  const postId = typeof payload.postId === "string" ? payload.postId.trim() : "";
  const contentType = payload.contentType === "song" ? "song" : "post";

  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(postId)) {
    return jsonResponse(req, { success: false, error: "Missing or invalid postId" }, 400);
  }

  try {
    const { result, r2Deleted, r2Failed, storagePending } =
      await deleteEverywhere(adminClient, postId, contentType, caller.id);
    return jsonResponse(req, {
      success: true,
      deletedId: result.deleted_id,
      alreadyDeleted: result.already_deleted,
      tombstone: result.tombstone_exists,
      title: result.title ?? null,
      notifiedOwner: result.notified_owner,
      linkedPostIds: result.linked_post_ids,
      storageCleanupPending: storagePending,
      r2Deleted,
      r2Failed,
    });
  } catch (err) {
    const message = err instanceof Error ? err.message : "Failed to delete post";
    const status = (err as any)?.status === 403 ? 403 : 500;
    return jsonResponse(req, { success: false, error: message }, status);
  }
});
