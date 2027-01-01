-- BanterLore badge purchase + Invite & Win redesign (backend)
-- Prepared 2027-01-01 against live project yjninmwqalgwkqbqythw.
-- Apply AFTER 20270101193000_badge_dashboard_state (already live).
-- Idempotent: safe to apply twice. No data deletion. Legacy badge
-- holders (11, entitlement_type='legacy') are untouched.
--
-- Badge flow: choose tier -> submit profile display name/username
-- snapshot + private ID -> Paystack -> paid_pending_identity
-- ("Under review") -> super-admin approve -> badge active.
-- Invite flow: 5 invites to join the draw -> qualifiers Top 5 +
-- Top 100 listed -> super-admin confirms winners (finalize) ->
-- credit Top 5 prizes directly to creator_earnings_ledger
-- (monetization balance), audit + notify, idempotent, no
-- withdrawal/payout record is created for the prize.

begin;

-- ------------------------------------------------------------------
-- 0. Preflight: fail closed if the live shape drifted.
-- ------------------------------------------------------------------
do $$
begin
  if to_regclass('public.badge_identity_applications') is null
     or to_regclass('public.badge_purchase_orders') is null
     or to_regclass('public.verification_badges') is null
     or to_regclass('public.invite_win_campaigns') is null
     or to_regclass('public.invite_win_winners') is null
     or to_regclass('public.creator_earnings_ledger') is null then
    raise exception 'badge/invite redesign preflight: expected tables missing';
  end if;
end $$;

-- Super-admin helpers (same bodies as live; recreated so the
-- migration is self-contained and reviewable).
create or replace function public.bl_is_super_admin()
returns boolean language sql stable security definer set search_path to ''
as $$ select exists (select 1 from public.user_roles
                     where user_id = auth.uid() and role = 'super_admin') $$;

create or replace function public.bl_require_super_admin()
returns void language plpgsql stable security definer set search_path to ''
as $$
begin
  if auth.uid() is null or not public.bl_is_super_admin() then
    raise exception 'Super administrator privileges required' using errcode = '42501';
  end if;
end $$;

-- Internal notification helper. notifications.user_id is an FK to
-- profiles(id) (not auth.users), so resolve the profile row first.
-- dedupe_key unique index makes retries send exactly one notice.
create or replace function public.bl_notify_user(
  p_user_id uuid, p_type text, p_title text, p_message text,
  p_action_url text, p_dedupe_key text)
returns uuid language plpgsql security definer set search_path to ''
as $$
declare v_profile_id uuid; v_id uuid;
begin
  select id into v_profile_id from public.profiles where user_id = p_user_id;
  if v_profile_id is null then return null; end if;
  insert into public.notifications
    (user_id, type, title, message, original_message, content,
     action_url, target_type, target_user_ids, event_type, dedupe_key)
  values
    (v_profile_id, p_type, p_title, p_message, p_message, p_message,
     p_action_url, 'individual', array[v_profile_id], p_type, p_dedupe_key)
  on conflict (dedupe_key) where dedupe_key is not null do nothing
  returning id into v_id;
  if v_id is not null then
    insert into public.user_notifications
      (user_id, notification_id, is_read, personalized_message)
    values (v_profile_id, v_id, false, p_message)
    on conflict (notification_id, user_id) do nothing;
  end if;
  return v_id;
end $$;
revoke all on function public.bl_notify_user(uuid,text,text,text,text,text)
  from public, anon, authenticated;
grant execute on function public.bl_notify_user(uuid,text,text,text,text,text)
  to service_role;

-- ------------------------------------------------------------------
-- 1. Badge application: profile snapshot columns; legal name / DOB
--    no longer mandatory at submit time (the ID document is the
--    source the admin reviews). Existing rows keep their values.
-- ------------------------------------------------------------------
alter table public.badge_identity_applications
  add column if not exists display_name_at_submission text,
  add column if not exists username_at_submission text;
alter table public.badge_identity_applications
  alter column legal_name drop not null,
  alter column date_of_birth drop not null;

alter table public.badge_purchase_orders
  add column if not exists identity_application_id uuid
    references public.badge_identity_applications(id) on delete set null;
create index if not exists badge_purchase_orders_identity_app_idx
  on public.badge_purchase_orders (identity_application_id);

-- Link any existing orders to the latest application for the same
-- user+plan (live today: 2 expired orders, 0 applications, so this
-- is a no-op there; kept for other environments).
update public.badge_purchase_orders o
set identity_application_id = (
  select a.id from public.badge_identity_applications a
  where a.user_id = o.user_id and a.requested_plan = o.plan
  order by a.submitted_at desc limit 1)
where o.identity_application_id is null;

-- ------------------------------------------------------------------
-- 2. New submit RPC for the redesigned flow. Display name and
--    username are snapshotted server-side from the profile; the
--    client only sends plan + private ID document reference
--    (uploaded through badge-identity-storage, which computes the
--    SHA-256 server-side). Optional p_date_of_birth is only needed
--    when the profile has none (18+ gate is kept server-side).
-- ------------------------------------------------------------------
create or replace function public.badge_submit_purchase_application(
  p_plan text,
  p_document_type text,
  p_document_key text,
  p_document_sha256 text,
  p_date_of_birth date default null)
returns jsonb language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare
  v_uid uuid := auth.uid();
  v_profile public.profiles%rowtype;
  v_existing public.badge_identity_applications%rowtype;
  v_id uuid;
  v_dob date;
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  if p_plan not in ('permanent','monthly') then
    raise exception 'Choose a valid verification plan';
  end if;
  if p_document_type not in ('national_id','passport','drivers_license') then
    raise exception 'Invalid identity document type';
  end if;
  if p_document_key not like ('identity-documents/' || v_uid::text || '/%')
     or p_document_key like '%..%' then
    raise exception 'Identity document key is not owned by this account';
  end if;
  if p_document_sha256 !~ '^[a-fA-F0-9]{64}$' then
    raise exception 'Invalid document digest';
  end if;

  perform pg_advisory_xact_lock(
    hashtextextended('banterlore_badge_purchase:' || v_uid::text, 0));

  if exists (select 1 from public.verification_badges
             where user_id = v_uid and status = 'active'
               and (expires_at is null or expires_at > now())) then
    return jsonb_build_object('success', false,
      'code', 'already_verified_active_badge',
      'error', 'You already have an active verification badge');
  end if;

  select * into v_profile from public.profiles where user_id = v_uid for update;
  if not found then raise exception 'Profile not found'; end if;
  if nullif(trim(coalesce(v_profile.username,'')),'') is null then
    return jsonb_build_object('success', false, 'code', 'username_required',
      'error', 'Set a username on your profile before applying for verification');
  end if;

  v_dob := coalesce(p_date_of_birth, v_profile.date_of_birth);
  if v_dob is null then
    return jsonb_build_object('success', false, 'code', 'date_of_birth_required',
      'error', 'Confirm your date of birth so we can check you are 18 or older');
  end if;
  if v_dob > (current_date - interval '18 years')::date then
    return jsonb_build_object('success', false, 'code', 'under_18',
      'error', 'Verification is available only to people aged 18 or older');
  end if;
  if v_profile.date_of_birth is distinct from v_dob then
    perform set_config('app.bypass_profile_guard','on',true);
    update public.profiles set date_of_birth = v_dob where user_id = v_uid;
  end if;

  select * into v_existing from public.badge_identity_applications
  where user_id = v_uid
    and status in ('pending','under_review','resubmission_required','approved')
  order by submitted_at desc limit 1 for update;

  if found and v_existing.status = 'approved' then
    -- Identity already approved (e.g. approved before payment in the
    -- legacy order): no new document needed, proceed to payment.
    return jsonb_build_object('success', true, 'idempotent', true,
      'application_id', v_existing.id, 'status', 'approved',
      'requested_plan', v_existing.requested_plan,
      'display_name', v_profile.display_name, 'username', v_profile.username,
      'next_action', 'pay');
  end if;

  if found and v_existing.status in ('pending','under_review') then
    if v_existing.id_document_sha256 = lower(p_document_sha256)
       and v_existing.requested_plan = p_plan then
      return jsonb_build_object('success', true, 'idempotent', true,
        'application_id', v_existing.id, 'status', v_existing.status,
        'requested_plan', p_plan,
        'display_name', v_profile.display_name, 'username', v_profile.username,
        'next_action', 'pay');
    end if;
    return jsonb_build_object('success', false, 'code', 'already_under_review',
      'error', 'Your verification details are already awaiting review',
      'application_id', v_existing.id, 'status', v_existing.status);
  end if;

  if found then
    -- resubmission_required: admin asked for a new ID upload.
    update public.badge_identity_applications set
      legal_name = null, date_of_birth = v_dob,
      handle_at_submission = lower(trim(v_profile.username)),
      display_name_at_submission = v_profile.display_name,
      username_at_submission = lower(trim(v_profile.username)),
      requested_plan = p_plan,
      payment_name = null, payment_name_match = false,
      payment_identity_verified_by_admin = false,
      id_document_type = p_document_type, id_document_key = p_document_key,
      id_document_sha256 = lower(p_document_sha256), status = 'pending',
      reviewer_id = null, reviewer_notes = null, reviewed_at = null,
      submitted_at = now(), updated_at = now()
    where id = v_existing.id returning id into v_id;
  else
    insert into public.badge_identity_applications
      (user_id, legal_name, date_of_birth, handle_at_submission,
       display_name_at_submission, username_at_submission, requested_plan,
       payment_name, payment_name_match,
       id_document_type, id_document_key, id_document_sha256, status)
    values
      (v_uid, null, v_dob, lower(trim(v_profile.username)),
       v_profile.display_name, lower(trim(v_profile.username)), p_plan,
       null, false, p_document_type, p_document_key,
       lower(p_document_sha256), 'pending')
    returning id into v_id;
  end if;

  insert into public.badge_admin_audit
    (actor_user_id, target_user_id, action, entity_type, entity_id, details)
  values (v_uid, v_uid, 'identity_application_submitted',
    'badge_identity_application', v_id,
    jsonb_build_object('requested_plan', p_plan,
      'document_type', p_document_type, 'flow', 'badge_invite_redesign'));

  return jsonb_build_object('success', true, 'application_id', v_id,
    'status', 'pending', 'requested_plan', p_plan,
    'display_name', v_profile.display_name, 'username', v_profile.username,
    'review_sla_hours', 24, 'next_action', 'pay');
end $$;
revoke all on function public.badge_submit_purchase_application(text,text,text,text,date)
  from public, anon;
grant execute on function public.badge_submit_purchase_application(text,text,text,text,date)
  to authenticated, service_role;

-- ------------------------------------------------------------------
-- 3. Central badge activation. Fixes the known gap where the badge
--    upsert did not reset status/revoked_* on conflict (re-buy after
--    revoke could stay revoked). Internal only.
-- ------------------------------------------------------------------
create or replace function public.bl_activate_paid_badge(
  p_order_id uuid, p_actor uuid)
returns jsonb language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare
  v_order public.badge_purchase_orders%rowtype;
  v_app public.badge_identity_applications%rowtype;
  v_period_end timestamptz;
begin
  select * into v_order from public.badge_purchase_orders
  where id = p_order_id for update;
  if not found then
    return jsonb_build_object('success', false, 'error', 'Purchase order not found');
  end if;
  if v_order.status = 'active' then
    return jsonb_build_object('success', true, 'status', 'active',
      'idempotent', true, 'order_id', v_order.id);
  end if;
  if v_order.status <> 'paid_pending_identity' then
    return jsonb_build_object('success', false,
      'error', 'Only a paid order awaiting identity review can be activated',
      'status', v_order.status);
  end if;

  select * into v_app from public.badge_identity_applications
  where id = v_order.identity_application_id
     or (v_order.identity_application_id is null
         and user_id = v_order.user_id and requested_plan = v_order.plan)
  order by submitted_at desc limit 1;

  if v_order.plan = 'monthly' then
    select coalesce(current_period_end, now() + interval '1 month')
      into v_period_end
    from public.badge_subscriptions where order_id = v_order.id
    order by created_at desc limit 1 for update;
    v_period_end := coalesce(v_period_end, now() + interval '1 month');
    -- The paid month must not be eaten by review time: if the period
    -- already ended while awaiting review, restart it from approval.
    if v_period_end <= now() then
      v_period_end := now() + interval '1 month';
      update public.badge_subscriptions
      set current_period_start = now(), current_period_end = v_period_end,
          updated_at = now()
      where order_id = v_order.id;
    end if;
  end if;

  insert into public.verification_badges
    (user_id, badge_type, granted_by, granted_at, meets_criteria, notes,
     entitlement_type, expires_at, purchase_order_id, status,
     revoked_at, revoked_by, revoke_reason)
  values
    (v_order.user_id, 'verified', coalesce(p_actor, v_order.user_id), now(),
     true, 'Paid verification; identity approved', v_order.plan,
     case when v_order.plan = 'permanent' then null else v_period_end end,
     v_order.id, 'active', null, null, null)
  on conflict (user_id) do update set
    badge_type = 'verified',
    granted_by = excluded.granted_by, granted_at = now(),
    meets_criteria = true, notes = excluded.notes,
    entitlement_type = excluded.entitlement_type,
    expires_at = excluded.expires_at,
    purchase_order_id = excluded.purchase_order_id,
    status = 'active', revoked_at = null, revoked_by = null,
    revoke_reason = null;

  update public.badge_purchase_orders
  set status = 'active', updated_at = now() where id = v_order.id;

  perform set_config('app.bypass_profile_guard','on',true);
  update public.profiles set
    is_verified = true, verified_at = now(),
    verified_legal_name = coalesce(v_app.legal_name, verified_legal_name)
  where user_id = v_order.user_id;

  if v_order.plan = 'monthly' then
    update public.badge_subscriptions
    set status = 'active', updated_at = now() where order_id = v_order.id;
  else
    insert into public.creator_onboarding_reviews
      (user_id, purchase_order_id, status, starts_at, ends_at)
    values (v_order.user_id, v_order.id, 'not_started', now(),
            now() + interval '30 days')
    on conflict (purchase_order_id) do nothing;
  end if;

  perform public.bl_notify_user(v_order.user_id, 'badge_approved',
    'Verification badge active',
    'Your BanterLore verification badge is now active.',
    '/dashboard', 'badge_approved:' || v_order.id::text);

  return jsonb_build_object('success', true, 'status', 'active',
    'order_id', v_order.id, 'plan', v_order.plan,
    'expires_at', case when v_order.plan = 'permanent' then null
                       else v_period_end end);
end $$;
revoke all on function public.bl_activate_paid_badge(uuid,uuid)
  from public, anon, authenticated;
grant execute on function public.bl_activate_paid_badge(uuid,uuid)
  to service_role;

-- ------------------------------------------------------------------
-- 4. Order creation: same live body, except (a) username is checked
--    against the submission snapshot instead of a normalized legal
--    name (legacy applications without a snapshot keep the old
--    check), (b) the order links identity_application_id, and
--    (c) a live checkout for the same plan is returned idempotently
--    instead of creating a duplicate order on a double tap.
-- ------------------------------------------------------------------
create or replace function public.badge_create_purchase_order(
  p_plan text, p_renewal_channel text default 'card')
returns jsonb language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare
  v_uid uuid := auth.uid();
  v_dob date;
  v_order uuid;
  v_price numeric(12,2);
  v_inventory_limit integer;
  v_count integer;
  v_app public.badge_identity_applications%rowtype;
  v_username text;
  v_plan_enabled boolean;
  v_active_entitlement text;
  v_active_expires_at timestamptz;
  v_existing public.badge_purchase_orders%rowtype;
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  if p_plan is null or p_renewal_channel is null
     or p_plan not in ('permanent','monthly')
     or p_renewal_channel not in ('card','mpesa_manual') then
    raise exception 'Invalid verification plan or payment channel';
  end if;
  if p_plan = 'permanent' and p_renewal_channel <> 'card' then
    raise exception 'Permanent verification is a one-time card payment';
  end if;

  perform pg_advisory_xact_lock(
    hashtextextended('banterlore_badge_purchase:' || v_uid::text, 0));
  select entitlement_type, expires_at
    into v_active_entitlement, v_active_expires_at
  from public.verification_badges
  where user_id = v_uid and status = 'active'
    and (expires_at is null or expires_at > now())
  for update;
  if found then
    return jsonb_build_object('success', false,
      'code', 'already_verified_active_badge',
      'error', 'You already have an active verification badge',
      'entitlement_type', v_active_entitlement,
      'expires_at', v_active_expires_at);
  end if;

  -- Idempotent double-tap / resume: reuse a live checkout.
  select * into v_existing from public.badge_purchase_orders
  where user_id = v_uid and plan = p_plan
    and renewal_channel = p_renewal_channel
    and status in ('pending','initialized') and reserved_until > now()
  order by created_at desc limit 1 for update;
  if found then
    return jsonb_build_object('success', true, 'existing', true,
      'order_id', v_existing.id, 'plan', v_existing.plan,
      'amount_kes', v_existing.amount_kes, 'currency', 'KES',
      'renewal_channel', v_existing.renewal_channel,
      'order_status', v_existing.status,
      'checkout_url', v_existing.checkout_url,
      'paystack_reference', v_existing.paystack_reference);
  end if;
  if exists (select 1 from public.badge_purchase_orders
             where user_id = v_uid and status = 'paid_pending_identity') then
    return jsonb_build_object('success', false, 'code', 'under_review',
      'error', 'Your payment is received and your verification is under review');
  end if;

  select date_of_birth into v_dob from public.profiles where user_id = v_uid;
  if v_dob is null or v_dob > (current_date - interval '18 years')::date then
    return jsonb_build_object('success', false, 'code', 'under_18_or_unknown',
      'error', 'Verification is available only to people aged 18 or older');
  end if;

  select * into v_app from public.badge_identity_applications
  where user_id = v_uid and requested_plan = p_plan
  order by submitted_at desc limit 1 for update;
  if not found or v_app.status not in ('pending','under_review','approved') then
    return jsonb_build_object('success', false, 'code', 'identity_required',
      'error', 'Submit your identity details and documents for the selected plan before purchasing');
  end if;

  select username into v_username from public.profiles where user_id = v_uid;
  if v_app.username_at_submission is not null then
    if lower(coalesce(v_username,'')) is distinct from v_app.username_at_submission then
      return jsonb_build_object('success', false, 'code', 'username_changed',
        'error', 'Your username changed after you submitted your ID. Submit your details again before payment');
    end if;
  elsif lower(coalesce(v_username,''))
        is distinct from public.badge_normalize_legal_username(v_app.legal_name) then
    return jsonb_build_object('success', false, 'code', 'username_mismatch',
      'error', 'Your username must match the submitted legal identity before payment');
  end if;

  if p_plan = 'permanent' and (
    exists (select 1 from public.badge_subscriptions
            where user_id = v_uid and status in ('pending','active','past_due'))
    or exists (select 1 from public.badge_purchase_orders
               where user_id = v_uid and plan = 'monthly'
                 and (status in ('paid_pending_identity','active')
                      or (status in ('pending','initialized')
                          and reserved_until > now())))
  ) then
    return jsonb_build_object('success', false,
      'error', 'Finish or cancel your monthly verification checkout before purchasing permanent verification');
  end if;
  if p_plan = 'monthly' and exists (
    select 1 from public.badge_purchase_orders
    where user_id = v_uid and plan = 'permanent'
      and (status in ('paid_pending_identity','active')
           or (status in ('pending','initialized') and reserved_until > now()))
  ) then
    return jsonb_build_object('success', false,
      'error', 'Finish or cancel your permanent verification checkout before purchasing monthly verification');
  end if;

  if p_plan = 'permanent' then
    select permanent_price_kes, permanent_inventory_limit, permanent_enabled
      into v_price, v_inventory_limit, v_plan_enabled
    from public.badge_pricing_settings where id = true;
    if not coalesce(v_plan_enabled,false) or v_price is null then
      return jsonb_build_object('success', false,
        'error', 'Permanent verification is currently unavailable');
    end if;
    perform pg_advisory_xact_lock(hashtext('banterlore_permanent_badge_inventory'));
    select count(*) into v_count from public.badge_purchase_orders
    where plan = 'permanent'
      and (status in ('paid_pending_identity','active')
           or (status in ('pending','initialized') and reserved_until > now()));
    if v_count >= coalesce(v_inventory_limit,1000) then
      return jsonb_build_object('success', false, 'code', 'sold_out',
        'error', 'All permanent verification badges have been sold or reserved');
    end if;
  else
    select monthly_price_kes, monthly_enabled into v_price, v_plan_enabled
    from public.badge_pricing_settings where id = true;
    if not coalesce(v_plan_enabled,false) or v_price is null then
      return jsonb_build_object('success', false,
        'error', 'Monthly verification is currently unavailable');
    end if;
    if exists (select 1 from public.badge_subscriptions
               where user_id = v_uid
                 and status in ('pending','active','past_due')) then
      return jsonb_build_object('success', false,
        'error', 'You already have an active or pending monthly subscription');
    end if;
  end if;

  insert into public.badge_purchase_orders
    (user_id, plan, amount_kes, currency, status, reserved_until,
     renewal_channel, identity_application_id)
  values (v_uid, p_plan, v_price, 'KES', 'pending',
          now() + interval '30 minutes', p_renewal_channel, v_app.id)
  returning id into v_order;

  return jsonb_build_object('success', true, 'existing', false,
    'order_id', v_order, 'plan', p_plan, 'amount_kes', v_price,
    'currency', 'KES', 'renewal_channel', p_renewal_channel,
    'order_status', 'pending', 'application_id', v_app.id);
end $$;
revoke all on function public.badge_create_purchase_order(text,text)
  from public, anon;
grant execute on function public.badge_create_purchase_order(text,text)
  to authenticated, service_role;

-- Order-insert backstop trigger: same snapshot rule.
create or replace function public.enforce_badge_order_identity_precondition()
returns trigger language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare
  v_app public.badge_identity_applications%rowtype;
  v_username text;
begin
  select * into v_app from public.badge_identity_applications
  where user_id = new.user_id and requested_plan = new.plan
  order by submitted_at desc limit 1 for update;
  if not found or v_app.status not in ('pending','under_review','approved') then
    raise exception 'Submit identity documents for the selected plan before payment';
  end if;
  select username into v_username from public.profiles where user_id = new.user_id;
  if v_app.username_at_submission is not null then
    if lower(coalesce(v_username,'')) is distinct from v_app.username_at_submission then
      raise exception 'Username changed after ID submission; submit details again before payment';
    end if;
  elsif lower(coalesce(v_username,''))
        is distinct from public.badge_normalize_legal_username(v_app.legal_name) then
    raise exception 'Username must still match the submitted legal identity before payment';
  end if;
  if new.identity_application_id is null then
    new.identity_application_id := v_app.id;
  end if;
  return new;
end $$;
revoke all on function public.enforce_badge_order_identity_precondition()
  from public, anon, authenticated;

-- ------------------------------------------------------------------
-- 5. Verified-payment apply (service role only, called by
--    paystack-badge-webhook after server-side Paystack verification
--    of amount/currency/reference). Paid + identity pending ->
--    paid_pending_identity ("Under review"), badge NOT active.
--    Identity already approved -> activate, unless the payment name
--    clearly mismatches, in which case the application goes back
--    under review for the admin. Inventory cap now reads
--    badge_pricing_settings instead of a hardcoded 500.
-- ------------------------------------------------------------------
create or replace function public.badge_apply_verified_payment(
  p_order_id uuid, p_paystack_reference text, p_paystack_transaction_id text,
  p_customer_code text default null, p_authorization_code text default null,
  p_subscription_code text default null, p_payment_legal_name text default null,
  p_renewal_channel text default 'card')
returns jsonb language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare
  v_order public.badge_purchase_orders%rowtype;
  v_count integer;
  v_limit integer;
  v_app public.badge_identity_applications%rowtype;
  v_period_start timestamptz := now();
  v_period_end timestamptz := now() + interval '1 month';
  v_clean_payment_name text :=
    lower(regexp_replace(trim(coalesce(p_payment_legal_name,'')),'[[:space:]]+','','g'));
  v_name_matches boolean;
  v_result jsonb;
begin
  if auth.role() <> 'service_role'
     and current_user not in ('postgres','supabase_admin') then
    raise exception 'Service role required' using errcode = '42501';
  end if;
  select * into v_order from public.badge_purchase_orders
  where id = p_order_id for update;
  if not found then
    return jsonb_build_object('success', false, 'error', 'Purchase order not found');
  end if;
  if v_order.status in ('paid_pending_identity','active','refund_pending','refund_failed') then
    if v_order.paystack_reference is not null
       and p_paystack_reference is distinct from v_order.paystack_reference then
      return jsonb_build_object('success', false, 'code', 'reference_mismatch',
        'error', 'A different payment reference was already applied to this order',
        'status', v_order.status);
    end if;
    return jsonb_build_object('success', true, 'status', v_order.status,
      'idempotent', true);
  end if;
  if v_order.status not in ('pending','initialized')
     or v_order.reserved_until < now() then
    return jsonb_build_object('success', false,
      'error', 'Purchase order is expired or not payable');
  end if;
  if nullif(p_paystack_reference,'') is null or p_paystack_transaction_id is null then
    return jsonb_build_object('success', false,
      'error', 'Verified Paystack transaction identifiers are required');
  end if;
  if p_renewal_channel is distinct from v_order.renewal_channel then
    return jsonb_build_object('success', false,
      'error', 'Payment channel does not match the order');
  end if;

  if v_order.plan = 'permanent' then
    perform pg_advisory_xact_lock(hashtext('banterlore_permanent_badge_inventory'));
    select permanent_inventory_limit into v_limit
    from public.badge_pricing_settings where id = true;
    select count(*) into v_count from public.badge_purchase_orders
    where plan = 'permanent'
      and status in ('paid_pending_identity','active','refund_pending','refund_failed');
    if v_count >= coalesce(v_limit,1000) then
      update public.badge_purchase_orders
      set status = 'refunded', updated_at = now() where id = p_order_id;
      return jsonb_build_object('success', false, 'code', 'sold_out',
        'error', 'Permanent badge inventory is exhausted; payment requires refund');
    end if;
  end if;

  update public.badge_purchase_orders set
    status = 'paid_pending_identity',
    paystack_reference = p_paystack_reference,
    paystack_transaction_id = p_paystack_transaction_id,
    paystack_customer_code = p_customer_code,
    paystack_authorization_code = p_authorization_code,
    paystack_subscription_code = p_subscription_code,
    payment_legal_name = coalesce(
      nullif(trim(coalesce(p_payment_legal_name,'')),''), payment_legal_name),
    paid_at = now(), updated_at = now()
  where id = p_order_id returning * into v_order;

  select * into v_app from public.badge_identity_applications
  where id = v_order.identity_application_id
     or (v_order.identity_application_id is null
         and user_id = v_order.user_id and requested_plan = v_order.plan)
  order by submitted_at desc limit 1 for update;

  if found and nullif(trim(coalesce(p_payment_legal_name,'')),'') is not null then
    v_name_matches :=
      v_app.legal_name is not null
      and lower(regexp_replace(trim(v_app.legal_name),'[[:space:]]+','','g'))
          = v_clean_payment_name;
    update public.badge_identity_applications set
      payment_name = trim(p_payment_legal_name),
      payment_name_match = coalesce(v_name_matches, false),
      updated_at = now()
    where id = v_app.id returning * into v_app;
  end if;

  if v_order.plan = 'monthly' then
    select coalesce(current_period_end, now()) into v_period_start
    from public.badge_subscriptions
    where user_id = v_order.user_id
      and status in ('active','expired','cancelled','past_due')
    order by created_at desc limit 1 for update;
    v_period_start := greatest(coalesce(v_period_start, now()), now());
    v_period_end := v_period_start + interval '1 month';
    update public.badge_subscriptions set
      order_id = p_order_id,
      paystack_subscription_code =
        coalesce(p_subscription_code, paystack_subscription_code),
      paystack_customer_code = coalesce(p_customer_code, paystack_customer_code),
      status = 'pending', renewal_channel = v_order.renewal_channel,
      current_period_start = v_period_start,
      current_period_end = v_period_end, updated_at = now()
    where user_id = v_order.user_id
      and status in ('active','expired','cancelled','past_due');
    if not found then
      insert into public.badge_subscriptions
        (user_id, order_id, paystack_subscription_code, paystack_customer_code,
         status, renewal_channel, current_period_start, current_period_end)
      values (v_order.user_id, p_order_id, p_subscription_code, p_customer_code,
              'pending', v_order.renewal_channel, v_period_start, v_period_end);
    end if;
  end if;

  if v_app.id is not null and v_app.status = 'approved' then
    if v_clean_payment_name = ''
       or coalesce(v_app.payment_name_match,false)
       or coalesce(v_app.payment_identity_verified_by_admin,false) then
      v_result := public.bl_activate_paid_badge(p_order_id, v_order.user_id);
      return v_result || jsonb_build_object('identity_status','approved');
    end if;
    -- Approved ID but a different payer name: back under review.
    update public.badge_identity_applications
    set status = 'under_review', updated_at = now() where id = v_app.id;
    perform public.bl_notify_user(v_order.user_id, 'badge_under_review',
      'Verification under review',
      'Your payment was received. Your verification is under review.',
      '/dashboard', 'badge_under_review:' || p_order_id::text);
    return jsonb_build_object('success', true,
      'status', 'paid_pending_identity', 'identity_status', 'under_review',
      'payment_name_match', false);
  end if;

  perform public.bl_notify_user(v_order.user_id, 'badge_under_review',
    'Verification under review',
    'Your payment was received. Your verification is under review.',
    '/dashboard', 'badge_under_review:' || p_order_id::text);
  return jsonb_build_object('success', true,
    'status', 'paid_pending_identity',
    'identity_status', coalesce(v_app.status,'not_submitted'),
    'payment_name_match', coalesce(v_app.payment_name_match,false));
end $$;
revoke all on function public.badge_apply_verified_payment(
  uuid,text,text,text,text,text,text,text) from public, anon, authenticated;
grant execute on function public.badge_apply_verified_payment(
  uuid,text,text,text,text,text,text,text) to service_role;

-- ------------------------------------------------------------------
-- 6. Admin review: super-admin only. Approve activates a paid order
--    unconditionally (the admin has seen ID + payment details; the
--    old payment-name-match gate no longer strands paid users).
--    'request_id' is accepted as an alias of resubmission_required.
--    Rejecting a paid order still goes through the webhook Edge
--    admin reject-and-refund action first.
-- ------------------------------------------------------------------
create or replace function public.badge_admin_review_identity(
  p_application_id uuid, p_decision text, p_notes text default null)
returns jsonb language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare
  v_app public.badge_identity_applications%rowtype;
  v_order public.badge_purchase_orders%rowtype;
  v_decision text := case lower(coalesce(p_decision,''))
    when 'approve' then 'approved' when 'approved' then 'approved'
    when 'reject' then 'rejected' when 'rejected' then 'rejected'
    when 'request_id' then 'resubmission_required'
    when 'resubmission_required' then 'resubmission_required'
    else null end;
  v_activated boolean := false;
  v_payment_required boolean := false;
  v_result jsonb;
begin
  perform public.bl_require_super_admin();
  if v_decision is null then
    raise exception 'Invalid identity review decision';
  end if;

  select * into v_app from public.badge_identity_applications
  where id = p_application_id for update;
  if not found then raise exception 'Identity application not found'; end if;

  if v_app.status = 'approved' and v_decision = 'approved' then
    -- Idempotent re-approve; also completes activation for legacy
    -- rows stranded by the old payment-name gate.
    select * into v_order from public.badge_purchase_orders
    where user_id = v_app.user_id and plan = v_app.requested_plan
      and status = 'paid_pending_identity'
    order by paid_at desc nulls last, created_at desc limit 1 for update;
    if found then
      v_result := public.bl_activate_paid_badge(v_order.id, auth.uid());
      v_activated := coalesce((v_result->>'success')::boolean,false);
    end if;
    return jsonb_build_object('success', true, 'idempotent', true,
      'application_id', p_application_id, 'status', 'approved',
      'badge_activated', v_activated, 'order_id', v_order.id);
  end if;
  if v_app.status not in ('pending','under_review') then
    raise exception 'Only pending identity applications can be reviewed';
  end if;

  if v_decision = 'approved' then
    if v_app.requested_plan not in ('permanent','monthly') then
      raise exception 'Application has no valid requested plan';
    end if;
    if v_app.username_at_submission is not null and not exists (
      select 1 from public.profiles
      where user_id = v_app.user_id
        and lower(username) = v_app.username_at_submission) then
      raise exception 'The profile username changed after ID submission; request a new ID upload instead of approving';
    end if;
  elsif v_decision = 'rejected' then
    if exists (select 1 from public.badge_purchase_orders
               where user_id = v_app.user_id and plan = v_app.requested_plan
                 and status = 'paid_pending_identity') then
      raise exception 'A paid verification order must be refunded through the admin rejection-and-refund action before rejecting identity';
    end if;
    if exists (select 1 from public.badge_purchase_orders
               where user_id = v_app.user_id and plan = v_app.requested_plan
                 and status = 'refund_failed') then
      raise exception 'The badge payment refund failed. Resolve the refund before rejecting this identity application';
    end if;
    if exists (select 1 from public.badge_purchase_orders
               where user_id = v_app.user_id and plan = v_app.requested_plan
                 and status = 'active') then
      raise exception 'An active verification badge cannot be rejected through identity review';
    end if;
  end if;

  update public.badge_identity_applications set
    status = v_decision, reviewer_id = auth.uid(),
    reviewer_notes = nullif(trim(coalesce(p_notes,'')),''),
    reviewed_at = now(), updated_at = now(),
    payment_identity_verified_by_admin =
      case when v_decision = 'approved' then true
           else payment_identity_verified_by_admin end
  where id = p_application_id returning * into v_app;

  if v_decision = 'approved' then
    perform set_config('app.bypass_profile_guard','on',true);
    update public.profiles
    set verified_legal_name = coalesce(v_app.legal_name, verified_legal_name)
    where user_id = v_app.user_id;
    select * into v_order from public.badge_purchase_orders
    where user_id = v_app.user_id and plan = v_app.requested_plan
      and status = 'paid_pending_identity'
    order by paid_at desc nulls last, created_at desc limit 1 for update;
    if found then
      v_result := public.bl_activate_paid_badge(v_order.id, auth.uid());
      if not coalesce((v_result->>'success')::boolean,false) then
        raise exception 'Badge activation failed: %', v_result->>'error';
      end if;
      v_activated := true;
    else
      v_payment_required := true;
      perform public.bl_notify_user(v_app.user_id, 'badge_approved',
        'Identity approved',
        'Your identity was approved. Complete payment to activate your verification badge.',
        '/dashboard', 'badge_identity_approved:' || p_application_id::text);
    end if;
  elsif v_decision = 'resubmission_required' then
    perform public.bl_notify_user(v_app.user_id, 'badge_id_requested',
      'New ID upload needed',
      coalesce(nullif(trim(coalesce(p_notes,'')),''),
        'Please upload a clearer identity document to continue verification.'),
      '/dashboard',
      'badge_id_requested:' || p_application_id::text || ':'
        || extract(epoch from v_app.submitted_at)::bigint::text);
  else
    perform public.bl_notify_user(v_app.user_id, 'badge_rejected',
      'Verification not approved',
      coalesce(nullif(trim(coalesce(p_notes,'')),''),
        'Your verification application was not approved.'),
      '/dashboard', 'badge_rejected:' || p_application_id::text);
  end if;

  insert into public.badge_admin_audit
    (actor_user_id, target_user_id, action, entity_type, entity_id, details)
  values (auth.uid(), v_app.user_id, 'identity_' || v_decision,
    'badge_identity_application', p_application_id,
    jsonb_build_object('notes', p_notes,
      'requested_plan', v_app.requested_plan,
      'payment_required_after_approval', v_payment_required,
      'badge_activated', v_activated, 'order_id', v_order.id));

  return jsonb_build_object('success', true,
    'application_id', p_application_id, 'status', v_decision,
    'badge_activated', v_activated, 'payment_required', v_payment_required,
    'payment_identity_review_required', false, 'order_id', v_order.id);
end $$;
revoke all on function public.badge_admin_review_identity(uuid,text,text)
  from public, anon;
grant execute on function public.badge_admin_review_identity(uuid,text,text)
  to authenticated, service_role;

-- ------------------------------------------------------------------
-- 7. Admin Paid Verification queue: buyers + ID submissions in one
--    contract. Super-admin only; document_key is returned only here
--    so the panel can request a short-lived signed download from
--    badge-identity-storage.
-- ------------------------------------------------------------------
create or replace function public.badge_admin_list_purchase_reviews(
  p_status text default null, p_limit integer default 50,
  p_offset integer default 0)
returns jsonb language plpgsql stable security definer
set search_path to 'public', 'pg_temp'
as $$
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
      o.payment_legal_name, o.created_at as order_created_at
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
end $$;
revoke all on function public.badge_admin_list_purchase_reviews(text,integer,integer)
  from public, anon;
grant execute on function public.badge_admin_list_purchase_reviews(text,integer,integer)
  to authenticated, service_role;

-- ------------------------------------------------------------------
-- 8. Own-badge dashboard state, extended with application/order and
--    a single dashboard_state + next_action for native/web.
--    All previous keys are preserved.
--    dashboard_state: none | awaiting_payment | under_review |
--      action_required | active | expired | revoked
-- ------------------------------------------------------------------
create or replace function public.get_my_verification_badge_status()
returns jsonb language plpgsql stable security definer set search_path to ''
as $$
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
end $$;
revoke all on function public.get_my_verification_badge_status()
  from public, anon;
grant execute on function public.get_my_verification_badge_status()
  to authenticated, service_role;

-- ------------------------------------------------------------------
-- 9. Invite & Win: prize structure becomes admin-configurable.
--    Live CHECKs fixed duration=60, target=5, pool=50000 and the
--    exact prize array, which made admin_configure_invite_campaign
--    fail (and it also wrote a plain number array that finalize
--    could not parse). Replace with sane ranges + a validation
--    trigger: exactly ranks 1..5, positive amounts, sum = pool.
-- ------------------------------------------------------------------
alter table public.invite_win_campaigns
  drop constraint if exists invite_win_campaigns_duration_days_check,
  drop constraint if exists invite_win_campaigns_referral_target_check,
  drop constraint if exists invite_win_campaigns_prize_pool_kes_check,
  drop constraint if exists invite_win_fixed_prizes,
  drop constraint if exists invite_win_fixed_duration,
  drop constraint if exists invite_win_campaigns_check;
alter table public.invite_win_winners
  drop constraint if exists invite_win_winners_referrals_count_check;

do $$
begin
  if not exists (select 1 from pg_constraint
                 where conname = 'invite_win_campaigns_ranges') then
    alter table public.invite_win_campaigns
      add constraint invite_win_campaigns_ranges check (
        duration_days between 1 and 366
        and referral_target between 1 and 1000
        and prize_pool_kes > 0
        and (status <> 'published'
             or (starts_at is not null
                 and ends_at = starts_at + make_interval(days => duration_days))));
  end if;
  if not exists (select 1 from pg_constraint
                 where conname = 'invite_win_winners_referrals_range') then
    alter table public.invite_win_winners
      add constraint invite_win_winners_referrals_range
        check (referrals_count >= 1);
  end if;
end $$;

create or replace function public.bl_validate_invite_prizes()
returns trigger language plpgsql security definer set search_path to ''
as $$
declare v_sum numeric; v_count integer; v_ranks integer;
begin
  if jsonb_typeof(new.prizes) <> 'array' then
    raise exception 'Prizes must be a JSON array of {rank, amount_kes}';
  end if;
  select count(*), coalesce(sum((x->>'amount_kes')::numeric),0),
         count(distinct (x->>'rank')::integer)
    into v_count, v_sum, v_ranks
  from jsonb_array_elements(new.prizes) x
  where (x->>'rank')::integer between 1 and 5
    and (x->>'amount_kes')::numeric > 0;
  if v_count <> 5 or v_ranks <> 5 then
    raise exception 'Prize structure must define positive amounts for ranks 1 to 5';
  end if;
  if v_sum is distinct from new.prize_pool_kes then
    raise exception 'Prizes sum (%) must equal prize pool (%)',
      v_sum, new.prize_pool_kes;
  end if;
  return new;
end $$;
revoke all on function public.bl_validate_invite_prizes()
  from public, anon, authenticated;
drop trigger if exists trg_validate_invite_prizes on public.invite_win_campaigns;
create trigger trg_validate_invite_prizes
  before insert or update of prizes, prize_pool_kes
  on public.invite_win_campaigns
  for each row execute function public.bl_validate_invite_prizes();

-- Normalize a prize input: accepts [18000,13000,...] (existing admin
-- panel) or [{rank,amount_kes},...]; returns canonical rank objects.
create or replace function public.bl_normalize_invite_prizes(p_prizes jsonb)
returns jsonb language plpgsql immutable set search_path to ''
as $$
declare v_out jsonb;
begin
  if p_prizes is null or jsonb_typeof(p_prizes) <> 'array'
     or jsonb_array_length(p_prizes) <> 5 then
    raise exception 'Prizes must list exactly 5 amounts (ranks 1 to 5)'
      using errcode = '22023';
  end if;
  if jsonb_typeof(p_prizes->0) = 'object' then
    select jsonb_agg(jsonb_build_object(
             'rank', (x->>'rank')::integer,
             'amount_kes', (x->>'amount_kes')::numeric)
           order by (x->>'rank')::integer)
      into v_out from jsonb_array_elements(p_prizes) x;
  else
    select jsonb_agg(jsonb_build_object(
             'rank', ord::integer, 'amount_kes', val::numeric)
           order by ord)
      into v_out
    from jsonb_array_elements_text(p_prizes) with ordinality as t(val, ord);
  end if;
  if exists (select 1 from jsonb_array_elements(v_out) x
             where (x->>'amount_kes')::numeric <= 0) then
    raise exception 'Every prize amount must be positive' using errcode = '22023';
  end if;
  return v_out;
end $$;
revoke all on function public.bl_normalize_invite_prizes(jsonb)
  from public, anon, authenticated;
grant execute on function public.bl_normalize_invite_prizes(jsonb)
  to service_role;

-- Configure a DRAFT campaign (published/completed prize structures
-- are locked so entrants keep the terms they joined under).
-- Same signature as live for admin-panel compatibility.
create or replace function public.admin_configure_invite_campaign(
  p_campaign_id text, p_target_referrals integer default 5,
  p_prize_pool_kes numeric default 50000,
  p_prizes jsonb default '[18000,13000,9000,5000,5000]'::jsonb,
  p_duration_days integer default 60, p_reason text default null)
returns jsonb language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare v_campaign public.invite_win_campaigns%rowtype; v_prizes jsonb;
begin
  perform public.bl_require_super_admin();
  v_prizes := public.bl_normalize_invite_prizes(p_prizes);
  select * into v_campaign from public.invite_win_campaigns
  where id::text = p_campaign_id for update;
  if not found then raise exception 'Campaign not found' using errcode = 'P0002'; end if;
  if v_campaign.status <> 'draft' then
    raise exception 'Only a draft campaign can be reconfigured; create the next campaign to change prize terms';
  end if;
  update public.invite_win_campaigns set
    referral_target = p_target_referrals,
    prize_pool_kes = p_prize_pool_kes, prizes = v_prizes,
    duration_days = p_duration_days, updated_at = now()
  where id = v_campaign.id returning * into v_campaign;
  insert into public.badge_admin_audit
    (actor_user_id, action, entity_type, entity_id, details)
  values (auth.uid(), 'invite_campaign_configured', 'invite_win_campaign',
    v_campaign.id,
    jsonb_build_object('referral_target', p_target_referrals,
      'prize_pool_kes', p_prize_pool_kes, 'prizes', v_prizes,
      'duration_days', p_duration_days, 'reason', p_reason));
  return jsonb_build_object('success', true,
    'campaign_id', v_campaign.id, 'status', v_campaign.status,
    'target_referrals', v_campaign.referral_target,
    'referral_target', v_campaign.referral_target,
    'prize_pool_kes', v_campaign.prize_pool_kes,
    'prizes', v_campaign.prizes, 'duration_days', v_campaign.duration_days);
end $$;
revoke all on function public.admin_configure_invite_campaign(
  text,integer,numeric,jsonb,integer,text) from public, anon;
grant execute on function public.admin_configure_invite_campaign(
  text,integer,numeric,jsonb,integer,text) to authenticated, service_role;

-- Create/publish honour duration_days instead of a hardcoded 60.
create or replace function public.invite_win_create_campaign(
  p_name text default 'BanterLore Invite & Win',
  p_starts_at timestamptz default null)
returns uuid language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare v_id uuid; v_duration integer;
begin
  perform public.bl_require_super_admin();
  if exists (select 1 from public.invite_win_campaigns where status = 'published') then
    raise exception 'A published Invite & Win campaign already exists';
  end if;
  insert into public.invite_win_campaigns
    (name, status, starts_at, ends_at, published_by, created_by)
  values (coalesce(nullif(trim(p_name),''),'BanterLore Invite & Win'),
          'draft', null, null, null, auth.uid())
  returning id, duration_days into v_id, v_duration;
  if p_starts_at is not null then
    update public.invite_win_campaigns set
      status = 'published', starts_at = p_starts_at,
      ends_at = p_starts_at + make_interval(days => v_duration),
      published_by = auth.uid(), updated_at = now()
    where id = v_id;
  end if;
  return v_id;
end $$;
revoke all on function public.invite_win_create_campaign(text,timestamptz)
  from public, anon;
grant execute on function public.invite_win_create_campaign(text,timestamptz)
  to authenticated, service_role;

create or replace function public.invite_win_publish_campaign(p_campaign_id uuid)
returns jsonb language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare v_start timestamptz := now(); v_campaign public.invite_win_campaigns%rowtype;
begin
  perform public.bl_require_super_admin();
  if exists (select 1 from public.invite_win_campaigns where status = 'published') then
    raise exception 'Another Invite & Win campaign is already published';
  end if;
  update public.invite_win_campaigns set
    status = 'published', starts_at = v_start,
    ends_at = v_start + make_interval(days => duration_days),
    published_by = auth.uid(), updated_at = now()
  where id = p_campaign_id and status = 'draft'
  returning * into v_campaign;
  if not found then
    raise exception 'Campaign not found or cannot be published';
  end if;
  insert into public.badge_admin_audit
    (actor_user_id, action, entity_type, entity_id, details)
  values (auth.uid(), 'invite_win_published', 'invite_win_campaign',
    p_campaign_id, jsonb_build_object('starts_at', v_campaign.starts_at,
      'ends_at', v_campaign.ends_at, 'prizes', v_campaign.prizes,
      'referral_target', v_campaign.referral_target));
  return jsonb_build_object('success', true, 'campaign_id', p_campaign_id,
    'starts_at', v_campaign.starts_at, 'ends_at', v_campaign.ends_at,
    'duration_days', v_campaign.duration_days);
end $$;
revoke all on function public.invite_win_publish_campaign(uuid)
  from public, anon;
grant execute on function public.invite_win_publish_campaign(uuid)
  to authenticated, service_role;

-- ------------------------------------------------------------------
-- 10. Invite dashboard: draw wording, Top 5 + Top 100 qualifiers,
--     draw state and the caller's own prize. Existing keys kept;
--     leaderboard remains the Top 100 qualifiers list.
-- ------------------------------------------------------------------
create or replace function public.invite_win_get_dashboard()
returns jsonb language plpgsql stable security definer set search_path to ''
as $$
declare
  v_uid uuid := auth.uid();
  v_campaign public.invite_win_campaigns%rowtype;
  v_count integer := 0;
  v_rank integer;
  v_top100 jsonb := '[]'::jsonb;
  v_top5 jsonb := '[]'::jsonb;
  v_winners jsonb := '[]'::jsonb;
  v_my_prize jsonb;
  v_draw_state text;
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  select * into v_campaign from public.invite_win_campaigns
  where status = 'published' and now() >= starts_at and now() < ends_at
  order by starts_at desc limit 1;
  if not found then
    select * into v_campaign from public.invite_win_campaigns
    where status in ('published','paused','completed')
    order by starts_at desc nulls last limit 1;
  end if;
  if v_campaign.id is null then
    return jsonb_build_object('campaign', null, 'referral_count', 0,
      'target_referrals', 5, 'rank', null, 'qualified', false,
      'headline', 'Invite 5 friends to join the draw',
      'draw_state', 'not_started',
      'leaderboard', '[]'::jsonb, 'qualifiers_top100', '[]'::jsonb,
      'qualifiers_top5', '[]'::jsonb, 'winners', '[]'::jsonb,
      'my_prize', null);
  end if;

  select count(*) into v_count from public.invite_win_attributions
  where campaign_id = v_campaign.id and inviter_user_id = v_uid
    and status = 'registered' and credited_at is not null;

  with counts as (
    select a.inviter_user_id user_id, count(*)::integer referrals
    from public.invite_win_attributions a
    where a.campaign_id = v_campaign.id and a.status = 'registered'
      and a.credited_at is not null
    group by a.inviter_user_id
  ), ranked as (
    select c.user_id, c.referrals,
           rank() over (order by c.referrals desc) competition_rank
    from counts c where c.referrals >= v_campaign.referral_target
  ), listed as (
    select r.user_id, r.referrals, r.competition_rank,
           p.username,
           coalesce(nullif(p.display_name,''), p.username,
                    'BanterLore creator') display_name,
           p.avatar_url
    from ranked r left join public.profiles p on p.user_id = r.user_id
  )
  select
    (select competition_rank from listed where user_id = v_uid),
    coalesce((select jsonb_agg(jsonb_build_object(
        'user_id', user_id, 'username', username,
        'display_name', display_name, 'avatar_url', avatar_url,
        'referrals', referrals, 'rank', competition_rank)
      order by competition_rank, user_id)
      from (select * from listed order by competition_rank, user_id
            limit 100) t), '[]'::jsonb),
    coalesce((select jsonb_agg(jsonb_build_object(
        'user_id', user_id, 'username', username,
        'display_name', display_name, 'avatar_url', avatar_url,
        'referrals', referrals, 'rank', competition_rank)
      order by competition_rank, user_id)
      from listed where competition_rank <= 5), '[]'::jsonb)
  into v_rank, v_top100, v_top5;

  select coalesce(jsonb_agg(jsonb_build_object(
      'user_id', w.user_id, 'rank', w.competition_rank,
      'referrals', w.referrals_count, 'prize_kes', w.prize_amount_kes,
      'payout_status', w.payout_status)
    order by w.competition_rank, w.user_id), '[]'::jsonb)
  into v_winners from public.invite_win_winners w
  where w.campaign_id = v_campaign.id
    and w.payout_status in ('approved','paid');

  select jsonb_build_object('winner_id', w.id, 'rank', w.competition_rank,
      'referrals', w.referrals_count, 'prize_kes', w.prize_amount_kes,
      'payout_status', w.payout_status, 'paid_at', w.paid_at)
  into v_my_prize from public.invite_win_winners w
  where w.campaign_id = v_campaign.id and w.user_id = v_uid;

  v_draw_state := case
    when v_campaign.finalized_at is not null
         and exists (select 1 from public.invite_win_winners w
                     where w.campaign_id = v_campaign.id
                       and w.payout_status = 'paid')
         and not exists (select 1 from public.invite_win_winners w
                         where w.campaign_id = v_campaign.id
                           and w.payout_status in ('pending','approved'))
      then 'credited'
    when v_campaign.finalized_at is not null then 'winners_confirmed'
    when v_campaign.status = 'published' and now() < v_campaign.ends_at
      then 'live'
    when v_campaign.ends_at is not null and now() >= v_campaign.ends_at
      then 'ended_awaiting_draw'
    else v_campaign.status end;

  return jsonb_build_object(
    'campaign', jsonb_build_object('id', v_campaign.id,
      'name', v_campaign.name, 'status', v_campaign.status,
      'starts_at', v_campaign.starts_at, 'ends_at', v_campaign.ends_at,
      'duration_days', v_campaign.duration_days,
      'referral_target', v_campaign.referral_target,
      'prize_pool_kes', v_campaign.prize_pool_kes,
      'prizes', v_campaign.prizes,
      'finalized_at', v_campaign.finalized_at),
    'headline', 'Invite ' || v_campaign.referral_target
                || ' friends to join the draw',
    'draw_state', v_draw_state,
    'referral_count', v_count,
    'target_referrals', v_campaign.referral_target,
    'invites_remaining',
      greatest(v_campaign.referral_target - v_count, 0),
    'qualified', v_count >= v_campaign.referral_target,
    'rank', v_rank,
    'leaderboard', v_top100,
    'qualifiers_top100', v_top100,
    'qualifiers_top5', v_top5,
    'winners', v_winners,
    'my_prize', v_my_prize);
end $$;
revoke all on function public.invite_win_get_dashboard() from public, anon;
grant execute on function public.invite_win_get_dashboard()
  to authenticated, service_role;

-- ------------------------------------------------------------------
-- 11. Admin confirms the draw (finalize). Uses the campaign's own
--     referral_target and prize structure; ties split the prize
--     slots they span (existing rule). Idempotent: re-running after
--     finalization returns the confirmed winners unchanged.
-- ------------------------------------------------------------------
create or replace function public.invite_win_finalize_campaign(
  p_campaign_id uuid)
returns jsonb language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare
  v_campaign public.invite_win_campaigns%rowtype;
  v_count integer;
  v_winners jsonb;
begin
  perform public.bl_require_super_admin();
  select * into v_campaign from public.invite_win_campaigns
  where id = p_campaign_id for update;
  if not found then raise exception 'Campaign not found'; end if;

  if v_campaign.finalized_at is not null then
    select coalesce(jsonb_agg(jsonb_build_object(
        'winner_id', id, 'user_id', user_id, 'rank', competition_rank,
        'referrals', referrals_count, 'prize_kes', prize_amount_kes,
        'payout_status', payout_status)
      order by competition_rank, user_id), '[]'::jsonb)
    into v_winners from public.invite_win_winners
    where campaign_id = p_campaign_id;
    return jsonb_build_object('success', true, 'idempotent', true,
      'campaign_id', p_campaign_id,
      'winner_records', jsonb_array_length(v_winners),
      'finalized_at', v_campaign.finalized_at, 'winners', v_winners);
  end if;

  if exists (select 1 from public.invite_win_attributions
             where campaign_id = p_campaign_id and status = 'under_review') then
    raise exception 'Resolve all referrals under review before confirming winners';
  end if;
  if v_campaign.status = 'draft'
     or (v_campaign.ends_at is not null and now() < v_campaign.ends_at) then
    raise exception 'Winners cannot be confirmed before the campaign period ends';
  end if;

  with counts as (
    select inviter_user_id user_id, count(*)::integer referrals
    from public.invite_win_attributions
    where campaign_id = p_campaign_id and status = 'registered'
      and credited_at is not null
    group by inviter_user_id
    having count(*) >= v_campaign.referral_target
  ), ranked as (
    select user_id, referrals,
           rank() over (order by referrals desc) competition_rank,
           count(*) over (partition by referrals) tied_users
    from counts
  ), prize_slots as (
    select (x->>'rank')::integer rank, (x->>'amount_kes')::numeric amount
    from jsonb_array_elements(v_campaign.prizes) x
  ), allocated as (
    select r.user_id, r.referrals, r.competition_rank, r.tied_users,
           coalesce(sum(ps.amount),0) / r.tied_users prize_amount
    from ranked r
    left join prize_slots ps
      on ps.rank >= r.competition_rank
     and ps.rank < r.competition_rank + r.tied_users
    where r.competition_rank <= 5
    group by r.user_id, r.referrals, r.competition_rank, r.tied_users
  )
  insert into public.invite_win_winners
    (campaign_id, user_id, competition_rank, referrals_count,
     tied_users, prize_amount_kes, payout_status)
  select p_campaign_id, user_id, competition_rank, referrals,
         tied_users, round(prize_amount,2), 'pending'
  from allocated
  on conflict (campaign_id, user_id) do update set
    competition_rank = excluded.competition_rank,
    referrals_count = excluded.referrals_count,
    tied_users = excluded.tied_users,
    prize_amount_kes = excluded.prize_amount_kes
  where public.invite_win_winners.payout_status = 'pending';
  get diagnostics v_count = row_count;

  update public.invite_win_campaigns
  set status = 'completed', finalized_at = now(), updated_at = now()
  where id = p_campaign_id and finalized_at is null
  returning * into v_campaign;

  select coalesce(jsonb_agg(jsonb_build_object(
      'winner_id', id, 'user_id', user_id, 'rank', competition_rank,
      'referrals', referrals_count, 'prize_kes', prize_amount_kes,
      'payout_status', payout_status)
    order by competition_rank, user_id), '[]'::jsonb)
  into v_winners from public.invite_win_winners
  where campaign_id = p_campaign_id;

  insert into public.badge_admin_audit
    (actor_user_id, action, entity_type, entity_id, details)
  values (auth.uid(), 'invite_win_finalized', 'invite_win_campaign',
    p_campaign_id, jsonb_build_object('winner_records', v_count,
      'referral_target', v_campaign.referral_target,
      'prizes', v_campaign.prizes));
  return jsonb_build_object('success', true, 'idempotent', false,
    'campaign_id', p_campaign_id, 'winner_records', v_count,
    'finalized_at', v_campaign.finalized_at, 'winners', v_winners);
end $$;
revoke all on function public.invite_win_finalize_campaign(uuid)
  from public, anon;
grant execute on function public.invite_win_finalize_campaign(uuid)
  to authenticated, service_role;

-- ------------------------------------------------------------------
-- 12. Prize credit straight to the monetization balance ledger.
--     No withdrawal/payout record is created. Idempotent on the
--     ledger unique key (source_type, source_transaction_id,
--     earning_category) and on winner payout_status='paid'.
--     KES prize is converted to the ledger's USD amount with the
--     active admin-configured KES rate; missing rate fails closed.
-- ------------------------------------------------------------------
alter table public.creator_earnings_ledger
  drop constraint if exists creator_earnings_ledger_earning_category_check;
do $$
begin
  if not exists (select 1 from pg_constraint
                 where conname = 'creator_earnings_ledger_earning_category_check') then
    alter table public.creator_earnings_ledger
      add constraint creator_earnings_ledger_earning_category_check check (
        earning_category in ('post_video_gift','livestream_gift',
          'creator_subscription','song_unlock','content_monetization',
          'invite_prize'));
  end if;
end $$;

create or replace function public.bl_credit_invite_winner(
  p_winner_id uuid, p_actor uuid)
returns jsonb language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare
  v_winner public.invite_win_winners%rowtype;
  v_rate numeric;
  v_rate_id uuid;
  v_ledger_id uuid;
  v_usd numeric;
begin
  select * into v_winner from public.invite_win_winners
  where id = p_winner_id for update;
  if not found then raise exception 'Winner record not found'; end if;
  if v_winner.payout_status = 'paid' then
    select id into v_ledger_id from public.creator_earnings_ledger
    where source_type = 'invite_win_campaign'
      and source_transaction_id =
            v_winner.campaign_id::text || ':' || v_winner.user_id::text
      and earning_category = 'invite_prize';
    return jsonb_build_object('success', true, 'idempotent', true,
      'winner_id', v_winner.id, 'user_id', v_winner.user_id,
      'prize_kes', v_winner.prize_amount_kes,
      'ledger_id', v_ledger_id, 'payout_status', 'paid');
  end if;
  if v_winner.payout_status not in ('pending','approved') then
    raise exception 'Winner prize is % and cannot be credited',
      v_winner.payout_status;
  end if;
  if not exists (select 1 from public.invite_win_campaigns
                 where id = v_winner.campaign_id
                   and finalized_at is not null) then
    raise exception 'Winners must be confirmed before prizes are credited';
  end if;
  if v_winner.prize_amount_kes <= 0 then
    raise exception 'Winner prize amount must be positive';
  end if;

  select id, configured_rate into v_rate_id, v_rate
  from public.bl_exchange_rates
  where currency_code = 'KES' and is_active and effective_at <= now()
  order by effective_at desc limit 1;
  if v_rate is null or v_rate <= 0 then
    raise exception 'Active KES exchange rate is not configured; prize credit stopped';
  end if;
  v_usd := round(v_winner.prize_amount_kes / v_rate, 8);

  insert into public.creator_earnings_ledger
    (creator_id, earning_category, source_type, source_transaction_id,
     original_amount, original_currency, usd_amount,
     display_currency_code, display_amount, exchange_rate_id,
     transaction_status)
  values
    (v_winner.user_id, 'invite_prize', 'invite_win_campaign',
     v_winner.campaign_id::text || ':' || v_winner.user_id::text,
     v_winner.prize_amount_kes, 'KES', v_usd,
     'KES', v_winner.prize_amount_kes, v_rate_id, 'confirmed')
  on conflict (source_type, source_transaction_id, earning_category)
  do nothing
  returning id into v_ledger_id;
  if v_ledger_id is null then
    select id into v_ledger_id from public.creator_earnings_ledger
    where source_type = 'invite_win_campaign'
      and source_transaction_id =
            v_winner.campaign_id::text || ':' || v_winner.user_id::text
      and earning_category = 'invite_prize';
  end if;

  update public.invite_win_winners set
    payout_status = 'paid',
    payout_reference = 'ledger:' || v_ledger_id::text,
    approved_by = coalesce(p_actor, approved_by), paid_at = now()
  where id = v_winner.id;

  insert into public.badge_admin_audit
    (actor_user_id, target_user_id, action, entity_type, entity_id, details)
  values (p_actor, v_winner.user_id, 'invite_prize_credited',
    'invite_win_winner', v_winner.id,
    jsonb_build_object('campaign_id', v_winner.campaign_id,
      'rank', v_winner.competition_rank,
      'prize_kes', v_winner.prize_amount_kes, 'usd_amount', v_usd,
      'kes_rate', v_rate, 'ledger_id', v_ledger_id));

  perform public.bl_notify_user(v_winner.user_id, 'invite_prize_credited',
    'Invite & Win prize credited',
    'Congratulations! Your Invite & Win prize of KSh '
      || trim(to_char(v_winner.prize_amount_kes, 'FM999,999,990.00'))
      || ' has been credited to your BanterLore balance.',
    '/dashboard', 'invite_prize_credited:' || v_winner.id::text);

  return jsonb_build_object('success', true, 'idempotent', false,
    'winner_id', v_winner.id, 'user_id', v_winner.user_id,
    'rank', v_winner.competition_rank,
    'prize_kes', v_winner.prize_amount_kes, 'usd_amount', v_usd,
    'ledger_id', v_ledger_id, 'payout_status', 'paid');
end $$;
revoke all on function public.bl_credit_invite_winner(uuid,uuid)
  from public, anon, authenticated;
grant execute on function public.bl_credit_invite_winner(uuid,uuid)
  to service_role;

-- Credit every confirmed winner of a campaign in one admin action.
create or replace function public.invite_win_admin_credit_winners(
  p_campaign_id uuid)
returns jsonb language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare v_winner record; v_results jsonb := '[]'::jsonb; v_total numeric := 0;
begin
  perform public.bl_require_super_admin();
  if not exists (select 1 from public.invite_win_campaigns
                 where id = p_campaign_id and finalized_at is not null) then
    raise exception 'Confirm the winners (finalize) before crediting prizes';
  end if;
  for v_winner in
    select id from public.invite_win_winners
    where campaign_id = p_campaign_id
      and payout_status in ('pending','approved','paid')
    order by competition_rank, user_id
  loop
    v_results := v_results ||
      public.bl_credit_invite_winner(v_winner.id, auth.uid());
  end loop;
  select coalesce(sum(prize_amount_kes),0) into v_total
  from public.invite_win_winners
  where campaign_id = p_campaign_id and payout_status = 'paid';
  return jsonb_build_object('success', true, 'campaign_id', p_campaign_id,
    'credited_total_kes', v_total, 'winners', v_results);
end $$;
revoke all on function public.invite_win_admin_credit_winners(uuid)
  from public, anon;
grant execute on function public.invite_win_admin_credit_winners(uuid)
  to authenticated, service_role;

-- Existing single-winner admin action, repurposed: 'paid' now
-- credits the ledger directly (no external payment reference);
-- approved/held/cancelled keep their meaning. Super-admin only.
create or replace function public.invite_win_admin_set_payout(
  p_winner_id uuid, p_status text, p_reference text default null)
returns jsonb language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare v_winner public.invite_win_winners%rowtype;
begin
  perform public.bl_require_super_admin();
  if p_status not in ('approved','paid','held','cancelled') then
    raise exception 'Invalid payout status';
  end if;
  if p_status = 'paid' then
    return public.bl_credit_invite_winner(p_winner_id, auth.uid())
           || jsonb_build_object('status', 'paid');
  end if;
  select * into v_winner from public.invite_win_winners
  where id = p_winner_id for update;
  if not found then raise exception 'Winner record not found'; end if;
  if v_winner.payout_status = 'paid' then
    raise exception 'A credited prize cannot be changed';
  end if;
  update public.invite_win_winners set
    payout_status = p_status,
    approved_by = case when p_status = 'approved' then auth.uid()
                       else approved_by end
  where id = p_winner_id;
  insert into public.badge_admin_audit
    (actor_user_id, target_user_id, action, entity_type, entity_id, details)
  values (auth.uid(), v_winner.user_id, 'invite_payout_' || p_status,
    'invite_win_winner', p_winner_id,
    jsonb_build_object('reference', nullif(trim(coalesce(p_reference,'')),'')));
  return jsonb_build_object('success', true, 'status', p_status,
    'winner_id', p_winner_id);
end $$;
revoke all on function public.invite_win_admin_set_payout(uuid,text,text)
  from public, anon;
grant execute on function public.invite_win_admin_set_payout(uuid,text,text)
  to authenticated, service_role;

-- ------------------------------------------------------------------
-- 13. Earnings summary gains an invite_prizes breakdown (the
--     prize already counts in total_earned via the ledger);
--     bl_record_creator_earning accepts the new category.
--     Bodies are the live definitions with only those changes.
-- ------------------------------------------------------------------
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
revoke all on function public.creator_get_earnings_summary() from public, anon;
grant execute on function public.creator_get_earnings_summary() to authenticated, service_role;

CREATE OR REPLACE FUNCTION public.bl_record_creator_earning(p_creator_id uuid, p_category text, p_source_type text, p_source_id text, p_original_amount numeric, p_original_currency text, p_usd_amount numeric)
 RETURNS uuid
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO ''
AS $function$
DECLARE
  v_creator_user_id uuid;
  v_currency text;
  v_rate numeric;
  v_rate_id uuid;
  v_id uuid;
  v_display_amount numeric;
  v_is_artist boolean:=false;
  v_artist_id text;
BEGIN
  IF COALESCE(auth.role(),'')<>'service_role' AND current_user NOT IN ('postgres','supabase_admin') THEN
    RAISE EXCEPTION 'Trusted server recording required' USING ERRCODE='42501';
  END IF;
  IF p_category NOT IN ('post_video_gift','livestream_gift','creator_subscription','song_unlock','content_monetization','invite_prize')
     OR p_original_amount<=0 OR p_usd_amount<=0 OR NULLIF(trim(p_source_type),'') IS NULL
     OR NULLIF(trim(p_source_id),'') IS NULL THEN
    RAISE EXCEPTION 'Invalid earning transaction' USING ERRCODE='22023';
  END IF;

  SELECT p.user_id,p.is_artist,p.apple_music_artist_id
    INTO v_creator_user_id,v_is_artist,v_artist_id
  FROM public.profiles p
  WHERE p.user_id=p_creator_id OR p.id=p_creator_id
  ORDER BY CASE WHEN p.user_id=p_creator_id THEN 0 ELSE 1 END
  LIMIT 1;

  IF v_creator_user_id IS NULL THEN
    RAISE EXCEPTION 'Creator profile could not be resolved to an authenticated account' USING ERRCODE='23503';
  END IF;

  IF p_category='song_unlock' AND (v_is_artist IS NOT TRUE OR NULLIF(trim(v_artist_id),'') IS NULL) THEN
    RETURN NULL;
  END IF;

  SELECT COALESCE(w.display_currency_code,cc.currency_code,'USD') INTO v_currency
  FROM public.profiles p
  LEFT JOIN public.creator_wallet_preferences w ON w.user_id=v_creator_user_id
  LEFT JOIN public.bl_country_currency cc ON cc.country_code=COALESCE(w.display_country_code,p.country_code)
  WHERE p.user_id=v_creator_user_id
  LIMIT 1;
  v_currency:=COALESCE(v_currency,'USD');

  SELECT r.id,r.configured_rate INTO v_rate_id,v_rate
  FROM public.bl_exchange_rates r
  JOIN public.bl_currency_catalog c ON c.currency_code=r.currency_code AND c.is_active
  WHERE r.currency_code=v_currency AND r.is_active AND r.effective_at<=now()
  ORDER BY r.effective_at DESC LIMIT 1;
  IF v_currency='USD' THEN v_rate:=1; END IF;
  IF v_rate IS NOT NULL THEN v_display_amount:=round(p_usd_amount*v_rate,8); END IF;

  INSERT INTO public.creator_earnings_ledger(
    creator_id,earning_category,source_type,source_transaction_id,
    original_amount,original_currency,usd_amount,display_currency_code,display_amount,exchange_rate_id
  )
  VALUES(
    v_creator_user_id,p_category,p_source_type,p_source_id,
    p_original_amount,upper(p_original_currency),p_usd_amount,v_currency,v_display_amount,v_rate_id
  )
  ON CONFLICT(source_type,source_transaction_id,earning_category) DO NOTHING
  RETURNING id INTO v_id;
  RETURN v_id;
END;
$function$;
revoke all on function public.bl_record_creator_earning(uuid,text,text,text,numeric,text,numeric) from public, anon, authenticated;
grant execute on function public.bl_record_creator_earning(uuid,text,text,text,numeric,text,numeric) to service_role;

commit;
