# verify-coin-payment (Stop 1: money foundation)

Server-authoritative BanterLore Coin crediting from Paystack payments.

## Rules

- Caller must be authenticated. Paystack must confirm `status=success` and the
  returned reference must match the requested reference.
- Charged currency allowlist: `KES`, `USD`. Checkout creation stays KES-only
  until a USD domiciliary account is opened in a Kenyan bank and confirmed by
  Paystack; USD verification is ready but no USD checkout is created.
- `metadata.user_id` is required and must equal the caller;
  `metadata.type` must be `coin_purchase` (what the Buy Coins checkout sets).
- Body/metadata `amount_ksh`, `coins` and rates are ignored. Coins derive in
  `credit_verified_coin_payment_v2` from the verified charged amount, the
  active server exchange rate, and `platform_economy_settings.coin_to_ksh`
  (KES per 1 coin). `bl_exchange_rates.configured_rate` is currency units per
  1 USD, so USD→KES multiplies by the active KES `configured_rate`.
- Rounding: base KES to 2dp, coins to 2dp. Missing/inactive rate or coin
  value, unsupported currency, or a payment rounding to 0 coins fails closed.
- Every credit snapshots charged currency/amount (minor units), rate to KES,
  rate row id, `coin_to_ksh`, base KES and coins in `payment_transactions`,
  atomically with the wallet credit and `coin_transactions` row. Replay of
  the same reference returns the stored snapshot without double-crediting;
  the same reference with a different user/amount/currency conflicts (409).

## Deployment order (do not reverse)

1. Confirm `coin_to_ksh` is the intended KES-per-coin value (0.5 = historical
   1 KES = 2 coins) and, before any USD charge, an active effective KES row
   exists in `bl_exchange_rates`.
2. Apply `supabase/migrations/20261230233000_stop1_verified_coin_payment_snapshot.sql`.
3. Deploy this Edge Function.
4. Smoke-test with a small KES purchase, then replay the same reference and
   confirm `deduplicated: true` and no second credit.

Rollback: redeploy the previous function first; the migration is additive and
the old `credit_verified_coins` RPC is left in place.

## Tests

Pure validation/conversion tests (no network, no secrets):

```sh
deno test supabase/functions/verify-coin-payment/coin_payment_test.ts
deno check supabase/functions/verify-coin-payment/index.ts
```

Staging DB checks (local Supabase or a staging project — never production
first): apply the migration, then as `service_role` call
`credit_verified_coin_payment_v2` with a fake reference for KES and USD;
repeat the KES call (expect `deduplicated: true`, balance unchanged); repeat
with a different amount and a different user (expect 23505 conflict); call as
`authenticated` (expect permission denied); deactivate the KES rate and call
with USD (expect failure, no wallet change). Verify one
`payment_transactions` snapshot row and one `coin_transactions` row per
reference, and that wallet balance equals the sum of credited coins.

## Known residual risks (not fixed in Stop 1)

- Checkout is initialized client-side (PaystackPop) with metadata set by the
  client. Binding is enforced at verification, but a server-side checkout
  initialization would be stronger. The web bundle also contains a legacy
  client fallback that writes `wallets` directly if verification fails, and
  other flows (gifts/boosts) write wallet balances client-side; removing
  those needs the web source and a wider wallet-RPC migration.
- `coin_transactions` live has no `status` column, while some repo code
  inserts one — an example of the known migration drift. This migration uses
  the live column set; verify before applying to any other environment.
