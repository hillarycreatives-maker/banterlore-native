// Pure rules for server-initialized coin checkout.
//
// The selected amount is the BASE amount (e.g. KES 10 = 20 coins at
// coin_to_ksh 0.5). Paystack may charge gross = base + customer-borne
// fee on the hosted page (KES 10 -> KES 11); that fee must never create
// coins. index.ts snapshots base_amount_kes + selected_coins in the DB
// (create_coin_payment_snapshot) before checkout opens, and
// verify-coin-payment credits exactly that snapshot.

export function validateAmountKes(v: unknown): number {
  const n = typeof v === "number" ? v : Number(v);
  if (!Number.isFinite(n) || n < 5 || n > 100000) throw new Error("Invalid amount");
  return Math.round(n * 100) / 100;
}

/** Server-generated Paystack reference, unique per checkout attempt. */
export function generateCoinReference(nowMs: number, randomPart: string): string {
  const clean = String(randomPart || "").toUpperCase().replace(/[^A-Z0-9]/g, "").slice(0, 8);
  if (!clean) throw new Error("Invalid reference");
  return `BL_COINS_${Math.trunc(nowMs)}_${clean}`;
}

export function buildInitBody(
  email: string,
  userId: string,
  amountKes: number,
  callbackUrl: string,
  reference: string,
  selectedCoins?: number,
) {
  return {
    email,
    // Base amount in KES minor units. Any Paystack fee is added by
    // Paystack on top of this at checkout; it is not part of the pack.
    amount: Math.round(amountKes * 100),
    currency: "KES",
    reference,
    callback_url: callbackUrl,
    metadata: {
      user_id: userId,
      type: "coin_purchase",
      base_amount_kes: amountKes,
      ...(selectedCoins !== undefined ? { selected_coins: selectedCoins } : {}),
    },
  };
}
