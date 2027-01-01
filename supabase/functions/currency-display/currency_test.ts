import { assertEquals } from "https://deno.land/std@0.224.0/assert/mod.ts";
import { coinsToKes, convertKesToDisplay, currencyForCountry, formatDisplayAmount, type CurrencyConfig } from "./currency.ts";

const cfg: CurrencyConfig = {
  version: 1, base_currency: "KES", charge_currency: "KES",
  coin_to_ksh: 0.5, kes_per_usd: 131, country_code: "US", currency_code: "USD",
  countries: [{ country_code: "KE", currency_code: "KES" }, { country_code: "US", currency_code: "USD" },
              { country_code: "JP", currency_code: "JPY" }],
  currencies: [
    { code: "KES", name: "Kenyan Shilling", symbol: "KSh", minor_units: 2, rate_per_usd: 131 },
    { code: "USD", name: "US Dollar", symbol: "$", minor_units: 2, rate_per_usd: 1 },
    { code: "JPY", name: "Japanese Yen", symbol: "¥", minor_units: 0, rate_per_usd: 155 },
    { code: "XXX", name: "No Rate", symbol: "X", minor_units: 2, rate_per_usd: null },
  ],
};

Deno.test("KES stays KES", () => assertEquals(convertKesToDisplay(500, cfg, "KES"), 500));
Deno.test("KES->USD via configured rates", () => assertEquals(convertKesToDisplay(13100, cfg, "USD"), 100));
Deno.test("zero-decimal currency converts", () => assertEquals(convertKesToDisplay(131, cfg, "JPY"), 155));
Deno.test("missing rate fails closed to null/KES display", () => {
  assertEquals(convertKesToDisplay(100, cfg, "XXX"), null);
  assertEquals(formatDisplayAmount(100, cfg, "XXX"), "KSh 100");
});
Deno.test("coin value from admin config, not hardcoded", () => {
  assertEquals(coinsToKes(200, cfg), 100);
  assertEquals(coinsToKes(200, { ...cfg, coin_to_ksh: 1 }), 200);
});
Deno.test("country maps to currency, unknown falls back KES", () => {
  assertEquals(currencyForCountry(cfg, "JP"), "JPY");
  assertEquals(currencyForCountry(cfg, "ZZ"), "KES");
});
Deno.test("format uses symbol and minor units", () => {
  assertEquals(formatDisplayAmount(13100, cfg, "USD"), "$ 100.00");
  assertEquals(formatDisplayAmount(131, cfg, "JPY"), "¥ 155");
});
Deno.test("invalid coin value / bad rate fails closed", () => {
  assertEquals(coinsToKes(200, { ...cfg, coin_to_ksh: 0 }), null);
  assertEquals(coinsToKes(Number.NaN, cfg), null);
});
