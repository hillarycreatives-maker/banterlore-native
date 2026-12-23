BEGIN;

-- Keep RLS row ownership, but do not expose internal Paystack charge credentials
-- or webhook metadata through authenticated PostgREST reads.
REVOKE SELECT ON TABLE public.badge_purchase_orders FROM anon, authenticated;
GRANT SELECT (
  id,user_id,plan,amount_kes,currency,status,created_at,paid_at,renewal_channel
) ON TABLE public.badge_purchase_orders TO authenticated;

-- Subscription codes and provider customer identifiers are server-side billing data.
REVOKE SELECT ON TABLE public.badge_subscriptions FROM anon, authenticated;
GRANT SELECT (
  id,user_id,order_id,status,renewal_channel,current_period_start,current_period_end,
  cancel_at_period_end,last_charge_at,next_payment_at,created_at,updated_at
) ON TABLE public.badge_subscriptions TO authenticated;

-- Users only need the payment history fields shown in their account UI.
REVOKE SELECT ON TABLE public.badge_subscription_payments FROM anon, authenticated;
GRANT SELECT (
  user_id,amount_kes,currency,status,paid_at,paystack_reference,created_at
) ON TABLE public.badge_subscription_payments TO authenticated;

COMMIT;