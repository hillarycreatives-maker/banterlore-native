BEGIN;
CREATE TABLE IF NOT EXISTS public.badge_refund_records(
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  order_id uuid REFERENCES public.badge_purchase_orders(id) ON DELETE SET NULL,
  user_id uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  paystack_transaction_id text NOT NULL UNIQUE,
  paystack_reference text NOT NULL,
  amount_kes numeric(12,2) NOT NULL,
  currency text NOT NULL DEFAULT 'KES',
  reason text NOT NULL,
  status text NOT NULL DEFAULT 'pending' CHECK(status IN ('pending','success','failed')),
  paystack_refund_reference text,
  response jsonb NOT NULL DEFAULT '{}'::jsonb,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE public.badge_refund_records ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS badge_refund_records_admin_read ON public.badge_refund_records;
CREATE POLICY badge_refund_records_admin_read ON public.badge_refund_records
FOR SELECT TO authenticated USING(public.is_platform_admin());
GRANT SELECT ON public.badge_refund_records TO authenticated;
REVOKE INSERT,UPDATE,DELETE ON public.badge_refund_records FROM PUBLIC,anon,authenticated;
GRANT SELECT,INSERT,UPDATE,DELETE ON public.badge_refund_records TO service_role;
COMMIT;