-- Badge dashboard state: grant/revoke/purchase-guard state test.
--
-- Run AFTER 20270101193000_badge_dashboard_state.sql is applied, as the
-- postgres role (Supabase SQL editor), in ONE session:
--
--   set app.allow_badge_dashboard_state_test = 'yes';
--   -- then run this whole file
--
-- Everything happens in one transaction with throwaway users
-- (zz-badge-test-*@example.invalid) and ends in ROLLBACK: no badge,
-- order, profile, role or audit row survives. The final SELECT after
-- the rollback must return 0. Do not remove the ROLLBACK, and do not
-- run this file statement-by-statement in autocommit mode.

begin;

do $$
begin
  if coalesce(current_setting('app.allow_badge_dashboard_state_test', true), '')
       <> 'yes' then
    raise exception 'Refusing to run: set app.allow_badge_dashboard_state_test = ''yes'' in the same session first';
  end if;
  if to_regprocedure('public.get_my_verification_badge_status()') is null then
    raise exception 'get_my_verification_badge_status() missing: apply the migration first';
  end if;
end $$;

create or replace function pg_temp.act_as(p_uid uuid)
returns void language plpgsql as $$
begin
  perform set_config('request.jwt.claim.sub',
                     coalesce(p_uid::text, ''), true);
  perform set_config('request.jwt.claims',
                     jsonb_build_object('sub', p_uid,
                                        'role', 'authenticated')::text,
                     true);
end $$;

create or replace function pg_temp.assert(p_cond boolean, p_msg text)
returns void language plpgsql as $$
begin
  if not coalesce(p_cond, false) then
    raise exception 'ASSERT FAILED: %', p_msg;
  end if;
end $$;

create temp table badge_test_ctx (
  admin_id uuid not null, target_id uuid not null,
  username text not null, order_id uuid
) on commit drop;

-- ------------------------------------------------------------ seed users
do $$
declare
  v_admin uuid := gen_random_uuid();
  v_target uuid := gen_random_uuid();
  v_username text := 'zzbadgetest' || substr(md5(random()::text), 1, 8);
begin
  insert into badge_test_ctx values (v_admin, v_target, v_username, null);
  insert into auth.users (id, email) values
    (v_admin,  'zz-badge-test-admin-'  || v_admin  || '@example.invalid'),
    (v_target, 'zz-badge-test-target-' || v_target || '@example.invalid');
  insert into public.profiles (user_id, username, date_of_birth) values
    (v_admin,  v_username || 'adm', date '1990-01-01'),
    (v_target, v_username,          date '1990-01-01')
  on conflict (user_id) do update
    set username = excluded.username,
        date_of_birth = excluded.date_of_birth;
  insert into public.user_roles (user_id, role)
  values (v_admin, 'super_admin');
end $$;

-- ------------------------------------------- no badge: can purchase path
do $$
declare c badge_test_ctx%rowtype; v jsonb;
begin
  select * into c from badge_test_ctx;
  perform pg_temp.act_as(c.target_id);
  v := public.get_my_verification_badge_status();
  perform pg_temp.assert(v ->> 'active' = 'false'
    and v ->> 'status' = 'none' and v ->> 'source' is null
    and v ->> 'tier' is null and v ->> 'can_purchase' = 'true'
    and v ->> 'profile_is_verified' = 'false',
    'no-badge status: ' || v::text);
  -- No identity application yet: order creation must reach (and fail)
  -- the identity check, not the duplicate guard.
  v := public.badge_create_purchase_order('monthly', 'card');
  perform pg_temp.assert(v ->> 'success' = 'false'
    and v ->> 'error' ilike '%identity%',
    'no-badge create order reaches identity check: ' || v::text);
end $$;

-- ------------------------------- admin grant monthly -> duplicate blocked
do $$
declare c badge_test_ctx%rowtype; v jsonb; v_blocked boolean := false;
begin
  select * into c from badge_test_ctx;
  perform pg_temp.act_as(c.admin_id);
  v := public.admin_grant_verification_badge(
         c.target_id, 'monthly', 'rollback test grant');
  perform pg_temp.assert(v ->> 'success' = 'true', 'grant monthly: ' || v::text);

  perform pg_temp.act_as(c.target_id);
  v := public.get_my_verification_badge_status();
  perform pg_temp.assert(v ->> 'active' = 'true'
    and v ->> 'status' = 'active' and v ->> 'source' = 'manual'
    and v ->> 'tier' = 'monthly'
    and (v ->> 'expires_at')::timestamptz
          between now() + interval '29 days' and now() + interval '31 days'
    and v ->> 'can_purchase' = 'false' and v ->> 'can_renew' = 'false'
    and v ->> 'renewal_mode' = 'manual_after_expiry'
    and v ->> 'purchase_block_code' = 'already_verified_active_badge'
    and v ->> 'profile_is_verified' = 'true',
    'manual monthly status: ' || v::text);

  v := public.badge_create_purchase_order('monthly', 'card');
  perform pg_temp.assert(v ->> 'success' = 'false'
    and v ->> 'code' = 'already_verified_active_badge',
    'duplicate monthly order blocked: ' || v::text);
  v := public.badge_create_purchase_order('permanent', 'card');
  perform pg_temp.assert(v ->> 'success' = 'false'
    and v ->> 'code' = 'already_verified_active_badge',
    'duplicate permanent order blocked: ' || v::text);

  -- Backstop trigger: a direct order insert must also fail closed.
  begin
    insert into public.badge_purchase_orders (user_id, plan, amount_kes)
    values (c.target_id, 'monthly', 200);
  exception when others then
    v_blocked := sqlerrm like '%ALREADY_VERIFIED_ACTIVE_BADGE%';
  end;
  perform pg_temp.assert(v_blocked, 'direct order insert blocked by trigger');
end $$;

-- ------------------------------------------------- revoke monthly -> free
do $$
declare c badge_test_ctx%rowtype; v jsonb;
begin
  select * into c from badge_test_ctx;
  perform pg_temp.act_as(c.admin_id);
  v := public.admin_revoke_verification_badge(
         c.target_id, 'rollback test revoke', false);
  perform pg_temp.assert(v ->> 'success' = 'true'
    and v ->> 'status' = 'revoked', 'revoke monthly: ' || v::text);
  perform pg_temp.act_as(c.target_id);
  v := public.get_my_verification_badge_status();
  perform pg_temp.assert(v ->> 'active' = 'false'
    and v ->> 'status' = 'revoked' and v ->> 'source' = 'manual'
    and v ->> 'tier' = 'monthly' and v ->> 'can_purchase' = 'true'
    and v ->> 'profile_is_verified' = 'false',
    'revoked monthly status: ' || v::text);
end $$;

-- --------------------- grant permanent, revoke, then re-buy must be allowed
do $$
declare c badge_test_ctx%rowtype; v jsonb; v_blocked boolean := false;
begin
  select * into c from badge_test_ctx;
  perform pg_temp.act_as(c.admin_id);
  perform public.admin_grant_verification_badge(
    c.target_id, 'permanent', 'rollback test grant');
  perform pg_temp.act_as(c.target_id);
  v := public.get_my_verification_badge_status();
  perform pg_temp.assert(v ->> 'active' = 'true'
    and v ->> 'source' = 'manual' and v ->> 'tier' = 'permanent'
    and v ->> 'expires_at' is null and v ->> 'can_purchase' = 'false',
    'manual permanent status: ' || v::text);
  perform pg_temp.act_as(c.admin_id);
  perform public.admin_revoke_verification_badge(
    c.target_id, 'rollback test revoke', false);

  -- Approved identity for both plans (legal name normalizes to username).
  insert into public.badge_identity_applications
    (user_id, legal_name, date_of_birth, handle_at_submission,
     id_document_type, id_document_key, id_document_sha256, status,
     payment_name_match, requested_plan)
  values
    (c.target_id, c.username, date '1990-01-01', c.username,
     'national_id', 'test/throwaway', repeat('0', 64), 'approved',
     true, 'permanent');

  perform pg_temp.act_as(c.target_id);
  v := public.get_my_verification_badge_status();
  perform pg_temp.assert(v ->> 'status' = 'revoked'
    and v ->> 'can_purchase' = 'true',
    'revoked permanent can purchase again: ' || v::text);
  v := public.badge_create_purchase_order('permanent', 'card');
  perform pg_temp.assert(v ->> 'success' = 'true'
    and v ->> 'order_id' is not null,
    're-buy after revoked permanent creates order: ' || v::text);
  update badge_test_ctx set order_id = (v ->> 'order_id')::uuid;

  -- A second live checkout (either plan) must not be created.
  v := public.badge_create_purchase_order('permanent', 'card');
  perform pg_temp.assert(v ->> 'success' = 'false',
    'second permanent checkout blocked: ' || v::text);
  begin
    insert into public.badge_purchase_orders (user_id, plan, amount_kes)
    values (c.target_id, 'monthly', 200);
  exception when others then
    v_blocked := sqlerrm like '%BADGE_PURCHASE_ALREADY_IN_PROGRESS%';
  end;
  perform pg_temp.assert(v_blocked,
    'cross-plan direct order insert blocked by trigger');

  update public.badge_purchase_orders set status = 'expired'
  where user_id = c.target_id and status in ('pending', 'initialized');
end $$;

-- ------------------------------------------------ legacy holder (the 11)
do $$
declare c badge_test_ctx%rowtype; v jsonb;
begin
  select * into c from badge_test_ctx;
  insert into public.verification_badges
    (user_id, granted_by, entitlement_type, badge_type, expires_at, status,
     purchase_order_id, last_purchase_order_id,
     revoked_at, revoked_by, revoke_reason)
  values (c.target_id, null, 'legacy', 'verified', null, 'active',
          null, null, null, null, null)
  on conflict (user_id) do update set
    granted_by = null, entitlement_type = 'legacy', badge_type = 'verified',
    expires_at = null, status = 'active', purchase_order_id = null,
    last_purchase_order_id = null,
    revoked_at = null, revoked_by = null, revoke_reason = null;

  perform pg_temp.act_as(c.target_id);
  v := public.get_my_verification_badge_status();
  perform pg_temp.assert(v ->> 'active' = 'true'
    and v ->> 'source' = 'legacy' and v ->> 'tier' = 'permanent'
    and v ->> 'entitlement_type' = 'legacy'
    and v ->> 'can_purchase' = 'false'
    and v ->> 'profile_is_verified' = 'true',
    'legacy status: ' || v::text);
  v := public.badge_create_purchase_order('permanent', 'card');
  perform pg_temp.assert(v ->> 'code' = 'already_verified_active_badge',
    'legacy holder duplicate buy blocked: ' || v::text);

  perform pg_temp.act_as(c.admin_id);
  perform public.admin_revoke_verification_badge(
    c.target_id, 'rollback test revoke', false);
  perform pg_temp.act_as(c.target_id);
  v := public.get_my_verification_badge_status();
  perform pg_temp.assert(v ->> 'status' = 'revoked'
    and v ->> 'source' = 'legacy' and v ->> 'can_purchase' = 'true',
    'revoked legacy status: ' || v::text);
end $$;

-- --------------------------------------- purchased monthly + renewal modes
do $$
declare c badge_test_ctx%rowtype; v jsonb; v_order uuid;
begin
  select * into c from badge_test_ctx;
  update public.badge_identity_applications
     set requested_plan = 'monthly' where user_id = c.target_id;
  perform pg_temp.act_as(c.target_id);
  v := public.badge_create_purchase_order('monthly', 'card');
  perform pg_temp.assert(v ->> 'success' = 'true',
    'monthly order after revoke: ' || v::text);
  v_order := (v ->> 'order_id')::uuid;

  -- Simulate badge_apply_verified_payment's approved-payment state
  -- (paid badges carry granted_by = buyer; source must still read
  -- 'purchased' because purchase_order_id wins).
  update public.badge_purchase_orders set status = 'active'
  where id = v_order;
  update public.verification_badges set
    entitlement_type = 'monthly', badge_type = 'verified',
    status = 'active', expires_at = now() + interval '30 days',
    purchase_order_id = v_order, last_purchase_order_id = null,
    granted_by = c.target_id, granted_at = now(),
    revoked_at = null, revoked_by = null, revoke_reason = null
  where user_id = c.target_id;
  insert into public.badge_subscriptions
    (user_id, order_id, status, renewal_channel,
     current_period_start, current_period_end, cancel_at_period_end)
  values (c.target_id, v_order, 'active', 'card',
          now(), now() + interval '30 days', false);

  v := public.get_my_verification_badge_status();
  perform pg_temp.assert(v ->> 'active' = 'true'
    and v ->> 'source' = 'purchased' and v ->> 'tier' = 'monthly'
    and v ->> 'renewal_mode' = 'automatic_subscription'
    and v ->> 'can_purchase' = 'false' and v ->> 'can_renew' = 'false'
    and v #>> '{subscription,status}' = 'active',
    'purchased monthly status: ' || v::text);
  v := public.badge_create_purchase_order('monthly', 'mpesa_manual');
  perform pg_temp.assert(v ->> 'code' = 'already_verified_active_badge',
    'near-term manual renewal order blocked while active: ' || v::text);

  update public.badge_subscriptions set cancel_at_period_end = true
  where user_id = c.target_id;
  v := public.get_my_verification_badge_status();
  perform pg_temp.assert(v ->> 'renewal_mode' = 'manual_after_expiry',
    'cancelled-at-period-end renewal mode: ' || v::text);

  -- Past expiry, expire job not yet run: effective status is expired.
  update public.verification_badges
     set expires_at = now() - interval '1 hour'
   where user_id = c.target_id;
  update public.badge_subscriptions
     set status = 'expired', current_period_end = now() - interval '1 hour'
   where user_id = c.target_id;
  v := public.get_my_verification_badge_status();
  perform pg_temp.assert(v ->> 'active' = 'false'
    and v ->> 'status' = 'expired' and v ->> 'source' = 'purchased'
    and v ->> 'can_purchase' = 'true',
    'expired purchased monthly status: ' || v::text);
  update badge_test_ctx set order_id = v_order;
end $$;

-- --------------------------- purchased permanent, paid revoke keeps source
do $$
declare c badge_test_ctx%rowtype; v jsonb;
begin
  select * into c from badge_test_ctx;
  update public.verification_badges set
    entitlement_type = 'permanent', status = 'active', expires_at = null,
    purchase_order_id = c.order_id, granted_by = c.target_id,
    revoked_at = null, revoked_by = null, revoke_reason = null
  where user_id = c.target_id;
  perform pg_temp.act_as(c.target_id);
  v := public.get_my_verification_badge_status();
  perform pg_temp.assert(v ->> 'active' = 'true'
    and v ->> 'source' = 'purchased' and v ->> 'tier' = 'permanent',
    'purchased permanent status: ' || v::text);

  perform pg_temp.act_as(c.admin_id);
  v := public.admin_revoke_verification_badge(
         c.target_id, 'rollback test paid revoke', true);
  perform pg_temp.assert(v ->> 'success' = 'true'
    and v ->> 'was_purchased' = 'true',
    'paid revoke: ' || v::text);
  perform pg_temp.act_as(c.target_id);
  v := public.get_my_verification_badge_status();
  perform pg_temp.assert(v ->> 'status' = 'revoked'
    and v ->> 'source' = 'purchased' and v ->> 'can_purchase' = 'true'
    and v ->> 'profile_is_verified' = 'false',
    'revoked purchased status keeps source: ' || v::text);
end $$;

-- ------------------------------------------------------ unauthenticated
do $$
declare v_blocked boolean := false;
begin
  perform pg_temp.act_as(null);
  begin
    perform public.get_my_verification_badge_status();
  exception when others then
    v_blocked := sqlerrm like '%Authentication required%';
  end;
  perform pg_temp.assert(v_blocked, 'unauthenticated status call rejected');
  raise notice 'badge dashboard state rollback test: ALL ASSERTIONS PASSED';
end $$;

rollback;

-- Must return 0: the throwaway users (and everything they touched)
-- were rolled back.
select count(*) as throwaway_users_remaining
from auth.users
where email like 'zz-badge-test-%@example.invalid';
