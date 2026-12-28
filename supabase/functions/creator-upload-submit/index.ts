import { createClient } from "npm:@supabase/supabase-js@2";
import { S3Client, HeadObjectCommand } from "npm:@aws-sdk/client-s3@3.362.0";

const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type, x-client-info",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};
const r2Endpoint = Deno.env.get("R2_ENDPOINT") || "";
const r2AccessKeyId = Deno.env.get("R2_ACCESS_KEY_ID") || "";
const r2SecretAccessKey = Deno.env.get("R2_SECRET_ACCESS_KEY") || "";
const r2Bucket = Deno.env.get("R2_BUCKET_NAME") || "app-assets";
const publicBase = Deno.env.get("R2_PUBLIC_BASE_URL") || "https://assets.buzzbee.company";
const r2 = r2Endpoint && r2AccessKeyId && r2SecretAccessKey
  ? new S3Client({ endpoint: r2Endpoint, region: "auto", credentials: { accessKeyId: r2AccessKeyId, secretAccessKey: r2SecretAccessKey }, forcePathStyle: true })
  : null;
const reply = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { ...cors, "Content-Type": "application/json" } });

function validMediaUrl(value: unknown, userId: string): value is string {
  if (typeof value !== "string" || value.length > 2048) return false;
  try {
    const url = new URL(value);
    if (url.protocol !== "https:") return false;
    const allowedHost = new URL(publicBase).host;
    if (url.host !== allowedHost) return false;
    const path = decodeURIComponent(url.pathname);
    return path.includes(`/media-uploads/user-posts/${userId}/`) ||
      path.includes(`/media-uploads/user-posts/thumbnails/${userId}/`);
  } catch { return false; }
}

Deno.serve(async (req) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: cors });
  if (req.method !== "POST") return reply({ error: "Method not allowed" }, 405);
  const url = Deno.env.get("SUPABASE_URL");
  const anon = Deno.env.get("SUPABASE_ANON_KEY");
  const service = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  if (!url || !anon || !service) return reply({ error: "Server configuration missing" }, 500);
  const auth = req.headers.get("Authorization") || "";
  const userClient = createClient(url, anon, { global: { headers: { Authorization: auth } } });
  const { data: { user }, error: authError } = await userClient.auth.getUser();
  if (authError || !user) return reply({ error: "Unauthorized" }, 401);

  const body = await req.json().catch(() => null);
  if (!body || typeof body !== "object") return reply({ error: "Invalid request body" }, 400);
  const postType = body.postType === "video" ? "video" : body.postType === "photo" ? "photo" : body.postType === "text" ? "text" : "";
  if (!postType) return reply({ error: "Post type must be text, photo, or video" }, 400);
  const rawDeclaration = body.contentDeclaration && typeof body.contentDeclaration === "object" ? body.contentDeclaration : null;
  const contentOrigin = String(rawDeclaration?.contentOrigin || "");
  const rightsBasis = String(rawDeclaration?.rightsBasis || "");
  const aiDetails = String(rawDeclaration?.aiDetails || "").trim().slice(0, 1000);
  const rightsDetails = String(rawDeclaration?.rightsDetails || "").trim().slice(0, 1000);
  const declaredAt = new Date(String(rawDeclaration?.declaredAt || ""));
  if (!rawDeclaration || !["original","ai_assisted","ai_generated"].includes(contentOrigin)) {
    return reply({ error: "Declare whether this post is original, AI-assisted or AI-generated before publishing" }, 400);
  }
  if (rawDeclaration.ownershipConfirmed !== true || typeof rawDeclaration.watermarkFreeConfirmed !== "boolean") {
    return reply({ error: "Confirm content ownership or licensing and declare watermark status before publishing" }, 400);
  }
  if (!["owned","licensed","permission","public_domain"].includes(rightsBasis)) {
    return reply({ error: "Select the rights basis for this content" }, 400);
  }
  if (rightsBasis !== "owned" && rightsDetails.length < 3) {
    return reply({ error: "Add details about the licence, permission or public-domain source" }, 400);
  }
  if (contentOrigin !== "original" && aiDetails.length < 3) {
    return reply({ error: "Describe the AI tools or assistance used for this content" }, 400);
  }
  if (rawDeclaration.declarationVersion !== "bl-content-v1" ||
      Number.isNaN(declaredAt.getTime()) || declaredAt.getTime() > Date.now() + 5 * 60 * 1000) {
    return reply({ error: "Content declaration version or timestamp is invalid" }, 400);
  }
  const contentDeclaration = {
    content_origin: contentOrigin,
    ai_assisted: contentOrigin === "ai_assisted",
    ai_generated: contentOrigin === "ai_generated",
    ai_details: contentOrigin === "original" ? null : aiDetails,
    rights_basis: rightsBasis,
    rights_details: rightsBasis === "owned" ? null : rightsDetails,
    ownership_confirmed: true,
    watermark_free_confirmed: rawDeclaration.watermarkFreeConfirmed,
    declaration_version: "bl-content-v1",
    declared_at: declaredAt.toISOString(),
  };
  const mediaUrls = Array.isArray(body.mediaUrls) ? body.mediaUrls : [];
  if (postType === "text") {
    if (mediaUrls.length) return reply({ error: "Text posts cannot contain media files" }, 400);
    if (typeof body.caption !== "string" || !body.caption.trim()) return reply({ error: "Text post content is required" }, 400);
  } else {
    if (!mediaUrls.length || mediaUrls.length > 20) return reply({ error: "A post must contain 1 to 20 media files" }, 400);
    if (postType === "video" && mediaUrls.length !== 1) return reply({ error: "A video post must contain exactly one rendered video" }, 400);
    if (postType === "photo" && mediaUrls.some((v: unknown) => typeof v === "string" && /\.(mp4|mov|webm)(\?|$)/i.test(v))) {
      return reply({ error: "Photo carousels cannot contain video files" }, 400);
    }
    if (!mediaUrls.every((v: unknown) => validMediaUrl(v, user.id))) return reply({ error: "Media URL is outside the authenticated creator's storage namespace" }, 403);
    const mediaExtensionsValid = mediaUrls.every((value: string) => {
      try {
        const pathname = new URL(value).pathname.toLowerCase();
        return postType === "video" ? pathname.endsWith(".mp4") : /\.(webp|gif|jpg|jpeg|png)$/.test(pathname);
      } catch { return false; }
    });
    if (!mediaExtensionsValid) return reply({ error: postType === "video" ? "Video posts must use the optimized MP4 rendition" : "Photo posts may contain images only" }, 400);
  }
  const thumbnailUrl = body.thumbnailUrl == null ? null : body.thumbnailUrl;
  if (thumbnailUrl !== null && (postType === "text" || !validMediaUrl(thumbnailUrl, user.id))) return reply({ error: "Invalid thumbnail URL" }, 403);
  if (postType !== "text" && !r2) return reply({ error: "R2 verification is not configured" }, 500);
  const verifyObject = async (mediaUrl: string, expected: "video" | "image") => {
    if (!r2) throw new Error("R2 verification is not configured");
    const objectPath = decodeURIComponent(new URL(mediaUrl).pathname).replace(/^\/+/, "");
    const object = await r2.send(new HeadObjectCommand({ Bucket: r2Bucket, Key: objectPath }));
    if (!object.ContentLength || object.ContentLength <= 0) throw new Error("Uploaded media object is empty");
    const maxBytes = expected === "video" ? 150 * 1024 * 1024 : 25 * 1024 * 1024;
    if (object.ContentLength > maxBytes) throw new Error("Uploaded media exceeds the creator upload size limit");
    const mime = (object.ContentType || "").toLowerCase();
    if (expected === "video" && mime !== "video/mp4") throw new Error("Video object is not an MP4");
    if (expected === "image" && !mime.startsWith("image/")) throw new Error("Carousel object is not an image");
  };
  if (postType !== "text") {
    try {
      for (const mediaUrl of mediaUrls as string[]) await verifyObject(mediaUrl, postType === "video" ? "video" : "image");
      if (thumbnailUrl) await verifyObject(thumbnailUrl, "image");
    } catch (error) {
      console.warn("creator-upload-submit media verification failed", error);
      return reply({ error: "Uploaded media could not be verified in R2" }, 400);
    }
  }

  const admin = createClient(url, service, { auth: { persistSession: false } });
  const { data: profile, error: profileError } = await admin.from("profiles")
    .select("id").eq("user_id", user.id).maybeSingle();
  if (profileError || !profile?.id) return reply({ error: "Creator profile is not ready for publishing" }, 409);
  const postOwnerId = profile.id as string;
  let sound: { id: string; artist_user_id: string | null; clip_start: number; clip_end: number; audio_url: string | null } | null = null;
  const soundId = typeof body.soundId === "string" ? body.soundId.trim() : "";
  if (postType === "text" && soundId) return reply({ error: "Text posts cannot attach audio files" }, 400);
  if (soundId) {
    const { data, error } = await admin.from("sounds")
      .select("id,artist_user_id,clip_start,clip_end,duration,audio_url,is_banterlore_catalogue,moderation_status,rights_confirmed")
      .eq("id", soundId).maybeSingle();
    if (error) return reply({ error: "Could not validate catalogue music" }, 500);
    if (!data || !data.audio_url || !data.is_banterlore_catalogue || data.moderation_status !== "approved" || !data.rights_confirmed) {
      return reply({ error: "Only approved, rights-cleared BanterLore catalogue tracks can be attached" }, 400);
    }
    const trackDuration = Number(data.duration || 30);
    const defaultStart = Number(data.clip_start || 0);
    const defaultEnd = Math.min(Number(data.clip_end || 30), trackDuration);
    const start = Number(body.clipStart ?? defaultStart);
    const end = Number(body.clipEnd ?? defaultEnd);
    if (!Number.isFinite(start) || !Number.isFinite(end) || start < 0 || end <= start || end - start > 30 || end > Number(data.duration || end)) {
      return reply({ error: "Music clip must be within the approved track and no longer than 30 seconds" }, 400);
    }
    sound = { id: data.id, artist_user_id: data.artist_user_id, clip_start: start, clip_end: end, audio_url: data.audio_url };
  }

  const uploadId = typeof body.uploadId === "string" ? body.uploadId.trim() : "";
  if (!uploadId || uploadId.length > 160 || !/^[a-zA-Z0-9_-]+$/.test(uploadId)) return reply({ error: "A valid upload ID is required" }, 400);
  const ensureDeclaration = async (postId: string | null) => {
    const { data: prior, error: priorError } = await admin.from("creator_content_declarations")
      .select("id,user_id,profile_id,post_id,content_origin,ai_assisted,ai_generated,ai_details,rights_basis,rights_details,ownership_confirmed,watermark_free_confirmed,declaration_version")
      .eq("upload_id", uploadId).maybeSingle();
    if (priorError) throw priorError;
    if (prior) {
      if (prior.user_id !== user.id || prior.profile_id !== postOwnerId ||
          prior.content_origin !== contentDeclaration.content_origin ||
          prior.ai_assisted !== contentDeclaration.ai_assisted ||
          prior.ai_generated !== contentDeclaration.ai_generated ||
          prior.ai_details !== contentDeclaration.ai_details ||
          prior.rights_basis !== contentDeclaration.rights_basis ||
          prior.rights_details !== contentDeclaration.rights_details ||
          prior.ownership_confirmed !== true ||
          prior.watermark_free_confirmed !== contentDeclaration.watermark_free_confirmed ||
          prior.declaration_version !== contentDeclaration.declaration_version) {
        throw new Error("This upload ID is already linked to a different content declaration");
      }
      if (postId && prior.post_id && prior.post_id !== postId) throw new Error("Content declaration is linked to a different post");
      if (postId && !prior.post_id) {
        const { error } = await admin.from("creator_content_declarations")
          .update({ post_id: postId, attached_at: new Date().toISOString() }).eq("id", prior.id);
        if (error) throw error;
      }
      return;
    }
    const { error: insertDeclarationError } = await admin.from("creator_content_declarations").insert({
      upload_id: uploadId,
      post_id: postId,
      user_id: user.id,
      profile_id: postOwnerId,
      ...contentDeclaration,
      attached_at: postId ? new Date().toISOString() : null,
    });
    if (insertDeclarationError) throw insertDeclarationError;
  };

  const { data: existing, error: existingError } = await admin.from("user_posts")
    .select("id,user_id,post_type,media_url,media_urls,video_url,thumbnail_url,audio_url,caption,bg_color,tags,specialization_tags,sound_id,clip_start,clip_end,moderation_status,is_published,created_at")
    .eq("user_id", postOwnerId).eq("creator_upload_id", uploadId).maybeSingle();
  if (existingError) return reply({ error: "Could not verify the existing upload" }, 500);
  if (existing) {
    try {
      await ensureDeclaration(existing.id);
    } catch (error) {
      console.error("creator content declaration repair failed", error);
      return reply({ error: "Could not verify the content declaration for this upload" }, 409);
    }
    // Repair the narrow crash window where the post insert succeeded but the Edge
    // Function stopped before recording its catalogue-music usage ledger row.
    if (existing.sound_id) {
      const { data: usage, error: usageReadError } = await admin.from("post_music_usage")
        .select("post_id").eq("post_id", existing.id).eq("sound_id", existing.sound_id).maybeSingle();
      if (usageReadError) return reply({ error: "Could not verify catalogue music attribution" }, 500);
      if (!usage) {
        const { data: existingSound, error: existingSoundError } = await admin.from("sounds")
          .select("artist_user_id").eq("id", existing.sound_id).maybeSingle();
        if (existingSoundError || !existingSound) {
          return reply({ error: "Could not restore catalogue music attribution" }, 500);
        }
        const { error: repairError } = await admin.from("post_music_usage").insert({
          post_id: existing.id,
          sound_id: existing.sound_id,
          creator_user_id: user.id,
          artist_user_id: existingSound.artist_user_id,
          clip_start: Number(existing.clip_start ?? 0),
          clip_end: Number(existing.clip_end ?? 30),
          rights_confirmed_at: new Date().toISOString(),
        });
        if (repairError && repairError.code !== "23505") {
          console.error("creator sound ledger repair failed", repairError);
          return reply({ error: "Could not restore catalogue music attribution" }, 500);
        }
      }
    }
    return reply({ ok: true, duplicate: true, post: existing });
  }

  const tags = Array.isArray(body.tags) ? body.tags.filter((v: unknown) => typeof v === "string").slice(0, 30) : [];
  const specializationTags = Array.isArray(body.specializationTags)
    ? body.specializationTags.filter((v: unknown) => typeof v === "string").slice(0, 30)
    : [];
  try {
    await ensureDeclaration(null);
  } catch (error) {
    console.error("creator content declaration insert failed", error);
    return reply({ error: "Could not record the required content declaration" }, 409);
  }
  const row: Record<string, unknown> = {
    creator_upload_id: uploadId,
    user_id: postOwnerId,
    post_type: postType,
    media_url: mediaUrls[0] ?? null,
    media_urls: postType === "photo" ? mediaUrls : null,
    video_url: postType === "video" ? mediaUrls[0] : null,
    thumbnail_url: thumbnailUrl,
    bg_color: postType === "text" && typeof body.bgColor === "string" ? body.bgColor.slice(0, 40) : null,
    caption: typeof body.caption === "string" ? body.caption.slice(0, 5000) : null,
    tags,
    specialization_tags: specializationTags,
    sound_id: sound?.id ?? null,
    // Video edits already contain the soundtrack in their rendered audio mix.
    // Preserve sound_id and clip metadata for rights attribution, but avoid a
    // second independent audio stream during feed playback.
    audio_url: sound && !(postType === "video" && body.musicEmbedded === true) ? sound.audio_url : null,
    clip_start: sound?.clip_start ?? 0,
    clip_end: sound?.clip_end ?? 30,
    moderation_status: "pending",
    is_published: false,
  };
  const { data: post, error: insertError } = await admin.from("user_posts").insert(row).select("id,user_id,post_type,media_url,media_urls,video_url,thumbnail_url,audio_url,caption,bg_color,tags,specialization_tags,sound_id,clip_start,clip_end,moderation_status,is_published,created_at").single();
  if (insertError || !post) {
    if (insertError?.code === "23505") {
      const { data: duplicate } = await admin.from("user_posts")
        .select("id,user_id,post_type,media_url,media_urls,video_url,thumbnail_url,audio_url,caption,bg_color,tags,specialization_tags,sound_id,clip_start,clip_end,moderation_status,is_published,created_at")
        .eq("user_id", postOwnerId).eq("creator_upload_id", uploadId).maybeSingle();
      if (duplicate) {
        try { await ensureDeclaration(duplicate.id); } catch (declarationError) {
          console.error("creator declaration duplicate repair failed", declarationError);
          return reply({ error: "Could not restore the required content declaration" }, 500);
        }
        return reply({ ok: true, duplicate: true, post: duplicate });
      }
    }
    await admin.from("creator_content_declarations").delete()
      .eq("upload_id", uploadId).is("post_id", null);
    console.error("creator-upload-submit insert failed", insertError);
    return reply({ error: "Could not submit post for moderation" }, 500);
  }
  if (sound) {
    const { error: ledgerError } = await admin.from("post_music_usage").insert({
      post_id: post.id,
      sound_id: sound.id,
      creator_user_id: user.id,
      artist_user_id: sound.artist_user_id,
      clip_start: sound.clip_start,
      clip_end: sound.clip_end,
      rights_confirmed_at: new Date().toISOString(),
    });
    if (ledgerError) {
      await admin.from("user_posts").delete().eq("id", post.id).eq("user_id", postOwnerId);
      console.error("creator sound ledger insert failed", ledgerError);
      return reply({ error: "Could not record catalogue music usage" }, 500);
    }
  }
  return reply({ ok: true, post });
});
