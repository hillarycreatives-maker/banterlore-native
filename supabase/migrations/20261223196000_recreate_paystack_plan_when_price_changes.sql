CREATE OR REPLACE FUNCTION public.badge_admin_set_monthly_price(p_price_kes numeric,p_enabled boolean DEFAULT true)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_price numeric(12,2);v_plan_code text;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN
    RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501';
  END IF;
  IF p_enabled AND (p_price_kes IS NULL OR p_price_kes<=0 OR p_price_kes>100000) THEN
    RAISE EXCEPTION 'A valid monthly price is required';
  END IF;
  v_price:=CASE WHEN p_enabled THEN round(p_price_kes,2) ELSE NULL END;
  SELECT paystack_plan_code INTO v_plan_code FROM public.badge_pricing_settings WHERE id=true;
  UPDATE public.badge_pricing_settings
  SET monthly_price_kes=v_price,monthly_enabled=p_enabled,
      paystack_plan_code=CASE
        WHEN p_enabled AND monthly_price_kes IS NOT DISTINCT FROM v_price THEN paystack_plan_code
        ELSE NULL
      END,
      updated_by=auth.uid(),updated_at=now()
  WHERE id=true;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,details)
  VALUES(auth.uid(),'monthly_price_updated','badge_pricing_settings',
    jsonb_build_object('monthly_price_kes',v_price,'enabled',p_enabled,'paystack_plan_reset',NOT(p_enabled) OR v_price IS DISTINCT FROM (SELECT monthly_price_kes FROM public.badge_pricing_settings WHERE id=true)));
  RETURN jsonb_build_object('success',true,'monthly_enabled',p_enabled,'monthly_price_kes',v_price);
END;
$$;
REVOKE ALL ON FUNCTION public.badge_admin_set_monthly_price(numeric,boolean) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.badge_admin_set_monthly_price(numeric,boolean) TO authenticated;