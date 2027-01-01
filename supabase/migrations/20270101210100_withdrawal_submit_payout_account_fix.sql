-- Fix found by live rollback smoke 2027-01-01: withdrawal_requests.
-- payout_account_id and exchange_rate_id are NOT NULL live; the original
-- 20270101210000 submit insert omitted payout_account_id, so every submit
-- would have failed. Submit now links a manual-phone
-- creator_payout_accounts row (masked destination, PII-free token) and
-- coalesces exchange_rate_id to the KES rate row for USD. The package
-- migration file carries the same fix for fresh installs.
begin;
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
commit;
