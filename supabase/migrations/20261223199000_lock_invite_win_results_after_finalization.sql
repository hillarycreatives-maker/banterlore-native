BEGIN;
ALTER TABLE public.invite_win_campaigns ADD COLUMN IF NOT EXISTS finalized_at timestamptz;

CREATE OR REPLACE FUNCTION public.invite_win_admin_review_attribution(p_attribution_id uuid,p_decision text,p_reason text DEFAULT NULL)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_campaign_id uuid;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501'; END IF;
  IF p_decision NOT IN ('under_review','rejected') THEN RAISE EXCEPTION 'Invalid attribution decision'; END IF;
  SELECT campaign_id INTO v_campaign_id FROM public.invite_win_attributions WHERE id=p_attribution_id FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Attribution not found'; END IF;
  IF EXISTS(SELECT 1 FROM public.invite_win_campaigns WHERE id=v_campaign_id AND finalized_at IS NOT NULL) THEN
    RAISE EXCEPTION 'Winner results are finalized; referral decisions are locked';
  END IF;
  UPDATE public.invite_win_attributions SET status=p_decision,rejection_reason=p_reason,updated_at=now()
  WHERE id=p_attribution_id AND status IN ('installed','registered','under_review');
  IF NOT FOUND THEN RAISE EXCEPTION 'Attribution not found or already finalized'; END IF;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),'invite_attribution_'||p_decision,'invite_win_attribution',p_attribution_id,jsonb_build_object('reason',p_reason));
  RETURN jsonb_build_object('success',true,'status',p_decision);
END;
$$;
REVOKE ALL ON FUNCTION public.invite_win_admin_review_attribution(uuid,text,text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.invite_win_admin_review_attribution(uuid,text,text) TO authenticated;

CREATE OR REPLACE FUNCTION public.invite_win_admin_restore_attribution(p_attribution_id uuid)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_campaign_id uuid;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501'; END IF;
  SELECT campaign_id INTO v_campaign_id FROM public.invite_win_attributions WHERE id=p_attribution_id FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Attribution not found'; END IF;
  IF EXISTS(SELECT 1 FROM public.invite_win_campaigns WHERE id=v_campaign_id AND finalized_at IS NOT NULL) THEN
    RAISE EXCEPTION 'Winner results are finalized; referral decisions are locked';
  END IF;
  UPDATE public.invite_win_attributions SET status='registered',rejection_reason=NULL,updated_at=now()
  WHERE id=p_attribution_id AND status='under_review' AND invitee_user_id IS NOT NULL AND credited_at IS NOT NULL;
  IF NOT FOUND THEN RAISE EXCEPTION 'Under-review registered attribution not found'; END IF;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),'invite_attribution_restored','invite_win_attribution',p_attribution_id,'{}'::jsonb);
  RETURN jsonb_build_object('success',true,'status','registered');
END;
$$;
REVOKE ALL ON FUNCTION public.invite_win_admin_restore_attribution(uuid) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.invite_win_admin_restore_attribution(uuid) TO authenticated;

CREATE OR REPLACE FUNCTION public.invite_win_finalize_campaign(p_campaign_id uuid)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_campaign public.invite_win_campaigns%ROWTYPE;v_count integer;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501'; END IF;
  SELECT * INTO v_campaign FROM public.invite_win_campaigns WHERE id=p_campaign_id FOR UPDATE;
  IF NOT FOUND OR v_campaign.status<>'completed' OR v_campaign.ends_at IS NULL OR now()<v_campaign.ends_at THEN
    RAISE EXCEPTION 'Only a completed 60-day campaign can be finalized';
  END IF;
  IF v_campaign.finalized_at IS NOT NULL THEN RAISE EXCEPTION 'This campaign has already been finalized'; END IF;
  IF EXISTS(SELECT 1 FROM public.invite_win_attributions WHERE campaign_id=p_campaign_id AND status='under_review') THEN
    RAISE EXCEPTION 'Resolve all under-review referrals before finalizing winners';
  END IF;
  WITH counts AS (
    SELECT inviter_user_id user_id,count(*)::integer referrals FROM public.invite_win_attributions
    WHERE campaign_id=p_campaign_id AND status='registered' AND credited_at IS NOT NULL
    GROUP BY inviter_user_id HAVING count(*)>=5
  ), ranked AS (
    SELECT user_id,referrals,rank() OVER(ORDER BY referrals DESC) competition_rank,
      count(*) OVER(PARTITION BY referrals) tied_users FROM counts
  ), slots AS (
    SELECT (x->>'rank')::integer rank,(x->>'amount_kes')::numeric amount
    FROM jsonb_array_elements(v_campaign.prizes) x
  ), allocated AS (
    SELECT r.user_id,r.referrals,r.competition_rank,r.tied_users,
      COALESCE(sum(s.amount),0)/r.tied_users prize_amount
    FROM ranked r LEFT JOIN slots s ON s.rank>=r.competition_rank AND s.rank<r.competition_rank+r.tied_users
    WHERE r.competition_rank<=5 GROUP BY r.user_id,r.referrals,r.competition_rank,r.tied_users
  )
  INSERT INTO public.invite_win_winners(campaign_id,user_id,competition_rank,referrals_count,tied_users,prize_amount_kes,payout_status)
  SELECT p_campaign_id,user_id,competition_rank,referrals,tied_users,round(prize_amount,2),'pending' FROM allocated;
  GET DIAGNOSTICS v_count=ROW_COUNT;
  UPDATE public.invite_win_campaigns SET finalized_at=now(),updated_at=now() WHERE id=p_campaign_id;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),'invite_win_finalized','invite_win_campaign',p_campaign_id,jsonb_build_object('winner_records',v_count));
  RETURN jsonb_build_object('success',true,'campaign_id',p_campaign_id,'winner_records',v_count,'finalized_at',now());
END;
$$;
REVOKE ALL ON FUNCTION public.invite_win_finalize_campaign(uuid) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.invite_win_finalize_campaign(uuid) TO authenticated;
COMMIT;