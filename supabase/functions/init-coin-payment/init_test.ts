import {
  assertEquals,
  assertMatch,
  assertThrows,
} from "https://deno.land/std@0.177.0/testing/asserts.ts";
import { buildInitBody, generateCoinReference, validateAmountKes } from "./init.ts";

Deno.test("selected amount is the base amount sent to Paystack", () => {
  // KES 10 selected = 20 coins at coin_to_ksh 0.5. Paystack may add its
  // fee on top at checkout (gross KES 11); the initialize amount and the
  // snapshot metadata stay at the KES 10 base.
  const body = buildInitBody(
    "buyer@example.com",
    "11111111-1111-1111-1111-111111111111",
    10,
    "https://banterlore.app/wallet/callback",
    "BL_COINS_1798881238128_ABC123",
    20,
  );
  assertEquals(body.amount, 1000);
  assertEquals(body.currency, "KES");
  assertEquals(body.reference, "BL_COINS_1798881238128_ABC123");
  assertEquals(body.metadata, {
    user_id: "11111111-1111-1111-1111-111111111111",
    type: "coin_purchase",
    base_amount_kes: 10,
    selected_coins: 20,
  });
});

Deno.test("amount validation bounds", () => {
  assertEquals(validateAmountKes(10), 10);
  assertEquals(validateAmountKes("50.005"), 50.01);
  for (const bad of [0, 4.99, 100001, "abc", undefined, null]) {
    assertThrows(() => validateAmountKes(bad));
  }
});

Deno.test("reference format", () => {
  assertMatch(generateCoinReference(1798881238128, "a1b2c3"), /^BL_COINS_1798881238128_A1B2C3$/);
  assertThrows(() => generateCoinReference(1, "---"));
});
