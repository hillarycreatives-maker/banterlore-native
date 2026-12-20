import { serve } from "https://deno.land/std@0.177.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.38.4";

const PAYSTACK_SECRET_KEY = Deno.env.get("PAYSTACK_SECRET_KEY") || "";
const SUPABASE_URL = Deno.env.get("SUPABASE_URL") || "";
const SUPABASE_SERVICE_ROLE_KEY = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") || "";

const supabaseAdmin = createClient(SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY);

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type, x-paystack-signature",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

// Approximate 2 KES subunit minimums across Paystack-supported currencies
const MIN_SUBUNIT_BY_CURRENCY: Record<string, number> = {
  KES: 200,   // KSh 2.00 = 200 cents
  NGN: 2000,  // ~₦20-26 = 2000+ kobo
  GHS: 20,    // ~0.20-0.24 GHS = 20+ pesewas
  ZAR: 20,    // ~0.20-0.28 ZAR = 20+ cents
  USD: 2,     // $0.02+
};

async function verifyPaystackSignature(bodyText: string, signature: string | null): Promise<boolean> {
  if (!signature || !PAYSTACK_SECRET_KEY) return false;
  try {
    const encoder = new TextEncoder();
    const keyData = encoder.encode(PAYSTACK_SECRET_KEY);
    const key = await crypto.subtle.importKey(
      "raw",
      keyData,
      { name: "HMAC", hash: "SHA-512" },
      false,
      ["sign"]
    );
    const signatureBuffer = await crypto.subtle.sign("HMAC", key, encoder.encode(bodyText));
    const hexHash = Array.from(new Uint8Array(signatureBuffer))
      .map((b) => b.toString(16).padStart(2, "0"))
      .join("");
    return hexHash === signature;
  } catch (err) {
    console.error("Signature verification error:", err);
    return false;
  }
}

async function finalizeVerifiedIdentity(
  userId: string,
  txData: any,
  explicitFullName?: string
) {
  const amountInSubunit = Number(txData?.amount || 0);
  const currency = String(txData?.currency || "KES").toUpperCase();
  const minSubunit = MIN_SUBUNIT_BY_CURRENCY[currency] ?? 2;
  if (amountInSubunit < minSubunit) {
    throw new Error(`Payment amount (${amountInSubunit} ${currency}) is below the required KSh 2 identity verification fee.`);
  }

  const customer = txData?.customer || {};
  const metadata = txData?.metadata || {};
  const firstName = (customer.first_name || "").trim();
  const lastName = (customer.last_name || "").trim();
  let legalName = `${firstName} ${lastName}`.trim();

  if (!legalName) {
    const auth = txData?.authorization || {};
    legalName = (
      auth.account_name ||
      auth.sender_name ||
      explicitFullName ||
      metadata.legal_name ||
      customer.email ||
      "Verified Creator"
    ).trim();
  }

  const paystackRef = String(txData?.reference || `ps_${Date.now()}`);
  const customerCode = customer.customer_code || null;

  const { data: rpcResult, error: rpcError } = await supabaseAdmin.rpc("apply_verified_identity", {
    p_user_id: userId,
    p_legal_name: legalName,
    p_paystack_reference: paystackRef,
    p_customer_code: customerCode,
    p_raw_payload: txData,
    p_amount: Number((amountInSubunit / 100).toFixed(2)),
    p_currency: currency,
  });

  if (rpcError) {
    throw new Error(rpcError.message);
  }
  if (rpcResult && rpcResult.success === false) {
    throw new Error(String(rpcResult.error || "Identity verification rejected"));
  }

  return {
    success: true,
    user_id: userId,
    verified_name: rpcResult?.display_name || legalName,
    verified_legal_name: rpcResult?.verified_legal_name || legalName,
    is_verified: true,
    coins_awarded: Number(rpcResult?.coins_awarded ?? 0),
    balance: rpcResult?.balance ?? null,
    currency,
    amount: amountInSubunit,
  };
}

serve(async (req: Request) => {
  if (req.method === "OPTIONS") {
    return new Response("ok", { headers: corsHeaders });
  }

  if (req.method !== "POST") {
    return new Response(JSON.stringify({ error: "Method not allowed" }), {
      status: 405,
      headers: { ...corsHeaders, "Content-Type": "application/json" },
    });
  }

  try {
    const signature = req.headers.get("x-paystack-signature");
    const rawBody = await req.text();
    const payload = JSON.parse(rawBody);

    // Mode A: Client-initiated reference verification right after PaystackPop checkout closes cleanly
    if (payload?.action === "verify_reference" && payload?.reference && payload?.user_id) {
      const authHeader = req.headers.get("Authorization") || "";
      const token = authHeader.replace(/^Bearer\s+/i, "").trim();
      if (!token) {
        return new Response(JSON.stringify({ error: "Authentication required" }), {
          status: 401,
          headers: { ...corsHeaders, "Content-Type": "application/json" },
        });
      }
      const { data: authData, error: authErr } = await supabaseAdmin.auth.getUser(token);
      if (authErr || !authData?.user || authData.user.id !== String(payload.user_id)) {
        return new Response(JSON.stringify({ error: "Caller does not match target user" }), {
          status: 403,
          headers: { ...corsHeaders, "Content-Type": "application/json" },
        });
      }

      const ref = encodeURIComponent(String(payload.reference).trim());
      if (!PAYSTACK_SECRET_KEY) {
        return new Response(JSON.stringify({ error: "Paystack secret not configured" }), {
          status: 500,
          headers: { ...corsHeaders, "Content-Type": "application/json" },
        });
      }
      const verifyResp = await fetch(`https://api.paystack.co/transaction/verify/${ref}`, {
        headers: { Authorization: `Bearer ${PAYSTACK_SECRET_KEY}` },
      });
      const verifyJson = await verifyResp.json();
      if (!verifyResp.ok || !verifyJson?.status || verifyJson?.data?.status !== "success") {
        return new Response(JSON.stringify({ error: "Payment not verified as successful" }), {
          status: 400,
          headers: { ...corsHeaders, "Content-Type": "application/json" },
        });
      }

      const result = await finalizeVerifiedIdentity(
        String(payload.user_id),
        verifyJson.data,
        typeof payload.full_name === "string" ? payload.full_name : undefined
      );
      return new Response(JSON.stringify(result), {
        status: 200,
        headers: { ...corsHeaders, "Content-Type": "application/json" },
      });
    }

    // Mode B: Standard Paystack Server Webhook (HMAC-SHA512 verified)
    const isValid = await verifyPaystackSignature(rawBody, signature);
    if (!isValid) {
      console.warn("Invalid Paystack webhook signature rejected");
      return new Response(JSON.stringify({ error: "Invalid signature" }), {
        status: 401,
        headers: { ...corsHeaders, "Content-Type": "application/json" },
      });
    }

    const event = payload.event;
    const data = payload.data;

    if (event !== "charge.success") {
      return new Response(JSON.stringify({ received: true, ignored: event }), {
        status: 200,
        headers: { ...corsHeaders, "Content-Type": "application/json" },
      });
    }

    const metadata = data?.metadata || {};
    const userId = metadata.user_id || metadata.userId;
    const transactionType = metadata.type;

    if (
      (transactionType !== "badge_verification" && transactionType !== "verification_badge") ||
      !userId
    ) {
      return new Response(JSON.stringify({ received: true, notice: "Non-badge transaction" }), {
        status: 200,
        headers: { ...corsHeaders, "Content-Type": "application/json" },
      });
    }

    const result = await finalizeVerifiedIdentity(String(userId), data);
    return new Response(JSON.stringify(result), {
      status: 200,
      headers: { ...corsHeaders, "Content-Type": "application/json" },
    });
  } catch (err: any) {
    console.error("Paystack webhook error:", err);
    return new Response(JSON.stringify({ error: err.message || "Internal server error" }), {
      status: 500,
      headers: { ...corsHeaders, "Content-Type": "application/json" },
    });
  }
});
