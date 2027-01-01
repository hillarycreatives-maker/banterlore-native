// payout-dispatch Edge Function (prepared, NOT deployed).
// The ONLY path that may hand an approved payout to a provider.
// Safety order, fail closed at every step:
//  1. Caller must present the service-role key (internal/admin tooling
//     only; never a user JWT). verify_jwt=false, own check like
//     verify-coin-payment / init-coin-payment.
//  2. Provider must be configured (PAYOUT_PROVIDER_URL/SECRET secrets);
//     until the provider contract + signed webhook are verified this
//     returns 501 and claims nothing, so no payout can get stuck claimed
//     or, worse, sent twice.
//  3. bl_claim_payout_dispatch (service-only RPC) re-checks the DB gate
//     (default OFF), admin approval, processing status, no existing
//     provider reference, verified payout account, idempotency.
//  4. Provider call + bl_record_payout_dispatch_result. Completion is
//     NEVER set here: 'completed' is signed-provider-webhook-only.
//
// TODO before enabling (Hillary/provider decision): implement the
// provider request in dispatchToProvider() against the confirmed
// contract, verify the webhook signature path end-to-end in sandbox,
// then admin_set_payout_dispatch_gate(true, provider, reason, true).
import { providerConfigured, validateDispatchRequest } from "./gate.ts";

function json(status: number, body: Record<string, unknown>): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

async function rpc(name: string, args: Record<string, unknown>) {
  const url = Deno.env.get("SUPABASE_URL");
  const key = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  const res = await fetch(`${url}/rest/v1/rpc/${name}`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      apikey: key ?? "",
      Authorization: `Bearer ${key ?? ""}`,
    },
    body: JSON.stringify(args),
  });
  const data = await res.json().catch(() => ({}));
  return { ok: res.ok, status: res.status, data };
}

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") return json(405, { error: "POST only" });
  const serviceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";
  const auth = req.headers.get("authorization") ?? "";
  if (!serviceKey || auth !== `Bearer ${serviceKey}`) {
    return json(401, { error: "Service role required" });
  }
  const body = await req.json().catch(() => ({}));
  const decision = validateDispatchRequest(body);
  if (!decision.ok) return json(decision.status, { error: decision.error });

  if (!providerConfigured({
    PAYOUT_PROVIDER_URL: Deno.env.get("PAYOUT_PROVIDER_URL"),
    PAYOUT_PROVIDER_SECRET: Deno.env.get("PAYOUT_PROVIDER_SECRET"),
  })) {
    return json(501, {
      error: "Payout provider not configured; dispatch gate remains closed, no money moved",
    });
  }

  const claim = await rpc("bl_claim_payout_dispatch", {
    p_withdrawal_id: decision.withdrawalId,
    p_idempotency_key: decision.idempotencyKey,
  });
  if (!claim.ok) {
    // Gate OFF / not approved / already claimed: surface verbatim, no retry.
    return json(claim.status === 401 || claim.status === 403 ? 403 : 409, {
      error: claim.data?.message ?? "Dispatch claim refused",
    });
  }
  if (claim.data?.changed === false) {
    return json(200, { success: true, changed: false, claim: claim.data });
  }

  // Provider contract not yet confirmed: refuse AFTER claim would strand
  // the payout in 'claimed', so this branch is unreachable while
  // providerConfigured() is false. Implementing dispatchToProvider is
  // the deliberate, reviewed step that turns this on.
  const record = await rpc("bl_record_payout_dispatch_result", {
    p_withdrawal_id: decision.withdrawalId,
    p_idempotency_key: decision.idempotencyKey,
    p_provider_reference: null,
    p_error: "Provider dispatch not implemented; gate must stay OFF",
  });
  return json(501, {
    error: "Provider dispatch not implemented; claim recorded as failed, hold retained",
    record: record.data,
  });
});
