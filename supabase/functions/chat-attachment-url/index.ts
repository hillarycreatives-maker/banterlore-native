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

const OBJECT_PATH_RE = /^[a-zA-Z0-9_-]+(?:\/[a-zA-Z0-9_-]+)*\/[a-zA-Z0-9._-]+$/;
const MIN_EXPIRES_IN = 30;
const DEFAULT_EXPIRES_IN = 120;
const MAX_EXPIRES_IN = 300;
const PENDING_UPLOAD_TTL_MS = 15 * 60 * 1000;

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

function validateObjectPath(raw: unknown): { ok: true; path: string } | { ok: false; error: string } {
  if (typeof raw !== "string") {
    return { ok: false, error: "Attachment path must be a string" };
  }
  const trimmed = raw.trim().replace(/^\/+/, "");
  if (!trimmed || trimmed.length > 300) {
    return { ok: false, error: "Invalid attachment path length" };
  }
  if (
    trimmed.includes("..") ||
    trimmed.includes("\\") ||
    trimmed.includes("?") ||
    trimmed.includes("#") ||
    trimmed.includes("%") ||
    trimmed.includes("*") ||
    /^https?:\/\//i.test(trimmed) ||
    !OBJECT_PATH_RE.test(trimmed)
  ) {
    return { ok: false, error: "Invalid or unsafe storage object path" };
  }
  return { ok: true, path: trimmed };
}

function validateExpiresIn(raw: unknown): { ok: true; value: number } | { ok: false; error: string } {
  if (raw === undefined || raw === null || raw === "") {
    return { ok: true, value: DEFAULT_EXPIRES_IN };
  }
  const n = Number(raw);
  if (!Number.isInteger(n) || n < MIN_EXPIRES_IN || n > MAX_EXPIRES_IN) {
    return {
      ok: false,
      error: `expiresIn must be an integer between ${MIN_EXPIRES_IN} and ${MAX_EXPIRES_IN} seconds`,
    };
  }
  return { ok: true, value: n };
}

async function resolveCallerIds(authUserId: string): Promise<string[]> {
  const { data: prof } = await supabaseAdmin
    .from("profiles")
    .select("id")
    .eq("user_id", authUserId)
    .maybeSingle();

  return Array.from(new Set([authUserId, prof?.id].filter(Boolean).map(String)));
}

async function isAuthorizedAttachmentParticipant(callerIdSet: Set<string>, objectPath: string): Promise<boolean> {
  // 1. Canonical lookup in public.chat_attachments by exact (bucket_id, object_path)
  const { data: attachment, error: attErr } = await supabaseAdmin
    .from("chat_attachments")
    .select("id, bucket_id, object_path, message_id, group_id, uploader_id, sender_id, receiver_id, created_at, is_deleted")
    .eq("bucket_id", "chat-attachments")
    .eq("object_path", objectPath)
    .eq("is_deleted", false)
    .maybeSingle();

  if (attErr) {
    console.error("[chat-attachment-url] chat_attachments lookup error:", attErr.message);
    return false;
  }

  if (attachment) {
    // 1a. Linked to a direct_message row -> verify DM row exists, is not deleted, and caller is sender or receiver
    if (attachment.message_id) {
      const { data: dm } = await supabaseAdmin
        .from("direct_messages")
        .select("id, sender_id, receiver_id, is_deleted")
        .eq("id", attachment.message_id)
        .maybeSingle();

      if (!dm || dm.is_deleted === true) {
        return false;
      }
      return callerIdSet.has(String(dm.sender_id)) || callerIdSet.has(String(dm.receiver_id));
    }

    // 1b. Linked to a group chat -> verify active group membership or creator
    if (attachment.group_id) {
      const callerArr = Array.from(callerIdSet);
      const [{ data: memberRow }, { data: groupRow }] = await Promise.all([
        supabaseAdmin
          .from("group_members")
          .select("id")
          .eq("group_id", attachment.group_id)
          .in("user_id", callerArr)
          .limit(1)
          .maybeSingle(),
        supabaseAdmin
          .from("groups")
          .select("created_by")
          .eq("id", attachment.group_id)
          .maybeSingle(),
      ]);

      return Boolean(memberRow || (groupRow?.created_by && callerIdSet.has(String(groupRow.created_by))));
    }

    // 1c. Backfilled DM participants directly on attachment metadata
    if (
      (attachment.sender_id && callerIdSet.has(String(attachment.sender_id))) ||
      (attachment.receiver_id && callerIdSet.has(String(attachment.receiver_id)))
    ) {
      return true;
    }

    // 1d. Newly uploaded pending attachment (before DM row insert finishes): uploader-only within short TTL
    if (attachment.uploader_id && callerIdSet.has(String(attachment.uploader_id))) {
      const createdMs = Date.parse(String(attachment.created_at || ""));
      if (Number.isFinite(createdMs) && Date.now() - createdMs <= PENDING_UPLOAD_TTL_MS) {
        return true;
      }
    }

    return false;
  }

  // 2. Exact equality fallback on direct_messages.attachment_path (no wildcards, no ilike)
  const { data: dmExact } = await supabaseAdmin
    .from("direct_messages")
    .select("id, sender_id, receiver_id, is_deleted")
    .eq("attachment_path", objectPath)
    .limit(1)
    .maybeSingle();

  if (dmExact && dmExact.is_deleted !== true) {
    return callerIdSet.has(String(dmExact.sender_id)) || callerIdSet.has(String(dmExact.receiver_id));
  }

  // 3. Exact equality fallback on direct_messages.media_url matching canonical bucket path
  const exactMediaUrl = `${SUPABASE_URL}/storage/v1/object/chat-attachments/${objectPath}`;
  const exactPublicMediaUrl = `${SUPABASE_URL}/storage/v1/object/public/chat-attachments/${objectPath}`;
  const { data: dmByExactUrl } = await supabaseAdmin
    .from("direct_messages")
    .select("id, sender_id, receiver_id, is_deleted")
    .in("media_url", [objectPath, `chat-attachment://${objectPath}`, exactMediaUrl, exactPublicMediaUrl])
    .limit(1)
    .maybeSingle();

  if (dmByExactUrl && dmByExactUrl.is_deleted !== true) {
    return callerIdSet.has(String(dmByExactUrl.sender_id)) || callerIdSet.has(String(dmByExactUrl.receiver_id));
  }

  return false;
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
      return jsonResponse({ error: "Unauthorized" }, 401);
    }

    let body: any;
    try {
      body = await req.json();
    } catch {
      return jsonResponse({ error: "Invalid JSON payload" }, 400);
    }

    const pathCheck = validateObjectPath(body?.path);
    if (!pathCheck.ok) {
      return jsonResponse({ error: pathCheck.error }, 400);
    }

    const expCheck = validateExpiresIn(body?.expiresIn);
    if (!expCheck.ok) {
      return jsonResponse({ error: expCheck.error }, 400);
    }

    const callerIds = await resolveCallerIds(authData.user.id);
    const callerIdSet = new Set(callerIds);

    const authorized = await isAuthorizedAttachmentParticipant(callerIdSet, pathCheck.path);
    if (!authorized) {
      return jsonResponse({ error: "Forbidden: Not an authorized participant for this attachment" }, 403);
    }

    const { data: signedData, error: signErr } = await supabaseAdmin.storage
      .from("chat-attachments")
      .createSignedUrl(pathCheck.path, expCheck.value);

    if (signErr || !signedData?.signedUrl) {
      return jsonResponse({ error: signErr?.message || "Attachment not found or signing failed" }, 404);
    }

    return jsonResponse({
      signedUrl: signedData.signedUrl,
      expiresIn: expCheck.value,
      path: pathCheck.path,
    });
  } catch (err: any) {
    console.error("[chat-attachment-url] Error:", err);
    return jsonResponse({ error: err?.message || "Internal server error" }, 500);
  }
});
