import { buildInitBody, validateAmountKes } from "./init.ts";
function assertEq(a: unknown, b: unknown) { if (a !== b) throw new Error(`${a} !== ${b}`); }
Deno.test("amount validation", () => {
  assertEq(validateAmountKes(5), 5);
  let threw = false; try { validateAmountKes(1); } catch { threw = true; }
  assertEq(threw, true);
});
Deno.test("init body binds user and KES minor units", () => {
  const b = buildInitBody("a@b.c", "user-1", 50, "https://banterlore.app/wallet/callback");
  assertEq(b.amount, 5000); assertEq(b.currency, "KES");
  assertEq(b.metadata.user_id, "user-1"); assertEq(b.metadata.type, "coin_purchase");
});
