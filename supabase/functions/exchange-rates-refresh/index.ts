// exchange-rates-refresh — daily auto-refresh of bl_exchange_rates.
// Prepared 2027-01-01, NOT deployed. verify_jwt=false; gated by the
// x-cron-secret header matching the RATES_REFRESH_SECRET function secret
// (set at deploy time; same value in Vault for the pg_cron job — see
// 20270101152000_exchange_rates_cron_GUARDED.sql).
// Flow: fetch free provider (no API key) -> validate -> service-role RPC
// bl_apply_exchange_rate_refresh, which preserves admin adjustment_percent,
// rejects >25% jumps, and keeps old rates for missing currencies.
import { createClient } from "jsr:@supabase/supabase-js@2";
import { mergeRates, parseFrankfurter, parseOpenErApi, type ParsedRates } from "./rates.ts";

const json = (body: Record<string, unknown>, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store" },
  });

function timingSafeEqual(a: string, b: string): boolean {
  const ea = new TextEncoder().encode(a);
  const eb = new TextEncoder().encode(b);
  let diff = ea.length ^ eb.length;
  const len = Math.max(ea.length, eb.length);
  for (let i = 0; i < len; i++) {
    diff |= (ea[i % Math.max(ea.length, 1)] ?? 0) ^ (eb[i % Math.max(eb.length, 1)] ?? 0);
  }
  return diff === 0 && ea.length === eb.length;
}

async function fetchJson(url: string): Promise<unknown> {
  const res = await fetch(url, { signal: AbortSignal.timeout(15000) });
  if (!res.ok) throw new Error(`${url} -> ${res.status}`);
  return await res.json();
}

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") return json({ error: "Method not allowed" }, 405);
  const secret = Deno.env.get("RATES_REFRESH_SECRET") || "";
  const url = Deno.env.get("SUPABASE_URL") || "";
  const serviceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") || "";
  if (!secret || !url || !serviceKey) {
    return json({ error: "Rates refresh not configured" }, 500);
  }
  if (!timingSafeEqual(req.headers.get("x-cron-secret") || "", secret)) {
    return json({ error: "Forbidden" }, 403);
  }

  let primary: ParsedRates | null = null;
  let fallback: ParsedRates | null = null;
  const errors: string[] = [];
  try {
    primary = parseOpenErApi(await fetchJson("https://open.er-api.com/v6/latest/USD"));
  } catch (e) {
    errors.push(`open.er-api: ${e instanceof Error ? e.message : String(e)}`);
  }
  if (!primary || Object.keys(primary.rates).length < 100) {
    try {
      fallback = parseFrankfurter(
        await fetchJson("https://api.frankfurter.app/latest?from=USD"),
      );
    } catch (e) {
      errors.push(`frankfurter: ${e instanceof Error ? e.message : String(e)}`);
    }
  }
  const merged = primary ? mergeRates(primary, fallback) : fallback;
  if (!merged) {
    // Fail closed: keep existing rates, surface the outage.
    return json({ error: "All rate providers failed", details: errors }, 502);
  }

  const client = createClient(url, serviceKey, {
    auth: { persistSession: false, autoRefreshToken: false },
  });
  const { data, error } = await client.rpc("bl_apply_exchange_rate_refresh", {
    p_rates: merged.rates,
    p_source: primary ? "open.er-api.com" : "frankfurter.app",
    p_source_updated_at: merged.sourceUpdatedAt,
  });
  if (error) return json({ error: error.message }, 500);
  return json({ success: true, result: data, provider_errors: errors });
});
