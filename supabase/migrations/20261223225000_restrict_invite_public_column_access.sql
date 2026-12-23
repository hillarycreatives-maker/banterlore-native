BEGIN;

-- Public campaign cards and winner lists do not need administrator identity or payout references.
REVOKE SELECT ON TABLE public.invite_win_campaigns FROM anon, authenticated;
GRANT SELECT (
  id,name,status,duration_days,referral_target,prize_pool_kes,prizes,
  starts_at,ends_at,created_at,updated_at,finalized_at
) ON TABLE public.invite_win_campaigns TO anon, authenticated;

REVOKE SELECT ON TABLE public.invite_win_winners FROM anon, authenticated;
GRANT SELECT (
  id,campaign_id,user_id,competition_rank,referrals_count,tied_users,
  prize_amount_kes,payout_status,paid_at,created_at
) ON TABLE public.invite_win_winners TO anon, authenticated;

-- Referral device, install, integrity and hashed-IP evidence is accessed through admin-only RPCs.
REVOKE SELECT ON TABLE public.invite_win_attributions FROM anon, authenticated;

COMMIT;