// POST { song_id } -> { kind:'preview'|'full', url, expires_in,
//   preview_seconds, requires_unlock, unlock_cost_coins }
// Locked tracks only ever get a short-lived signed URL to the separate
// <=60s preview rendition. Unlocked/owner/free tracks get the full track.
// Auth: caller's JWT is forwarded to music_playback_authorization; the
// service role is used only to read asset paths + sign, after that check.
import { createClient } from "jsr:@supabase/supabase-js@2";
import { decidePlayback } from "./playback.ts";

const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
};
const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), {
    status, headers: { ...cors, "Content-Type": "application/json",
                       "Cache-Control": "no-store" },
  });

Deno.serve(async (req) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: cors });
  if (req.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  const url = Deno.env.get("SUPABASE_URL");
  const anon = Deno.env.get("SUPABASE_ANON_KEY");
  const service = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  if (!url || !anon || !service) return json({ error: "server_not_configured" }, 503);

  let songId = "";
  try { songId = String((await req.json())?.song_id ?? ""); } catch { /* below */ }
  if (!/^[0-9a-f-]{36}$/i.test(songId)) return json({ error: "invalid_song_id" }, 400);

  const authHeader = req.headers.get("Authorization") ?? "";
  const asCaller = createClient(url, anon, {
    global: { headers: { Authorization: authHeader } },
  });
  const { data: auth, error: authErr } = await asCaller
    .rpc("music_playback_authorization", { p_song_id: songId });
  if (authErr) return json({ error: "authorization_failed" }, 502);

  const admin = createClient(url, service);
  const { data: track } = await admin.from("posted_songs")
    .select("preview_bucket,preview_storage_path,preview_duration_seconds,full_bucket,full_storage_path,full_audio_url")
    .eq("id", songId).maybeSingle();

  const decision = decidePlayback(auth, track);
  if (!decision.ok) {
    return json({ error: decision.error,
                  requires_unlock: decision.requiresUnlock ?? null,
                  unlock_cost_coins: decision.unlockCostCoins ?? null },
                decision.status);
  }
  const { data: signed, error: signErr } = await admin.storage
    .from(decision.bucket)
    .createSignedUrl(decision.path, decision.ttlSeconds, { download: false });
  if (signErr || !signed?.signedUrl) return json({ error: "signing_failed" }, 502);
  return json({
    kind: decision.kind, url: signed.signedUrl,
    expires_in: decision.ttlSeconds,
    preview_seconds: decision.previewSeconds,
    requires_unlock: decision.requiresUnlock,
    unlock_cost_coins: decision.unlockCostCoins,
  });
});
