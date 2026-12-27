BEGIN;
CREATE OR REPLACE FUNCTION public.badge_apply_subscription_event(
  p_subscription_code text,p_event text,p_period_start timestamptz DEFAULT NULL,
  p_period_end timestamptz DEFAULT NULL,p_transaction_reference text DEFAULT NULL
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_sub public.badge_subscriptions%ROWTYPE;
BEGIN
  IF auth.role()<>'service_role' THEN RAISE EXCEPTION 'Service role required' USING ERRCODE='42501'; END IF;
  SELECT * INTO v_sub FROM public.badge_subscriptions WHERE paystack_subscription_code=p_subscription_code FOR UPDATE;
  IF NOT FOUND THEN RETURN jsonb_build_object('success',false,'error','Subscription not found'); END IF;
  IF p_event='invoice.payment_failed' THEN
    UPDATE public.badge_subscriptions SET status='past_due',updated_at=now() WHERE id=v_sub.id;
    RETURN jsonb_build_object('success',true,'status','past_due');
  ELSIF p_event='subscription.disable' THEN
    UPDATE public.badge_subscriptions SET status='cancelled',cancel_at_period_end=true,updated_at=now() WHERE id=v_sub.id;
    RETURN jsonb_build_object('success',true,'status','cancelled','expires_at',v_sub.current_period_end);
  END IF;
  RETURN jsonb_build_object('success',true,'status','ignored');
END;
$$;
REVOKE ALL ON FUNCTION public.badge_apply_subscription_event(text,text,timestamptz,timestamptz,text) FROM PUBLIC,anon,authenticated;
GRANT EXECUTE ON FUNCTION public.badge_apply_subscription_event(text,text,timestamptz,timestamptz,text) TO service_role;
COMMIT;