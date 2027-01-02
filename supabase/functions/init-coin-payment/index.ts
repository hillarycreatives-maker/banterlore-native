// Server-initialized Paystack checkout for coin purchases.
// Replaces client-side PaystackPop inline iframe (unresponsive taps inside
// Android WebView) with hosted checkout opened via AndroidBridge
// openExternalBrowser, the same pattern badge checkout already uses.
//
// Fee fix (2027-01-02): the selected amount is the BASE amount. Before
// checkout opens we snapshot base_amount_kes + selected_coins in
// payment_transactions (create_coin_payment_snapshot) under a
// server-generated reference. Paystack may charge gross = base + fee
// (KES 10 selected -> KES 11 charged); verify-coin-payment credits the
// snapshot only, so the fee never creates coins.
import { createClient } from "jsr:@supabase/supabase-js@2";
import { buildInitBody, generateCoinReference, validateAmountKes } from "./init.ts";

const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
};
const json = (b: unknown, s = 200) =>
  new Response(JSON.stringify(b), { status: s, headers: { ...cors, "Content-Type": "application/json" } });

function randomPart(): string {
  const bytes = new Uint8Array(6);
  crypto.getRandomValues(bytes);
  return Array.from(bytes, (b) => "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"[b % 36]).join("");
}

Deno.serve(async (req) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: cors });
  const secret = Deno.env.get("PAYSTACK_SECRET_KEY") || "";
  const url = Deno.env.get("SUPABASE_URL") || "";
  const anon = Deno.env.get("SUPABASE_ANON_KEY") || "";
  const serviceRole = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") || "";
  if (!secret || !url || !anon || !serviceRole) {
    return json({ success: false, error: "Payments not configured" }, 500);
  }
  const auth = req.headers.get("Authorization") || "";
  const supabase = createClient(url, anon, { global: { headers: { Authorization: auth } } });
  const { data: { user }, error } = await supabase.auth.getUser();
  if (error || !user?.email) return json({ success: false, error: "Sign in required" }, 401);
  let amountKes: number;
  try {
    const body = await req.json();
    amountKes = validateAmountKes(body?.amount_kes);
  } catch {
    return json({ success: false, error: "Invalid amount" }, 400);
  }

  // Snapshot first: if this fails, no checkout opens and nothing can be
  // charged without a selected-coins snapshot to credit against.
  const reference = generateCoinReference(Date.now(), randomPart());
  const admin = createClient(url, serviceRole);
  const { data: snapshot, error: snapshotErr } = await admin.rpc(
    "create_coin_payment_snapshot",
    {
      p_user_id: user.id,
      p_paystack_reference: reference,
      p_base_amount_kes: amountKes,
    },
  );
  if (snapshotErr || !snapshot?.success) {
    return json(
      { success: false, error: snapshotErr?.message || "Could not start checkout" },
      snapshotErr?.code === "22023" ? 400 : 500,
    );
  }
  const selectedCoins = Number(snapshot.selected_coins ?? snapshot.coins ?? 0);

  const callback = Deno.env.get("COIN_PAYMENT_CALLBACK_URL") || "https://banterlore.app/wallet/callback";
  const res = await fetch("https://api.paystack.co/transaction/initialize", {
    method: "POST",
    headers: { Authorization: `Bearer ${secret}`, "Content-Type": "application/json" },
    body: JSON.stringify(
      buildInitBody(user.email, user.id, amountKes, callback, reference, selectedCoins),
    ),
  });
  const data = await res.json().catch(() => null);
  if (!res.ok || !data?.status || !data?.data?.authorization_url) {
    return json({ success: false, error: data?.message || "Could not start checkout" }, 502);
  }
  if (data.data.reference && String(data.data.reference) !== reference) {
    // Never hand out a checkout whose reference has no snapshot.
    return json({ success: false, error: "Could not start checkout" }, 502);
  }
  return json({
    success: true,
    authorization_url: data.data.authorization_url,
    reference,
    base_amount_kes: amountKes,
    selected_coins: selectedCoins,
    coins: selectedCoins,
  });
});
