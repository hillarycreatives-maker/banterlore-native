-- BanterLore combined Stops 2-5 (prepared 2027-01-01, NOT yet applied)
-- Stop2 currency display config, Stop3 onboarding/country, Stop4 cooldowns/badge lock,
-- Stop5 permanent-badge account transfer (feature-flagged OFF by default).
-- Additive + idempotent. Preserves existing design/data. KES remains accounting base;
-- Paystack charging stays KES until Hillary confirms a USD domiciliary account.

begin;
-- Migration's own backfill/grandfather updates must not trip the profile
-- guards this migration installs (keeps re-runs idempotent). Transaction-local.
select set_config('app.bypass_profile_guard', 'on', true);

-- ---------- Policy settings (admin-controlled, no hardcoded client numbers) ----------
create table if not exists public.identity_policy_settings (
  id boolean primary key default true check (id),
  username_cooldown_days integer not null default 30 check (username_cooldown_days >= 0),
  display_name_cooldown_days integer not null default 14 check (display_name_cooldown_days >= 0),
  country_cooldown_days integer not null default 90 check (country_cooldown_days >= 0),
  username_reservation_days integer not null default 90 check (username_reservation_days >= 0),
  account_transfer_enabled boolean not null default false,
  account_transfer_cooling_days integer not null default 7 check (account_transfer_cooling_days >= 0),
  onboarding_version integer not null default 1 check (onboarding_version >= 1),
  updated_by uuid,
  updated_at timestamptz not null default now()
);
insert into public.identity_policy_settings (id) values (true) on conflict (id) do nothing;
alter table public.identity_policy_settings enable row level security;
drop policy if exists identity_policy_read on public.identity_policy_settings;
create policy identity_policy_read on public.identity_policy_settings
  for select to authenticated using (true);
drop policy if exists identity_policy_admin_write on public.identity_policy_settings;
create policy identity_policy_admin_write on public.identity_policy_settings
  for all to authenticated using (public.is_platform_admin()) with check (public.is_platform_admin());

-- ---------- Stop3: onboarding completion state (separate from field completeness) ----------
alter table public.profiles
  add column if not exists onboarding_completed_at timestamptz,
  add column if not exists onboarding_version integer,
  add column if not exists username_changed_at timestamptz,
  add column if not exists display_name_changed_at timestamptz,
  add column if not exists country_changed_at timestamptz;

-- Backfill: existing completed users never see onboarding again.
update public.profiles
   set onboarding_completed_at = coalesce(onboarding_completed_at, updated_at),
       onboarding_version = coalesce(onboarding_version, 1)
 where onboarding_completed = true;

-- ---------- Stop4: change history + username reservations ----------
create table if not exists public.profile_change_history (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null,
  field text not null,
  old_value text,
  new_value text,
  source text not null default 'settings',
  created_at timestamptz not null default now()
);
create index if not exists profile_change_history_user_field_idx
  on public.profile_change_history (user_id, field, created_at desc);
alter table public.profile_change_history enable row level security;
drop policy if exists pch_own_read on public.profile_change_history;
create policy pch_own_read on public.profile_change_history
  for select to authenticated using (user_id = auth.uid() or public.is_platform_admin());

create table if not exists public.username_reservations (
  username text primary key,
  previous_user_id uuid not null,
  reserved_until timestamptz not null,
  reason text not null default 'username_change',
  created_at timestamptz not null default now()
);
alter table public.username_reservations enable row level security;
drop policy if exists username_res_admin on public.username_reservations;
create policy username_res_admin on public.username_reservations
  for all to authenticated using (public.is_platform_admin()) with check (public.is_platform_admin());

-- ---------- Stop5: account transfer requests (reviewed, flagged off) ----------
create table if not exists public.account_transfer_requests (
  id uuid primary key default gen_random_uuid(),
  from_user_id uuid not null,
  to_user_id uuid,
  requested_username text,
  requested_legal_name text not null,
  id_document_type text not null,
  id_document_key text not null,          -- private storage key, never public URL
  id_document_sha256 text,
  status text not null default 'pending_review'
    check (status in ('pending_review','approved_cooling','executed','rejected','cancelled')),
  reviewer_id uuid,
  reviewer_notes text,
  reviewed_at timestamptz,
  cooling_until timestamptz,
  executed_at timestamptz,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);
create index if not exists account_transfer_from_idx
  on public.account_transfer_requests (from_user_id, created_at desc);
alter table public.account_transfer_requests enable row level security;
drop policy if exists atr_own_read on public.account_transfer_requests;
create policy atr_own_read on public.account_transfer_requests
  for select to authenticated
  using (from_user_id = auth.uid() or to_user_id = auth.uid() or public.is_platform_admin());
drop policy if exists atr_admin_write on public.account_transfer_requests;
create policy atr_admin_write on public.account_transfer_requests
  for update to authenticated using (public.is_platform_admin()) with check (public.is_platform_admin());

-- ---------- Guard trigger: onboarding never un-completes; protected fields not deletable ----------
create or replace function public.guard_profile_identity_fields()
returns trigger language plpgsql security definer set search_path to 'public','pg_temp' as $$
begin
  -- Completion is one-way, whoever writes.
  if old.onboarding_completed = true and new.onboarding_completed = false then
    raise exception 'Onboarding completion cannot be undone' using errcode = '42501';
  end if;
  if old.onboarding_completed_at is not null
     and new.onboarding_completed_at is distinct from old.onboarding_completed_at then
    raise exception 'Onboarding completion time is immutable' using errcode = '42501';
  end if;
  -- Protected onboarding fields: change/set allowed, delete (null/blank) not allowed.
  -- Admin and trusted bypass (existing helpers) are exempt.
  if not (public.is_trusted_db_bypass() or public.is_platform_admin()
          or current_setting('app.bypass_profile_guard', true) = 'on') then
    if (old.display_name is not null and btrim(coalesce(new.display_name,'')) = '')
       or (old.username is not null and btrim(coalesce(new.username,'')) = '')
       or (old.country_code is not null and btrim(coalesce(new.country_code,'')) = '')
       or (old.date_of_birth is not null and new.date_of_birth is null) then
      raise exception 'Protected profile fields can be changed but not deleted' using errcode = '42501';
    end if;
  end if;
  return new;
end $$;

drop trigger if exists trg_guard_profile_identity_fields on public.profiles;
create trigger trg_guard_profile_identity_fields
  before update on public.profiles
  for each row execute function public.guard_profile_identity_fields();

-- ---------- Stop2: versioned public currency display snapshot ----------
-- Rates are currency units per 1 USD (verified: KES configured_rate=131).
-- Display conversion: amount_kes / kes_rate * target_rate. Coin value: coin_to_ksh KES/coin.
create or replace function public.get_currency_display_config(p_country_code text default null)
returns jsonb language sql stable security definer set search_path to 'public','pg_temp' as $$
  select jsonb_build_object(
    'version', extract(epoch from greatest(
        (select coalesce(max(updated_at), now()) from public.bl_currency_catalog),
        (select coalesce(max(effective_at), now()) from public.bl_exchange_rates where is_active and effective_at <= now()),
        (select coalesce(max(updated_at), now()) from public.platform_economy_settings)))::bigint,
    'base_currency', 'KES',
    'charge_currency', 'KES',
    'coin_to_ksh', (select coin_to_ksh from public.platform_economy_settings order by id limit 1),
    'kes_per_usd', (select configured_rate from public.bl_exchange_rates
                     where currency_code='KES' and is_active and effective_at <= now() order by effective_at desc limit 1),
    'country_code', upper(nullif(p_country_code,'')),
    'currency_code', coalesce(
        (select currency_code from public.bl_country_currency
          where country_code = upper(nullif(p_country_code,'')) and is_supported limit 1), 'KES'),
    'countries', (select coalesce(jsonb_agg(jsonb_build_object(
        'country_code', country_code, 'currency_code', currency_code) order by country_code), '[]'::jsonb)
        from public.bl_country_currency where is_supported),
    'currencies', (select coalesce(jsonb_agg(jsonb_build_object(
        'code', c.currency_code, 'name', c.currency_name, 'symbol', c.symbol,
        'minor_units', c.minor_units, 'rate_per_usd', r.configured_rate,
        'rate_status', c.rate_status) order by c.currency_code), '[]'::jsonb)
        from public.bl_currency_catalog c
        left join lateral (select configured_rate from public.bl_exchange_rates r
                            where r.currency_code = c.currency_code and r.is_active and r.effective_at <= now()
                            order by r.effective_at desc limit 1) r on true
        where c.is_active)
  );
$$;
revoke all on function public.get_currency_display_config(text) from public;
grant execute on function public.get_currency_display_config(text) to anon, authenticated;

-- Server-side display conversion (display only; never used for crediting).
create or replace function public.bl_convert_kes_display(p_amount_kes numeric, p_currency_code text)
returns numeric language sql stable security definer set search_path to 'public','pg_temp' as $$
  select case
    when p_amount_kes is null then null
    when upper(p_currency_code) = 'KES' then round(p_amount_kes, 2)
    else round(p_amount_kes
      / nullif((select configured_rate from public.bl_exchange_rates
                 where currency_code='KES' and is_active and effective_at <= now() order by effective_at desc limit 1), 0)
      * (select configured_rate from public.bl_exchange_rates
          where currency_code = upper(p_currency_code) and is_active and effective_at <= now()
          order by effective_at desc limit 1), 2)
  end;
$$;
revoke all on function public.bl_convert_kes_display(numeric, text) from public;
grant execute on function public.bl_convert_kes_display(numeric, text) to anon, authenticated;

-- ---------- Stop3: complete onboarding (idempotent, once) ----------
create or replace function public.complete_onboarding(p_fields jsonb)
returns jsonb language plpgsql security definer set search_path to 'public','pg_temp' as $$
declare
  v_uid uuid := auth.uid();
  v_profile public.profiles%rowtype;
  v_country text := upper(nullif(btrim(coalesce(p_fields->>'country_code','')), ''));
  v_currency text;
  v_version integer;
begin
  if v_uid is null then raise exception 'Authentication required' using errcode='42501'; end if;
  select * into v_profile from public.profiles where user_id = v_uid for update;
  if not found then raise exception 'Profile not found' using errcode='P0002'; end if;
  if v_profile.onboarding_completed then
    return jsonb_build_object('already_completed', true,
      'onboarding_completed_at', v_profile.onboarding_completed_at,
      'country_code', v_profile.country_code, 'currency_code', v_profile.currency_code);
  end if;
  if btrim(coalesce(p_fields->>'display_name', v_profile.display_name, '')) = '' then
    raise exception 'display_name is required' using errcode='22023'; end if;
  if btrim(coalesce(p_fields->>'username', v_profile.username, '')) = '' then
    raise exception 'username is required' using errcode='22023'; end if;
  v_country := coalesce(v_country, v_profile.country_code);
  if v_country is null then raise exception 'country_code is required' using errcode='22023'; end if;
  select currency_code into v_currency from public.bl_country_currency
   where country_code = v_country and is_supported limit 1;
  if v_currency is null then raise exception 'Unsupported country %', v_country using errcode='22023'; end if;
  if nullif(btrim(p_fields->>'username'),'') is not null
     and btrim(p_fields->>'username') is distinct from v_profile.username then
    if exists (select 1 from public.username_reservations r
                where lower(r.username) = lower(btrim(p_fields->>'username'))
                  and r.previous_user_id <> v_uid and r.reserved_until > now()) then
      raise exception 'That username is reserved' using errcode='23505';
    end if;
    if exists (select 1 from public.profiles p
                where lower(p.username) = lower(btrim(p_fields->>'username'))
                  and p.user_id <> v_uid) then
      raise exception 'That username is taken' using errcode='23505';
    end if;
  end if;
  select onboarding_version into v_version from public.identity_policy_settings where id = true;
  update public.profiles set
    display_name = coalesce(nullif(btrim(p_fields->>'display_name'),''), display_name),
    username = coalesce(nullif(btrim(p_fields->>'username'),''), username),
    country_code = v_country,
    country = coalesce(nullif(btrim(p_fields->>'country'),''), country),
    currency_code = v_currency,
    gender = coalesce(nullif(btrim(p_fields->>'gender'),''), gender),
    niche = coalesce(nullif(btrim(p_fields->>'niche'),''), niche),
    date_of_birth = coalesce(nullif(p_fields->>'date_of_birth','')::date, date_of_birth),
    username_changed_at = case when nullif(btrim(p_fields->>'username'),'') is not null
      and btrim(p_fields->>'username') is distinct from v_profile.username
      then now() else username_changed_at end,
    display_name_changed_at = case when nullif(btrim(p_fields->>'display_name'),'') is not null
      and btrim(p_fields->>'display_name') is distinct from v_profile.display_name
      then now() else display_name_changed_at end,
    country_changed_at = case when v_country is distinct from v_profile.country_code
      then now() else country_changed_at end,
    onboarding_completed = true,
    onboarding_completed_at = now(),
    onboarding_version = coalesce(v_version, 1),
    updated_at = now()
  where user_id = v_uid;
  return jsonb_build_object('already_completed', false, 'country_code', v_country,
                            'currency_code', v_currency);
end $$;
revoke all on function public.complete_onboarding(jsonb) from public;
grant execute on function public.complete_onboarding(jsonb) to authenticated;

-- ---------- Stop3+4: settings update (same fields, protected, cooldowns, badge lock) ----------
create or replace function public.update_own_profile_settings(p_fields jsonb)
returns jsonb language plpgsql security definer set search_path to 'public','pg_temp' as $$
declare
  v_uid uuid := auth.uid();
  v_old public.profiles%rowtype;
  v_policy public.identity_policy_settings%rowtype;
  v_new_username text; v_new_display text; v_new_country text; v_currency text;
begin
  if v_uid is null then raise exception 'Authentication required' using errcode='42501'; end if;
  select * into v_old from public.profiles where user_id = v_uid for update;
  if not found then raise exception 'Profile not found' using errcode='P0002'; end if;
  select * into v_policy from public.identity_policy_settings where id = true;

  -- Protected fields present-but-blank = deletion attempt.
  if (p_fields ? 'display_name' and btrim(coalesce(p_fields->>'display_name','')) = '')
     or (p_fields ? 'username' and btrim(coalesce(p_fields->>'username','')) = '')
     or (p_fields ? 'country_code' and btrim(coalesce(p_fields->>'country_code','')) = '') then
    raise exception 'Protected fields can be changed but not deleted' using errcode='42501';
  end if;

  v_new_username := nullif(btrim(coalesce(p_fields->>'username','')), '');
  v_new_display  := nullif(btrim(coalesce(p_fields->>'display_name','')), '');
  v_new_country  := upper(nullif(btrim(coalesce(p_fields->>'country_code','')), ''));

  if v_new_username is not null and v_new_username is distinct from v_old.username then
    -- Monthly/permanent locks are also trigger-enforced; fail with clear message here.
    if exists (select 1 from public.badge_identity_applications a
                where a.user_id = v_uid and a.status='approved' and a.requested_plan='permanent')
       or exists (select 1 from public.verification_badges b
                   where b.user_id = v_uid and b.entitlement_type='permanent') then
      raise exception 'Your legal-name username is permanently locked after permanent identity approval'
        using errcode='42501';
    end if;
    if exists (select 1 from public.badge_subscriptions s
                where s.user_id = v_uid and s.status='active' and s.current_period_end > now())
       or exists (select 1 from public.verification_badges b
                   where b.user_id = v_uid and b.entitlement_type='monthly'
                     and (b.expires_at is null or b.expires_at > now())) then
      raise exception 'Your username is locked while your monthly verification is active' using errcode='42501';
    end if;
    if exists (select 1 from public.profiles p
                where lower(p.username) = lower(v_new_username) and p.user_id <> v_uid) then
      raise exception 'That username is taken' using errcode='23505';
    end if;
    if v_old.username_changed_at is not null
       and v_old.username_changed_at + make_interval(days => v_policy.username_cooldown_days) > now() then
      raise exception 'Username can be changed again after %',
        (v_old.username_changed_at + make_interval(days => v_policy.username_cooldown_days))
        using errcode='42501';
    end if;
    if exists (select 1 from public.username_reservations r
                where lower(r.username) = lower(v_new_username)
                  and r.previous_user_id <> v_uid and r.reserved_until > now()) then
      raise exception 'That username is reserved' using errcode='23505';
    end if;
    if v_old.username is not null then
      insert into public.username_reservations (username, previous_user_id, reserved_until)
      values (v_old.username, v_uid, now() + make_interval(days => v_policy.username_reservation_days))
      on conflict (username) do update
        set previous_user_id = excluded.previous_user_id, reserved_until = excluded.reserved_until;
    end if;
    insert into public.profile_change_history (user_id, field, old_value, new_value)
    values (v_uid, 'username', v_old.username, v_new_username);
  end if;

  if v_new_display is not null and v_new_display is distinct from v_old.display_name then
    if v_old.display_name_changed_at is not null
       and v_old.display_name_changed_at + make_interval(days => v_policy.display_name_cooldown_days) > now() then
      raise exception 'Display name can be changed again after %',
        (v_old.display_name_changed_at + make_interval(days => v_policy.display_name_cooldown_days))
        using errcode='42501';
    end if;
    insert into public.profile_change_history (user_id, field, old_value, new_value)
    values (v_uid, 'display_name', v_old.display_name, v_new_display);
  end if;

  if v_new_country is not null and v_new_country is distinct from v_old.country_code then
    if v_old.country_changed_at is not null
       and v_old.country_changed_at + make_interval(days => v_policy.country_cooldown_days) > now() then
      raise exception 'Country can be changed again after %',
        (v_old.country_changed_at + make_interval(days => v_policy.country_cooldown_days))
        using errcode='42501';
    end if;
    select currency_code into v_currency from public.bl_country_currency
     where country_code = v_new_country and is_supported limit 1;
    if v_currency is null then raise exception 'Unsupported country %', v_new_country using errcode='22023'; end if;
    insert into public.profile_change_history (user_id, field, old_value, new_value)
    values (v_uid, 'country_code', v_old.country_code, v_new_country);
  end if;

  update public.profiles set
    username = coalesce(v_new_username, username),
    username_changed_at = case when v_new_username is not null
      and v_new_username is distinct from v_old.username then now() else username_changed_at end,
    display_name = coalesce(v_new_display, display_name),
    display_name_changed_at = case when v_new_display is not null
      and v_new_display is distinct from v_old.display_name then now() else display_name_changed_at end,
    country_code = coalesce(v_new_country, country_code),
    country = coalesce(nullif(btrim(p_fields->>'country'),''), country),
    currency_code = coalesce(v_currency, currency_code),
    country_changed_at = case when v_new_country is not null
      and v_new_country is distinct from v_old.country_code then now() else country_changed_at end,
    gender = coalesce(nullif(btrim(p_fields->>'gender'),''), gender),
    niche = coalesce(nullif(btrim(p_fields->>'niche'),''), niche),
    bio = case when p_fields ? 'bio' then nullif(p_fields->>'bio','') else bio end,
    updated_at = now()
  where user_id = v_uid;

  return jsonb_build_object('success', true,
    'currency_code', coalesce(v_currency, v_old.currency_code));
end $$;
revoke all on function public.update_own_profile_settings(jsonb) from public;
grant execute on function public.update_own_profile_settings(jsonb) to authenticated;

-- ---------- Stop5: transfer request / review / execute ----------
create or replace function public.request_account_transfer(
  p_requested_legal_name text, p_requested_username text,
  p_id_document_type text, p_id_document_key text, p_id_document_sha256 text default null)
returns uuid language plpgsql security definer set search_path to 'public','pg_temp' as $$
declare v_uid uuid := auth.uid(); v_id uuid;
begin
  if v_uid is null then raise exception 'Authentication required' using errcode='42501'; end if;
  if not (select account_transfer_enabled from public.identity_policy_settings where id = true) then
    raise exception 'Account transfer is not enabled yet' using errcode='42501';
  end if;
  -- Live data note (2027-01-01): verification_badges rows are all 'legacy';
  -- permanent holders are also recorded via approved identity applications.
  if not exists (select 1 from public.verification_badges
                  where user_id = v_uid and entitlement_type = 'permanent')
     and not exists (select 1 from public.badge_identity_applications
                      where user_id = v_uid and status = 'approved'
                        and requested_plan = 'permanent') then
    raise exception 'Account transfer requires a permanent verification badge' using errcode='42501';
  end if;
  if btrim(coalesce(p_requested_legal_name,'')) = '' or btrim(coalesce(p_id_document_key,'')) = ''
     or btrim(coalesce(p_id_document_type,'')) = '' then
    raise exception 'Legal name and ID document are required' using errcode='22023';
  end if;
  if exists (select 1 from public.account_transfer_requests
              where from_user_id = v_uid and status in ('pending_review','approved_cooling')) then
    raise exception 'A transfer request is already open' using errcode='23505';
  end if;
  insert into public.account_transfer_requests
    (from_user_id, requested_legal_name, requested_username,
     id_document_type, id_document_key, id_document_sha256)
  values (v_uid, btrim(p_requested_legal_name), nullif(btrim(p_requested_username),''),
          p_id_document_type, p_id_document_key, p_id_document_sha256)
  returning id into v_id;
  return v_id;
end $$;
revoke all on function public.request_account_transfer(text,text,text,text,text) from public;
grant execute on function public.request_account_transfer(text,text,text,text,text) to authenticated;

create or replace function public.admin_review_account_transfer(
  p_request_id uuid, p_decision text, p_notes text default null, p_to_user_id uuid default null)
returns jsonb language plpgsql security definer set search_path to 'public','pg_temp' as $$
declare v_req public.account_transfer_requests%rowtype; v_cooling integer;
begin
  if not public.is_platform_admin() then raise exception 'Admin only' using errcode='42501'; end if;
  select * into v_req from public.account_transfer_requests where id = p_request_id for update;
  if not found then raise exception 'Request not found' using errcode='P0002'; end if;
  if v_req.status <> 'pending_review' then raise exception 'Request already reviewed' using errcode='42501'; end if;
  select account_transfer_cooling_days into v_cooling from public.identity_policy_settings where id = true;
  if p_decision = 'approve' then
    update public.account_transfer_requests set
      status = 'approved_cooling', reviewer_id = auth.uid(), reviewer_notes = p_notes,
      reviewed_at = now(), to_user_id = coalesce(p_to_user_id, to_user_id),
      cooling_until = now() + make_interval(days => coalesce(v_cooling,7)), updated_at = now()
    where id = p_request_id;
  elsif p_decision = 'reject' then
    update public.account_transfer_requests set
      status = 'rejected', reviewer_id = auth.uid(), reviewer_notes = p_notes,
      reviewed_at = now(), updated_at = now()
    where id = p_request_id;
  else raise exception 'Decision must be approve or reject' using errcode='22023';
  end if;
  insert into public.badge_admin_audit (actor_user_id, target_user_id, action, entity_type, entity_id, details)
  values (auth.uid(), v_req.from_user_id, 'account_transfer_' || p_decision,
          'account_transfer_request', p_request_id, jsonb_build_object('notes', p_notes));
  return jsonb_build_object('success', true, 'decision', p_decision);
end $$;
revoke all on function public.admin_review_account_transfer(uuid,text,text,uuid) from public;
grant execute on function public.admin_review_account_transfer(uuid,text,text,uuid) to authenticated;

-- Execute only after cooling-off. Safe default scope: permanent badge + verified identity
-- + username move to the approved target account. Wallet, earnings, content, followers
-- and subscriptions do NOT move (documented decision; revisit with Hillary before enabling).
create or replace function public.admin_execute_account_transfer(p_request_id uuid)
returns jsonb language plpgsql security definer set search_path to 'public','pg_temp' as $$
declare v_req public.account_transfer_requests%rowtype; v_old_username text;
begin
  if not public.is_platform_admin() then raise exception 'Admin only' using errcode='42501'; end if;
  select * into v_req from public.account_transfer_requests where id = p_request_id for update;
  if not found then raise exception 'Request not found' using errcode='P0002'; end if;
  if v_req.status <> 'approved_cooling' then raise exception 'Transfer is not approved' using errcode='42501'; end if;
  if v_req.cooling_until > now() then raise exception 'Cooling-off period not finished' using errcode='42501'; end if;
  if v_req.to_user_id is null then raise exception 'Target account is required' using errcode='22023'; end if;
  if v_req.to_user_id = v_req.from_user_id then
    raise exception 'Target account must differ from source' using errcode='22023'; end if;
  if v_req.cooling_until is null then raise exception 'Cooling-off period not set' using errcode='42501'; end if;
  if not exists (select 1 from public.profiles where user_id = v_req.to_user_id) then
    raise exception 'Target profile not found' using errcode='P0002'; end if;
  if v_req.requested_username is not null and exists (
       select 1 from public.profiles p where lower(p.username) = lower(v_req.requested_username)
         and p.user_id not in (v_req.from_user_id, v_req.to_user_id)) then
    raise exception 'Requested username is taken' using errcode='23505'; end if;
  if v_req.requested_username is not null and exists (
       select 1 from public.username_reservations r
        where lower(r.username) = lower(v_req.requested_username)
          and r.previous_user_id not in (v_req.from_user_id, v_req.to_user_id)
          and r.reserved_until > now()) then
    raise exception 'Requested username is reserved' using errcode='23505'; end if;
  select username into v_old_username from public.profiles where user_id = v_req.from_user_id;
  perform set_config('app.bypass_profile_guard', 'on', true);
  -- Free the username before giving it to the target (unique index), and
  -- reserve the target's previous username against impersonation.
  insert into public.username_reservations (username, previous_user_id, reserved_until, reason)
  select username, v_req.to_user_id,
         now() + make_interval(days =>
           (select username_reservation_days from public.identity_policy_settings where id = true)),
         'account_transfer'
    from public.profiles
   where user_id = v_req.to_user_id and username is not null
     and lower(username) is distinct from lower(coalesce(v_req.requested_username, v_old_username))
  on conflict (username) do update set reserved_until = excluded.reserved_until;
  update public.profiles set
    username = 'transferred_' || substr(v_req.from_user_id::text, 1, 8)
               || '_' || substr(p_request_id::text, 1, 4),
    username_changed_at = now(), updated_at = now()
  where user_id = v_req.from_user_id;
  update public.verification_badges set user_id = v_req.to_user_id
   where user_id = v_req.from_user_id and entitlement_type = 'permanent';
  update public.badge_identity_applications set user_id = v_req.to_user_id
   where user_id = v_req.from_user_id and status = 'approved' and requested_plan = 'permanent';
  update public.profiles set
    username = coalesce(v_req.requested_username, v_old_username),
    verified_legal_name = v_req.requested_legal_name,
    is_verified = true, verified_at = now(), updated_at = now()
  where user_id = v_req.to_user_id;
  update public.profiles set is_verified = false, verified_legal_name = null,
    verified_at = null, updated_at = now()
  where user_id = v_req.from_user_id;
  if v_old_username is not null then
    insert into public.username_reservations (username, previous_user_id, reserved_until, reason)
    values (v_old_username, v_req.from_user_id,
            now() + make_interval(days =>
              (select username_reservation_days from public.identity_policy_settings where id = true)),
            'account_transfer')
    on conflict (username) do update set reserved_until = excluded.reserved_until;
  end if;
  update public.account_transfer_requests set status='executed', executed_at=now(), updated_at=now()
   where id = p_request_id;
  insert into public.badge_admin_audit (actor_user_id, target_user_id, action, entity_type, entity_id, details)
  values (auth.uid(), v_req.from_user_id, 'account_transfer_executed',
          'account_transfer_request', p_request_id,
          jsonb_build_object('to_user_id', v_req.to_user_id));
  return jsonb_build_object('success', true);
end $$;
revoke all on function public.admin_execute_account_transfer(uuid) from public;
grant execute on function public.admin_execute_account_transfer(uuid) to authenticated;

-- ---------- Amendments from verified inspection (2027-01-01) ----------
-- Grandfather existing accounts that already have identity basics but flag=false
-- (225 of 231): mark completed v1 instead of forcing blank-prefill onboarding.
update public.profiles
   set onboarding_completed = true,
       onboarding_completed_at = coalesce(onboarding_completed_at, updated_at),
       onboarding_version = coalesce(onboarding_version, 1)
 where onboarding_completed = false
   and btrim(coalesce(username,'')) <> ''
   and btrim(coalesce(display_name,'')) <> ''
   and country_code is not null;

-- Attach the existing profile guard (it existed but no trigger called it),
-- allowing first-time DOB set during onboarding.
create or replace function public.enforce_profile_update_rules()
returns trigger language plpgsql security definer set search_path to 'public','pg_temp' as $$
declare v_old jsonb := to_jsonb(old); v_new jsonb := to_jsonb(new);
begin
  if public.is_trusted_db_bypass() or current_setting('app.bypass_profile_guard', true) = 'on' then
    return new;
  end if;
  if auth.uid() is null then raise exception 'Authentication required' using errcode='42501'; end if;
  if public.is_platform_admin() then return new; end if;
  if (v_new->>'id') is distinct from (v_old->>'id')
     or (v_new->>'user_id') is distinct from (v_old->>'user_id')
     or (v_new->>'created_at') is distinct from (v_old->>'created_at')
     or ((v_old->>'date_of_birth') is not null
         and (v_new->>'date_of_birth') is distinct from (v_old->>'date_of_birth'))
     or (v_new->>'is_verified') is distinct from (v_old->>'is_verified')
     or (v_new->>'verified_legal_name') is distinct from (v_old->>'verified_legal_name')
     or (v_new->>'verified_at') is distinct from (v_old->>'verified_at')
     or (v_new->>'device_hash') is distinct from (v_old->>'device_hash') then
    raise exception 'Protected profile identity or verification fields cannot be modified directly'
      using errcode='42501';
  end if;
  return new;
end $$;
drop trigger if exists trg_enforce_profile_update_rules on public.profiles;
create trigger trg_enforce_profile_update_rules
  before update on public.profiles
  for each row execute function public.enforce_profile_update_rules();

-- Fix badge handle lock: honour approved-change bypass; monthly lock also
-- via monthly badge entitlement, not only subscription row.
create or replace function public.enforce_badge_handle_lock()
returns trigger language plpgsql security definer set search_path to 'public','pg_temp' as $$
begin
  if new.username is distinct from old.username then
    if current_setting('app.bypass_profile_guard', true) = 'on'
       or current_setting('app.approved_badge_handle_change', true) = 'on'
       or public.is_trusted_db_bypass() then
      return new;
    end if;
    if exists (select 1 from public.badge_identity_applications a
                where a.user_id = old.user_id and a.status='approved' and a.requested_plan='permanent')
       or exists (select 1 from public.verification_badges b
                   where b.user_id = old.user_id and b.entitlement_type='permanent') then
      raise exception 'Your legal-name username is permanently locked after permanent identity approval'
        using errcode='42501';
    end if;
    if exists (select 1 from public.badge_subscriptions s
                where s.user_id = old.user_id and s.status='active' and s.current_period_end > now())
       or exists (select 1 from public.verification_badges b
                   where b.user_id = old.user_id and b.entitlement_type='monthly'
                     and (b.expires_at is null or b.expires_at > now())) then
      raise exception 'Your username is locked while your monthly verification is active'
        using errcode='42501';
    end if;
  end if;
  return new;
end $$;

drop trigger if exists trg_enforce_badge_handle_lock on public.profiles;
create trigger trg_enforce_badge_handle_lock
  before update of username on public.profiles
  for each row execute function public.enforce_badge_handle_lock();

-- Case-insensitive username uniqueness, only if no existing duplicates.
do $$
begin
  if not exists (select 1 from public.profiles where username is not null
                  group by lower(username) having count(*) > 1) then
    create unique index if not exists profiles_username_lower_uidx
      on public.profiles (lower(username)) where username is not null;
  else
    raise notice 'Skipped lower(username) unique index: duplicates exist, dedupe first';
  end if;
end $$;

-- Admin coin-value/economy control (previously no RPC; web direct update was RLS-blocked).
create or replace function public.admin_set_economy_settings(
  p_coin_to_ksh numeric, p_reason text, p_finance_confirmation boolean)
returns jsonb language plpgsql security definer set search_path to 'public','pg_temp' as $$
begin
  if not public.is_platform_admin() then raise exception 'Admin only' using errcode='42501'; end if;
  if p_finance_confirmation is not true then
    raise exception 'Finance confirmation required' using errcode='42501'; end if;
  if p_coin_to_ksh is null or p_coin_to_ksh <= 0 or p_coin_to_ksh > 100 then
    raise exception 'coin_to_ksh out of bounds' using errcode='22023'; end if;
  if length(btrim(coalesce(p_reason,''))) < 8 then
    raise exception 'Reason of at least 8 characters required' using errcode='22023'; end if;
  update public.platform_economy_settings
     set coin_to_ksh = p_coin_to_ksh, updated_at = now()
   where id = (select id from public.platform_economy_settings order by id limit 1);
  if not found then raise exception 'platform_economy_settings row missing' using errcode='P0002'; end if;
  insert into public.badge_admin_audit (actor_user_id, action, entity_type, details)
  values (auth.uid(), 'set_coin_to_ksh', 'platform_economy_settings',
          jsonb_build_object('coin_to_ksh', p_coin_to_ksh, 'reason', p_reason));
  return jsonb_build_object('success', true, 'coin_to_ksh', p_coin_to_ksh);
end $$;
revoke all on function public.admin_set_economy_settings(numeric,text,boolean) from public;
grant execute on function public.admin_set_economy_settings(numeric,text,boolean) to authenticated;


commit;
