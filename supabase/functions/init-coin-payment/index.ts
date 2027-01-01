// Server-initialized Paystack checkout for coin purchases.
// Replaces client-side PaystackPop inline iframe (unresponsive taps inside
// Android WebView) with hosted checkout opened via AndroidBridge
// openExternalBrowser, the same pattern badge checkout already uses.
import { createClient } from "jsr:@supabase/supabase-js@2";
import { buildInitBody, validateAmountKes } from "./init.ts";

const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
};
const json = (b: unknown, s = 200) =>
  new Response(JSON.stringify(b), { status: s, headers: { ...cors, "Content-Type": "application/json" } });

Deno.serve(async (req) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: cors });
  const secret = Deno.env.get("PAYSTACK_SECRET_KEY") || "";
  const url = Deno.env.get("SUPABASE_URL") || "";
  const anon = Deno.env.get("SUPABASE_ANON_KEY") || "";
  if (!secret || !url || !anon) return json({ success: false, error: "Payments not configured" }, 500);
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
  const callback = Deno.env.get("COIN_PAYMENT_CALLBACK_URL") || "https://banterlore.app/wallet/callback";
  const res = await fetch("https://api.paystack.co/transaction/initialize", {
    method: "POST",
    headers: { Authorization: `Bearer ${secret}`, "Content-Type": "application/json" },
    body: JSON.stringify(buildInitBody(user.email, user.id, amountKes, callback)),
  });
  const data = await res.json().catch(() => null);
  if (!res.ok || !data?.status || !data?.data?.authorization_url) {
    return json({ success: false, error: data?.message || "Could not start checkout" }, 502);
  }
  return json({
    success: true,
    authorization_url: data.data.authorization_url,
    reference: data.data.reference,
  });
});
