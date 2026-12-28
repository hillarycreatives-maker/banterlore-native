BEGIN;
CREATE OR REPLACE FUNCTION public.badge_admin_configure_plans(
  p_permanent_price_kes numeric,
  p_permanent_enabled boolean,
  p_permanent_inventory_limit integer,
  p_monthly_price_kes numeric,
  p_monthly_enabled boolean
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_reserved integer;v_sold integer;v_old_monthly_price numeric;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN
    RAISE EXCEPTION 'Platform administrator privileges required' USING ERRCODE='42501';
  END IF;
  IF p_permanent_price_kes IS NULL OR p_permanent_price_kes<=0 OR p_permanent_price_kes>100000 THEN
    RAISE EXCEPTION 'Permanent badge price must be between KSh 1 and KSh 100,000';
  END IF;
  IF p_permanent_inventory_limit IS NULL OR p_permanent_inventory_limit<1 OR p_permanent_inventory_limit>1000000 THEN
    RAISE EXCEPTION 'Permanent badge inventory limit must be between 1 and 1,000,000';
  END IF;
  IF p_monthly_enabled AND (p_monthly_price_kes IS NULL OR p_monthly_price_kes<=0 OR p_monthly_price_kes>100000) THEN
    RAISE EXCEPTION 'Monthly badge price must be between KSh 1 and KSh 100,000';
  END IF;
  PERFORM pg_advisory_xact_lock(hashtext('banterlore_permanent_badge_inventory'));
  SELECT count(*) FILTER (WHERE status IN ('paid_pending_identity','active')),
         count(*) FILTER (WHERE status IN ('pending','initialized') AND reserved_until>now())
  INTO v_sold,v_reserved FROM public.badge_purchase_orders WHERE plan='permanent';
  IF p_permanent_inventory_limit<COALESCE(v_sold,0)+COALESCE(v_reserved,0) THEN
    RAISE EXCEPTION 'Inventory limit cannot be lower than sold plus currently reserved badges';
  END IF;
  SELECT monthly_price_kes INTO v_old_monthly_price FROM public.badge_pricing_settings WHERE id=true;
  UPDATE public.badge_pricing_settings
  SET permanent_price_kes=round(p_permanent_price_kes,2),
      permanent_enabled=p_permanent_enabled,
      permanent_inventory_limit=p_permanent_inventory_limit,
      monthly_price_kes=CASE WHEN p_monthly_enabled THEN round(p_monthly_price_kes,2) ELSE NULL END,
      monthly_enabled=p_monthly_enabled,
      paystack_plan_code=CASE
        WHEN p_monthly_enabled AND v_old_monthly_price IS NOT DISTINCT FROM round(p_monthly_price_kes,2)
          THEN paystack_plan_code
        ELSE NULL
      END,
      updated_by=auth.uid(),updated_at=now()
  WHERE id=true;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,details)
  VALUES(auth.uid(),'verification_plans_configured','badge_pricing_settings',
    jsonb_build_object('permanent_price_kes',p_permanent_price_kes,
      'permanent_enabled',p_permanent_enabled,'permanent_inventory_limit',p_permanent_inventory_limit,
      'sold',v_sold,'reserved',v_reserved,'monthly_price_kes',CASE WHEN p_monthly_enabled THEN p_monthly_price_kes ELSE NULL END,
      'monthly_enabled',p_monthly_enabled,'paystack_plan_reset',NOT(p_monthly_enabled) OR v_old_monthly_price IS DISTINCT FROM round(p_monthly_price_kes,2)));
  RETURN jsonb_build_object('success',true,'permanent_sold',v_sold,'permanent_reserved',v_reserved,
    'permanent_remaining',GREATEST(0,p_permanent_inventory_limit-v_sold-v_reserved));
END;
$$;
REVOKE ALL ON FUNCTION public.badge_admin_configure_plans(numeric,boolean,integer,numeric,boolean) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.badge_admin_configure_plans(numeric,boolean,integer,numeric,boolean) TO authenticated;
COMMIT;
