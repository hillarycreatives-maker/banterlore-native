-- BanterLore badge dashboard state (backend, prepared 2027-01-01, NOT deployed)
-- Project: yjninmwqalgwkqbqythw
--
-- Problem: the dashboard has no canonical own-badge state. Live has
-- profiles.is_verified + a publicly-readable verification_badges table,
-- but no RPC that says, for the signed-in user: active? source
-- (legacy/manual/purchased)? tier (monthly/permanent)? expiry? may I buy?
-- And badge_create_purchase_order only blocked re-buy when a *permanent*
-- entitlement row existed (any status), so the 11 active legacy holders
-- (and manual/monthly holders without a live subscription) could buy a
-- duplicate badge, while a revoked permanent holder could never re-buy.
--
-- This migration, idempotently:
--   1. Adds public.get_my_verification_badge_status() (auth.uid() only,
--      no user-id parameter to probe with).
--   2. Replaces badge_create_purchase_order(text,text) with the live body
--      plus a fail-closed active-badge guard (structured
--      code='already_verified_active_badge') and a per-user advisory
--      lock; removes the overbroad permanent-row check it supersedes.
--      The 1-arg wrapper already delegates to the 2-arg function.
--   3. Adds a BEFORE INSERT trigger on badge_purchase_orders as a
--      backstop for any other order-creation path (e.g. a future Edge
--      init inserting directly): active badge or another live checkout
--      for the same user raises instead of inserting.
--
-- Renewal decision (fail-closed): while a badge is active, NO new
-- purchase order is created for either plan, including monthly near
-- expiry. Card monthly renews via the existing Paystack subscription
-- webhook (badge_apply_verified_subscription_payment, no new order).
-- Manual-channel (mpesa_manual) monthly users buy again after expiry.
-- A near-expiry manual renewal that stacks onto expires_at needs an
-- explicit renewal order type first; do not just relax this guard.
--
-- Apply order: after 20270101190000_verify_both_backend.sql (live already
-- has verification_badges.status/badge_type, admin grant/revoke RPCs).
-- Safe to re-run: every object is CREATE OR REPLACE / DROP+CREATE, and
-- the preflight accepts both the pre- and post-migration function body.

begin;

-- ---------------------------------------------------------------- preflight
do $$
declare
  v_missing text;
  v_def text;
begin
  select string_agg(t || '.' || c, ', ')
    into v_missing
  from (values
    ('verification_badges','user_id'), ('verification_badges','status'),
    ('verification_badges','entitlement_type'),
    ('verification_badges','badge_type'),
    ('verification_badges','expires_at'),
    ('verification_badges','granted_by'),
    ('verification_badges','granted_at'),
    ('verification_badges','purchase_order_id'),
    ('verification_badges','last_purchase_order_id'),
    ('profiles','user_id'), ('profiles','is_verified'),
    ('badge_purchase_orders','user_id'), ('badge_purchase_orders','plan'),
    ('badge_purchase_orders','status'),
    ('badge_purchase_orders','reserved_until'),
    ('badge_subscriptions','user_id'), ('badge_subscriptions','status'),
    ('badge_subscriptions','current_period_end'),
    ('badge_subscriptions','cancel_at_period_end'),
    ('badge_subscriptions','renewal_channel')
  ) as req(t, c)
  where not exists (
    select 1 from information_schema.columns col
    where col.table_schema = 'public'
      and col.table_name = req.t and col.column_name = req.c);
  if v_missing is not null then
    raise exception 'badge dashboard state: missing columns %', v_missing;
  end if;

  select pg_get_functiondef(p.oid) into v_def
  from pg_proc p join pg_namespace n on n.oid = p.pronamespace
  where n.nspname = 'public'
    and p.proname = 'badge_create_purchase_order'
    and pg_get_function_identity_arguments(p.oid)
        = 'p_plan text, p_renewal_channel text';
  if v_def is null then
    raise exception 'badge dashboard state: badge_create_purchase_order(text,text) not found';
  end if;
  -- Refuse to overwrite a body we have not reviewed. The first marker is
  -- the live body inspected 2027-01-01; the second is this migration's
  -- own output (idempotent re-run).
  if position('A permanent verification badge is already active' in v_def) = 0
     and position('already_verified_active_badge' in v_def) = 0 then
    raise exception 'badge dashboard state: badge_create_purchase_order body has drifted from the reviewed live version; re-inspect before applying';
  end if;
end $$;

-- ------------------------------------------------- 1. own-badge status RPC
-- Source mapping (order matters: paid badges have granted_by = the buyer
-- themself, set by badge_apply_verified_payment / set_paid_badge_grantor):
--   purchased  purchase_order_id is not null; or a revoked row whose
--              last_purchase_order_id is set and granted_by = the user
--              (admin revoke nulls purchase_order_id, keeps the last one)
--   manual     granted_by is another user, or entitlement_type = 'admin'
--   legacy     neither (the 11 pre-existing holders)
-- Tier mapping: entitlement_type 'monthly' -> 'monthly'; 'permanent',
-- 'legacy' and 'admin' have no expiry -> 'permanent'. The raw
-- entitlement_type is returned too, so the UI never has to guess.
-- Active = status 'active' AND (expires_at is null OR expires_at > now()).
-- The badge row is canonical; profile_is_verified is reported alongside
-- (trg_sync_profile_is_verified keeps them in step) for diagnostics.
create or replace function public.get_my_verification_badge_status()
returns jsonb
language plpgsql
stable
security definer
set search_path to ''
as $function$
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
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;

  select * into v_badge
  from public.verification_badges
  where user_id = v_uid;
  v_found := found;

  select coalesce(is_verified, false) into v_profile_verified
  from public.profiles
  where user_id = v_uid;
  v_profile_verified := coalesce(v_profile_verified, false);

  select jsonb_build_object(
           'status', s.status,
           'current_period_end', s.current_period_end,
           'cancel_at_period_end', s.cancel_at_period_end,
           'renewal_channel', s.renewal_channel)
    into v_sub
  from public.badge_subscriptions s
  where s.user_id = v_uid
  order by s.created_at desc nulls last
  limit 1;

  if v_found then
    v_active := v_badge.status = 'active'
                and (v_badge.expires_at is null or v_badge.expires_at > now());
    v_status := case
                  when v_active then 'active'
                  when v_badge.status = 'active' then 'expired'  -- past expires_at, expire job not run yet
                  else v_badge.status
                end;
    v_source := case
                  when v_badge.purchase_order_id is not null then 'purchased'
                  when v_badge.status = 'revoked'
                       and v_badge.last_purchase_order_id is not null
                       and v_badge.granted_by = v_uid then 'purchased'
                  when v_badge.entitlement_type = 'admin'
                       or (v_badge.granted_by is not null
                           and v_badge.granted_by <> v_uid) then 'manual'
                  else 'legacy'
                end;
    v_tier := case when v_badge.entitlement_type = 'monthly'
                   then 'monthly' else 'permanent' end;
    if v_active and v_tier = 'monthly' then
      v_renewal_mode := case
        when v_sub is not null
             and v_sub ->> 'status' in ('active', 'past_due')
             and coalesce(v_sub ->> 'renewal_channel', 'card') = 'card'
             and not coalesce((v_sub ->> 'cancel_at_period_end')::boolean, false)
          then 'automatic_subscription'
        else 'manual_after_expiry'
      end;
    end if;
  end if;

  return jsonb_build_object(
    'success', true,
    'user_id', v_uid,
    'active', v_active,
    'status', v_status,
    'source', v_source,
    'tier', v_tier,
    'entitlement_type', case when v_found then v_badge.entitlement_type end,
    'badge_type', case when v_found then v_badge.badge_type end,
    'granted_at', case when v_found then v_badge.granted_at end,
    'expires_at', case when v_found then v_badge.expires_at end,
    'is_verified', v_active,
    'profile_is_verified', v_profile_verified,
    'can_purchase', not v_active,
    'can_renew', false,
    'renewal_mode', v_renewal_mode,
    'renewal_eligible_at',
      case when v_active and v_tier = 'monthly' then v_badge.expires_at end,
    'purchase_block_code',
      case when v_active then 'already_verified_active_badge' end,
    'purchase_block_reason',
      case when v_active
           then 'You already have an active verification badge' end,
    'subscription', v_sub
  );
end
$function$;

revoke all on function public.get_my_verification_badge_status()
  from public, anon;
grant execute on function public.get_my_verification_badge_status()
  to authenticated;

comment on function public.get_my_verification_badge_status() is
  'Own verification-badge state for the dashboard: active, source '
  '(legacy/manual/purchased), tier (monthly/permanent), expiry, '
  'can_purchase / renewal mode. auth.uid() only; no parameters.';

-- -------------------------------------- 2. purchase-order duplicate guard
-- Body below is the live badge_create_purchase_order(text,text) inspected
-- 2027-01-01, with only: (a) the active-badge guard + per-user advisory
-- lock after plan/channel validation, (b) removal of the superseded
-- permanent-row check. All age/identity/pricing/inventory logic unchanged.
CREATE OR REPLACE FUNCTION public.badge_create_purchase_order(p_plan text, p_renewal_channel text DEFAULT 'card'::text)
 RETURNS jsonb
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public', 'pg_temp'
AS $function$
DECLARE
  v_uid uuid := auth.uid();
  v_dob date;
  v_order uuid;
  v_price numeric(12,2);
  v_inventory_limit integer;
  v_count integer;
  v_app public.badge_identity_applications%ROWTYPE;
  v_username text;
  v_plan_enabled boolean;
  v_active_entitlement text;
  v_active_expires_at timestamptz;
BEGIN
  IF v_uid IS NULL THEN
    RAISE EXCEPTION 'Authentication required' USING ERRCODE = '42501';
  END IF;

  IF p_plan IS NULL OR p_renewal_channel IS NULL
     OR p_plan NOT IN ('permanent','monthly')
     OR p_renewal_channel NOT IN ('card','mpesa_manual') THEN
    RAISE EXCEPTION 'Invalid verification plan or payment channel';
  END IF;

  IF p_plan='permanent' AND p_renewal_channel<>'card' THEN
    RAISE EXCEPTION 'Permanent verification is a one-time card payment';
  END IF;

  -- Badge dashboard state (2027-01-01): fail-closed duplicate-buy guard.
  -- ANY active badge (legacy / manual / purchased, monthly / permanent)
  -- blocks a new purchase order for either plan, before age/identity
  -- checks, so an already-verified user gets the real reason. Monthly
  -- renewal while active is NOT a new order: card subscriptions renew
  -- through the Paystack webhook; manual-channel users buy again only
  -- after expiry. See README "Renewal decision".
  PERFORM pg_advisory_xact_lock(
    hashtextextended('banterlore_badge_purchase:' || v_uid::text, 0));
  SELECT entitlement_type, expires_at
    INTO v_active_entitlement, v_active_expires_at
  FROM public.verification_badges
  WHERE user_id = v_uid AND status = 'active'
    AND (expires_at IS NULL OR expires_at > now())
  FOR UPDATE;
  IF FOUND THEN
    RETURN jsonb_build_object(
      'success', false,
      'code', 'already_verified_active_badge',
      'error', 'You already have an active verification badge',
      'entitlement_type', v_active_entitlement,
      'expires_at', v_active_expires_at);
  END IF;

  SELECT date_of_birth INTO v_dob
  FROM public.profiles
  WHERE user_id=v_uid;

  IF v_dob IS NULL OR v_dob>(current_date-interval '18 years')::date THEN
    RETURN jsonb_build_object('success',false,'error','Verification is available only to people aged 18 or older');
  END IF;

  SELECT * INTO v_app
  FROM public.badge_identity_applications
  WHERE user_id=v_uid AND requested_plan=p_plan
  ORDER BY submitted_at DESC
  LIMIT 1
  FOR UPDATE;

  IF NOT FOUND OR v_app.status NOT IN ('pending','under_review','approved') THEN
    RETURN jsonb_build_object('success',false,'error','Submit your identity details and documents for the selected plan before purchasing');
  END IF;

  SELECT username INTO v_username
  FROM public.profiles
  WHERE user_id=v_uid;

  IF lower(COALESCE(v_username,'')) IS DISTINCT FROM public.badge_normalize_legal_username(v_app.legal_name) THEN
    RETURN jsonb_build_object('success',false,'error','Your username must match the submitted legal identity before payment');
  END IF;

  -- (Removed 2027-01-01: the old check blocked on ANY permanent row,
  -- including revoked/expired, so a revoked permanent holder could never
  -- re-buy. The active-badge guard above supersedes it.)

  IF p_plan='permanent' AND (
    EXISTS (
      SELECT 1 FROM public.badge_subscriptions
      WHERE user_id=v_uid AND status IN ('pending','active','past_due')
    )
    OR EXISTS (
      SELECT 1 FROM public.badge_purchase_orders
      WHERE user_id=v_uid AND plan='monthly'
        AND (
          status IN ('paid_pending_identity','active')
          OR (status IN ('pending','initialized') AND reserved_until>now())
        )
    )
  ) THEN
    RETURN jsonb_build_object('success',false,'error','Finish or cancel your monthly verification checkout before purchasing permanent verification');
  END IF;

  IF p_plan='monthly' AND EXISTS (
    SELECT 1 FROM public.badge_purchase_orders
    WHERE user_id=v_uid AND plan='permanent'
      AND (
        status IN ('paid_pending_identity','active')
        OR (status IN ('pending','initialized') AND reserved_until>now())
      )
  ) THEN
    RETURN jsonb_build_object('success',false,'error','Finish or cancel your permanent verification checkout before purchasing monthly verification');
  END IF;

  IF p_plan='permanent' THEN
    SELECT permanent_price_kes, permanent_inventory_limit, permanent_enabled
    INTO v_price, v_inventory_limit, v_plan_enabled
    FROM public.badge_pricing_settings
    WHERE id=true;

    IF NOT COALESCE(v_plan_enabled,false) OR v_price IS NULL THEN
      RETURN jsonb_build_object('success',false,'error','Permanent verification is currently unavailable');
    END IF;

    PERFORM pg_advisory_xact_lock(hashtext('banterlore_permanent_badge_inventory'));

    SELECT count(*) INTO v_count
    FROM public.badge_purchase_orders
    WHERE plan='permanent' AND (
      status IN ('paid_pending_identity','active')
      OR (status IN ('pending','initialized') AND reserved_until>now())
    );

    IF v_count>=COALESCE(v_inventory_limit,1000) THEN
      RETURN jsonb_build_object('success',false,'error','All permanent verification badges have been sold or reserved');
    END IF;

    IF EXISTS (
      SELECT 1 FROM public.badge_purchase_orders
      WHERE user_id=v_uid AND plan='permanent'
        AND status IN ('pending','initialized','paid_pending_identity','active')
        AND (reserved_until>now() OR status IN ('paid_pending_identity','active'))
    ) THEN
      RETURN jsonb_build_object('success',false,'error','You already have a permanent badge purchase in progress');
    END IF;
  ELSE
    SELECT monthly_price_kes, monthly_enabled
    INTO v_price, v_plan_enabled
    FROM public.badge_pricing_settings
    WHERE id=true;

    IF NOT COALESCE(v_plan_enabled,false) OR v_price IS NULL THEN
      RETURN jsonb_build_object('success',false,'error','Monthly verification is currently unavailable');
    END IF;

    IF EXISTS (
      SELECT 1 FROM public.badge_subscriptions
      WHERE user_id=v_uid AND status IN ('pending','active','past_due')
    ) THEN
      RETURN jsonb_build_object('success',false,'error','You already have an active or pending monthly subscription');
    END IF;
  END IF;

  INSERT INTO public.badge_purchase_orders(
    user_id,plan,amount_kes,currency,status,reserved_until,renewal_channel
  )
  VALUES(
    v_uid,p_plan,v_price,'KES','pending',now()+interval '30 minutes',p_renewal_channel
  )
  RETURNING id INTO v_order;

  RETURN jsonb_build_object(
    'success',true,'order_id',v_order,'plan',p_plan,
    'amount_kes',v_price,'currency','KES','renewal_channel',p_renewal_channel
  );
END;
$function$
;


revoke all on function public.badge_create_purchase_order(text, text)
  from public, anon;
grant execute on function public.badge_create_purchase_order(text, text)
  to authenticated;
-- 1-arg wrapper already delegates to the 2-arg function; restate its
-- grants so both entry points stay authenticated-only.
revoke all on function public.badge_create_purchase_order(text)
  from public, anon;
grant execute on function public.badge_create_purchase_order(text)
  to authenticated;

-- ------------------------------------------- 3. order-insert backstop
-- Covers any creation path that does not go through the RPC above.
-- Name sorts before the existing BEFORE INSERT triggers on this table
-- (trg_badge_order_identity_precondition,
-- trg_prevent_duplicate_pending_monthly_badge_order) so the duplicate
-- reason wins over the identity precondition for an active holder.
create or replace function public.prevent_duplicate_active_badge_order()
returns trigger
language plpgsql
security definer
set search_path to ''
as $function$
begin
  perform pg_advisory_xact_lock(
    hashtextextended('banterlore_badge_purchase:' || new.user_id::text, 0));

  if exists (
    select 1 from public.verification_badges b
    where b.user_id = new.user_id
      and b.status = 'active'
      and (b.expires_at is null or b.expires_at > now())
  ) then
    raise exception 'ALREADY_VERIFIED_ACTIVE_BADGE: user already has an active verification badge; no new purchase order created'
      using errcode = '23505';
  end if;

  if exists (
    select 1 from public.badge_purchase_orders o
    where o.user_id = new.user_id
      and (o.status = 'paid_pending_identity'
           or (o.status in ('pending', 'initialized')
               and o.reserved_until > now()))
  ) then
    raise exception 'BADGE_PURCHASE_ALREADY_IN_PROGRESS: a badge checkout is already in progress for this user'
      using errcode = '23505';
  end if;

  return new;
end
$function$;

revoke all on function public.prevent_duplicate_active_badge_order()
  from public, anon, authenticated;

drop trigger if exists trg_a_prevent_duplicate_active_badge_order
  on public.badge_purchase_orders;
create trigger trg_a_prevent_duplicate_active_badge_order
  before insert on public.badge_purchase_orders
  for each row execute function public.prevent_duplicate_active_badge_order();

commit;
