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
