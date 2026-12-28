BEGIN;
CREATE OR REPLACE FUNCTION public.admin_get_currency_configuration()
RETURNS jsonb LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path=''
AS $$
BEGIN
  IF NOT public.bl_is_finance_admin() THEN RAISE EXCEPTION 'Finance administrator privileges required' USING ERRCODE='42501'; END IF;
  RETURN jsonb_build_object(
    'currencies',(SELECT COALESCE(jsonb_agg(jsonb_build_object(
      'currency_code',c.currency_code,'symbol',c.symbol,'active',c.is_active,'rate_status',c.rate_status,
      'reference_rate',r.reference_rate,'configured_rate',r.configured_rate,'adjustment_percent',r.adjustment_percent,
      'effective_at',r.effective_at,'source',r.source,'reason',r.change_reason,'updated_by',r.created_by)
      ORDER BY c.currency_code),'[]'::jsonb)
      FROM public.bl_currency_catalog c LEFT JOIN LATERAL
      (SELECT * FROM public.bl_exchange_rates x WHERE x.currency_code=c.currency_code AND x.is_active AND x.effective_at<=now()
       ORDER BY effective_at DESC LIMIT 1) r ON true),
    'rate_history',(SELECT COALESCE(jsonb_agg(jsonb_build_object(
      'id',h.id,'currency_code',h.currency_code,'reference_rate',h.reference_rate,
      'configured_rate',h.configured_rate,'adjustment_percent',h.adjustment_percent,
      'source',h.source,'effective_at',h.effective_at,'created_at',h.created_at,
      'created_by',h.created_by,'change_reason',h.change_reason,'active',h.is_active)
      ORDER BY h.effective_at DESC),'[]'::jsonb) FROM public.bl_exchange_rates h),
    'withdrawal_minimums',(SELECT COALESCE(jsonb_agg(to_jsonb(w) ORDER BY country_code),'[]'::jsonb)
      FROM public.bl_withdrawal_country_settings w),
    'conversion_activity',(SELECT COALESCE(jsonb_agg(jsonb_build_object(
      'currency_code',a.display_currency_code,'transaction_count',a.transaction_count,
      'last_conversion_at',a.last_conversion_at)),'[]'::jsonb)
      FROM (SELECT display_currency_code,count(*)::bigint transaction_count,max(created_at) last_conversion_at
        FROM public.creator_earnings_ledger GROUP BY display_currency_code) a),
    'withdrawal_activity',(SELECT COALESCE(jsonb_agg(jsonb_build_object(
      'currency_code',a.currency_code,'request_count',a.request_count,'pending_amount',a.pending_amount,
      'last_request_at',a.last_request_at)),'[]'::jsonb)
      FROM (SELECT currency_code,count(*)::bigint request_count,
        COALESCE(sum(amount_local) FILTER(WHERE status IN ('pending','processing')),0) pending_amount,
        max(created_at) last_request_at FROM public.withdrawal_requests GROUP BY currency_code) a),
    'rates_requiring_review',(SELECT count(*) FROM public.bl_currency_catalog c
      WHERE c.is_active AND c.rate_status='requires_review')
  );
END;
$$;
REVOKE ALL ON FUNCTION public.admin_get_currency_configuration() FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.admin_get_currency_configuration() TO authenticated;
COMMIT;
