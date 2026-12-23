BEGIN;
CREATE TABLE IF NOT EXISTS public.badge_subscription_payments(
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  subscription_id uuid NOT NULL REFERENCES public.badge_subscriptions(id) ON DELETE CASCADE,
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  order_id uuid REFERENCES public.badge_purchase_orders(id) ON DELETE SET NULL,
  paystack_reference text NOT NULL UNIQUE,
  paystack_transaction_id text NOT NULL,
  amount_kes numeric(12,2) NOT NULL,
  currency text NOT NULL DEFAULT 'KES',
  status text NOT NULL DEFAULT 'success' CHECK(status IN ('success','failed','reversed')),
  paid_at timestamptz NOT NULL DEFAULT now(),
  metadata jsonb NOT NULL DEFAULT '{}'::jsonb,
  created_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE public.badge_subscription_payments ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS badge_subscription_payments_owner_read ON public.badge_subscription_payments;
CREATE POLICY badge_subscription_payments_owner_read ON public.badge_subscription_payments
FOR SELECT TO authenticated USING(user_id=auth.uid() OR public.is_platform_admin());
GRANT SELECT ON public.badge_subscription_payments TO authenticated;
REVOKE INSERT,UPDATE,DELETE ON public.badge_subscription_payments FROM PUBLIC,anon,authenticated;

CREATE OR REPLACE FUNCTION public.badge_apply_verified_subscription_payment(
  p_subscription_code text,
  p_paystack_reference text,
  p_paystack_transaction_id text,
  p_amount_subunits bigint,
  p_currency text,
  p_period_end timestamptz DEFAULT NULL
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE
  v_sub public.badge_subscriptions%ROWTYPE;
  v_order public.badge_purchase_orders%ROWTYPE;
  v_app public.badge_identity_applications%ROWTYPE;
  v_expected_subunits bigint;
  v_period_start timestamptz;
  v_period_end timestamptz;
  v_identity_ok boolean:=false;
BEGIN
  IF auth.role()<>'service_role' THEN RAISE EXCEPTION 'Service role required' USING ERRCODE='42501'; END IF;
  SELECT * INTO v_sub FROM public.badge_subscriptions WHERE paystack_subscription_code=p_subscription_code FOR UPDATE;
  IF NOT FOUND THEN RETURN jsonb_build_object('success',false,'error','Subscription not found'); END IF;
  SELECT * INTO v_order FROM public.badge_purchase_orders WHERE id=v_sub.order_id;
  IF NOT FOUND OR v_order.plan<>'monthly' THEN RETURN jsonb_build_object('success',false,'error','Monthly badge purchase order not found'); END IF;
  v_expected_subunits:=round(v_order.amount_kes*100)::bigint;
  IF p_paystack_reference IS NULL OR p_paystack_reference='' OR p_paystack_transaction_id IS NULL
     OR p_currency IS DISTINCT FROM 'KES' OR p_amount_subunits<>v_expected_subunits THEN
    RAISE EXCEPTION 'Recurring payment amount, currency or reference does not match the monthly badge plan';
  END IF;
  INSERT INTO public.badge_subscription_payments(
    subscription_id,user_id,order_id,paystack_reference,paystack_transaction_id,amount_kes,currency,status,paid_at,metadata
  ) VALUES(
    v_sub.id,v_sub.user_id,v_sub.order_id,p_paystack_reference,p_paystack_transaction_id,
    p_amount_subunits/100.0,'KES','success',now(),jsonb_build_object('subscription_code',p_subscription_code,'source','paystack_invoice')
  ) ON CONFLICT(paystack_reference) DO NOTHING;
  v_period_start:=GREATEST(COALESCE(v_sub.current_period_end,now()),now());
  v_period_end:=COALESCE(p_period_end,v_period_start+interval '1 month');
  UPDATE public.badge_subscriptions SET status='active',current_period_start=v_period_start,
    current_period_end=v_period_end,last_charge_at=now(),next_payment_at=v_period_end,updated_at=now()
  WHERE id=v_sub.id;
  SELECT * INTO v_app FROM public.badge_identity_applications
  WHERE user_id=v_sub.user_id ORDER BY submitted_at DESC LIMIT 1;
  v_identity_ok:=FOUND AND v_app.status='approved'
    AND (v_app.payment_name_match OR v_app.payment_identity_verified_by_admin);
  IF v_identity_ok THEN
    UPDATE public.badge_purchase_orders SET status='active',updated_at=now() WHERE id=v_sub.order_id;
    UPDATE public.verification_badges SET expires_at=v_period_end,entitlement_type='monthly'
    WHERE user_id=v_sub.user_id AND entitlement_type='monthly';
  END IF;
  RETURN jsonb_build_object('success',true,'status','active','entitlement_active',v_identity_ok,'expires_at',v_period_end);
END;
$$;
REVOKE ALL ON FUNCTION public.badge_apply_verified_subscription_payment(text,text,text,bigint,text,timestamptz) FROM PUBLIC,anon,authenticated;
GRANT EXECUTE ON FUNCTION public.badge_apply_verified_subscription_payment(text,text,text,bigint,text,timestamptz) TO service_role;
COMMIT;