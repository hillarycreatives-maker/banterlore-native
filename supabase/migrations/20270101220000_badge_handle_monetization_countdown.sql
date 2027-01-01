-- BanterLore: badge handle warning + permanent-badge monetization countdown.
-- Additive/backward-compatible: existing keys kept, new keys added.
-- 1) get_my_verification_badge_status gains `monetization` (permanent-badge
--    30-day countdown to monetization eligibility; monthly/legacy stay on
--    the standard 100k/5k/50 criteria) and `handle_lock` (permanent handle
--    never changes, approved account transfer is the only exception).
-- 2) creator_get_earnings_summary entitlement gains countdown fields.
-- 3) Admin review lists gain handle/ID mismatch flags so the reviewer
--    checks the handle against the ID before approving a permanent badge.
-- No data is changed; legacy holders are untouched.

create or replace function public.bl_normalize_handle(p_text text)
returns text language sql immutable set search_path to '' as $$
  select nullif(regexp_replace(lower(coalesce(p_text,'')), '[^a-z0-9]', '', 'g'), '')
$$;
revoke all on function public.bl_normalize_handle(text) from public, anon, authenticated;

-- Review flags for one badge application. A flag is a prompt for the
-- super-admin to check the ID, never an automatic rejection: usernames
-- legitimately differ from legal names, but a permanent handle is locked
-- for good (approved account transfer excepted), so it must be checked.
create or replace function public.bl_badge_handle_review_flags(
  p_plan text, p_username_at_submission text, p_profile_username text,
  p_display_name_at_submission text, p_profile_display_name text,
  p_legal_name text, p_payment_name text, p_payment_name_match boolean)
returns jsonb language sql stable set search_path to '' as $$
  select jsonb_build_object(
    'permanent_handle_lock', coalesce(p_plan,'') = 'permanent',
    'username_changed_since_submission',
      public.bl_normalize_handle(p_username_at_submission) is distinct from
      public.bl_normalize_handle(p_profile_username),
    'display_name_changed_since_submission',
      nullif(btrim(coalesce(p_display_name_at_submission,'')),'') is distinct from
      nullif(btrim(coalesce(p_profile_display_name,'')),''),
    'handle_differs_from_legal_name',
      public.bl_normalize_handle(p_legal_name) is not null and
      public.bl_normalize_handle(coalesce(p_username_at_submission,p_profile_username))
        is distinct from public.bl_normalize_handle(p_legal_name),
    'payment_name_mismatch',
      nullif(btrim(coalesce(p_payment_name,'')),'') is not null
      and coalesce(p_payment_name_match,false) = false,
    'review_flags', coalesce((
      select jsonb_agg(f) from unnest(array_remove(array[
        case when coalesce(p_plan,'')='permanent'
          then 'permanent_handle_never_changes_check_id' end,
        case when public.bl_normalize_handle(p_username_at_submission) is distinct from
                  public.bl_normalize_handle(p_profile_username)
          then 'username_changed_since_submission' end,
        case when public.bl_normalize_handle(p_legal_name) is not null and
                  public.bl_normalize_handle(coalesce(p_username_at_submission,p_profile_username))
                    is distinct from public.bl_normalize_handle(p_legal_name)
          then 'handle_differs_from_legal_name' end,
        case when nullif(btrim(coalesce(p_payment_name,'')),'') is not null
                  and coalesce(p_payment_name_match,false)=false
          then 'payment_name_mismatch' end
      ], null)) as f), '[]'::jsonb)
  )
$$;
revoke all on function public.bl_badge_handle_review_flags(text,text,text,text,text,text,text,boolean)
  from public, anon, authenticated;

CREATE OR REPLACE FUNCTION public.get_my_verification_badge_status()
 RETURNS jsonb
 LANGUAGE plpgsql
 STABLE SECURITY DEFINER
 SET search_path TO ''
AS $function$
declare
  v_uid uuid := auth.uid();
  v_badge public.verification_badges%rowtype;
  v_found boolean;
  v_active boolean := false;
  v_status text := 'none';
  v_source text;
  v_tier text;
  v_profile_verified boolean := false;
  v_sub jsonb;
  v_renewal_mode text := 'none';
  v_app public.badge_identity_applications%rowtype;
  v_order public.badge_purchase_orders%rowtype;
  v_dashboard text;
  v_next text;
  v_wait_days integer := 30;
  v_ent public.creator_monetization_entitlements%rowtype;
  v_ent_found boolean := false;
  v_eligible_at timestamptz;
  v_monetization jsonb;
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;

  select * into v_badge from public.verification_badges where user_id = v_uid;
  v_found := found;
  select coalesce(is_verified,false) into v_profile_verified
  from public.profiles where user_id = v_uid;
  v_profile_verified := coalesce(v_profile_verified,false);
  select jsonb_build_object('status', s.status,
           'current_period_end', s.current_period_end,
           'cancel_at_period_end', s.cancel_at_period_end,
           'renewal_channel', s.renewal_channel)
    into v_sub
  from public.badge_subscriptions s where s.user_id = v_uid
  order by s.created_at desc nulls last limit 1;

  select * into v_app from public.badge_identity_applications
  where user_id = v_uid order by submitted_at desc limit 1;
  select * into v_order from public.badge_purchase_orders
  where user_id = v_uid
    and status in ('pending','initialized','paid_pending_identity',
                   'refund_pending','refund_failed')
    and (status not in ('pending','initialized') or reserved_until > now())
  order by created_at desc limit 1;

  if v_found then
    v_active := v_badge.status = 'active'
                and (v_badge.expires_at is null or v_badge.expires_at > now());
    v_status := case when v_active then 'active'
                     when v_badge.status = 'active' then 'expired'
                     else v_badge.status end;
    v_source := case
      when v_badge.purchase_order_id is not null then 'purchased'
      when v_badge.status = 'revoked'
           and v_badge.last_purchase_order_id is not null
           and v_badge.granted_by = v_uid then 'purchased'
      when v_badge.entitlement_type = 'admin'
           or (v_badge.granted_by is not null and v_badge.granted_by <> v_uid)
        then 'manual'
      else 'legacy' end;
    v_tier := case when v_badge.entitlement_type = 'monthly'
                   then 'monthly' else 'permanent' end;
    if v_active and v_tier = 'monthly' then
      v_renewal_mode := case
        when v_sub is not null and v_sub->>'status' in ('active','past_due')
             and coalesce(v_sub->>'renewal_channel','card') = 'card'
             and not coalesce((v_sub->>'cancel_at_period_end')::boolean,false)
          then 'automatic_subscription' else 'manual_after_expiry' end;
    end if;
  end if;

  if v_active then
    v_dashboard := 'active'; v_next := 'none';
  elsif v_app.status = 'resubmission_required' then
    v_dashboard := 'action_required'; v_next := 'upload_id_again';
  elsif v_order.status = 'paid_pending_identity' then
    v_dashboard := 'under_review'; v_next := 'wait_for_review';
  elsif v_order.status in ('refund_pending','refund_failed') then
    v_dashboard := 'action_required'; v_next := 'contact_support';
  elsif v_app.status = 'rejected' then
    v_dashboard := 'action_required'; v_next := 'submit_details';
  elsif v_order.id is not null then
    v_dashboard := 'awaiting_payment'; v_next := 'complete_payment';
  elsif v_app.status in ('pending','under_review','approved') then
    v_dashboard := 'awaiting_payment'; v_next := 'pay';
  elsif v_found and v_status in ('expired','revoked') then
    v_dashboard := v_status; v_next := 'submit_details';
  else
    v_dashboard := 'none'; v_next := 'submit_details';
  end if;

  -- Permanent-badge monetization countdown. Only an active permanent
  -- badge takes this pathway; monthly and legacy badges stay on the
  -- standard criteria. Eligible date is the entitlement unlock time
  -- when one exists, otherwise badge grant + the admin wait days.
  select coalesce(permanent_wait_days,30) into v_wait_days
  from public.bl_monetization_criteria limit 1;
  v_wait_days := coalesce(v_wait_days,30);
  select * into v_ent from public.creator_monetization_entitlements
  where user_id = v_uid;
  v_ent_found := found;
  if v_active and v_badge.entitlement_type = 'permanent' then
    v_eligible_at := coalesce(
      case when v_ent_found and v_ent.status <> 'revoked'
           then v_ent.unlocks_at end,
      v_badge.granted_at + make_interval(days => v_wait_days));
  end if;
  v_monetization := jsonb_build_object(
    'pathway', case
      when v_active and v_badge.entitlement_type = 'permanent'
        then 'permanent_verification'
      when v_active and v_badge.entitlement_type = 'monthly'
        then 'monthly_badge_standard_criteria'
      when v_active then 'legacy_badge_standard_criteria'
      else 'standard_criteria' end,
    'wait_days', v_wait_days,
    'badge_granted_at', case when v_found then v_badge.granted_at end,
    'starts_at', case when v_ent_found then v_ent.starts_at
                      when v_active and v_badge.entitlement_type='permanent'
                      then v_badge.granted_at end,
    'eligible_at', v_eligible_at,
    'days_elapsed', case when v_eligible_at is null then null else
      greatest(0, least(v_wait_days,
        floor(extract(epoch from (now() - (v_eligible_at - make_interval(days => v_wait_days))))/86400)::integer)) end,
    'days_remaining', case when v_eligible_at is null then null else
      greatest(0, ceil(extract(epoch from (v_eligible_at - now()))/86400)::integer) end,
    'progress_percent', case when v_eligible_at is null or v_wait_days <= 0 then null else
      greatest(0, least(100, round(100.0 *
        extract(epoch from (now() - (v_eligible_at - make_interval(days => v_wait_days))))
        / (v_wait_days*86400))::integer)) end,
    'countdown_complete', v_eligible_at is not null and now() >= v_eligible_at,
    'eligible_now', public.creator_is_monetized(v_uid),
    'entitlement_status', case when v_ent_found then v_ent.status end,
    'standard_criteria', (select jsonb_build_object(
        'min_organic_views_90d', min_organic_views_90d,
        'min_lifetime_followers', min_lifetime_followers,
        'min_subscribers_90d', min_subscribers_90d,
        'permanent_wait_days', permanent_wait_days)
      from public.bl_monetization_criteria limit 1)
  );

  return jsonb_build_object(
    'success', true, 'user_id', v_uid, 'active', v_active,
    'status', v_status, 'source', v_source, 'tier', v_tier,
    'entitlement_type', case when v_found then v_badge.entitlement_type end,
    'badge_type', case when v_found then v_badge.badge_type end,
    'granted_at', case when v_found then v_badge.granted_at end,
    'expires_at', case when v_found then v_badge.expires_at end,
    'is_verified', v_active, 'profile_is_verified', v_profile_verified,
    'can_purchase', v_dashboard in ('none','expired','revoked')
                    or (v_dashboard = 'awaiting_payment' and v_order.id is null)
                    or (v_dashboard = 'action_required'
                        and v_app.status in ('rejected','resubmission_required')),
    'can_pay', v_dashboard = 'awaiting_payment',
    'can_renew', false, 'renewal_mode', v_renewal_mode,
    'renewal_eligible_at',
      case when v_active and v_tier = 'monthly' then v_badge.expires_at end,
    'purchase_block_code', case
      when v_active then 'already_verified_active_badge'
      when v_dashboard = 'under_review' then 'under_review' end,
    'purchase_block_reason', case
      when v_active then 'You already have an active verification badge'
      when v_dashboard = 'under_review'
        then 'Your payment was received and your verification is under review' end,
    'subscription', v_sub,
    'monetization', v_monetization,
    'handle_lock', jsonb_build_object(
      'permanent_handle_never_changes', true,
      'account_transfer_exception', true,
      'warning', 'Your username/handle should match the name on your ID. '
        || 'With a permanent badge your handle never changes — the only '
        || 'exception is an approved account transfer with a new ID review. '
        || 'Check your username in Settings before you buy or upload your ID.'),
    'dashboard_state', v_dashboard, 'next_action', v_next,
    'application', case when v_app.id is null then null else jsonb_build_object(
      'application_id', v_app.id, 'status', v_app.status,
      'requested_plan', v_app.requested_plan,
      'display_name', v_app.display_name_at_submission,
      'username', v_app.username_at_submission,
      'reviewer_notes', v_app.reviewer_notes,
      'submitted_at', v_app.submitted_at, 'reviewed_at', v_app.reviewed_at)
      end,
    'order', case when v_order.id is null then null else jsonb_build_object(
      'order_id', v_order.id, 'status', v_order.status,
      'plan', v_order.plan, 'amount_kes', v_order.amount_kes,
      'currency', v_order.currency, 'renewal_channel', v_order.renewal_channel,
      'checkout_url', v_order.checkout_url, 'paid_at', v_order.paid_at,
      'reserved_until', v_order.reserved_until) end
  );
end $function$;

CREATE OR REPLACE FUNCTION public.creator_get_earnings_summary()
 RETURNS jsonb
 LANGUAGE plpgsql
 STABLE SECURITY DEFINER
 SET search_path TO ''
AS $function$
DECLARE
  v_uid uuid:=auth.uid(); v_country text; v_currency text:='USD'; v_symbol text:='$';
  v_rate numeric:=1; v_rate_id uuid; v_unlocked boolean:=false; v_minimum numeric;
  v_total numeric:=0; v_post numeric:=0; v_live numeric:=0; v_sub numeric:=0; v_song numeric:=0; v_content numeric:=0;
  v_invite numeric:=0; v_pending numeric:=0; v_completed numeric:=0; v_withdrawable numeric:=0; v_locked numeric:=0;
  v_artist_claimed boolean:=false; v_entitlement jsonb:='{}'::jsonb;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  SELECT COALESCE(w.display_country_code,p.country_code),COALESCE(w.display_currency_code,cc.currency_code,'USD')
  INTO v_country,v_currency
  FROM public.profiles p
  LEFT JOIN public.creator_wallet_preferences w ON w.user_id=p.user_id
  LEFT JOIN public.bl_country_currency cc ON cc.country_code=COALESCE(w.display_country_code,p.country_code)
  WHERE p.user_id=v_uid OR p.id=v_uid ORDER BY CASE WHEN p.user_id=v_uid THEN 0 ELSE 1 END LIMIT 1;
  v_currency:=COALESCE(v_currency,'USD');
  SELECT symbol INTO v_symbol FROM public.bl_currency_catalog WHERE currency_code=v_currency AND is_active;
  SELECT id,configured_rate INTO v_rate_id,v_rate FROM public.bl_exchange_rates r
  JOIN public.bl_currency_catalog c ON c.currency_code=r.currency_code AND c.is_active
  WHERE r.currency_code=v_currency AND r.is_active AND r.effective_at<=now()
  ORDER BY r.effective_at DESC LIMIT 1;
  IF v_currency='USD' THEN v_rate:=1; END IF;
  v_unlocked:=public.creator_is_monetized(v_uid);
  SELECT EXISTS(SELECT 1 FROM public.profiles p WHERE p.user_id=v_uid AND p.is_artist IS TRUE AND NULLIF(p.apple_music_artist_id,'') IS NOT NULL)
  INTO v_artist_claimed;
  SELECT jsonb_build_object('pathway',e.pathway,'starts_at',e.starts_at,'unlocks_at',e.unlocks_at,
    'eligible_at',e.unlocks_at,
    'wait_days',GREATEST(0,ceil(extract(epoch from (e.unlocks_at-e.starts_at))/86400)::integer),
    'days_elapsed',GREATEST(0,floor(extract(epoch from (now()-e.starts_at))/86400)::integer),
    'days_remaining',GREATEST(0,ceil(extract(epoch from (e.unlocks_at-now()))/86400)::integer),
    'countdown_complete',now()>=e.unlocks_at,
    'status',CASE WHEN e.status='revoked' THEN 'revoked' WHEN now()>=e.unlocks_at THEN 'unlocked' ELSE 'waiting' END)
  INTO v_entitlement FROM public.creator_monetization_entitlements e WHERE e.user_id=v_uid;
  SELECT
    COALESCE(SUM(usd_amount),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='post_video_gift'),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='livestream_gift'),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='creator_subscription'),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='song_unlock'),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='content_monetization'),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='invite_prize'),0)
  INTO v_total,v_post,v_live,v_sub,v_song,v_content,v_invite
  FROM public.creator_earnings_ledger WHERE creator_id=v_uid AND transaction_status='confirmed';
  SELECT COALESCE(SUM(amount_usd) FILTER(WHERE status IN ('pending','processing')),0),
    COALESCE(SUM(amount_usd) FILTER(WHERE status='completed'),0)
  INTO v_pending,v_completed FROM public.withdrawal_requests WHERE user_id=v_uid;
  v_locked:=CASE WHEN v_unlocked THEN 0 ELSE v_total END;
  v_withdrawable:=CASE WHEN v_unlocked THEN GREATEST(v_total-v_pending-v_completed,0) ELSE 0 END;
  IF v_rate IS NOT NULL THEN
    SELECT minimum_withdrawal INTO v_minimum FROM public.bl_withdrawal_country_settings WHERE country_code=v_country;
    IF NOT FOUND THEN v_minimum:=10*v_rate; END IF;
  END IF;
  RETURN jsonb_build_object(
    'currency_code',v_currency,'currency_symbol',COALESCE(v_symbol,v_currency),'country_code',v_country,
    'exchange_rate',v_rate,'exchange_rate_id',v_rate_id,'rate_available',v_rate IS NOT NULL,
    'minimum_withdrawal',v_minimum,
    'total_earned',CASE WHEN v_rate IS NULL THEN NULL ELSE round(v_total*v_rate,8) END,
    'locked_balance',CASE WHEN v_rate IS NULL THEN NULL ELSE round(v_locked*v_rate,8) END,
    'withdrawable_balance',CASE WHEN v_rate IS NULL THEN NULL ELSE round(v_withdrawable*v_rate,8) END,
    'pending_withdrawal',CASE WHEN v_rate IS NULL THEN NULL ELSE round(v_pending*v_rate,8) END,
    'completed_withdrawals',CASE WHEN v_rate IS NULL THEN NULL ELSE round(v_completed*v_rate,8) END,
    'post_video_gifts',CASE WHEN v_rate IS NULL THEN NULL ELSE round(v_post*v_rate,8) END,
    'livestream_gifts',CASE WHEN v_rate IS NULL THEN NULL ELSE round(v_live*v_rate,8) END,
    'creator_subscriptions',CASE WHEN v_rate IS NULL THEN NULL ELSE round(v_sub*v_rate,8) END,
    'song_unlocks',CASE WHEN v_artist_claimed AND v_rate IS NOT NULL THEN round(v_song*v_rate,8) ELSE NULL END,
    'content_monetization',CASE WHEN v_rate IS NULL THEN NULL ELSE round(v_content*v_rate,8) END,
    'invite_prizes',CASE WHEN v_rate IS NULL THEN NULL ELSE round(v_invite*v_rate,8) END,
    'artist_profile_claimed',v_artist_claimed,'monetization_unlocked',v_unlocked,
    'withdrawals_locked',NOT v_unlocked OR v_rate IS NULL,'entitlement',COALESCE(v_entitlement,'{}'::jsonb)
  );
END;
$function$;

CREATE OR REPLACE FUNCTION public.badge_admin_list_purchase_reviews(p_status text DEFAULT NULL::text, p_limit integer DEFAULT 50, p_offset integer DEFAULT 0)
 RETURNS jsonb
 LANGUAGE plpgsql
 STABLE SECURITY DEFINER
 SET search_path TO 'public', 'pg_temp'
AS $function$
declare v_rows jsonb; v_total integer;
begin
  perform public.bl_require_super_admin();
  select count(*) into v_total from public.badge_identity_applications a
  where p_status is null or a.status = p_status;
  select coalesce(jsonb_agg(to_jsonb(r) order by r.submitted_at desc),'[]'::jsonb)
  into v_rows from (
    select a.id as application_id, a.user_id, a.status, a.requested_plan,
      a.display_name_at_submission, a.username_at_submission,
      p.display_name as profile_display_name, p.username as profile_username,
      a.legal_name, a.date_of_birth, a.id_document_type, a.id_document_key,
      a.payment_name, a.payment_name_match,
      a.payment_identity_verified_by_admin,
      a.reviewer_notes, a.submitted_at, a.reviewed_at,
      o.id as order_id, o.status as order_status, o.plan as order_plan,
      o.amount_kes, o.currency, o.renewal_channel, o.paid_at,
      o.payment_legal_name, o.created_at as order_created_at,
      public.bl_badge_handle_review_flags(a.requested_plan,
        a.username_at_submission, p.username,
        a.display_name_at_submission, p.display_name,
        a.legal_name, a.payment_name, a.payment_name_match) as handle_review
    from public.badge_identity_applications a
    left join public.profiles p on p.user_id = a.user_id
    left join lateral (
      select * from public.badge_purchase_orders
      where identity_application_id = a.id
         or (identity_application_id is null and user_id = a.user_id
             and plan = a.requested_plan)
      order by created_at desc limit 1
    ) o on true
    where p_status is null or a.status = p_status
    order by a.submitted_at desc
    limit least(greatest(coalesce(p_limit,50),1),200)
    offset greatest(coalesce(p_offset,0),0)
  ) r;
  return jsonb_build_object('success', true, 'total', v_total,
    'limit', least(greatest(coalesce(p_limit,50),1),200),
    'offset', greatest(coalesce(p_offset,0),0), 'rows', v_rows);
end $function$;

CREATE OR REPLACE FUNCTION public.badge_admin_get_sales_overview()
 RETURNS jsonb
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public', 'pg_temp'
AS $function$
DECLARE
  v_uid uuid:=auth.uid();
  v_limit integer;
  v_sold integer;
  v_reserved integer;
BEGIN
  PERFORM public.bl_require_super_admin();
  SELECT permanent_inventory_limit INTO v_limit FROM public.badge_pricing_settings WHERE id=true;
  SELECT count(*) FILTER (WHERE status IN ('paid_pending_identity','active')),
         count(*) FILTER (WHERE status IN ('pending','initialized') AND reserved_until>now())
  INTO v_sold,v_reserved FROM public.badge_purchase_orders WHERE plan='permanent';

  RETURN jsonb_build_object(
    'pricing',COALESCE((SELECT to_jsonb(x) FROM (
      SELECT permanent_price_kes,permanent_enabled,permanent_inventory_limit,
        monthly_price_kes,monthly_enabled FROM public.badge_pricing_settings WHERE id=true
    ) x),'{}'::jsonb),
    'applications',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.submitted_at ASC) FROM (
      SELECT a.id,a.user_id,p.username,p.display_name,a.legal_name,a.date_of_birth,
        a.handle_at_submission,a.requested_plan,a.payment_name,a.payment_name_match,
        a.payment_identity_verified_by_admin,a.id_document_type,a.id_document_key,
        a.status,a.submitted_at,a.reviewer_notes,
        a.display_name_at_submission,a.username_at_submission,
        public.bl_badge_handle_review_flags(a.requested_plan,
          a.username_at_submission,p.username,
          a.display_name_at_submission,p.display_name,
          a.legal_name,a.payment_name,a.payment_name_match) AS handle_review
      FROM public.badge_identity_applications a LEFT JOIN public.profiles p ON p.user_id=a.user_id
      WHERE a.status IN ('pending','under_review','resubmission_required')
      ORDER BY a.submitted_at ASC LIMIT 200
    ) x),'[]'::jsonb),
    'payment_identity_reviews',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.paid_at ASC) FROM (
      SELECT a.id AS application_id,o.id AS order_id,o.user_id,p.username,p.display_name,
        a.legal_name,a.payment_name,a.payment_name_match,a.id_document_type,a.id_document_key,
        o.plan,o.amount_kes,o.paid_at,
        a.display_name_at_submission,a.username_at_submission,a.requested_plan,
        public.bl_badge_handle_review_flags(a.requested_plan,
          a.username_at_submission,p.username,
          a.display_name_at_submission,p.display_name,
          a.legal_name,a.payment_name,a.payment_name_match) AS handle_review
      FROM public.badge_identity_applications a
      JOIN public.badge_purchase_orders o ON o.user_id=a.user_id
        AND o.plan=a.requested_plan AND o.status='paid_pending_identity'
      LEFT JOIN public.profiles p ON p.user_id=o.user_id
      WHERE a.status='approved' AND a.payment_identity_verified_by_admin=false
      ORDER BY o.paid_at ASC LIMIT 100
    ) x),'[]'::jsonb),
    'orders',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.created_at DESC) FROM (
      SELECT o.id,o.user_id,p.username,o.plan,o.amount_kes,o.currency,o.status,
        o.renewal_channel,o.paystack_reference,o.paystack_transaction_id,o.created_at,o.paid_at
      FROM public.badge_purchase_orders o LEFT JOIN public.profiles p ON p.user_id=o.user_id
      ORDER BY o.created_at DESC LIMIT 100
    ) x),'[]'::jsonb),
    'subscriptions',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.created_at DESC) FROM (
      SELECT s.id,s.user_id,p.username,s.order_id,s.status,s.renewal_channel,
        s.current_period_start,s.current_period_end,s.cancel_at_period_end,
        s.last_charge_at,s.next_payment_at,s.created_at
      FROM public.badge_subscriptions s LEFT JOIN public.profiles p ON p.user_id=s.user_id
      ORDER BY s.created_at DESC LIMIT 100
    ) x),'[]'::jsonb),
    'payments',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.paid_at DESC NULLS LAST) FROM (
      SELECT b.id,b.user_id,p.username,b.order_id,b.amount_kes,b.currency,
        b.status,b.paid_at,b.paystack_reference,b.created_at
      FROM public.badge_subscription_payments b LEFT JOIN public.profiles p ON p.user_id=b.user_id
      ORDER BY b.paid_at DESC NULLS LAST LIMIT 100
    ) x),'[]'::jsonb),
    'refunds',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.updated_at DESC) FROM (
      SELECT r.id,r.order_id,r.user_id,p.username,r.paystack_transaction_id,
        r.paystack_reference,r.amount_kes,r.currency,r.reason,r.status,
        r.paystack_refund_reference,r.updated_at
      FROM public.badge_refund_records r LEFT JOIN public.profiles p ON p.user_id=r.user_id
      ORDER BY r.updated_at DESC LIMIT 100
    ) x),'[]'::jsonb),
    'onboarding',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.submitted_at ASC NULLS LAST) FROM (
      SELECT r.id,r.user_id,p.username,p.display_name,r.status,r.starts_at,r.ends_at,
        r.original_content_declared,r.watermark_free_declared,r.ai_generated_content_declared,
        r.ai_content_details,r.submitted_at,r.reviewer_notes,r.monetization_eligible_at
      FROM public.creator_onboarding_reviews r LEFT JOIN public.profiles p ON p.user_id=r.user_id
      WHERE r.status IN ('submitted','under_review','completed','rejected')
      ORDER BY r.submitted_at ASC NULLS LAST LIMIT 200
    ) x),'[]'::jsonb),
    'monetization',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.submitted_at ASC) FROM (
      SELECT m.id,m.user_id,p.username,p.display_name,m.pathway,m.status,
        m.eligibility_snapshot,m.applicant_notes,m.reviewer_notes,m.submitted_at
      FROM public.creator_monetization_applications m LEFT JOIN public.profiles p ON p.user_id=m.user_id
      WHERE m.status IN ('pending','under_review')
      ORDER BY m.submitted_at ASC LIMIT 200
    ) x),'[]'::jsonb),
    'holders',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.granted_at DESC NULLS LAST) FROM (
      SELECT b.id,b.user_id,p.username,p.display_name,p.avatar_url,
        CASE WHEN b.purchase_order_id IS NOT NULL THEN 'purchased'
             WHEN b.granted_by IS NOT NULL THEN 'admin_granted'
             ELSE 'legacy_unknown' END AS source,
        COALESCE(b.entitlement_type,'legacy') AS entitlement_type,
        b.granted_at,b.expires_at,
        (b.expires_at IS NULL OR b.expires_at>now()) AS is_active,
        b.purchase_order_id,b.notes
      FROM public.verification_badges b
      LEFT JOIN public.profiles p ON p.user_id=b.user_id
      ORDER BY b.granted_at DESC NULLS LAST LIMIT 1000
    ) x),'[]'::jsonb),
    'buyers',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.paid_at DESC NULLS LAST) FROM (
      SELECT o.id AS order_id,o.user_id,p.username,p.display_name,p.avatar_url,
        o.plan,o.amount_kes,o.currency,o.status,o.paid_at,o.created_at,
        (b.id IS NOT NULL) AS badge_active,
        b.entitlement_type,b.expires_at
      FROM public.badge_purchase_orders o
      LEFT JOIN public.profiles p ON p.user_id=o.user_id
      LEFT JOIN public.verification_badges b
        ON b.purchase_order_id=o.id AND (b.expires_at IS NULL OR b.expires_at>now())
      WHERE o.status IN ('paid_pending_identity','active')
      ORDER BY o.paid_at DESC NULLS LAST LIMIT 500
    ) x),'[]'::jsonb),
    'summary',jsonb_build_object(
      'orders_total',(SELECT count(*) FROM public.badge_purchase_orders),
      'orders_paid',(SELECT count(*) FROM public.badge_purchase_orders WHERE status IN ('paid_pending_identity','active')),
      'subscriptions_active',(SELECT count(*) FROM public.badge_subscriptions WHERE status='active'),
      'payments_total',(SELECT count(*) FROM public.badge_subscription_payments),
      'refunds_pending',(SELECT count(*) FROM public.badge_refund_records WHERE status='pending'),
      'refunds_failed',(SELECT count(*) FROM public.badge_refund_records WHERE status='failed'),
      'permanent_sold',COALESCE(v_sold,0),
      'permanent_reserved',COALESCE(v_reserved,0),
      'permanent_remaining',GREATEST(0,COALESCE(v_limit,1000)-COALESCE(v_sold,0)-COALESCE(v_reserved,0)),
      'pending_identity_reviews',(SELECT count(*) FROM public.badge_identity_applications WHERE status IN ('pending','under_review','resubmission_required')),
      'pending_payment_identity_reviews',(SELECT count(*) FROM public.badge_purchase_orders WHERE status='paid_pending_identity'),
      'pending_monetization_reviews',(SELECT count(*) FROM public.creator_monetization_applications WHERE status IN ('pending','under_review')),
      'holders_total',(SELECT count(*) FROM public.verification_badges),
      'holders_active',(SELECT count(*) FROM public.verification_badges WHERE expires_at IS NULL OR expires_at>now()),
      'holders_purchased',(SELECT count(*) FROM public.verification_badges WHERE purchase_order_id IS NOT NULL),
      'holders_admin_granted',(SELECT count(*) FROM public.verification_badges WHERE purchase_order_id IS NULL AND granted_by IS NOT NULL),
      'holders_legacy_unknown',(SELECT count(*) FROM public.verification_badges WHERE purchase_order_id IS NULL AND granted_by IS NULL),
      'holders_monthly',(SELECT count(*) FROM public.verification_badges WHERE entitlement_type='monthly'),
      'holders_permanent',(SELECT count(*) FROM public.verification_badges WHERE entitlement_type='permanent'),
      'holders_legacy',(SELECT count(*) FROM public.verification_badges WHERE COALESCE(entitlement_type,'legacy')='legacy')
    )
  );
END;
$function$;
