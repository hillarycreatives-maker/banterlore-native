import { serve } from "https://deno.land/std@0.177.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.38.4";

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
      return json({ error: "PAYSTACK_SECRET_KEY is not configured in Supabase Secrets." }, 500);
    }

    const authHeader = req.headers.get("Authorization") || "";
    const token = authHeader.replace(/^Bearer\s+/i, "").trim();
    if (!token) return json({ error: "Authentication required" }, 401);

    const { data: authData, error: authErr } = await supabaseAdmin.auth.getUser(token);
    if (authErr || !authData?.user) return json({ error: "Invalid session" }, 401);

    const body = await req.json();
    const reference = String(body?.reference || "").trim();
    const userId = String(body?.user_id || authData.user.id).trim();
    if (!reference) return json({ error: "Missing Paystack reference" }, 400);
    if (userId !== authData.user.id) return json({ error: "Caller does not match target user" }, 403);

    const verifyResp = await fetch(
      `https://api.paystack.co/transaction/verify/${encodeURIComponent(reference)}`,
      { headers: { Authorization: `Bearer ${PAYSTACK_SECRET_KEY}` } }
    );
    const verifyJson = await verifyResp.json();
    const tx = verifyJson?.data;

    if (!verifyResp.ok || !verifyJson?.status || tx?.status !== "success") {
      return json({ error: "Paystack did not confirm this payment as successful." }, 400);
    }

    const meta = tx?.metadata || {};
    if (meta.user_id && String(meta.user_id) !== userId) {
      return json({ error: "Transaction belongs to a different account." }, 403);
    }

    // Derive coins strictly from the verified paid amount (1 KES = 2 BanterLore Coins)
    const currency = String(tx?.currency || "KES").toUpperCase();
    const amountKsh = currency === "KES"
      ? Number(tx?.amount || 0) / 100
      : Number(meta.amount_ksh || body?.amount_ksh || 0);
    const coinsToCredit = Math.round(amountKsh * 2 * 100) / 100;

    if (!Number.isFinite(amountKsh) || amountKsh <= 0 || coinsToCredit <= 0) {
      return json({ error: "Invalid verified payment amount." }, 400);
    }

    const { data: rpcRes, error: rpcErr } = await supabaseAdmin.rpc("credit_verified_coins", {
      p_user_id: userId,
      p_coins: coinsToCredit,
      p_amount_ksh: amountKsh,
      p_paystack_reference: reference,
    });

    if (rpcErr) {
      return json({ error: rpcErr.message || "Could not credit wallet." }, 500);
    }

    return json({
      success: true,
      coins: Number(rpcRes?.coins ?? coinsToCredit),
      balance: Number(rpcRes?.balance ?? 0),
      deduplicated: Boolean(rpcRes?.deduplicated),
      reference,
    });
  } catch (err: any) {
    return json({ error: err?.message || "Internal server error" }, 500);
  }
});
