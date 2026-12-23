BEGIN;
GRANT SELECT (id) ON TABLE public.badge_subscription_payments TO authenticated;
COMMIT;