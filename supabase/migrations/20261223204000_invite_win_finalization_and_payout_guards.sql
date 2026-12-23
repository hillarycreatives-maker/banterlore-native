BEGIN;

CREATE OR REPLACE FUNCTION public.invite_win_pause_campaign(p_campaign_id uuid,p_pause boolean DEFAULT true)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE v_status text;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN
    RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501';
  END IF;
  UPDATE public.invite_win_campaigns
  SET status=CASE WHEN p_pause THEN 'paused' ELSE 'published' END,updated_at=now()
  WHERE id=p_campaign_id AND status IN ('published','paused')
  RETURNING status INTO v_status;
  IF NOT FOUND THEN RAISE EXCEPTION 'Campaign not found or cannot change status'; END IF;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),CASE WHEN p_pause THEN 'invite_win_paused' ELSE 'invite_win_resumed' END,
    'invite_win_campaign',p_campaign_id,'{}'::jsonb);
  RETURN jsonb_build_object('success',true,'campaign_id',p_campaign_id,'status',v_status);
END;
$$;

CREATE OR REPLACE FUNCTION public.expire_invite_win_campaigns()
RETURNS integer
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE v_count integer;
BEGIN
  UPDATE public.invite_win_campaigns
  SET status='completed',updated_at=now()
  WHERE status IN ('published','paused') AND ends_at<=now();
  GET DIAGNOSTICS v_count=ROW_COUNT;
  RETURN v_count;
END;
$$;

CREATE OR REPLACE FUNCTION public.invite_win_finalize_campaign(p_campaign_id uuid)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE v_campaign public.invite_win_campaigns%ROWTYPE; v_count integer;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN
    RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501';
  END IF;
  SELECT * INTO v_campaign FROM public.invite_win_campaigns WHERE id=p_campaign_id FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Campaign not found'; END IF;
  IF v_campaign.finalized_at IS NOT NULL THEN
    RAISE EXCEPTION 'Campaign winners have already been finalized';
  END IF;
  IF v_campaign.status='draft' OR now()<v_campaign.ends_at THEN
    RAISE EXCEPTION 'Campaign cannot be finalized before its 60-day period ends';
  END IF;
  WITH counts AS (
    SELECT inviter_user_id user_id,count(*)::integer referrals
    FROM public.invite_win_attributions
    WHERE campaign_id=p_campaign_id AND status='registered' AND credited_at IS NOT NULL
    GROUP BY inviter_user_id HAVING count(*)>=5
  ), ranked AS (
    SELECT user_id,referrals,rank() OVER(ORDER BY referrals DESC) competition_rank,
           count(*) OVER(PARTITION BY referrals) tied_users
    FROM counts
  ), prize_slots AS (
    SELECT (x->>'rank')::integer rank,(x->>'amount_kes')::numeric amount
    FROM jsonb_array_elements(v_campaign.prizes) x
  ), allocated AS (
    SELECT r.user_id,r.referrals,r.competition_rank,r.tied_users,
           COALESCE(sum(ps.amount),0) / r.tied_users AS prize_amount
    FROM ranked r LEFT JOIN prize_slots ps
      ON ps.rank>=r.competition_rank AND ps.rank<r.competition_rank+r.tied_users
    WHERE r.competition_rank<=5
    GROUP BY r.user_id,r.referrals,r.competition_rank,r.tied_users
  )
  INSERT INTO public.invite_win_winners(campaign_id,user_id,competition_rank,referrals_count,tied_users,prize_amount_kes,payout_status)
  SELECT p_campaign_id,user_id,competition_rank,referrals,tied_users,round(prize_amount,2),'pending'
  FROM allocated
  ON CONFLICT(campaign_id,user_id) DO UPDATE SET
    competition_rank=EXCLUDED.competition_rank,
    referrals_count=EXCLUDED.referrals_count,
    tied_users=EXCLUDED.tied_users,
    prize_amount_kes=EXCLUDED.prize_amount_kes;
  GET DIAGNOSTICS v_count=ROW_COUNT;
  UPDATE public.invite_win_campaigns
  SET status='completed',finalized_at=now(),updated_at=now()
  WHERE id=p_campaign_id AND finalized_at IS NULL;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),'invite_win_finalized','invite_win_campaign',p_campaign_id,
    jsonb_build_object('winner_records',v_count));
  RETURN jsonb_build_object('success',true,'campaign_id',p_campaign_id,'winner_records',v_count,'finalized_at',now());
END;
$$;

CREATE OR REPLACE FUNCTION public.invite_win_admin_set_payout(
  p_winner_id uuid,p_status text,p_reference text DEFAULT NULL
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE v_winner public.invite_win_winners%ROWTYPE;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN
    RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501';
  END IF;
  IF p_status NOT IN ('approved','paid','held','cancelled') THEN
    RAISE EXCEPTION 'Invalid payout status';
  END IF;
  SELECT * INTO v_winner FROM public.invite_win_winners WHERE id=p_winner_id FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Winner record not found'; END IF;
  IF EXISTS(SELECT 1 FROM public.invite_win_campaigns WHERE id=v_winner.campaign_id AND finalized_at IS NULL) THEN
    RAISE EXCEPTION 'Winner results must be finalized before payout';
  END IF;
  IF v_winner.payout_status='paid' THEN RAISE EXCEPTION 'A paid prize cannot be changed'; END IF;
  IF p_status='paid' AND v_winner.payout_status<>'approved' THEN
    RAISE EXCEPTION 'Approve the prize before recording payment';
  END IF;
  IF p_status='paid' AND NULLIF(trim(COALESCE(p_reference,'')),'') IS NULL THEN
    RAISE EXCEPTION 'A payment reference is required';
  END IF;
  UPDATE public.invite_win_winners SET payout_status=p_status,
    payout_reference=NULLIF(trim(p_reference),''),
    approved_by=CASE WHEN p_status IN ('approved','paid') THEN auth.uid() ELSE approved_by END,
    paid_at=CASE WHEN p_status='paid' THEN now() ELSE paid_at END
  WHERE id=p_winner_id;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),'invite_payout_'||p_status,'invite_win_winner',p_winner_id,
    jsonb_build_object('reference',NULLIF(trim(p_reference),'')));
  RETURN jsonb_build_object('success',true,'status',p_status);
END;
$$;

REVOKE ALL ON FUNCTION public.invite_win_pause_campaign(uuid,boolean) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.invite_win_pause_campaign(uuid,boolean) TO authenticated;
REVOKE ALL ON FUNCTION public.expire_invite_win_campaigns() FROM PUBLIC,anon,authenticated;
GRANT EXECUTE ON FUNCTION public.expire_invite_win_campaigns() TO service_role;
REVOKE ALL ON FUNCTION public.invite_win_finalize_campaign(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.invite_win_finalize_campaign(uuid) TO authenticated;
REVOKE ALL ON FUNCTION public.invite_win_admin_set_payout(uuid,text,text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.invite_win_admin_set_payout(uuid,text,text) TO authenticated;

COMMIT;