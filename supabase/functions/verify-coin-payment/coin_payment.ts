// Pure validation/conversion rules for verified coin payments.
//
// Money rules (must stay in sync with the SQL in
// supabase/migrations/20270102130000_coin_payment_base_snapshot.sql):
// - Charged currency allowlist: KES, USD. Checkout creation stays KES-only
//   until a USD domiciliary account is confirmed by Paystack; USD is only
//   accepted here so a verified USD charge can be credited correctly later.
// - Coins snapshot the SELECTED pack/base amount at checkout initiation
//   (create_coin_payment_snapshot). Paystack's verified `amount` is the
//   GROSS charged, which includes any customer-borne fee on top of the
//   base (selected KES 10 -> charged KES 11). Gross/fee must NEVER
//   create coins: the credit RPC credits the snapshot selected_coins.
// - For legacy checkouts with no snapshot, coins derive from Paystack's
//   `requested_amount` (the base requested at initialize) when it is
//   present and below gross, never from gross alone.
// - Caller/metadata amount_ksh, coins and rates are ignored entirely.
// - bl_exchange_rates.configured_rate is currency units per 1 USD
//   (base_currency='USD'), so USD -> KES multiplies by the KES configured_rate.
// - Rounding: base KES rounded to 2dp, coins rounded to 2dp (existing wallet
//   precision). A purchase that rounds to 0 coins is rejected.

export const SUPPORTED_CHARGE_CURRENCIES = ["KES", "USD"] as const;
export type ChargeCurrency = (typeof SUPPORTED_CHARGE_CURRENCIES)[number];

export interface VerifiedCoinPayment {
  reference: string;
  currency: ChargeCurrency;
  /** Paystack gross charged, minor units. Includes any customer-borne fee. */
  amountMinor: number;
  /** Base amount requested at initialize, minor units; null if not reported. */
  requestedAmountMinor: number | null;
  /** Paystack-reported fees, minor units; null if not reported. */
  feesMinor: number | null;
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

/** Optional integer minor-unit field: absent/null -> null, malformed -> throw. */
function optionalMinor(value: unknown, label: string, allowZero: boolean): number | null {
  if (value === undefined || value === null || value === "") return null;
  const n = Number(value);
  if (!Number.isSafeInteger(n) || n < 0 || (!allowZero && n === 0)) {
    throw new CoinPaymentError(`Invalid verified payment ${label}.`);
  }
  return n;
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

  // Paystack amounts are integer minor units (cents). `amount` is gross
  // (base + any customer-borne fee); `requested_amount` is the base.
  const amountMinor = Number(data.amount);
  if (!Number.isSafeInteger(amountMinor) || amountMinor <= 0) {
    throw new CoinPaymentError("Invalid verified payment amount.");
  }
  const requestedAmountMinor = optionalMinor(
    data.requested_amount,
    "requested amount",
    false,
  );
  const feesMinor = optionalMinor(data.fees, "fees", true);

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

  // Deliberately ignore meta.amount_ksh / meta.coins / meta.selected_coins
  // and any body values: the DB snapshot (or requested_amount for legacy
  // checkouts) decides the credit, never caller-influenced metadata.
  return {
    reference,
    currency: currency as ChargeCurrency,
    amountMinor,
    requestedAmountMinor,
    feesMinor,
  };
}

export function round2(value: number): number {
  return Math.round(value * 100) / 100;
}

/**
 * Convert a verified charge to base KES and coins (legacy/no-snapshot
 * path; snapshotted payments credit selected_coins in SQL instead).
 * Base is requested_amount when reported below gross, so a
 * customer-borne fee on top never creates coins.
 * `kesPerUsd` is the active bl_exchange_rates configured_rate for KES
 * (KES per 1 USD); required for USD, ignored for KES.
 * `coinToKsh` is platform_economy_settings.coin_to_ksh (KES per 1 coin).
 */
export function convertToCoins(
  payment: Pick<VerifiedCoinPayment, "currency" | "amountMinor"> & {
    requestedAmountMinor?: number | null;
  },
  kesPerUsd: number | null,
  coinToKsh: number | null,
): {
  baseAmountKes: number;
  coins: number;
  rateToKes: number;
  effectiveAmountMinor: number;
  feeAmountMinor: number;
} {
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
  const requested = payment.requestedAmountMinor ?? null;
  const effectiveAmountMinor =
    requested !== null && requested > 0 && requested < payment.amountMinor
      ? requested
      : payment.amountMinor;
  const feeAmountMinor = payment.amountMinor - effectiveAmountMinor;
  const baseAmountKes = round2((effectiveAmountMinor / 100) * rateToKes);
  const coins = round2(baseAmountKes / coinToKsh);
  if (baseAmountKes <= 0 || coins <= 0) {
    throw new CoinPaymentError("Payment amount is too small to credit coins.");
  }
  return { baseAmountKes, coins, rateToKes, effectiveAmountMinor, feeAmountMinor };
}
