import { serve } from "https://deno.land/std@0.177.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.38.4";
import {
  CoinPaymentError,
  validateVerifiedCoinPayment,
} from "./coin_payment.ts";

// Stop 1 (money foundation): server-authoritative coin crediting.
// - Caller must be authenticated; Paystack must confirm success.
// - Charged currency allowlist is KES/USD; checkout creation remains KES-only
//   until a USD domiciliary account is confirmed by Paystack.
// - metadata.user_id is required and must equal the caller, and
//   metadata.type must be "coin_purchase".
// - Body/metadata amount_ksh, coins and rates are ignored entirely.
// - Fee fix (2027-01-02): coins snapshot the selected pack/base amount
//   at checkout initiation (init-coin-payment). Paystack's verified
//   amount is GROSS (base + any customer-borne fee: selected KES 10 ->
//   charged KES 11) and must never create coins. We pass gross,
//   requested_amount (base) and fees to credit_verified_coin_payment_v3,
//   which credits the snapshot selected_coins, or for legacy
//   no-snapshot checkouts derives coins from requested_amount. It is
//   idempotent per Paystack reference.
// Deployment order: apply the base-snapshot migration BEFORE deploying
// this function, then deploy init-coin-payment.

const PAYSTACK_SECRET_KEY = Deno.env.get("PAYSTACK_SECRET_KEY") || "";
const SUPABASE_URL = Deno.env.get("SUPABASE_URL") || "";
const SUPABASE_SERVICE_ROLE_KEY = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") || "";

const supabaseAdmin = createClient(SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY);

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { ...corsHeaders, "Content-Type": "application/json" },
  });
}

serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: corsHeaders });
  if (req.method !== "POST") return json({ error: "Method not allowed" }, 405);

  try {
    if (!PAYSTACK_SECRET_KEY) {
      return json({ error: "Payment verification is not configured." }, 500);
    }

    const authHeader = req.headers.get("Authorization") || "";
    const token = authHeader.replace(/^Bearer\s+/i, "").trim();
    if (!token) return json({ error: "Authentication required" }, 401);

    const { data: authData, error: authErr } = await supabaseAdmin.auth.getUser(token);
    if (authErr || !authData?.user) return json({ error: "Invalid session" }, 401);
    const callerId = authData.user.id;

    const body = await req.json().catch(() => null);
    const reference = String(body?.reference || "").trim();
    if (!reference) return json({ error: "Missing Paystack reference" }, 400);
    // A body user_id may only restate the caller; it never selects the
    // account to credit. amount_ksh/coins in the body are ignored.
    if (body?.user_id && String(body.user_id).trim() !== callerId) {
      return json({ error: "Caller does not match target user" }, 403);
    }

    const verifyResp = await fetch(
      `https://api.paystack.co/transaction/verify/${encodeURIComponent(reference)}`,
      { headers: { Authorization: `Bearer ${PAYSTACK_SECRET_KEY}` } },
    );
    const verifyJson = await verifyResp.json().catch(() => null);
    if (!verifyResp.ok || !verifyJson?.status) {
      return json({ error: "Paystack did not confirm this payment as successful." }, 400);
    }

    const payment = validateVerifiedCoinPayment(verifyJson.data, reference, callerId);

    const { data: rpcRes, error: rpcErr } = await supabaseAdmin.rpc(
      "credit_verified_coin_payment_v3",
      {
        p_user_id: callerId,
        p_paystack_reference: payment.reference,
        p_charged_currency: payment.currency,
        p_gross_amount_minor: payment.amountMinor,
        p_requested_amount_minor: payment.requestedAmountMinor,
        p_fees_minor: payment.feesMinor,
      },
    );

    if (rpcErr) {
      const status = rpcErr.code === "23505"
        ? 409
        : rpcErr.code === "42501"
        ? 403
        : rpcErr.code === "22023"
        ? 400
        : 500;
      return json({ error: rpcErr.message || "Could not credit wallet." }, status);
    }

    return json({
      success: true,
      coins: Number(rpcRes?.coins ?? 0),
      balance: Number(rpcRes?.balance ?? 0),
      deduplicated: Boolean(rpcRes?.deduplicated),
      reference: payment.reference,
      charged_currency: payment.currency,
      charged_amount_minor: payment.amountMinor,
      gross_amount_minor: payment.amountMinor,
      requested_amount_minor: rpcRes?.requested_amount_minor ?? payment.requestedAmountMinor,
      fee_amount_minor: rpcRes?.fee_amount_minor ?? null,
      selected_coins: rpcRes?.selected_coins ?? null,
      base_amount_kes: Number(rpcRes?.base_amount_kes ?? 0),
    });
  } catch (err) {
    if (err instanceof CoinPaymentError) {
      return json({ error: err.message }, err.status);
    }
    return json({ error: "Internal server error" }, 500);
  }
});
