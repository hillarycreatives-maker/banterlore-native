-- BanterLore workstream D gaps (prepared 2027-01-01; gift section adapted
-- at integration to live schema verified same day: gift_transactions has
-- recipient_id/coin_value/gift_name and virtual_gifts.coin_cost; the
-- receiver_id/coins_spent/share columns are added additively below and
-- both column sets are written so existing readers keep working)
-- Apply AFTER 20270101130000_stops2_5_combined.sql and
-- 20270101150000_admin_center_combined.sql (needs bl_is_super_admin /
-- bl_require_super_admin / bl_admin_audit and the payout admin_review_*
-- columns). One transaction; preflight fails closed, nothing changes,
-- if the live schema differs from audit evidence.
--
-- Contents:
--  1. admin_set_verification_badge: p_grant gets a fail-closed default.
--  2. Gift-send backend: list_virtual_gifts + send_virtual_gift
--     (atomic debit/credit, catalog price, economy receiver %, idempotent).
--  3. Payout dispatch gate: singleton gate default OFF, super-admin
--     toggle (audited), service-only claim/result. Money cannot be
--     dispatched pre-approval or while the gate is off; 'completed'
--     stays signed-provider-webhook-only.
--  4. AI Co-Admin gate: default DISABLED; enabling is super-admin +
--     reason + audit; every proposed action must be pre-audited via
--     admin_log_ai_coadmin_action (allowlist) before execution.

begin;

-- ---------------------------------------------------------------- preflight
do $$
declare v_missing text;
begin
  select string_agg(req.tbl || '.' || req.col, ', ' order by req.tbl, req.col)
    into v_missing
  from (values
    ('wallets','user_id'), ('wallets','balance'), ('wallets','updated_at'),
    ('gift_transactions','id'), ('gift_transactions','sender_id'),
    ('gift_transactions','recipient_id'), ('gift_transactions','gift_id'),
    ('gift_transactions','gift_name'), ('gift_transactions','coin_value'),
    ('gift_transactions','content_id'), ('gift_transactions','content_type'),
    ('virtual_gifts','id'), ('virtual_gifts','name'),
    ('virtual_gifts','coin_cost'), ('virtual_gifts','is_active'),
    ('platform_economy_settings','id'),
    ('platform_economy_settings','gift_receiver_percent'),
    ('profiles','user_id'), ('user_roles','user_id'), ('user_roles','role'),
    ('verification_badges','user_id'), ('verification_badges','granted_by'),
    ('verification_badges','granted_at'), ('verification_badges','entitlement_type'),
    ('verification_badges','expires_at'), ('verification_badges','purchase_order_id'),
    ('verification_badges','notes'), ('verification_badges','meets_criteria'),
    ('withdrawal_requests','id'), ('withdrawal_requests','user_id'),
    ('withdrawal_requests','status'), ('withdrawal_requests','payout_account_id'),
    ('withdrawal_requests','provider_reference'),
    ('withdrawal_requests','amount_usd'), ('withdrawal_requests','amount_local'),
    ('withdrawal_requests','currency_code'), ('withdrawal_requests','updated_at'),
    ('withdrawal_requests','failure_reason'),
    ('withdrawal_requests','admin_review_decision'),
    ('creator_payout_accounts','id'), ('creator_payout_accounts','user_id'),
    ('creator_payout_accounts','provider'),
    ('creator_payout_accounts','provider_account_token'),
    ('creator_payout_accounts','masked_destination'),
    ('creator_payout_accounts','verification_status'),
    ('admin_audit_logs','actor_id'), ('admin_audit_logs','action'),
    ('admin_audit_logs','target_type'), ('admin_audit_logs','metadata')
  ) as req(tbl, col)
  where not exists (
    select 1 from information_schema.columns c
    where c.table_schema = 'public' and c.table_name = req.tbl
      and c.column_name = req.col);
  if v_missing is not null then
    raise exception 'Gaps migration preflight: missing columns: % (apply 20270101150000 first)', v_missing
      using errcode = '42703';
  end if;
  if to_regprocedure('public.bl_require_super_admin()') is null
     or to_regprocedure('public.bl_admin_audit(text,text,text,jsonb)') is null then
    raise exception 'Gaps migration preflight: bl_require_super_admin/bl_admin_audit missing (apply 20270101150000 first)'
      using errcode = '42703';
  end if;
end $$;

-- ------------------------------------------- 1. p_grant fail-closed default
-- Repo migration (20270101150000) defines
--   admin_set_verification_badge(p_target_user_id, p_grant, p_badge_type
--                                default 'verified')
-- so a caller that omits p_grant (the old artist-badge bug sent p_user_id
-- and no p_grant, swallowed by Promise.allSettled) gets an opaque
-- PostgREST signature error. Defaulting p_grant to true would silently
-- GRANT on a forgotten flag; defaulting to false would silently REVOKE.
-- Default NULL + explicit raise: omission fails closed with a clear
-- message and changes nothing. CREATE OR REPLACE cannot change parameter
-- defaults, so drop + recreate inside this transaction and re-grant.
drop function if exists public.admin_set_verification_badge(uuid, boolean, text);
create function public.admin_set_verification_badge(
  p_target_user_id uuid,
  p_grant boolean default null,
  p_badge_type text default 'verified')
returns jsonb language plpgsql security definer set search_path = ''
as $$
declare v_entitlement text; v_existing public.verification_badges%rowtype;
begin
  perform public.bl_require_super_admin();
  if p_target_user_id is null then
    raise exception 'Target user required' using errcode = '22023';
  end if;
  if p_grant is null then
    raise exception 'p_grant is required: pass true to grant or false to revoke (omitting it changes nothing)'
      using errcode = '22023';
  end if;
  select * into v_existing from public.verification_badges
   where user_id = p_target_user_id for update;

  if p_grant then
    v_entitlement := case lower(coalesce(p_badge_type, 'verified'))
      when 'monthly' then 'monthly'
      when 'permanent' then 'permanent'
      else 'legacy' end;
    if found and v_existing.purchase_order_id is not null then
      raise exception 'User holds a purchased badge; use the badge refund/transfer flow'
        using errcode = '22023';
    end if;
    insert into public.verification_badges
      (user_id, granted_by, granted_at, meets_criteria, notes, entitlement_type, expires_at)
    values (p_target_user_id, auth.uid(), now(), true,
            'Admin-granted (' || coalesce(p_badge_type, 'verified') || ')',
            v_entitlement,
            case when v_entitlement = 'monthly' then now() + interval '30 days' end)
    on conflict (user_id) do update set
      granted_by = excluded.granted_by, granted_at = excluded.granted_at,
      meets_criteria = true, notes = excluded.notes,
      entitlement_type = excluded.entitlement_type, expires_at = excluded.expires_at;
  else
    if not found then
      return jsonb_build_object('success', true, 'changed', false,
                                'note', 'No badge to revoke');
    end if;
    if v_existing.purchase_order_id is not null then
      raise exception 'Purchased badge cannot be revoked here; use the badge refund flow'
        using errcode = '22023';
    end if;
    delete from public.verification_badges where user_id = p_target_user_id;
  end if;

  perform public.bl_admin_audit(
    case when p_grant then 'badge.granted' else 'badge.revoked' end,
    'verification_badges', 'Verification badge ' || case when p_grant then 'granted' else 'revoked' end,
    jsonb_build_object('target_user_id', p_target_user_id, 'badge_type', p_badge_type,
                       'entitlement_type', v_entitlement));
  return jsonb_build_object('success', true, 'changed', true,
    'target_user_id', p_target_user_id, 'granted', p_grant,
    'entitlement_type', v_entitlement);
end $$;
revoke all on function public.admin_set_verification_badge(uuid,boolean,text) from public, anon;
grant execute on function public.admin_set_verification_badge(uuid,boolean,text) to authenticated;

-- ------------------------------------------------------- 2. gift-send backend
-- Catalog truth: virtual_gifts (admin catalog, 12 gifts). But
-- gift_transactions.gift_id FK points at gift_catalog (types.ts
-- gift_transactions_gift_id_fkey) and gift_transactions has 0 rows, so
-- repoint the FK to virtual_gifts. If rows ever exist, fail closed and
-- reconcile ids manually instead of guessing.
do $$
declare v_conname text; v_ref text; v_rows bigint;
begin
  select con.conname, ref.relname into v_conname, v_ref
  from pg_constraint con
  join pg_class rel on rel.oid = con.conrelid
  join pg_namespace n on n.oid = rel.relnamespace
  join pg_class ref on ref.oid = con.confrelid
  where n.nspname = 'public' and rel.relname = 'gift_transactions'
    and con.contype = 'f'
    and exists (select 1 from unnest(con.conkey) k
                join pg_attribute a on a.attrelid = rel.oid and a.attnum = k
                where a.attname = 'gift_id')
  limit 1;
  if v_conname is not null and v_ref <> 'virtual_gifts' then
    select count(*) into v_rows from public.gift_transactions;
    if v_rows > 0 then
      raise exception 'gift_transactions has % rows and gift_id FK references %; reconcile catalog ids before repointing to virtual_gifts', v_rows, v_ref
        using errcode = '22023';
    end if;
    execute format('alter table public.gift_transactions drop constraint %I', v_conname);
    v_conname := null;
  end if;
  if v_conname is null then
    alter table public.gift_transactions
      add constraint gift_transactions_gift_id_fkey
      foreign key (gift_id) references public.virtual_gifts(id);
  end if;
end $$;

alter table public.gift_transactions
  add column if not exists idempotency_key uuid,
  add column if not exists receiver_id uuid,
  add column if not exists coins_spent numeric,
  add column if not exists receiver_share numeric,
  add column if not exists platform_share numeric;
create unique index if not exists gift_transactions_idempotency_key_uidx
  on public.gift_transactions (idempotency_key)
  where idempotency_key is not null;

-- Normalized public catalog reader (price/active column names are not in
-- audit evidence beyond aliases the admin writer accepts, so read jsonb).
create or replace function public.list_virtual_gifts()
returns jsonb language sql stable security definer set search_path = ''
as $$
  select coalesce(jsonb_agg(g order by (g ->> 'sort_order')::numeric nulls last,
                                   g ->> 'name'), '[]'::jsonb)
  from (
    select jsonb_build_object(
      'id', to_jsonb(v) -> 'id',
      'name', coalesce(to_jsonb(v) ->> 'name', to_jsonb(v) ->> 'title'),
      'price_coins', coalesce((to_jsonb(v) ->> 'coin_cost')::numeric,
                              (to_jsonb(v) ->> 'price_coins')::numeric,
                              (to_jsonb(v) ->> 'coin_price')::numeric,
                              (to_jsonb(v) ->> 'price')::numeric,
                              (to_jsonb(v) ->> 'cost_coins')::numeric,
                              (to_jsonb(v) ->> 'coins')::numeric),
      'icon_url', coalesce(to_jsonb(v) ->> 'icon_url', to_jsonb(v) ->> 'image_url'),
      'emoji', to_jsonb(v) ->> 'emoji',
      'sort_order', coalesce((to_jsonb(v) ->> 'sort_order')::numeric, 0),
      'is_active', coalesce((to_jsonb(v) ->> 'is_active')::boolean,
                            (to_jsonb(v) ->> 'active')::boolean, true)
    ) as g
    from public.virtual_gifts v
  ) s
  where (g ->> 'is_active')::boolean
    and (g ->> 'price_coins')::numeric > 0
$$;
revoke all on function public.list_virtual_gifts() from public;
grant execute on function public.list_virtual_gifts() to anon, authenticated;

-- Atomic gift send. Price and receiver % are read server-side only
-- (virtual_gifts + platform_economy_settings.gift_receiver_percent);
-- the client sends ids + an idempotency key, never amounts.
-- The existing bl_ledger_gift_transaction trigger writes the creator
-- earnings ledger from the gift row, so this RPC deliberately does NOT
-- insert coin_transactions (that would double-count via
-- bl_ledger_coin_earning). Platform share is retained, credited nowhere.
create or replace function public.send_virtual_gift(
  p_gift_id uuid,
  p_receiver_id uuid,
  p_content_id text,
  p_content_type text default 'post',
  p_idempotency_key uuid default null)
returns jsonb language plpgsql security definer set search_path = ''
as $$
declare
  v_sender uuid := auth.uid();
  v_gift jsonb; v_price numeric; v_active boolean;
  v_pct numeric; v_receiver_share numeric; v_platform_share numeric;
  v_existing public.gift_transactions%rowtype;
  v_sender_balance numeric; v_id uuid;
begin
  if v_sender is null then
    raise exception 'Sign in required' using errcode = '42501';
  end if;
  if p_gift_id is null or p_receiver_id is null
     or length(btrim(coalesce(p_content_id, ''))) = 0 then
    raise exception 'Gift, receiver and content are required' using errcode = '22023';
  end if;
  if p_receiver_id = v_sender then
    raise exception 'You cannot gift yourself' using errcode = '22023';
  end if;
  if p_idempotency_key is null then
    raise exception 'Idempotency key required' using errcode = '22023';
  end if;
  if coalesce(p_content_type, 'post') not in
     ('post','song','live','video','profile','story') then
    raise exception 'Invalid content type' using errcode = '22023';
  end if;
  if not exists (select 1 from public.profiles where user_id = p_receiver_id) then
    raise exception 'Receiver not found' using errcode = 'P0002';
  end if;

  -- Replay: same key returns the original result, no second debit.
  select * into v_existing from public.gift_transactions
   where idempotency_key = p_idempotency_key;
  if found then
    if v_existing.sender_id <> v_sender then
      raise exception 'Idempotency key already used by another sender'
        using errcode = '22023';
    end if;
    return jsonb_build_object('success', true, 'changed', false,
      'gift_transaction_id', v_existing.id, 'coins_spent', v_existing.coins_spent,
      'receiver_share', v_existing.receiver_share,
      'platform_share', v_existing.platform_share);
  end if;

  select to_jsonb(v) into v_gift from public.virtual_gifts v where v.id = p_gift_id;
  if v_gift is null then
    raise exception 'Gift not found' using errcode = 'P0002';
  end if;
  v_price := coalesce((v_gift ->> 'coin_cost')::numeric,
                      (v_gift ->> 'price_coins')::numeric,
                      (v_gift ->> 'coin_price')::numeric,
                      (v_gift ->> 'price')::numeric,
                      (v_gift ->> 'cost_coins')::numeric,
                      (v_gift ->> 'coins')::numeric);
  v_active := coalesce((v_gift ->> 'is_active')::boolean,
                       (v_gift ->> 'active')::boolean, true);
  if not v_active then
    raise exception 'Gift is not available' using errcode = '22023';
  end if;
  if v_price is null or v_price <= 0 then
    raise exception 'Gift price is not configured' using errcode = '22023';
  end if;

  select gift_receiver_percent into v_pct
    from public.platform_economy_settings order by id limit 1;
  if v_pct is null or v_pct < 0 or v_pct > 100 then
    raise exception 'Gift receiver percent is not configured' using errcode = '22023';
  end if;
  v_receiver_share := round(v_price * v_pct / 100, 2);
  v_platform_share := v_price - v_receiver_share;

  -- Serialize the two wallets in a fixed order (deadlock-safe), creating
  -- rows server-side if missing (client wallet inserts are retired).
  perform pg_advisory_xact_lock(
    hashtextextended(least(v_sender, p_receiver_id)::text, 0));
  perform pg_advisory_xact_lock(
    hashtextextended(greatest(v_sender, p_receiver_id)::text, 0));
  insert into public.wallets (user_id, balance)
    select v_sender, 0 where not exists
      (select 1 from public.wallets where user_id = v_sender);
  insert into public.wallets (user_id, balance)
    select p_receiver_id, 0 where not exists
      (select 1 from public.wallets where user_id = p_receiver_id);

  select balance into v_sender_balance from public.wallets
   where user_id = v_sender for update;
  perform 1 from public.wallets where user_id = p_receiver_id for update;
  if coalesce(v_sender_balance, 0) < v_price then
    raise exception 'Insufficient coin balance' using errcode = '22023';
  end if;

  update public.wallets set balance = balance - v_price, updated_at = now()
   where user_id = v_sender;
  update public.wallets set balance = balance + v_receiver_share, updated_at = now()
   where user_id = p_receiver_id;

  insert into public.gift_transactions
    (sender_id, recipient_id, receiver_id, gift_id, gift_name,
     content_id, content_type, coin_value,
     coins_spent, receiver_share, platform_share, idempotency_key)
  values (v_sender, p_receiver_id, p_receiver_id, p_gift_id,
          coalesce(v_gift ->> 'name', 'Gift'),
          btrim(p_content_id)::uuid,
          coalesce(p_content_type, 'post'), v_price,
          v_price, v_receiver_share, v_platform_share, p_idempotency_key)
  returning id into v_id;

  return jsonb_build_object('success', true, 'changed', true,
    'gift_transaction_id', v_id, 'coins_spent', v_price,
    'receiver_share', v_receiver_share, 'platform_share', v_platform_share,
    'sender_balance', v_sender_balance - v_price);
end $$;
revoke all on function public.send_virtual_gift(uuid,uuid,text,text,uuid) from public, anon;
grant execute on function public.send_virtual_gift(uuid,uuid,text,text,uuid) to authenticated;

-- ------------------------------------------------- 3. payout dispatch gate
create table if not exists public.bl_payout_dispatch_gate (
  id int primary key check (id = 1),
  dispatch_enabled boolean not null default false,
  provider text,
  updated_by uuid,
  updated_at timestamptz not null default now(),
  reason text
);
insert into public.bl_payout_dispatch_gate (id, dispatch_enabled, reason)
values (1, false, 'Seeded OFF by gaps migration; enable only after provider contract + webhook verified')
on conflict (id) do nothing;
alter table public.bl_payout_dispatch_gate enable row level security;
revoke all on table public.bl_payout_dispatch_gate from public, anon, authenticated;

alter table public.withdrawal_requests
  add column if not exists dispatch_state text not null default 'not_dispatched'
    check (dispatch_state in ('not_dispatched','claimed','submitted','failed')),
  add column if not exists dispatch_claimed_at timestamptz,
  add column if not exists dispatch_idempotency_key uuid;

create or replace function public.admin_get_payout_dispatch_gate()
returns jsonb language plpgsql stable security definer set search_path = ''
as $$
declare v_row public.bl_payout_dispatch_gate%rowtype;
begin
  perform public.bl_require_super_admin();
  select * into v_row from public.bl_payout_dispatch_gate where id = 1;
  return jsonb_build_object('dispatch_enabled', coalesce(v_row.dispatch_enabled, false),
    'provider', v_row.provider, 'updated_at', v_row.updated_at,
    'reason', v_row.reason,
    'review_enabled', true,
    'note', 'Approve/reject only records the decision; provider dispatch additionally requires dispatch_enabled');
end $$;
revoke all on function public.admin_get_payout_dispatch_gate() from public, anon;
grant execute on function public.admin_get_payout_dispatch_gate() to authenticated;

create or replace function public.admin_set_payout_dispatch_gate(
  p_enabled boolean, p_provider text, p_reason text,
  p_finance_confirmation boolean default false)
returns jsonb language plpgsql security definer set search_path = ''
as $$
begin
  perform public.bl_require_super_admin();
  if p_finance_confirmation is not true then
    raise exception 'Finance confirmation required' using errcode = '42501';
  end if;
  if length(btrim(coalesce(p_reason, ''))) < 8 then
    raise exception 'Reason of at least 8 characters required' using errcode = '22023';
  end if;
  if p_enabled and length(btrim(coalesce(p_provider, ''))) = 0 then
    raise exception 'Provider name required to enable dispatch' using errcode = '22023';
  end if;
  update public.bl_payout_dispatch_gate set
    dispatch_enabled = coalesce(p_enabled, false),
    provider = nullif(btrim(coalesce(p_provider, '')), ''),
    updated_by = auth.uid(), updated_at = now(), reason = btrim(p_reason)
  where id = 1;
  perform public.bl_admin_audit(
    case when p_enabled then 'payout.dispatch_enabled' else 'payout.dispatch_disabled' end,
    'bl_payout_dispatch_gate', 'Payout dispatch gate changed',
    jsonb_build_object('dispatch_enabled', coalesce(p_enabled, false),
                       'provider', p_provider, 'reason', btrim(p_reason)));
  return jsonb_build_object('success', true,
    'dispatch_enabled', coalesce(p_enabled, false), 'provider', p_provider);
end $$;
revoke all on function public.admin_set_payout_dispatch_gate(boolean,text,text,boolean) from public, anon;
grant execute on function public.admin_set_payout_dispatch_gate(boolean,text,text,boolean) to authenticated;

-- Service-only claim: the ONLY path that may hand a payout to a provider.
-- Refuses unless gate ON + admin-approved + processing + no provider
-- reference yet + verified payout account. Idempotent on the key.
create or replace function public.bl_claim_payout_dispatch(
  p_withdrawal_id uuid, p_idempotency_key uuid)
returns jsonb language plpgsql security definer set search_path = ''
as $$
declare
  v_gate public.bl_payout_dispatch_gate%rowtype;
  v_w public.withdrawal_requests%rowtype;
  v_acct public.creator_payout_accounts%rowtype;
begin
  if coalesce(auth.role(), '') <> 'service_role' then
    raise exception 'Service role required' using errcode = '42501';
  end if;
  if p_idempotency_key is null then
    raise exception 'Idempotency key required' using errcode = '22023';
  end if;
  select * into v_gate from public.bl_payout_dispatch_gate where id = 1;
  if not coalesce(v_gate.dispatch_enabled, false) then
    raise exception 'Payout dispatch gate is OFF; no provider call may be made'
      using errcode = '42501';
  end if;
  select * into v_w from public.withdrawal_requests
   where id = p_withdrawal_id for update;
  if not found then
    raise exception 'Withdrawal % not found', p_withdrawal_id using errcode = 'P0002';
  end if;
  if v_w.dispatch_idempotency_key = p_idempotency_key
     and v_w.dispatch_state in ('claimed','submitted') then
    return jsonb_build_object('success', true, 'changed', false,
      'withdrawal_id', v_w.id, 'dispatch_state', v_w.dispatch_state,
      'provider_reference', v_w.provider_reference);
  end if;
  if v_w.admin_review_decision is distinct from 'approved'
     or v_w.status <> 'processing' then
    raise exception 'Payout is not admin-approved/processing; dispatch refused'
      using errcode = '22023';
  end if;
  if v_w.provider_reference is not null then
    raise exception 'Provider already engaged (reference present); dispatch refused'
      using errcode = '22023';
  end if;
  if v_w.dispatch_state <> 'not_dispatched' then
    raise exception 'Payout already claimed (state %); reconcile before retry', v_w.dispatch_state
      using errcode = '22023';
  end if;
  select * into v_acct from public.creator_payout_accounts
   where id = v_w.payout_account_id;
  if not found or v_acct.user_id <> v_w.user_id
     or coalesce(v_acct.verification_status, '') <> 'verified' then
    raise exception 'Verified payout account required' using errcode = '22023';
  end if;
  update public.withdrawal_requests set
    dispatch_state = 'claimed', dispatch_claimed_at = now(),
    dispatch_idempotency_key = p_idempotency_key, updated_at = now()
  where id = v_w.id;
  return jsonb_build_object('success', true, 'changed', true,
    'withdrawal_id', v_w.id, 'user_id', v_w.user_id,
    'amount_usd', v_w.amount_usd, 'amount_local', v_w.amount_local,
    'currency_code', v_w.currency_code, 'provider', v_gate.provider,
    'payout_provider', v_acct.provider,
    'provider_account_token', v_acct.provider_account_token,
    'masked_destination', v_acct.masked_destination,
    'dispatch_state', 'claimed');
end $$;
revoke all on function public.bl_claim_payout_dispatch(uuid,uuid)
  from public, anon, authenticated;
grant execute on function public.bl_claim_payout_dispatch(uuid,uuid) to service_role;

-- Service-only result record. Never sets status='completed': completion
-- remains signed-provider-webhook-only (bl_apply_payout_provider_status).
create or replace function public.bl_record_payout_dispatch_result(
  p_withdrawal_id uuid, p_idempotency_key uuid,
  p_provider_reference text, p_error text default null)
returns jsonb language plpgsql security definer set search_path = ''
as $$
declare v_w public.withdrawal_requests%rowtype;
begin
  if coalesce(auth.role(), '') <> 'service_role' then
    raise exception 'Service role required' using errcode = '42501';
  end if;
  select * into v_w from public.withdrawal_requests
   where id = p_withdrawal_id for update;
  if not found then
    raise exception 'Withdrawal % not found', p_withdrawal_id using errcode = 'P0002';
  end if;
  if v_w.dispatch_idempotency_key is distinct from p_idempotency_key then
    raise exception 'Dispatch idempotency key mismatch' using errcode = '22023';
  end if;
  if length(btrim(coalesce(p_provider_reference, ''))) > 0 then
    update public.withdrawal_requests set
      dispatch_state = 'submitted',
      provider_reference = btrim(p_provider_reference), updated_at = now()
    where id = v_w.id;
    return jsonb_build_object('success', true, 'dispatch_state', 'submitted',
      'status', v_w.status,
      'note', 'Completed only via signed provider webhook');
  end if;
  update public.withdrawal_requests set
    dispatch_state = 'failed',
    failure_reason = coalesce(nullif(btrim(coalesce(p_error, '')), ''),
                              'Provider dispatch failed'),
    updated_at = now()
  where id = v_w.id;
  return jsonb_build_object('success', true, 'dispatch_state', 'failed',
    'status', v_w.status,
    'note', 'Hold retained; super-admin must reconcile before any retry');
end $$;
revoke all on function public.bl_record_payout_dispatch_result(uuid,uuid,text,text)
  from public, anon, authenticated;
grant execute on function public.bl_record_payout_dispatch_result(uuid,uuid,text,text)
  to service_role;

-- ---------------------------------------------------- 4. AI Co-Admin gate
create table if not exists public.bl_ai_coadmin_gate (
  id int primary key check (id = 1),
  enabled boolean not null default false,
  updated_by uuid,
  updated_at timestamptz not null default now(),
  reason text
);
insert into public.bl_ai_coadmin_gate (id, enabled, reason)
values (1, false, 'Seeded DISABLED by gaps migration; AI Co-Admin actions refuse until super-admin enables with audit')
on conflict (id) do nothing;
alter table public.bl_ai_coadmin_gate enable row level security;
revoke all on table public.bl_ai_coadmin_gate from public, anon, authenticated;

create or replace function public.admin_get_ai_coadmin_gate()
returns jsonb language plpgsql stable security definer set search_path = ''
as $$
declare v_row public.bl_ai_coadmin_gate%rowtype;
begin
  perform public.bl_require_super_admin();
  select * into v_row from public.bl_ai_coadmin_gate where id = 1;
  return jsonb_build_object('enabled', coalesce(v_row.enabled, false),
    'updated_at', v_row.updated_at, 'reason', v_row.reason);
end $$;
revoke all on function public.admin_get_ai_coadmin_gate() from public, anon;
grant execute on function public.admin_get_ai_coadmin_gate() to authenticated;

create or replace function public.admin_set_ai_coadmin_enabled(
  p_enabled boolean, p_reason text)
returns jsonb language plpgsql security definer set search_path = ''
as $$
begin
  perform public.bl_require_super_admin();
  if length(btrim(coalesce(p_reason, ''))) < 8 then
    raise exception 'Reason of at least 8 characters required' using errcode = '22023';
  end if;
  update public.bl_ai_coadmin_gate set
    enabled = coalesce(p_enabled, false), updated_by = auth.uid(),
    updated_at = now(), reason = btrim(p_reason)
  where id = 1;
  perform public.bl_admin_audit(
    case when p_enabled then 'ai_coadmin.enabled' else 'ai_coadmin.disabled' end,
    'bl_ai_coadmin_gate', 'AI Co-Admin gate changed',
    jsonb_build_object('enabled', coalesce(p_enabled, false),
                       'reason', btrim(p_reason)));
  return jsonb_build_object('success', true, 'enabled', coalesce(p_enabled, false));
end $$;
revoke all on function public.admin_set_ai_coadmin_enabled(boolean,text) from public, anon;
grant execute on function public.admin_set_ai_coadmin_enabled(boolean,text) to authenticated;

-- Pre-audit for every AI-proposed action. Call BEFORE executing; if this
-- raises (gate off / action not allowlisted / no reason) the client must
-- not execute. Money/economy/pricing/payout actions are deliberately NOT
-- allowlisted: AI Co-Admin can never move money or change prices.
create or replace function public.admin_log_ai_coadmin_action(
  p_action text, p_target_type text, p_target_id text,
  p_reason text, p_payload jsonb default '{}'::jsonb)
returns jsonb language plpgsql security definer set search_path = ''
as $$
declare v_enabled boolean; v_action text := lower(btrim(coalesce(p_action, '')));
begin
  perform public.bl_require_super_admin();
  select enabled into v_enabled from public.bl_ai_coadmin_gate where id = 1;
  if not coalesce(v_enabled, false) then
    raise exception 'AI Co-Admin is disabled; action refused and not executed'
      using errcode = '42501';
  end if;
  if v_action not in ('end_live','approve_song','hold_song','delete_song',
      'delete_post','blur_post','restore_post','clear_safety_flag',
      'burn_user','unburn_user','grant_verification','revoke_verification',
      'navigate_tool') then
    raise exception 'AI Co-Admin action % is not allowlisted', v_action
      using errcode = '22023';
  end if;
  if length(btrim(coalesce(p_reason, ''))) < 8 then
    raise exception 'Reason of at least 8 characters required' using errcode = '22023';
  end if;
  if v_action <> 'navigate_tool'
     and length(btrim(coalesce(p_target_id, ''))) = 0 then
    raise exception 'Target id required' using errcode = '22023';
  end if;
  perform public.bl_admin_audit('ai_coadmin.' || v_action,
    coalesce(nullif(btrim(coalesce(p_target_type, '')), ''), 'ai_coadmin'),
    'AI Co-Admin proposed action (pre-audit)',
    jsonb_build_object('action', v_action, 'target_id', p_target_id,
                       'reason', btrim(p_reason),
                       'payload', coalesce(p_payload, '{}'::jsonb),
                       'source', 'ai_coadmin'));
  return jsonb_build_object('success', true, 'audited', true, 'action', v_action);
end $$;
revoke all on function public.admin_log_ai_coadmin_action(text,text,text,text,jsonb) from public, anon;
grant execute on function public.admin_log_ai_coadmin_action(text,text,text,text,jsonb) to authenticated;

commit;
