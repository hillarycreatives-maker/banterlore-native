// Shared display-only currency conversion. KES is the accounting base.
// Rates are currency units per 1 USD (KES configured_rate = 131 verified live).
// Never use these for crediting/checkout authority; Stop 1 server verification owns that.
export interface CurrencyEntry {
  code: string; name: string; symbol: string;
  minor_units: number; rate_per_usd: number | null; rate_status?: string;
}
export interface CurrencyConfig {
  version: number; base_currency: string; charge_currency: string;
  coin_to_ksh: number; kes_per_usd: number;
  country_code: string | null; currency_code: string;
  countries: { country_code: string; currency_code: string }[];
  currencies: CurrencyEntry[];
}

export function convertKesToDisplay(amountKes: number, cfg: CurrencyConfig, code?: string): number | null {
  if (!Number.isFinite(amountKes)) return null;
  const target = (code ?? cfg.currency_code ?? "KES").toUpperCase();
  if (target === "KES") return round2(amountKes);
  const entry = cfg.currencies.find((c) => c.code === target);
  if (!entry || !entry.rate_per_usd || entry.rate_per_usd <= 0 || !cfg.kes_per_usd || cfg.kes_per_usd <= 0) return null; // fail closed: show KES
  return round2((amountKes / cfg.kes_per_usd) * entry.rate_per_usd);
}

export function coinsToKes(coins: number, cfg: CurrencyConfig): number | null {
  if (!Number.isFinite(coins) || !Number.isFinite(cfg.coin_to_ksh) || cfg.coin_to_ksh <= 0) return null;
  return round2(coins * cfg.coin_to_ksh);
}

export function formatDisplayAmount(amountKes: number, cfg: CurrencyConfig, code?: string): string {
  const target = (code ?? cfg.currency_code ?? "KES").toUpperCase();
  const converted = convertKesToDisplay(amountKes, cfg, target);
  const entry = cfg.currencies.find((c) => c.code === target);
  if (converted === null || !entry) return `KSh ${round2(amountKes).toLocaleString("en-KE")}`;
  const digits = Math.min(Math.max(entry.minor_units ?? 2, 0), 3);
  return `${entry.symbol} ${converted.toLocaleString("en-US", {
    minimumFractionDigits: digits, maximumFractionDigits: digits })}`;
}

export function currencyForCountry(cfg: CurrencyConfig, countryCode: string | null | undefined): string {
  if (!countryCode) return cfg.currency_code ?? "KES";
  const hit = cfg.countries.find((c) => c.country_code === countryCode.toUpperCase());
  return hit?.currency_code ?? "KES";
}

function round2(n: number): number { return Math.round(n * 100) / 100; }
