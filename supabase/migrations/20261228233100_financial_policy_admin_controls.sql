BEGIN;
CREATE OR REPLACE FUNCTION public.admin_get_financial_policy()
RETURNS jsonb LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path=''
AS $$
BEGIN
  IF NOT public.bl_is_finance_admin() THEN RAISE EXCEPTION 'Finance administrator privileges required' USING ERRCODE='42501'; END IF;
  RETURN (SELECT to_jsonb(p) FROM public.bl_financial_policy p WHERE singleton=true);
END;
$$;
REVOKE ALL ON FUNCTION public.admin_get_financial_policy() FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.admin_get_financial_policy() TO authenticated;

CREATE OR REPLACE FUNCTION public.admin_set_financial_policy(
  p_universal_withdrawal_lock boolean,p_minimum_withdrawal_usd numeric,
  p_reason text,p_finance_confirmation boolean
)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
BEGIN
  IF NOT public.bl_is_finance_admin() OR p_finance_confirmation IS NOT TRUE THEN
    RAISE EXCEPTION 'Finance administrator confirmation is required' USING ERRCODE='42501';
  END IF;
  IF p_minimum_withdrawal_usd<=0 OR length(trim(COALESCE(p_reason,'')))<8 THEN
    RAISE EXCEPTION 'A positive USD minimum and a detailed reason are required' USING ERRCODE='22023';
  END IF;
  UPDATE public.bl_financial_policy SET universal_withdrawal_lock=p_universal_withdrawal_lock,
    minimum_withdrawal_usd=p_minimum_withdrawal_usd,updated_at=now(),updated_by=auth.uid()
  WHERE singleton=true;
  INSERT INTO public.admin_audit_logs(actor_id,actor_roles,action,target_type,target_count,title,metadata)
  VALUES(auth.uid(),ARRAY['finance_admin'],'monetization.financial_policy.updated','financial_policy',1,
    'Creator withdrawal policy updated',jsonb_build_object(
      'universal_withdrawal_lock',p_universal_withdrawal_lock,
      'minimum_withdrawal_usd',p_minimum_withdrawal_usd,'reason',p_reason));
END;
$$;
REVOKE ALL ON FUNCTION public.admin_set_financial_policy(boolean,numeric,text,boolean) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.admin_set_financial_policy(boolean,numeric,text,boolean) TO authenticated;
COMMIT;
