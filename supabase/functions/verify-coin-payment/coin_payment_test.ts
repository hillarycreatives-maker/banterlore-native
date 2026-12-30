import {
  assertEquals,
  assertThrows,
} from "https://deno.land/std@0.177.0/testing/asserts.ts";
import {
  CoinPaymentError,
  convertToCoins,
  validateVerifiedCoinPayment,
} from "./coin_payment.ts";

const USER = "11111111-1111-1111-1111-111111111111";
const OTHER = "22222222-2222-2222-2222-222222222222";

function tx(overrides: Record<string, unknown> = {}) {
  return {
    status: "success",
    reference: "BL_COINS_1",
    currency: "KES",
    amount: 5000, // KES 50.00
    metadata: { user_id: USER, type: "coin_purchase" },
    ...overrides,
  };
}

Deno.test("KES payment validates from verified amount", () => {
  const p = validateVerifiedCoinPayment(tx(), "BL_COINS_1", USER);
  assertEquals(p, { reference: "BL_COINS_1", currency: "KES", amountMinor: 5000 });
  // coin_to_ksh 0.5 KES/coin == the historical 1 KES = 2 coins packs.
  assertEquals(convertToCoins(p, null, 0.5), {
    baseAmountKes: 50,
    coins: 100,
    rateToKes: 1,
  });
});

Deno.test("USD payment converts with KES-per-USD configured rate", () => {
  const p = validateVerifiedCoinPayment(
    tx({ currency: "USD", amount: 1000 }), // USD 10.00
    "BL_COINS_1",
    USER,
  );
  assertEquals(convertToCoins(p, 131, 0.5), {
    baseAmountKes: 1310,
    coins: 2620,
    rateToKes: 131,
  });
});

Deno.test("tampered amount_ksh/coins in metadata are ignored", () => {
  const p = validateVerifiedCoinPayment(
    tx({
      currency: "USD",
      amount: 100, // USD 1.00 actually paid
      metadata: {
        user_id: USER,
        type: "coin_purchase",
        amount_ksh: 999999,
        coins: 999999,
      },
    }),
    "BL_COINS_1",
    USER,
  );
  assertEquals(convertToCoins(p, 130, 0.5).coins, 260);
});

Deno.test("unsupported or missing currency fails closed", () => {
  assertThrows(
    () => validateVerifiedCoinPayment(tx({ currency: "NGN" }), "BL_COINS_1", USER),
    CoinPaymentError,
  );
  assertThrows(
    () => validateVerifiedCoinPayment(tx({ currency: undefined }), "BL_COINS_1", USER),
    CoinPaymentError,
  );
});

Deno.test("missing or mismatched metadata user fails closed", () => {
  assertThrows(
    () =>
      validateVerifiedCoinPayment(
        tx({ metadata: { type: "coin_purchase" } }),
        "BL_COINS_1",
        USER,
      ),
    CoinPaymentError,
  );
  assertThrows(
    () =>
      validateVerifiedCoinPayment(
        tx({ metadata: { user_id: OTHER, type: "coin_purchase" } }),
        "BL_COINS_1",
        USER,
      ),
    CoinPaymentError,
  );
  assertThrows(
    () => validateVerifiedCoinPayment(tx({ metadata: null }), "BL_COINS_1", USER),
    CoinPaymentError,
  );
});

Deno.test("wrong purpose, reference, status or amount fails closed", () => {
  assertThrows(
    () =>
      validateVerifiedCoinPayment(
        tx({ metadata: { user_id: USER, type: "shop_order" } }),
        "BL_COINS_1",
        USER,
      ),
    CoinPaymentError,
  );
  assertThrows(
    () => validateVerifiedCoinPayment(tx(), "BL_COINS_OTHER", USER),
    CoinPaymentError,
  );
  assertThrows(
    () => validateVerifiedCoinPayment(tx({ status: "failed" }), "BL_COINS_1", USER),
    CoinPaymentError,
  );
  for (const amount of [0, -100, 10.5, "abc", undefined]) {
    assertThrows(
      () => validateVerifiedCoinPayment(tx({ amount }), "BL_COINS_1", USER),
      CoinPaymentError,
    );
  }
});

Deno.test("missing rate or coin value fails closed", () => {
  assertThrows(
    () => convertToCoins({ currency: "USD", amountMinor: 1000 }, null, 0.5),
    CoinPaymentError,
  );
  assertThrows(
    () => convertToCoins({ currency: "USD", amountMinor: 1000 }, 0, 0.5),
    CoinPaymentError,
  );
  assertThrows(
    () => convertToCoins({ currency: "KES", amountMinor: 5000 }, null, null),
    CoinPaymentError,
  );
  assertThrows(
    () => convertToCoins({ currency: "KES", amountMinor: 5000 }, null, 0),
    CoinPaymentError,
  );
});

Deno.test("rounding: base KES and coins to 2dp, tiny payments rejected", () => {
  // USD 0.01 at 131.005 KES/USD -> KES 1.31 -> 2.62 coins at 0.5 KES/coin.
  assertEquals(
    convertToCoins({ currency: "USD", amountMinor: 1 }, 131.005, 0.5),
    { baseAmountKes: 1.31, coins: 2.62, rateToKes: 131.005 },
  );
  // KES 0.01 at 0.5 KES/coin -> 0.02 coins.
  assertEquals(convertToCoins({ currency: "KES", amountMinor: 1 }, null, 0.5).coins, 0.02);
  // KES 0.01 at 100 KES/coin rounds to 0 coins -> rejected, never free/negative.
  assertThrows(
    () => convertToCoins({ currency: "KES", amountMinor: 1 }, null, 100),
    CoinPaymentError,
  );
});
