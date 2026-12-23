import { serve } from "https://deno.land/std@0.168.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { ...corsHeaders, "Content-Type": "application/json" },
  });

serve(async (req) => {
  if (req.method === "OPTIONS") return new Response(null, { headers: corsHeaders });
  if (req.method !== "POST") return json({ error: "Method not allowed" }, 405);

  try {
    const url = Deno.env.get("SUPABASE_URL");
    const anonKey = Deno.env.get("SUPABASE_ANON_KEY");
    const serviceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
    if (!url || !anonKey || !serviceKey) return json({ error: "View tracking is not configured" }, 500);

    const authHeader = req.headers.get("Authorization");
    if (!authHeader?.startsWith("Bearer ")) return json({ error: "Unauthorized" }, 401);

    const serviceClient = createClient(url, serviceKey, {
      auth: { persistSession: false, autoRefreshToken: false },
    });
    const { data: { user }, error: authError } = await serviceClient.auth.getUser(authHeader.slice(7));
    if (authError || !user) return json({ error: "Unauthorized" }, 401);

    // Keep user-scoped reads/RPCs under the caller's JWT so RLS and auth.uid()
    // remain effective. The service client is reserved for trusted owner
    // normalization and the service-only event RPC.
    const viewerClient = createClient(url, anonKey, {
      global: { headers: { Authorization: authHeader } },
      auth: { persistSession: false, autoRefreshToken: false },
    });

    const body = await req.json();
    const rawType = String(body?.content_type ?? "").trim().toLowerCase();
    const contentId = String(body?.content_id ?? "").trim();
    const type = rawType === "live_stream" || rawType === "live" ? "stream" : rawType;
    if (!contentId || contentId.length > 200 || !["post", "song", "movie", "stream"].includes(type)) {
      return json({ error: "Invalid content type or content ID" }, 400);
    }

    // A video-view event is only eligible after the client playback accumulator
    // reports at least 30 seconds. The server applies the threshold again here.
    const MAX_WATCH_SECONDS = 4 * 60 * 60;
    const safeWatch = Math.min(MAX_WATCH_SECONDS, Math.max(0, Math.floor(Number(body?.watch_seconds) || 0)));
    if (safeWatch < 30) return json({ error: "At least 30 seconds of playback is required" }, 400);

    if (type === "post") {
      const { data: canView, error: visibilityError } = await viewerClient.rpc("can_view_post", {
        p_post_id: contentId,
      });
      if (visibilityError || canView !== true) return json({ error: "Post is not visible to this viewer" }, 403);

      const { data: post, error: postError } = await viewerClient
        .from("user_posts")
        .select("id,is_published,moderation_status")
        .eq("id", contentId)
        .maybeSingle();
      if (postError || !post || post.is_published !== true || post.moderation_status !== "approved") {
        return json({ error: "Post is not eligible for video-view tracking" }, 403);
      }

      const { data, error } = await viewerClient.rpc("record_video_view", {
        p_content_id: contentId,
        p_content_type: "post",
        p_watch_seconds: safeWatch,
        p_device_id: null,
        p_is_boosted: false,
      });
      if (error) throw error;
      return json({ success: data?.success === true, counted: data?.counted === true, reason: data?.reason ?? null });
    }

    if (type === "song") {
      const { data: canView, error: visibilityError } = await viewerClient.rpc("can_view_song", {
        p_song_id: contentId,
      });
      if (visibilityError || canView !== true) return json({ error: "Song is not visible to this viewer" }, 403);

      const { data: song, error: songError } = await viewerClient
        .from("posted_songs")
        .select("id,is_active,moderation_status,audio_url")
        .eq("id", contentId)
        .maybeSingle();
      if (songError || !song || song.is_active !== true || song.moderation_status !== "approved" || !song.audio_url) {
        return json({ error: "Song is not eligible for video-view tracking" }, 403);
      }

      const { data, error } = await viewerClient.rpc("record_video_view", {
        p_content_id: contentId,
        p_content_type: "song",
        p_watch_seconds: safeWatch,
        p_device_id: null,
        p_is_boosted: false,
      });
      if (error) throw error;
      return json({ success: data?.success === true, counted: data?.counted === true, reason: data?.reason ?? null });
    }

    let ownerId: string | null = null;
    if (type === "stream") {
      const { data: stream, error } = await viewerClient
        .from("streams")
        .select("id,user_id,is_live,started_at,ended_at")
        .eq("id", contentId)
        .maybeSingle();
      if (error || !stream || !stream.started_at) return json({ error: "Stream is not visible to this viewer" }, 404);

      const endedAt = stream.ended_at ? Date.parse(stream.ended_at) : null;
      if (stream.is_live !== true && endedAt !== null && Date.now() - endedAt > 60 * 60 * 1000) {
        return json({ error: "Stream is no longer eligible for view tracking" }, 403);
      }
      ownerId = stream.user_id ?? null;
    } else if (type === "movie") {
      const { data: movie, error } = await viewerClient
        .from("movies")
        .select("id,uploader_id")
        .eq("id", contentId)
        .maybeSingle();
      if (error || !movie) return json({ error: "Movie is not visible to this viewer" }, 404);
      ownerId = movie.uploader_id ?? null;
    }

    if (!ownerId) return json({ error: "Content owner not found" }, 404);
    const { data: ownerProfile } = await serviceClient
      .from("profiles")
      .select("user_id")
      .or(`id.eq.${ownerId},user_id.eq.${ownerId}`)
      .maybeSingle();
    const canonicalOwnerId = ownerProfile?.user_id ?? ownerId;
    if (canonicalOwnerId === user.id) return json({ success: true, counted: false, reason: "self_view" });

    const { data: counted, error: insertError } = await serviceClient.rpc("record_video_view_event", {
      p_viewer_id: user.id,
      p_owner_id: canonicalOwnerId,
      p_content_type: type,
      p_content_id: contentId,
      p_watch_seconds: safeWatch,
    });
    if (insertError) throw insertError;
    return json({ success: true, counted: counted === true });
  } catch (error) {
    const message = error instanceof Error ? error.message : "Unknown view-tracking error";
    return json({ error: message }, 500);
  }
});
