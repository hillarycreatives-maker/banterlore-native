import { serve } from "https://deno.land/std@0.177.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";
import { RtcTokenBuilder, RtcRole } from "npm:agora-token@2.0.7";

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

const CHANNEL_REGEX = /^[a-zA-Z0-9_-]{1,64}$/;
const TOKEN_TTL_SECONDS = 7200; // 2 hours

serve(async (req: Request) => {
  if (req.method === "OPTIONS") {
    return new Response("ok", { headers: corsHeaders });
  }

  if (req.method !== "POST") {
    return new Response(
      JSON.stringify({ error: "Method not allowed" }),
      { status: 405, headers: { ...corsHeaders, "Content-Type": "application/json" } }
    );
  }

  try {
    const appId = (Deno.env.get("AGORA_APP_ID") || "").trim();
    const appCertificate = (Deno.env.get("AGORA_APP_CERTIFICATE") || "").trim();

    if (!appId || !appCertificate) {
      return new Response(
        JSON.stringify({
          error: "Agora server credentials are not configured. Set AGORA_APP_ID and AGORA_APP_CERTIFICATE in Supabase Edge Function Secrets.",
        }),
        { status: 500, headers: { ...corsHeaders, "Content-Type": "application/json" } }
      );
    }

    const body = await req.json().catch(() => null);
    if (!body || typeof body !== "object") {
      return new Response(
        JSON.stringify({ error: "Invalid JSON body" }),
        { status: 400, headers: { ...corsHeaders, "Content-Type": "application/json" } }
      );
    }

    const channelName = String(body.channelName || "").trim();
    const roleRaw = String(body.role || "subscriber").trim().toLowerCase();
    const uidNum = Number(body.uid);

    if (!CHANNEL_REGEX.test(channelName)) {
      return new Response(
        JSON.stringify({ error: "Invalid channelName (must be 1-64 alphanumeric, underscore, or hyphen characters)" }),
        { status: 400, headers: { ...corsHeaders, "Content-Type": "application/json" } }
      );
    }

    if (!Number.isInteger(uidNum) || uidNum < 0 || uidNum > 2147483647) {
      return new Response(
        JSON.stringify({ error: "Invalid uid (must be an integer between 0 and 2147483647)" }),
        { status: 400, headers: { ...corsHeaders, "Content-Type": "application/json" } }
      );
    }

    const isPublisher = roleRaw === "publisher" || roleRaw === "broadcaster" || roleRaw === "host";

    // Publishers MUST present a valid signed-in Supabase user JWT
    if (isPublisher) {
      const authHeader = req.headers.get("Authorization") || "";
      const jwt = authHeader.startsWith("Bearer ") ? authHeader.slice(7).trim() : "";
      if (!jwt) {
        return new Response(
          JSON.stringify({ error: "Sign in required to broadcast live" }),
          { status: 401, headers: { ...corsHeaders, "Content-Type": "application/json" } }
        );
      }

      const supabaseUrl = Deno.env.get("SUPABASE_URL") || "";
      const supabaseAnonKey = Deno.env.get("SUPABASE_ANON_KEY") || "";
      if (!supabaseUrl || !supabaseAnonKey) {
        return new Response(
          JSON.stringify({ error: "Supabase auth environment missing" }),
          { status: 500, headers: { ...corsHeaders, "Content-Type": "application/json" } }
        );
      }

      const supabase = createClient(supabaseUrl, supabaseAnonKey, {
        global: { headers: { Authorization: `Bearer ${jwt}` } },
      });
      const { data: userData, error: userErr } = await supabase.auth.getUser(jwt);
      if (userErr || !userData?.user?.id) {
        return new Response(
          JSON.stringify({ error: "Invalid or expired session. Please sign in again." }),
          { status: 401, headers: { ...corsHeaders, "Content-Type": "application/json" } }
        );
      }

      // A publisher token is a capability to broadcast to the whole Agora channel.
      // Never trust a client-supplied channel or role: derive the stream from its
      // canonical channel name and verify the authenticated owner on the server.
      // Together guest publishing is intentionally denied until invitations are
      // represented by a server-verified participant grant (Realtime broadcasts
      // alone are client-forgeable and must not authorize media publishing).
      const channelMatch = /^bl_live_([a-zA-Z0-9_-]{1,52})$/.exec(channelName);
      if (!channelMatch) {
        return new Response(
          JSON.stringify({ error: "Publisher tokens are only available for a valid BanterLore live stream." }),
          { status: 403, headers: { ...corsHeaders, "Content-Type": "application/json" } }
        );
      }

      const streamId = channelMatch[1];
      const { data: stream, error: streamError } = await supabase
        .from("streams")
        .select("id,user_id,is_live")
        .eq("id", streamId)
        .maybeSingle();

      if (streamError) {
        console.error("[agora-token] stream ownership lookup failed:", streamError.message);
        return new Response(
          JSON.stringify({ error: "Could not verify livestream ownership." }),
          { status: 500, headers: { ...corsHeaders, "Content-Type": "application/json" } }
        );
      }

      if (!stream || stream.is_live !== true) {
        return new Response(
          JSON.stringify({ error: "Livestream is not active." }),
          { status: 404, headers: { ...corsHeaders, "Content-Type": "application/json" } }
        );
      }

      let ownsStream = String(stream.user_id) === userData.user.id;
      if (!ownsStream) {
        const { data: profile, error: profileError } = await supabase
          .from("profiles")
          .select("id")
          .eq("user_id", userData.user.id)
          .maybeSingle();
        if (profileError) {
          console.error("[agora-token] profile ownership lookup failed:", profileError.message);
          return new Response(
            JSON.stringify({ error: "Could not verify livestream ownership." }),
            { status: 500, headers: { ...corsHeaders, "Content-Type": "application/json" } }
          );
        }
        ownsStream = Boolean(profile?.id && String(stream.user_id) === String(profile.id));
      }

      if (!ownsStream) {
        return new Response(
          JSON.stringify({ error: "Only the livestream owner can receive a publisher token." }),
          { status: 403, headers: { ...corsHeaders, "Content-Type": "application/json" } }
        );
      }
    }

    const nowSec = Math.floor(Date.now() / 1000);
    const expireAt = nowSec + TOKEN_TTL_SECONDS;
    const rtcRole = isPublisher ? RtcRole.PUBLISHER : RtcRole.SUBSCRIBER;

    const token = RtcTokenBuilder.buildTokenWithUid(
      appId,
      appCertificate,
      channelName,
      uidNum,
      rtcRole,
      expireAt,
      expireAt
    );

    return new Response(
      JSON.stringify({
        token,
        appId,
        channelName,
        uid: uidNum,
        role: isPublisher ? "publisher" : "subscriber",
        expiresAt: expireAt,
      }),
      { status: 200, headers: { ...corsHeaders, "Content-Type": "application/json" } }
    );
  } catch (err) {
    console.error("[agora-token] Error:", err);
    return new Response(
      JSON.stringify({ error: "Failed to generate livestream token" }),
      { status: 500, headers: { ...corsHeaders, "Content-Type": "application/json" } }
    );
  }
});
