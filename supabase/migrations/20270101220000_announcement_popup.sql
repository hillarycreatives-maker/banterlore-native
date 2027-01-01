-- One-time announcement popup (badge purchase + Invite & Win monthly draw).
-- Versioned announcement_key: clients hard-code 'badge_invite_2027_01_v1'.
-- Seen is recorded once per user (server) + per device (client local flag);
-- any dismissal path (Go to dashboard / Later / dismiss) marks it seen, so
-- later app updates never show this announcement again. A future, different
-- announcement must use a new key and be added to the allowlist below.
-- Prize base is KSh 50,000; display conversion uses the admin-controlled
-- bl_exchange_rates (configured_rate = units per USD, KES row = KES per USD).
-- Conversion failure is fail-closed: clients fall back to "KSh 50,000".

create table if not exists public.announcement_seen (
  user_id uuid not null references auth.users(id) on delete cascade,
  announcement_key text not null,
  action text not null check (action in ('go','later','dismiss')),
  platform text not null default 'unknown' check (platform in ('android','web','unknown')),
  seen_at timestamptz not null default now(),
  primary key (user_id, announcement_key)
);

alter table public.announcement_seen enable row level security;
revoke all on public.announcement_seen from public, anon, authenticated;

create or replace function public.get_announcement_state(p_announcement_key text)
returns jsonb
language plpgsql
stable
security definer
set search_path to 'public','pg_temp'
as $function$
declare
  v_uid uuid := auth.uid();
  v_seen boolean;
  v_onboarding boolean;
  v_currency text;
  v_country text;
  v_kes_per_usd numeric;
  v_rate_per_usd numeric;
  v_prize_kes constant numeric := 50000;
  v_prize_local numeric := null;
begin
  if v_uid is null then
    raise exception 'authentication required' using errcode = '42501';
  end if;
  if p_announcement_key is distinct from 'badge_invite_2027_01_v1' then
    raise exception 'unknown announcement' using errcode = '22023';
  end if;

  select exists (
    select 1 from public.announcement_seen
    where user_id = v_uid and announcement_key = p_announcement_key
  ) into v_seen;

  select coalesce(onboarding_completed, false),
         upper(nullif(currency_code, '')),
         upper(nullif(country_code, ''))
    into v_onboarding, v_currency, v_country
    from public.profiles where user_id = v_uid limit 1;
  v_onboarding := coalesce(v_onboarding, false);

  if v_currency is null and v_country is not null then
    select currency_code into v_currency
      from public.bl_country_currency
     where country_code = v_country and is_supported limit 1;
  end if;
  v_currency := coalesce(v_currency, 'KES');

  if v_currency <> 'KES' then
    select configured_rate into v_kes_per_usd
      from public.bl_exchange_rates
     where currency_code = 'KES' and is_active and effective_at <= now()
     order by effective_at desc limit 1;
    select configured_rate into v_rate_per_usd
      from public.bl_exchange_rates
     where currency_code = v_currency and is_active and effective_at <= now()
     order by effective_at desc limit 1;
    if v_kes_per_usd is not null and v_kes_per_usd > 0
       and v_rate_per_usd is not null and v_rate_per_usd > 0 then
      v_prize_local := round(v_prize_kes / v_kes_per_usd * v_rate_per_usd, 2);
    end if;
  end if;

  return jsonb_build_object(
    'announcement_key', p_announcement_key,
    'seen', v_seen,
    'onboarding_completed', v_onboarding,
    'prize_kes', v_prize_kes,
    'currency_code', v_currency,
    'country_code', v_country,
    'prize_local', v_prize_local,
    'conversion_available', v_prize_local is not null
  );
end;
$function$;

create or replace function public.mark_announcement_seen(
  p_announcement_key text,
  p_action text,
  p_platform text default 'unknown'
)
returns jsonb
language plpgsql
security definer
set search_path to 'public','pg_temp'
as $function$
declare
  v_uid uuid := auth.uid();
begin
  if v_uid is null then
    raise exception 'authentication required' using errcode = '42501';
  end if;
  if p_announcement_key is distinct from 'badge_invite_2027_01_v1' then
    raise exception 'unknown announcement' using errcode = '22023';
  end if;
  if p_action not in ('go','later','dismiss') then
    raise exception 'unknown action' using errcode = '22023';
  end if;
  insert into public.announcement_seen (user_id, announcement_key, action, platform)
  values (v_uid, p_announcement_key, p_action,
          case when p_platform in ('android','web') then p_platform else 'unknown' end)
  on conflict (user_id, announcement_key) do nothing;
  return jsonb_build_object('announcement_key', p_announcement_key, 'seen', true);
end;
$function$;

revoke all on function public.get_announcement_state(text) from public, anon;
revoke all on function public.mark_announcement_seen(text,text,text) from public, anon;
grant execute on function public.get_announcement_state(text) to authenticated;
grant execute on function public.mark_announcement_seen(text,text,text) to authenticated;
