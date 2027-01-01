// Pure provider-payload logic for exchange-rates-refresh (no Deno APIs, so
// it is unit-testable anywhere). Prepared 2027-01-01, not deployed.
//
// Provider choice (free, no API key, feasible today):
//  Primary: ExchangeRate-API open endpoint https://open.er-api.com/v6/latest/USD
//    - no key, ~160 currencies, daily update; the existing rate snapshot
//      (2026-12-28) already came from ExchangeRate-API, so semantics match
//      bl_exchange_rates (units of currency per 1 USD).
//  Fallback: Frankfurter (ECB) https://api.frankfurter.app/latest?from=USD
//    - no key, ~30 major currencies; only fills gaps if primary is down.
// Admin adjustment is NOT applied here: bl_apply_exchange_rate_refresh
// preserves each currency's adjustment_percent server-side.

export interface ParsedRates {
  rates: Record<string, number>;
  sourceUpdatedAt: string | null;
}

const CODE = /^[A-Z]{3}$/;

function cleanRates(raw: Record<string, unknown>): Record<string, number> {
  const out: Record<string, number> = {};
  for (const [code, value] of Object.entries(raw)) {
    if (!CODE.test(code)) continue;
    const n = typeof value === "number" ? value : Number(value);
    if (Number.isFinite(n) && n > 0) out[code] = n;
  }
  return out;
}

/** Parse open.er-api.com /v6/latest/USD payload. Throws on bad shape. */
export function parseOpenErApi(payload: unknown): ParsedRates {
  const p = payload as Record<string, unknown> | null;
  if (!p || p.result !== "success" || p.base_code !== "USD" ||
      typeof p.rates !== "object" || p.rates === null) {
    throw new Error("Unexpected open.er-api payload");
  }
  const rates = cleanRates(p.rates as Record<string, unknown>);
  if (rates.USD !== 1 || Object.keys(rates).length < 50) {
    throw new Error("open.er-api payload failed sanity checks");
  }
  const ts = typeof p.time_last_update_unix === "number"
    ? new Date(p.time_last_update_unix * 1000).toISOString()
    : null;
  return { rates, sourceUpdatedAt: ts };
}

/** Parse Frankfurter /latest?from=USD payload. Throws on bad shape. */
export function parseFrankfurter(payload: unknown): ParsedRates {
  const p = payload as Record<string, unknown> | null;
  if (!p || p.base !== "USD" || typeof p.rates !== "object" || p.rates === null) {
    throw new Error("Unexpected Frankfurter payload");
  }
  const rates = cleanRates(p.rates as Record<string, unknown>);
  rates.USD = 1;
  if (Object.keys(rates).length < 20) {
    throw new Error("Frankfurter payload failed sanity checks");
  }
  return {
    rates,
    sourceUpdatedAt: typeof p.date === "string" ? `${p.date}T00:00:00.000Z` : null,
  };
}

/** Primary wins per currency; fallback only fills missing codes. */
export function mergeRates(primary: ParsedRates, fallback: ParsedRates | null): ParsedRates {
  if (!fallback) return primary;
  return {
    rates: { ...fallback.rates, ...primary.rates },
    sourceUpdatedAt: primary.sourceUpdatedAt ?? fallback.sourceUpdatedAt,
  };
}
