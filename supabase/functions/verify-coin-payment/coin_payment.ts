// Pure validation/conversion rules for verified coin payments (Stop 1).
//
// Money rules (must stay in sync with the SQL in
// supabase/migrations/20261230233000_stop1_verified_coin_payment_snapshot.sql):
// - Charged currency allowlist: KES, USD. Checkout creation stays KES-only
//   until a USD domiciliary account is confirmed by Paystack; USD is only
//   accepted here so a verified USD charge can be credited correctly later.
// - Coins derive ONLY from Paystack's verified amount/currency, the active
//   server exchange rate, and platform_economy_settings.coin_to_ksh
//   (KES per 1 coin). Caller/metadata amount_ksh, coins and rates are ignored.
// - bl_exchange_rates.configured_rate is currency units per 1 USD
//   (base_currency='USD'), so USD -> KES multiplies by the KES configured_rate.
// - Rounding: base KES rounded to 2dp, coins rounded to 2dp (existing wallet
//   precision). A purchase that rounds to 0 coins is rejected.

export const SUPPORTED_CHARGE_CURRENCIES = ["KES", "USD"] as const;
export type ChargeCurrency = (typeof SUPPORTED_CHARGE_CURRENCIES)[number];

export interface VerifiedCoinPayment {
  reference: string;
  currency: ChargeCurrency;
  amountMinor: number;
}

export class CoinPaymentError extends Error {
  status: number;
  constructor(message: string, status = 400) {
    super(message);
    this.status = status;
  }
}

function asRecord(value: unknown): Record<string, unknown> | null {
  return value !== null && typeof value === "object" && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : null;
}

/**
 * Validate a Paystack verify-transaction payload for coin crediting.
 * `tx` is the `data` object from GET /transaction/verify/:reference.
 * Throws CoinPaymentError (fail closed) on any mismatch.
 */
export function validateVerifiedCoinPayment(
  tx: unknown,
  requestedReference: string,
  callerUserId: string,
): VerifiedCoinPayment {
  const data = asRecord(tx);
  if (!data || data.status !== "success") {
    throw new CoinPaymentError(
      "Paystack did not confirm this payment as successful.",
    );
  }

  const reference = String(data.reference || "").trim();
  if (!reference || reference !== requestedReference) {
    throw new CoinPaymentError("Paystack reference mismatch.");
  }

  // No default currency: a missing/unsupported currency fails closed.
  const currency = String(data.currency || "").trim().toUpperCase();
  if (!(SUPPORTED_CHARGE_CURRENCIES as readonly string[]).includes(currency)) {
    throw new CoinPaymentError(`Unsupported charge currency: ${currency || "(missing)"}`);
  }

  // Paystack amounts are integer minor units (cents).
  const amountMinor = Number(data.amount);
  if (!Number.isSafeInteger(amountMinor) || amountMinor <= 0) {
    throw new CoinPaymentError("Invalid verified payment amount.");
  }

  // User binding is required. Checkout sets metadata.user_id and
  // metadata.type="coin_purchase" (see Buy Coins flow); anything else is
  // not a coin purchase we may credit.
  const meta = asRecord(data.metadata);
  const metaUserId = meta ? String(meta.user_id || "").trim() : "";
  if (!metaUserId) {
    throw new CoinPaymentError("Transaction is not bound to an account.", 403);
  }
  if (metaUserId !== callerUserId) {
    throw new CoinPaymentError("Transaction belongs to a different account.", 403);
  }
  const purpose = meta ? String(meta.type || meta.purpose || "").trim() : "";
  if (purpose !== "coin_purchase") {
    throw new CoinPaymentError("Transaction is not a coin purchase.", 403);
  }

  // Deliberately ignore meta.amount_ksh / meta.coins / any body values:
  // they are caller-influenced and must never affect crediting.
  return { reference, currency: currency as ChargeCurrency, amountMinor };
}

export function round2(value: number): number {
  return Math.round(value * 100) / 100;
}

/**
 * Convert a verified charge to base KES and coins.
 * `kesPerUsd` is the active bl_exchange_rates configured_rate for KES
 * (KES per 1 USD); required for USD, ignored for KES.
 * `coinToKsh` is platform_economy_settings.coin_to_ksh (KES per 1 coin).
 */
export function convertToCoins(
  payment: Pick<VerifiedCoinPayment, "currency" | "amountMinor">,
  kesPerUsd: number | null,
  coinToKsh: number | null,
): { baseAmountKes: number; coins: number; rateToKes: number } {
  if (coinToKsh === null || !Number.isFinite(coinToKsh) || coinToKsh <= 0) {
    throw new CoinPaymentError("Coin value is not configured.", 503);
  }
  let rateToKes = 1;
  if (payment.currency === "USD") {
    if (kesPerUsd === null || !Number.isFinite(kesPerUsd) || kesPerUsd <= 0) {
      throw new CoinPaymentError("No active USD exchange rate.", 503);
    }
    rateToKes = kesPerUsd;
  }
  const baseAmountKes = round2((payment.amountMinor / 100) * rateToKes);
  const coins = round2(baseAmountKes / coinToKsh);
  if (baseAmountKes <= 0 || coins <= 0) {
    throw new CoinPaymentError("Payment amount is too small to credit coins.");
  }
  return { baseAmountKes, coins, rateToKes };
}
