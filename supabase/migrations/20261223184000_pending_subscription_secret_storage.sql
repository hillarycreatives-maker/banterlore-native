BEGIN;
CREATE TABLE IF NOT EXISTS public.badge_pending_subscription_secrets(
  paystack_subscription_code text PRIMARY KEY,
  paystack_customer_code text,
  paystack_email_token text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE public.badge_pending_subscription_secrets ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.badge_pending_subscription_secrets FROM PUBLIC,anon,authenticated;
GRANT SELECT,INSERT,UPDATE,DELETE ON public.badge_pending_subscription_secrets TO service_role;
COMMIT;