import { corsHeaders } from "npm:@supabase/supabase-js@2/cors";
import { createClient } from "npm:@supabase/supabase-js@2";
import { S3Client, PutObjectCommand, DeleteObjectCommand, CreateMultipartUploadCommand, UploadPartCommand, CompleteMultipartUploadCommand, AbortMultipartUploadCommand, ListPartsCommand, HeadObjectCommand } from "npm:@aws-sdk/client-s3@3.362.0";
import { getSignedUrl } from "npm:@aws-sdk/s3-request-presigner@3.362.0";

const endpoint = Deno.env.get("R2_ENDPOINT") || "";
const accessKeyId = Deno.env.get("R2_ACCESS_KEY_ID") || "";
const secretAccessKey = Deno.env.get("R2_SECRET_ACCESS_KEY") || "";
const bucket = Deno.env.get("R2_BUCKET_NAME") || "app-assets";
const publicBase = (Deno.env.get("R2_PUBLIC_BASE_URL") || "https://assets.buzzbee.company").replace(/\/+$/, "");
const s3 = new S3Client({ endpoint, region: "auto", credentials: { accessKeyId, secretAccessKey }, forcePathStyle: true });
const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { ...corsHeaders, "Content-Type": "application/json" } });

function validOwnedKey(key: unknown, userId: string): key is string {
  if (typeof key !== "string" || !key || key.length > 512 || key.startsWith("/") || key.includes("..") || key.includes("\\") || key.includes("?") || key.includes("#") || key.includes("\0")) return false;
  const roots = [
    `media-uploads/user-posts/${userId}/`, `media-uploads/user-posts/thumbnails/${userId}/`,
    `media-uploads/songs/${userId}/`, `media-uploads/songs/covers/${userId}/`, `media-uploads/songs/videos/${userId}/`,
    `media-uploads/shop/${userId}/`, `audio-uploads/${userId}/`, `story-covers/${userId}/`, `character-images/${userId}/`,
    `ai-generations/${userId}/`, `media-uploads/avatars/${userId}/`, `media-uploads/covers/${userId}/`,
    `avatars/${userId}/`, `covers/${userId}/`,
  ];
  return roots.some(prefix => key.startsWith(prefix)) && key.split("/").every(part => !!part && part !== "." && part !== "..");
}

type UploadPolicy = { maxBytes: number; allowedMimes?: string[]; requiresDeclaredSize: boolean };
function uploadPolicyForKey(key: string): UploadPolicy {
  if (/^audio-uploads\/[^/]+\/artist-tracks\//.test(key)) {
    return { maxBytes: 250 * 1024 * 1024, allowedMimes: ["audio/mpeg", "audio/mp4", "audio/aac", "audio/wav", "audio/ogg", "audio/flac", "audio/opus"], requiresDeclaredSize: true };
  }
  if (/^media-uploads\/songs\/videos\/[^/]+\//.test(key)) {
    return { maxBytes: 1024 * 1024 * 1024, allowedMimes: ["video/mp4"], requiresDeclaredSize: true };
  }
  if (/^media-uploads\/songs\/covers\/[^/]+\//.test(key)) {
    return { maxBytes: 25 * 1024 * 1024, allowedMimes: ["image/webp", "image/jpeg", "image/png", "image/gif"], requiresDeclaredSize: true };
  }
  if (/^media-uploads\/songs\/(?!videos\/|covers\/)[^/]+\//.test(key)) {
    return { maxBytes: 250 * 1024 * 1024, allowedMimes: ["audio/mpeg", "audio/mp4", "audio/aac", "audio/wav", "audio/ogg", "audio/flac", "audio/opus"], requiresDeclaredSize: true };
  }
  return { maxBytes: 1024 * 1024 * 1024, requiresDeclaredSize: false };
}
function validateUpload(key: string, contentType: string, fileSize: number): { error: string; status: number } | null {
  const policy = uploadPolicyForKey(key);
  const musicKey = policy.requiresDeclaredSize;
  if (musicKey && (!Number.isSafeInteger(fileSize) || fileSize <= 0)) {
    return { error: "A valid file size is required for music uploads", status: 400 };
  }
  if (Number.isSafeInteger(fileSize) && (fileSize <= 0 || fileSize > policy.maxBytes)) {
    return { error: "File exceeds the server-side upload size limit", status: 413 };
  }
  const mime = contentType.split(";")[0].trim().toLowerCase();
  if (policy.allowedMimes && !policy.allowedMimes.includes(mime)) {
    return { error: "File type is not allowed for this music upload", status: 415 };
  }
  return null;
}
Deno.serve(async (req) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: corsHeaders });
  if (req.method !== "POST") return json({ error: "Method not allowed" }, 405);
  if (!endpoint || !accessKeyId || !secretAccessKey) return json({ error: "R2 server configuration missing" }, 500);
  try {
    const authHeader = req.headers.get("Authorization") || "";
    const supabase = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_ANON_KEY")!, { global: { headers: { Authorization: authHeader } } });
    const { data: { user }, error: authError } = await supabase.auth.getUser();
    if (authError || !user) return json({ error: "Unauthorized" }, 401);
    const body = await req.json().catch(() => ({}));
    const action = typeof body.action === "string" ? body.action : "sign-upload";

    if (action === "create-multipart" || action === "list-multipart" || action === "sign-part" || action === "complete-multipart" || action === "abort-multipart" || action === "head-object") {
      const key = typeof body.key === "string" ? body.key : "";
      if (!validOwnedKey(key, user.id)) return json({ error: "Storage key is outside your permitted namespace" }, 403);
      const uploadId = typeof body.uploadId === "string" ? body.uploadId : "";
      if (action === "create-multipart") {
        const contentType = typeof body.contentType === "string" ? body.contentType.slice(0, 120) : "application/octet-stream";
        const cacheControl = typeof body.cacheControl === "string" ? body.cacheControl.slice(0, 160) : "public, max-age=31536000, immutable";
        const declaredSize = Number(body.fileSize);
        const uploadValidation = validateUpload(key, contentType, declaredSize);
        if (uploadValidation) return json({ error: uploadValidation.error }, uploadValidation.status);
        const created = await s3.send(new CreateMultipartUploadCommand({ Bucket: bucket, Key: key, ContentType: contentType, CacheControl: cacheControl }));
        if (!created.UploadId) return json({ error: "Could not create multipart upload" }, 500);
        return json({ uploadId: created.UploadId, key, publicUrl: `${publicBase}/${key}` });
      }
      if (action === "head-object") {
        try {
          const head = await s3.send(new HeadObjectCommand({ Bucket: bucket, Key: key }));
          return json({ exists: true, size: head.ContentLength || 0, contentType: head.ContentType || null });
        } catch {
          return json({ exists: false }, 404);
        }
      }
      if (!uploadId) return json({ error: "Multipart upload ID is required" }, 400);
      if (action === "list-multipart") {
        const listed = await s3.send(new ListPartsCommand({ Bucket: bucket, Key: key, UploadId: uploadId }));
        return json({ parts: (listed.Parts || []).map(p => ({ partNumber: p.PartNumber, etag: p.ETag, size: p.Size })) });
      }
      if (action === "sign-part") {
        const partNumber = Number(body.partNumber);
        if (!Number.isInteger(partNumber) || partNumber < 1 || partNumber > 10000) return json({ error: "Invalid multipart part number" }, 400);
        const uploadUrl = await getSignedUrl(s3, new UploadPartCommand({ Bucket: bucket, Key: key, UploadId: uploadId, PartNumber: partNumber }), { expiresIn: 900 });
        return json({ uploadUrl, partNumber, expiresIn: 900 });
      }
      if (action === "complete-multipart") {
        if (!Array.isArray(body.parts) || !body.parts.length) return json({ error: "Multipart completion requires uploaded parts" }, 400);
        const parts = body.parts.map((p: any) => ({ PartNumber: Number(p.partNumber), ETag: String(p.etag || "") }))
          .filter(p => Number.isInteger(p.PartNumber) && p.PartNumber > 0 && p.PartNumber <= 10000 && p.ETag.length > 0)
          .sort((a, b) => a.PartNumber - b.PartNumber);
        if (parts.length !== body.parts.length) return json({ error: "Invalid multipart part manifest" }, 400);
        const completed = await s3.send(new CompleteMultipartUploadCommand({ Bucket: bucket, Key: key, UploadId: uploadId, MultipartUpload: { Parts: parts } }));
        const head = await s3.send(new HeadObjectCommand({ Bucket: bucket, Key: key }));
        const finalValidation = validateUpload(key, head.ContentType || "", Number(head.ContentLength || 0));
        if (finalValidation) {
          await s3.send(new DeleteObjectCommand({ Bucket: bucket, Key: key }));
          return json({ error: finalValidation.error }, finalValidation.status);
        }
        return json({ ok: true, key, publicUrl: `${publicBase}/${key}`, etag: completed.ETag || null });
      }
      await s3.send(new AbortMultipartUploadCommand({ Bucket: bucket, Key: key, UploadId: uploadId }));
      return json({ ok: true });
    }

    if (action === "sign-uploads") {
      if (!Array.isArray(body.files) || body.files.length < 1 || body.files.length > 20) return json({ error: "Provide 1 to 20 files" }, 400);
      const uploads = [];
      for (const item of body.files) {
        if (!validOwnedKey(item?.key, user.id)) return json({ error: "Upload key is outside your permitted storage namespace" }, 403);
          const contentType = typeof item.contentType === "string" ? item.contentType.slice(0, 120) : "application/octet-stream";
        const cacheControl = typeof item.cacheControl === "string" ? item.cacheControl.slice(0, 160) : "public, max-age=31536000, immutable";
        const fileSize = Number(item.fileSize);
        const uploadValidation = validateUpload(item.key, contentType, fileSize);
        if (uploadValidation) return json({ error: uploadValidation.error }, uploadValidation.status);
        const uploadUrl = await getSignedUrl(s3, new PutObjectCommand({ Bucket: bucket, Key: item.key, ContentType: contentType, CacheControl: cacheControl, ...(Number.isSafeInteger(fileSize) ? { ContentLength: fileSize } : {}) }), { expiresIn: 900, signableHeaders: new Set(["host", "content-type", "cache-control", "content-length"]) });
        uploads.push({ uploadUrl, key: item.key, publicUrl: `${publicBase}/${item.key}` });
      }
      return json({ uploads });
    }
    const key = typeof body.key === "string" ? body.key : "";
    if (!validOwnedKey(key, user.id)) return json({ error: "Storage key is outside your permitted namespace" }, 403);
    if (action === "delete") {
      await s3.send(new DeleteObjectCommand({ Bucket: bucket, Key: key }));
      return json({ ok: true });
    }
    if (action === "sign-upload") {
      const contentType = typeof body.contentType === "string" ? body.contentType.slice(0, 120) : "application/octet-stream";
      const cacheControl = typeof body.cacheControl === "string" ? body.cacheControl.slice(0, 160) : "public, max-age=31536000, immutable";
      const fileSize = Number(body.fileSize);
      const uploadValidation = validateUpload(key, contentType, fileSize);
      if (uploadValidation) return json({ error: uploadValidation.error }, uploadValidation.status);
      const uploadUrl = await getSignedUrl(s3, new PutObjectCommand({ Bucket: bucket, Key: key, ContentType: contentType, CacheControl: cacheControl, ...(Number.isSafeInteger(fileSize) ? { ContentLength: fileSize } : {}) }), { expiresIn: 900, signableHeaders: new Set(["host", "content-type", "cache-control", "content-length"]) });
      return json({ uploadUrl, key, publicUrl: `${publicBase}/${key}`, expiresIn: 900 });
    }
    return json({ error: "Unknown action" }, 400);
  } catch (error) {
    console.error("r2-storage error:", error);
    const storageError = error as {
      name?: string;
      Code?: string;
      code?: string;
      $metadata?: { httpStatusCode?: number };
      message?: string;
    };
    const errorCode = String(storageError?.name || storageError?.Code || storageError?.code || "");
    const httpStatus = Number(storageError?.$metadata?.httpStatusCode || 0);
    const isMissingStorageResource = httpStatus === 404 ||
      /NoSuchUpload|NoSuchKey|NotFound/i.test(errorCode);
    return json(
      { error: error instanceof Error ? error.message : "Storage operation failed" },
      isMissingStorageResource ? 404 : 500
    );
  }
});