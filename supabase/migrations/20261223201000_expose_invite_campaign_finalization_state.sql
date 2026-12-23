CREATE OR REPLACE FUNCTION public.invite_win_get_dashboard()
RETURNS jsonb
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path TO ''
AS $function$
DECLARE
  v_uid uuid := auth.uid();
  v_campaign public.invite_win_campaigns%ROWTYPE;
  v_count integer := 0;
  v_rank integer;
  v_top jsonb := '[]'::jsonb;
  v_winners jsonb := '[]'::jsonb;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  SELECT * INTO v_campaign FROM public.invite_win_campaigns
  WHERE status='published' AND now()>=starts_at AND now()<ends_at
  ORDER BY starts_at DESC LIMIT 1;
  IF NOT FOUND THEN
    SELECT * INTO v_campaign FROM public.invite_win_campaigns
    WHERE status IN ('published','paused','completed')
    ORDER BY starts_at DESC NULLS LAST LIMIT 1;
  END IF;
  IF v_campaign.id IS NULL THEN
    RETURN jsonb_build_object('campaign',null,'referral_count',0,'target_referrals',5,'rank',null,'qualified',false,'leaderboard','[]'::jsonb,'winners','[]'::jsonb);
  END IF;
  SELECT count(*) INTO v_count FROM public.invite_win_attributions
  WHERE campaign_id=v_campaign.id AND inviter_user_id=v_uid
    AND status='registered' AND credited_at IS NOT NULL;
  WITH counts AS (
    SELECT a.inviter_user_id user_id,count(*)::integer referrals
    FROM public.invite_win_attributions a
    WHERE a.campaign_id=v_campaign.id AND a.status='registered' AND a.credited_at IS NOT NULL
    GROUP BY a.inviter_user_id
  ), ranked AS (
    SELECT c.user_id,c.referrals,rank() OVER(ORDER BY c.referrals DESC) competition_rank
    FROM counts c WHERE c.referrals>=5
  )
  SELECT competition_rank INTO v_rank FROM ranked WHERE user_id=v_uid;
  WITH counts AS (
    SELECT a.inviter_user_id user_id,count(*)::integer referrals
    FROM public.invite_win_attributions a
    WHERE a.campaign_id=v_campaign.id AND a.status='registered' AND a.credited_at IS NOT NULL
    GROUP BY a.inviter_user_id
  ), ranked AS (
    SELECT c.user_id,c.referrals,rank() OVER(ORDER BY c.referrals DESC) competition_rank
    FROM counts c WHERE c.referrals>=5
  )
  SELECT COALESCE(jsonb_agg(jsonb_build_object(
    'user_id',r.user_id,'username',p.username,
    'display_name',COALESCE(NULLIF(p.display_name,''),p.username,'BanterLore creator'),
    'avatar_url',p.avatar_url,'referrals',r.referrals,'rank',r.competition_rank
  ) ORDER BY r.competition_rank,r.user_id),'[]'::jsonb)
  INTO v_top
  FROM (SELECT * FROM ranked ORDER BY competition_rank,user_id LIMIT 100) r
  LEFT JOIN public.profiles p ON p.user_id=r.user_id;
  SELECT COALESCE(jsonb_agg(jsonb_build_object(
    'user_id',w.user_id,'rank',w.competition_rank,'referrals',w.referrals_count,
    'prize_kes',w.prize_amount_kes,'payout_status',w.payout_status
  ) ORDER BY w.competition_rank,w.user_id),'[]'::jsonb)
  INTO v_winners FROM public.invite_win_winners w
  WHERE w.campaign_id=v_campaign.id AND w.payout_status IN ('approved','paid');
  RETURN jsonb_build_object(
    'campaign',jsonb_build_object('id',v_campaign.id,'name',v_campaign.name,'status',v_campaign.status,
      'starts_at',v_campaign.starts_at,'ends_at',v_campaign.ends_at,'duration_days',v_campaign.duration_days,
      'referral_target',v_campaign.referral_target,'prize_pool_kes',v_campaign.prize_pool_kes,'prizes',v_campaign.prizes,
      'finalized_at',v_campaign.finalized_at),
    'referral_count',v_count,'target_referrals',5,'qualified',v_count>=5,'rank',v_rank,
    'leaderboard',v_top,'winners',v_winners
  );
END;
$function$;
REVOKE ALL ON FUNCTION public.invite_win_get_dashboard() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.invite_win_get_dashboard() TO authenticated;
