import { serve } from "https://deno.land/std@0.177.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.38.4";

// Paystack Secret Key & Supabase service credentials from environment
const PAYSTACK_SECRET_KEY = Deno.env.get("PAYSTACK_SECRET_KEY") || "";
const SUPABASE_URL = Deno.env.get("SUPABASE_URL") || "";
const SUPABASE_SERVICE_ROLE_KEY = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") || "";

const supabaseAdmin = createClient(SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY);

/**
 * Computes HMAC-SHA512 hex string to securely verify Paystack webhook signature
 */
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

serve(async (req: Request) => {
  if (req.method !== "POST") {
    return new Response(JSON.stringify({ error: "Method not allowed" }), {
      status: 405,
      headers: { "Content-Type": "application/json" },
    });
  }

  try {
    const signature = req.headers.get("x-paystack-signature");
    const rawBody = await req.text();

    // 1. Verify webhook signature authenticity
    const isValid = await verifyPaystackSignature(rawBody, signature);
    if (!isValid) {
      console.warn("Invalid Paystack webhook signature rejected");
      return new Response(JSON.stringify({ error: "Invalid signature" }), {
        status: 401,
        headers: { "Content-Type": "application/json" },
      });
    }

    const payload = JSON.parse(rawBody);
    const event = payload.event;
    const data = payload.data;

    // 2. We only process successful charges
    if (event !== "charge.success") {
      return new Response(JSON.stringify({ received: true, ignored: event }), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      });
    }

    // 3. Check metadata to ensure this is badge verification
    const metadata = data.metadata || {};
    const userId = metadata.user_id;
    const transactionType = metadata.type;

    if (transactionType !== "badge_verification" || !userId) {
      return new Response(JSON.stringify({ received: true, notice: "Non-badge transaction" }), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      });
    }

    // 4. Verify amount was exactly KSH 1 (100 in subunit)
    const amountInSubunit = data.amount; // 100
    const currency = data.currency; // "KES"
    if (amountInSubunit !== 100 || (currency && currency !== "KES")) {
      console.warn("Transaction amount mismatch:", amountInSubunit, currency);
    }

    // 5. Extract customer's verified legal name from Paystack customer object
    const customer = data.customer || {};
    const firstName = (customer.first_name || "").trim();
    const lastName = (customer.last_name || "").trim();
    let legalName = `${firstName} ${lastName}`.trim();

    // Fallback: If customer object missing first/last name, check authorization cardholder/account name
    if (!legalName) {
      const auth = data.authorization || {};
      legalName = (auth.account_name || auth.sender_name || customer.email || "Verified Creator").trim();
    }

    const paystackRef = data.reference;
    const customerCode = customer.customer_code || null;

    console.log(`Processing verified identity for user ${userId}: ${legalName} (Ref: ${paystackRef})`);

    // 6. Call Supabase RPC function to apply verified legal name and badge
    const { data: rpcResult, error: rpcError } = await supabaseAdmin.rpc("apply_verified_identity", {
      p_user_id: userId,
      p_legal_name: legalName,
      p_paystack_reference: paystackRef,
      p_customer_code: customerCode,
      p_raw_payload: data,
    });

    if (rpcError) {
      console.error("Failed to execute apply_verified_identity RPC:", rpcError);
      return new Response(JSON.stringify({ error: rpcError.message }), {
        status: 500,
        headers: { "Content-Type": "application/json" },
      });
    }

    console.log("Successfully verified user identity:", rpcResult);

    return new Response(
      JSON.stringify({
        success: true,
        user_id: userId,
        verified_name: rpcResult?.display_name || legalName,
        is_verified: true,
      }),
      {
        status: 200,
        headers: { "Content-Type": "application/json" },
      }
    );
  } catch (err: any) {
    console.error("Paystack webhook error:", err);
    return new Response(JSON.stringify({ error: err.message || "Internal server error" }), {
      status: 500,
      headers: { "Content-Type": "application/json" },
    });
  }
});
