-- BanterLore verify-both backend (prepared 2027-01-01, NOT applied).
--
-- One backend truth for BOTH surfaces:
--   * Admin Center > Verification > Verified tab
--   * Admin Center > Verification & Monetization > holders list
-- Both must call admin_list_badge_holders / admin_grant_verification_badge /
-- admin_revoke_verification_badge (legacy admin_set_verification_badge kept
-- as a compatible wrapper). No direct client writes to verification_badges.
--
-- Live preflight evidence (read-only, 2027-01-01, ref yjninmwqalgwkqbqythw):
--   verification_badges 11 rows, all entitlement_type='legacy',
--   badge_type='verified', purchase_order_id IS NULL, granted_by IS NULL
--   (legacy/manually verified), all active; profiles.is_verified true 11,
--   0 mismatches either way. Purchased holders 0; badge_purchase_orders 2
--   (1 monthly expired, 1 permanent expired, 0 paid); badge_subscriptions 0;
--   creator_monetization_entitlements 0. user_roles: exactly 1 super_admin,
--   0 admin. admin_list_badge_holders + admin_set_verification_badge already
--   exist live (super-admin gated) but revoke DELETEs the row, purchased
--   revoke is refused outright, there is no status/reason, and the profile
--   sync trigger counts expired badges as verified.
--
-- What changes here:
--   1. verification_badges gains status ('active'|'revoked'|'expired'),
--      revoked_at/revoked_by/revoke_reason, last_purchase_order_id.
--      Revoke/expire NEVER delete the badge row and NEVER touch
--      badge_purchase_orders / badge_subscription_payments /
--      badge_refund_records (payment history is preserved verbatim).
--   2. Purchased monthly/permanent badges CAN be removed by the super
--      admin, but only with p_confirm_paid_revoke=true (UI must warn:
--      paid badge, no automatic refund, Paystack subscription is cancelled
--      locally only and must also be cancelled/refunded in Paystack).
--      The order link moves purchase_order_id -> last_purchase_order_id so
--      source derivation and monetization sync stop treating it as paid,
--      while the order itself stays untouched for history/refund.
--   3. Monthly revoke cancels local badge_subscriptions rows; permanent
--      revoke marks creator_monetization_entitlements 'revoked'.
--   4. profiles.is_verified (+verified_at) syncs from ACTIVE, unexpired
--      badges only, on every badge insert/update/delete.
--   5. Every actual grant/revoke writes admin_audit_logs AND
--      badge_admin_audit in the same transaction (before/after metadata).
--   6. Direct client writes are closed: verification_badges write grants
--      revoked from anon/authenticated, manage policy tightened from
--      is_platform_admin() to super-admin only, public SELECT narrowed to
--      display-safe columns (notes/revoke_reason/order ids no longer public).
--
-- Idempotent: safe to re-run. Whole file is one transaction; preflight
-- fails closed (nothing changes) if the live schema differs.
-- Apply order: after 20270101150000_admin_center_combined.sql and
-- 20270101170000_verification_fix_c.sql (both already reflected live:
-- bl_is_super_admin/bl_require_super_admin/bl_admin_audit and
-- verification_badges.badge_type exist). Does NOT promote anyone: if there
-- is no super_admin it refuses to apply, so Hillary cannot be locked out.

begin;

-- ---------------------------------------------------------------- preflight
do $$
declare
  v_missing text;
  v_super int;
begin
  select string_agg(req.tbl || '.' || req.col, ', ' order by req.tbl, req.col)
    into v_missing
  from (values
    ('verification_badges','id'),('verification_badges','user_id'),
    ('verification_badges','granted_by'),('verification_badges','granted_at'),
    ('verification_badges','meets_criteria'),('verification_badges','notes'),
    ('verification_badges','entitlement_type'),('verification_badges','expires_at'),
    ('verification_badges','purchase_order_id'),('verification_badges','badge_type'),
    ('profiles','id'),('profiles','user_id'),('profiles','username'),
    ('profiles','display_name'),('profiles','avatar_url'),
    ('profiles','is_verified'),('profiles','verified_at'),
    ('user_roles','user_id'),('user_roles','role'),
    ('badge_purchase_orders','id'),('badge_purchase_orders','user_id'),
    ('badge_purchase_orders','plan'),('badge_purchase_orders','status'),
    ('badge_subscriptions','id'),('badge_subscriptions','user_id'),
    ('badge_subscriptions','order_id'),('badge_subscriptions','status'),
    ('badge_subscriptions','paystack_subscription_code'),
    ('badge_subscriptions','current_period_end'),
    ('badge_subscriptions','cancel_at_period_end'),
    ('badge_subscriptions','updated_at'),
    ('creator_monetization_entitlements','user_id'),
    ('creator_monetization_entitlements','status'),
    ('creator_monetization_entitlements','source_badge_id'),
    ('creator_monetization_entitlements','updated_at'),
    ('admin_audit_logs','actor_id'),('admin_audit_logs','actor_roles'),
    ('admin_audit_logs','action'),('admin_audit_logs','target_type'),
    ('admin_audit_logs','target_count'),('admin_audit_logs','title'),
    ('admin_audit_logs','metadata'),
    ('badge_admin_audit','actor_user_id'),('badge_admin_audit','target_user_id'),
    ('badge_admin_audit','action'),('badge_admin_audit','entity_type'),
    ('badge_admin_audit','entity_id'),('badge_admin_audit','details')
  ) as req(tbl, col)
  where not exists (
    select 1 from information_schema.columns c
    where c.table_schema = 'public' and c.table_name = req.tbl
      and c.column_name = req.col);
  if v_missing is not null then
    raise exception 'verify-both preflight: missing columns: %', v_missing
      using errcode = '42703';
  end if;

  if to_regprocedure('public.bl_require_super_admin()') is null
     or to_regprocedure('public.bl_is_super_admin()') is null
     or to_regprocedure('public.bl_admin_audit(text,text,text,jsonb)') is null then
    raise exception 'verify-both preflight: super-admin helpers missing; apply admin-center combined migration first'
      using errcode = '42703';
  end if;

  select count(*) into v_super from public.user_roles where role = 'super_admin';
  if v_super = 0 then
    raise exception 'verify-both preflight: no super_admin exists; promote Hillary first or these RPCs lock everyone out'
      using errcode = '42501';
  elsif v_super > 1 then
    raise notice 'verify-both preflight: % super_admins exist (expected exactly 1: Hillary)', v_super;
  end if;
end $$;

-- ------------------------------------------------------------- status columns
alter table public.verification_badges
  add column if not exists status text not null default 'active',
  add column if not exists revoked_at timestamptz,
  add column if not exists revoked_by uuid,
  add column if not exists revoke_reason text,
  add column if not exists last_purchase_order_id uuid
    references public.badge_purchase_orders(id) on delete set null;

do $$ begin
  if not exists (select 1 from pg_constraint
                 where conname = 'verification_badges_status_check'
                   and conrelid = 'public.verification_badges'::regclass) then
    alter table public.verification_badges
      add constraint verification_badges_status_check
      check (status in ('active','revoked','expired'));
  end if;
end $$;

-- Backfill only rows that are plainly lapsed and were never revoked.
-- (Live today: 0 rows match; all 11 legacy holders stay 'active'.)
update public.verification_badges
   set status = 'expired'
 where status = 'active' and revoked_at is null
   and expires_at is not null and expires_at <= now();

create index if not exists verification_badges_active_idx
  on public.verification_badges (user_id) where status = 'active';

-- ------------------------------------------------- profile badge-state sync
-- is_verified is THE display truth everywhere (profile, feed, comments).
-- Only an active, unexpired badge counts. Replaces the live trigger fn,
-- which counted any badge row (incl. expired) as verified.
create or replace function public.sync_profile_is_verified_from_badges()
returns trigger language plpgsql security definer set search_path = ''
as $$
declare
  v_target uuid := coalesce(new.user_id, old.user_id);
  v_active boolean;
begin
  if v_target is null then return coalesce(new, old); end if;
  select exists (
    select 1 from public.verification_badges vb
    where vb.status = 'active'
      and (vb.expires_at is null or vb.expires_at > now())
      and (vb.user_id = v_target
           or vb.user_id in (select p.id from public.profiles p where p.user_id = v_target)
           or vb.user_id in (select p.user_id from public.profiles p where p.id = v_target))
  ) into v_active;
  -- Profile guard triggers exempt this internal sync (same bypass the
  -- existing expire job uses); username/handle fields are not touched.
  perform set_config('app.bypass_profile_guard', 'on', true);
  update public.profiles
     set is_verified = v_active,
         verified_at = case when v_active then coalesce(verified_at, now())
                            else null end
   where user_id = v_target or id = v_target;
  return coalesce(new, old);
end $$;
revoke all on function public.sync_profile_is_verified_from_badges()
  from public, anon, authenticated;

drop trigger if exists trg_sync_profile_is_verified on public.verification_badges;
create trigger trg_sync_profile_is_verified
  after insert or update or delete on public.verification_badges
  for each row execute function public.sync_profile_is_verified_from_badges();

-- Permanent monetization entitlement follows badge status: a revoked or
-- expired permanent badge must not (re)create an entitlement, and an
-- existing entitlement sourced from it is marked revoked, not deleted.
create or replace function public.bl_sync_permanent_entitlement_from_badge()
returns trigger language plpgsql security definer set search_path = ''
as $$
begin
  if new.entitlement_type = 'permanent' and new.status = 'active'
     and new.purchase_order_id is not null then
    perform public.bl_sync_permanent_monetization_entitlement(new.user_id);
  elsif new.status in ('revoked','expired') then
    update public.creator_monetization_entitlements
       set status = 'revoked', updated_at = now()
     where user_id = new.user_id and source_badge_id = new.id
       and status <> 'revoked';
  end if;
  return new;
end $$;
revoke all on function public.bl_sync_permanent_entitlement_from_badge()
  from public, anon, authenticated;
-- Trigger bl_sync_permanent_entitlement_badge already points at this fn.

-- Monthly expiry keeps history: mark expired instead of DELETE.
-- (Cron caller unchanged; returns number of badges expired.)
create or replace function public.expire_monthly_badge_entitlements()
returns integer language plpgsql security definer set search_path = ''
as $$
declare v_count integer;
begin
  update public.badge_subscriptions
     set status = 'expired', updated_at = now()
   where status in ('active','past_due','cancelled')
     and current_period_end is not null and current_period_end <= now();
  with expired as (
    update public.verification_badges
       set status = 'expired'
     where entitlement_type = 'monthly' and status = 'active'
       and expires_at is not null and expires_at <= now()
    returning user_id
  )
  select count(*) into v_count from expired;
  -- trg_sync_profile_is_verified clears profiles.is_verified per row.
  return v_count;
end $$;
revoke all on function public.expire_monthly_badge_entitlements()
  from public, anon, authenticated;

-- Username lock follows ACTIVE badges only (a revoked monthly/permanent
-- badge no longer locks; permanent identity approval still locks via the
-- applications clause, unchanged from live).
create or replace function public.enforce_badge_handle_lock()
returns trigger language plpgsql security definer
set search_path = 'public', 'pg_temp'
as $$
begin
  if new.username is distinct from old.username then
    if current_setting('app.bypass_profile_guard', true) = 'on'
       or current_setting('app.approved_badge_handle_change', true) = 'on'
       or public.is_trusted_db_bypass() then
      return new;
    end if;
    if exists (select 1 from public.badge_identity_applications a
                where a.user_id = old.user_id and a.status = 'approved'
                  and a.requested_plan = 'permanent')
       or exists (select 1 from public.verification_badges b
                   where b.user_id = old.user_id and b.entitlement_type = 'permanent'
                     and b.status = 'active') then
      raise exception 'Your legal-name username is permanently locked after permanent identity approval'
        using errcode = '42501';
    end if;
    if exists (select 1 from public.badge_subscriptions s
                where s.user_id = old.user_id and s.status = 'active'
                  and s.current_period_end > now())
       or exists (select 1 from public.verification_badges b
                   where b.user_id = old.user_id and b.entitlement_type = 'monthly'
                     and b.status = 'active'
                     and (b.expires_at is null or b.expires_at > now())) then
      raise exception 'Your username is locked while your monthly verification is active'
        using errcode = '42501';
    end if;
  end if;
  return new;
end $$;
revoke all on function public.enforce_badge_handle_lock()
  from public, anon, authenticated;

-- ---------------------------------------------------------------- audit helper
-- Internal only. Writes both audit tables in the caller's transaction.
create or replace function public.bl_badge_audit(
  p_action text, p_target_user_id uuid, p_badge_id uuid, p_metadata jsonb)
returns void language plpgsql security definer set search_path = ''
as $$
begin
  perform public.bl_admin_audit(p_action, 'verification_badges',
    'Verification badge ' || split_part(p_action, '.', 2),
    coalesce(p_metadata, '{}'::jsonb)
      || jsonb_build_object('target_user_id', p_target_user_id,
                            'badge_id', p_badge_id));
  insert into public.badge_admin_audit
    (actor_user_id, target_user_id, action, entity_type, entity_id, details)
  values (auth.uid(), p_target_user_id, p_action, 'verification_badges',
          p_badge_id, coalesce(p_metadata, '{}'::jsonb));
end $$;
revoke all on function public.bl_badge_audit(text,uuid,uuid,jsonb)
  from public, anon, authenticated;

-- ------------------------------------------------------------------- holders
-- Same signature/return shape as live, extended (backwards compatible):
-- default = ACTIVE holders only (the 11 legacy holders today), so both
-- admin surfaces show the same list. p_source additionally accepts
-- 'revoked' | 'expired' | 'all' for history views; p_entitlement also
-- accepts 'admin'. Each holder carries can_remove /
-- requires_paid_warning / warning so the UI can warn before removing a
-- paid badge without re-deriving business rules.
create or replace function public.admin_list_badge_holders(
  p_source text default null,        -- purchased|admin_granted|legacy_unknown|revoked|expired|all
  p_entitlement text default null,   -- monthly|permanent|legacy|admin
  p_search text default null,
  p_limit int default 200,
  p_offset int default 0)
returns jsonb language plpgsql stable security definer set search_path = ''
as $$
declare
  v_limit int := least(greatest(coalesce(p_limit, 200), 1), 1000);
  v_offset int := greatest(coalesce(p_offset, 0), 0);
begin
  perform public.bl_require_super_admin();
  if p_source is not null and p_source not in
     ('purchased','admin_granted','legacy_unknown','revoked','expired','all') then
    raise exception 'Invalid source filter' using errcode = '22023';
  end if;
  if p_entitlement is not null and p_entitlement not in
     ('monthly','permanent','legacy','admin') then
    raise exception 'Invalid entitlement filter' using errcode = '22023';
  end if;
  return (
    with holders as (
      select b.id, b.user_id, b.granted_by, b.granted_at, b.entitlement_type,
             b.badge_type, b.status, b.expires_at, b.purchase_order_id,
             b.last_purchase_order_id, b.revoked_at, b.revoked_by,
             b.revoke_reason, b.notes,
             case when b.purchase_order_id is not null then 'purchased'
                  when b.granted_by is not null then 'admin_granted'
                  else 'legacy_unknown' end as source,
             (b.status = 'active'
              and (b.expires_at is null or b.expires_at > now())) as is_active,
             p.username, p.display_name, p.avatar_url,
             coalesce(p.is_verified, false) as is_verified,
             s.status as subscription_status,
             s.current_period_end as subscription_current_period_end,
             (s.paystack_subscription_code is not null) as has_paystack_subscription,
             (b.status = 'active') as can_remove,
             (b.status = 'active' and b.purchase_order_id is not null)
               as requires_paid_warning,
             case when b.status = 'active' and b.purchase_order_id is not null
                  then 'Paid ' || b.entitlement_type || ' badge. Removing it '
                       || 'does not refund the payment and does not cancel '
                       || 'the Paystack subscription; handle refund/cancel '
                       || 'in Paystack separately.'
                  end as warning
      from public.verification_badges b
      left join public.profiles p on p.user_id = b.user_id
      left join lateral (
        select bs.status, bs.current_period_end, bs.paystack_subscription_code
        from public.badge_subscriptions bs
        where bs.user_id = b.user_id
        order by bs.created_at desc nulls last limit 1
      ) s on true
    ), filtered as (
      select * from holders h
      where (case
               when p_source is null then h.is_active
               when p_source = 'all' then true
               when p_source in ('revoked','expired') then h.status = p_source
               else h.is_active and h.source = p_source end)
        and (p_entitlement is null or h.entitlement_type = p_entitlement)
        and (p_search is null or btrim(p_search) = ''
             or h.username ilike '%' || btrim(p_search) || '%'
             or h.display_name ilike '%' || btrim(p_search) || '%'
             or h.user_id::text = btrim(p_search))
    )
    select jsonb_build_object(
      'total', (select count(*) from filtered),
      'counts', (select jsonb_build_object(
          -- legacy keys: now over ACTIVE holders (what both tabs show)
          'purchased', count(*) filter (where is_active and source = 'purchased'),
          'admin_granted', count(*) filter (where is_active and source = 'admin_granted'),
          'legacy_unknown', count(*) filter (where is_active and source = 'legacy_unknown'),
          'monthly', count(*) filter (where is_active and entitlement_type = 'monthly'),
          'permanent', count(*) filter (where is_active and entitlement_type = 'permanent'),
          'legacy', count(*) filter (where is_active and entitlement_type = 'legacy'),
          'admin', count(*) filter (where is_active and entitlement_type = 'admin'),
          'active', count(*) filter (where is_active),
          'revoked', count(*) filter (where status = 'revoked'),
          'expired', count(*) filter (where status = 'expired'
                                        or (status = 'active' and not is_active)),
          'all', count(*))
        from holders),
      'holders', coalesce((select jsonb_agg(to_jsonb(f)
                              order by f.granted_at desc nulls last)
        from (select * from filtered
              order by granted_at desc nulls last
              limit v_limit offset v_offset) f), '[]'::jsonb))
  );
end $$;
revoke all on function public.admin_list_badge_holders(text,text,text,int,int)
  from public, anon;
grant execute on function public.admin_list_badge_holders(text,text,text,int,int)
  to authenticated;

-- ------------------------------------------------------------- grant / revoke
-- Core writer. p_badge_type accepts entitlement names
-- (monthly|permanent|legacy|admin) or display badge types
-- (verified|blue|red|...): display types map to entitlement 'legacy'
-- unless an entitlement name is given, preserving existing callers
-- (web Verification tab 'verified', admin-mobile-api 'blue', artist 'red').
create or replace function public.admin_set_verification_badge(
  p_target_user_id uuid,
  p_grant boolean,
  p_badge_type text default 'verified',
  p_reason text default null,
  p_confirm_paid_revoke boolean default false)
returns jsonb language plpgsql security definer set search_path = ''
as $$
declare
  v_actor uuid := auth.uid();
  v_type text := lower(btrim(coalesce(p_badge_type, 'verified')));
  v_entitlement text;
  v_display text;
  v_existing public.verification_badges%rowtype;
  v_found boolean;
  v_before jsonb;
  v_subs jsonb := '[]'::jsonb;
  v_paid boolean := false;
begin
  perform public.bl_require_super_admin();
  if p_target_user_id is null then
    raise exception 'Target user required' using errcode = '22023';
  end if;
  if p_grant is null then
    raise exception 'p_grant is required: pass true to grant or false to revoke (omitting it changes nothing)'
      using errcode = '22023';
  end if;
  if not exists (select 1 from public.profiles
                  where user_id = p_target_user_id or id = p_target_user_id) then
    raise exception 'Target profile not found' using errcode = 'P0002';
  end if;

  v_entitlement := case when v_type in ('monthly','permanent','legacy','admin')
                        then v_type else 'legacy' end;
  v_display := case when v_type in ('monthly','permanent','legacy','admin','')
                    then 'verified' else v_type end;

  select * into v_existing from public.verification_badges
   where user_id = p_target_user_id for update;
  v_found := found;
  v_before := case when v_found then jsonb_build_object(
      'status', v_existing.status,
      'entitlement_type', v_existing.entitlement_type,
      'badge_type', v_existing.badge_type,
      'purchase_order_id', v_existing.purchase_order_id,
      'granted_by', v_existing.granted_by,
      'expires_at', v_existing.expires_at) end;
  v_paid := v_found and v_existing.purchase_order_id is not null;

  if p_grant then
    if v_found and v_existing.status = 'active' and v_paid then
      raise exception 'User holds an active purchased % badge; remove it first (paid-revoke confirmation) before granting manually',
        v_existing.entitlement_type using errcode = '22023';
    end if;
    if v_found and v_existing.status = 'active'
       and v_existing.entitlement_type = v_entitlement
       and v_existing.badge_type = v_display
       and (v_entitlement <> 'monthly'
            or (v_existing.expires_at is not null and v_existing.expires_at > now())) then
      return jsonb_build_object('success', true, 'changed', false,
        'target_user_id', p_target_user_id, 'granted', true,
        'status', 'active', 'entitlement_type', v_entitlement,
        'badge_type', v_display, 'note', 'Already verified with this badge');
    end if;
    insert into public.verification_badges
      (user_id, granted_by, granted_at, meets_criteria, notes,
       entitlement_type, badge_type, expires_at, status,
       purchase_order_id, last_purchase_order_id,
       revoked_at, revoked_by, revoke_reason)
    values (p_target_user_id, v_actor, now(), true,
            coalesce(nullif(btrim(coalesce(p_reason, '')), ''),
                     'Admin-granted (' || v_type || ')'),
            v_entitlement, v_display,
            case when v_entitlement = 'monthly'
                 then now() + interval '30 days' end,
            'active', null,
            case when v_found then coalesce(v_existing.last_purchase_order_id,
                                            v_existing.purchase_order_id) end,
            null, null, null)
    on conflict (user_id) do update set
      granted_by = excluded.granted_by, granted_at = excluded.granted_at,
      meets_criteria = true, notes = excluded.notes,
      entitlement_type = excluded.entitlement_type,
      badge_type = excluded.badge_type, expires_at = excluded.expires_at,
      status = 'active', purchase_order_id = null,
      last_purchase_order_id = coalesce(
        public.verification_badges.last_purchase_order_id,
        public.verification_badges.purchase_order_id),
      revoked_at = null, revoked_by = null, revoke_reason = null
    returning * into v_existing;
    perform public.bl_badge_audit('badge.granted', p_target_user_id,
      v_existing.id, jsonb_build_object(
        'before', v_before, 'reason', p_reason,
        'entitlement_type', v_entitlement, 'badge_type', v_display,
        'source', 'admin_granted', 'expires_at', v_existing.expires_at));
    return jsonb_build_object('success', true, 'changed', true,
      'target_user_id', p_target_user_id, 'granted', true,
      'status', 'active', 'source', 'admin_granted',
      'entitlement_type', v_entitlement, 'badge_type', v_display,
      'expires_at', v_existing.expires_at, 'is_verified', true);
  end if;

  -- revoke
  if not v_found then
    return jsonb_build_object('success', true, 'changed', false,
      'target_user_id', p_target_user_id, 'granted', false,
      'note', 'No badge to revoke');
  end if;
  if v_existing.status = 'revoked' then
    return jsonb_build_object('success', true, 'changed', false,
      'target_user_id', p_target_user_id, 'granted', false,
      'status', 'revoked', 'revoked_at', v_existing.revoked_at,
      'note', 'Already revoked');
  end if;
  if v_existing.status = 'expired'
     or (v_existing.expires_at is not null and v_existing.expires_at <= now()) then
    update public.verification_badges set status = 'expired'
     where id = v_existing.id returning * into v_existing;
    return jsonb_build_object('success', true, 'changed', false,
      'target_user_id', p_target_user_id, 'granted', false,
      'status', 'expired', 'note', 'Badge already expired');
  end if;
  if v_paid and not coalesce(p_confirm_paid_revoke, false) then
    raise exception 'PAID_BADGE_CONFIRM_REQUIRED: this is a purchased % badge. Confirm the paid-revoke warning (no automatic refund; cancel/refund in Paystack separately) and retry with p_confirm_paid_revoke=true',
      v_existing.entitlement_type using errcode = '22023';
  end if;

  -- Local subscription state only; Paystack itself is NOT called from SQL.
  with cancelled as (
    update public.badge_subscriptions
       set status = 'cancelled', cancel_at_period_end = true, updated_at = now()
     where user_id = p_target_user_id
       and status in ('pending','active','past_due')
    returning id, paystack_subscription_code, current_period_end
  )
  select coalesce(jsonb_agg(jsonb_build_object(
           'subscription_id', id,
           'paystack_subscription_code', paystack_subscription_code,
           'current_period_end', current_period_end)), '[]'::jsonb)
    into v_subs from cancelled;

  update public.verification_badges
     set status = 'revoked', revoked_at = now(), revoked_by = v_actor,
         revoke_reason = nullif(btrim(coalesce(p_reason, '')), ''),
         last_purchase_order_id = coalesce(last_purchase_order_id,
                                           purchase_order_id),
         purchase_order_id = null
   where id = v_existing.id
  returning * into v_existing;
  -- trg_sync_profile_is_verified clears profiles.is_verified/verified_at;
  -- bl_sync_permanent_entitlement_badge revokes monetization entitlement.
  -- badge_purchase_orders / payments / refunds are deliberately untouched.

  perform public.bl_badge_audit('badge.revoked', p_target_user_id,
    v_existing.id, jsonb_build_object(
      'before', v_before, 'reason', p_reason, 'was_purchased', v_paid,
      'paid_revoke_confirmed', coalesce(p_confirm_paid_revoke, false),
      'last_purchase_order_id', v_existing.last_purchase_order_id,
      'subscriptions_cancelled_locally', v_subs));
  return jsonb_build_object('success', true, 'changed', true,
    'target_user_id', p_target_user_id, 'granted', false,
    'status', 'revoked', 'revoked_at', v_existing.revoked_at,
    'was_purchased', v_paid,
    'entitlement_type', v_existing.entitlement_type,
    'last_purchase_order_id', v_existing.last_purchase_order_id,
    'subscriptions_cancelled_locally', v_subs,
    'paystack_action_required', v_paid,
    'is_verified', false);
end $$;
revoke all on function public.admin_set_verification_badge(uuid,boolean,text,text,boolean)
  from public, anon;
grant execute on function public.admin_set_verification_badge(uuid,boolean,text,text,boolean)
  to authenticated;

-- Legacy 3-arg calls stay compatible: the 5-arg function above has
-- defaults for p_reason/p_confirm_paid_revoke, so existing web/native/
-- admin-mobile-api calls with {p_target_user_id,p_grant,p_badge_type}
-- resolve to it (free/legacy revoke works; purchased revoke refuses with
-- PAID_BADGE_CONFIRM_REQUIRED). The old 3-arg function MUST be dropped:
-- keeping both makes every 3-arg call ambiguous in Postgres/PostgREST.
drop function if exists public.admin_set_verification_badge(uuid,boolean,text);

-- Clear names for both admin surfaces (preferred for new UI code).
create or replace function public.admin_grant_verification_badge(
  p_target_user_id uuid,
  p_badge_type text default 'verified',
  p_reason text default null)
returns jsonb language sql security definer set search_path = ''
as $$
  select public.admin_set_verification_badge(
           p_target_user_id, true, p_badge_type, p_reason, false)
$$;
revoke all on function public.admin_grant_verification_badge(uuid,text,text)
  from public, anon;
grant execute on function public.admin_grant_verification_badge(uuid,text,text)
  to authenticated;

create or replace function public.admin_revoke_verification_badge(
  p_target_user_id uuid,
  p_reason text default null,
  p_confirm_paid_revoke boolean default false)
returns jsonb language sql security definer set search_path = ''
as $$
  select public.admin_set_verification_badge(
           p_target_user_id, false, 'verified', p_reason,
           coalesce(p_confirm_paid_revoke, false))
$$;
revoke all on function public.admin_revoke_verification_badge(uuid,text,boolean)
  from public, anon;
grant execute on function public.admin_revoke_verification_badge(uuid,text,boolean)
  to authenticated;

-- ------------------------------------------------------- close direct writes
-- Single truth = the RPCs above. Remove the old platform-admin direct
-- manage policy (any admin could DELETE a badge with no audit/status)
-- and client write grants; narrow public read to display-safe columns.
drop policy if exists verification_badges_admin_manage
  on public.verification_badges;
drop policy if exists verification_badges_super_admin_manage
  on public.verification_badges;
create policy verification_badges_super_admin_manage
  on public.verification_badges for all to authenticated
  using (public.bl_is_super_admin())
  with check (public.bl_is_super_admin());

revoke insert, update, delete, truncate, references, trigger
  on public.verification_badges from anon, authenticated;
revoke select on public.verification_badges from anon, authenticated;
grant select (id, user_id, granted_at, entitlement_type, badge_type,
              status, expires_at)
  on public.verification_badges to anon, authenticated;
-- RLS policies still apply on top of these column grants. The two existing
-- public SELECT policies stay (display reads), now column-narrowed.
-- service_role / definer RPCs / payment writers are unaffected.

commit;
