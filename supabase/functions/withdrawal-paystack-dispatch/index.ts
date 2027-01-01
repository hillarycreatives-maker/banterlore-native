// withdrawal-paystack-dispatch (prepared, NOT deployed, default OFF).
// Manual dispatch is the launch path: Hillary credits the phone herself
// (e.g. M-Pesa) and calls admin_withdrawal_confirm_sent with the code.
// This function exists so Paystack KE auto-transfer can be switched on
// later WITHOUT faking it now. It refuses (501) unless ALL of:
//   WITHDRAWAL_PAYSTACK_AUTO_ENABLED=true, PAYSTACK_SECRET_KEY set,
//   caller presents the service-role key, withdrawal is KE/KES and
//   status='processing' (admin accepted first).
// Even then it only creates the recipient + transfer and records the
// provider reference; completion stays with transfer.success webhook
// verification or admin confirm — never assumed from the POST response.
// Paystack facts (official KE docs, checked 2027-01-01): recipient
// type=mobile_money, bank_code=MPESA, account_number=phone, currency=KES;
// POST /transfer source=balance, amount in cents, unique reference
// (retry-safe); OTP may be required unless disabled in dashboard
// Preferences; fees KES 20 (<=1,500) / 40 (<=20,000) / 60 above, deducted
// from Paystack balance, so the balance must be funded first; account
// name resolution is NOT available in Kenya.

function json(status: number, body: Record<string, unknown>): Response {
  return new Response(JSON.stringify(body), {
    status, headers: { "Content-Type": "application/json" },
  });
}

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") return json(405, { error: "POST only" });
  const serviceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";
  if (!serviceKey || req.headers.get("authorization") !== `Bearer ${serviceKey}`) {
    return json(401, { error: "Service role required" });
  }
  const enabled = Deno.env.get("WITHDRAWAL_PAYSTACK_AUTO_ENABLED") === "true";
  const secret = Deno.env.get("PAYSTACK_SECRET_KEY") ?? "";
  if (!enabled || !secret) {
    return json(501, {
      error: "Paystack auto-dispatch is OFF; use manual credit + " +
        "admin_withdrawal_confirm_sent. No money moved.",
      manual_ready: true,
    });
  }
  const body = await req.json().catch(() => ({}));
  const withdrawalId = String(body.withdrawalId ?? "");
  if (!/^[0-9a-f-]{36}$/i.test(withdrawalId)) {
    return json(400, { error: "withdrawalId (uuid) required" });
  }
  // Fetch the accepted withdrawal via service RPC surface (admin_get is
  // super-admin JWT only, so read the row with service role PostgREST).
  const url = Deno.env.get("SUPABASE_URL")!;
  const res = await fetch(
    `${url}/rest/v1/withdrawal_requests?id=eq.${withdrawalId}` +
      `&select=id,status,country_code,currency_code,amount_local,` +
      `payout_phone,payout_phone_name,provider_reference`,
    { headers: { apikey: serviceKey, Authorization: `Bearer ${serviceKey}` } },
  );
  const rows = await res.json().catch(() => []);
  const w = Array.isArray(rows) ? rows[0] : null;
  if (!w) return json(404, { error: "Withdrawal not found" });
  if (w.provider_reference) {
    return json(200, { success: true, changed: false,
      provider_reference: w.provider_reference });
  }
  if (w.status !== "processing" || w.country_code !== "KE" ||
      w.currency_code !== "KES") {
    return json(409, { error: "Only admin-accepted KE/KES withdrawals " +
      "can auto-dispatch", status: w.status });
  }
  const reference = `bl_wd_${withdrawalId.replaceAll("-", "")}`;
  const paystack = async (path: string, payload: unknown) => {
    const r = await fetch(`https://api.paystack.co${path}`, {
      method: "POST",
      headers: { Authorization: `Bearer ${secret}`,
        "Content-Type": "application/json" },
      body: JSON.stringify(payload),
    });
    return { ok: r.ok, data: await r.json().catch(() => ({})) };
  };
  const recipient = await paystack("/transferrecipient", {
    type: "mobile_money", name: w.payout_phone_name,
    account_number: w.payout_phone, bank_code: "MPESA", currency: "KES",
  });
  const recipientCode = recipient.data?.data?.recipient_code;
  if (!recipient.ok || !recipientCode) {
    return json(502, { error: "Paystack recipient creation failed",
      detail: recipient.data?.message ?? null });
  }
  const transfer = await paystack("/transfer", {
    source: "balance", amount: Math.round(Number(w.amount_local) * 100),
    currency: "KES", reference, recipient: recipientCode,
    reason: "BanterLore withdrawal",
  });
  const t = transfer.data?.data;
  if (!transfer.ok || !t) {
    return json(502, { error: "Paystack transfer failed; hold retained",
      detail: transfer.data?.message ?? null });
  }
  // Record reference; status stays 'processing' until webhook/admin confirm.
  await fetch(`${url}/rest/v1/withdrawal_requests?id=eq.${withdrawalId}`, {
    method: "PATCH",
    headers: { apikey: serviceKey, Authorization: `Bearer ${serviceKey}`,
      "Content-Type": "application/json", Prefer: "return=minimal" },
    body: JSON.stringify({ provider_reference: reference,
      dispatch_state: "submitted" }),
  });
  return json(200, { success: true, changed: true, reference,
    transfer_code: t.transfer_code ?? null,
    paystack_status: t.status ?? null,
    next_step: t.status === "otp"
      ? "Finalize with OTP from Paystack dashboard, then await webhook"
      : "Await transfer.success webhook or admin confirm; do not debit yet" });
});
