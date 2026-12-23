import { serve } from "https://deno.land/std@0.168.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
};

serve(async (req) => {
  if (req.method === "OPTIONS") return new Response(null, { headers: corsHeaders });
  try {
    const supabase = createClient(
      Deno.env.get("SUPABASE_URL")!,
      Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!,
    );
    const { content_type, content_id, watch_seconds } = await req.json();
    if (!content_type || !content_id) {
      return new Response(JSON.stringify({ error: "Missing fields" }), { status: 400, headers: corsHeaders });
    }

    let viewer_id: string | null = null;
    const auth = req.headers.get("Authorization");
    if (!auth?.startsWith("Bearer ")) {
      return new Response(JSON.stringify({ error: "Unauthorized" }), {
        status: 401, headers: { ...corsHeaders, "Content-Type": "application/json" },
      });
    }
    const { data: { user }, error: authErr } = await supabase.auth.getUser(auth.replace("Bearer ", ""));
    if (authErr || !user) {
      return new Response(JSON.stringify({ error: "Unauthorized" }), {
        status: 401, headers: { ...corsHeaders, "Content-Type": "application/json" },
      });
    }
    viewer_id = user.id;

    // Only record an earnings candidate after at least 30 seconds of playback.
    // The client accumulator ignores pauses, buffering and seek jumps.
    const MAX_WATCH_SECONDS = 4 * 60 * 60;
    const safeWatch = Math.min(MAX_WATCH_SECONDS, Math.max(0, Math.floor(Number(watch_seconds) || 0)));
    if (safeWatch < 30) {
      return new Response(JSON.stringify({ error: "At least 30 seconds of playback is required" }), {
        status: 400, headers: { ...corsHeaders, "Content-Type": "application/json" },
      });
    }

    // Resolve owner_id by content_type
    let owner_id: string | null = null;
    if (content_type === "post") {
      const { data } = await supabase.from("user_posts").select("user_id").eq("id", content_id).maybeSingle();
      owner_id = data?.user_id ?? null;
    } else if (content_type === "song") {
      const { data } = await supabase.from("posted_songs").select("user_id").eq("id", content_id).maybeSingle();
      owner_id = data?.user_id ?? null;
    } else if (content_type === "movie") {
      const { data } = await supabase.from("movies").select("uploader_id").eq("id", content_id).maybeSingle();
      owner_id = data?.uploader_id ?? null;
    } else if (content_type === "stream" || content_type === "live_stream" || content_type === "live") {
      const { data } = await supabase.from("streams").select("user_id").eq("id", content_id).maybeSingle();
      owner_id = data?.user_id ?? null;
    }

    if (!owner_id) {
      return new Response(JSON.stringify({ error: "Owner not found" }), { status: 404, headers: corsHeaders });
    }

    // Don't count owner's own views
    if (viewer_id && viewer_id === owner_id) {
      return new Response(JSON.stringify({ success: true, skipped: true }), { headers: { ...corsHeaders, "Content-Type": "application/json" } });
    }

    const normalizedType = content_type === "live_stream" || content_type === "live" ? "stream" : content_type;
    const { data: counted, error: insertError } = await supabase.rpc("record_video_view_event", {
      p_viewer_id: viewer_id,
      p_owner_id: owner_id,
      p_content_type: normalizedType,
      p_content_id: String(content_id),
      p_watch_seconds: safeWatch,
    });
    if (insertError) throw insertError;

    return new Response(JSON.stringify({ success: true, counted: counted === true }), {
      headers: { ...corsHeaders, "Content-Type": "application/json" },
    });
  } catch (err: any) {
    return new Response(JSON.stringify({ error: err?.message || "Unknown" }), {
      status: 500, headers: { ...corsHeaders, "Content-Type": "application/json" },
    });
  }
});