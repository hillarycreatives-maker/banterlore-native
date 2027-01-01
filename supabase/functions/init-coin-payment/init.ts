export function validateAmountKes(v: unknown): number {
  const n = typeof v === "number" ? v : Number(v);
  if (!Number.isFinite(n) || n < 5 || n > 100000) throw new Error("Invalid amount");
  return Math.round(n * 100) / 100;
}
export function buildInitBody(email: string, userId: string, amountKes: number, callbackUrl: string) {
  return {
    email,
    amount: Math.round(amountKes * 100), // KES minor units
    currency: "KES",
    callback_url: callbackUrl,
    metadata: { user_id: userId, type: "coin_purchase" },
  };
}
