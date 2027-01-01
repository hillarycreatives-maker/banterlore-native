import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";

// Public, cacheable display snapshot. Admin changes to coin value / rates /
// catalog propagate via config version without an app release.
const origins = new Set(["https://banterlore.app", "https://www.banterlore.app",
  "https://appassets.androidplatform.net", "http://localhost:5173", "http://localhost:8080"]);
const cors = (req: Request) => {
  const o = req.headers.get("origin") || "";
  return { "Access-Control-Allow-Origin": origins.has(o) ? o : "https://banterlore.app",
    "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
    "Access-Control-Allow-Methods": "GET, POST, OPTIONS", "Vary": "Origin",
    "Content-Type": "application/json", "Cache-Control": "public, max-age=300" };
};

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: cors(req) });
  if (req.method !== "GET" && req.method !== "POST")
    return new Response(JSON.stringify({ error: "Method not allowed" }),
      { status: 405, headers: { ...cors(req), "Cache-Control": "no-store" } });
  const url = Deno.env.get("SUPABASE_URL") || "", anon = Deno.env.get("SUPABASE_ANON_KEY") || "";
  if (!url || !anon) return new Response(JSON.stringify({ error: "Server configuration missing" }),
    { status: 500, headers: { ...cors(req), "Cache-Control": "no-store" } });
  let country = new URL(req.url).searchParams.get("country_code");
  if (req.method === "POST") {
    try { const body = await req.json(); country = body.country_code ?? country; } catch { /* keep query */ }
  }
  if (country !== null && country !== undefined && String(country).trim() !== ""
      && !/^[A-Za-z]{2}$/.test(String(country).trim()))
    return new Response(JSON.stringify({ error: "country_code must be a 2-letter code" }),
      { status: 400, headers: { ...cors(req), "Cache-Control": "no-store" } });
  const client = createClient(url, anon, { auth: { persistSession: false, autoRefreshToken: false } });
  const { data, error } = await client.rpc("get_currency_display_config",
    { p_country_code: country ? String(country).toUpperCase() : null });
  if (error) return new Response(JSON.stringify({ error: error.message }),
    { status: 502, headers: { ...cors(req), "Cache-Control": "no-store" } });
  return new Response(JSON.stringify({ success: true, data }), { headers: cors(req) });
});
