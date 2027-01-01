-- BanterLore withdrawal backend + admin (prepared 2027-01-01, NOT applied).
-- Spec (Hillary): minimum KSh 1,200 base converted to every currency;
-- withdrawals LOCKED per country by default (ALL countries incl. Kenya),
-- super-admin (Hillary only) opens a country; form = phone, name on phone,
-- date of birth, amount, saved permanently, protected, admin-visible;
-- request queue inside Admin Center hamburger; admin manually credits then
-- confirms sent -> notification-center + push (accepted / dispatched with
-- received amount); reject needs reason and refunds the hold; balance
-- hold/debit ledger, idempotent, no double spend; content-monetization
-- earnings dispatch monthly, dispatched balance withdrawable any time once
-- the country is unlocked; phone/DOB super-admin only, masked in lists.
--
-- Live evidence 2027-01-01 (read-only): withdrawal_requests 0 rows,
-- creator_earnings_ledger 0 rows (invite prizes credit it as
-- 'invite_prize'), bl_withdrawal_country_settings 251 rows ALL
-- payout_enabled=false (KE minimum 1300 = old USD-10 rule),
-- bl_financial_policy universal_withdrawal_lock=true, KES rate 131/USD,
-- admin_list_payout_queue/admin_review_payout live (approve->processing,
-- reject->cancelled), payout dispatch gate OFF, bl_notify_user writes
-- notifications+user_notifications and trg_enqueue_notification_push
-- enqueues push automatically. Additive + idempotent; one transaction.
-- Apply AFTER 20270101200000_badge_invite_redesign.sql. Nothing here opens
-- any country: every country stays locked until Hillary opens it.

begin;

-- ---------------------------------------------------------------- preflight
do $$
declare v_missing text;
begin
  select string_agg(req.tbl || '.' || req.col, ', ' order by req.tbl, req.col)
    into v_missing
  from (values
    ('withdrawal_requests','id'),('withdrawal_requests','user_id'),
    ('withdrawal_requests','amount_usd'),('withdrawal_requests','amount_local'),
    ('withdrawal_requests','currency_code'),('withdrawal_requests','status'),
    ('withdrawal_requests','idempotency_key'),
    ('withdrawal_requests','provider_reference'),
    ('withdrawal_requests','payout_account_id'),
    ('withdrawal_requests','exchange_rate_id'),
    ('creator_payout_accounts','user_id'),
    ('creator_payout_accounts','provider'),
    ('creator_payout_accounts','provider_account_token'),
    ('creator_payout_accounts','masked_destination'),
    ('withdrawal_requests','failure_reason'),
    ('creator_earnings_ledger','creator_id'),
    ('creator_earnings_ledger','earning_category'),
    ('creator_earnings_ledger','usd_amount'),
    ('creator_earnings_ledger','transaction_status'),
    ('creator_earnings_ledger','created_at'),
    ('bl_financial_policy','singleton'),
    ('bl_withdrawal_country_settings','country_code'),
    ('bl_withdrawal_country_settings','currency_code'),
    ('bl_withdrawal_country_settings','minimum_withdrawal'),
    ('bl_withdrawal_country_settings','payout_enabled'),
    ('bl_country_currency','country_code'),
    ('bl_country_currency','currency_code'),
    ('bl_exchange_rates','currency_code'),
    ('bl_exchange_rates','configured_rate'),
    ('bl_exchange_rates','is_active'),('bl_exchange_rates','effective_at'),
    ('profiles','user_id'),('profiles','country_code'),
    ('user_roles','user_id'),('user_roles','role')
  ) as req(tbl, col)
  where not exists (select 1 from information_schema.columns c
    where c.table_schema = 'public' and c.table_name = req.tbl
      and c.column_name = req.col);
  if v_missing is not null then
    raise exception 'Withdrawal migration preflight: missing columns: %',
      v_missing using errcode = '42703';
  end if;
  if to_regprocedure('public.bl_notify_user(uuid,text,text,text,text,text)') is null
     or to_regprocedure('public.bl_require_super_admin()') is null
     or to_regprocedure('public.bl_admin_audit(text,text,text,jsonb)') is null then
    raise exception 'Withdrawal migration preflight: bl_notify_user / bl_require_super_admin / bl_admin_audit missing (apply admin-center + badge-invite packages first)';
  end if;
end $$;

-- ------------------------------------------------------------------- policy
alter table public.bl_financial_policy
  add column if not exists minimum_withdrawal_kes numeric not null default 1200
    check (minimum_withdrawal_kes > 0),
  add column if not exists content_monetization_dispatch_day integer
    not null default 1 check (content_monetization_dispatch_day between 1 and 28),
  add column if not exists withdrawal_dispatch_mode text not null default 'manual'
    check (withdrawal_dispatch_mode in ('manual','paystack_ke_auto'));

-- Recompute every country minimum from the KSh 1,200 base at current rates
-- (rate = currency units per USD). Countries without an active rate keep
-- their stored minimum and stay locked; opening one re-checks the rate.
update public.bl_withdrawal_country_settings s
set minimum_withdrawal = round(
      (select minimum_withdrawal_kes from public.bl_financial_policy
        where singleton)
      / (select r.configured_rate from public.bl_exchange_rates r
          where r.currency_code = 'KES' and r.is_active
            and r.effective_at <= now()
          order by r.effective_at desc limit 1)
      * (select r.configured_rate from public.bl_exchange_rates r
          where r.currency_code = s.currency_code and r.is_active
            and r.effective_at <= now()
          order by r.effective_at desc limit 1), 8),
    change_reason = 'Minimum = KSh 1,200 base converted; locked until super-admin opens country'
where exists (select 1 from public.bl_exchange_rates r
  where r.currency_code = s.currency_code and r.is_active
    and r.effective_at <= now())
  and exists (select 1 from public.bl_exchange_rates r
  where r.currency_code = 'KES' and r.is_active and r.effective_at <= now());

-- Default locked for ALL countries incl. Kenya. Only rows never touched by
-- an admin (updated_by null) are forced, so re-applying after Hillary has
-- opened a country does not silently re-lock it.
update public.bl_withdrawal_country_settings
set payout_enabled = false
where payout_enabled and updated_by is null;

-- ------------------------------------------------------- permanent details
create table if not exists public.bl_withdrawal_payout_details (
  user_id uuid primary key references auth.users(id),
  country_code text not null check (country_code ~ '^[A-Z]{2}$'),
  currency_code text not null,
  phone_e164 text not null check (phone_e164 ~ '^\+[1-9][0-9]{7,14}$'),
  phone_name text not null check (length(btrim(phone_name)) between 2 and 100),
  date_of_birth date not null
    check (date_of_birth <= (current_date - interval '18 years')::date
       and date_of_birth >= (current_date - interval '120 years')::date),
  masked_phone text not null,
  version integer not null default 1 check (version >= 1),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);
create table if not exists public.bl_withdrawal_payout_details_history (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null,
  version integer not null,
  country_code text not null, currency_code text not null,
  phone_e164 text not null, phone_name text not null,
  date_of_birth date not null,
  changed_at timestamptz not null default now(),
  unique (user_id, version)
);
-- Hold/debit ledger: exactly one hold, one release, one debit per request.
create table if not exists public.bl_withdrawal_balance_ledger (
  id uuid primary key default gen_random_uuid(),
  withdrawal_id uuid not null references public.withdrawal_requests(id),
  user_id uuid not null,
  entry_type text not null check (entry_type in ('hold','release','debit')),
  amount_usd numeric not null check (amount_usd > 0),
  amount_kes numeric, amount_local numeric, currency_code text,
  reason text, created_by uuid,
  created_at timestamptz not null default now(),
  unique (withdrawal_id, entry_type)
);
create index if not exists idx_bl_wd_ledger_user
  on public.bl_withdrawal_balance_ledger (user_id, created_at desc);

alter table public.bl_withdrawal_payout_details enable row level security;
alter table public.bl_withdrawal_payout_details_history enable row level security;
alter table public.bl_withdrawal_balance_ledger enable row level security;
-- No policies on purpose: RPC-only access (definer functions below).
revoke all on public.bl_withdrawal_payout_details,
  public.bl_withdrawal_payout_details_history,
  public.bl_withdrawal_balance_ledger from public, anon, authenticated;

-- Snapshot of the form onto each request (permanent, admin-visible).
alter table public.withdrawal_requests
  add column if not exists country_code text,
  add column if not exists amount_kes numeric,
  add column if not exists minimum_kes_snapshot numeric,
  add column if not exists payout_phone text,
  add column if not exists payout_phone_name text,
  add column if not exists payout_date_of_birth date,
  add column if not exists payout_details_version integer,
  add column if not exists manual_reference text,
  add column if not exists dispatched_at timestamptz,
  add column if not exists dispatched_by uuid,
  add column if not exists received_amount_local numeric,
  add column if not exists received_currency_code text;
create unique index if not exists idx_withdrawal_one_open_per_user
  on public.withdrawal_requests (user_id)
  where status in ('pending','processing');
create index if not exists idx_withdrawal_queue
  on public.withdrawal_requests (status, created_at);

-- Monthly content-monetization dispatch stamp.
alter table public.creator_earnings_ledger
  add column if not exists dispatched_at timestamptz;

-- Backfill ledger for any pre-existing requests (0 rows live at prep time).
insert into public.bl_withdrawal_balance_ledger
  (withdrawal_id, user_id, entry_type, amount_usd, amount_local, currency_code, reason)
select id, user_id,
       case when status = 'completed' then 'debit' else 'hold' end,
       amount_usd, amount_local, currency_code, 'backfill pre-withdrawal-package'
from public.withdrawal_requests
where status in ('pending','processing','completed')
on conflict (withdrawal_id, entry_type) do nothing;
insert into public.bl_withdrawal_balance_ledger
  (withdrawal_id, user_id, entry_type, amount_usd, amount_local, currency_code, reason)
select id, user_id, 'release', amount_usd, amount_local, currency_code,
       'backfill pre-withdrawal-package'
from public.withdrawal_requests
where status in ('cancelled','failed','reversed')
  and exists (select 1 from public.bl_withdrawal_balance_ledger l
              where l.withdrawal_id = withdrawal_requests.id
                and l.entry_type = 'hold')
on conflict (withdrawal_id, entry_type) do nothing;

-- ------------------------------------------------------------- permanence
create or replace function public.bl_guard_withdrawal_permanence()
returns trigger language plpgsql set search_path = '' as $$
begin
  if tg_op = 'DELETE' then
    raise exception 'Withdrawal records are permanent and cannot be deleted'
      using errcode = '42501';
  end if;
  if tg_table_name = 'withdrawal_requests' then
    if (old.payout_phone is not null and new.payout_phone is distinct from old.payout_phone)
       or (old.payout_phone_name is not null and new.payout_phone_name is distinct from old.payout_phone_name)
       or (old.payout_date_of_birth is not null and new.payout_date_of_birth is distinct from old.payout_date_of_birth)
       or (old.amount_kes is not null and new.amount_kes is distinct from old.amount_kes)
       or new.amount_usd is distinct from old.amount_usd
       or new.amount_local is distinct from old.amount_local
       or new.user_id is distinct from old.user_id then
      raise exception 'Withdrawal amount and payout snapshot are immutable'
        using errcode = '42501';
    end if;
  end if;
  return new;
end $$;
drop trigger if exists trg_guard_withdrawal_requests on public.withdrawal_requests;
create trigger trg_guard_withdrawal_requests
  before update or delete on public.withdrawal_requests
  for each row execute function public.bl_guard_withdrawal_permanence();
drop trigger if exists trg_guard_wd_details on public.bl_withdrawal_payout_details;
create trigger trg_guard_wd_details
  before delete on public.bl_withdrawal_payout_details
  for each row execute function public.bl_guard_withdrawal_permanence();
drop trigger if exists trg_guard_wd_history on public.bl_withdrawal_payout_details_history;
create trigger trg_guard_wd_history
  before update or delete on public.bl_withdrawal_payout_details_history
  for each row execute function public.bl_guard_withdrawal_permanence();
drop trigger if exists trg_guard_wd_ledger on public.bl_withdrawal_balance_ledger;
create trigger trg_guard_wd_ledger
  before update or delete on public.bl_withdrawal_balance_ledger
  for each row execute function public.bl_guard_withdrawal_permanence();

-- ---------------------------------------------------------------- helpers
create or replace function public.bl_mask_phone(p_phone text)
returns text language sql immutable set search_path = '' as $$
  select case when p_phone is null or length(p_phone) < 4 then '•••'
    else '•••' || right(p_phone, 3) end
$$;
revoke all on function public.bl_mask_phone(text) from public, anon, authenticated;

create or replace function public.bl_withdrawal_rate(p_currency text)
returns table (rate numeric, rate_id uuid)
language sql stable security definer set search_path = '' as $$
  select case when upper(p_currency) = 'USD' then 1::numeric
              else r.configured_rate end, r.id
  from (select 1) one
  left join lateral (
    select id, configured_rate from public.bl_exchange_rates
    where currency_code = upper(p_currency) and is_active
      and effective_at <= now()
    order by effective_at desc limit 1) r on true
$$;
revoke all on function public.bl_withdrawal_rate(text)
  from public, anon, authenticated;

-- Balance in USD (ledger base). Content-monetization earnings count only
-- after the monthly dispatch (stamped, or earned before this month);
-- everything else confirmed (gifts, subscriptions, invite prizes, ...)
-- counts immediately. Available = dispatched earnings - active holds -
-- debits, so a held amount can never be spent twice.
create or replace function public.bl_withdrawal_balance(p_user_id uuid)
returns jsonb language sql stable security definer set search_path = '' as $$
  with earn as (
    select
      coalesce(sum(usd_amount) filter (where
        earning_category <> 'content_monetization'
        or dispatched_at is not null
        or created_at < date_trunc('month', now())), 0) as dispatched,
      coalesce(sum(usd_amount) filter (where
        earning_category = 'content_monetization'
        and dispatched_at is null
        and created_at >= date_trunc('month', now())), 0) as pending_monthly,
      coalesce(sum(usd_amount) filter (where
        earning_category = 'invite_prize'), 0) as invite
    from public.creator_earnings_ledger
    where creator_id = p_user_id and transaction_status = 'confirmed'),
  led as (
    select
      coalesce(sum(amount_usd) filter (where entry_type = 'hold'
        and not exists (select 1 from public.bl_withdrawal_balance_ledger x
          where x.withdrawal_id = l.withdrawal_id
            and x.entry_type in ('release','debit'))), 0) as held,
      coalesce(sum(amount_usd) filter (where entry_type = 'debit'), 0) as debited
    from public.bl_withdrawal_balance_ledger l where l.user_id = p_user_id)
  select jsonb_build_object(
    'earned_dispatched_usd', earn.dispatched,
    'pending_monthly_dispatch_usd', earn.pending_monthly,
    'invite_prizes_usd', earn.invite,
    'held_usd', led.held, 'debited_usd', led.debited,
    'available_usd', greatest(earn.dispatched - led.held - led.debited, 0))
  from earn, led
$$;
revoke all on function public.bl_withdrawal_balance(uuid)
  from public, anon, authenticated;
grant execute on function public.bl_withdrawal_balance(uuid) to service_role;

create or replace function public.bl_validate_payout_form(
  p_phone text, p_phone_name text, p_dob date)
returns void language plpgsql immutable set search_path = '' as $$
begin
  if coalesce(p_phone,'') !~ '^\+[1-9][0-9]{7,14}$' then
    raise exception 'Phone must be international format, e.g. +2547XXXXXXXX'
      using errcode = '22023';
  end if;
  if length(btrim(coalesce(p_phone_name,''))) < 2 then
    raise exception 'Name on phone is required' using errcode = '22023';
  end if;
  if p_dob is null
     or p_dob > (current_date - interval '18 years')::date
     or p_dob < (current_date - interval '120 years')::date then
    raise exception 'Date of birth must show age 18 or over'
      using errcode = '22023';
  end if;
end $$;
revoke all on function public.bl_validate_payout_form(text,text,date)
  from public, anon, authenticated;

-- ------------------------------------------------------------ user: save
-- Saves/updates the permanent payout form. Country comes from the profile
-- (account country), currency from bl_country_currency — never client-chosen.
create or replace function public.withdrawal_save_payout_details(
  p_phone text, p_phone_name text, p_date_of_birth date)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
  v_uid uuid := auth.uid(); v_country text; v_currency text;
  v_old public.bl_withdrawal_payout_details%rowtype; v_version int;
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  perform public.bl_validate_payout_form(p_phone, p_phone_name, p_date_of_birth);
  select upper(country_code) into v_country from public.profiles
   where user_id = v_uid;
  if v_country is null or v_country !~ '^[A-Z]{2}$' then
    raise exception 'Set your country in your profile before saving payout details'
      using errcode = '22023';
  end if;
  select currency_code into v_currency from public.bl_country_currency
   where country_code = v_country;
  if v_currency is null then
    raise exception 'Currency for country % is not configured', v_country
      using errcode = '22023';
  end if;
  select * into v_old from public.bl_withdrawal_payout_details
   where user_id = v_uid for update;
  if found and v_old.phone_e164 = p_phone
     and v_old.phone_name = btrim(p_phone_name)
     and v_old.date_of_birth = p_date_of_birth
     and v_old.country_code = v_country then
    return jsonb_build_object('success', true, 'changed', false,
      'version', v_old.version, 'masked_phone', v_old.masked_phone,
      'country_code', v_country, 'currency_code', v_currency);
  end if;
  v_version := coalesce(v_old.version, 0) + 1;
  insert into public.bl_withdrawal_payout_details
    (user_id, country_code, currency_code, phone_e164, phone_name,
     date_of_birth, masked_phone, version)
  values (v_uid, v_country, v_currency, p_phone, btrim(p_phone_name),
     p_date_of_birth, public.bl_mask_phone(p_phone), v_version)
  on conflict (user_id) do update set
    country_code = excluded.country_code,
    currency_code = excluded.currency_code,
    phone_e164 = excluded.phone_e164, phone_name = excluded.phone_name,
    date_of_birth = excluded.date_of_birth,
    masked_phone = excluded.masked_phone, version = excluded.version,
    updated_at = now();
  insert into public.bl_withdrawal_payout_details_history
    (user_id, version, country_code, currency_code, phone_e164,
     phone_name, date_of_birth)
  values (v_uid, v_version, v_country, v_currency, p_phone,
     btrim(p_phone_name), p_date_of_birth)
  on conflict (user_id, version) do nothing;
  return jsonb_build_object('success', true, 'changed', true,
    'version', v_version, 'masked_phone', public.bl_mask_phone(p_phone),
    'country_code', v_country, 'currency_code', v_currency);
end $$;
revoke all on function public.withdrawal_save_payout_details(text,text,date)
  from public, anon;
grant execute on function public.withdrawal_save_payout_details(text,text,date)
  to authenticated;

-- ----------------------------------------------------------- user: state
create or replace function public.withdrawal_get_state()
returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare
  v_uid uuid := auth.uid(); v_country text; v_currency text;
  v_enabled boolean; v_min_kes numeric; v_rate numeric; v_kes_rate numeric;
  v_bal jsonb; v_details public.bl_withdrawal_payout_details%rowtype;
  v_open jsonb;
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  select upper(country_code) into v_country from public.profiles
   where user_id = v_uid;
  select currency_code into v_currency from public.bl_country_currency
   where country_code = v_country;
  select payout_enabled into v_enabled
    from public.bl_withdrawal_country_settings where country_code = v_country;
  select minimum_withdrawal_kes into v_min_kes from public.bl_financial_policy
   where singleton;
  select rate into v_rate from public.bl_withdrawal_rate(v_currency);
  select rate into v_kes_rate from public.bl_withdrawal_rate('KES');
  v_bal := public.bl_withdrawal_balance(v_uid);
  select * into v_details from public.bl_withdrawal_payout_details
   where user_id = v_uid;
  select jsonb_build_object('withdrawal_id', id, 'status', status,
      'amount_local', amount_local, 'currency_code', currency_code,
      'amount_kes', amount_kes, 'created_at', created_at)
    into v_open from public.withdrawal_requests
   where user_id = v_uid and status in ('pending','processing')
   order by created_at limit 1;
  return jsonb_build_object(
    'country_code', v_country, 'currency_code', v_currency,
    'withdrawals_unlocked', coalesce(v_enabled, false),
    'locked_reason', case when coalesce(v_enabled, false) then null
      else 'Withdrawals are not open in your country yet. Your balance is safely stored.' end,
    'minimum_kes', v_min_kes,
    'minimum_local', case when v_rate is null or v_kes_rate is null then null
      else round(v_min_kes / v_kes_rate * v_rate, 2) end,
    'exchange_rate', v_rate, 'kes_rate', v_kes_rate,
    'balance_usd', v_bal,
    'available_local', case when v_rate is null then null
      else round((v_bal->>'available_usd')::numeric * v_rate, 2) end,
    'available_kes', case when v_kes_rate is null then null
      else round((v_bal->>'available_usd')::numeric * v_kes_rate, 2) end,
    'pending_monthly_dispatch_local', case when v_rate is null then null
      else round((v_bal->>'pending_monthly_dispatch_usd')::numeric * v_rate, 2) end,
    'monthly_dispatch_rule',
      'Content monetization earnings are dispatched monthly; dispatched balance can be withdrawn any time once your country is unlocked.',
    'saved_details', case when v_details.user_id is null then null else
      jsonb_build_object('masked_phone', v_details.masked_phone,
        'phone_name', v_details.phone_name,
        'date_of_birth_set', true, 'version', v_details.version,
        'country_code', v_details.country_code,
        'currency_code', v_details.currency_code) end,
    'open_request', v_open);
end $$;
revoke all on function public.withdrawal_get_state() from public, anon;
grant execute on function public.withdrawal_get_state() to authenticated;

-- ---------------------------------------------------------- user: submit
-- Amount is entered in the user's currency; the KSh 1,200 base minimum and
-- the balance check are enforced server-side at current rates. Form fields
-- may be passed inline (saved permanently first) or omitted to reuse the
-- saved form. Idempotent on (user, idempotency_key); one open request max.
create or replace function public.withdrawal_submit_request(
  p_amount_local numeric, p_idempotency_key uuid,
  p_phone text default null, p_phone_name text default null,
  p_date_of_birth date default null)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
  v_uid uuid := auth.uid(); v_d public.bl_withdrawal_payout_details%rowtype;
  v_enabled boolean; v_min_kes numeric; v_rate numeric; v_rate_id uuid;
  v_kes_rate numeric; v_amount_kes numeric; v_amount_usd numeric;
  v_available numeric; v_id uuid; v_existing record;
  v_payout_account_id uuid; v_kes_rate_id uuid;
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  if p_idempotency_key is null or coalesce(p_amount_local, 0) <= 0 then
    raise exception 'Amount and idempotency key are required'
      using errcode = '22023';
  end if;
  perform pg_advisory_xact_lock(hashtextextended('withdrawal:' || v_uid::text, 0));
  select id, status, amount_local, currency_code, amount_kes into v_existing
    from public.withdrawal_requests
   where user_id = v_uid and idempotency_key = p_idempotency_key;
  if found then
    return jsonb_build_object('success', true, 'changed', false,
      'idempotent', true, 'withdrawal_id', v_existing.id,
      'status', v_existing.status, 'amount_local', v_existing.amount_local,
      'currency_code', v_existing.currency_code,
      'amount_kes', v_existing.amount_kes);
  end if;
  if p_phone is not null or p_phone_name is not null
     or p_date_of_birth is not null then
    perform public.withdrawal_save_payout_details(
      p_phone, p_phone_name, p_date_of_birth);
  end if;
  select * into v_d from public.bl_withdrawal_payout_details
   where user_id = v_uid for update;
  if not found then
    raise exception 'Save your payout phone, name on phone and date of birth first'
      using errcode = '22023';
  end if;
  select payout_enabled into v_enabled
    from public.bl_withdrawal_country_settings
   where country_code = v_d.country_code;
  if not coalesce(v_enabled, false) then
    raise exception 'Withdrawals are locked in % for now; your balance is safely stored',
      v_d.country_code using errcode = '42501';
  end if;
  select id, status into v_existing from public.withdrawal_requests
   where user_id = v_uid and status in ('pending','processing')
   order by created_at limit 1;
  if found then
    return jsonb_build_object('success', true, 'changed', false,
      'existing_request', true, 'withdrawal_id', v_existing.id,
      'status', v_existing.status);
  end if;
  select minimum_withdrawal_kes into v_min_kes from public.bl_financial_policy
   where singleton;
  select rate, rate_id into v_rate, v_rate_id
    from public.bl_withdrawal_rate(v_d.currency_code);
  select rate, rate_id into v_kes_rate, v_kes_rate_id
    from public.bl_withdrawal_rate('KES');
  -- exchange_rate_id is NOT NULL live; USD may have no rate row (rate=1),
  -- so fall back to the KES rate row that priced the minimum.
  v_rate_id := coalesce(v_rate_id, v_kes_rate_id);
  if v_rate is null or v_rate <= 0 or v_kes_rate is null or v_kes_rate <= 0 then
    raise exception 'Exchange rate for % is awaiting finance review',
      v_d.currency_code using errcode = '22023';
  end if;
  v_amount_usd := round(p_amount_local / v_rate, 8);
  v_amount_kes := round(v_amount_usd * v_kes_rate, 2);
  if v_amount_kes < v_min_kes then
    raise exception 'Minimum withdrawal is KSh % (about % %)',
      trim(to_char(v_min_kes, 'FM999,999,990')),
      v_d.currency_code,
      trim(to_char(round(v_min_kes / v_kes_rate * v_rate, 2), 'FM999,999,990.00'))
      using errcode = '22023';
  end if;
  v_available := (public.bl_withdrawal_balance(v_uid)->>'available_usd')::numeric;
  if v_amount_usd > v_available then
    raise exception 'Insufficient withdrawable balance' using errcode = '22023';
  end if;
  -- withdrawal_requests.payout_account_id is NOT NULL live (FK to
  -- creator_payout_accounts): link a manual-phone payout account for the
  -- saved form version. Token carries no PII; destination stays masked.
  insert into public.creator_payout_accounts
    (user_id, country_code, currency_code, provider,
     provider_account_token, masked_destination, destination_fingerprint)
  values (v_uid, v_d.country_code, v_d.currency_code, 'manual_phone',
     'bl_wd_v' || v_d.version, v_d.masked_phone, md5(v_d.phone_e164))
  on conflict (user_id, provider, provider_account_token) do update set
    masked_destination = excluded.masked_destination, updated_at = now()
  returning id into v_payout_account_id;
  insert into public.withdrawal_requests
    (user_id, payout_account_id, amount_usd, amount_local, currency_code,
     exchange_rate_id,
     idempotency_key, status, country_code, amount_kes,
     minimum_kes_snapshot, payout_phone, payout_phone_name,
     payout_date_of_birth, payout_details_version)
  values (v_uid, v_payout_account_id, v_amount_usd, p_amount_local,
     v_d.currency_code, v_rate_id,
     p_idempotency_key, 'pending', v_d.country_code, v_amount_kes,
     v_min_kes, v_d.phone_e164, v_d.phone_name, v_d.date_of_birth, v_d.version)
  returning id into v_id;
  insert into public.bl_withdrawal_balance_ledger
    (withdrawal_id, user_id, entry_type, amount_usd, amount_kes,
     amount_local, currency_code, reason, created_by)
  values (v_id, v_uid, 'hold', v_amount_usd, v_amount_kes,
     p_amount_local, v_d.currency_code, 'withdrawal request submitted', v_uid);
  perform public.bl_notify_user(v_uid, 'withdrawal_submitted',
    'Withdrawal request received',
    'Your withdrawal request of ' || v_d.currency_code || ' '
      || trim(to_char(p_amount_local, 'FM999,999,990.00'))
      || ' has been received and is being reviewed.',
    '/dashboard', 'withdrawal:' || v_id::text || ':submitted');
  return jsonb_build_object('success', true, 'changed', true,
    'withdrawal_id', v_id, 'status', 'pending',
    'amount_local', p_amount_local, 'currency_code', v_d.currency_code,
    'amount_kes', v_amount_kes, 'amount_usd', v_amount_usd,
    'masked_phone', v_d.masked_phone);
end $$;
revoke all on function public.withdrawal_submit_request(numeric,uuid,text,text,date)
  from public, anon;
grant execute on function public.withdrawal_submit_request(numeric,uuid,text,text,date)
  to authenticated;

create or replace function public.withdrawal_list_my_requests(
  p_limit int default 50, p_offset int default 0)
returns jsonb language plpgsql stable security definer set search_path = '' as $$
begin
  if auth.uid() is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  return coalesce((select jsonb_agg(row_to_json(q)) from (
    select id as withdrawal_id, status, amount_local, currency_code,
           amount_kes, country_code,
           public.bl_mask_phone(payout_phone) as masked_phone,
           failure_reason, manual_reference, dispatched_at,
           received_amount_local, received_currency_code,
           created_at, updated_at
    from public.withdrawal_requests where user_id = auth.uid()
    order by created_at desc
    limit least(greatest(coalesce(p_limit,50),1),200)
    offset greatest(coalesce(p_offset,0),0)) q), '[]'::jsonb);
end $$;
revoke all on function public.withdrawal_list_my_requests(int,int)
  from public, anon;
grant execute on function public.withdrawal_list_my_requests(int,int)
  to authenticated;

-- ------------------------------------------------- admin: queue (hamburger)
-- Masked by default. Full phone/DOB only via admin_get_withdrawal(reveal),
-- super-admin only, audited. This is the Admin Center hamburger panel data.
create or replace function public.admin_list_withdrawal_queue(
  p_status text default 'pending', p_limit int default 100,
  p_offset int default 0)
returns jsonb language plpgsql stable security definer set search_path = '' as $$
begin
  perform public.bl_require_super_admin();
  if p_status is not null and p_status not in
     ('pending','processing','completed','failed','reversed','cancelled') then
    raise exception 'Invalid withdrawal status filter' using errcode = '22023';
  end if;
  return jsonb_build_object(
    'total', (select count(*) from public.withdrawal_requests w
              where p_status is null or w.status = p_status),
    'counts', coalesce((select jsonb_object_agg(status, n) from (
                 select status, count(*) n from public.withdrawal_requests
                 group by status) s), '{}'::jsonb),
    'minimum_kes', (select minimum_withdrawal_kes
                    from public.bl_financial_policy where singleton),
    'dispatch_mode', (select withdrawal_dispatch_mode
                      from public.bl_financial_policy where singleton),
    'withdrawals', coalesce((select jsonb_agg(row_to_json(q)) from (
      select w.id as withdrawal_id, w.user_id, p.username, p.display_name,
             w.status, w.country_code, w.amount_local, w.currency_code,
             w.amount_kes, w.amount_usd,
             public.bl_mask_phone(w.payout_phone) as masked_phone,
             w.payout_phone_name,
             case when w.payout_date_of_birth is null then null
                  else extract(year from age(w.payout_date_of_birth))::int end
               as age_years,
             w.failure_reason, w.manual_reference, w.provider_reference,
             w.dispatched_at, w.received_amount_local,
             w.received_currency_code, w.created_at, w.updated_at
      from public.withdrawal_requests w
      left join public.profiles p on p.user_id = w.user_id
      where p_status is null or w.status = p_status
      order by w.created_at asc
      limit least(greatest(coalesce(p_limit,100),1),500)
      offset greatest(coalesce(p_offset,0),0)) q), '[]'::jsonb));
end $$;
revoke all on function public.admin_list_withdrawal_queue(text,int,int)
  from public, anon;
grant execute on function public.admin_list_withdrawal_queue(text,int,int)
  to authenticated;

create or replace function public.admin_get_withdrawal(
  p_withdrawal_id uuid, p_reveal_pii boolean default false)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare v_w public.withdrawal_requests%rowtype; v_bal jsonb;
begin
  perform public.bl_require_super_admin();
  select * into v_w from public.withdrawal_requests where id = p_withdrawal_id;
  if not found then
    raise exception 'Withdrawal % not found', p_withdrawal_id
      using errcode = 'P0002';
  end if;
  if p_reveal_pii then
    perform public.bl_admin_audit('withdrawal.pii_reveal',
      'withdrawal_requests', 'Withdrawal phone/DOB revealed',
      jsonb_build_object('withdrawal_id', v_w.id, 'user_id', v_w.user_id));
  end if;
  v_bal := public.bl_withdrawal_balance(v_w.user_id);
  return jsonb_build_object(
    'withdrawal_id', v_w.id, 'user_id', v_w.user_id, 'status', v_w.status,
    'country_code', v_w.country_code, 'amount_local', v_w.amount_local,
    'currency_code', v_w.currency_code, 'amount_kes', v_w.amount_kes,
    'amount_usd', v_w.amount_usd,
    'masked_phone', public.bl_mask_phone(v_w.payout_phone),
    'phone', case when p_reveal_pii then v_w.payout_phone end,
    'phone_name', v_w.payout_phone_name,
    'date_of_birth', case when p_reveal_pii then v_w.payout_date_of_birth end,
    'age_years', case when v_w.payout_date_of_birth is null then null
      else extract(year from age(v_w.payout_date_of_birth))::int end,
    'failure_reason', v_w.failure_reason,
    'manual_reference', v_w.manual_reference,
    'provider_reference', v_w.provider_reference,
    'dispatched_at', v_w.dispatched_at,
    'received_amount_local', v_w.received_amount_local,
    'received_currency_code', v_w.received_currency_code,
    'balance_usd', v_bal,
    'ledger', coalesce((select jsonb_agg(row_to_json(l)) from (
      select entry_type, amount_usd, amount_kes, amount_local,
             currency_code, reason, created_at
      from public.bl_withdrawal_balance_ledger
      where withdrawal_id = v_w.id order by created_at) l), '[]'::jsonb),
    'created_at', v_w.created_at, 'updated_at', v_w.updated_at);
end $$;
revoke all on function public.admin_get_withdrawal(uuid,boolean)
  from public, anon;
grant execute on function public.admin_get_withdrawal(uuid,boolean)
  to authenticated;

-- ------------------------------------------- admin: accept / sent / reject
create or replace function public.admin_withdrawal_accept(
  p_withdrawal_id uuid, p_note text default null)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare v_w public.withdrawal_requests%rowtype;
begin
  perform public.bl_require_super_admin();
  select * into v_w from public.withdrawal_requests
   where id = p_withdrawal_id for update;
  if not found then
    raise exception 'Withdrawal % not found', p_withdrawal_id
      using errcode = 'P0002';
  end if;
  if v_w.status = 'processing' then
    return jsonb_build_object('success', true, 'changed', false,
      'withdrawal_id', v_w.id, 'status', v_w.status);
  end if;
  if v_w.status <> 'pending' then
    raise exception 'Only a pending withdrawal can be accepted (current: %)',
      v_w.status using errcode = '22023';
  end if;
  update public.withdrawal_requests set status = 'processing',
    admin_review_decision = 'approved', admin_reviewed_by = auth.uid(),
    admin_reviewed_at = now(),
    admin_review_reason = nullif(btrim(coalesce(p_note,'')), ''),
    updated_at = now()
  where id = v_w.id;
  perform public.bl_admin_audit('withdrawal.accepted', 'withdrawal_requests',
    'Withdrawal accepted', jsonb_build_object('withdrawal_id', v_w.id,
      'user_id', v_w.user_id, 'amount_local', v_w.amount_local,
      'currency_code', v_w.currency_code, 'amount_kes', v_w.amount_kes));
  perform public.bl_notify_user(v_w.user_id, 'withdrawal_accepted',
    'Withdrawal accepted',
    'Your withdrawal of ' || v_w.currency_code || ' '
      || trim(to_char(v_w.amount_local, 'FM999,999,990.00'))
      || ' has been accepted and is being sent to '
      || public.bl_mask_phone(v_w.payout_phone) || '.',
    '/dashboard', 'withdrawal:' || v_w.id::text || ':accepted');
  return jsonb_build_object('success', true, 'changed', true,
    'withdrawal_id', v_w.id, 'status', 'processing');
end $$;
revoke all on function public.admin_withdrawal_accept(uuid,text)
  from public, anon;
grant execute on function public.admin_withdrawal_accept(uuid,text)
  to authenticated;

-- Admin has manually credited the phone (e.g. M-Pesa) and confirms sent.
-- Debits the hold exactly once and notifies with the received amount.
create or replace function public.admin_withdrawal_confirm_sent(
  p_withdrawal_id uuid, p_manual_reference text,
  p_received_amount_local numeric default null)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
  v_w public.withdrawal_requests%rowtype; v_received numeric;
begin
  perform public.bl_require_super_admin();
  if length(btrim(coalesce(p_manual_reference,''))) < 3 then
    raise exception 'Manual payment reference (e.g. M-Pesa code) is required'
      using errcode = '22023';
  end if;
  select * into v_w from public.withdrawal_requests
   where id = p_withdrawal_id for update;
  if not found then
    raise exception 'Withdrawal % not found', p_withdrawal_id
      using errcode = 'P0002';
  end if;
  if v_w.status = 'completed' then
    return jsonb_build_object('success', true, 'changed', false,
      'withdrawal_id', v_w.id, 'status', 'completed',
      'received_amount_local', v_w.received_amount_local,
      'received_currency_code', v_w.received_currency_code);
  end if;
  if v_w.status not in ('pending','processing') then
    raise exception 'Only a pending/processing withdrawal can be confirmed sent (current: %)',
      v_w.status using errcode = '22023';
  end if;
  v_received := coalesce(p_received_amount_local, v_w.amount_local);
  if v_received <= 0 then
    raise exception 'Received amount must be positive' using errcode = '22023';
  end if;
  insert into public.bl_withdrawal_balance_ledger
    (withdrawal_id, user_id, entry_type, amount_usd, amount_kes,
     amount_local, currency_code, reason, created_by)
  values (v_w.id, v_w.user_id, 'debit', v_w.amount_usd, v_w.amount_kes,
     v_w.amount_local, v_w.currency_code,
     'manual dispatch confirmed: ' || btrim(p_manual_reference), auth.uid())
  on conflict (withdrawal_id, entry_type) do nothing;
  update public.withdrawal_requests set status = 'completed',
    admin_review_decision = 'approved', admin_reviewed_by = auth.uid(),
    admin_reviewed_at = coalesce(admin_reviewed_at, now()),
    manual_reference = btrim(p_manual_reference),
    dispatched_at = now(), dispatched_by = auth.uid(),
    received_amount_local = v_received,
    received_currency_code = v_w.currency_code,
    completed_at = now(), updated_at = now()
  where id = v_w.id;
  perform public.bl_admin_audit('withdrawal.dispatched',
    'withdrawal_requests', 'Withdrawal dispatched (manual)',
    jsonb_build_object('withdrawal_id', v_w.id, 'user_id', v_w.user_id,
      'amount_local', v_w.amount_local, 'currency_code', v_w.currency_code,
      'amount_kes', v_w.amount_kes,
      'received_amount_local', v_received,
      'manual_reference', btrim(p_manual_reference)));
  perform public.bl_notify_user(v_w.user_id, 'withdrawal_dispatched',
    'Withdrawal sent',
    'Your withdrawal has been sent. You received ' || v_w.currency_code
      || ' ' || trim(to_char(v_received, 'FM999,999,990.00'))
      || ' on ' || public.bl_mask_phone(v_w.payout_phone)
      || '. Reference: ' || btrim(p_manual_reference) || '.',
    '/dashboard', 'withdrawal:' || v_w.id::text || ':dispatched');
  return jsonb_build_object('success', true, 'changed', true,
    'withdrawal_id', v_w.id, 'status', 'completed',
    'received_amount_local', v_received,
    'received_currency_code', v_w.currency_code);
end $$;
revoke all on function public.admin_withdrawal_confirm_sent(uuid,text,numeric)
  from public, anon;
grant execute on function public.admin_withdrawal_confirm_sent(uuid,text,numeric)
  to authenticated;

create or replace function public.admin_withdrawal_reject(
  p_withdrawal_id uuid, p_reason text)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare v_w public.withdrawal_requests%rowtype;
begin
  perform public.bl_require_super_admin();
  if length(btrim(coalesce(p_reason,''))) < 8 then
    raise exception 'Rejection reason of at least 8 characters is required'
      using errcode = '22023';
  end if;
  select * into v_w from public.withdrawal_requests
   where id = p_withdrawal_id for update;
  if not found then
    raise exception 'Withdrawal % not found', p_withdrawal_id
      using errcode = 'P0002';
  end if;
  if v_w.status = 'cancelled'
     and v_w.admin_review_decision = 'rejected' then
    return jsonb_build_object('success', true, 'changed', false,
      'withdrawal_id', v_w.id, 'status', 'cancelled');
  end if;
  if v_w.status not in ('pending','processing') then
    raise exception 'Only a pending/processing withdrawal can be rejected (current: %)',
      v_w.status using errcode = '22023';
  end if;
  if v_w.provider_reference is not null
     or coalesce(v_w.dispatch_state,'not_dispatched') = 'submitted' then
    raise exception 'Provider dispatch already submitted; cannot reject, use provider reversal'
      using errcode = '22023';
  end if;
  insert into public.bl_withdrawal_balance_ledger
    (withdrawal_id, user_id, entry_type, amount_usd, amount_kes,
     amount_local, currency_code, reason, created_by)
  values (v_w.id, v_w.user_id, 'release', v_w.amount_usd, v_w.amount_kes,
     v_w.amount_local, v_w.currency_code,
     'rejected, hold refunded: ' || btrim(p_reason), auth.uid())
  on conflict (withdrawal_id, entry_type) do nothing;
  update public.withdrawal_requests set status = 'cancelled',
    admin_review_decision = 'rejected', admin_reviewed_by = auth.uid(),
    admin_reviewed_at = now(), admin_review_reason = btrim(p_reason),
    failure_reason = btrim(p_reason), updated_at = now()
  where id = v_w.id;
  perform public.bl_admin_audit('withdrawal.rejected', 'withdrawal_requests',
    'Withdrawal rejected, hold refunded',
    jsonb_build_object('withdrawal_id', v_w.id, 'user_id', v_w.user_id,
      'amount_local', v_w.amount_local, 'currency_code', v_w.currency_code,
      'reason', btrim(p_reason)));
  perform public.bl_notify_user(v_w.user_id, 'withdrawal_rejected',
    'Withdrawal not approved',
    'Your withdrawal request of ' || v_w.currency_code || ' '
      || trim(to_char(v_w.amount_local, 'FM999,999,990.00'))
      || ' was not approved: ' || btrim(p_reason)
      || '. The amount has been returned to your BanterLore balance.',
    '/dashboard', 'withdrawal:' || v_w.id::text || ':rejected');
  return jsonb_build_object('success', true, 'changed', true,
    'withdrawal_id', v_w.id, 'status', 'cancelled', 'refunded', true);
end $$;
revoke all on function public.admin_withdrawal_reject(uuid,text)
  from public, anon;
grant execute on function public.admin_withdrawal_reject(uuid,text)
  to authenticated;

-- ------------------------------------------- admin: country lock + minimum
create or replace function public.admin_list_withdrawal_countries()
returns jsonb language plpgsql stable security definer set search_path = '' as $$
begin
  perform public.bl_require_super_admin();
  return coalesce((select jsonb_agg(row_to_json(q)) from (
    select s.country_code, c.country_name, s.currency_code,
           s.payout_enabled as withdrawals_unlocked,
           s.minimum_withdrawal as minimum_local,
           (select minimum_withdrawal_kes from public.bl_financial_policy
             where singleton) as minimum_kes,
           s.updated_at, s.change_reason
    from public.bl_withdrawal_country_settings s
    left join public.bl_country_currency c
      on c.country_code = s.country_code
    order by s.payout_enabled desc, s.country_code) q), '[]'::jsonb);
end $$;
revoke all on function public.admin_list_withdrawal_countries()
  from public, anon;
grant execute on function public.admin_list_withdrawal_countries()
  to authenticated;

create or replace function public.admin_set_withdrawal_country(
  p_country_code text, p_unlocked boolean, p_reason text)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
  v_country text := upper(btrim(coalesce(p_country_code,'')));
  v_currency text; v_rate numeric; v_kes_rate numeric; v_min_kes numeric;
  v_min_local numeric;
begin
  perform public.bl_require_super_admin();
  if length(btrim(coalesce(p_reason,''))) < 8 then
    raise exception 'Reason of at least 8 characters is required'
      using errcode = '22023';
  end if;
  select currency_code into v_currency
    from public.bl_withdrawal_country_settings where country_code = v_country;
  if v_currency is null then
    raise exception 'Country % is not configured', v_country
      using errcode = 'P0002';
  end if;
  select rate into v_rate from public.bl_withdrawal_rate(v_currency);
  select rate into v_kes_rate from public.bl_withdrawal_rate('KES');
  select minimum_withdrawal_kes into v_min_kes
    from public.bl_financial_policy where singleton;
  if p_unlocked and (v_rate is null or v_kes_rate is null) then
    raise exception 'Cannot open %: exchange rate for % is not configured',
      v_country, v_currency using errcode = '22023';
  end if;
  v_min_local := case when v_rate is null or v_kes_rate is null then null
    else round(v_min_kes / v_kes_rate * v_rate, 8) end;
  update public.bl_withdrawal_country_settings set
    payout_enabled = p_unlocked,
    minimum_withdrawal = coalesce(v_min_local, minimum_withdrawal),
    updated_by = auth.uid(), updated_at = now(),
    change_reason = btrim(p_reason)
  where country_code = v_country;
  perform public.bl_admin_audit(
    case when p_unlocked then 'withdrawal.country_opened'
         else 'withdrawal.country_locked' end,
    'bl_withdrawal_country_settings',
    'Withdrawal country ' || v_country || ' '
      || case when p_unlocked then 'opened' else 'locked' end,
    jsonb_build_object('country_code', v_country, 'currency_code', v_currency,
      'minimum_kes', v_min_kes, 'minimum_local', v_min_local,
      'reason', btrim(p_reason)));
  return jsonb_build_object('success', true, 'country_code', v_country,
    'currency_code', v_currency, 'withdrawals_unlocked', p_unlocked,
    'minimum_kes', v_min_kes, 'minimum_local', v_min_local);
end $$;
revoke all on function public.admin_set_withdrawal_country(text,boolean,text)
  from public, anon;
grant execute on function public.admin_set_withdrawal_country(text,boolean,text)
  to authenticated;

create or replace function public.admin_set_withdrawal_minimum_kes(
  p_minimum_kes numeric, p_reason text)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare v_kes_rate numeric; v_updated int;
begin
  perform public.bl_require_super_admin();
  if coalesce(p_minimum_kes,0) <= 0
     or length(btrim(coalesce(p_reason,''))) < 8 then
    raise exception 'Positive KSh minimum and reason (8+ chars) required'
      using errcode = '22023';
  end if;
  select rate into v_kes_rate from public.bl_withdrawal_rate('KES');
  if v_kes_rate is null then
    raise exception 'KES exchange rate is not configured' using errcode = '22023';
  end if;
  update public.bl_financial_policy set
    minimum_withdrawal_kes = p_minimum_kes,
    updated_by = auth.uid(), updated_at = now()
  where singleton;
  update public.bl_withdrawal_country_settings s set
    minimum_withdrawal = round(p_minimum_kes / v_kes_rate * r.rate, 8),
    updated_at = now()
  from lateral (select rate from public.bl_withdrawal_rate(s.currency_code)) r
  where r.rate is not null;
  get diagnostics v_updated = row_count;
  perform public.bl_admin_audit('withdrawal.minimum_kes_set',
    'bl_financial_policy', 'Withdrawal minimum set (KSh base)',
    jsonb_build_object('minimum_kes', p_minimum_kes,
      'countries_recomputed', v_updated, 'reason', btrim(p_reason)));
  return jsonb_build_object('success', true, 'minimum_kes', p_minimum_kes,
    'countries_recomputed', v_updated);
end $$;
revoke all on function public.admin_set_withdrawal_minimum_kes(numeric,text)
  from public, anon;
grant execute on function public.admin_set_withdrawal_minimum_kes(numeric,text)
  to authenticated;

-- -------------------------------------- monthly content-monetization dispatch
-- Stamps prior-month content_monetization earnings as dispatched and
-- notifies each creator once per period. Idempotent; safe to run daily.
-- Super-admin manually, or service_role from a scheduled Edge/cron call.
create or replace function public.admin_dispatch_monthly_content_monetization(
  p_period_month date default null)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
  v_period date := date_trunc('month',
    coalesce(p_period_month, (now() - interval '1 month')::date))::date;
  v_users int := 0; v_rows int := 0; v_total numeric := 0; r record;
begin
  if auth.role() is distinct from 'service_role' then
    perform public.bl_require_super_admin();
  end if;
  if v_period >= date_trunc('month', now())::date then
    raise exception 'Only a completed month can be dispatched'
      using errcode = '22023';
  end if;
  for r in
    with upd as (
      update public.creator_earnings_ledger set dispatched_at = now()
      where earning_category = 'content_monetization'
        and transaction_status = 'confirmed' and dispatched_at is null
        and created_at >= v_period
        and created_at < v_period + interval '1 month'
      returning creator_id, usd_amount)
    select creator_id, count(*) n, sum(usd_amount) total
    from upd group by creator_id
  loop
    v_users := v_users + 1; v_rows := v_rows + r.n; v_total := v_total + r.total;
    perform public.bl_notify_user(r.creator_id,
      'content_monetization_dispatched',
      'Monthly monetization dispatched',
      'Your ' || to_char(v_period, 'FMMonth YYYY')
        || ' content monetization earnings have been dispatched to your '
        || 'BanterLore balance and can be withdrawn when withdrawals are '
        || 'open in your country.',
      '/dashboard',
      'monthly_dispatch:' || r.creator_id::text || ':'
        || to_char(v_period, 'YYYY-MM'));
  end loop;
  return jsonb_build_object('success', true, 'period', v_period,
    'creators', v_users, 'ledger_rows', v_rows, 'total_usd', v_total);
end $$;
revoke all on function public.admin_dispatch_monthly_content_monetization(date)
  from public, anon;
grant execute on function public.admin_dispatch_monthly_content_monetization(date)
  to authenticated, service_role;

-- ------------------------------------------------------- legacy RPC guards
-- Old paths must not bypass the form / KSh minimum / country lock / ledger.
-- creator_request_withdrawal (verified payout-account flow) is retired;
-- admin_review_payout delegates so existing Admin Center buttons keep
-- working with hold release + notifications; admin_list_payout_queue
-- delegates to the masked queue (same total/counts/payouts keys).
create or replace function public.creator_request_withdrawal(
  p_amount_local numeric, p_payout_account_id uuid, p_idempotency_key uuid)
returns jsonb language plpgsql security definer set search_path = '' as $$
begin
  raise exception 'Use withdrawal_submit_request with your payout phone, name on phone and date of birth'
    using errcode = '22023';
end $$;
revoke all on function public.creator_request_withdrawal(numeric,uuid,uuid)
  from public, anon;
grant execute on function public.creator_request_withdrawal(numeric,uuid,uuid)
  to authenticated;

create or replace function public.admin_review_payout(
  p_withdrawal_id uuid, p_decision text, p_reason text,
  p_finance_confirmation boolean default false)
returns jsonb language plpgsql security definer set search_path = '' as $$
begin
  perform public.bl_require_super_admin();
  if p_finance_confirmation is not true then
    raise exception 'Finance confirmation required' using errcode = '42501';
  end if;
  if lower(coalesce(p_decision,'')) = 'approve' then
    return public.admin_withdrawal_accept(p_withdrawal_id, p_reason)
      || jsonb_build_object('decision', 'approved',
        'next_step', 'Credit the phone manually, then confirm sent with the payment reference');
  elsif lower(coalesce(p_decision,'')) = 'reject' then
    return public.admin_withdrawal_reject(p_withdrawal_id, p_reason)
      || jsonb_build_object('decision', 'rejected');
  end if;
  raise exception 'Decision must be approve or reject' using errcode = '22023';
end $$;
revoke all on function public.admin_review_payout(uuid,text,text,boolean)
  from public, anon;
grant execute on function public.admin_review_payout(uuid,text,text,boolean)
  to authenticated;

create or replace function public.admin_list_payout_queue(
  p_status text default 'pending', p_limit int default 100,
  p_offset int default 0)
returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare v_q jsonb;
begin
  v_q := public.admin_list_withdrawal_queue(p_status, p_limit, p_offset);
  return jsonb_build_object('total', v_q->'total', 'counts', v_q->'counts',
    'payouts', v_q->'withdrawals');
end $$;
revoke all on function public.admin_list_payout_queue(text,int,int)
  from public, anon;
grant execute on function public.admin_list_payout_queue(text,int,int)
  to authenticated;

commit;
