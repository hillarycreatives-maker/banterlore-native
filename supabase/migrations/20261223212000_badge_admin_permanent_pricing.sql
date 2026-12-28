BEGIN;

CREATE OR REPLACE FUNCTION public.badge_admin_set_permanent_price(p_price_kes numeric)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE v_price numeric(12,2);
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN
    RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501';
  END IF;
  IF p_price_kes IS NULL OR p_price_kes<=0 OR p_price_kes>100000 THEN
    RAISE EXCEPTION 'A valid permanent badge price is required';
  END IF;
  v_price:=round(p_price_kes,2);
  UPDATE public.badge_pricing_settings
  SET permanent_price_kes=v_price,updated_by=auth.uid(),updated_at=now()
  WHERE id=true;
  IF NOT FOUND THEN RAISE EXCEPTION 'Badge pricing settings are not configured'; END IF;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,details)
  VALUES(auth.uid(),'permanent_price_updated','badge_pricing_settings',
    jsonb_build_object('permanent_price_kes',v_price));
  RETURN jsonb_build_object('success',true,'permanent_price_kes',v_price);
END;
$$;

REVOKE ALL ON FUNCTION public.badge_admin_set_permanent_price(numeric) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.badge_admin_set_permanent_price(numeric) TO authenticated;

COMMIT;