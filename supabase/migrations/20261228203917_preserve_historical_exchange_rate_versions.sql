BEGIN;
CREATE OR REPLACE FUNCTION public.admin_set_currency_status(
  p_currency_code text,p_is_active boolean,p_reason text,p_finance_confirmation boolean
)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_code text:=upper(trim(p_currency_code));
BEGIN
  IF NOT public.bl_is_finance_admin() OR p_finance_confirmation IS NOT TRUE THEN
    RAISE EXCEPTION 'Finance administrator confirmation is required' USING ERRCODE='42501';
  END IF;
  IF v_code IN ('USD','KES') AND p_is_active IS FALSE THEN
    RAISE EXCEPTION 'USD accounting reference and KES source conversion currency cannot be deactivated';
  END IF;
  IF length(trim(COALESCE(p_reason,'')))<8 THEN RAISE EXCEPTION 'A change reason is required' USING ERRCODE='22023'; END IF;
  UPDATE public.bl_currency_catalog SET is_active=p_is_active,
    rate_status=CASE WHEN NOT p_is_active THEN 'inactive'
      WHEN EXISTS(SELECT 1 FROM public.bl_exchange_rates r WHERE r.currency_code=v_code AND r.is_active AND r.effective_at<=now()) THEN 'active'
      ELSE 'requires_review' END,updated_at=now()
  WHERE currency_code=v_code;
  IF NOT FOUND THEN RAISE EXCEPTION 'Unknown currency code'; END IF;
  -- Do not mutate historical rate rows; currency activation gates their use.
  INSERT INTO public.admin_audit_logs(actor_id,actor_roles,action,target_type,target_count,title,metadata)
  VALUES(auth.uid(),ARRAY['finance_admin'],'currency.status.updated','currency',1,'Currency activation changed',
    jsonb_build_object('currency',v_code,'active',p_is_active,'reason',p_reason));
END;
$$;
REVOKE ALL ON FUNCTION public.admin_set_currency_status(text,boolean,text,boolean) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.admin_set_currency_status(text,boolean,text,boolean) TO authenticated;
COMMIT;
