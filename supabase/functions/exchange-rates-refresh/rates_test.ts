// Run with: deno test rates_test.ts   (or bun test / node --test on Node 24+)
import { mergeRates, parseFrankfurter, parseOpenErApi } from "./rates.ts";

function assert(cond: boolean, msg: string) {
  if (!cond) throw new Error(msg);
}
function assertThrows(fn: () => unknown, msg: string) {
  let threw = false;
  try { fn(); } catch { threw = true; }
  assert(threw, msg);
}

// deno-lint-ignore no-explicit-any
const test = (globalThis as any).Deno?.test ?? ((name: string, fn: () => void) => {
  try { fn(); console.log(`ok - ${name}`); }
  catch (e) { console.error(`FAIL - ${name}: ${e}`); throw e; }
});

const manyRates = Object.fromEntries(
  ["USD","KES","EUR","GBP","UGX","TZS","NGN","GHS","ZAR","RWF","ETB","JPY","INR",
   "AED","CAD","AUD","CHF","CNY","SEK","NOK","DKK","PLN","TRY","BRL","MXN","KRW",
   "SGD","HKD","NZD","PHP","THB","MYR","IDR","VND","PKR","BDT","LKR","EGP","MAD",
   "XOF","XAF","ZMW","MZN","AOA","CDF","SDG","IQD","KWD","QAR","SAR","ILS"]
    .map((c, i) => [c, c === "USD" ? 1 : 1 + i]),
);

test("open.er-api payload parses, KES preserved", () => {
  const parsed = parseOpenErApi({
    result: "success", base_code: "USD",
    time_last_update_unix: 1767225600,
    rates: { ...manyRates, KES: 129.5, BAD: -1, XX: 2, NAN: "x" },
  });
  assert(parsed.rates.KES === 129.5, "KES rate");
  assert(parsed.rates.USD === 1, "USD base");
  assert(!("BAD" in parsed.rates) && !("XX" in parsed.rates), "invalid codes dropped");
  assert(parsed.sourceUpdatedAt === "2026-01-01T00:00:00.000Z", "timestamp");
});

test("open.er-api rejects wrong base / tiny payload", () => {
  assertThrows(() => parseOpenErApi({ result: "success", base_code: "EUR", rates: manyRates }), "base");
  assertThrows(() => parseOpenErApi({ result: "success", base_code: "USD", rates: { USD: 1 } }), "tiny");
  assertThrows(() => parseOpenErApi(null), "null");
});

test("frankfurter parses and injects USD=1", () => {
  const rates = { ...manyRates }; delete rates.USD;
  const parsed = parseFrankfurter({ base: "USD", date: "2027-01-01", rates });
  assert(parsed.rates.USD === 1, "USD injected");
  assert(parsed.sourceUpdatedAt === "2027-01-01T00:00:00.000Z", "date");
});

test("merge: primary wins, fallback fills gaps", () => {
  const merged = mergeRates(
    { rates: { USD: 1, KES: 130 }, sourceUpdatedAt: "a" },
    { rates: { USD: 1, KES: 999, EUR: 0.9 }, sourceUpdatedAt: "b" },
  );
  assert(merged.rates.KES === 130, "primary KES wins");
  assert(merged.rates.EUR === 0.9, "fallback EUR fills");
  assert(merged.sourceUpdatedAt === "a", "primary timestamp");
});
