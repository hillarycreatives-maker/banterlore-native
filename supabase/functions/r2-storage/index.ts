import { corsHeaders } from "npm:@supabase/supabase-js@2/cors";
import { createClient } from "npm:@supabase/supabase-js@2";
import { S3Client, PutObjectCommand, GetObjectCommand, DeleteObjectCommand, CreateMultipartUploadCommand, UploadPartCommand, CompleteMultipartUploadCommand, AbortMultipartUploadCommand, ListPartsCommand, HeadObjectCommand } from "npm:@aws-sdk/client-s3@3.362.0";
import { getSignedUrl } from "npm:@aws-sdk/s3-request-presigner@3.362.0";

const endpoint = Deno.env.get("R2_ENDPOINT") || "";
const accessKeyId = Deno.env.get("R2_ACCESS_KEY_ID") || "";
const secretAccessKey = Deno.env.get("R2_SECRET_ACCESS_KEY") || "";
const bucket = Deno.env.get("R2_BUCKET_NAME") || "app-assets";
const privateMusicBucket = Deno.env.get("R2_MUSIC_PRIVATE_BUCKET") || "banterlore-music-private";
const publicBase = (Deno.env.get("R2_PUBLIC_BASE_URL") || "https://assets.buzzbee.company").replace(/\/+$/, "");
const s3 = new S3Client({ endpoint, region: "auto", credentials: { accessKeyId, secretAccessKey }, forcePathStyle: true });
const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { ...corsHeaders, "Content-Type": "application/json" } });

function validOwnedKey(key: unknown, userId: string): key is string {
  if (typeof key !== "string" || !key || key.length > 512 || key.startsWith("/") || key.includes("..") || key.includes("\\") || key.includes("?") || key.includes("#") || key.includes("\0")) return false;
  const roots = [
    `media-uploads/user-posts/${userId}/`, `media-uploads/user-posts/thumbnails/${userId}/`,
    `media-uploads/songs/${userId}/`, `media-uploads/songs/covers/${userId}/`, `media-uploads/songs/videos/${userId}/`,
    `media-uploads/songs/masters/${userId}/`, `media-uploads/songs/previews/${userId}/`,
    `media-uploads/music_videos/${userId}/`,
    `media-uploads/shop/${userId}/`, `audio-uploads/${userId}/`, `story-covers/${userId}/`, `character-images/${userId}/`,
    `ai-generations/${userId}/`, `media-uploads/avatars/${userId}/`, `media-uploads/covers/${userId}/`,
    `avatars/${userId}/`, `covers/${userId}/`,
  ];
  return roots.some(prefix => key.startsWith(prefix)) && key.split("/").every(part => !!part && part !== "." && part !== "..");
}

function isPrivateMusicKey(key: string): boolean {
  return /^audio-uploads\/[^/]+\/artist-tracks\//.test(key) ||
    /^media-uploads\/songs\/(?:masters|videos)\/[^/]+\//.test(key) ||
    /^media-uploads\/music_videos\/[^/]+\//.test(key);
}
function bucketForKey(key: string): string {
  return isPrivateMusicKey(key) ? privateMusicBucket : bucket;
}
function mediaUrlForKey(key: string): string {
  return isPrivateMusicKey(key) ? `private://${key}` : `${publicBase}/${key}`;
}
function privateKeyFrom(value: unknown): string | null {
  if (typeof value !== "string" || !value.trim()) return null;
  let key = value.trim();
  if (key.startsWith("private://")) key = key.slice("private://".length);
  else if (/^https?:\/\//i.test(key)) {
    try {
      const url = new URL(key);
      key = decodeURIComponent(url.pathname.replace(/^\/+/, ""));
    } catch { return null; }
  }
  if (/^[^/]+\/artist-tracks\//.test(key)) key = `audio-uploads/${key}`;
  return isPrivateMusicKey(key) ? key : null;
}

type UploadPolicy = { maxBytes: number; allowedMimes?: string[]; requiresDeclaredSize: boolean };
function uploadPolicyForKey(key: string): UploadPolicy {
  if (/^audio-uploads\/[^/]+\/artist-previews\//.test(key)) {
    return { maxBytes: 20 * 1024 * 1024, allowedMimes: ["audio/mpeg", "audio/mp4", "audio/aac"], requiresDeclaredSize: true };
  }
  if (/^audio-uploads\/[^/]+\/artist-tracks\//.test(key)) {
    return { maxBytes: 250 * 1024 * 1024, allowedMimes: ["audio/mpeg", "audio/mp4", "audio/aac", "audio/wav", "audio/ogg", "audio/flac", "audio/opus"], requiresDeclaredSize: true };
  }
  if (/^media-uploads\/music_videos\/[^/]+\//.test(key)) {
    return { maxBytes: 1024 * 1024 * 1024, allowedMimes: ["video/mp4"], requiresDeclaredSize: true };
  }
  if (/^media-uploads\/songs\/masters\/[^/]+\//.test(key)) {
    return { maxBytes: 250 * 1024 * 1024, allowedMimes: ["audio/mpeg", "audio/mp4", "audio/aac", "audio/wav", "audio/ogg", "audio/flac", "audio/opus"], requiresDeclaredSize: true };
  }
  if (/^media-uploads\/songs\/previews\/[^/]+\//.test(key)) {
    return { maxBytes: 20 * 1024 * 1024, allowedMimes: ["audio/mp4", "audio/aac"], requiresDeclaredSize: true };
  }
  if (/^media-uploads\/songs\/videos\/[^/]+\//.test(key)) {
    return { maxBytes: 1024 * 1024 * 1024, allowedMimes: ["video/mp4"], requiresDeclaredSize: true };
  }
  if (/^media-uploads\/songs\/covers\/[^/]+\//.test(key)) {
    return { maxBytes: 25 * 1024 * 1024, allowedMimes: ["image/webp", "image/jpeg", "image/png", "image/gif"], requiresDeclaredSize: true };
  }
  if (/^media-uploads\/songs\/(?!videos\/|covers\/|masters\/|previews\/)[^/]+\//.test(key)) {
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

    if (action === "sign-music-download") {
      const mediaId = typeof body.mediaId === "string" ? body.mediaId : "";
      const mediaType = body.mediaType === "video" ? "video" : "audio";
      if (!/^[0-9a-f-]{32,36}$/i.test(mediaId)) return json({ error: "A valid music media ID is required" }, 400);
      const serviceRoleKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") || "";
      if (!serviceRoleKey) return json({ error: "Music authorization service is not configured" }, 500);
      const admin = createClient(Deno.env.get("SUPABASE_URL")!, serviceRoleKey);
      let ownerProfileId = "";
      let rawAsset: unknown = null;
      let isPublished = false;
      let isApproved = false;

      if (mediaType === "audio") {
        const { data: song, error } = await admin.from("posted_songs")
          .select("id,user_id,full_audio_url,storage_path,is_active,moderation_status")
          .eq("id", mediaId).maybeSingle();
        if (error) throw error;
        if (!song) return json({ error: "Song not found" }, 404);
        ownerProfileId = String(song.user_id || "");
        rawAsset = song.full_audio_url || song.storage_path;
        isPublished = song.is_active === true;
        isApproved = String(song.moderation_status || "approved") === "approved";
      } else {
        const { data: song, error: songError } = await admin.from("posted_songs")
          .select("id,user_id,video_url,is_active,moderation_status")
          .eq("id", mediaId).maybeSingle();
        if (songError) throw songError;
        if (song && song.video_url) {
          ownerProfileId = String(song.user_id || "");
          rawAsset = song.video_url;
          isPublished = song.is_active === true;
          isApproved = String(song.moderation_status || "pending") === "approved";
        } else {
          const { data: post, error: postError } = await admin.from("user_posts")
            .select("id,user_id,media_url,post_type,is_published,moderation_status,specialization_tags,caption")
            .eq("id", mediaId).maybeSingle();
          if (postError) throw postError;
          if (!post || String(post.post_type || "").toLowerCase() !== "video") return json({ error: "Music video not found" }, 404);
          const tags = Array.isArray(post.specialization_tags) ? post.specialization_tags : [];
          const isMusicVideo = tags.includes("#official_music_video") || tags.includes("#artist_release") ||
            String(post.caption || "").toLowerCase().includes("#official_music_video");
          if (!isMusicVideo) return json({ error: "This video is not a music distribution asset" }, 403);
          ownerProfileId = String(post.user_id || "");
          rawAsset = post.media_url;
          isPublished = post.is_published === true;
          isApproved = String(post.moderation_status || "pending") === "approved";
        }
      }

      const privateKey = privateKeyFrom(rawAsset);
      if (!privateKey) return json({ error: "This release does not have a protected full-length master yet" }, 409);
      const { data: ownerProfile } = await admin.from("profiles").select("user_id").eq("id", ownerProfileId).maybeSingle();
      const ownerAuthUserId = String(ownerProfile?.user_id || ownerProfileId);
      const isOwner = ownerAuthUserId === user.id;
      let isAdmin = false;
      try {
        const { data: adminFlag } = await supabase.rpc("is_platform_admin");
        isAdmin = adminFlag === true;
      } catch {}
      const { data: viewerProfile, error: viewerProfileError } = await admin.from("profiles")
        .select("id").eq("user_id", user.id).maybeSingle();
      if (viewerProfileError) throw viewerProfileError;
      // Unlock ledgers use profile IDs; include the auth ID for legacy rows.
      const viewerIds = [...new Set([user.id, viewerProfile?.id].filter(Boolean))];
      let isUnlocked = false;
      if (mediaType === "audio") {
        const { data: unlock, error } = await admin.from("song_unlocks").select("id")
          .in("user_id", viewerIds).eq("song_id", mediaId).maybeSingle();
        if (error) throw error;
        isUnlocked = Boolean(unlock);
      } else {
        const { data: unlock, error } = await admin.from("music_video_unlocks").select("id")
          .in("user_id", viewerIds).eq("post_id", mediaId).maybeSingle();
        if (error) throw error;
        isUnlocked = Boolean(unlock);
      }
      if (!isOwner && !isAdmin && !(isPublished && isApproved && isUnlocked)) {
        return json({ error: "Unlock or purchase this release before requesting full playback" }, 403);
      }
      try {
        await s3.send(new HeadObjectCommand({ Bucket: privateMusicBucket, Key: privateKey }));
      } catch {
        return json({ error: "Protected master is missing from private storage" }, 404);
      }
      const signedUrl = await getSignedUrl(s3, new GetObjectCommand({ Bucket: privateMusicBucket, Key: privateKey }), { expiresIn: 300 });
      return json({ success: true, signedUrl, full_audio_url: signedUrl, expiresIn: 300, expiresAt: new Date(Date.now() + 300000).toISOString() });
    }

    if (action === "create-multipart" || action === "list-multipart" || action === "sign-part" || action === "complete-multipart" || action === "abort-multipart" || action === "head-object") {
      const key = typeof body.key === "string" ? body.key : "";
      if (!validOwnedKey(key, user.id)) return json({ error: "Storage key is outside your permitted namespace" }, 403);
      const targetBucket = bucketForKey(key);
      const uploadId = typeof body.uploadId === "string" ? body.uploadId : "";
      if (action === "create-multipart") {
        const contentType = typeof body.contentType === "string" ? body.contentType.slice(0, 120) : "application/octet-stream";
        const cacheControl = typeof body.cacheControl === "string" ? body.cacheControl.slice(0, 160) : "public, max-age=31536000, immutable";
        const declaredSize = Number(body.fileSize);
        const uploadValidation = validateUpload(key, contentType, declaredSize);
        if (uploadValidation) return json({ error: uploadValidation.error }, uploadValidation.status);
        const created = await s3.send(new CreateMultipartUploadCommand({ Bucket: targetBucket, Key: key, ContentType: contentType, CacheControl: cacheControl }));
        if (!created.UploadId) return json({ error: "Could not create multipart upload" }, 500);
        return json({ uploadId: created.UploadId, key, publicUrl: mediaUrlForKey(key), private: isPrivateMusicKey(key) });
      }
      if (action === "head-object") {
        try {
          const head = await s3.send(new HeadObjectCommand({ Bucket: targetBucket, Key: key }));
          return json({ exists: true, size: head.ContentLength || 0, contentType: head.ContentType || null });
        } catch {
          return json({ exists: false }, 404);
        }
      }
      if (!uploadId) return json({ error: "Multipart upload ID is required" }, 400);
      if (action === "list-multipart") {
        const listed = await s3.send(new ListPartsCommand({ Bucket: targetBucket, Key: key, UploadId: uploadId }));
        return json({ parts: (listed.Parts || []).map(p => ({ partNumber: p.PartNumber, etag: p.ETag, size: p.Size })) });
      }
      if (action === "sign-part") {
        const partNumber = Number(body.partNumber);
        if (!Number.isInteger(partNumber) || partNumber < 1 || partNumber > 10000) return json({ error: "Invalid multipart part number" }, 400);
        const uploadUrl = await getSignedUrl(s3, new UploadPartCommand({ Bucket: targetBucket, Key: key, UploadId: uploadId, PartNumber: partNumber }), { expiresIn: 900 });
        return json({ uploadUrl, partNumber, expiresIn: 900 });
      }
      if (action === "complete-multipart") {
        if (!Array.isArray(body.parts) || !body.parts.length) return json({ error: "Multipart completion requires uploaded parts" }, 400);
        type CompletedPart = { PartNumber: number; ETag: string };
        const parts: CompletedPart[] = body.parts.map((p: any) => ({ PartNumber: Number(p.partNumber), ETag: String(p.etag || "") }))
          .filter((p: CompletedPart) => Number.isInteger(p.PartNumber) && p.PartNumber > 0 && p.PartNumber <= 10000 && p.ETag.length > 0)
          .sort((a: CompletedPart, b: CompletedPart) => a.PartNumber - b.PartNumber);
        if (parts.length !== body.parts.length) return json({ error: "Invalid multipart part manifest" }, 400);
        const completed = await s3.send(new CompleteMultipartUploadCommand({ Bucket: targetBucket, Key: key, UploadId: uploadId, MultipartUpload: { Parts: parts } }));
        const head = await s3.send(new HeadObjectCommand({ Bucket: targetBucket, Key: key }));
        const finalValidation = validateUpload(key, head.ContentType || "", Number(head.ContentLength || 0));
        if (finalValidation) {
          await s3.send(new DeleteObjectCommand({ Bucket: targetBucket, Key: key }));
          return json({ error: finalValidation.error }, finalValidation.status);
        }
        return json({ ok: true, key, publicUrl: mediaUrlForKey(key), private: isPrivateMusicKey(key), etag: completed.ETag || null });
      }
      await s3.send(new AbortMultipartUploadCommand({ Bucket: targetBucket, Key: key, UploadId: uploadId }));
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
        const uploadUrl = await getSignedUrl(s3, new PutObjectCommand({ Bucket: bucketForKey(item.key), Key: item.key, ContentType: contentType, CacheControl: cacheControl, ...(Number.isSafeInteger(fileSize) ? { ContentLength: fileSize } : {}) }), { expiresIn: 900, signableHeaders: new Set(["host", "content-type", "cache-control", "content-length"]) });
        uploads.push({ uploadUrl, key: item.key, publicUrl: mediaUrlForKey(item.key), private: isPrivateMusicKey(item.key) });
      }
      return json({ uploads });
    }
    const key = typeof body.key === "string" ? body.key : "";
    if (!validOwnedKey(key, user.id)) return json({ error: "Storage key is outside your permitted namespace" }, 403);
    if (action === "delete") {
      await s3.send(new DeleteObjectCommand({ Bucket: bucketForKey(key), Key: key }));
      return json({ ok: true });
    }
    if (action === "sign-upload") {
      const contentType = typeof body.contentType === "string" ? body.contentType.slice(0, 120) : "application/octet-stream";
      const cacheControl = typeof body.cacheControl === "string" ? body.cacheControl.slice(0, 160) : "public, max-age=31536000, immutable";
      const fileSize = Number(body.fileSize);
      const uploadValidation = validateUpload(key, contentType, fileSize);
      if (uploadValidation) return json({ error: uploadValidation.error }, uploadValidation.status);
      const uploadUrl = await getSignedUrl(s3, new PutObjectCommand({ Bucket: bucketForKey(key), Key: key, ContentType: contentType, CacheControl: cacheControl, ...(Number.isSafeInteger(fileSize) ? { ContentLength: fileSize } : {}) }), { expiresIn: 900, signableHeaders: new Set(["host", "content-type", "cache-control", "content-length"]) });
      return json({ uploadUrl, key, publicUrl: mediaUrlForKey(key), private: isPrivateMusicKey(key), expiresIn: 900 });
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