// POST { submission_id } — admin-only external distribution send.
// FAIL CLOSED: config disabled (default), no provider, no adapter secret,
// unapproved submission, or no implemented adapter all return an error
// and send nothing. Approval in BanterLore never implies external release.
import { createClient } from "jsr:@supabase/supabase-js@2";
import { decideAggregator } from "./aggregator.ts";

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

  let submissionId = "";
  try { submissionId = String((await req.json())?.submission_id ?? ""); } catch { /* below */ }
  if (!/^[0-9a-f-]{36}$/i.test(submissionId)) {
    return json({ error: "invalid_submission_id" }, 400);
  }
  const asCaller = createClient(url, anon, {
    global: { headers: { Authorization: req.headers.get("Authorization") ?? "" } },
  });
  // Super-admin gate reuses the existing queue RPC (raises for non-admins).
  const { error: adminErr } = await asCaller
    .rpc("admin_list_music_distribution_queue");
  if (adminErr) return json({ error: "admin_required" }, 403);

  const admin = createClient(url, service);
  const [{ data: config }, { data: sub }] = await Promise.all([
    admin.from("music_aggregator_config").select("enabled,provider").eq("id", 1).maybeSingle(),
    admin.from("music_distribution_submissions").select("status,aggregator_status")
      .eq("id", submissionId).maybeSingle(),
  ]);
  if (!sub) return json({ error: "submission_not_found" }, 404);
  const decision = decideAggregator(
    config, Boolean(Deno.env.get("MUSIC_AGGREGATOR_API_KEY")), sub.status);
  if (!decision.ok) return json({ error: decision.error, sent: false }, decision.status);
  // A provider adapter must be implemented + reviewed before this point
  // can send. Until then: explicit failure, aggregator_status untouched.
  return json({ error: "aggregator_adapter_not_implemented",
                provider: decision.provider, sent: false }, 501);
});
