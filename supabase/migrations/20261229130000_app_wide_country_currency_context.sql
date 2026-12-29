BEGIN;
CREATE OR REPLACE FUNCTION public.bl_get_public_currency_context(p_country_code text DEFAULT NULL)
RETURNS jsonb LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = ''
AS $$
DECLARE
 v_uid uuid:=auth.uid(); v_country text:=upper(trim(COALESCE(p_country_code,'')));
 v_currency text; v_symbol text; v_minor_units smallint; v_target_rate numeric; v_kes_rate numeric;
 v_rate numeric; v_rate_id uuid; v_effective_at timestamptz;
BEGIN
 IF v_country !~ '^[A-Z]{2}$' AND v_uid IS NOT NULL THEN
  SELECT upper(p.country_code) INTO v_country FROM public.profiles p
  WHERE p.user_id=v_uid OR p.id=v_uid ORDER BY CASE WHEN p.user_id=v_uid THEN 0 ELSE 1 END LIMIT 1;
 END IF;
 IF v_country !~ '^[A-Z]{2}$' THEN
  RETURN jsonb_build_object('supported',false,'country_code',NULL,'currency_code',NULL,'currency_symbol',NULL,'kes_to_display_rate',NULL,'rate_available',false);
 END IF;
 SELECT cc.currency_code,c.symbol,c.minor_units INTO v_currency,v_symbol,v_minor_units
 FROM public.bl_country_currency cc JOIN public.bl_currency_catalog c ON c.currency_code=cc.currency_code AND c.is_active IS TRUE
 WHERE cc.country_code=v_country AND cc.is_supported IS TRUE LIMIT 1;
 IF v_currency IS NULL THEN
  RETURN jsonb_build_object('supported',false,'country_code',v_country,'currency_code',NULL,'currency_symbol',NULL,'kes_to_display_rate',NULL,'rate_available',false);
 END IF;
 IF v_currency='KES' THEN v_rate:=1;
 ELSE
  IF v_currency='USD' THEN v_target_rate:=1;
  ELSE
   SELECT r.id,r.configured_rate,r.effective_at INTO v_rate_id,v_target_rate,v_effective_at
   FROM public.bl_exchange_rates r WHERE r.currency_code=v_currency AND r.is_active IS TRUE AND r.effective_at<=now()
   ORDER BY r.effective_at DESC LIMIT 1;
  END IF;
  SELECT r.configured_rate INTO v_kes_rate FROM public.bl_exchange_rates r
  WHERE r.currency_code='KES' AND r.is_active IS TRUE AND r.effective_at<=now()
  ORDER BY r.effective_at DESC LIMIT 1;
  IF v_target_rate IS NOT NULL AND v_kes_rate IS NOT NULL AND v_kes_rate>0 THEN v_rate:=v_target_rate/v_kes_rate; END IF;
 END IF;
 RETURN jsonb_build_object('supported',true,'country_code',v_country,'currency_code',v_currency,'currency_symbol',v_symbol,
  'minor_units',COALESCE(v_minor_units,2),'kes_to_display_rate',v_rate,'rate_available',v_rate IS NOT NULL AND v_rate>0,
  'exchange_rate_id',v_rate_id,'rate_effective_at',v_effective_at,'base_currency_code','KES');
END;
$$;
CREATE OR REPLACE FUNCTION public.bl_get_public_country_currency_catalog()
RETURNS jsonb LANGUAGE sql STABLE SECURITY DEFINER SET search_path = ''
AS $$
 SELECT COALESCE(jsonb_agg(jsonb_build_object('country_code',cc.country_code,'currency_code',cc.currency_code) ORDER BY cc.country_code),'[]'::jsonb)
 FROM public.bl_country_currency cc JOIN public.bl_currency_catalog c ON c.currency_code=cc.currency_code AND c.is_active IS TRUE
 WHERE cc.is_supported IS TRUE;
$$;
REVOKE ALL ON FUNCTION public.bl_get_public_currency_context(text) FROM PUBLIC;
REVOKE ALL ON FUNCTION public.bl_get_public_country_currency_catalog() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.bl_get_public_currency_context(text) TO anon,authenticated;
GRANT EXECUTE ON FUNCTION public.bl_get_public_country_currency_catalog() TO anon,authenticated;
COMMIT;