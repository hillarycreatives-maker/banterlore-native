import { createClient } from "npm:@supabase/supabase-js@2";
import { S3Client, PutObjectCommand, GetObjectCommand, HeadObjectCommand, DeleteObjectCommand } from "npm:@aws-sdk/client-s3@3.362.0";
import { getSignedUrl } from "npm:@aws-sdk/s3-request-presigner@3.362.0";

const SUPABASE_URL = Deno.env.get("SUPABASE_URL") || "";
const SUPABASE_ANON_KEY = Deno.env.get("SUPABASE_ANON_KEY") || Deno.env.get("SUPABASE_PUBLISHABLE_KEY") || "";
const SUPABASE_SERVICE_ROLE_KEY = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") || "";
const R2_ACCOUNT_ID = Deno.env.get("R2_ACCOUNT_ID") || "";
const R2_ENDPOINT = Deno.env.get("R2_IDENTITY_ENDPOINT") || (R2_ACCOUNT_ID ? `https://${R2_ACCOUNT_ID}.eu.r2.cloudflarestorage.com` : "");
const R2_ACCESS_KEY_ID = Deno.env.get("R2_ACCESS_KEY_ID") || "";
const R2_SECRET_ACCESS_KEY = Deno.env.get("R2_SECRET_ACCESS_KEY") || "";
const PRIVATE_BUCKET = Deno.env.get("R2_IDENTITY_BUCKET") || "banterlore-private-identity";

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};
const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { ...corsHeaders, "Content-Type": "application/json" } });

const s3 = new S3Client({
  endpoint: R2_ENDPOINT,
  region: "auto",
  credentials: { accessKeyId: R2_ACCESS_KEY_ID, secretAccessKey: R2_SECRET_ACCESS_KEY },
  forcePathStyle: true,
});

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: corsHeaders });
  if (req.method !== "POST") return json({ error: "Method not allowed" }, 405);
  if (!R2_ENDPOINT || !R2_ACCESS_KEY_ID || !R2_SECRET_ACCESS_KEY || !SUPABASE_URL || !SUPABASE_SERVICE_ROLE_KEY) {
    return json({ error: "Private identity storage is not configured" }, 503);
  }

  try {
    const authHeader = req.headers.get("Authorization") || "";
    const userClient = createClient(SUPABASE_URL, SUPABASE_ANON_KEY, { global: { headers: { Authorization: authHeader } } });
    const { data: authData, error: authError } = await userClient.auth.getUser();
    if (authError || !authData.user) return json({ error: "Authentication required" }, 401);
    const user = authData.user;
    const admin = createClient(SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY);
    const body = await req.json().catch(() => ({}));
    const action = String(body.action || "");
    const isAdmin = async () => {
      const { data, error } = await userClient.rpc("bl_is_super_admin");
      return !error && data === true;
    };

    if (action === "sign-upload") {
      const requestedPlan = String(body.requested_plan || "");
      if (!["permanent", "monthly"].includes(requestedPlan)) {
        return json({ error: "Choose a verification plan before submitting identity documents" }, 400);
      }
      const { data: pendingApplication, error: pendingApplicationError } = await userClient
        .from("badge_identity_applications")
        .select("id")
        .eq("user_id", user.id)
        .in("status", ["pending", "under_review"])
        .limit(1)
        .maybeSingle();
      if (pendingApplicationError) throw pendingApplicationError;
      if (pendingApplication) return json({ error: "Your identity application is already awaiting review" }, 409);
      const contentType = String(body.content_type || "").toLowerCase();
      const size = Number(body.size_bytes || 0);
      const allowed = new Map([["image/jpeg","jpg"],["image/png","png"],["application/pdf","pdf"]]);
      if (!allowed.has(contentType)) return json({ error: "Upload a JPG, PNG or PDF identity document" }, 400);
      if (!Number.isSafeInteger(size) || size < 1 || size > 10 * 1024 * 1024) return json({ error: "Identity document must be 10 MB or smaller" }, 400);
      const key = `identity-documents/${user.id}/${crypto.randomUUID()}.${allowed.get(contentType)}`;
      const uploadUrl = await getSignedUrl(s3, new PutObjectCommand({
        Bucket: PRIVATE_BUCKET, Key: key, ContentType: contentType, ContentLength: size,
        Metadata: { owner: user.id },
      }), { expiresIn: 300, signableHeaders: new Set(["host", "content-type", "content-length", "x-amz-meta-owner"]) });
      return json({ success: true, upload_url: uploadUrl, object_key: key, expires_in: 300 });
    }

    const key = String(body.object_key || "");
    if (!key || key.length > 512 || key.includes("..") || key.includes("\\") || key.startsWith("/")) return json({ error: "Invalid identity document key" }, 400);
    const owner = key.startsWith(`identity-documents/${user.id}/`);
    const adminAccess = !owner && await isAdmin();
    if (!owner && !adminAccess) return json({ error: "Access denied" }, 403);

    if (action === "sign-download") {
      const head = await s3.send(new HeadObjectCommand({ Bucket: PRIVATE_BUCKET, Key: key }));
      if (Number(head.ContentLength || 0) > 10 * 1024 * 1024) return json({ error: "Stored document exceeds permitted size" }, 400);
      if (adminAccess) {
        const { data: application, error: applicationError } = await admin
          .from("badge_identity_applications")
          .select("id,user_id")
          .eq("id_document_key", key)
          .maybeSingle();
        if (applicationError) throw applicationError;
        if (!application) return json({ error: "Identity document is not linked to an application" }, 404);
        const { error: auditError } = await admin.from("badge_admin_audit").insert({
          actor_user_id: user.id,
          target_user_id: application.user_id,
          action: "identity_document_viewed",
          entity_type: "badge_identity_application",
          entity_id: application.id,
          details: { document_type: "private_identity_document" },
        });
        if (auditError) throw auditError;
      }
      const downloadUrl = await getSignedUrl(s3, new GetObjectCommand({ Bucket: PRIVATE_BUCKET, Key: key }), { expiresIn: 120 });
      return json({ success: true, download_url: downloadUrl, expires_in: 120 });
    }

    if (action === "submit-application") {
      if (!owner) return json({ error: "Access denied" }, 403);
      const object = await s3.send(new GetObjectCommand({ Bucket: PRIVATE_BUCKET, Key: key }));
      const bytes = await object.Body?.transformToByteArray();
      if (!bytes || bytes.byteLength < 1 || bytes.byteLength > 10 * 1024 * 1024) return json({ error: "Identity document is missing or too large" }, 400);
      const contentType = String(object.ContentType || "").toLowerCase();
      const isPdf = contentType === "application/pdf" && bytes[0] === 0x25 && bytes[1] === 0x50 && bytes[2] === 0x44 && bytes[3] === 0x46;
      const isPng = contentType === "image/png" && bytes.length >= 8 &&
        bytes[0] === 0x89 && bytes[1] === 0x50 && bytes[2] === 0x4e && bytes[3] === 0x47;
      const isJpeg = contentType === "image/jpeg" && bytes.length >= 3 &&
        bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff;
      if (!isPdf && !isPng && !isJpeg) {
        await s3.send(new DeleteObjectCommand({ Bucket: PRIVATE_BUCKET, Key: key }));
        return json({ error: "The uploaded document does not match its declared JPG, PNG or PDF format" }, 400);
      }
      const digestInput = new Uint8Array(bytes.byteLength);
      digestInput.set(bytes);
      const digest = await crypto.subtle.digest("SHA-256", digestInput.buffer);
      const sha256 = Array.from(new Uint8Array(digest)).map((b) => b.toString(16).padStart(2, "0")).join("");
      // Redesigned flow: display name + username are snapshotted
      // server-side from the profile; the client sends only the
      // plan and the private ID document (digest computed above).
      // date_of_birth is optional and only needed when the profile
      // has none (the RPC returns code=date_of_birth_required).
      const { data, error } = await userClient.rpc("badge_submit_purchase_application", {
        p_plan: String(body.requested_plan || body.plan || ""),
        p_document_type: String(body.document_type || ""),
        p_document_key: key,
        p_document_sha256: sha256,
        p_date_of_birth: body.date_of_birth ? String(body.date_of_birth) : null,
      });
      if (error) {
        await s3.send(new DeleteObjectCommand({ Bucket: PRIVATE_BUCKET, Key: key }));
        throw error;
      }
      if (data && data.success === false) return json(data, 409);
      return json(data);
    }

    if (action === "delete") {
      if (!owner && !adminAccess) return json({ error: "Access denied" }, 403);
      await s3.send(new DeleteObjectCommand({ Bucket: PRIVATE_BUCKET, Key: key }));
      return json({ success: true });
    }

    return json({ error: "Unknown action" }, 400);
  } catch (error) {
    console.error("badge-identity-storage error:", error instanceof Error ? error.message : "unknown");
    return json({ error: error instanceof Error ? error.message : "Private identity storage operation failed" }, 500);
  }
});
